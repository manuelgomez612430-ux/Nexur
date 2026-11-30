package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Environment
import android.util.Log
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Estudio de fotos de producto que corre 100 % en el teléfono (sin costo por imagen).
 *
 * 1. ML Kit Subject Segmentation recorta el producto del fondo (modelo gratuito de Google Play Services).
 * 2. El recorte se coloca, sin modificar sus píxeles, sobre 3 fondos comerciales:
 *    Estudio limpio (blanco), Vitrina (degradado con reflejo) y Escena (pared + mesa con sombra).
 *
 * Como el producto no se regenera, el logo, las letras y los colores salen idénticos a la foto real.
 * `variation` cambia la paleta de Vitrina y Escena para el botón "Regenerar".
 */
object ProductLocalPhotoStudio {

    private const val TAG = "ProductLocalStudio"
    private const val MAX_INPUT_DIM = 1280
    private const val ALPHA_THRESHOLD = 24

    private data class Palette(val wallTop: Int, val wallBottom: Int, val floor: Int)

    private val PALETTES = listOf(
        Palette(0xFFF3F4F6.toInt(), 0xFFE2E5EA.toInt(), 0xFFD3D7DE.toInt()), // gris perla
        Palette(0xFFFBF3E8.toInt(), 0xFFF1E2CC.toInt(), 0xFFE0C9A8.toInt()), // beige cálido
        Palette(0xFFEEF7F2.toInt(), 0xFFD9EDE2.toInt(), 0xFFBFDCCB.toInt()), // menta
        Palette(0xFFEFF4FB.toInt(), 0xFFDCE6F5.toInt(), 0xFFC3D3EA.toInt()), // azul suave
        Palette(0xFFFBEFF1.toInt(), 0xFFF3DCE0.toInt(), 0xFFE6C3CA.toInt())  // rosa empolvado
    )

    suspend fun generateThreeVariants(
        context: Context,
        sourceFile: File,
        format: ProductMarketplacePolicy.CardFormat,
        variation: Int = 0
    ): ProductAiPhotoStudioClient.StudioResult = withContext(Dispatchers.Default) {
        val appContext = context.applicationContext
        var source: Bitmap? = null
        var subject: Bitmap? = null
        try {
            if (!sourceFile.exists()) {
                return@withContext ProductAiPhotoStudioClient.StudioResult.Error(
                    "No se encontró la foto base del producto.", retryable = false
                )
            }
            source = decodeScaled(sourceFile)
                ?: return@withContext ProductAiPhotoStudioClient.StudioResult.Error(
                    "No se pudo procesar la foto seleccionada.", retryable = false
                )

            val foreground = segmentForeground(appContext, source)
                ?: return@withContext ProductAiPhotoStudioClient.StudioResult.Error(
                    "Se está descargando el recorte inteligente en tu teléfono. Revisa tu internet e inténtalo en un minuto."
                )
            subject = cropToContent(foreground)
            if (subject !== foreground) foreground.recycle()
            if (subject == null) {
                return@withContext ProductAiPhotoStudioClient.StudioResult.Error(
                    "No se pudo distinguir el producto del fondo. Prueba con una foto donde el producto se vea completo y destaque del fondo.",
                    retryable = false
                )
            }

            val outW = format.outputWidth
            val outH = format.outputHeight
            val vitrina = PALETTES[Math.floorMod(variation, PALETTES.size)]
            val escena = PALETTES[Math.floorMod(variation + 2, PALETTES.size)]

            val specs = listOf(
                Triple("studio_clean", "Estudio limpio", "Fondo blanco de catálogo") to { renderCleanStudio(subject, outW, outH) },
                Triple("showcase", "Vitrina", "Degradado con reflejo") to { renderShowcase(subject, outW, outH, vitrina) },
                Triple("scene", "Escena", "Producto sobre mesa") to { renderTabletop(subject, outW, outH, escena) }
            )

            val outDir = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: appContext.filesDir
            val ts = System.currentTimeMillis()
            val variants = withContext(Dispatchers.IO) {
                specs.mapIndexedNotNull { i, (meta, render) ->
                    val bmp = render()
                    try {
                        val file = File(outDir, "prod_studio_${ts}_$i.jpg")
                        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        ProductAiPhotoStudioClient.GeneratedVariant(
                            id = meta.first, label = meta.second, subtitle = meta.third,
                            localFilePath = file.absolutePath
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "No se pudo guardar la variante ${meta.first}: ${e.message}")
                        null
                    } finally {
                        bmp.recycle()
                    }
                }
            }

            if (variants.isEmpty()) {
                ProductAiPhotoStudioClient.StudioResult.Error("No se pudieron guardar las fotos generadas.")
            } else {
                ProductAiPhotoStudioClient.StudioResult.Success(variants)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error en el estudio local: ${e.message}", e)
            ProductAiPhotoStudioClient.StudioResult.Error("No se pudieron preparar las fotos. Inténtalo de nuevo.")
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Sin memoria en el estudio local")
            ProductAiPhotoStudioClient.StudioResult.Error(
                "El teléfono se quedó sin memoria procesando las fotos. Cierra otras apps e intenta de nuevo."
            )
        } finally {
            source?.recycle()
            subject?.recycle()
        }
    }

    // ---------------------------------------------------------------------
    // Recorte con ML Kit
    // ---------------------------------------------------------------------

    /** Devuelve el producto con fondo transparente, o null si el modelo aún no está disponible. */
    private suspend fun segmentForeground(context: Context, bitmap: Bitmap): Bitmap? {
        val segmenter = SubjectSegmentation.getClient(
            SubjectSegmenterOptions.Builder().enableForegroundBitmap().build()
        )
        try {
            val input = InputImage.fromBitmap(bitmap, 0)
            return try {
                segmenter.process(input).await().foregroundBitmap
            } catch (e: MlKitException) {
                if (e.errorCode != MlKitException.UNAVAILABLE) throw e
                // Primer uso: el modelo se descarga desde Google Play Services.
                if (!ensureModuleInstalled(context, segmenter)) return null
                segmenter.process(input).await().foregroundBitmap
            }
        } finally {
            segmenter.close()
        }
    }

    private suspend fun ensureModuleInstalled(context: Context, segmenter: SubjectSegmenter): Boolean {
        val client = ModuleInstall.getClient(context)
        return try {
            if (client.areModulesAvailable(segmenter).await().areModulesAvailable()) return true
            client.installModules(ModuleInstallRequest.newBuilder().addApi(segmenter).build()).await()
            repeat(30) {
                if (client.areModulesAvailable(segmenter).await().areModulesAvailable()) return true
                delay(1_000)
            }
            false
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo instalar el módulo de recorte: ${e.message}")
            false
        }
    }

    private fun decodeScaled(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_INPUT_DIM) sample *= 2
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        val longest = max(decoded.width, decoded.height)
        if (longest <= MAX_INPUT_DIM) return decoded
        val scale = MAX_INPUT_DIM.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** Recorta los bordes transparentes. Null si casi no quedó producto (recorte fallido). */
    private fun cropToContent(bitmap: Bitmap): Bitmap? {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        var opaque = 0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if ((pixels[row + x] ushr 24) > ALPHA_THRESHOLD) {
                    opaque++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0 || opaque < (w * h) * 0.015f) return null
        val cw = maxX - minX + 1
        val ch = maxY - minY + 1
        if (cw == w && ch == h) return bitmap
        return Bitmap.createBitmap(bitmap, minX, minY, cw, ch)
    }

    // ---------------------------------------------------------------------
    // Composición de las variantes
    // ---------------------------------------------------------------------

    /** Rectángulo donde cabe el producto, centrado en X y apoyado en `bottomY`. */
    private fun fitRect(subject: Bitmap, maxW: Float, maxH: Float, centerX: Float, bottomY: Float): RectF {
        val scale = min(maxW / subject.width, maxH / subject.height)
        val w = subject.width * scale
        val h = subject.height * scale
        return RectF(centerX - w / 2f, bottomY - h, centerX + w / 2f, bottomY)
    }

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun drawContactShadow(canvas: Canvas, rect: RectF, strength: Int, blur: Float) {
        val w = rect.width()
        val shadowH = max(rect.height() * 0.07f, 14f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(strength, 0, 0, 0)
            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawOval(
            RectF(rect.left + w * 0.06f, rect.bottom - shadowH * 0.45f, rect.right - w * 0.06f, rect.bottom + shadowH * 0.55f),
            paint
        )
    }

    /** Sombra suave con la silueta del producto, desplazada hacia abajo. */
    private fun drawSilhouetteShadow(canvas: Canvas, subject: Bitmap, rect: RectF, strength: Int, blur: Float, dy: Float) {
        val alpha = subject.extractAlpha()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = Color.argb(strength, 0, 0, 0)
            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawBitmap(alpha, null, RectF(rect.left, rect.top + dy, rect.right, rect.bottom + dy), paint)
        alpha.recycle()
    }

    private fun renderCleanStudio(subject: Bitmap, outW: Int, outH: Int): Bitmap {
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val rect = fitRect(subject, outW * 0.80f, outH * 0.80f, outW / 2f, outH * 0.90f)
        drawContactShadow(canvas, rect, strength = 70, blur = outH * 0.018f)
        canvas.drawBitmap(subject, null, rect, bitmapPaint)
        return out
    }

    private fun renderShowcase(subject: Bitmap, outW: Int, outH: Int, palette: Palette): Bitmap {
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, outH.toFloat(), palette.wallTop, palette.wallBottom, Shader.TileMode.CLAMP)
        })
        // Halo de luz detrás del producto.
        canvas.drawPaint(Paint().apply {
            shader = RadialGradient(
                outW / 2f, outH * 0.42f, max(outW, outH) * 0.55f,
                Color.argb(170, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        })

        val baseline = outH * 0.78f
        val rect = fitRect(subject, outW * 0.70f, outH * 0.66f, outW / 2f, baseline)
        drawReflection(canvas, subject, rect, outH - baseline)
        drawContactShadow(canvas, rect, strength = 55, blur = outH * 0.014f)
        canvas.drawBitmap(subject, null, rect, bitmapPaint)
        return out
    }

    /** Reflejo del producto en la superficie, que se desvanece hacia abajo. */
    private fun drawReflection(canvas: Canvas, subject: Bitmap, rect: RectF, available: Float) {
        val reflH = min(rect.height() * 0.45f, available)
        if (reflH < 4f) return
        val w = rect.width().toInt().coerceAtLeast(1)
        val h = rect.height().toInt().coerceAtLeast(1)
        val refl = Bitmap.createBitmap(w, reflH.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val rc = Canvas(refl)
        rc.drawBitmap(subject, Matrix().apply {
            setScale(w.toFloat() / subject.width, -h.toFloat() / subject.height)
            postTranslate(0f, h.toFloat())
        }, bitmapPaint)
        rc.drawRect(0f, 0f, w.toFloat(), reflH, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, reflH, Color.argb(95, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        canvas.drawBitmap(refl, rect.left, rect.bottom, bitmapPaint)
        refl.recycle()
    }

    private fun renderTabletop(subject: Bitmap, outW: Int, outH: Int, palette: Palette): Bitmap {
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val horizon = outH * 0.64f

        // Pared con luz lateral.
        canvas.drawRect(0f, 0f, outW.toFloat(), horizon, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, horizon, palette.wallTop, palette.wallBottom, Shader.TileMode.CLAMP)
        })
        canvas.drawRect(0f, 0f, outW.toFloat(), horizon, Paint().apply {
            shader = RadialGradient(
                outW * 0.28f, outH * 0.18f, max(outW, outH) * 0.6f,
                Color.argb(150, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        })
        // Mesa.
        canvas.drawRect(0f, horizon, outW.toFloat(), outH.toFloat(), Paint().apply {
            shader = LinearGradient(0f, horizon, 0f, outH.toFloat(), palette.floor, darken(palette.floor, 0.88f), Shader.TileMode.CLAMP)
        })
        // Borde suave entre pared y mesa.
        canvas.drawRect(0f, horizon - outH * 0.012f, outW.toFloat(), horizon + outH * 0.012f, Paint().apply {
            shader = LinearGradient(
                0f, horizon - outH * 0.012f, 0f, horizon + outH * 0.012f,
                Color.TRANSPARENT, Color.argb(28, 0, 0, 0), Shader.TileMode.CLAMP
            )
        })

        val baseline = outH * 0.84f
        val rect = fitRect(subject, outW * 0.68f, outH * 0.70f, outW * 0.5f, baseline)
        drawSilhouetteShadow(canvas, subject, RectF(rect.left + rect.width() * 0.04f, rect.top, rect.right + rect.width() * 0.04f, rect.bottom), 45, outH * 0.02f, outH * 0.012f)
        drawContactShadow(canvas, rect, strength = 95, blur = outH * 0.012f)
        canvas.drawBitmap(subject, null, rect, bitmapPaint)
        return out
    }

    private fun darken(color: Int, factor: Float): Int = Color.argb(
        Color.alpha(color),
        (Color.red(color) * factor).toInt(),
        (Color.green(color) * factor).toInt(),
        (Color.blue(color) * factor).toInt()
    )
}
