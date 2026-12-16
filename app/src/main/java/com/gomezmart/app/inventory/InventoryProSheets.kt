package com.gomezmart.app.inventory

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.gomezmart.app.util.tr

/** Funciones PRO del Inventario: lista para reponer y conteo físico (hojas a pantalla completa). */
object InventoryProSheets {

    private const val PREFS = "InventoryPrefs"
    private const val KEY_COUNT = "count_in_progress"

    // ------------------------------------------------------------------ comunes

    private fun fullSheet(activity: Activity): Pair<BottomSheetDialog, LinearLayout> {
        val ui = PerformanceUi(activity)
        val dialog = BottomSheetDialog(activity)
        val content = ui.column(12).apply { setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(32)) }
        val scroll = ScrollView(activity).apply {
            setBackgroundColor(InventoryLabels.C.BG)
            isFillViewport = true
            addView(content)
        }
        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        scroll.layoutParams = scroll.layoutParams?.apply { height = activity.resources.displayMetrics.heightPixels }
        return dialog to content
    }

    private fun header(ui: PerformanceUi, title: String, subtitle: String, onBack: () -> Unit): View = ui.row(10).apply {
        addView(ImageButton(ui.ctx).apply {
            setImageResource(R.drawable.ic_arrow_back)
            background = ui.rounded(Color.WHITE, 12, Color.parseColor("#E5E7EB"))
            contentDescription = "Volver"
            setOnClickListener { onBack() }
        }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)))
        val col = ui.column(1)
        col.addView(ui.text(title, 21f, InventoryLabels.C.INK, bold = true))
        col.addView(ui.text(subtitle, 12f, InventoryLabels.C.MUTED))
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(ui.badge("PRO", Color.parseColor("#FDE68A"), InventoryLabels.C.HERO))
    }

    private fun locked(activity: Activity, ui: PerformanceUi, into: LinearLayout, titleText: String, body: String, teaser: String?) {
        val card = ui.card(Color.parseColor("#F5F3FF"), Color.parseColor("#DDD6FE"))
        val head = ui.row(8)
        head.addView(ui.text("🔒", 16f))
        head.addView(ui.title(titleText), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ui.badge("PRO", Color.WHITE, InventoryLabels.C.PURPLE))
        card.addView(head)
        teaser?.let { card.addView(ui.text(it, 14f, InventoryLabels.C.INK, bold = true)) }
        card.addView(ui.text(body, 12.5f, InventoryLabels.C.MUTED))
        card.addView(ui.primaryButton("Desbloquear con PRO") { BillingManager.showSubscriptionBottomSheet(activity, null) })
        into.addView(card)
    }

    private fun darkHero(ui: PerformanceUi, label: String, amount: String, note: String): Triple<View, TextView, TextView> {
        val box = ui.column(2).apply {
            background = ui.rounded(InventoryLabels.C.HERO, 20)
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(16))
        }
        val tvLabel = ui.text(label, 12f, Color.parseColor("#C7D2FE"))
        val tvAmount = ui.text(amount, 28f, Color.WHITE, bold = true)
        box.addView(tvLabel)
        box.addView(tvAmount)
        box.addView(ui.text(note, 11f, Color.parseColor("#A5B4FC")))
        return Triple(box, tvLabel, tvAmount)
    }

    private fun numberField(ui: PerformanceUi, value: Int, desc: String): EditText = EditText(ui.ctx).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(value.toString())
        gravity = Gravity.CENTER
        textSize = 14f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(InventoryLabels.C.PURPLE_DARK)
        background = ui.rounded(InventoryLabels.C.PURPLE_SOFT, 10)
        setPadding(ui.dp(6), 0, ui.dp(6), 0)
        contentDescription = desc
        setSelectAllOnFocus(true)
    }

    private fun afterChange(et: EditText, block: () -> Unit) = et.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) = block()
    })

    private suspend fun loadAnalysis(ctx: Context): Triple<List<ProductEntity>, Map<String, InventoryInsights.ProductInsight>, Int> =
        withContext(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(ctx.applicationContext)
            val now = System.currentTimeMillis()
            val products = db.productDao().allProducts.filter { !it.isDeleted }
            val sales = runCatching { db.saleDao().getSalesInRange(now - InventoryInsights.WINDOW_DAYS * InventoryInsights.DAY_MS, now) }.getOrDefault(emptyList())
            val last = runCatching { db.saleDao().getLastSalePerProduct().associate { it.productId to it.lastSale } }.getOrDefault(emptyMap())
            val threshold = InventoryStockOps.lowThreshold(ctx)
            Triple(products, InventoryInsights.analyze(products, sales, last, threshold, now), threshold)
        }

    // ------------------------------------------------------------------ Lista para reponer

    fun showRestock(activity: Activity, owner: LifecycleOwner, onChanged: () -> Unit) {
        val ui = PerformanceUi(activity)
        val (dialog, content) = fullSheet(activity)
        content.addView(header(ui, "Lista para reponer", "Calculada con tus ventas de los últimos 30 días") { dialog.dismiss() })
        dialog.show()

        owner.lifecycleScope.launch {
            val (products, insights, threshold) = loadAnalysis(activity)
            val lines = InventoryInsights.restockList(products, insights, threshold)
            if (!InventoryStockOps.isPaid(activity)) {
                locked(activity, ui, content, "Lista para reponer",
                    "Con PRO ves cuánto comprar de cada producto según lo que vendes, cuánto cuesta todo y lo envías a tu proveedor por WhatsApp. \"Ya llegó\" suma todo al stock de una vez.",
                    if (lines.isEmpty()) null else "Tienes ${lines.size} producto${if (lines.size == 1) "" else "s"} para reponer")
                return@launch
            }
            if (lines.isEmpty()) {
                content.addView(ui.card().apply { addView(ui.empty("Nada que reponer: todo tu stock alcanza para las próximas 2 semanas.")) })
                return@launch
            }
            val qty = lines.associate { it.productId to it.quantity }.toMutableMap()
            val (hero, tvLabel, tvAmount) = darkHero(ui, "", "", "Te alcanza para unas 2 semanas de ventas")
            content.addView(hero)
            fun renderTotal() {
                val active = lines.filter { (qty[it.productId] ?: 0) > 0 }
                tvLabel.text = tr(R.string.c_comprar_producto, active.size, if (active.size == 1) "" else "s")
                tvAmount.text = CurrencyManager.format(active.sumOf { (qty[it.productId] ?: 0) * it.unitCost }, activity)
            }

            val list = ui.card().apply { setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(6)) }
            lines.forEach { line ->
                val row = ui.row(8).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
                val col = ui.column(1)
                col.addView(ui.text(line.name.ifBlank { "Producto" }, 14f, InventoryLabels.C.INK, bold = true).apply { maxLines = 2 })
                val sub = when (line.status) {
                    InventoryInsights.Status.AGOTADO -> "Agotado"
                    else -> "Quedan ${line.stock}" + (line.daysLeft?.let { " · ~${InventoryInsights.daysLabel(it)}" } ?: "")
                } + (if (line.perWeek >= 0.5) " · vende ${Math.round(line.perWeek)} por semana" else "")
                col.addView(ui.text(sub, 12f, InventoryLabels.C.MUTED))
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val tvCost = ui.text("", 12f, InventoryLabels.C.MUTED)
                row.addView(tvCost)
                val et = numberField(ui, line.quantity, "Cantidad a comprar de ${line.name}")
                row.addView(et, LinearLayout.LayoutParams(ui.dp(64), ui.dp(44)))
                fun renderRow() { tvCost.text = if (line.unitCost > 0) CurrencyManager.format((qty[line.productId] ?: 0) * line.unitCost, activity) else "" }
                afterChange(et) {
                    qty[line.productId] = et.text.toString().toIntOrNull()?.coerceIn(0, 99_999) ?: 0
                    renderRow(); renderTotal()
                }
                renderRow()
                list.addView(row)
            }
            content.addView(list)
            renderTotal()

            val buttons = ui.row(8)
            val send = ui.primaryButton("Enviar al proveedor") {
                val business = InventoryLabels.businessName(activity)
                val text = buildString {
                    append("Pedido de $business\n\n")
                    lines.filter { (qty[it.productId] ?: 0) > 0 }.forEach { append("• ${qty[it.productId]} × ${it.name}\n") }
                    append("\nGracias.")
                }
                val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
                activity.startActivity(Intent.createChooser(intent, tr(R.string.c_enviar_pedido)))
            }.apply { backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#059669")) }
            val arrived = ui.primaryButton("Ya llegó: sumar stock") {
                val toAdd = lines.filter { (qty[it.productId] ?: 0) > 0 }
                if (toAdd.isEmpty()) return@primaryButton
                AlertDialog.Builder(activity)
                    .setTitle(tr(R.string.c_sumar_al_stock))
                    .setMessage(tr(R.string.c_se_sumaran_unidades_en_producto_s, toAdd.sumOf { qty[it.productId] ?: 0 }, toAdd.size, InventoryStockOps.REASON_ARRIVED))
                    .setPositiveButton(tr(R.string.c_sumar)) { _, _ ->
                        owner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                val db = AppDatabase.getDatabase(activity.applicationContext)
                                toAdd.forEach { l ->
                                    val p = db.productDao().getProductById(l.productId) ?: return@forEach
                                    InventoryStockOps.adjust(activity, p, qty[l.productId] ?: 0, InventoryStockOps.REASON_ARRIVED, sync = false)
                                }
                                SyncManager(activity.applicationContext).scheduleOfflineSync()
                            }
                            Toast.makeText(activity, tr(R.string.c_stock_actualizado_en_producto_s, toAdd.size), Toast.LENGTH_SHORT).show()
                            onChanged()
                            dialog.dismiss()
                        }
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }.apply {
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                setTextColor(InventoryLabels.C.PURPLE_DARK)
                strokeColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#DDD6FE"))
                strokeWidth = ui.dp(1)
            }
            buttons.addView(send, LinearLayout.LayoutParams(0, ui.dp(52), 1f))
            buttons.addView(arrived, LinearLayout.LayoutParams(0, ui.dp(52), 1f))
            content.addView(buttons)
            content.addView(ui.text("Se envía como texto (WhatsApp u otra app). \"Ya llegó\" suma todo al inventario de una vez.", 12f, InventoryLabels.C.MUTED).apply { gravity = Gravity.CENTER })
        }
    }

    // ------------------------------------------------------------------ Conteo físico

    fun loadCount(ctx: Context): MutableMap<String, Int> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_COUNT, null) ?: return mutableMapOf()
        return runCatching {
            val o = JSONObject(raw)
            val m = mutableMapOf<String, Int>()
            o.keys().forEach { k -> m[k] = o.optInt(k, 0) }
            m
        }.getOrDefault(mutableMapOf())
    }

    private fun saveCount(ctx: Context, m: Map<String, Int>) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (m.isEmpty()) prefs.remove(KEY_COUNT) else prefs.putString(KEY_COUNT, JSONObject(m as Map<*, *>).toString())
        prefs.apply()
    }

    fun showCount(activity: Activity, owner: LifecycleOwner, onChanged: () -> Unit) {
        val ui = PerformanceUi(activity)
        val (dialog, content) = fullSheet(activity)
        content.addView(header(ui, "Conteo físico", "Cuenta lo que hay en el estante y corrige las diferencias") { dialog.dismiss() })
        dialog.show()

        if (!InventoryStockOps.isPaid(activity)) {
            locked(activity, ui, content, "Conteo físico",
                "Escanea o busca cada producto, ingresa lo que contaste y la app te muestra qué falta o sobra (y cuánto dinero es) antes de corregir el stock. Puedes dejarlo a medias y seguir después.",
                null)
            return
        }

        owner.lifecycleScope.launch {
            val products = withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(activity.applicationContext).productDao().allProducts.filter { !it.isDeleted }.sortedBy { it.nombre.lowercase() }
            }
            val counted = loadCount(activity)
            counted.keys.retainAll(products.map { it.id }.toSet())

            val tiles = ui.column(8)
            content.addView(tiles)

            val searchRow = ui.row(8)
            val search = EditText(activity).apply {
                hint = tr(R.string.c_buscar_o_escanear_producto)
                textSize = 13f
                inputType = InputType.TYPE_CLASS_TEXT
                background = ui.rounded(Color.WHITE, 14, Color.parseColor("#E5E7EB"))
                setPadding(ui.dp(12), 0, ui.dp(12), 0)
            }
            searchRow.addView(search, LinearLayout.LayoutParams(0, ui.dp(48), 1f))
            val scan = ImageButton(activity).apply {
                setImageResource(R.drawable.ic_inv_scan_24)
                background = ui.rounded(InventoryLabels.C.PURPLE, 14)
                contentDescription = "Escanear para contar"
            }
            searchRow.addView(scan, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            content.addView(searchRow)

            val list = ui.card().apply { setPadding(ui.dp(14), ui.dp(4), ui.dp(14), ui.dp(4)) }
            content.addView(list)

            val actions = ui.row(8)
            val apply = ui.primaryButton("Aplicar diferencias") {}
            val reset = ui.primaryButton("Empezar de nuevo") {}.apply {
                backgroundTintList = android.content.res.ColorStateList.valueOf(Color.WHITE); setTextColor(InventoryLabels.C.RED)
            }
            actions.addView(reset, LinearLayout.LayoutParams(0, ui.dp(52), 1f))
            actions.addView(apply, LinearLayout.LayoutParams(0, ui.dp(52), 1f))
            content.addView(actions)
            content.addView(ui.text("Tu conteo se guarda en este teléfono: puedes cerrar y seguir después.", 12f, InventoryLabels.C.MUTED).apply { gravity = Gravity.CENTER })

            fun renderTiles() {
                val r = InventoryInsights.countResult(products, counted)
                tiles.removeAllViews()
                val diffText = buildList {
                    if (r.missingUnits > 0) add("Faltan ${r.missingUnits} · ${CurrencyManager.format(r.missingValue, activity)}")
                    if (r.surplusUnits > 0) add("Sobran ${r.surplusUnits} · ${CurrencyManager.format(r.surplusValue, activity)}")
                }.joinToString("\n").ifBlank { "Sin diferencias" }
                tiles.addView(ui.tiles(listOf(
                    PerformanceUi.Tile("Contados", "${r.counted}/${r.total}"),
                    PerformanceUi.Tile("Cuadran", r.matching.toString(), valueColor = InventoryLabels.C.GREEN, bg = Color.parseColor("#ECFDF5")),
                    PerformanceUi.Tile("Diferencias", r.differences.toString(), note = diffText,
                        valueColor = if (r.differences > 0) InventoryLabels.C.RED else InventoryLabels.C.INK, bg = Color.parseColor("#FEF2F2"))
                ), columns = 3))
                apply.isEnabled = r.differences > 0
                apply.alpha = if (r.differences > 0) 1f else 0.5f
            }

            lateinit var renderList: () -> Unit
            fun askCount(p: ProductEntity) {
                val et = numberField(ui, counted[p.id] ?: p.stock.coerceAtLeast(0), "Unidades contadas")
                et.textSize = 20f
                val wrap = LinearLayout(activity).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(52))) }
                AlertDialog.Builder(activity)
                    .setTitle(p.nombre)
                    .setMessage(tr(R.string.c_en_el_sistema_cuantos_contaste, p.stock))
                    .setView(wrap)
                    .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                        val v = et.text.toString().toIntOrNull()
                        if (v != null) { counted[p.id] = v.coerceIn(0, 999_999); saveCount(activity, counted) }
                        renderTiles(); renderList()
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .setNeutralButton(tr(R.string.c_quitar_2)) { _, _ -> counted.remove(p.id); saveCount(activity, counted); renderTiles(); renderList() }
                    .show()
                et.requestFocus()
            }

            renderList = {
                list.removeAllViews()
                val q = search.text.toString().trim().lowercase()
                val shown = products.asSequence()
                    .filter { q.isEmpty() || it.nombre.lowercase().contains(q) || it.codigo.lowercase().contains(q) || it.location.lowercase().contains(q) }
                    .sortedBy { if (counted.containsKey(it.id)) 1 else 0 }
                    .take(40).toList()
                if (shown.isEmpty()) list.addView(ui.empty("Ningún producto coincide."))
                shown.forEach { p ->
                    val row = ui.row(8).apply {
                        setPadding(0, ui.dp(10), 0, ui.dp(10))
                        minimumHeight = ui.dp(48)
                        isClickable = true
                        setOnClickListener { askCount(p) }
                    }
                    val col = ui.column(1)
                    col.addView(ui.text(p.nombre.ifBlank { "Producto" }, 14f, InventoryLabels.C.INK, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    col.addView(ui.text("Sistema: ${p.stock}" + (if (p.location.isNotBlank()) " · ${p.location}" else ""), 12f, InventoryLabels.C.MUTED))
                    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val c = counted[p.id]
                    val (label, fg, bg) = when {
                        c == null -> Triple("Contar", InventoryLabels.C.PURPLE_DARK, InventoryLabels.C.PURPLE_SOFT)
                        c == p.stock -> Triple("✓ $c", InventoryLabels.C.GREEN, Color.parseColor("#ECFDF5"))
                        c < p.stock -> Triple("$c (−${p.stock - c})", InventoryLabels.C.RED, Color.parseColor("#FEF2F2"))
                        else -> Triple("$c (+${c - p.stock})", InventoryLabels.C.AMBER, Color.parseColor("#FFFBEB"))
                    }
                    row.addView(ui.badge(label, fg, bg))
                    list.addView(row)
                }
                if (products.size > shown.size && q.isEmpty()) {
                    list.addView(ui.text("Mostrando ${shown.size} de ${products.size}. Busca o escanea para encontrar el resto.", 12f, InventoryLabels.C.MUTED).apply { setPadding(0, ui.dp(6), 0, ui.dp(8)) })
                }
            }
            afterChange(search) { renderList() }

            scan.setOnClickListener {
                val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).enableAutoZoom().build()
                com.gomezmart.app.util.CodeScannerHelper.startScan(activity, options).addOnSuccessListener { b ->
                    val code = b.rawValue?.trim().orEmpty()
                    if (code.isEmpty()) return@addOnSuccessListener
                    val p = products.firstOrNull { pr -> pr.codigo.split(",").any { it.trim() == code } }
                    if (p != null) askCount(p) else Toast.makeText(activity, tr(R.string.c_el_codigo_no_esta_en_tu_2, code), Toast.LENGTH_SHORT).show()
                }
            }

            reset.setOnClickListener {
                if (counted.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(activity)
                    .setTitle(tr(R.string.c_empezar_de_nuevo))
                    .setMessage(tr(R.string.c_se_borrara_lo_que_llevas_contado, counted.size))
                    .setPositiveButton(tr(R.string.c_borrar_conteo)) { _, _ -> counted.clear(); saveCount(activity, counted); renderTiles(); renderList() }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }

            apply.setOnClickListener {
                val diffs = products.filter { p -> counted[p.id]?.let { it != p.stock } == true }
                if (diffs.isEmpty()) return@setOnClickListener
                AlertDialog.Builder(activity)
                    .setTitle(tr(R.string.c_aplicar_diferencias))
                    .setMessage(tr(R.string.c_se_corregira_el_stock_de_producto, diffs.size, InventoryStockOps.REASON_COUNT))
                    .setPositiveButton(tr(R.string.c_aplicar)) { _, _ ->
                        owner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                val db = AppDatabase.getDatabase(activity.applicationContext)
                                diffs.forEach { d ->
                                    val p = db.productDao().getProductById(d.id) ?: return@forEach
                                    InventoryStockOps.setTo(activity, p, counted[d.id] ?: return@forEach, InventoryStockOps.REASON_COUNT)
                                }
                                SyncManager(activity.applicationContext).scheduleOfflineSync()
                            }
                            counted.clear(); saveCount(activity, counted)
                            Toast.makeText(activity, tr(R.string.c_stock_corregido_en_producto_s, diffs.size), Toast.LENGTH_SHORT).show()
                            onChanged()
                            dialog.dismiss()
                        }
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }

            renderTiles()
            renderList()
        }
    }
}
