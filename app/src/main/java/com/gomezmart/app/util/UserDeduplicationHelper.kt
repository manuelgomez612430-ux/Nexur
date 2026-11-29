package com.gomezmart.app.util

import com.gomezmart.app.data.DirectChat
import com.gomezmart.app.data.FriendProfile
import com.google.firebase.Timestamp
import java.text.Normalizer
import java.util.Locale

object UserDeduplicationHelper {

    private val GENERIC_NAMES = setOf(
        "usuario", "amigo", "comprador", "vendedor", "cliente", "invitado", "user", "guest"
    )

    /**
     * Limpia sufijos o etiquetas de roles entre paréntesis (ej: "(Admin)", "(Comprador)").
     */
    fun cleanDisplayName(name: String?): String {
        if (name.isNullOrBlank()) return ""
        return name.replace(Regex("\\s*\\((admin|dueño|dueno|vendedor|comprador|guest|invitado)\\)\\s*", RegexOption.IGNORE_CASE), "").trim()
    }

    /**
     * Normaliza un nombre quitando tildes, roles entre paréntesis, espacios redundantes y pasando a minúsculas.
     */
    fun normalizePersonName(name: String?): String {
        if (name.isNullOrBlank()) return ""
        val clean = cleanDisplayName(name).lowercase(Locale.ROOT)
        val nfd = Normalizer.normalize(clean, Normalizer.Form.NFD)
        return Regex("\\p{InCombiningDiacriticalMarks}+").replace(nfd, "").replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Determina si dos referencias representan la misma cuenta de usuario.
     *
     * REGLA DE IDENTIDAD ESTRICTA:
     * - Si ambos registros tienen `uid` distinto, son CUENTAS DISTINTAS (nunca se fusionan ni se
     *   ocultan por compartir nombre, apellido o prefijo; dos personas reales pueden llamarse igual).
     * - Solo se fusionan cuando comparten el mismo `uid`, o cuando alguno carece de `uid` y
     *   coinciden en email exacto o teléfono normalizado.
     */
    fun isSamePerson(
        uid1: String,
        name1: String?,
        email1: String? = null,
        phone1: String? = null,
        uid2: String,
        name2: String?,
        email2: String? = null,
        phone2: String? = null
    ): Boolean {
        if (uid1.isNotBlank() && uid2.isNotBlank()) {
            return uid1 == uid2
        }

        val em1 = email1?.trim()?.lowercase(Locale.ROOT) ?: ""
        val em2 = email2?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (em1.isNotEmpty() && em2.isNotEmpty() && em1 == em2) {
            return true
        }

        val ph1 = phone1?.filter { it.isDigit() } ?: ""
        val ph2 = phone2?.filter { it.isDigit() } ?: ""
        if (ph1.isNotEmpty() && ph2.isNotEmpty() && (ph1 == ph2 || (ph1.length >= 7 && ph2.length >= 7 && (ph1.endsWith(ph2) || ph2.endsWith(ph1))))) {
            return true
        }

        val n1 = normalizePersonName(name1)
        val n2 = normalizePersonName(name2)
        if (n1.isEmpty() || n2.isEmpty()) return false
        if (n1 in GENERIC_NAMES || n2 in GENERIC_NAMES || n1.length < 3) return false
        return n1 == n2
    }

    /**
     * Obtiene el timestamp en milisegundos de un DirectChat.
     */
    fun getChatTimestamp(chat: DirectChat): Long {
        return when (val t = chat.lastMessageTime) {
            is Timestamp -> t.toDate().time
            is Long -> t
            is Number -> t.toLong()
            else -> 0L
        }
    }

    /**
     * Deduplica la lista de chats activos para evitar que un mismo usuario aparezca múltiples veces.
     */
    fun deduplicateChats(chats: List<DirectChat>, myUid: String): List<DirectChat> {
        val result = mutableListOf<DirectChat>()

        for (chat in chats) {
            // El chat oficial de comunicados siempre se preserva único
            if (chat.id == "SYSTEM_ANNOUNCEMENTS_CHAT") {
                val existingSys = result.indexOfFirst { it.id == "SYSTEM_ANNOUNCEMENTS_CHAT" }
                if (existingSys < 0) result.add(chat)
                continue
            }

            val otherUid = chat.participants.firstOrNull { it != myUid } ?: chat.participants.lastOrNull() ?: ""
            if (otherUid.isEmpty()) continue

            val name = chat.participantNames[otherUid] ?: ""
            val email = chat.participantEmails[otherUid] ?: ""
            val phone = chat.participantPhones[otherUid] ?: ""
            val photo = chat.participantPhotos[otherUid] ?: ""

            val existingIndex = result.indexOfFirst { existing ->
                if (existing.id == "SYSTEM_ANNOUNCEMENTS_CHAT") return@indexOfFirst false
                val exUid = existing.participants.firstOrNull { it != myUid } ?: existing.participants.lastOrNull() ?: ""
                val exName = existing.participantNames[exUid] ?: ""
                val exEmail = existing.participantEmails[exUid] ?: ""
                val exPhone = existing.participantPhones[exUid] ?: ""

                isSamePerson(
                    uid1 = exUid, name1 = exName, email1 = exEmail, phone1 = exPhone,
                    uid2 = otherUid, name2 = name, email2 = email, phone2 = phone
                )
            }

            if (existingIndex < 0) {
                result.add(chat)
            } else {
                val existing = result[existingIndex]
                val exUid = existing.participants.firstOrNull { it != myUid } ?: existing.participants.lastOrNull() ?: ""
                val exPhoto = existing.participantPhotos[exUid] ?: ""

                val existingTs = getChatTimestamp(existing)
                val newTs = getChatTimestamp(chat)

                // Conservar como primario el chat con mensaje más reciente
                val primaryChat = if (newTs >= existingTs) chat else existing
                val secondaryChat = if (newTs >= existingTs) existing else chat

                val bestPhoto = when {
                    photo.isNotBlank() -> photo
                    exPhoto.isNotBlank() -> exPhoto
                    else -> ""
                }

                val primaryOtherUid = primaryChat.participants.firstOrNull { it != myUid } ?: ""
                val bestPhotos = primaryChat.participantPhotos.toMutableMap()
                if (bestPhoto.isNotBlank() && primaryOtherUid.isNotEmpty()) {
                    bestPhotos[primaryOtherUid] = bestPhoto
                }

                val bestNames = primaryChat.participantNames.toMutableMap()
                val currentPrimaryName = primaryChat.participantNames[primaryOtherUid] ?: ""
                bestNames[primaryOtherUid] = cleanDisplayName(currentPrimaryName)

                // Sumar conteo de no leídos
                val mergedUnread = primaryChat.unreadCount.toMutableMap()
                val unread1 = (primaryChat.unreadCount[myUid] as? Number)?.toInt() ?: 0
                val unread2 = (secondaryChat.unreadCount[myUid] as? Number)?.toInt() ?: 0
                if (unread1 + unread2 > 0) {
                    mergedUnread[myUid] = (unread1 + unread2).toLong()
                }

                val mergedChat = primaryChat.copy(
                    participantNames = bestNames,
                    participantPhotos = bestPhotos,
                    unreadCount = mergedUnread
                )
                result[existingIndex] = mergedChat
            }
        }

        return result
    }

    /**
     * Deduplica lista de perfiles de amigos.
     */
    fun deduplicateFriends(friends: List<FriendProfile>): List<FriendProfile> {
        val result = mutableListOf<FriendProfile>()
        for (f in friends) {
            val idx = result.indexOfFirst { ex ->
                isSamePerson(
                    uid1 = ex.uid, name1 = ex.name, email1 = null, phone1 = null,
                    uid2 = f.uid, name2 = f.name, email2 = null, phone2 = null
                )
            }
            if (idx < 0) {
                result.add(f.copy(name = cleanDisplayName(f.name)))
            } else {
                val ex = result[idx]
                // Preferir el que tenga foto de perfil o nombre más limpio
                val bestPhoto = if (!f.photoUrl.isNullOrBlank()) f.photoUrl else ex.photoUrl
                val bestName = when {
                    !f.photoUrl.isNullOrBlank() && f.name.isNotBlank() -> cleanDisplayName(f.name)
                    else -> ex.name
                }
                result[idx] = ex.copy(
                    name = bestName,
                    photoUrl = bestPhoto
                )
            }
        }
        return result
    }
}
