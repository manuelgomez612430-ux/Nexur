package com.gomezmart.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.data.StoreFollower
import com.gomezmart.app.data.StoreReview
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class StoreProfileViewModel : ViewModel() {

    private val db = FirebaseFirestore.getInstance()

    private var reviewsRegistration: ListenerRegistration? = null
    private var followersRegistration: ListenerRegistration? = null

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
                val followersList = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(StoreFollower::class.java)?.let { f ->
                        if (f.uid.isBlank()) f.copy(uid = doc.id) else f
                    }
                }.distinctBy { it.uid }

                _followers.value = followersList
                _isFollowing.value = currentUserId != null && followersList.any { it.uid == currentUserId }
            }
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
                onError(e.message ?: "Error al guardar calificación")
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
                var name = buyerDisplayName
                var photo = buyerPhotoUrl
                if (name.isBlank()) {
                    val infoDoc = runCatching {
                        db.collection("users").document(buyerUid)
                            .collection("profile").document("info").get().await()
                    }.getOrNull()
                    name = infoDoc?.getString("name") ?: "Usuario GoMezMart"
                    if (photo.isNullOrBlank()) {
                        photo = infoDoc?.getString("photoUrl")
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
                    onError(e.message ?: "No se pudo seguir la tienda")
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
                    onError(e.message ?: "No se pudo actualizar")
                }
            }
            _isFollowActionInFlight.value = false
        }
    }

    override fun onCleared() {
        super.onCleared()
        reviewsRegistration?.remove()
        reviewsRegistration = null
        followersRegistration?.remove()
        followersRegistration = null
    }
}
