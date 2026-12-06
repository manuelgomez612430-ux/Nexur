package com.gomezmart.app.util

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Almacena y verifica el PIN de seguridad del negocio usando PBKDF2WithHmacSHA256 con salt aleatorio
 * en lugar de guardarlo en texto plano en `BusinessPrefs/user_pin`.
 *
 * Migra de forma transparente cualquier PIN heredado en texto plano al verificarse o cargarse.
 */
object SecurityPinStore {
    private const val PREFS = "BusinessPrefs"
    private const val LEGACY_KEY = "user_pin"
    private const val HASH_KEY = "user_pin_hash"
    /** PBKDF2 con HMAC-SHA256 (Android 8+). */
    private const val PREFIX = "pbkdf2v1:"
    /** PBKDF2 con HMAC-SHA1: Android 7 (API 24-25) no trae la variante SHA256. */
    private const val PREFIX_SHA1 = "pbkdf2s1v1:"
    private const val ALG_SHA256 = "PBKDF2WithHmacSHA256"
    private const val ALG_SHA1 = "PBKDF2WithHmacSHA1"
    private const val ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BITS = 256

    fun hasPin(context: Context): Boolean {
        migrateLegacyIfNeeded(context)
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !prefs.getString(HASH_KEY, null).isNullOrBlank() ||
            !prefs.getString(LEGACY_KEY, null).isNullOrBlank()
    }

    /** Quita el PIN (cifrado y antiguo). */
    fun clearPin(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(HASH_KEY).remove(LEGACY_KEY).apply()
    }

    fun migrateLegacyIfNeeded(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val legacy = prefs.getString(LEGACY_KEY, null) ?: return
        val cleaned = legacy.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(LEGACY_KEY).apply()
            return
        }
        if (prefs.getString(HASH_KEY, null).isNullOrBlank()) {
            // Si no se puede cifrar (no debería pasar), se conserva el PIN antiguo: nunca cerrar la app.
            val hashed = runCatching { hashPin(cleaned) }.getOrNull() ?: return
            prefs.edit().putString(HASH_KEY, hashed).remove(LEGACY_KEY).apply()
        } else {
            prefs.edit().remove(LEGACY_KEY).apply()
        }
    }

    fun savePin(context: Context, rawPin: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cleaned = rawPin.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(HASH_KEY).remove(LEGACY_KEY).apply()
            return
        }
        val hashed = hashPin(cleaned)
        prefs.edit().putString(HASH_KEY, hashed).remove(LEGACY_KEY).apply()
    }

    fun verifyPin(context: Context, candidate: String): Boolean {
        migrateLegacyIfNeeded(context)
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(HASH_KEY, null)?.trim().orEmpty()
        if (stored.isEmpty()) {
            // Migración fallida: comparar con el PIN antiguo en texto plano.
            val legacy = prefs.getString(LEGACY_KEY, null)?.trim().orEmpty()
            return legacy.isEmpty() || MessageDigest.isEqual(legacy.toByteArray(), candidate.trim().toByteArray())
        }
        return verifyHash(candidate.trim(), stored)
    }

    internal fun hashPin(pin: String): String = hashPinWith(pin, useSha256 = isAvailable(ALG_SHA256))

    internal fun hashPinWith(pin: String, useSha256: Boolean): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return if (useSha256) {
            "$PREFIX${toHex(salt)}:${toHex(derive(pin, salt, ALG_SHA256))}"
        } else {
            "$PREFIX_SHA1${toHex(salt)}:${toHex(derive(pin, salt, ALG_SHA1))}"
        }
    }

    internal fun verifyHash(candidate: String, stored: String): Boolean {
        val (body, algorithm) = when {
            stored.startsWith(PREFIX_SHA1) -> stored.removePrefix(PREFIX_SHA1) to ALG_SHA1
            stored.startsWith(PREFIX) -> stored.removePrefix(PREFIX) to ALG_SHA256
            else -> return false
        }
        val parts = body.split(":")
        if (parts.size != 2) return false
        return try {
            val salt = fromHex(parts[0]) ?: return false
            val expected = fromHex(parts[1]) ?: return false
            val actual = derive(candidate, salt, algorithm)
            MessageDigest.isEqual(actual, expected)
        } catch (_: Exception) {
            false
        }
    }

    private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun isAvailable(algorithm: String): Boolean =
        runCatching { SecretKeyFactory.getInstance(algorithm) }.isSuccess

    private fun derive(pin: String, salt: ByteArray, algorithm: String): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
