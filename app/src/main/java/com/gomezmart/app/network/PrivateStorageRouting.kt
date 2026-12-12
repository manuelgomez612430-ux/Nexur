package com.gomezmart.app.network

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * Qué archivos de Storage son privados y cuánto dura el enlace firmado de cada uno.
 *
 * El bucket `gomezmart-imagenes-usuarios` es público: cualquiera con la URL descarga el archivo.
 * Eso está bien para el catálogo (productos, logos, portadas, perfiles), que se muestra a
 * invitados en el Mercado, pero no para fotos de chats, respaldos ni capturas de reportes.
 * Esos van al bucket PRIVADO `gomezmart-privado` (supabase/migrations/), y se comparten con un
 * enlace firmado que vence. Lógica pura: se prueba sin Supabase (PrivateStorageRoutingTest).
 */
object PrivateStorageRouting {

    /** Bucket privado (public = false). Hay que crearlo en Supabase antes de usarlo. */
    const val PRIVATE_BUCKET = "gomezmart-privado"

    /** Prefijos que nunca deberían ser descargables por URL pública. */
    val PRIVATE_PREFIXES: List<String> = listOf(
        "chat_backups/",
        "chat_images/",
        "temp_chat_media/",
        "reports/"
    )

    fun isPrivatePath(path: String): Boolean {
        val p = path.trim()
        return PRIVATE_PREFIXES.any { p.startsWith(it) }
    }

    /**
     * Vida del enlace firmado que se guarda en el mensaje o reporte:
     * - Fotos temporales del chat directo: 30 días, lo mismo que vive la copia en tránsito
     *   (ChatRelayManager.TEMP_TTL_MS); el destinatario la descarga y la borra antes.
     * - Fotos del chat de pedidos y capturas de reportes: 1 año (se ven desde el historial).
     * - Respaldos de chats: 1 hora; la app nunca usa ese enlace (descarga con su sesión).
     */
    fun signedUrlLifetime(path: String): Duration {
        val p = path.trim()
        return when {
            p.startsWith("temp_chat_media/") -> 30.days
            p.startsWith("chat_images/") -> 365.days
            p.startsWith("reports/") -> 365.days
            else -> 1.hours
        }
    }

    /**
     * ¿El error dice que el bucket privado todavía no está listo? (no existe, o existe sin
     * políticas y la seguridad por filas rechaza la subida). En ese caso la app vuelve a usar el
     * bucket público, como hasta ahora, y no lo reintenta en esta sesión.
     */
    fun isPrivateBucketNotReady(statusCode: Int?, message: String?): Boolean {
        val m = message.orEmpty().lowercase()
        if (m.contains("bucket not found") || m.contains("bucket_not_found")) return true
        if (m.contains("row-level security") || m.contains("row level security")) return true
        return statusCode == 404 && m.contains("bucket")
    }

}
