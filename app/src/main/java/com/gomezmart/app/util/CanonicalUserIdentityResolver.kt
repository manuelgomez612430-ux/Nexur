package com.gomezmart.app.util

import com.google.firebase.firestore.DocumentSnapshot

/**
 * Motor Canónico Único (SSOT) para resolución y normalización de nombres de usuario
 * en toda la App Android (Comunidad, Mensajes, Amigos, Header de Chat, Tarjeta de Perfil y Sync).
 *
 * Reglas invariantes:
 * 1. En `user_directory/{uid}` (proyección pública mantenida por backend):
 *    `displayName` -> `name` -> `user_full_name` -> `fullName`.
 * 2. En `users/{uid}` y `users/{uid}/profile/info` (documento de escritura):
 *    `name` -> `user_full_name` -> `fullName` -> `displayName`.
 *    (Jamás permitir que un `displayName` legacy obsoleto pise una edición reciente en `name`.)
 * 3. Al escribir un nombre válido en `users/{uid}`, se sincronizan atómicamente los 4 alias
 *    (`name`, `user_full_name`, `displayName`, `fullName`) para eliminar split-brain entre versiones.
 * 4. Para mostrar a un contacto (peer): `user_directory` prevalece sobre `users/{uid}` y ambos
 *    prevalecen sobre cualquier caché secundaria (`local_chats.otherName`, `chat_inbox.senderName`,
 *    `friends/{uid}.name`), evitando además que nombres de tienda reemplacen al nombre de persona.
 */
object CanonicalUserIdentityResolver {

    private val EXTRA_PLACEHOLDER_NAMES = setOf(
        "amigo",
        "chat",
        "contacto",
        "cliente",
        "comprador",
        "vendedor",
        "sin nombre",
        "invitado",
        "user",
        "guest"
    )

    fun isUsablePersonName(raw: String?): Boolean {
        val clean = UserDeduplicationHelper.cleanDisplayName(raw)
        if (clean.length < 2) return false
        if (SessionManager.isPlaceholderName(clean)) return false
        if (clean.lowercase() in EXTRA_PLACEHOLDER_NAMES) return false
        return true
    }

    fun looksLikeStoreNameForTitle(candidateName: String?, title: String?): Boolean {
        val cleanName = UserDeduplicationHelper.cleanDisplayName(candidateName)
        val cleanTitle = title?.trim().orEmpty()
        if (cleanName.isBlank() || cleanTitle.isBlank()) return false
        return cleanTitle.equals("Dueño de $cleanName", ignoreCase = true) ||
            cleanTitle.equals("Administrador de $cleanName", ignoreCase = true) ||
            cleanTitle.equals("Colaborador en $cleanName", ignoreCase = true)
    }

    fun resolveFromDirectoryFields(
        displayName: String? = null,
        name: String? = null,
        userFullName: String? = null,
        fullName: String? = null
    ): String {
        return pickFirstValid(displayName, name, userFullName, fullName)
    }

    fun resolveFromUserFields(
        name: String? = null,
        userFullName: String? = null,
        fullName: String? = null,
        displayName: String? = null
    ): String {
        return pickFirstValid(name, userFullName, fullName, displayName)
    }

    fun resolveFromDirectoryDocument(doc: DocumentSnapshot?): String {
        if (doc == null || !doc.exists()) return ""
        return resolveFromDirectoryFields(
            displayName = doc.getString("displayName"),
            name = doc.getString("name"),
            userFullName = doc.getString("user_full_name"),
            fullName = doc.getString("fullName")
        )
    }

    fun resolveFromUserDocument(doc: DocumentSnapshot?): String {
        if (doc == null || !doc.exists()) return ""
        return resolveFromUserFields(
            name = doc.getString("name"),
            userFullName = doc.getString("user_full_name"),
            fullName = doc.getString("fullName"),
            displayName = doc.getString("displayName")
        )
    }

    fun resolveFromMap(data: Map<String, Any?>?, isDirectoryDoc: Boolean): String {
        if (data.isNullOrEmpty()) return ""
        return if (isDirectoryDoc) {
            resolveFromDirectoryFields(
                displayName = data["displayName"] as? String,
                name = data["name"] as? String,
                userFullName = data["user_full_name"] as? String,
                fullName = data["fullName"] as? String
            )
        } else {
            resolveFromUserFields(
                name = data["name"] as? String,
                userFullName = data["user_full_name"] as? String,
                fullName = data["fullName"] as? String,
                displayName = data["displayName"] as? String
            )
        }
    }

    /**
     * Resuelve el nombre definitivo a mostrar para un contacto (peer) combinando fuentes
     * por orden estricto de autoridad:
     * 1. `directoryName` (`user_directory` / Room `directory_users`)
     * 2. `userRootName` (`users/{uid}`)
     * 3. `fallbackName` (`local_chats.otherName`, `chat_inbox.senderName`, `friends/{uid}.name`, Intent extra)
     */
    fun resolveBestPeerName(
        directoryName: String? = null,
        userRootName: String? = null,
        fallbackName: String? = null,
        title: String? = null,
        defaultFallback: String = "Usuario"
    ): String {
        val ordered = listOf(directoryName, userRootName, fallbackName)
        // 1ª pasada: preferir nombres reales de persona que NO coincidan con el nombre de tienda del rol
        for (raw in ordered) {
            val clean = UserDeduplicationHelper.cleanDisplayName(raw)
            if (isUsablePersonName(clean) && !looksLikeStoreNameForTitle(clean, title)) {
                return clean
            }
        }
        // 2ª pasada: cualquier nombre usable no placeholder
        for (raw in ordered) {
            val clean = UserDeduplicationHelper.cleanDisplayName(raw)
            if (isUsablePersonName(clean)) {
                return clean
            }
        }
        // 3ª pasada: cualquier texto no vacío
        for (raw in ordered) {
            val clean = UserDeduplicationHelper.cleanDisplayName(raw)
            if (clean.isNotBlank()) return clean
        }
        return defaultFallback
    }

    /**
     * Construye el bloque atómico de los 4 campos de nombre canónicos para escribir en `users/{uid}`
     * y `users/{uid}/profile/info`, eliminando divergencias entre campos legacy y actuales.
     */
    fun buildCanonicalNameFields(rawName: String?): Map<String, Any> {
        val clean = UserDeduplicationHelper.cleanDisplayName(rawName)
        if (!isUsablePersonName(clean)) return emptyMap()
        return linkedMapOf(
            "name" to clean,
            "user_full_name" to clean,
            "displayName" to clean,
            "fullName" to clean
        )
    }

    private fun pickFirstValid(vararg candidates: String?): String {
        for (raw in candidates) {
            val clean = UserDeduplicationHelper.cleanDisplayName(raw)
            if (isUsablePersonName(clean)) {
                return clean
            }
        }
        for (raw in candidates) {
            val clean = UserDeduplicationHelper.cleanDisplayName(raw)
            if (clean.isNotBlank()) {
                return clean
            }
        }
        return ""
    }
}
