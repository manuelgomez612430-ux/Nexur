package com.gomezmart.app.accountswitch

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Una cuenta guardada en este teléfono para "Cambiar de cuenta".
 *
 * No hay contraseña: solo [keyId] (público) y el secreto de la llave cifrado con Android Keystore
 * ([secretCipher] + [secretIv], en Base64). Sin la clave del Keystore de ESTE teléfono el secreto no
 * se puede leer, así que copiar este archivo a otro equipo no sirve para entrar.
 */
data class SavedAccount(
    val uid: String,
    val name: String,
    val email: String,
    val photoUrl: String,
    val keyId: String,
    val secretCipher: String,
    val secretIv: String,
    val addedAt: Long,
    val lastUsedAt: Long
) {
    /** Tiene una llave guardada (si no, al tocarla se pide iniciar sesión de nuevo). */
    val hasKey: Boolean get() = keyId.isNotBlank() && secretCipher.isNotBlank() && secretIv.isNotBlank()

    /** Nombre para mostrar: el nombre, o el correo si no hay nombre. */
    val displayName: String get() = name.ifBlank { email.ifBlank { "Cuenta" } }
}

/**
 * Lista de cuentas guardadas: lectura/escritura en JSON y reglas de orden. Pura (sin Android), con
 * la API de árbol de Gson (sin reflexión, segura con R8).
 */
object SavedAccountList {

    /** Máximo de cuentas en un teléfono (el servidor guarda hasta 10 llaves por cuenta). */
    const val MAX_ACCOUNTS = 5

    fun decode(raw: String?): List<SavedAccount> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JsonParser.parseString(raw).asJsonArray
            array.mapNotNull { element ->
                runCatching {
                    val o = element.asJsonObject
                    SavedAccount(
                        uid = o.str("uid"),
                        name = o.str("name"),
                        email = o.str("email"),
                        photoUrl = o.str("photoUrl"),
                        keyId = o.str("keyId"),
                        secretCipher = o.str("secretCipher"),
                        secretIv = o.str("secretIv"),
                        addedAt = o.long("addedAt"),
                        lastUsedAt = o.long("lastUsedAt")
                    )
                }.getOrNull()?.takeIf { it.uid.isNotBlank() }
            }.distinctBy { it.uid }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encode(accounts: List<SavedAccount>): String {
        val array = JsonArray()
        accounts.forEach { a ->
            array.add(JsonObject().apply {
                addProperty("uid", a.uid)
                addProperty("name", a.name)
                addProperty("email", a.email)
                addProperty("photoUrl", a.photoUrl)
                addProperty("keyId", a.keyId)
                addProperty("secretCipher", a.secretCipher)
                addProperty("secretIv", a.secretIv)
                addProperty("addedAt", a.addedAt)
                addProperty("lastUsedAt", a.lastUsedAt)
            })
        }
        return array.toString()
    }

    /**
     * Inserta o actualiza por uid. Si [account] trae datos vacíos (nombre, foto, llave) se conservan
     * los que ya había. Si se pasa del máximo, sale la cuenta usada hace más tiempo (nunca [keepUid]).
     */
    fun upsert(list: List<SavedAccount>, account: SavedAccount, keepUid: String? = account.uid): List<SavedAccount> {
        val existing = list.firstOrNull { it.uid == account.uid }
        val merged = if (existing == null) account else account.copy(
            name = account.name.ifBlank { existing.name },
            email = account.email.ifBlank { existing.email },
            photoUrl = account.photoUrl.ifBlank { existing.photoUrl },
            keyId = account.keyId.ifBlank { existing.keyId },
            secretCipher = if (account.keyId.isBlank()) existing.secretCipher else account.secretCipher,
            secretIv = if (account.keyId.isBlank()) existing.secretIv else account.secretIv,
            addedAt = if (existing.addedAt > 0) existing.addedAt else account.addedAt
        )
        val others = list.filter { it.uid != account.uid }
        var result = others + merged
        while (result.size > MAX_ACCOUNTS) {
            val oldest = result.filter { it.uid != keepUid }.minByOrNull { it.lastUsedAt } ?: break
            result = result.filter { it.uid != oldest.uid }
        }
        return result
    }

    fun remove(list: List<SavedAccount>, uid: String): List<SavedAccount> = list.filter { it.uid != uid }

    /** Para mostrar: la cuenta activa primero y luego la usada más recientemente. */
    fun ordered(list: List<SavedAccount>, activeUid: String?): List<SavedAccount> =
        list.sortedWith(
            compareByDescending<SavedAccount> { it.uid == activeUid }
                .thenByDescending { it.lastUsedAt }
                .thenBy { it.displayName.lowercase() }
        )

    /** Cuántas cuentas se pueden agregar todavía. */
    fun canAddMore(list: List<SavedAccount>): Boolean = list.size < MAX_ACCOUNTS

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { !it.isJsonNull }?.asString.orEmpty()

    private fun JsonObject.long(key: String): Long =
        get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asLong }.getOrNull() } ?: 0L
}
