package com.gomezmart.app.util

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Utilidad pura para serializar, alternar y formatear reacciones de mensajes de chat
 * así como vistas previas de citas (respuestas).
 */
object ChatMessageReactionsHelper {

    val QUICK_REACTIONS = listOf("❤️", "😂", "😮", "😢", "🙏", "👍")
    val EXTRA_REACTIONS = listOf("🔥", "😍", "🎉", "👏", "💯", "🥰", "😎", "🤝", "🙌", "✨", "👌", "🤔")

    private val gson = Gson()

    fun parseReactions(json: String?): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        if (json.isNullOrBlank()) return result
        try {
            val element = JsonParser.parseString(json)
            if (element != null && element.isJsonObject) {
                val obj = element.asJsonObject
                for ((rawKey, rawVal) in obj.entrySet()) {
                    val uid = rawKey.trim()
                    val emoji = if (rawVal != null && rawVal.isJsonPrimitive) rawVal.asString.trim() else ""
                    if (uid.isNotEmpty() && emoji.isNotEmpty()) {
                        result[uid] = emoji
                    }
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun serializeReactions(map: Map<String, String>): String {
        if (map.isEmpty()) return ""
        val obj = JsonObject()
        map.forEach { (uid, emoji) ->
            val cleanUid = uid.trim()
            val cleanEmoji = emoji.trim()
            if (cleanUid.isNotEmpty() && cleanEmoji.isNotEmpty()) {
                obj.addProperty(cleanUid, cleanEmoji)
            }
        }
        return if (obj.size() == 0) "" else gson.toJson(obj)
    }

    /**
     * Alterna la reacción de [userId]:
     * - Si ya tenía el mismo [emoji], la elimina y devuelve `appliedEmoji = ""`.
     * - Si no tenía o tenía otro, la establece y devuelve `appliedEmoji = emoji`.
     */
    fun toggleReaction(currentJson: String?, userId: String, emoji: String): Pair<String, String> {
        val cleanUid = userId.trim()
        val cleanEmoji = emoji.trim()
        if (cleanUid.isEmpty()) return (currentJson ?: "") to ""
        val map = parseReactions(currentJson)
        val existing = map[cleanUid]
        val applied = if (existing == cleanEmoji || cleanEmoji.isEmpty()) {
            map.remove(cleanUid)
            ""
        } else {
            map[cleanUid] = cleanEmoji
            cleanEmoji
        }
        return serializeReactions(map) to applied
    }

    /** Aplica una reacción recibida desde otro usuario (vacío = eliminó su reacción). */
    fun applyRemoteReaction(currentJson: String?, userId: String, emoji: String): String {
        val cleanUid = userId.trim()
        val cleanEmoji = emoji.trim()
        if (cleanUid.isEmpty()) return currentJson ?: ""
        val map = parseReactions(currentJson)
        if (cleanEmoji.isEmpty()) {
            map.remove(cleanUid)
        } else {
            map[cleanUid] = cleanEmoji
        }
        return serializeReactions(map)
    }

    /**
     * Formatea la píldora compacta estilo WhatsApp:
     * - 1 reacción: "❤️"
     * - 2 distintas: "❤️ 😂"
     * - 2 iguales: "❤️ 2"
     * - Varias: emojis únicos (máx 3) + contador total
     */
    fun formatReactionPill(reactions: Map<String, String>): String {
        if (reactions.isEmpty()) return ""
        val uniqueEmojis = LinkedHashSet<String>()
        reactions.values.forEach { e ->
            val clean = e.trim()
            if (clean.isNotEmpty()) uniqueEmojis.add(clean)
        }
        if (uniqueEmojis.isEmpty()) return ""
        val total = reactions.size
        val preview = uniqueEmojis.take(3).joinToString(" ")
        return if (total > uniqueEmojis.size || total > 2) "$preview $total" else preview
    }

    /** Genera texto breve para mostrar en el bloque de cita/respuesta o reenvío. */
    fun buildMessageSnippet(type: String, text: String): String {
        val clean = text.trim().replace("\n", " ")
        return when (type.uppercase()) {
            "IMAGE" -> "📷 Foto"
            "PRODUCT_CARD" -> if (clean.isNotEmpty()) "🛍️ $clean" else "🛍️ Producto"
            "ORDER_ALERT" -> if (clean.isNotEmpty()) "📦 $clean" else "📦 Pedido"
            else -> clean.ifEmpty { "Mensaje" }
        }
    }
}
