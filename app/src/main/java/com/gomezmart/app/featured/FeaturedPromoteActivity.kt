package com.gomezmart.app.featured

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.android.billingclient.api.ProductDetails
import com.bumptech.glide.Glide
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ActivityFeaturedPromoteBinding
import com.gomezmart.app.dialog.AiCreditsStoreSheet
import com.gomezmart.app.util.AiCreditsManager
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.FeaturedPurchaseEvent
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.gomezmart.app.util.tr

/**
 * Destacar en el Mercado: productos (selección múltiple) y la página del negocio, pagando con
 * créditos IA o con Google Play, y el rendimiento del negocio (vistas, clics, visitas y cada destacado).
 *
 * Sirve a los tres negocios (PRODUCTS, HOTEL, LOANS). En LOANS no hay productos: solo la página.
 */
class FeaturedPromoteActivity : BaseActivity() {

    companion object {
        const val EXTRA_BUSINESS_TYPE = "BUSINESS_TYPE"
        const val EXTRA_TAB = "TAB"
        const val EXTRA_OPEN = "OPEN"
        const val TAB_STATS = "STATS"
        const val OPEN_PRODUCTS = "PRODUCTS"
        const val OPEN_PAGE = "PAGE"
        /** Opcional: id local del producto que se marca al abrir la lista (Nuevo producto). */
        const val EXTRA_PRESELECT_PRODUCT_ID = "PRESELECT_PRODUCT_ID"
        /** Opcional: 7 o 30, duración que aparece elegida en el pago. */
        const val EXTRA_DAYS = "DAYS"
        private const val PREFS = "AppPrefs"
        private const val KEY_INFO_HIDDEN = "featured_promote_info_hidden"

        fun intent(context: Context, businessType: String, tab: String? = null, open: String? = null): Intent =
            Intent(context, FeaturedPromoteActivity::class.java)
                .putExtra(EXTRA_BUSINESS_TYPE, businessType)
                .apply {
                    if (tab != null) putExtra(EXTRA_TAB, tab)
                    if (open != null) putExtra(EXTRA_OPEN, open)
                }

        fun start(activity: Activity, businessType: String, tab: String? = null, open: String? = null) {
            if (FirebaseAuth.getInstance().currentUser == null) {
                Toast.makeText(activity, tr(R.string.c_inicia_sesion_para_destacar_tu_negocio), Toast.LENGTH_SHORT).show()
                return
            }
            activity.startActivity(intent(activity, businessType, tab, open))
        }
    }

    /** Producto publicado del vendedor (entrada de marketplace_products). */
    private data class OwnItem(val key: String, val name: String, val photoUrl: String)

    private lateinit var binding: ActivityFeaturedPromoteBinding
    private lateinit var businessType: String
    private var billing: BillingManager? = null
    private var playDetails: Map<String, ProductDetails> = emptyMap()
    private var walletTotal: Int = -1
    private var campaigns: List<FeaturedApi.MyCampaign> = emptyList()
    private var storeName: String = ""
    private val uid: String get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()

    /** Cola de compras de Play: un producto por compra (Play no deja fijar la cantidad). */
    private var playQueue: ArrayDeque<String> = ArrayDeque()
    private var playQueueKind: String = FeaturedApi.KIND_PRODUCT
    private var playQueueDays: Int = 7
    private var activeSheet: BottomSheetDialog? = null

    private val featuredListener: (FeaturedPurchaseEvent) -> Unit = { event -> onFeaturedEvent(event) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFeaturedPromoteBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.headerFeatured, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.scrollFeatured, applyTop = false, applyBottom = true)

        businessType = (intent.getStringExtra(EXTRA_BUSINESS_TYPE) ?: "PRODUCTS").uppercase(Locale.US)
            .takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") } ?: "PRODUCTS"
        if (uid.isBlank()) {
            finish()
            return
        }

        binding.btnBackFeatured.setOnClickListener { finish() }
        setupInfoPanel()
        setupTabs()

        val hasProducts = businessType != "LOANS"
        binding.cardPromoteProducts.visibility = if (hasProducts) View.VISIBLE else View.GONE
        binding.tvTopProductsTitle.visibility = if (hasProducts) View.VISIBLE else View.GONE
        if (businessType == "HOTEL") {
            binding.tvProductsTitle.text = tr(R.string.c_destacar_tipos_de_habitacion)
            binding.btnPromoteProducts.text = tr(R.string.c_destacar_habitaciones)
        }

        binding.btnPromoteProducts.setOnClickListener { openProductPicker() }
        binding.btnPromotePage.setOnClickListener {
            openPurchaseSheet(FeaturedApi.KIND_PAGE, listOf("${uid}_$businessType"), storeName.ifBlank { "Tu página" })
        }
        binding.btnFeaturedBuyCredits.setOnClickListener { AiCreditsStoreSheet.show(this, billing) }
        binding.swipeFeatured.setOnRefreshListener { refreshAll() }

        AiCreditsManager.observeWallet(this, this) { w ->
            walletTotal = w.total
            binding.tvFeaturedWallet.text = "✨ ${w.total}"
        }

        billing = BillingManager(applicationContext).also { b ->
            b.startConnection()
            b.queryFeaturedProducts { map -> playDetails = map }
        }
        BillingManager.addFeaturedListener(featuredListener)

        refreshAll()
        when (intent.getStringExtra(EXTRA_OPEN)) {
            OPEN_PRODUCTS -> if (hasProducts) binding.root.post { openProductPicker() }
            OPEN_PAGE -> binding.root.post { binding.btnPromotePage.performClick() }
        }
    }

    override fun onDestroy() {
        BillingManager.removeFeaturedListener(featuredListener)
        billing?.destroy()
        super.onDestroy()
    }

    private val prefs get() = getSharedPreferences(PREFS, MODE_PRIVATE)

    private fun setupInfoPanel() {
        fun apply(hidden: Boolean) {
            binding.cardFeaturedInfo.visibility = if (hidden) View.GONE else View.VISIBLE
            binding.tvShowFeaturedInfo.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        apply(prefs.getBoolean(KEY_INFO_HIDDEN, false))
        binding.btnHideFeaturedInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, true).apply()
            apply(true)
        }
        binding.tvShowFeaturedInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, false).apply()
            apply(false)
        }
    }

    private fun setupTabs() {
        fun show(stats: Boolean) {
            binding.layoutPromote.visibility = if (stats) View.GONE else View.VISIBLE
            binding.layoutStats.visibility = if (stats) View.VISIBLE else View.GONE
            listOf(binding.btnTabPromote to !stats, binding.btnTabStats to stats).forEach { (b, on) ->
                b.setBackgroundColor(if (on) Color.parseColor("#33FFFFFF") else Color.TRANSPARENT)
            }
        }
        binding.toggleFeaturedTabs.addOnButtonCheckedListener { _: MaterialButtonToggleGroup, id: Int, checked: Boolean ->
            if (checked) show(id == R.id.btnTabStats)
        }
        val stats = intent.getStringExtra(EXTRA_TAB) == TAB_STATS
        binding.toggleFeaturedTabs.check(if (stats) R.id.btnTabStats else R.id.btnTabPromote)
        show(stats)
    }

    private fun refreshAll() {
        lifecycleScope.launch {
            val db = FirebaseFirestore.getInstance()
            storeName = runCatching {
                db.collection("marketplace_stores").document("${uid}_$businessType").get().await().getString("name")
            }.getOrNull().orEmpty()
            binding.tvFeaturedBusinessName.text = storeName.ifBlank { businessLabel() }

            val mine = FeaturedApi.myFeatured(businessType)
            if (mine.ok) campaigns = FeaturedApi.parseCampaigns(mine.result)
            renderPromote()
            renderCampaignStats(mine.ok, mine.message)

            val stats = FeaturedApi.businessStats(businessType, 30)
            renderBusinessStats(if (stats.ok) FeaturedApi.parseBusinessStats(stats.result) else null, stats.message)
            binding.swipeFeatured.isRefreshing = false
        }
    }

    private fun businessLabel() = when (businessType) {
        "HOTEL" -> "Tu hospedaje"
        "LOANS" -> "Tu negocio de préstamos"
        else -> "Tu tienda"
    }

    private fun dateText(ms: Long): String =
        if (ms <= 0) "—" else SimpleDateFormat("d MMM", Locale("es")).format(Date(ms))

    private fun renderPromote() {
        val page = campaigns.firstOrNull { it.kind == FeaturedApi.KIND_PAGE && it.targetId == "${uid}_$businessType" }
        binding.tvPageStatus.text = when {
            page == null || (!page.running && page.status != "REMOVED") ->
                "Tu negocio sale en la fila «Destacados» de todo el Mercado. Se compra aparte del plan."
            page.status == "REMOVED" && page.review == "REJECTED" ->
                "Retirado por el equipo: ${page.reviewReason.ifBlank { "no cumple las normas" }}."
            page.running -> "✅ Destacada hasta el ${dateText(page.featuredUntil)}" +
                if (page.review == "PENDING") " · en revisión" else ""
            else -> "Tu destacado venció el ${dateText(page.featuredUntil)}."
        }
        binding.btnPromotePage.text = if (page?.running == true) "Extender destacado" else "Destacar página"
        binding.btnPromotePage.isEnabled = !(page?.status == "REMOVED" && page.review == "REJECTED")

        val activeProducts = campaigns.filter { it.kind == FeaturedApi.KIND_PRODUCT && it.running }
        binding.layoutActiveProducts.removeAllViews()
        binding.tvProductsStatus.text = if (activeProducts.isEmpty()) {
            if (businessType == "HOTEL") "Aún no tienes habitaciones destacadas. Destaca un tipo de habitación y sal en la primera fila de todo el Mercado."
            else "Aún no tienes productos destacados. Destaca uno y sal en la primera fila de todo el Mercado."
        } else {
            "Tienes ${activeProducts.size} destacado${if (activeProducts.size == 1) "" else "s"} activo${if (activeProducts.size == 1) "" else "s"}:"
        }
        activeProducts.take(8).forEach { c ->
            binding.layoutActiveProducts.addView(smallRow(c.photoUrl, c.name.ifBlank { "Producto" },
                "Hasta el ${dateText(c.featuredUntil)}${if (c.review == "PENDING") " · en revisión" else ""}"))
        }
    }

    // ------------------------------------------------------------------------------------
    // Selección de productos
    // ------------------------------------------------------------------------------------

    private fun openProductPicker() {
        val sheet = BottomSheetDialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
        }
        root.addView(text(if (businessType == "HOTEL") "Elige qué habitaciones destacar" else "Elige qué productos destacar", 17f, bold = true))
        root.addView(text("Solo aparecen los publicados en el Mercado.", 12f, color = R.color.slate_500).apply { setPadding(0, dp(2), 0, dp(10)) })
        val progress = ProgressBar(this).apply { layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { gravity = Gravity.CENTER_HORIZONTAL } }
        root.addView(progress)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = androidx.core.widget.NestedScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360))
            addView(list)
        }
        root.addView(scroll)
        val next = MaterialButton(this).apply {
            text = tr(R.string.c_continuar)
            isEnabled = false
            setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(12) }
            setBackgroundColor(ContextCompat.getColor(context, R.color.purple_700))
        }
        root.addView(next)
        sheet.setContentView(root)
        sheet.show()

        val selected = LinkedHashMap<String, OwnItem>()
        fun refreshButton() {
            next.isEnabled = selected.isNotEmpty()
            next.text = if (selected.isEmpty()) "Continuar" else "Continuar con ${selected.size}"
        }

        lifecycleScope.launch {
            val items = runCatching {
                FirebaseFirestore.getInstance().collection("marketplace_products")
                    .whereEqualTo("ownerUid", uid)
                    .whereEqualTo("active", true)
                    .limit(300)
                    .get().await().documents
                    .filter { d ->
                        val hotel = d.getBoolean("isHotel") == true || d.getString("sourceCollection") == "hotel_room_types"
                        if (businessType == "HOTEL") hotel else !hotel
                    }
                    .map { d ->
                        OwnItem(
                            key = d.id,
                            name = d.getString("nombre") ?: d.getString("name") ?: d.getString("title") ?: "Producto",
                            photoUrl = d.getString("photoUrl").orEmpty()
                        )
                    }
                    .sortedBy { it.name.lowercase(Locale.getDefault()) }
            }.getOrElse { emptyList() }
            progress.visibility = View.GONE
            if (items.isEmpty()) {
                list.addView(text(
                    if (businessType == "HOTEL") "Aún no tienes habitaciones publicadas en el Mercado. Publica un tipo de habitación con foto y precio, y vuelve aquí."
                    else "Aún no tienes productos publicados en el Mercado. Publica uno con foto, nombre y precio, y vuelve aquí.",
                    14f, color = R.color.slate_600
                ))
                return@launch
            }
            val activeById = campaigns.filter { it.kind == FeaturedApi.KIND_PRODUCT && it.running }.associateBy { it.targetId }
            items.forEach { item ->
                val active = activeById[item.key]
                val row = LinearLayout(this@FeaturedPromoteActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                }
                val check = CheckBox(this@FeaturedPromoteActivity)
                row.addView(check)
                row.addView(thumb(item.photoUrl))
                val col = LinearLayout(this@FeaturedPromoteActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
                }
                col.addView(text(item.name, 14f, bold = true).apply { maxLines = 2 })
                if (active != null) {
                    col.addView(text("⭐ Destacado hasta el ${dateText(active.featuredUntil)} · se extiende", 11f, color = R.color.amber_700))
                }
                row.addView(col)
                fun toggle(on: Boolean) {
                    if (on && selected.size >= 20) {
                        check.isChecked = false
                        Toast.makeText(this@FeaturedPromoteActivity, tr(R.string.c_puedes_destacar_hasta_20_a_la), Toast.LENGTH_SHORT).show()
                        return
                    }
                    if (on) selected[item.key] = item else selected.remove(item.key)
                    refreshButton()
                }
                check.setOnCheckedChangeListener { _, on -> toggle(on) }
                row.setOnClickListener { check.isChecked = !check.isChecked }
                // Viene de "Destacar al publicar" en Nuevo producto: ese producto ya va marcado.
                val preselect = intent.getStringExtra(EXTRA_PRESELECT_PRODUCT_ID).orEmpty()
                if (preselect.isNotBlank() && item.key.endsWith("_$preselect")) check.isChecked = true
                list.addView(row)
            }
        }

        next.setOnClickListener {
            if (selected.isEmpty()) return@setOnClickListener
            sheet.dismiss()
            val label = if (selected.size == 1) selected.values.first().name else "${selected.size} ${if (businessType == "HOTEL") "habitaciones" else "productos"}"
            openPurchaseSheet(FeaturedApi.KIND_PRODUCT, selected.keys.toList(), label)
        }
    }

    // ------------------------------------------------------------------------------------
    // Pago: 7 o 30 días, con créditos o con Google Play
    // ------------------------------------------------------------------------------------

    private fun openPurchaseSheet(kind: String, targetIds: List<String>, label: String) {
        val sheet = BottomSheetDialog(this)
        activeSheet = sheet
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }
        root.addView(text(if (kind == FeaturedApi.KIND_PAGE) "Destacar página" else "Destacar $label", 17f, bold = true).apply { maxLines = 2 })
        root.addView(text(
            if (kind == FeaturedApi.KIND_PAGE) "«$label» saldrá en la fila «Destacados» de todo el Mercado."
            else "Saldrá en la primera fila del Mercado, de las búsquedas y de su categoría, con la etiqueta «Destacado».",
            12f, color = R.color.slate_500
        ).apply { setPadding(0, dp(2), 0, dp(12)) })

        val toggle = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val b7 = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId(); text = "7 días"; setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val b30 = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            id = View.generateViewId(); text = "30 días"; setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggle.addView(b7)
        toggle.addView(b30)
        root.addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val summary = text("Calculando…", 14f, color = R.color.slate_700).apply { setPadding(0, dp(12), 0, dp(4)) }
        root.addView(summary)
        val status = text("", 12f, color = R.color.red_600).apply { visibility = View.GONE }
        root.addView(status)

        val payCredits = MaterialButton(this).apply {
            setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(12) }
            setBackgroundColor(ContextCompat.getColor(context, R.color.purple_700))
            isEnabled = false
        }
        val payPlay = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(8) }
        }
        root.addView(payCredits)
        root.addView(payPlay)
        sheet.setContentView(root)
        sheet.setOnDismissListener { if (activeSheet === sheet) activeSheet = null }
        sheet.show()

        var days = 7
        var neededCredits = -1
        val requestId = UUID.randomUUID().toString().replace("-", "")

        fun showError(msg: String) {
            status.text = msg
            status.visibility = View.VISIBLE
        }

        fun refreshQuote() {
            status.visibility = View.GONE
            payCredits.isEnabled = false
            summary.text = tr(R.string.c_calculando)
            val productId = FeaturedApi.playProductFor(kind, days)
            val unitPrice = playDetails[productId]?.oneTimePurchaseOfferDetails?.formattedPrice ?: FeaturedApi.FALLBACK_PRICES[productId]
            payPlay.text = if (targetIds.size == 1) "Pagar $unitPrice con Google Play"
            else "Pagar con Google Play ($unitPrice c/u · ${targetIds.size} pagos)"
            lifecycleScope.launch {
                val q = FeaturedApi.quote(kind, businessType, targetIds, days)
                if (!q.ok) {
                    summary.text = ""
                    showError(q.message)
                    return@launch
                }
                val r = q.result
                neededCredits = r?.optInt("totalCredits", -1) ?: -1
                val per = r?.optInt("creditsPerTarget", 0) ?: 0
                val balance = r?.optJSONObject("wallet")?.optInt("total", walletTotal) ?: walletTotal
                val creditsOn = r?.optBoolean("creditsEnabled", true) ?: true
                val playOn = r?.optBoolean("playEnabled", true) ?: true
                summary.text = tr(R.string.c_dias_credito_por, days, per, if (per == 1) "" else "s", if (kind == FeaturedApi.KIND_PAGE) "página" else "elemento") +
                    "\nTotal: $neededCredits créditos · Tienes $balance"
                payCredits.visibility = if (creditsOn) View.VISIBLE else View.GONE
                payCredits.isEnabled = creditsOn && balance >= neededCredits
                payCredits.text = if (balance >= neededCredits) "Pagar con $neededCredits créditos"
                else "Te faltan ${neededCredits - balance} créditos"
                payPlay.visibility = if (playOn) View.VISIBLE else View.GONE
            }
        }

        toggle.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            days = if (id == b30.id) 30 else 7
            refreshQuote()
        }
        toggle.check(if (intent.getIntExtra(EXTRA_DAYS, 7) == 30) b30.id else b7.id)

        payCredits.setOnClickListener {
            payCredits.isEnabled = false
            payPlay.isEnabled = false
            summary.text = tr(R.string.c_activando)
            lifecycleScope.launch {
                val r = FeaturedApi.payWithCredits(kind, businessType, targetIds, days, requestId)
                payPlay.isEnabled = true
                if (r.ok) {
                    sheet.dismiss()
                    Toast.makeText(this@FeaturedPromoteActivity, tr(R.string.c_listo_ya_esta_destacado_lo_revisaremos), Toast.LENGTH_LONG).show()
                    refreshAll()
                } else {
                    showError(r.message)
                    refreshQuote()
                }
            }
        }

        payPlay.setOnClickListener {
            if (playDetails[FeaturedApi.playProductFor(kind, days)] == null) {
                showError(tr(R.string.c_google_play_aun_no_ofrece_este))
                billing?.queryFeaturedProducts { map -> playDetails = map }
                return@setOnClickListener
            }
            playQueue = ArrayDeque(targetIds)
            playQueueKind = kind
            playQueueDays = days
            launchNextPlay()
        }
    }

    /** Prepara el intento del siguiente producto de la cola y abre Google Play. */
    private fun launchNextPlay() {
        val target = playQueue.removeFirstOrNull() ?: return
        val productId = FeaturedApi.playProductFor(playQueueKind, playQueueDays)
        val details = playDetails[productId] ?: return
        lifecycleScope.launch {
            val prep = FeaturedApi.prepare(playQueueKind, businessType, listOf(target), playQueueDays)
            val intentId = prep.result?.optString("intentId").orEmpty()
            if (!prep.ok || intentId.isBlank()) {
                playQueue.clear()
                Toast.makeText(this@FeaturedPromoteActivity, prep.message.ifBlank { "No se pudo preparar la compra." }, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (billing?.launchFeaturedPurchase(this@FeaturedPromoteActivity, details, intentId) != true) {
                playQueue.clear()
                Toast.makeText(this@FeaturedPromoteActivity, tr(R.string.c_no_se_pudo_abrir_google_play), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun onFeaturedEvent(event: FeaturedPurchaseEvent) {
        when (event) {
            is FeaturedPurchaseEvent.Activated -> {
                if (playQueue.isNotEmpty()) {
                    Toast.makeText(this, tr(R.string.c_activado_faltan, playQueue.size), Toast.LENGTH_SHORT).show()
                    launchNextPlay()
                } else {
                    activeSheet?.dismiss()
                    Toast.makeText(this, tr(R.string.c_listo_ya_esta_destacado_lo_revisaremos), Toast.LENGTH_LONG).show()
                }
                refreshAll()
            }
            FeaturedPurchaseEvent.Pending -> {
                playQueue.clear()
                Toast.makeText(this, tr(R.string.c_pago_pendiente_se_activara_cuando_google), Toast.LENGTH_LONG).show()
            }
            FeaturedPurchaseEvent.Canceled -> playQueue.clear()
            is FeaturedPurchaseEvent.Failed -> {
                playQueue.clear()
                Toast.makeText(this, event.message.ifBlank { "No se pudo activar el destacado." }, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Rendimiento
    // ------------------------------------------------------------------------------------

    private fun renderCampaignStats(ok: Boolean, error: String) {
        val box = binding.layoutCampaignStats
        box.removeAllViews()
        if (!ok) {
            box.addView(text(error.ifBlank { "No se pudo cargar." }, 13f, color = R.color.slate_500))
            return
        }
        if (campaigns.isEmpty()) {
            box.addView(text("Aún no has destacado nada. En la pestaña Destacar eliges qué destacar y por cuántos días.", 13f, color = R.color.slate_500))
            return
        }
        campaigns.forEach { c ->
            val state = when {
                c.status == "REMOVED" && c.review == "REJECTED" -> "Retirado: ${c.reviewReason.ifBlank { "no cumple las normas" }}"
                c.status == "REMOVED" -> "Retirado"
                c.running && c.review == "PENDING" -> "Activo hasta el ${dateText(c.featuredUntil)} · en revisión"
                c.running -> "Activo hasta el ${dateText(c.featuredUntil)}"
                else -> "Venció el ${dateText(c.featuredUntil)}"
            }
            val ctr = if (c.impressions > 0) " · ${(c.clicks * 100.0 / c.impressions).let { String.format(Locale.US, "%.1f", it) }}% de clics" else ""
            val title = (if (c.kind == FeaturedApi.KIND_PAGE) "🏪 " else "⭐ ") + c.name.ifBlank { if (c.kind == FeaturedApi.KIND_PAGE) "Tu página" else "Producto" }
            box.addView(card(c.photoUrl, title, state, "${c.impressions} vistas · ${c.clicks} clics$ctr"))
        }
    }

    private fun renderBusinessStats(stats: FeaturedApi.BusinessStats?, error: String) {
        fun tile(v: TextView, n: Int, label: String) { v.text = "$n\n$label" }
        if (stats == null) {
            binding.layoutTopProducts.removeAllViews()
            binding.layoutTopProducts.addView(text(error.ifBlank { "No se pudo cargar el rendimiento." }, 13f, color = R.color.slate_500))
            return
        }
        tile(binding.tvStatPageVisits, stats.pageVisits, "visitas a la página")
        tile(binding.tvStatProductViews, stats.productViews, "vistas de productos")
        tile(binding.tvStatProductClicks, stats.productClicks, "clics en productos")
        listOf(binding.tvStatPageVisits, binding.tvStatProductViews, binding.tvStatProductClicks).forEach {
            it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        binding.layoutTopProducts.removeAllViews()
        if (businessType == "LOANS") return
        val top = stats.products.filter { it.views + it.clicks > 0 }.take(15)
        if (top.isEmpty()) {
            binding.layoutTopProducts.addView(text("Cuando los compradores abran tus productos verás aquí cuáles atraen más.", 13f, color = R.color.slate_500))
            return
        }
        top.forEach { p ->
            binding.layoutTopProducts.addView(smallRow(p.photoUrl, p.name.ifBlank { "Producto" }, "${p.views} vistas · ${p.clicks} clics"))
        }
    }

    // ------------------------------------------------------------------------------------
    // Vistas pequeñas
    // ------------------------------------------------------------------------------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun text(value: String, sizeSp: Float, bold: Boolean = false, color: Int = R.color.slate_900): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(ContextCompat.getColor(context, color))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun thumb(url: String): ImageView = ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(ContextCompat.getColor(context, R.color.slate_100))
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
            }
        }
        if (url.isNotBlank()) Glide.with(this@FeaturedPromoteActivity).load(url).centerCrop().into(this)
    }

    private fun smallRow(photo: String, title: String, subtitle: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(thumb(photo))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
            addView(text(title, 14f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(text(subtitle, 12f, color = R.color.slate_500))
        })
    }

    private fun card(photo: String, title: String, state: String, numbers: String): View =
        MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            radius = dp(14).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = ContextCompat.getColor(context, R.color.slate_200)
            setCardBackgroundColor(Color.WHITE)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                addView(thumb(photo))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
                    addView(text(title, 14f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView(text(state, 12f, color = R.color.slate_600))
                    addView(text(numbers, 13f, bold = true, color = R.color.purple_700))
                })
            })
        }
}
