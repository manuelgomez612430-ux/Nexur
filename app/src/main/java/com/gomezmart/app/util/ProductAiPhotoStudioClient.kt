package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.Base64
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente HTTP autenticado para la Cloud Function `generateProductStudioPhotos`.
 * Envía la foto real del producto (optimizada <= 1024px) y guarda localmente las 3
 * variantes comerciales fieles recortadas al formato canónico (`1:1` o `16:9`).
 */
object ProductAiPhotoStudioClient {

    private const val TAG = "ProductAiPhotoStudio"
    private const val ENDPOINT_URL =
        "https://us-central1-naxor-9d571.cloudfunctions.net/generateProductStudioPhotos"

    data class GeneratedVariant(
        val id: String,
        val label: String,
        val subtitle: String,
        val localFilePath: String
    )

    sealed class StudioResult {
        data class Success(val variants: List<GeneratedVariant>) : StudioResult()
        /** 403 PRO_REQUIRED: ofrecer Pro y dejar el recorte manual. */
        data class ProRequired(val message: String) : StudioResult()
        /** 429 DAILY_LIMIT: cupo diario agotado (no tiene sentido reintentar hoy). */
        data class DailyLimit(val message: String) : StudioResult()
        /** 401: sesión inválida o expirada. */
        data class SessionInvalid(val message: String) : StudioResult()
        /** Errores recuperables (red, 5xx, 429 por ráfaga, respuesta vacía). */
        data class Error(val message: String, val retryable: Boolean = true) : StudioResult()
    }

    private data class HttpReply(val code: Int, val json: JSONObject?)

    /** Traduce el código HTTP y el cuerpo de error a un resultado con mensaje amable. */
    internal fun mapErrorReply(code: Int, json: JSONObject?): StudioResult {
        val serverCode = json?.optString("code").orEmpty()
        val serverMsg = json?.optString("error")?.takeIf { it.isNotBlank() }
        return when {
            code == 401 -> StudioResult.SessionInvalid(
                "Tu sesión expiró. Cierra sesión y vuelve a entrar para usar el Estudio IA."
            )
            code == 403 && serverCode == "PRO_REQUIRED" -> StudioResult.ProRequired(
                serverMsg ?: "El Estudio Fotográfico IA está disponible en Plan Profesional y Empresarial."
            )
            code == 403 -> StudioResult.Error("No tienes permiso para usar el Estudio IA en este momento.", retryable = false)
            code == 429 && serverCode == "DAILY_LIMIT" -> StudioResult.DailyLimit(
                "Llegaste al límite diario del Estudio IA. Mañana tendrás nuevas generaciones; mientras tanto puedes recortar tus fotos manualmente."
            )
            code == 429 -> StudioResult.Error("Vas muy rápido 😅 Espera unos segundos e inténtalo de nuevo.")
            code == 400 || code == 413 -> StudioResult.Error(
                serverMsg ?: "No se pudo usar esta foto. Prueba con otra o recórtala de nuevo.",
                retryable = false
            )
            code >= 500 -> StudioResult.Error(
                "El estudio de Nexi tuvo un problema en el servidor. Inténtalo de nuevo en un momento."
            )
            else -> StudioResult.Error("No se pudieron generar las fotos IA (código $code).")
        }
    }

    private fun postJson(idToken: String, payload: JSONObject): HttpReply {
        val conn = (URL(ENDPOINT_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 70_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $idToken")
        }
        try {
            conn.outputStream.use { os -> os.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return HttpReply(code, runCatching { JSONObject(rawBody) }.getOrNull())
        } finally {
            conn.disconnect()
        }
    }

    suspend fun generateThreeCommercialVariants(
        context: Context,
        sourceFile: File,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat
    ): StudioResult = withContext(Dispatchers.IO) {
        try {
            val user = FirebaseAuth.getInstance().currentUser
                ?: return@withContext StudioResult.Error(
                    "Inicia sesión con tu cuenta para usar el Estudio Fotográfico IA."
                )

            if (!sourceFile.exists()) {
                return@withContext StudioResult.Error("No se encontró la foto base del producto.")
            }

            val idToken = runCatching { user.getIdToken(false).await()?.token }.getOrNull()
            if (idToken.isNullOrBlank()) {
                return@withContext StudioResult.SessionInvalid("No se pudo verificar tu sesión. Vuelve a iniciar sesión.")
            }

            val encodedImage = encodeOptimizedBase64(sourceFile)
                ?: return@withContext StudioResult.Error("No se pudo procesar la foto seleccionada.", retryable = false)

            val payload = JSONObject().apply {
                put("imageBase64", encodedImage)
                put("mimeType", "image/jpeg")
                put("productName", productName.trim())
                put("category", category.trim().ifEmpty { "General" })
                put("aspectRatio", format.code)
            }

            var reply = postJson(idToken, payload)
            if (reply.code == 401) {
                // Token vencido en caché: se fuerza la renovación una sola vez.
                val fresh = runCatching { user.getIdToken(true).await()?.token }.getOrNull()
                if (!fresh.isNullOrBlank()) reply = postJson(fresh, payload)
            }

            val code = reply.code
            val json = reply.json
            if (code !in 200..299 || json?.optBoolean("ok", false) != true) {
                return@withContext if (code in 200..299) {
                    StudioResult.Error("La IA no devolvió imágenes esta vez. Intenta de nuevo.")
                } else {
                    mapErrorReply(code, json)
                }
            }

            val variantsArray = json.optJSONArray("variants")
            if (variantsArray == null || variantsArray.length() == 0) {
                return@withContext StudioResult.Error("La IA no devolvió imágenes esta vez. Intenta de nuevo.")
            }

            val outDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val results = mutableListOf<GeneratedVariant>()
            val ts = System.currentTimeMillis()

            for (i in 0 until variantsArray.length()) {
                val item = variantsArray.optJSONObject(i) ?: continue
                val id = item.optString("id", "variant_$i")
                val label = item.optString("label", "Opción ${i + 1}")
                val subtitle = item.optString("subtitle", "Foto comercial IA")
                val b64 = item.optString("base64", "")
                if (b64.isBlank()) continue

                val savedFile = decodeAndNormalizeToAspectRatio(
                    base64 = b64,
                    targetFile = File(outDir, "prod_ai_${ts}_$i.jpg"),
                    format = format
                ) ?: continue

                results.add(
                    GeneratedVariant(
                        id = id,
                        label = label,
                        subtitle = subtitle,
                        localFilePath = savedFile.absolutePath
                    )
                )
            }

            if (results.isEmpty()) {
                StudioResult.Error("No se pudieron guardar las imágenes generadas.")
            } else {
                StudioResult.Success(results)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error en Estudio Fotográfico IA: ${e.message}", e)
            StudioResult.Error("Error de conexión con el Estudio IA. Revisa tu internet e inténtalo otra vez.")
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Sin memoria procesando imágenes IA")
            StudioResult.Error("El teléfono se quedó sin memoria procesando las fotos. Cierra otras apps e intenta de nuevo.")
        }
    }

    private fun encodeOptimizedBase64(file: File): String? {
        return try {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            val maxDim = 1024
            val scaled = if (bitmap.width > maxDim || bitmap.height > maxDim) {
                val ratio = bitmap.width.toFloat() / bitmap.height.toFloat()
                val (w, h) = if (ratio > 1f) {
                    maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
                } else {
                    (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
                }
                Bitmap.createScaledBitmap(bitmap, w, h, true)
            } else {
                bitmap
            }
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 84, baos)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Error codificando imagen base: ${e.message}")
            null
        }
    }

    /**
     * Garantiza que cualquier imagen generada por IA salga EXACTAMENTE en la relación de aspecto
     * seleccionada (`1:1` o `16:9`) y resolución óptima antes de aplicarse al producto.
     */
    private fun decodeAndNormalizeToAspectRatio(
        base64: String,
        targetFile: File,
        format: ProductMarketplacePolicy.CardFormat
    ): File? {
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val targetRatio = format.aspectX.toFloat() / format.aspectY.toFloat()
            val srcRatio = src.width.toFloat() / src.height.toFloat()

            val cropped = if (kotlin.math.abs(srcRatio - targetRatio) > 0.03f) {
                if (srcRatio > targetRatio) {
                    val newW = (src.height * targetRatio).toInt().coerceIn(1, src.width)
                    val x = ((src.width - newW) / 2).coerceAtLeast(0)
                    Bitmap.createBitmap(src, x, 0, newW, src.height)
                } else {
                    val newH = (src.width / targetRatio).toInt().coerceIn(1, src.height)
                    val y = ((src.height - newH) / 2).coerceAtLeast(0)
                    Bitmap.createBitmap(src, 0, y, src.width, newH)
                }
            } else {
                src
            }

            // Salida exacta del formato del producto: 1080x1080 (1:1) o 1600x900 (16:9).
            val finalBitmap = if (cropped.width != format.outputWidth || cropped.height != format.outputHeight) {
                Bitmap.createScaledBitmap(cropped, format.outputWidth, format.outputHeight, true)
            } else {
                cropped
            }

            FileOutputStream(targetFile).use { fos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            if (finalBitmap !== cropped) finalBitmap.recycle()
            if (cropped !== src) cropped.recycle()
            src.recycle()
            targetFile
        } catch (e: Exception) {
            Log.e(TAG, "Error decodificando variante IA: ${e.message}")
            null
        }
    }
}
