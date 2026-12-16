package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Environment
import android.util.Base64
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cliente HTTP autenticado para la Cloud Function `generateProductStudioPhotos`.
 * Envía de 1 a 3 fotos reales de referencia del producto (optimizadas <= 1024px) y guarda
 * localmente las 3 perspectivas comerciales generadas por IA (Producto y Caja, Solo Producto y
 * Otra Perspectiva) recortadas al formato canónico (`1:1` o `16:9`).
 */
object ProductAiPhotoStudioClient {

    private const val TAG = "ProductAiPhotoStudio"
    private const val ENDPOINT_URL =
        "https://us-central1-naxor-9d571.cloudfunctions.net/generateProductStudioPhotos"

    data class GeneratedVariant(
        val id: String,
        val label: String,
        val subtitle: String,
        val localFilePath: String,
        val sourceFilePath: String? = null
    )

    /** Saldo de créditos IA que devuelve el servidor tras cobrar o al rechazar por saldo. */
    data class WalletInfo(
        val planCredits: Int,
        val purchasedCredits: Int,
        val total: Int,
        /** Créditos ganados con anuncios (servidor ≥ admobRewardCallback). */
        val rewardCredits: Int = 0
    )

    sealed class StudioResult {
        data class Success(
            val variants: List<GeneratedVariant>,
            /** 1 crédito por foto lograda (máx. 3). */
            val creditsCharged: Int = 0,
            val wallet: WalletInfo? = null
        ) : StudioResult()
        /** 402 INSUFFICIENT_CREDITS: abrir la tienda de créditos sin perder las fotos elegidas. */
        data class InsufficientCredits(val message: String, val wallet: WalletInfo? = null) : StudioResult()
        /** 403 PRO_REQUIRED: ofrecer Pro y dejar el recorte manual. */
        data class ProRequired(val message: String) : StudioResult()
        /** 429 DAILY_LIMIT: tope anti-ráfaga de generaciones por día (no reintentar hoy). */
        data class DailyLimit(val message: String) : StudioResult()
        /** 401: sesión inválida o expirada. */
        data class SessionInvalid(val message: String) : StudioResult()
        /** Errores recuperables (red, 5xx, 429 por ráfaga, respuesta vacía). */
        data class Error(val message: String, val retryable: Boolean = true) : StudioResult()
    }

    private data class HttpReply(val code: Int, val json: JSONObject?)

    private const val ANALYSIS_URL =
        "https://us-central1-naxor-9d571.cloudfunctions.net/analyzeProductPhoto"

    /** Lo que la IA reconoce del producto a partir de sus fotos (para llenar el formulario). */
    data class ProductAnalysis(
        val productName: String,
        val brand: String = "",
        val model: String = "",
        val category: String = "",
        val description: String = "",
        val priceMinPen: Double = 0.0,
        val priceMaxPen: Double = 0.0,
        val priceSuggestedPen: Double = 0.0,
        /** PRODUCT_ONLY, BOX_ONLY o PRODUCT_AND_BOX. */
        val packaging: String = "PRODUCT_ONLY",
        val visualDetails: String = "",
        val visibleTexts: List<String> = emptyList(),
        val confidence: Double = 0.0
    ) {
        val isBoxOnly: Boolean get() = packaging == "BOX_ONLY"
        val hasPrice: Boolean get() = priceSuggestedPen > 0.0
    }

    sealed class AnalysisResult {
        data class Success(val analysis: ProductAnalysis) : AnalysisResult()
        data class Failure(val message: String) : AnalysisResult()
    }

    internal fun parseAnalysis(json: JSONObject?): ProductAnalysis? {
        if (json == null) return null
        val name = json.optString("productName").trim()
        if (name.length < 3) return null
        val texts = json.optJSONArray("visibleTexts")
        return ProductAnalysis(
            productName = name,
            brand = json.optString("brand").trim(),
            model = json.optString("model").trim(),
            category = json.optString("category").trim(),
            description = json.optString("description").trim(),
            priceMinPen = json.optDouble("priceMinPen", 0.0).takeIf { it.isFinite() } ?: 0.0,
            priceMaxPen = json.optDouble("priceMaxPen", 0.0).takeIf { it.isFinite() } ?: 0.0,
            priceSuggestedPen = json.optDouble("priceSuggestedPen", 0.0).takeIf { it.isFinite() } ?: 0.0,
            packaging = json.optString("packaging", "PRODUCT_ONLY").ifBlank { "PRODUCT_ONLY" },
            visualDetails = json.optString("visualDetails").trim(),
            visibleTexts = (0 until (texts?.length() ?: 0)).mapNotNull { i -> texts?.optString(i)?.trim()?.takeIf { it.isNotEmpty() } },
            confidence = json.optDouble("confidence", 0.0).takeIf { it.isFinite() } ?: 0.0
        )
    }

    private fun ProductAnalysis.toProductInfoJson(): JSONObject = JSONObject().apply {
        put("brand", brand)
        put("model", model)
        put("description", description)
        put("visualDetails", visualDetails)
        put("packaging", packaging)
        put("visibleTexts", JSONArray().apply { visibleTexts.forEach { put(it) } })
    }

    /**
     * Reconoce el producto (nombre, marca, modelo, categoría, descripción, precio estimado y si solo
     * se ve la caja). No cuesta créditos; el servidor limita a 30 por día.
     */
    suspend fun analyzeProduct(
        sourceFiles: List<File>,
        productName: String = "",
        category: String = ""
    ): AnalysisResult = withContext(Dispatchers.IO) {
        try {
            val user = FirebaseAuth.getInstance().currentUser
                ?: return@withContext AnalysisResult.Failure(tr(com.gomezmart.app.R.string.c_inicia_sesion_para_usar_el_estudio))
            val files = sourceFiles.filter { it.exists() && it.length() > 0L }.take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
            if (files.isEmpty()) return@withContext AnalysisResult.Failure(tr(com.gomezmart.app.R.string.c_no_se_encontro_la_foto_del))
            val encoded = files.mapNotNull { encodeOptimizedBase64(it, maxDim = 768) }
            if (encoded.isEmpty()) return@withContext AnalysisResult.Failure(tr(com.gomezmart.app.R.string.c_no_se_pudo_procesar_la_foto))
            val payload = JSONObject().apply {
                put("images", JSONArray().apply {
                    encoded.forEach { b64 -> put(JSONObject().put("base64", b64).put("mimeType", "image/jpeg")) }
                })
                put("productName", productName.trim())
                put("category", category.trim())
            }
            var token = runCatching { user.getIdToken(false).await()?.token }.getOrNull()
                ?: return@withContext AnalysisResult.Failure(tr(com.gomezmart.app.R.string.c_no_se_pudo_verificar_tu_sesion))
            var reply = postJson(token, payload, ANALYSIS_URL, readTimeoutMs = 60_000)
            if (reply.code == 401) {
                token = runCatching { user.getIdToken(true).await()?.token }.getOrNull() ?: token
                reply = postJson(token, payload, ANALYSIS_URL, readTimeoutMs = 60_000)
            }
            val analysis = if (reply.code in 200..299) parseAnalysis(reply.json?.optJSONObject("analysis")) else null
            if (analysis != null) {
                AnalysisResult.Success(analysis)
            } else {
                AnalysisResult.Failure(
                    reply.json?.optString("error")?.takeIf { it.isNotBlank() }
                        ?: tr(com.gomezmart.app.R.string.c_no_pudimos_reconocer_el_producto_esta)
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Análisis de producto falló: ${e.message}")
            AnalysisResult.Failure(tr(com.gomezmart.app.R.string.c_sin_conexion_con_el_estudio_ia))
        }
    }

    /** Traduce el código HTTP y el cuerpo de error a un resultado con mensaje amable. */
    internal fun mapErrorReply(code: Int, json: JSONObject?): StudioResult {
        val mapped = mapErrorCode(
            code = code,
            serverCode = json?.optString("code").orEmpty(),
            serverMsg = json?.optString("error")?.takeIf { it.isNotBlank() }
        )
        return if (mapped is StudioResult.InsufficientCredits) {
            mapped.copy(wallet = parseWallet(json?.optJSONObject("wallet")))
        } else mapped
    }

    internal fun parseWallet(w: JSONObject?): WalletInfo? {
        if (w == null || !w.has("total")) return null
        return WalletInfo(
            planCredits = w.optInt("planCredits", 0),
            purchasedCredits = w.optInt("purchasedCredits", 0),
            total = w.optInt("total", 0),
            rewardCredits = w.optInt("rewardCredits", 0)
        )
    }

    /** Versión pura sin org.json para pruebas unitarias en JVM. */
    internal fun mapErrorCode(code: Int, serverCode: String, serverMsg: String?): StudioResult {
        return when {
            code == 401 -> StudioResult.SessionInvalid(
                tr(com.gomezmart.app.R.string.c_tu_sesion_expiro_cierra_sesion_y)
            )
            code == 402 || serverCode == "INSUFFICIENT_CREDITS" -> StudioResult.InsufficientCredits(
                serverMsg ?: tr(com.gomezmart.app.R.string.c_necesitas_3_creditos_ia_para_generar)
            )
            code == 403 && serverCode == "PRO_REQUIRED" -> StudioResult.ProRequired(
                serverMsg ?: tr(com.gomezmart.app.R.string.c_el_estudio_fotografico_ia_esta_disponibl)
            )
            code == 503 && serverCode == "CREDITS_UNAVAILABLE" -> StudioResult.Error(
                serverMsg ?: tr(com.gomezmart.app.R.string.c_no_pudimos_verificar_tus_creditos_intent)
            )
            code == 403 -> StudioResult.Error(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_usar_el), retryable = false)
            code == 429 && serverCode == "DAILY_LIMIT" -> StudioResult.DailyLimit(
                serverMsg ?: tr(com.gomezmart.app.R.string.c_llegaste_al_tope_de_generaciones_del)
            )
            code == 429 -> StudioResult.Error(tr(com.gomezmart.app.R.string.c_vas_muy_rapido_espera_unos_segundos))
            code == 400 || code == 413 -> StudioResult.Error(
                serverMsg ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_usar_esta_foto),
                retryable = false
            )
            code >= 500 -> StudioResult.Error(
                tr(com.gomezmart.app.R.string.c_el_estudio_de_nexi_tuvo_un)
            )
            else -> StudioResult.Error(tr(com.gomezmart.app.R.string.c_no_se_pudieron_generar_las_fotos, code))
        }
    }

    /**
     * Normaliza la lista de imágenes codificadas: descarta vacías y limita al máximo permitido (3).
     */
    internal fun normalizeEncodedReferenceImages(encodedImages: List<String>): List<String> =
        encodedImages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)

    /**
     * Construye los datos del request (testeable en JVM sin depender de org.json):
     * envía de 1 a 3 fotos de referencia (`images`) y conserva `imageBase64` con la primera foto
     * para retrocompatibilidad con versiones previas del servidor.
     */
    internal fun buildRequestPayloadMap(
        encodedImages: List<String>,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat
    ): Map<String, Any> {
        val limited = normalizeEncodedReferenceImages(encodedImages)
        require(limited.isNotEmpty()) { tr(com.gomezmart.app.R.string.c_se_requiere_al_menos_1_imagen) }
        return mapOf(
            "imageBase64" to limited.first(),
            "mimeType" to "image/jpeg",
            "images" to limited.map { b64 -> mapOf("base64" to b64, "mimeType" to "image/jpeg") },
            "productName" to productName.trim(),
            "category" to category.trim().ifEmpty { "General" },
            "aspectRatio" to format.code
        )
    }

    private fun buildRequestPayload(
        encodedImages: List<String>,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat
    ): JSONObject {
        val data = buildRequestPayloadMap(encodedImages, productName, category, format)
        val limited = normalizeEncodedReferenceImages(encodedImages)
        val imagesArray = JSONArray().apply {
            limited.forEach { b64 ->
                put(
                    JSONObject().apply {
                        put("base64", b64)
                        put("mimeType", "image/jpeg")
                    }
                )
            }
        }
        return JSONObject().apply {
            put("imageBase64", data["imageBase64"])
            put("mimeType", data["mimeType"])
            put("images", imagesArray)
            put("productName", data["productName"])
            put("category", data["category"])
            put("aspectRatio", data["aspectRatio"])
        }
    }

    private suspend fun postJson(
        idToken: String,
        payload: JSONObject,
        url: String = ENDPOINT_URL,
        readTimeoutMs: Int = 95_000
    ): HttpReply {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $idToken")
        }
        AppCheckHeaderHelper.attachHeader(conn)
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
    ): StudioResult = generateThreeCommercialVariants(
        context = context,
        sourceFiles = listOf(sourceFile),
        productName = productName,
        category = category,
        format = format
    )

    suspend fun generateThreeCommercialVariants(
        context: Context,
        sourceFiles: List<File>,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat,
        /** 1 a 3 fotos (1 crédito por foto lograda). */
        photoCount: Int = 3,
        /** Datos del análisis: marca, modelo, textos y si solo se ve la caja (fotos más fieles). */
        productInfo: ProductAnalysis? = null
    ): StudioResult = withContext(Dispatchers.IO) {
        try {
            val user = FirebaseAuth.getInstance().currentUser
                ?: return@withContext StudioResult.Error(
                    tr(com.gomezmart.app.R.string.c_inicia_sesion_con_tu_cuenta_para)
                )

            val validFiles = sourceFiles
                .filter { it.exists() && it.length() > 0L }
                .take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
            if (validFiles.isEmpty()) {
                return@withContext StudioResult.Error(tr(com.gomezmart.app.R.string.c_no_se_encontro_ninguna_foto_base))
            }

            val idToken = runCatching { user.getIdToken(false).await()?.token }.getOrNull()
            if (idToken.isNullOrBlank()) {
                return@withContext StudioResult.SessionInvalid(tr(com.gomezmart.app.R.string.c_no_se_pudo_verificar_tu_sesion_2))
            }

            // 768px mantiene legibilidad de etiquetas/marcas y reduce peso + tokens de entrada.
            val encodedImages = validFiles.mapNotNull { encodeOptimizedBase64(it, maxDim = 768) }
            if (encodedImages.isEmpty()) {
                return@withContext StudioResult.Error(tr(com.gomezmart.app.R.string.c_no_se_pudieron_procesar_las_fotos), retryable = false)
            }

            val payload = buildRequestPayload(
                encodedImages = encodedImages,
                productName = productName,
                category = category,
                format = format
            ).apply {
                put("photoCount", photoCount.coerceIn(1, 3))
                productInfo?.let { put("productInfo", it.toProductInfoJson()) }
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
                    StudioResult.Error(tr(com.gomezmart.app.R.string.c_la_ia_no_devolvio_imagenes_esta))
                } else {
                    mapErrorReply(code, json)
                }
            }

            val variantsArray = json.optJSONArray("variants")
            if (variantsArray == null || variantsArray.length() == 0) {
                return@withContext StudioResult.Error(tr(com.gomezmart.app.R.string.c_la_ia_no_devolvio_imagenes_esta))
            }

            val walletInfo = parseWallet(json.optJSONObject("wallet"))
            val creditsCharged = json.optInt("creditsCharged", 0)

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

                val originalRef = validFiles.getOrNull(i) ?: validFiles.first()
                results.add(
                    GeneratedVariant(
                        id = id,
                        label = label,
                        subtitle = subtitle,
                        localFilePath = savedFile.absolutePath,
                        sourceFilePath = originalRef.absolutePath
                    )
                )
            }

            if (results.isEmpty()) {
                StudioResult.Error(tr(com.gomezmart.app.R.string.c_no_se_pudieron_guardar_las_imagenes))
            } else {
                StudioResult.Success(results, creditsCharged, walletInfo)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error en Estudio Fotográfico IA: ${e.message}", e)
            StudioResult.Error(tr(com.gomezmart.app.R.string.c_error_de_conexion_con_el_estudio))
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Sin memoria procesando imágenes IA")
            StudioResult.Error(tr(com.gomezmart.app.R.string.c_el_telefono_se_quedo_sin_memoria))
        }
    }

    private fun encodeOptimizedBase64(file: File, maxDim: Int = 768): String? {
        return try {
            val raw = BitmapSampling.decodeFile(file.absolutePath, maxDim) ?: return null
            val oriented = applyExifOrientation(raw, file)
            if (oriented !== raw) raw.recycle()
            val scaled = if (oriented.width > maxDim || oriented.height > maxDim) {
                val ratio = oriented.width.toFloat() / oriented.height.toFloat()
                val (w, h) = if (ratio > 1f) {
                    maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
                } else {
                    (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
                }
                Bitmap.createScaledBitmap(oriented, w, h, true)
            } else {
                oriented
            }
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            if (scaled !== oriented) scaled.recycle()
            oriented.recycle()
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Error codificando imagen base: ${e.message}")
            null
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, file: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }

    /**
     * Garantiza que cualquier imagen generada por IA salga EXACTAMENTE en la relación de aspecto
     * seleccionada (`1:1` o `16:9`) y resolución óptima antes de aplicarse al producto.
     *
     * Si el servidor devuelve otra proporción (p. ej. cuadrada cuando se pidió 16:9), la imagen se
     * encaja completa sobre fondo blanco en lugar de recortarla: un recorte al centro cortaba la
     * parte de arriba y de abajo del producto. Las variantes ya se piden con fondo blanco.
     */
    private fun decodeAndNormalizeToAspectRatio(
        base64: String,
        targetFile: File,
        format: ProductMarketplacePolicy.CardFormat
    ): File? {
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val outW = format.outputWidth
            val outH = format.outputHeight
            val src = BitmapSampling.decodeByteArray(bytes, maxOf(outW, outH)) ?: return null
            val targetRatio = outW.toFloat() / outH.toFloat()
            val srcRatio = src.width.toFloat() / src.height.toFloat()

            val finalBitmap = if (kotlin.math.abs(srcRatio - targetRatio) > 0.03f) {
                val scale = minOf(outW.toFloat() / src.width, outH.toFloat() / src.height)
                val drawW = (src.width * scale).toInt().coerceIn(1, outW)
                val drawH = (src.height * scale).toInt().coerceIn(1, outH)
                val left = (outW - drawW) / 2
                val top = (outH - drawH) / 2
                Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { canvasBitmap ->
                    val canvas = android.graphics.Canvas(canvasBitmap)
                    canvas.drawColor(android.graphics.Color.WHITE)
                    canvas.drawBitmap(
                        src,
                        null,
                        android.graphics.Rect(left, top, left + drawW, top + drawH),
                        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                    )
                }
            } else if (src.width != outW || src.height != outH) {
                // Salida exacta del formato del producto: 1080x1080 (1:1) o 1600x900 (16:9).
                Bitmap.createScaledBitmap(src, outW, outH, true)
            } else {
                src
            }

            FileOutputStream(targetFile).use { fos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            if (finalBitmap !== src) finalBitmap.recycle()
            src.recycle()
            targetFile
        } catch (e: Exception) {
            Log.e(TAG, "Error decodificando variante IA: ${e.message}")
            null
        }
    }
}
