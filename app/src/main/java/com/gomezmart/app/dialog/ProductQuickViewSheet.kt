package com.gomezmart.app.dialog

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Environment
import android.text.TextPaint
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import com.gomezmart.app.R
import com.gomezmart.app.adapter.ProductDetailGalleryAdapter
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ErrorReporter
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.util.ProductPhotoUploadNotice
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import com.gomezmart.app.util.tr

/**
 * Vista rápida de un producto del inventario: galería de 1–3 fotos, precio/stock/ganancia,
 * estado de publicación en el Mercado, fotos pendientes de subir, código QR/barras y acciones.
 * Reemplaza al antiguo `dialog_view_label`, que estaba duplicado en StockFragment e InventarioActivity.
 */
object ProductQuickViewSheet {

    private const val TAG = "ProductQuickView"

    /** Códigos del producto (el campo guarda varios separados por coma). */
    fun parseCodes(raw: String?): List<String> =
        raw.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Contenido a codificar: el primer código o, si no hay, el nombre. */
    fun codeContent(product: ProductEntity): String =
        parseCodes(product.codigo).firstOrNull() ?: product.nombre.trim().ifEmpty { product.id }

    fun show(
        activity: Activity,
        owner: LifecycleOwner,
        product: ProductEntity,
        onEdit: (ProductEntity) -> Unit
    ) {
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_product_quick_view, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val codes = parseCodes(product.codigo)
        val content = codeContent(product)

        bindHeader(view, product)
        bindGallery(activity, view, product)
        bindKeyFigures(activity, view, product)
        bindStatusChips(activity, view, product)
        bindLinkedCodes(view, codes)
        bindDescription(view, product)

        // --- Código QR / barras (se generan fuera del hilo principal) ---
        val ivCode = view.findViewById<ImageView>(R.id.ivQvCode)
        val toggle = view.findViewById<MaterialButtonToggleGroup>(R.id.toggleQvCodeType)
        val btnBarcode = view.findViewById<MaterialButton>(R.id.btnQvBarcode)
        view.findViewById<TextView>(R.id.tvQvCodeValue).text = content
        view.findViewById<TextView>(R.id.tvQvCodeHint).visibility = if (codes.isEmpty()) View.VISIBLE else View.GONE

        var qr: Bitmap? = null
        var barcode: Bitmap? = null
        fun currentCode(): Bitmap? = if (toggle.checkedButtonId == R.id.btnQvBarcode) barcode else qr

        owner.lifecycleScope.launch {
            val (q, b) = withContext(Dispatchers.Default) {
                encode(content, BarcodeFormat.QR_CODE, 512, 512) to encode(content, BarcodeFormat.CODE_128, 900, 300)
            }
            qr = q
            barcode = b
            if (b == null) {
                // CODE_128 solo admite ASCII (p. ej. falla con "ñ" o tildes en el nombre).
                btnBarcode.isEnabled = false
            }
            ivCode.setImageBitmap(currentCode())
        }
        toggle.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) ivCode.setImageBitmap(currentCode())
        }

        view.findViewById<MaterialButton>(R.id.btnQvCopyCode).setOnClickListener {
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Código", content))
            Toast.makeText(activity, tr(R.string.c_codigo_copiado), Toast.LENGTH_SHORT).show()
        }

        // --- Acciones ---
        view.findViewById<MaterialButton>(R.id.btnQvClose).setOnClickListener { dialog.dismiss() }
        view.findViewById<MaterialButton>(R.id.btnQvEdit).setOnClickListener {
            dialog.dismiss()
            onEdit(product)
        }
        view.findViewById<MaterialButton>(R.id.btnQvShare).setOnClickListener {
            val code = currentCode() ?: return@setOnClickListener
            owner.lifecycleScope.launch {
                val file = withContext(Dispatchers.IO) {
                    runCatching {
                        val card = buildShareCard(activity, product, code, content)
                        val dir = activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                        val safeName = product.nombre.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                        File(dir, "Ficha_$safeName.png").also { f ->
                            FileOutputStream(f).use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                    }.onFailure { ErrorReporter.report(TAG, it, "No se pudo crear la ficha para compartir") }
                        .getOrNull()
                } ?: return@launch Toast.makeText(activity, tr(R.string.c_no_se_pudo_crear_la_ficha), Toast.LENGTH_SHORT).show()
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", file)
                activity.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        "Compartir ficha"
                    )
                )
            }
        }

        dialog.show()
    }

    // ---------------------------------------------------------------------

    private fun bindHeader(view: View, p: ProductEntity) {
        view.findViewById<TextView>(R.id.tvQvName).text = p.nombre.ifBlank { tr(R.string.c_producto_sin_nombre) }
        view.findViewById<TextView>(R.id.tvQvCategory).text = p.categoria.ifBlank { "General" }
    }

    /** Fotos para mostrar: el archivo local si existe (más rápido y sin datos), si no la URL. */
    private fun photoSources(p: ProductEntity): List<String> =
        ProductMarketplacePolicy.readSlots(p).filterNot { it.isEmpty }.mapNotNull { slot ->
            val localPath = slot.path.removePrefix("file://")
            when {
                localPath.isNotBlank() && File(localPath).exists() -> localPath
                ProductMarketplacePolicy.isHttpUrl(slot.url) -> slot.url
                slot.path.startsWith("content://") -> slot.path
                else -> null
            }
        }

    private fun bindGallery(activity: Activity, view: View, p: ProductEntity) {
        val pager = view.findViewById<ViewPager2>(R.id.vpQvPhotos)
        val counter = view.findViewById<TextView>(R.id.tvQvPhotoCounter)
        val dots = view.findViewById<LinearLayout>(R.id.layoutQvDots)
        val photos = photoSources(p)

        if (photos.isEmpty()) {
            pager.visibility = View.GONE
            view.findViewById<ImageView>(R.id.ivQvNoPhoto).visibility = View.VISIBLE
            dots.visibility = View.GONE
            return
        }

        val adapter = ProductDetailGalleryAdapter { position ->
            StoreFullScreenGalleryDialog.show(activity, photos, position)
        }
        pager.adapter = adapter
        adapter.submitList(photos)

        val multi = photos.size > 1
        counter.visibility = if (multi) View.VISIBLE else View.GONE
        dots.visibility = if (multi) View.VISIBLE else View.GONE
        fun render(selected: Int) {
            counter.text = com.gomezmart.app.util.ProductCardVisualHelper.photoCountPill(selected, photos.size)
            counter.contentDescription = com.gomezmart.app.util.ProductCardVisualHelper.photoCountDescription(selected, photos.size)
            dots.removeAllViews()
            if (!multi) return
            val d = activity.resources.displayMetrics.density
            photos.indices.forEach { i ->
                dots.addView(View(activity).apply {
                    val size = ((if (i == selected) 8 else 6) * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        marginStart = (3 * d).toInt()
                        marginEnd = (3 * d).toInt()
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (i == selected) Color.parseColor("#7C3AED") else Color.parseColor("#CBD5E1"))
                    }
                })
            }
        }
        render(0)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = render(position)
        })
    }

    private fun bindKeyFigures(context: Context, view: View, p: ProductEntity) {
        view.findViewById<TextView>(R.id.tvQvPrice).text = CurrencyManager.format(p.precioVenta, context)

        val tvStock = view.findViewById<TextView>(R.id.tvQvStock)
        tvStock.text = if (p.stock == 1) "1 und." else "${p.stock} und."
        tvStock.setTextColor(context.getColor(if (p.stock <= 0) R.color.red_600 else R.color.slate_900))

        val tvProfit = view.findViewById<TextView>(R.id.tvQvProfit)
        if (p.precioCosto > 0) {
            val profit = p.precioVenta - p.precioCosto
            tvProfit.text = CurrencyManager.format(profit, context)
            tvProfit.setTextColor(context.getColor(if (profit < 0) R.color.red_600 else R.color.green_600))
        } else {
            // Sin costo registrado no se puede calcular la ganancia.
            tvProfit.text = "—"
            tvProfit.setTextColor(context.getColor(R.color.slate_400))
        }
    }

    private fun bindStatusChips(context: Context, view: View, p: ProductEntity) {
        val group = view.findViewById<ChipGroup>(R.id.chipGroupQvStatus)
        group.removeAllViews()

        val eligibility = ProductMarketplacePolicy.evaluateEntity(p)
        when {
            eligibility.isPublishedInMarketplace ->
                group.addStatusChip(context, tr(R.string.c_publicado_en_el_mercado), R.color.emerald_50, R.color.green_600)
            !eligibility.publishRequested ->
                group.addStatusChip(context, tr(R.string.c_solo_en_tu_inventario), R.color.slate_100, R.color.slate_600)
            else -> {
                val missing = buildList {
                    if (!eligibility.hasValidPhoto) add("foto")
                    if (!eligibility.hasValidPrice) add("precio")
                    if (!eligibility.hasValidCategory) add("categoría")
                    if (!eligibility.hasValidName) add("nombre")
                }
                group.addStatusChip(context, "No publicado: falta ${missing.joinToString(", ")}", R.color.amber_50, R.color.amber_700)
            }
        }

        // Fotos que los compradores aún no ven (límite de nube o subida pendiente).
        val issue = ProductPhotoUploadNotice.getIssue(context, p.id)
        val pendingLocal = ProductMarketplacePolicy.readSlots(p).count { !it.isEmpty && !it.hasRemoteUrl }
        when {
            issue?.reason == ProductPhotoUploadNotice.Reason.QUOTA ->
                group.addStatusChip(context, tr(R.string.c_foto_s_sin_publicar_sin_espacio, issue.pendingCount), R.color.red_50, R.color.red_700)
            issue != null ->
                group.addStatusChip(context, tr(R.string.c_foto_s_sin_subir_a_la, issue.pendingCount), R.color.amber_50, R.color.amber_700)
            pendingLocal > 0 ->
                group.addStatusChip(context, "$pendingLocal foto(s) subiéndose…", R.color.sky_50, R.color.sky_700)
        }

        if (p.expirationDate > 0) {
            val days = TimeUnit.MILLISECONDS.toDays(p.expirationDate - System.currentTimeMillis())
            val date = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(p.expirationDate))
            when {
                p.expirationDate < System.currentTimeMillis() ->
                    group.addStatusChip(context, tr(R.string.c_vencido_el, date), R.color.red_50, R.color.red_700)
                days <= 30 ->
                    group.addStatusChip(context, tr(R.string.c_vence_el, date), R.color.amber_50, R.color.amber_700)
                else ->
                    group.addStatusChip(context, tr(R.string.c_vence_el, date), R.color.slate_100, R.color.slate_600)
            }
        }

        if (p.location.isNotBlank()) {
            group.addStatusChip(context, "Ubicación: ${p.location}", R.color.slate_100, R.color.slate_600)
        }

        group.visibility = if (group.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun ChipGroup.addStatusChip(context: Context, text: String, bgColor: Int, textColor: Int) {
        addView(Chip(context).apply {
            this.text = text
            isClickable = false
            isCheckable = false
            textSize = 12f
            chipBackgroundColor = ColorStateList.valueOf(context.getColor(bgColor))
            setTextColor(context.getColor(textColor))
            chipStrokeWidth = 0f
        })
    }

    private fun bindLinkedCodes(view: View, codes: List<String>) {
        val title = view.findViewById<TextView>(R.id.tvQvLinkedTitle)
        val group = view.findViewById<ChipGroup>(R.id.chipGroupQvLinkedCodes)
        if (codes.size <= 1) {
            title.visibility = View.GONE
            group.visibility = View.GONE
            return
        }
        title.visibility = View.VISIBLE
        group.visibility = View.VISIBLE
        group.removeAllViews()
        codes.forEach { code ->
            group.addView(Chip(view.context).apply {
                text = code
                isClickable = false
                typeface = Typeface.MONOSPACE
            })
        }
    }

    private fun bindDescription(view: View, p: ProductEntity) {
        val desc = p.descripcion.trim()
        val visibility = if (desc.isNotEmpty()) View.VISIBLE else View.GONE
        view.findViewById<TextView>(R.id.tvQvDescriptionTitle).visibility = visibility
        view.findViewById<TextView>(R.id.tvQvDescription).apply {
            text = desc
            this.visibility = visibility
        }
    }

    /** Genera un QR o código de barras. Devuelve null si el contenido no se puede codificar. */
    fun encode(content: String, format: BarcodeFormat, width: Int, height: Int): Bitmap? = try {
        val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 1)
        val matrix = MultiFormatWriter().encode(content, format, width, height, hints)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.RGB_565)
    } catch (_: Exception) {
        null
    }

    /** Ficha para compartir: nombre, precio, código e identificador legible. */
    private fun buildShareCard(context: Context, p: ProductEntity, code: Bitmap, codeText: String): Bitmap {
        val width = 1080
        val height = 1350
        val card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        canvas.drawColor(Color.WHITE)

        val accent = Paint().apply { color = Color.parseColor("#7C3AED") }
        canvas.drawRect(0f, 0f, width.toFloat(), 24f, accent)

        val margin = 80f
        val textWidth = (width - 2 * margin).toInt()

        val categoryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7C3AED"); textSize = 36f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.08f
        }
        canvas.drawText(p.categoria.uppercase(Locale.getDefault()).take(40), margin, 130f, categoryPaint)

        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A"); textSize = 68f; typeface = Typeface.DEFAULT_BOLD
        }
        var y = 220f
        wrap(p.nombre, namePaint, textWidth).take(2).forEach { line ->
            canvas.drawText(line, margin, y, namePaint)
            y += 82f
        }

        val pricePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7C3AED"); textSize = 84f; typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(CurrencyManager.format(p.precioVenta, context), margin, y + 40f, pricePaint)

        // Código centrado, manteniendo su proporción.
        val maxCodeW = width - 2 * margin.toInt()
        val maxCodeH = 600
        val scale = minOf(maxCodeW.toFloat() / code.width, maxCodeH.toFloat() / code.height)
        val cw = (code.width * scale).toInt()
        val ch = (code.height * scale).toInt()
        val left = (width - cw) / 2
        val top = 470 + (maxCodeH - ch) / 2
        canvas.drawBitmap(code, null, Rect(left, top, left + cw, top + ch), null)

        val codePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B"); textSize = 44f; typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER
        }
        canvas.drawText(codeText.take(40), width / 2f, 1150f, codePaint)

        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8"); textSize = 32f; textAlign = Paint.Align.CENTER
        }
        canvas.drawText("GoMezMart", width / 2f, 1280f, footerPaint)
        return card
    }

    private fun wrap(text: String, paint: TextPaint, maxWidth: Int): List<String> {
        val lines = mutableListOf<String>()
        var current = ""
        text.split(" ").forEach { word ->
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                if (current.isNotEmpty()) lines.add(current)
                current = word
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        return lines
    }
}
