package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ChatMediaStorageHelper {

    private const val TAG = "ChatMediaStorage"
    private const val ROOT_DIR = "chat_media"

    private fun safeSegment(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
    }

    fun getUserMediaRoot(context: Context, ownerUid: String): File {
        val dir = File(context.filesDir, "$ROOT_DIR/${safeSegment(ownerUid)}")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getChatMediaDir(context: Context, ownerUid: String, chatId: String): File {
        val dir = File(getUserMediaRoot(context, ownerUid), safeSegment(chatId))
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getLocalMediaFile(context: Context, ownerUid: String, chatId: String, messageId: String): File {
        return File(getChatMediaDir(context, ownerUid, chatId), "${safeSegment(messageId)}.webp")
    }

    /**
     * Comprime y guarda una imagen local dentro del almacenamiento privado de la app (`filesDir/chat_media`).
     */
    suspend fun saveCompressedOutgoingImage(
        context: Context,
        ownerUid: String,
        chatId: String,
        messageId: String,
        sourceFile: File
    ): File = withContext(Dispatchers.IO) {
        val target = getLocalMediaFile(context, ownerUid, chatId, messageId)
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
            var sampleSize = 1
            val maxDim = 1280
            while (bounds.outWidth / sampleSize / 2 >= maxDim && bounds.outHeight / sampleSize / 2 >= maxDim) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts)
            if (bitmap != null) {
                val w = bitmap.width
                val h = bitmap.height
                val scaled = if (w > maxDim || h > maxDim) {
                    val ratio = w.toFloat() / h.toFloat()
                    val (nw, nh) = if (ratio > 1f) maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
                    else (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
                    Bitmap.createScaledBitmap(bitmap, nw, nh, true).also {
                        if (it !== bitmap) bitmap.recycle()
                    }
                } else {
                    bitmap
                }

                val baos = ByteArrayOutputStream()
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                var quality = 80
                scaled.compress(fmt, quality, baos)
                while (baos.size() > 180_000 && quality > 45) {
                    baos.reset()
                    quality -= 10
                    scaled.compress(fmt, quality, baos)
                }
                scaled.recycle()
                FileOutputStream(target).use { it.write(baos.toByteArray()) }
                return@withContext target
            }
        } catch (e: Exception) {
            Log.w(TAG, "Fallo compresión local, copiando original: ${e.message}")
        }
        sourceFile.copyTo(target, overwrite = true)
        target
    }

    private const val ALLOWED_MEDIA_HOST = "gohjlkcwzduxqntrhlgv.supabase.co"
    private const val MAX_REMOTE_MEDIA_BYTES = 10L * 1024L * 1024L

    /**
     * Descarga una imagen remota (URL HTTPS oficial de Supabase Storage o Data URI) a `filesDir/chat_media`.
     * Bloquea redirecciones, hosts no autorizados y payloads mayores a 10 MB.
     */
    suspend fun downloadRemoteImageToLocal(
        context: Context,
        ownerUid: String,
        chatId: String,
        messageId: String,
        remoteUrl: String
    ): File? = withContext(Dispatchers.IO) {
        if (remoteUrl.isBlank()) return@withContext null
        val target = getLocalMediaFile(context, ownerUid, chatId, messageId)
        if (target.exists() && target.length() > 0L) return@withContext target

        return@withContext try {
            if (remoteUrl.startsWith("data:image/", ignoreCase = true)) {
                val base64Part = remoteUrl.substringAfter("base64,", "")
                if (base64Part.isBlank() || base64Part.length > 14_000_000) return@withContext null
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                if (bytes.size > MAX_REMOTE_MEDIA_BYTES) return@withContext null
                FileOutputStream(target).use { it.write(bytes) }
                target
            } else {
                val parsed = URL(remoteUrl)
                if (!parsed.protocol.equals("https", ignoreCase = true) ||
                    !parsed.host.equals(ALLOWED_MEDIA_HOST, ignoreCase = true)
                ) {
                    Log.w(TAG, "URL de media bloqueada por esquema/host no autorizado")
                    return@withContext null
                }
                val conn = (parsed.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    instanceFollowRedirects = false
                }
                try {
                    conn.connect()
                    if (conn.responseCode in 200..299) {
                        val contentLength = conn.contentLengthLong
                        if (contentLength > MAX_REMOTE_MEDIA_BYTES) {
                            Log.w(TAG, "Media remota excede límite de 10 MB ($contentLength bytes)")
                            return@withContext null
                        }
                        var totalRead = 0L
                        val buffer = ByteArray(8192)
                        conn.inputStream.use { input ->
                            FileOutputStream(target).use { output ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    totalRead += read
                                    if (totalRead > MAX_REMOTE_MEDIA_BYTES) {
                                        throw IllegalStateException(tr(com.gomezmart.app.R.string.c_media_remota_excedio_10_mb_durante))
                                    }
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                        if (target.exists() && target.length() > 0L) target else null
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error descargando media a almacenamiento local: ${e.message}")
            if (target.exists()) target.delete()
            null
        }
    }

    fun deleteMediaForChat(context: Context, ownerUid: String, chatId: String) {
        try {
            val dir = getChatMediaDir(context, ownerUid, chatId)
            if (dir.exists()) dir.deleteRecursively()
        } catch (e: Exception) {
            Log.w(TAG, "Error eliminando carpeta media del chat: ${e.message}")
        }
    }

    fun deleteAllMediaForOwner(context: Context, ownerUid: String) {
        try {
            val dir = getUserMediaRoot(context, ownerUid)
            if (dir.exists()) dir.deleteRecursively()
        } catch (e: Exception) {
            Log.w(TAG, "Error eliminando toda la media de chats: ${e.message}")
        }
    }

    fun calculateTotalMediaBytes(context: Context, ownerUid: String): Long {
        return try {
            val dir = getUserMediaRoot(context, ownerUid)
            if (!dir.exists()) return 0L
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } catch (_: Exception) {
            0L
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1024.0 -> String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
            mb >= 1.0 -> String.format(java.util.Locale.US, "%.1f MB", mb)
            else -> String.format(java.util.Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        }
    }
}
