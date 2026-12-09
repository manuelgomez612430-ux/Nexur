package com.gomezmart.app.util

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Comunicados del sistema (lista de chats y chat "Sistema"). No necesitan llegar al segundo:
 * se leen una vez con get() acotado y se guardan en memoria, en vez de tener listeners vivos sobre
 * colecciones que crecen sin fin.
 *
 * Los campos `timestamp` vienen mezclados (número, Timestamp y texto en comunicados viejos), así que
 * los mensajes privados se piden por dos órdenes: `timestamp` (los que escribe la app) y `createdAt`
 * (los que escriben las Cloud Functions). Ninguna consulta necesita índice compuesto.
 */
object SystemAnnouncementsRepository {

    const val GLOBAL_LIMIT = 20L
    private const val PRIVATE_BY_TIMESTAMP_LIMIT = 30L
    private const val PRIVATE_BY_CREATED_LIMIT = 20L
    private const val DIRECT_LIMIT = 20L

    /** Máximo de antigüedad de la caché para la lista de chats. */
    const val LIST_MAX_AGE_MS = 10 * 60_000L
    /** Al abrir el chat del sistema se acepta poca antigüedad (el usuario quiere ver lo último). */
    const val CHAT_MAX_AGE_MS = 60_000L

    data class Snapshot(
        val global: List<DocumentSnapshot>,
        val private: List<DocumentSnapshot>,
        val direct: List<DocumentSnapshot>
    )

    private val mutex = Mutex()
    @Volatile private var cached: Snapshot? = null
    @Volatile private var cachedUid: String? = null
    @Volatile private var cachedAt = 0L

    /** Lo último que se leyó para este usuario, sin tocar la red. */
    fun peek(uid: String): Snapshot? = cached?.takeIf { cachedUid == uid }

    fun invalidate() { cachedAt = 0L }

    /**
     * @param uid vacío/"GUEST" = solo comunicados globales.
     * Si una consulta falla se conserva lo anterior de esa parte en vez de vaciarla.
     */
    suspend fun load(db: FirebaseFirestore, uid: String, maxAgeMs: Long): Snapshot = mutex.withLock {
        val now = System.currentTimeMillis()
        val prev = peek(uid)
        if (prev != null && now - cachedAt in 0 until maxAgeMs) return@withLock prev

        val canReadPrivate = uid.isNotBlank() && uid != "GUEST"
        val fresh = withContext(Dispatchers.IO) {
            coroutineScope {
                val global = async {
                    fetch(db.collection("app_messages").orderBy("timestamp", Query.Direction.DESCENDING).limit(GLOBAL_LIMIT))
                }
                val privByTs = async {
                    if (!canReadPrivate) emptyList() else fetch(
                        db.collection("users").document(uid).collection("messages")
                            .orderBy("timestamp", Query.Direction.DESCENDING).limit(PRIVATE_BY_TIMESTAMP_LIMIT)
                    )
                }
                val privByCreated = async {
                    if (!canReadPrivate) emptyList() else fetch(
                        db.collection("users").document(uid).collection("messages")
                            .orderBy("createdAt", Query.Direction.DESCENDING).limit(PRIVATE_BY_CREATED_LIMIT)
                    )
                }
                val direct = async {
                    fetch(
                        db.collection("direct_chats").document("SYSTEM_ANNOUNCEMENTS_CHAT").collection("messages")
                            .orderBy("timestamp", Query.Direction.DESCENDING).limit(DIRECT_LIMIT)
                    )
                }
                val g = global.await()
                val pTs = privByTs.await()
                val pCr = privByCreated.await()
                val d = direct.await()
                val private = if (pTs == null && pCr == null) null
                    else (pTs.orEmpty() + pCr.orEmpty()).distinctBy { it.id }
                Snapshot(
                    global = g ?: prev?.global.orEmpty(),
                    private = private ?: prev?.private.orEmpty(),
                    direct = d ?: prev?.direct.orEmpty()
                )
            }
        }
        cached = fresh
        cachedUid = uid
        cachedAt = now
        fresh
    }

    private suspend fun fetch(query: Query): List<DocumentSnapshot>? =
        runCatching { query.get().await().documents }.getOrNull()
}
