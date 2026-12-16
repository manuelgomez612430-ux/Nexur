package com.gomezmart.app.pos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Almacén local persistente de fotos para productos vendidos "sin registro" (sin inventario).
 * - Guarda copias comprimidas en `filesDir/unregistered_pos_photos/`.
 * - Vincula cada nombre normalizado (`PosCatalogFilter.normalize`) a su foto local en SharedPreferences.
 * - Cero migraciones de Room ni cambios de esquema.
 */
object PosUnregisteredPhotoStore {

    private const val PREFS_NAME = "UnregisteredPosPhotos"
    private const val DIR_NAME = "unregistered_pos_photos"
    private const val MAX_DIM_PX = 720

    private fun photoDir(context: Context): File {
        return File(context.applicationContext.filesDir, DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    private fun keyFor(productName: String): String {
        val norm = PosCatalogFilter.normalize(productName)
        if (norm.isEmpty() || norm == "venta rapida" || norm == "varios") return ""
        return norm
    }

    private fun safeFileName(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return "unreg_$hex.jpg"
    }

    fun getPhotoPath(context: Context, productName: String): String? {
        val key = keyFor(productName)
        if (key.isEmpty()) return null
        val path = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, null)
            ?.trim()
            .orEmpty()
        if (path.isEmpty()) return null
        val file = File(path)
        return if (file.exists() && file.length() > 0L) file.absolutePath else null
    }

    fun createTempCameraFile(context: Context): File {
        val dir = photoDir(context)
        return File(dir, "tmp_cam_${System.currentTimeMillis()}.jpg")
    }

    /**
     * Comprime una imagen desde [uri] a un JPEG liviano dentro de `filesDir/unregistered_pos_photos/`.
     * Si [productName] es válido, la deja vinculada automáticamente en el historial.
     */
    fun savePhotoFromUri(context: Context, uri: Uri, productName: String? = null): String? {
        val appCtx = context.applicationContext
        val bitmap = decodeScaledBitmap(appCtx, uri) ?: return null
        return try {
            val key = productName?.let { keyFor(it) }.orEmpty()
            val fileName = if (key.isNotEmpty()) {
                safeFileName(key)
            } else {
                "draft_${System.currentTimeMillis()}.jpg"
            }
            val dest = File(photoDir(appCtx), fileName)
            FileOutputStream(dest).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            if (key.isNotEmpty()) {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(key, dest.absolutePath)
                    .apply()
            }
            dest.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Vincula una foto local ya guardada ([photoPath]) al nombre final del producto vendido sin registro.
     */
    fun bindPhotoToName(context: Context, photoPath: String?, productName: String): String? {
        val cleanPath = photoPath?.trim().orEmpty()
        if (cleanPath.isEmpty()) return null
        val srcFile = File(cleanPath)
        if (!srcFile.exists() || srcFile.length() == 0L) return null

        val key = keyFor(productName)
        if (key.isEmpty()) return srcFile.absolutePath

        val appCtx = context.applicationContext
        val target = File(photoDir(appCtx), safeFileName(key))
        val finalPath = if (srcFile.absolutePath == target.absolutePath) {
            target.absolutePath
        } else {
            runCatching {
                srcFile.copyTo(target, overwrite = true)
                if (srcFile.name.startsWith("tmp_cam_") || srcFile.name.startsWith("draft_")) {
                    srcFile.delete()
                }
                target.absolutePath
            }.getOrElse { srcFile.absolutePath }
        }

        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, finalPath)
            .apply()
        return finalPath
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val origW = bounds.outWidth
            val origH = bounds.outHeight
            if (origW <= 0 || origH <= 0) return null

            var sample = 1
            while (max(origW / sample, origH / sample) > MAX_DIM_PX * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null

            val maxSide = max(decoded.width, decoded.height)
            if (maxSide <= MAX_DIM_PX) {
                decoded
            } else {
                val scale = MAX_DIM_PX.toFloat() / maxSide.toFloat()
                val tw = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                val th = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, tw, th, true)
                if (scaled !== decoded) decoded.recycle()
                scaled
            }
        } catch (_: Exception) {
            null
        }
    }
}
