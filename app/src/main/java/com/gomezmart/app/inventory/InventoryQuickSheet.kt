package com.gomezmart.app.inventory

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.gomezmart.app.AddProductActivity
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import com.gomezmart.app.util.tr

/**
 * Ficha rápida del Inventario: stock grande con ± y motivo del cambio, mosaicos de costo,
 * precio y ventas, movimientos (7 días gratis; historial completo con PRO) y acciones.
 */
object InventoryQuickSheet {

    private val REASONS = listOf(InventoryStockOps.REASON_ARRIVED, InventoryStockOps.REASON_LOSS, InventoryStockOps.REASON_COUNT)

    private data class Movement(val title: String, val time: Long, val delta: Int)

    fun show(
        activity: Activity,
        owner: LifecycleOwner,
        product: ProductEntity,
        insight: InventoryInsights.ProductInsight?,
        onChanged: () -> Unit
    ) {
        val ui = PerformanceUi(activity)
        val dialog = BottomSheetDialog(activity)
        val threshold = InventoryStockOps.lowThreshold(activity)
        val p = product.copy()

        val content = ui.column(14).apply { setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(28)) }
        val scroll = ScrollView(activity).apply { addView(content); setBackgroundColor(Color.WHITE) }

        content.addView(View(activity).apply { background = ui.rounded(Color.parseColor("#D1D5DB"), 2) },
            LinearLayout.LayoutParams(ui.dp(40), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        // --- Cabecera ---
        val head = ui.row(12)
        val photo = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ui.rounded(Color.parseColor("#F3F4F6"), 16)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val src = com.gomezmart.app.util.ProductCardVisualHelper.resolveModel(p.photoPath, p.photoUrl)
            ?: runCatching {
                ProductMarketplacePolicy.readSlots(p).asSequence()
                    .mapNotNull { com.gomezmart.app.util.ProductCardVisualHelper.resolveModel(it.path, it.url) }.firstOrNull()
            }.getOrNull()
        if (src != null) Glide.with(activity).load(src).transform(CenterCrop()).into(photo)
        else { photo.setImageResource(android.R.drawable.ic_menu_camera); photo.scaleType = ImageView.ScaleType.CENTER_INSIDE; photo.alpha = 0.4f }
        head.addView(photo, LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)))
        val headText = ui.column(3)
        headText.addView(ui.text(p.nombre.ifBlank { tr(com.gomezmart.app.R.string.c_producto_sin_nombre) }, 19f, InventoryLabels.C.INK, bold = true))
        headText.addView(ui.text(InventoryLabels.subtitle(p, withCode = true), 12f, InventoryLabels.C.MUTED))
        val badges = ui.row(6)
        val elig = ProductMarketplacePolicy.evaluateEntity(p)
        when (elig.publishState) {
            ProductMarketplacePolicy.InventoryPublishState.PUBLISHED_MARKETPLACE ->
                badges.addView(ui.badge(tr(com.gomezmart.app.R.string.c_visible_en_mercado), Color.parseColor("#065F46"), Color.parseColor("#ECFDF5")))
            ProductMarketplacePolicy.InventoryPublishState.INTERNAL_ONLY ->
                badges.addView(ui.badge("Solo interno", Color.parseColor("#374151"), Color.parseColor("#F3F4F6")))
            ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE ->
                badges.addView(ui.badge(tr(com.gomezmart.app.R.string.c_falta_para_el_mercado), Color.parseColor("#92400E"), Color.parseColor("#FEF3C7")))
        }
        insight?.let {
            if (it.status != InventoryInsights.Status.OK) {
                val (fg, bg) = InventoryLabels.statusColors(it.status)
                badges.addView(ui.badge(InventoryLabels.statusName(it.status), fg, bg))
            }
        }
        headText.addView(badges)
        head.addView(headText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(head)

        // --- Stock y ajuste ---
        val box = ui.column(12).apply {
            background = ui.rounded(InventoryLabels.C.BG, 18)
            setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
        }
        val stockRow = ui.row(8)
        val stockCol = ui.column(0)
        stockCol.addView(ui.text("Stock actual", 12f, InventoryLabels.C.MUTED))
        val tvStock = ui.text("", 34f, InventoryLabels.C.INK, bold = true)
        stockCol.addView(tvStock)
        stockRow.addView(stockCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btnMinus = stepButton(ui, "−", filled = false, desc = "Restar")
        val btnPlus = stepButton(ui, "+", filled = true, desc = "Sumar")
        stockRow.addView(btnMinus, LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)))
        stockRow.addView(btnPlus, LinearLayout.LayoutParams(ui.dp(52), ui.dp(52)))
        box.addView(stockRow)

        val track = FrameLayout(activity).apply { background = ui.rounded(Color.parseColor("#E5E7EB"), 4) }
        val fill = View(activity)
        track.addView(fill, FrameLayout.LayoutParams(0, ui.dp(8)))
        box.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(8)))
        val tvRunOut = ui.text("", 12f, InventoryLabels.C.MUTED)
        box.addView(tvRunOut)

        box.addView(ui.text(tr(com.gomezmart.app.R.string.c_por_que_cambia_el_stock), 12f, InventoryLabels.C.INK, bold = true))
        var reason = REASONS[0]
        val reasonRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val reasonScroll = android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(reasonRow) }
        box.addView(reasonScroll)

        val qtyRow = ui.row(8)
        val qtyField = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ui.rounded(Color.WHITE, 12, Color.parseColor("#E5E7EB"))
            setPadding(ui.dp(12), 0, ui.dp(12), 0)
        }
        qtyField.addView(ui.text("Cantidad", 12f, InventoryLabels.C.MUTED))
        val etQty = EditText(activity).apply {
            background = null
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(InventoryLabels.C.INK)
            hint = "0"
            contentDescription = tr(com.gomezmart.app.R.string.c_cantidad_del_ajuste)
            setPadding(ui.dp(8), 0, 0, 0)
        }
        qtyField.addView(etQty, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        qtyRow.addView(qtyField, LinearLayout.LayoutParams(0, ui.dp(48), 1f))
        val btnSave = ui.primaryButton("Guardar") {}
        qtyRow.addView(btnSave, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)))
        box.addView(qtyRow)
        content.addView(box)

        fun delta(): Int = etQty.text.toString().trim().replace("−", "-").replace("+", "").toIntOrNull() ?: 0
        fun signedFor(r: String, v: Int): Int = when (r) {
            InventoryStockOps.REASON_ARRIVED -> abs(v)
            InventoryStockOps.REASON_LOSS -> -abs(v)
            else -> v
        }
        fun setDelta(v: Int) {
            val text = if (v > 0) "+$v" else if (v == 0) "" else "$v"
            etQty.setText(text)
            etQty.setSelection(etQty.text.length)
        }
        fun renderStock() {
            val d = signedFor(reason, delta())
            val after = (p.stock + d).coerceAtLeast(0)
            tvStock.text = if (d != 0) "${p.stock} → $after" else "${p.stock}"
            val ref = (threshold * 2).coerceAtLeast(1)
            val frac = (after.toFloat() / ref).coerceIn(0f, 1f)
            val color = when {
                after <= 0 -> InventoryLabels.C.RED
                after <= threshold -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#10B981")
            }
            fill.background = ui.rounded(color, 4)
            track.post {
                fill.layoutParams = (fill.layoutParams as FrameLayout.LayoutParams).apply { width = (track.width * frac).toInt() }
            }
            val runOut = insight?.salesPerDay?.takeIf { it > 0 }?.let { tr(com.gomezmart.app.R.string.c_al_ritmo_actual_se_agota_en, InventoryInsights.daysLabel(after / it)) }
                ?: tr(com.gomezmart.app.R.string.c_sin_ventas_en_los_ultimos_30)
            tvRunOut.text = tr(com.gomezmart.app.R.string.c_aviso_de_poco_stock_o_menos, threshold, runOut)
            btnSave.isEnabled = d != 0
            btnSave.alpha = if (d != 0) 1f else 0.5f
        }
        fun renderReasons() {
            reasonRow.removeAllViews()
            REASONS.forEachIndexed { i, r ->
                val chip = ui.chip(r, r == reason) {
                    reason = r
                    val v = delta()
                    if (v != 0) setDelta(signedFor(r, v))
                    renderReasons(); renderStock()
                }
                reasonRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) marginStart = ui.dp(6)
                })
            }
        }
        etQty.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = renderStock()
        })
        btnPlus.setOnClickListener {
            if (reason == InventoryStockOps.REASON_LOSS) { reason = InventoryStockOps.REASON_ARRIVED; renderReasons() }
            setDelta(delta() + 1)
        }
        btnMinus.setOnClickListener {
            if (reason == InventoryStockOps.REASON_ARRIVED) { reason = InventoryStockOps.REASON_LOSS; renderReasons(); setDelta(-abs(delta()) - 1) }
            else setDelta(delta() - 1)
        }
        renderReasons(); renderStock()

        // --- Mosaicos ---
        val profit = p.precioVenta - p.precioCosto
        val tiles = listOf(
            PerformanceUi.Tile("Costo", if (p.precioCosto > 0) CurrencyManager.format(p.precioCosto, activity) else "—",
                note = if (p.precioCosto > 0) null else "Sin registrar", noteColor = InventoryLabels.C.AMBER),
            PerformanceUi.Tile("Precio", CurrencyManager.format(p.precioVenta, activity)),
            PerformanceUi.Tile("Ganas c/u", if (p.precioCosto > 0) CurrencyManager.format(profit, activity) else "—",
                valueColor = if (p.precioCosto <= 0) InventoryLabels.C.MUTED else if (profit < 0) InventoryLabels.C.RED else InventoryLabels.C.GREEN),
            PerformanceUi.Tile("Vendidos 30 días", (insight?.sold30 ?: 0).toString()),
            PerformanceUi.Tile(tr(com.gomezmart.app.R.string.c_ultima_venta), lastSaleLabel(insight?.lastSaleAt)),
            // Sexto mosaico: con 3 columnas una fila incompleta queda sin alto (PerformanceUi.tiles).
            PerformanceUi.Tile("Margen", InventoryInsights.marginPct(p.precioCosto, p.precioVenta)?.let { "${Math.round(it * 100)}%" } ?: "—")
        )
        content.addView(ui.tiles(tiles, columns = 3))

        // --- Movimientos ---
        val movesTitle = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        movesTitle.addView(ui.title("Movimientos"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val tvMovesHint = ui.text(tr(com.gomezmart.app.R.string.c_ultimos_7_dias), 12f, InventoryLabels.C.MUTED)
        movesTitle.addView(tvMovesHint)
        content.addView(movesTitle)
        val movesList = ui.column(0)
        content.addView(movesList)
        val paid = InventoryStockOps.isPaid(activity)

        fun loadMoves(full: Boolean) {
            owner.lifecycleScope.launch {
                val from = if (full) 0L else System.currentTimeMillis() - 7 * InventoryInsights.DAY_MS
                val limit = if (full) 300 else 50
                val moves = withContext(Dispatchers.IO) {
                    val db = AppDatabase.getDatabase(activity.applicationContext)
                    val sales = runCatching { db.saleDao().getSalesForProduct(p.id, from, limit) }.getOrDefault(emptyList())
                        .map { Movement("Venta", it.timestamp, -it.cantidad) }
                    val logs = runCatching { db.movementLogDao().getLogsByTypeAndReference(InventoryStockOps.TYPE_STOCK_ADJUST, p.id, from, limit) }
                        .getOrDefault(emptyList())
                        .map { Movement(it.title.ifBlank { "Ajuste" }, it.timestamp, InventoryStockOps.parseSignedValue(it.value)) }
                    (sales + logs).sortedByDescending { it.time }.take(limit)
                }
                movesList.removeAllViews()
                tvMovesHint.text = if (full) "historial completo" else "últimos 7 días"
                if (moves.isEmpty()) movesList.addView(ui.text(if (full) tr(com.gomezmart.app.R.string.c_aun_no_hay_movimientos) else tr(com.gomezmart.app.R.string.c_sin_movimientos_en_los_ultimos_7), 12.5f, InventoryLabels.C.MUTED))
                moves.forEach { m ->
                    val r = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, ui.dp(8), 0, ui.dp(8))
                    }
                    val left = ui.text(m.title, 13f)
                    r.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    r.addView(ui.text(timeLabel(m.time), 12f, InventoryLabels.C.MUTED).apply { setPadding(ui.dp(8), 0, ui.dp(10), 0) })
                    r.addView(ui.text(if (m.delta > 0) "+${m.delta}" else if (m.delta < 0) "−${-m.delta}" else "0", 13f,
                        if (m.delta >= 0) InventoryLabels.C.GREEN else InventoryLabels.C.RED, bold = true))
                    movesList.addView(r)
                }
                if (!full) {
                    val btn = if (paid) ui.primaryButton("Ver historial completo") { loadMoves(true) }
                    else ui.primaryButton(tr(com.gomezmart.app.R.string.c_ver_todo_con_pro)) { BillingManager.showSubscriptionBottomSheet(activity, null) }
                    btn.backgroundTintList = android.content.res.ColorStateList.valueOf(InventoryLabels.C.PURPLE_SOFT)
                    btn.setTextColor(InventoryLabels.C.PURPLE_DARK)
                    movesList.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)).apply { topMargin = ui.dp(6) })
                }
            }
        }
        loadMoves(false)

        // --- Acciones ---
        val actions = ui.row(8)
        fun action(label: String, icon: Int, onClick: () -> Unit) {
            val b = MaterialButton(activity).apply {
                text = label
                isAllCaps = false
                textSize = 11f
                setIconResource(icon)
                iconGravity = MaterialButton.ICON_GRAVITY_TOP
                iconPadding = ui.dp(2)
                iconTint = android.content.res.ColorStateList.valueOf(InventoryLabels.C.PURPLE_DARK)
                setTextColor(InventoryLabels.C.PURPLE_DARK)
                backgroundTintList = android.content.res.ColorStateList.valueOf(InventoryLabels.C.PURPLE_SOFT)
                cornerRadius = ui.dp(14)
                minHeight = ui.dp(64)
                insetTop = 0; insetBottom = 0
                setPadding(ui.dp(2), ui.dp(8), ui.dp(2), ui.dp(8))
                setOnClickListener { onClick() }
            }
            actions.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        action("Editar", android.R.drawable.ic_menu_edit) {
            dialog.dismiss()
            activity.startActivity(Intent(activity, AddProductActivity::class.java).putExtra("PRODUCT_ID", p.id))
        }
        action("Etiqueta", android.R.drawable.ic_menu_view) {
            dialog.dismiss()
            com.gomezmart.app.dialog.ProductQuickViewSheet.show(activity, owner, product) { prod ->
                activity.startActivity(Intent(activity, AddProductActivity::class.java).putExtra("PRODUCT_ID", prod.id))
            }
        }
        action("Destacar", android.R.drawable.btn_star_big_off) {
            dialog.dismiss()
            com.gomezmart.app.featured.FeaturedPromoteActivity.start(activity, "PRODUCTS", open = com.gomezmart.app.featured.FeaturedPromoteActivity.OPEN_PRODUCTS)
        }
        action("Duplicar", android.R.drawable.ic_menu_add) {
            dialog.dismiss()
            duplicate(activity, owner, p, onChanged)
        }
        content.addView(actions)

        btnSave.setOnClickListener {
            val d = signedFor(reason, delta())
            if (d == 0) return@setOnClickListener
            btnSave.isEnabled = false
            val chosen = reason
            owner.lifecycleScope.launch {
                val applied = withContext(Dispatchers.IO) {
                    val fresh = AppDatabase.getDatabase(activity.applicationContext).productDao().getProductById(p.id) ?: p
                    InventoryStockOps.adjust(activity, fresh, d, chosen).also { p.stock = fresh.stock }
                }
                Toast.makeText(activity, if (applied == 0) "Sin cambios" else tr(com.gomezmart.app.R.string.c_en_stock_2, p.nombre, p.stock), Toast.LENGTH_SHORT).show()
                setDelta(0)
                renderStock()
                loadMoves(false)
                onChanged()
            }
        }

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun stepButton(ui: PerformanceUi, label: String, filled: Boolean, desc: String): TextView =
        ui.text(label, 24f, if (filled) Color.WHITE else InventoryLabels.C.PURPLE_DARK, bold = true).apply {
            gravity = Gravity.CENTER
            background = if (filled) ui.rounded(InventoryLabels.C.PURPLE, 14) else ui.rounded(Color.WHITE, 14, Color.parseColor("#E5E7EB"))
            contentDescription = desc
            isClickable = true
            isFocusable = true
        }

    fun lastSaleLabel(t: Long?): String {
        if (t == null) return "Nunca"
        val days = daysAgo(t)
        return when {
            days <= 0 -> "Hoy"
            days == 1 -> "Ayer"
            days < 30 -> tr(com.gomezmart.app.R.string.c_hace_dias, days)
            else -> SimpleDateFormat("dd/MM/yy", Locale("es")).format(Date(t))
        }
    }

    private fun daysAgo(t: Long): Int {
        fun startOfDay(ms: Long) = Calendar.getInstance().apply {
            timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return ((startOfDay(System.currentTimeMillis()) - startOfDay(t)) / InventoryInsights.DAY_MS).toInt()
    }

    private fun timeLabel(t: Long): String {
        val days = daysAgo(t)
        val hour = SimpleDateFormat("HH:mm", Locale("es")).format(Date(t))
        return when {
            days <= 0 -> "hoy $hour"
            days == 1 -> "ayer"
            days < 7 -> SimpleDateFormat("EEE", Locale("es")).format(Date(t))
            else -> SimpleDateFormat("dd/MM/yy", Locale("es")).format(Date(t))
        }
    }

    /** Copia el producto (sin stock ni códigos) y abre su ficha completa para ajustarlo. */
    private fun duplicate(activity: Activity, owner: LifecycleOwner, p: ProductEntity, onChanged: () -> Unit) {
        owner.lifecycleScope.launch {
            val copy = withContext(Dispatchers.IO) {
                val db = AppDatabase.getDatabase(activity.applicationContext)
                val c = p.copy(
                    id = UUID.randomUUID().toString(),
                    nombre = (p.nombre + " (copia)").take(120),
                    codigo = "",
                    stock = 0,
                    timestamp = System.currentTimeMillis(),
                    marketplaceEligible = false,
                    isSynced = false,
                    isDeleted = false
                )
                db.productDao().insert(c)
                val log = MovementLogEntity(
                    type = "PRODUCT_CREATED",
                    title = "Producto duplicado",
                    description = "${c.categoria.ifBlank { "Sin categoría" }}: ${c.nombre}",
                    value = "Stock: 0",
                    colorHex = "#8E44AD",
                    iconRes = android.R.drawable.ic_menu_add
                )
                db.movementLogDao().insert(log)
                val sm = SyncManager(activity.applicationContext)
                sm.syncLogToCloud(log)
                sm.syncProductToCloud(c, notifyFollowers = false)
                sm.scheduleOfflineSync()
                c
            }
            onChanged()
            Toast.makeText(activity, tr(com.gomezmart.app.R.string.c_copia_creada_revisa_nombre_codigo_y), Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(activity, AddProductActivity::class.java).putExtra("PRODUCT_ID", copy.id))
        }
    }
}
