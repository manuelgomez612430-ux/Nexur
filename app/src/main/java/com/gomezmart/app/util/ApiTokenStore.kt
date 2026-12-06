package com.gomezmart.app.util

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Token de consultas RENIEC/SUNAT (apisperu.com) guardado cifrado en el teléfono.
 *
 * Antes se guardaba en texto plano en `BusinessPrefs/api_token`: cualquier copia de seguridad
 * del teléfono o un equipo con acceso root lo podía leer y gastar la cuenta del negocio.
 * Ahora se cifra con AES-GCM y una clave del Android Keystore que nunca sale del teléfono.
 * Si el valor no se puede descifrar (p. ej. tras restaurar una copia en otro teléfono, donde
 * la clave no existe), se borra y el negocio vuelve a pegar su token.
 */
object ApiTokenStore {
    private const val TAG = "ApiTokenStore"
    private const val PREFS = "BusinessPrefs"
    private const val LEGACY_KEY = "api_token"
    private const val ENC_KEY = "api_token_enc"
    private const val KEY_ALIAS = "gomezmart_api_token_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    @Volatile private var cached: String? = null

    /** Limpia el caché en memoria al cerrar sesión o cambiar de cuenta. */
    @Synchronized
    fun clearCache() {
        cached = null
    }

    /** Token guardado, o "" si no hay. Migra (cifra y borra) el valor antiguo en texto plano. */
    @Synchronized
    fun get(context: Context): String {
        cached?.let { return it }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val legacy = prefs.getString(LEGACY_KEY, null)
        if (legacy != null) {
            val token = legacy.trim()
            if (token.isEmpty() || save(context, token)) {
                prefs.edit().remove(LEGACY_KEY).apply()
            }
            cached = token
            return token
        }

        val stored = prefs.getString(ENC_KEY, null) ?: return "".also { cached = it }
        val token = decrypt(stored)
        if (token == null) {
            prefs.edit().remove(ENC_KEY).apply()
            cached = ""
            return ""
        }
        cached = token
        return token
    }

    /** Guarda el token cifrado ("" lo borra). Devuelve false si el cifrado falló. */
    @Synchronized
    fun save(context: Context, token: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val clean = token.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(ENC_KEY).remove(LEGACY_KEY).apply()
            cached = ""
            return true
        }
        val encrypted = encrypt(clean) ?: return false
        prefs.edit().putString(ENC_KEY, encrypted).remove(LEGACY_KEY).apply()
        cached = clean
        return true
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv + body, Base64.NO_WRAP)
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo cifrar el token: ${e.message}")
        null
    }

    private fun decrypt(encoded: String): String? = try {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        if (all.size <= IV_BYTES) null else {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(TAG_BITS, all.copyOfRange(0, IV_BYTES))
            )
            String(cipher.doFinal(all.copyOfRange(IV_BYTES, all.size)), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo descifrar el token: ${e.message}")
        null
    }
}
