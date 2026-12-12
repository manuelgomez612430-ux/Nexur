package com.gomezmart.app.accountswitch

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifra el secreto de cada llave de "Cambiar de cuenta" con una clave AES-256 que vive dentro del
 * Android Keystore de este teléfono (no se puede exportar). Si la clave se pierde (p. ej. se borró
 * la pantalla de bloqueo en algunos equipos), [decrypt] devuelve null y esa cuenta pide iniciar
 * sesión de nuevo: nunca se cae la app.
 */
object AccountSwitchSecretBox {

    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "gomezmart_account_switch_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    data class Sealed(val cipherB64: String, val ivB64: String)

    @Synchronized
    private fun key(createIfMissing: Boolean): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!createIfMissing) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun encrypt(plain: String): Sealed? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(createIfMissing = true))
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Sealed(
            cipherB64 = Base64.encodeToString(sealed, Base64.NO_WRAP),
            ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        )
    } catch (_: Exception) {
        null
    }

    fun decrypt(cipherB64: String, ivB64: String): String? = try {
        val key = key(createIfMissing = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, Base64.decode(ivB64, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }
}
