package com.gomezmart.app.util

import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.view.View
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.gomezmart.app.R
import java.io.File

/**
 * Helper visual compartido para tarjetas de producto (Mercado, Tienda, Detalle, Inventario):
 * - Proporciones canónicas `1:1` / `16:9` aplicadas a vistas dentro de un ConstraintLayout.
 * - Carga robusta (URL, archivo local, content://, data URI) con Glide y placeholders.
 * - Fotos legacy sin recortar: `fitCenter` sobre fondo #F8FAFC para no deformar ni cortar el producto.
 */
object ProductCardVisualHelper {

    val LEGACY_BACKGROUND: Int = Color.parseColor("#F8FAFC")
    private const val CARD_THUMB_MAX_PX: Int = 540

    /** Aplica `layout_constraintDimensionRatio` a una vista hija de ConstraintLayout. */
    fun applyRatio(view: View, format: ProductMarketplacePolicy.CardFormat) {
        val lp = view.layoutParams as? ConstraintLayout.LayoutParams ?: return
        if (lp.dimensionRatio == format.constraintRatio) return
        lp.dimensionRatio = format.constraintRatio
        view.layoutParams = lp
    }

    /** Altura en px que corresponde a un ancho dado según el formato. */
    fun heightForWidth(widthPx: Int, format: ProductMarketplacePolicy.CardFormat): Int =
        (widthPx.toFloat() * format.aspectY / format.aspectX).toInt().coerceAtLeast(1)

    /**
     * Resuelve el modelo de Glide: archivo local existente > content:// > data URI > URL remota.
     */
    fun resolveModel(path: String?, url: String?): Any? {
        val cleanPath = path?.trim().orEmpty()
        if (cleanPath.isNotEmpty()) {
            when {
                cleanPath.startsWith("content://", ignoreCase = true) -> return Uri.parse(cleanPath)
                ProductMarketplacePolicy.isHttpUrl(cleanPath) -> return cleanPath
                else -> {
                    val f = File(cleanPath.removePrefix("file://"))
                    if (f.exists()) return f
                }
            }
        }
        val cleanUrl = url?.trim().orEmpty()
        if (cleanUrl.isEmpty()) return null
        if (cleanUrl.startsWith("data:image/", ignoreCase = true) && cleanUrl.contains(",")) {
            return runCatching { Base64.decode(cleanUrl.substringAfter(","), Base64.DEFAULT) }.getOrNull()
        }
        return cleanUrl
    }

    /**
     * Carga la foto de un producto.
     * Por defecto usa fitCenter sobre #F8FAFC: una foto ya recortada al formato llena la tarjeta igual,
     * y una foto legacy sin recortar se ve completa sin deformarse. `centerCrop=true` para miniaturas.
     *
     * `preferThumbnail=true` (tarjetas y listas): si la foto tiene miniatura de 480 px (ver
     * [ProductImageThumbnails]) se descarga esa, unas 3 veces más liviana; si la miniatura fallara, se carga
     * la foto completa. El detalle del producto sigue usando la foto completa.
     */
    fun loadProductImage(
        imageView: ImageView,
        model: Any?,
        centerCrop: Boolean = false,
        placeholderRes: Int = R.drawable.gomezmart_icon,
        preferThumbnail: Boolean = false
    ) {
        val ctx = imageView.context ?: return
        if (model == null) {
            Glide.with(ctx).clear(imageView)
            imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageView.setBackgroundColor(LEGACY_BACKGROUND)
            imageView.setImageResource(placeholderRes)
            return
        }
        imageView.setBackgroundColor(LEGACY_BACKGROUND)
        val thumbUrl = if (preferThumbnail) ProductImageThumbnails.thumbnailUrl(model as? String) else null
        val fullRequest = Glide.with(ctx)
            .load(model)
            .error(placeholderRes)
            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            .timeout(25_000)
            .let { if (preferThumbnail) it.override(CARD_THUMB_MAX_PX, CARD_THUMB_MAX_PX) else it }
            .let { if (centerCrop) it.centerCrop() else it.fitCenter() }
        val request = if (thumbUrl != null) {
            Glide.with(ctx)
                .load(thumbUrl)
                .placeholder(GlideHelper.getLoadingPlaceholder(ctx))
                .error(fullRequest)
                .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
                .override(CARD_THUMB_MAX_PX, CARD_THUMB_MAX_PX)
                .timeout(25_000)
        } else {
            fullRequest.placeholder(GlideHelper.getLoadingPlaceholder(ctx))
        }
        if (centerCrop) {
            imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            request.centerCrop().into(imageView)
        } else {
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
            request.fitCenter().into(imageView)
        }
    }

    fun photoCountPill(current: Int, total: Int): String = PhotoCountText.pill(current, total)
    fun photosAvailableBadge(total: Int): String = PhotoCountText.available(total)
    fun photoCountDescription(current: Int?, total: Int): String = PhotoCountText.description(current, total)
}
