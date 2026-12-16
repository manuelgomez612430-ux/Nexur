package com.gomezmart.app.data

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.gomezmart.app.network.FcmHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import com.gomezmart.app.util.tr

enum class FriendRelationStatus {
    NONE,
    REQUEST_SENT,
    REQUEST_RECEIVED,
    FRIENDS
}

enum class MessagePrivacy(val value: String, val label: String) {
    EVERYONE_WITH_REQUEST("EVERYONE_WITH_REQUEST", tr(com.gomezmart.app.R.string.c_cualquiera_con_solicitud_de_mensaje)),
    FRIENDS_ONLY("FRIENDS_ONLY", "Solo mis amigos"),
    NOBODY("NOBODY", "Nadie (solo negocios/pedidos)");

    companion object {
        fun fromValue(raw: String?): MessagePrivacy {
            return entries.firstOrNull { it.value == raw } ?: EVERYONE_WITH_REQUEST
        }
    }
}

@IgnoreExtraProperties
data class FriendRequest(
    val id: String = "",
    val fromUid: String = "",
    val toUid: String = "",
    val fromName: String = "",
    val fromPhoto: String? = null,
    val fromTitle: String? = null,
    val toName: String = "",
    val toPhoto: String? = null,
    val toTitle: String? = null,
    val note: String = "",
    val status: String = "PENDING",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

@IgnoreExtraProperties
data class FriendProfile(
    val uid: String = "",
    val name: String = "",
    val photoUrl: String? = null,
    val businessTitle: String? = null,
    val since: Long = 0L
)

@IgnoreExtraProperties
data class StoreFollower(
    val uid: String = "",
    val name: String = "",
    val photoUrl: String? = null,
    val followedAt: Long = 0L,
    val notifyUpdates: Boolean = true
)

@IgnoreExtraProperties
data class FollowedStore(
    val storeId: String = "",
    val storeName: String = "",
    val storeLogoUrl: String? = null,
    val businessType: String = "PRODUCTS",
    val followedAt: Long = 0L
)

@IgnoreExtraProperties
data class StoreUpdate(
    val id: String = "",
    val storeId: String = "",
    val storeName: String = "",
    val storeLogoUrl: String? = null,
    val storeType: String = "PRODUCTS",
    val type: String = "ANNOUNCEMENT",
    val title: String = "",
    val message: String = "",
    val productId: String? = null,
    val productPrice: Double = 0.0,
    val imageUrl: String? = null,
    val createdAt: Long = 0L
)

object SocialRepository {

    private const val COLLECTION_REQUESTS = "friend_requests"
    private const val COLLECTION_USERS = "users"
    private const val SUBCOLLECTION_FRIENDS = "friends"
    private const val SUBCOLLECTION_FOLLOWERS = "followers"
    private const val SUBCOLLECTION_FOLLOWED_STORES = "followed_stores"
    private const val SUBCOLLECTION_UPDATES = "updates"

    suspend fun sendFriendRequest(
        db: FirebaseFirestore,
        myUid: String,
        myName: String,
        myPhoto: String?,
        myTitle: String?,
        targetUid: String,
        targetName: String,
        targetPhoto: String?,
        targetTitle: String?,
        note: String = ""
    ): Result<FriendRelationStatus> = runCatching {
        if (myUid.isBlank() || targetUid.isBlank() || myUid == targetUid) {
            throw IllegalArgumentException(tr(com.gomezmart.app.R.string.c_usuarios_invalidos_para_solicitud))
        }

        val now = System.currentTimeMillis()
        // Si el otro usuario ya nos había enviado una solicitud pendiente, aceptarla automáticamente
        val reverseRef = db.collection(COLLECTION_REQUESTS).document("${targetUid}_${myUid}")
        val reverseSnap = reverseRef.get().await()
        if (reverseSnap.exists() && reverseSnap.getString("status") == "PENDING") {
            acceptFriendRequest(
                db = db,
                myUid = myUid,
                myName = myName,
                myPhoto = myPhoto,
                myTitle = myTitle,
                otherUid = targetUid,
                otherName = targetName,
                otherPhoto = targetPhoto,
                otherTitle = targetTitle
            ).getOrThrow()
            return@runCatching FriendRelationStatus.FRIENDS
        }

        val requestId = "${myUid}_${targetUid}"
        val payload = mapOf(
            "id" to requestId,
            "fromUid" to myUid,
            "toUid" to targetUid,
            "fromName" to myName,
            "fromPhoto" to (myPhoto ?: ""),
            "fromTitle" to (myTitle ?: "Comprador"),
            "toName" to targetName,
            "toPhoto" to (targetPhoto ?: ""),
            "toTitle" to (targetTitle ?: "Comprador"),
            "note" to note.trim(),
            "status" to "PENDING",
            "createdAt" to now,
            "updatedAt" to now
        )
        db.collection(COLLECTION_REQUESTS).document(requestId)
            .set(payload, SetOptions.merge())
            .await()

        FriendRelationStatus.REQUEST_SENT
    }

    suspend fun cancelFriendRequest(
        db: FirebaseFirestore,
        myUid: String,
        targetUid: String
    ): Result<Unit> = runCatching {
        val requestId = "${myUid}_${targetUid}"
        db.collection(COLLECTION_REQUESTS).document(requestId)
            .set(
                mapOf(
                    "status" to "CANCELED",
                    "updatedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
            .await()
    }

    suspend fun acceptFriendRequest(
        db: FirebaseFirestore,
        myUid: String,
        myName: String,
        myPhoto: String?,
        myTitle: String?,
        otherUid: String,
        otherName: String,
        otherPhoto: String?,
        otherTitle: String?
    ): Result<Unit> = runCatching {
        val now = System.currentTimeMillis()
        val requestRef = db.collection(COLLECTION_REQUESTS).document("${otherUid}_${myUid}")
        // Solo se marca la solicitud como aceptada. Las fichas users/{a}/friends/{b} y
        // users/{b}/friends/{a} las crea el servidor (onFriendRequestWritten): las reglas ya no
        // dejan que el cliente las escriba, así nadie puede declararse amigo de otro por su cuenta.
        requestRef.set(
            mapOf(
                "status" to "ACCEPTED",
                "updatedAt" to now
            ),
            SetOptions.merge()
        ).await()
    }

    suspend fun rejectFriendRequest(
        db: FirebaseFirestore,
        myUid: String,
        otherUid: String
    ): Result<Unit> = runCatching {
        db.collection(COLLECTION_REQUESTS).document("${otherUid}_${myUid}")
            .set(
                mapOf(
                    "status" to "REJECTED",
                    "updatedAt" to System.currentTimeMillis()
                ),
                SetOptions.merge()
            )
            .await()
    }

    suspend fun removeFriend(
        db: FirebaseFirestore,
        myUid: String,
        otherUid: String
    ): Result<Unit> = runCatching {
        val myFriendRef = db.collection(COLLECTION_USERS).document(myUid)
            .collection(SUBCOLLECTION_FRIENDS).document(otherUid)
        val otherFriendRef = db.collection(COLLECTION_USERS).document(otherUid)
            .collection(SUBCOLLECTION_FRIENDS).document(myUid)
        val req1Ref = db.collection(COLLECTION_REQUESTS).document("${myUid}_${otherUid}")
        val req2Ref = db.collection(COLLECTION_REQUESTS).document("${otherUid}_${myUid}")

        try {
            val batch = db.batch()
            batch.delete(myFriendRef)
            batch.delete(otherFriendRef)
            batch.delete(req1Ref)
            batch.delete(req2Ref)
            batch.commit().await()
        } catch (_: Exception) {
            myFriendRef.delete().await()
            runCatching { req1Ref.delete().await() }
            runCatching { req2Ref.delete().await() }
        }
    }

    suspend fun followStore(
        db: FirebaseFirestore,
        buyerUid: String,
        buyerName: String,
        buyerPhoto: String?,
        storeId: String,
        storeName: String,
        storeLogoUrl: String?,
        businessType: String
    ): Result<Unit> = runCatching {
        if (buyerUid.isBlank() || storeId.isBlank() || buyerUid == storeId) {
            throw IllegalArgumentException(tr(com.gomezmart.app.R.string.c_datos_invalidos_para_seguir_tienda))
        }
        val now = System.currentTimeMillis()
        val followerRef = db.collection(COLLECTION_USERS).document(storeId)
            .collection(SUBCOLLECTION_FOLLOWERS).document(buyerUid)
        val followedStoreRef = db.collection(COLLECTION_USERS).document(buyerUid)
            .collection(SUBCOLLECTION_FOLLOWED_STORES).document(storeId)

        val followerData = mapOf(
            "uid" to buyerUid,
            "name" to buyerName.ifBlank { "Usuario GoMezMart" },
            "photoUrl" to (buyerPhoto ?: ""),
            "storeName" to storeName.ifBlank { "" },
            "businessType" to businessType.ifBlank { "PRODUCTS" },
            "followedAt" to now,
            "notifyUpdates" to true
        )
        val followedStoreData = mapOf(
            "storeId" to storeId,
            "storeName" to storeName.ifBlank { "Tienda GoMezMart" },
            "storeLogoUrl" to (storeLogoUrl ?: ""),
            "businessType" to businessType.ifBlank { "PRODUCTS" },
            "followedAt" to now
        )

        val batch = db.batch()
        batch.set(followerRef, followerData, SetOptions.merge())
        batch.set(followedStoreRef, followedStoreData, SetOptions.merge())
        batch.commit().await()

        runCatching {
            FirebaseMessaging.getInstance().subscribeToTopic("store_$storeId")
        }
    }

    suspend fun unfollowStore(
        db: FirebaseFirestore,
        buyerUid: String,
        storeId: String
    ): Result<Unit> = runCatching {
        if (buyerUid.isBlank() || storeId.isBlank()) return@runCatching
        val followerRef = db.collection(COLLECTION_USERS).document(storeId)
            .collection(SUBCOLLECTION_FOLLOWERS).document(buyerUid)
        val followedStoreRef = db.collection(COLLECTION_USERS).document(buyerUid)
            .collection(SUBCOLLECTION_FOLLOWED_STORES).document(storeId)

        val batch = db.batch()
        batch.delete(followerRef)
        batch.delete(followedStoreRef)
        batch.commit().await()

        runCatching {
            FirebaseMessaging.getInstance().unsubscribeFromTopic("store_$storeId")
        }
    }

    suspend fun publishStoreUpdate(
        db: FirebaseFirestore,
        storeId: String,
        storeName: String,
        storeLogoUrl: String?,
        storeType: String,
        type: String,
        title: String,
        message: String,
        productId: String? = null,
        productPrice: Double = 0.0,
        imageUrl: String? = null
    ): Result<StoreUpdate> = runCatching {
        if (storeId.isBlank() || title.isBlank()) {
            throw IllegalArgumentException(tr(com.gomezmart.app.R.string.c_tienda_o_titulo_invalido))
        }
        val now = System.currentTimeMillis()
        val updateRef = db.collection(COLLECTION_USERS).document(storeId)
            .collection(SUBCOLLECTION_UPDATES).document()
        val updateObj = StoreUpdate(
            id = updateRef.id,
            storeId = storeId,
            storeName = storeName.ifBlank { "Tienda GoMezMart" },
            storeLogoUrl = storeLogoUrl,
            storeType = storeType.ifBlank { "PRODUCTS" },
            type = type,
            title = title.trim(),
            message = message.trim(),
            productId = productId,
            productPrice = productPrice,
            imageUrl = imageUrl,
            createdAt = now
        )
        updateRef.set(updateObj).await()

        FcmHelper.sendTopicPushNotification(
            topic = "store_$storeId",
            title = "🔔 ${updateObj.storeName}: ${updateObj.title}",
            message = updateObj.message.ifBlank { tr(com.gomezmart.app.R.string.c_tiene_una_nueva_novedad_disponible) },
            storeId = storeId,
            storeName = updateObj.storeName,
            storeType = updateObj.storeType
        )
        updateObj
    }

    suspend fun fetchFollowedStoresData(
        db: FirebaseFirestore,
        buyerUid: String
    ): Pair<Set<String>, List<StoreUpdate>> = coroutineScope {
        if (buyerUid.isBlank()) return@coroutineScope Pair(emptySet(), emptyList())
        val followedSnap = runCatching {
            db.collection(COLLECTION_USERS).document(buyerUid)
                .collection(SUBCOLLECTION_FOLLOWED_STORES)
                .get().await()
        }.getOrNull() ?: return@coroutineScope Pair(emptySet(), emptyList())

        val followedIds = followedSnap.documents.mapNotNull { doc ->
            doc.getString("storeId")?.takeIf { it.isNotBlank() } ?: doc.id.takeIf { it.isNotBlank() }
        }.toSet()

        if (followedIds.isEmpty()) return@coroutineScope Pair(emptySet(), emptyList())

        val results = followedIds.take(25).map { sId ->
            async {
                val settingsSnap = runCatching {
                    com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, sId)
                        .get().await()
                }.getOrNull()

                val publishedTypes = settingsSnap?.documents
                    ?.filter { doc ->
                        val rawOnline = doc.get("is_online")
                        when (rawOnline) {
                            is Boolean -> rawOnline
                            is String -> rawOnline.equals("true", ignoreCase = true)
                            else -> false
                        }
                    }
                    ?.map { doc ->
                        (doc.getString("business_type") ?: doc.id).uppercase(java.util.Locale.ROOT)
                    }
                    ?.toSet()
                    ?: emptySet()

                if (publishedTypes.isEmpty()) {
                    return@async Pair<String?, List<StoreUpdate>>(null, emptyList())
                }

                val storeUpdates = runCatching {
                    db.collection(COLLECTION_USERS).document(sId)
                        .collection(SUBCOLLECTION_UPDATES)
                        .orderBy("createdAt", Query.Direction.DESCENDING)
                        .limit(5)
                        .get().await()
                        .documents.mapNotNull { d ->
                            d.toObject(StoreUpdate::class.java)?.let { u ->
                                if (u.id.isBlank()) u.copy(id = d.id) else u
                            }
                        }
                        .filter { u ->
                            val uType = u.storeType.uppercase(java.util.Locale.ROOT)
                            uType.isBlank() ||
                                publishedTypes.contains(uType) ||
                                (uType == "PRODUCTS" && publishedTypes.contains("BUSINESS"))
                        }
                }.getOrDefault(emptyList())

                Pair(sId, storeUpdates)
            }
        }.awaitAll()

        val publishedFollowedIds = results.mapNotNull { it.first }.toSet()
        val updates = results.flatMap { it.second }.sortedByDescending { it.createdAt }

        Pair(publishedFollowedIds, updates)
    }
}
