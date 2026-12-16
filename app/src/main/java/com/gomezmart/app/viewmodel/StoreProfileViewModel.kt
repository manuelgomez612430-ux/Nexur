package com.gomezmart.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.data.StoreFollower
import com.gomezmart.app.data.StoreReview
import com.gomezmart.app.util.CanonicalUserIdentityResolver
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap
import com.gomezmart.app.util.tr

class StoreProfileViewModel : ViewModel() {

    private val db = FirebaseFirestore.getInstance()

    private var reviewsRegistration: ListenerRegistration? = null
    private var followersRegistration: ListenerRegistration? = null
    private var followersHydrationJob: Job? = null

    private data class HydratedUserProfile(val name: String = "", val photoUrl: String = "")
    private val followerProfileCache = ConcurrentHashMap<String, HydratedUserProfile>()

    private val _reviews = MutableStateFlow<List<StoreReview>>(emptyList())
    val reviews: StateFlow<List<StoreReview>> = _reviews.asStateFlow()

    private val _followers = MutableStateFlow<List<StoreFollower>>(emptyList())
    val followers: StateFlow<List<StoreFollower>> = _followers.asStateFlow()

    private val _isFollowing = MutableStateFlow(false)
    val isFollowing: StateFlow<Boolean> = _isFollowing.asStateFlow()

    private val _isFollowActionInFlight = MutableStateFlow(false)
    val isFollowActionInFlight: StateFlow<Boolean> = _isFollowActionInFlight.asStateFlow()

    fun startReviewsListener(storeId: String) {
        if (storeId.isEmpty()) return
        reviewsRegistration?.remove()
        reviewsRegistration = db.collection("users").document(storeId).collection("reviews")
            .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .limit(100)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot == null) return@addSnapshotListener
                val parsed = snapshot.documents.mapNotNull { doc ->
                    if (com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(doc)) {
                        return@mapNotNull null
                    }
                    doc.toObject(StoreReview::class.java)?.let { r ->
                        if (r.id.isBlank()) r.copy(id = doc.id) else r
                    }
                }
                    .sortedByDescending { it.timestamp }
                    .distinctBy { it.userId.ifBlank { it.id } }
                _reviews.value = parsed
            }
    }

    fun startFollowersListener(storeId: String, currentUserId: String?) {
        if (storeId.isEmpty()) return
        followersRegistration?.remove()
        followersRegistration = db.collection("users").document(storeId).collection("followers")
            .orderBy("followedAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot == null) return@addSnapshotListener
                val rawFollowers = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(StoreFollower::class.java)?.let { f ->
                        if (f.uid.isBlank()) f.copy(uid = doc.id) else f
                    }
                }.distinctBy { it.uid }

                val enrichedInitial = applyCachedFollowerProfiles(rawFollowers)
                _followers.value = enrichedInitial
                _isFollowing.value = currentUserId != null && enrichedInitial.any { it.uid == currentUserId }

                hydrateFollowerProfiles(rawFollowers)
            }
    }

    private fun applyCachedFollowerProfiles(list: List<StoreFollower>): List<StoreFollower> {
        return list.map { follower ->
            val cached = followerProfileCache[follower.uid] ?: return@map follower
            val bestName = cached.name.takeIf { it.isNotBlank() } ?: follower.name
            val bestPhoto = cached.photoUrl.takeIf { it.isNotBlank() } ?: follower.photoUrl
            if (bestName != follower.name || bestPhoto != follower.photoUrl) {
                follower.copy(name = bestName, photoUrl = bestPhoto)
            } else {
                follower
            }
        }
    }

    private fun hydrateFollowerProfiles(rawFollowers: List<StoreFollower>) {
        val missingUids = rawFollowers
            .map { it.uid }
            .filter { it.isNotBlank() && !followerProfileCache.containsKey(it) }
            .distinct()
        if (missingUids.isEmpty()) return

        followersHydrationJob?.cancel()
        followersHydrationJob = viewModelScope.launch(Dispatchers.IO) {
            var anyUpdated = false
            coroutineScope {
                missingUids.map { uid ->
                    async {
                        val hydrated = fetchCanonicalUserProfile(uid)
                        followerProfileCache[uid] = hydrated
                        if (hydrated.photoUrl.isNotBlank() || hydrated.name.isNotBlank()) {
                            anyUpdated = true
                        }
                    }
                }.awaitAll()
            }
            if (anyUpdated) {
                val updated = applyCachedFollowerProfiles(_followers.value)
                if (updated != _followers.value) {
                    _followers.value = updated
                }
            }
        }
    }

    private suspend fun fetchCanonicalUserProfile(uid: String): HydratedUserProfile {
        val dirDoc = runCatching {
            db.collection("user_directory").document(uid).get().await()
        }.getOrNull()

        val dirName = dirDoc?.takeIf { it.exists() }
            ?.let { CanonicalUserIdentityResolver.resolveFromDirectoryDocument(it) }
            .orEmpty()
        val dirPhoto = dirDoc?.takeIf { it.exists() }?.let { d ->
            d.getString("photoUrl")?.takeIf { it.isNotBlank() }
                ?: d.getString("profilePhoto")?.takeIf { it.isNotBlank() }
                ?: d.getString("user_photo_url")?.takeIf { it.isNotBlank() }
        }.orEmpty()

        if (dirName.isNotBlank() && dirPhoto.isNotBlank()) {
            return HydratedUserProfile(name = dirName, photoUrl = dirPhoto)
        }

        val rootDoc = runCatching {
            db.collection("users").document(uid).get().await()
        }.getOrNull()

        val rootName = rootDoc?.takeIf { it.exists() }
            ?.let { CanonicalUserIdentityResolver.resolveFromUserDocument(it) }
            .orEmpty()
        val rootPhoto = rootDoc?.takeIf { it.exists() }?.let { d ->
            d.getString("photoUrl")?.takeIf { it.isNotBlank() }
                ?: d.getString("user_photo_url")?.takeIf { it.isNotBlank() }
                ?: d.getString("profilePhoto")?.takeIf { it.isNotBlank() }
        }.orEmpty()

        return HydratedUserProfile(
            name = dirName.ifBlank { rootName },
            photoUrl = dirPhoto.ifBlank { rootPhoto }
        )
    }

    fun syncStoreRatingToSettings(storeId: String, settingsDocId: String, avgRating: Double, reviewCount: Int) {
        if (storeId.isEmpty() || settingsDocId.isEmpty()) return
        val roundedAvg = kotlin.math.round(avgRating * 10.0) / 10.0
        db.collection("users").document(storeId)
            .collection("settings").document(settingsDocId)
            .update(
                mapOf(
                    "average_rating" to roundedAvg,
                    "review_count" to reviewCount
                )
            )
            .addOnFailureListener { e ->
                Log.d("StoreProfileVM", "No se pudo sincronizar promedio en settings: ${e.message}")
            }
    }

    fun syncStoreFollowersToSettings(storeId: String, settingsDocId: String, followersCount: Int) {
        if (storeId.isEmpty() || settingsDocId.isEmpty()) return
        db.collection("users").document(storeId)
            .collection("settings").document(settingsDocId)
            .update("followers_count", followersCount)
            .addOnFailureListener { e ->
                Log.d("StoreProfileVM", "No se pudo sincronizar seguidores en settings: ${e.message}")
            }
    }

    fun submitReview(
        storeId: String,
        review: StoreReview,
        settingsDocId: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (storeId.isBlank()) return
        db.collection("users").document(storeId).collection("reviews").document(review.id)
            .set(review)
            .addOnSuccessListener {
                val current = _reviews.value
                val updated = current.filterNot { it.userId == review.userId } + review
                _reviews.value = updated
                val newAvg = updated.map { it.rating }.average()
                syncStoreRatingToSettings(storeId, settingsDocId, newAvg, updated.size)
                onSuccess()
            }
            .addOnFailureListener { e ->
                onError(e.message ?: tr(com.gomezmart.app.R.string.c_error_al_guardar_calificacion))
            }
    }

    fun toggleFollowStore(
        buyerUid: String,
        buyerDisplayName: String,
        buyerPhotoUrl: String?,
        storeId: String,
        storeName: String,
        storeLogoUrl: String?,
        businessType: String,
        settingsDocId: String,
        onSuccess: (Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isFollowActionInFlight.value || storeId.isBlank()) return
        val willFollow = !_isFollowing.value
        _isFollowActionInFlight.value = true

        viewModelScope.launch {
            if (willFollow) {
                var name = buyerDisplayName.trim()
                var photo = buyerPhotoUrl?.trim()
                if (name.isBlank() || photo.isNullOrBlank()) {
                    val canonical = runCatching { fetchCanonicalUserProfile(buyerUid) }.getOrNull()
                    if (canonical != null) {
                        if (name.isBlank() && canonical.name.isNotBlank()) {
                            name = canonical.name
                        }
                        if (photo.isNullOrBlank() && canonical.photoUrl.isNotBlank()) {
                            photo = canonical.photoUrl
                        }
                    }
                    if (name.isBlank() || photo.isNullOrBlank()) {
                        val infoDoc = runCatching {
                            db.collection("users").document(buyerUid)
                                .collection("profile").document("info").get().await()
                        }.getOrNull()
                        if (name.isBlank()) {
                            name = infoDoc?.getString("name").orEmpty()
                        }
                        if (photo.isNullOrBlank()) {
                            photo = infoDoc?.getString("photoUrl")
                                ?: infoDoc?.getString("user_photo_url")
                                ?: infoDoc?.getString("profilePhoto")
                        }
                    }
                }
                val res = SocialRepository.followStore(
                    db = db,
                    buyerUid = buyerUid,
                    buyerName = name.ifBlank { "Usuario GoMezMart" },
                    buyerPhoto = photo,
                    storeId = storeId,
                    storeName = storeName,
                    storeLogoUrl = storeLogoUrl,
                    businessType = businessType
                )
                res.onSuccess {
                    _isFollowing.value = true
                    val newCount = _followers.value.count { it.uid != buyerUid } + 1
                    syncStoreFollowersToSettings(storeId, settingsDocId, newCount)
                    onSuccess(true)
                }.onFailure { e ->
                    onError(e.message ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_seguir_la_tienda))
                }
            } else {
                val res = SocialRepository.unfollowStore(
                    db = db,
                    buyerUid = buyerUid,
                    storeId = storeId
                )
                res.onSuccess {
                    _isFollowing.value = false
                    val newCount = _followers.value.count { it.uid != buyerUid }
                    syncStoreFollowersToSettings(storeId, settingsDocId, newCount)
                    onSuccess(false)
                }.onFailure { e ->
                    onError(e.message ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_actualizar))
                }
            }
            _isFollowActionInFlight.value = false
        }
    }

    override fun onCleared() {
        super.onCleared()
        followersHydrationJob?.cancel()
        reviewsRegistration?.remove()
        reviewsRegistration = null
        followersRegistration?.remove()
        followersRegistration = null
    }
}
