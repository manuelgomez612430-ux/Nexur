package com.gomezmart.app.dialog

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.android.billingclient.api.ProductDetails
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.gomezmart.app.R
import com.gomezmart.app.util.AiCreditPurchaseEvent
import com.gomezmart.app.util.AiCreditsManager
import com.gomezmart.app.util.AiFreeTrialCard
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.RewardedAdManager
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.firebase.firestore.FirebaseFirestore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Tienda de créditos IA: saldo total y desglose, aviso de regalos de los planes (ocultable),
 * 3 packs con el precio local de Google Play e historial de movimientos.
 */
object AiCreditsStoreSheet {

    private const val PREF_GIFTS_HIDDEN = "ai_credits_plan_gifts_hidden"

    /** Créditos IA por anuncios: apagado (decisión de negocio). El código SSV del servidor se conserva. */
    private const val ADS_REWARD_UI_ENABLED = false

    /**
     * Chip "✨ X créditos" del inicio de cada sistema (Productos, Hotel, Préstamos). Solo para el
     * gestor con sesión (no invitados ni colaboradores); el fragment ya es de un sistema instalado.
     */
    fun bindChip(
        fragment: androidx.fragment.app.Fragment,
        chip: MaterialButton,
        billingProvider: () -> BillingManager? = { null }
    ) {
        val ctx = fragment.context ?: return
        val isCollaborator = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getBoolean("is_collaborator_mode", false)
        val user = FirebaseAuth.getInstance().currentUser
        if (isCollaborator || user == null || user.isAnonymous) {
            chip.visibility = View.GONE
            return
        }
        chip.visibility = View.VISIBLE
        val observing = AiCreditsManager.observeWallet(ctx, fragment.viewLifecycleOwner) { w ->
            chip.text = tr(R.string.c_credito, w.total, if (w.total == 1) "" else "s")
        }
        if (!observing) chip.text = tr(R.string.c_creditos_ia)
        chip.setOnClickListener {
            val activity = fragment.activity ?: return@setOnClickListener
            show(activity, billingProvider())
        }
    }

    fun show(activity: Activity, billingManager: BillingManager? = null, onDismiss: (() -> Unit)? = null) {
        if (FirebaseAuth.getInstance().currentUser == null) {
            Toast.makeText(activity, tr(R.string.c_inicia_sesion_para_ver_tus_creditos), Toast.LENGTH_SHORT).show()
            return
        }
        val ownsBilling = billingManager == null
        val billing = billingManager ?: BillingManager(activity.applicationContext).also { it.startConnection() }

        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_ai_credits_store, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        // Edge-to-edge: que el título, la X y el saldo no queden bajo la barra de estado.
        com.gomezmart.app.util.SheetStatusBarInsets.apply(dialog, view)

        val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val d = activity.resources.displayMetrics.density

        val cardBalance = view.findViewById<MaterialCardView>(R.id.cardAiCreditsBalance)
        val tvPlanLabel = view.findViewById<TextView>(R.id.tvAiCreditsPlanLabel)
        val tvTotal = view.findViewById<TextView>(R.id.tvAiCreditsTotal)
        val tvEquivalent = view.findViewById<TextView>(R.id.tvAiCreditsEquivalent)
        val tvFromPlan = view.findViewById<TextView>(R.id.tvAiCreditsFromPlan)
        val tvPurchased = view.findViewById<TextView>(R.id.tvAiCreditsPurchased)
        val cardGifts = view.findViewById<View>(R.id.cardAiPlanGifts)
        val tvPlanGiftsText = view.findViewById<TextView>(R.id.tvAiPlanGiftsText)
        val btnSeePlans = view.findViewById<MaterialButton>(R.id.btnAiPlanGiftsSeePlans)
        val btnHideGifts = view.findViewById<View>(R.id.btnHideAiPlanGifts)
        val tvShowGifts = view.findViewById<View>(R.id.tvShowAiPlanGifts)
        val containerPacks = view.findViewById<LinearLayout>(R.id.containerAiCreditPacks)
        val tvStatus = view.findViewById<TextView>(R.id.tvAiCreditsStatus)
        val btnToggleLedger = view.findViewById<MaterialButton>(R.id.btnToggleAiLedger)
        val containerLedger = view.findViewById<LinearLayout>(R.id.containerAiLedger)
        val cardAd = view.findViewById<View>(R.id.cardAiAdReward)
        val tvAdInfo = view.findViewById<TextView>(R.id.tvAiAdRewardInfo)
        val progressAd = view.findViewById<LinearProgressIndicator>(R.id.progressAiAdReward)
        val tvAdProgress = view.findViewById<TextView>(R.id.tvAiAdRewardProgress)
        val btnWatchAd = view.findViewById<MaterialButton>(R.id.btnAiWatchAd)

        view.findViewById<View>(R.id.btnCloseAiCredits).setOnClickListener { dialog.dismiss() }

        val activeTier = BillingManager.getActiveTier(activity)

        // Opción A: las recargas no tienen bono por plan. El banner muestra la cuota mensual REAL del
        // plan pagado (15 / 40 / 100 / 250). La CORTESÍA no incluye créditos IA mensuales (servidor).
        val canonicalTier = BillingManager.normalizeTier(activeTier)
        val isCourtesy = BillingManager.hasActiveCourtesyPlan(activity)
        val monthlyQuota = BillingManager.getMonthlyAiCredits(canonicalTier)
        val planName = when (canonicalTier) {
            BillingManager.TIER_VIP -> "💎 Plan VIP"
            BillingManager.TIER_BUSINESS -> "👑 Plan Empresarial"
            BillingManager.TIER_PRO -> "🛡️ Plan Profesional"
            BillingManager.TIER_BASIC -> tr(R.string.c_plan_basico)
            else -> ""
        }
        when {
            canonicalTier == BillingManager.TIER_FREE -> {
                tvPlanLabel.text = tr(R.string.c_tu_saldo)
                tvPlanGiftsText.text = tr(R.string.c_los_planes_pagados_incluyen_creditos_ia)
                btnSeePlans.visibility = View.VISIBLE
                btnSeePlans.text = tr(R.string.c_ver_planes)
            }
            isCourtesy -> {
                tvPlanLabel.text = tr(R.string.c_cortesia, planName)
                tvPlanGiftsText.text = tr(R.string.c_tu_es_de_cortesia_no_incluye, planName) +
                    tr(R.string.c_puedes_usar_la_prueba_gratis_del)
                btnSeePlans.visibility = View.GONE
            }
            else -> {
                val gold = canonicalTier == BillingManager.TIER_BUSINESS || canonicalTier == BillingManager.TIER_VIP
                cardBalance.strokeColor = Color.parseColor(if (gold) "#D97706" else "#2563EB")
                cardBalance.setCardBackgroundColor(Color.parseColor(if (gold) "#FFFBEB" else "#EFF6FF"))
                tvPlanLabel.text = tr(R.string.c_creditos_mes, planName, monthlyQuota)
                tvPlanLabel.setTextColor(Color.parseColor(if (gold) "#B45309" else "#1D4ED8"))
                tvPlanGiftsText.text = tr(R.string.c_te_regala_creditos_ia_cada_mes, planName, monthlyQuota)
                btnSeePlans.visibility = if (canonicalTier == BillingManager.TIER_VIP) View.GONE else View.VISIBLE
                btnSeePlans.text = tr(R.string.c_ver_planes)
            }
        }

        btnSeePlans.setOnClickListener {
            dialog.dismiss()
            val subBilling = if (ownsBilling) {
                BillingManager(activity.applicationContext).also { it.startConnection() }
            } else {
                billing
            }
            BillingManager.showSubscriptionBottomSheet(activity, subBilling, BillingManager.TIER_VIP_30)
        }

        // Créditos por anuncios: la configuración (anuncios por crédito, tope) la decide el servidor.
        var adConfig = AiCreditsManager.parseAdRewardConfig(null)
        var lastWallet = AiCreditsManager.cachedWallet(activity) ?: AiCreditsManager.Wallet(0, 0)
        var adState = RewardedAdManager.state
        var waitingAdCredit = false
        fun renderAd() {
            val w = lastWallet
            // Créditos por anuncios apagados en la UI (el SSV del servidor sigue, apagado por config).
            val adsOn = ADS_REWARD_UI_ENABLED && adConfig.enabled && RewardedAdManager.isAvailable
            cardAd.visibility = if (adsOn) View.VISIBLE else View.GONE
            if (!adsOn) return
            val perCredit = if (w.adViewsPerCredit > 0) w.adViewsPerCredit else adConfig.viewsPerCredit
            val progress = w.adProgress.coerceIn(0, perCredit)
            val cap = if (w.adDailyCap > 0) w.adDailyCap else adConfig.dailyViewCap
            val capped = w.adViewsTodayAt(System.currentTimeMillis()) >= cap
            val earnedNote = if (w.rewardCredits > 0) {
                tr(R.string.c_ya_tienes_credito_ganado_con_anuncios, w.rewardCredits, if (w.rewardCredits == 1) "" else "s", if (w.rewardCredits == 1) "" else "s")
            } else ""
            tvAdInfo.text = tr(R.string.c_mira_anuncios_completos_cada_anuncios_re, perCredit, earnedNote)
            progressAd.max = perCredit
            progressAd.setProgressCompat(progress, true)
            val left = perCredit - progress
            tvAdProgress.text = when {
                capped -> tr(R.string.c_llegaste_al_limite_de_anuncios_por, cap)
                waitingAdCredit -> tr(R.string.c_sumando_tu_anuncio_de, progress, perCredit)
                else -> tr(R.string.c_de_anuncios_faltan_para_tu_proxima, progress, perCredit, left)
            }
            when {
                capped -> {
                    btnWatchAd.isEnabled = false
                    btnWatchAd.text = tr(R.string.c_limite_diario_alcanzado)
                }
                adState == RewardedAdManager.State.READY -> {
                    btnWatchAd.isEnabled = true
                    btnWatchAd.text = tr(R.string.c_ver_anuncio_1_punto)
                }
                adState == RewardedAdManager.State.FAILED -> {
                    btnWatchAd.isEnabled = true
                    btnWatchAd.text = tr(R.string.c_no_hay_anuncios_ahora_reintentar)
                }
                else -> {
                    btnWatchAd.isEnabled = false
                    btnWatchAd.text = tr(R.string.c_cargando_anuncio)
                }
            }
        }

        fun renderWallet(w: AiCreditsManager.Wallet) {
            if (w.adProgress != lastWallet.adProgress || w.rewardCredits != lastWallet.rewardCredits) {
                waitingAdCredit = false
            }
            lastWallet = w
            tvTotal.text = w.total.toString()
            val products = w.productsEquivalent
            tvEquivalent.text = tr(R.string.c_creditos_alcanza_para_producto_con_fotos, products, if (products == 1) "" else "s")
            tvFromPlan.text = tr(R.string.c_del_plan_se_renuevan_cada_ciclo, w.planCredits)
            tvPurchased.text = if (w.rewardCredits > 0) {
                "🛒 Comprados: ${w.purchasedCredits}\n📺 Por anuncios: ${w.rewardCredits}"
            } else {
                "🛒 Comprados: ${w.purchasedCredits}\nNo caducan"
            }
            renderAd()
        }
        renderWallet(lastWallet)
        val freeTrialCard = AiFreeTrialCard(view.findViewById(R.id.cardAiFreeTrial))
        val walletRegistration = AiCreditsManager.listenWallet(activity) { w ->
            if (dialog.isShowing) {
                renderWallet(w)
                freeTrialCard.render(w)
            }
        }

        // Aviso de regalos de los planes: Ocultar visible + píldora para volver a mostrar (se recuerda).
        fun applyGiftsVisibility(hidden: Boolean) {
            cardGifts.visibility = if (hidden) View.GONE else View.VISIBLE
            tvShowGifts.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        applyGiftsVisibility(prefs.getBoolean(PREF_GIFTS_HIDDEN, false))
        btnHideGifts.setOnClickListener {
            prefs.edit().putBoolean(PREF_GIFTS_HIDDEN, true).apply()
            applyGiftsVisibility(true)
        }
        tvShowGifts.setOnClickListener {
            prefs.edit().putBoolean(PREF_GIFTS_HIDDEN, false).apply()
            applyGiftsVisibility(false)
        }

        fun showStatus(text: String?) {
            tvStatus.text = text.orEmpty()
            tvStatus.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        if (ADS_REWARD_UI_ENABLED) FirebaseFirestore.getInstance().collection("app_config").document("ai_ad_rewards").get()
            .addOnSuccessListener { snap ->
                adConfig = AiCreditsManager.parseAdRewardConfig(snap.data)
                if (dialog.isShowing) {
                    renderAd()
                    if (adConfig.enabled && RewardedAdManager.isAvailable) RewardedAdManager.preload(activity)
                }
            }
            .addOnFailureListener {
                if (dialog.isShowing && RewardedAdManager.isAvailable) RewardedAdManager.preload(activity)
            }
        RewardedAdManager.setListener { st ->
            adState = st
            if (dialog.isShowing) renderAd()
        }
        btnWatchAd.setOnClickListener {
            if (adState == RewardedAdManager.State.FAILED) {
                RewardedAdManager.preload(activity)
                return@setOnClickListener
            }
            val shown = RewardedAdManager.show(
                activity,
                onEarned = {
                    waitingAdCredit = true
                    // Si el aviso del servidor no llega (sin red o AdMob demorado), no dejar el
                    // "Sumando…" para siempre: el punto igual se suma cuando Google lo confirme.
                    view.postDelayed({
                        if (dialog.isShowing && waitingAdCredit) {
                            waitingAdCredit = false
                            renderAd()
                            showStatus(tr(R.string.c_google_aun_no_confirma_tu_ultimo))
                        }
                    }, 60_000L)
                },
                onClosed = { earned ->
                    if (dialog.isShowing) {
                        showStatus(
                            if (earned) "✅ ¡Gracias! Tu anuncio se suma en unos segundos."
                            else tr(R.string.c_el_anuncio_se_cerro_antes_de)
                        )
                        renderAd()
                    }
                }
            )
            if (!shown) showStatus(tr(R.string.c_preparando_el_anuncio_intentalo_en_unos))
        }

        // Packs: se pintan con precio de referencia y se actualizan con el precio real de Play.
        var packDetails: Map<String, ProductDetails> = emptyMap()
        fun renderPacks() {
            containerPacks.removeAllViews()
            BillingManager.AI_CREDIT_PACKS.entries.forEachIndexed { index, (productId, credits) ->
                val offer = AiCreditsManager.packCreditsForTier(credits, activeTier)
                val price = packDetails[productId]?.oneTimePurchaseOfferDetails?.formattedPrice
                    ?: BillingManager.AI_CREDIT_PACK_FALLBACK_PRICES[productId].orEmpty()
                val best = productId == BillingManager.PRODUCT_ID_AI_CREDITS_210
                val card = MaterialCardView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { if (index > 0) topMargin = (8 * d).toInt() }
                    radius = 16 * d
                    cardElevation = 0f
                    strokeWidth = ((if (best) 2f else 1.2f) * d).toInt()
                    strokeColor = ContextCompat.getColor(activity, if (best) R.color.amber_600 else R.color.slate_200)
                    setCardBackgroundColor(ContextCompat.getColor(activity, if (best) R.color.amber_50 else R.color.white))
                    isClickable = true
                    isFocusable = true
                }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                }
                val texts = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                if (best) {
                    // Insignia separada (antes era "· MEJOR PRECIO" pegado al título).
                    texts.addView(TextView(activity).apply {
                        text = tr(R.string.c_mejor_precio)
                        textSize = 10f
                        letterSpacing = 0.06f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 10 * d
                            setColor(ContextCompat.getColor(activity, R.color.amber_600))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = (4 * d).toInt() }
                    })
                }
                texts.addView(TextView(activity).apply {
                    text = tr(R.string.c_creditos, offer.totalCredits)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_900))
                })
                texts.addView(TextView(activity).apply {
                    text = tr(R.string.c_creditos_productos, offer.totalCredits, offer.productsEquivalent)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_500))
                })
                val buy = MaterialButton(activity).apply {
                    text = price
                    textSize = 13f
                    isAllCaps = false
                    cornerRadius = (14 * d).toInt()
                    backgroundTintList = android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(activity, if (best) R.color.amber_600 else R.color.purple_600)
                    )
                }
                val onBuy = View.OnClickListener {
                    val details = packDetails[productId]
                    if (details == null) {
                        showStatus(tr(R.string.c_conectando_con_google_play_intentalo_en))
                        billing.queryAiCreditPacks { map ->
                            packDetails = map
                            if (dialog.isShowing) renderPacks()
                            if (map.isEmpty()) showStatus(tr(R.string.c_los_paquetes_de_creditos_aun_no))
                        }
                        return@OnClickListener
                    }
                    showStatus(null)
                    if (!billing.launchAiCreditPurchase(activity, details)) {
                        showStatus(tr(R.string.c_no_se_pudo_abrir_google_play_2))
                    }
                }
                buy.setOnClickListener(onBuy)
                card.setOnClickListener(onBuy)
                row.addView(texts)
                row.addView(buy)
                card.addView(row)
                containerPacks.addView(card)
            }
        }
        renderPacks()
        billing.queryAiCreditPacks { map ->
            packDetails = map
            if (dialog.isShowing) renderPacks()
        }

        // Historial colapsable.
        var ledgerOpen = false
        fun renderLedger(entries: List<AiCreditsManager.LedgerEntry>) {
            containerLedger.removeAllViews()
            if (entries.isEmpty()) {
                containerLedger.addView(TextView(activity).apply {
                    text = tr(R.string.c_aun_no_hay_movimientos)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_500))
                })
                return
            }
            val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            entries.forEach { e ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
                }
                row.addView(TextView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = "${AiCreditsManager.ledgerLabel(e.type)}\n${if (e.createdAt > 0) fmt.format(Date(e.createdAt)) else ""}"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_700))
                })
                row.addView(TextView(activity).apply {
                    val delta = e.delta
                    text = if (delta > 0) "+$delta" else delta.toString()
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(if (delta >= 0) "#15803D" else "#B91C1C"))
                })
                containerLedger.addView(row)
            }
        }
        btnToggleLedger.setOnClickListener {
            ledgerOpen = !ledgerOpen
            containerLedger.visibility = if (ledgerOpen) View.VISIBLE else View.GONE
            btnToggleLedger.text = if (ledgerOpen) "🧾 Ocultar historial ▴" else "🧾 Ver historial ▾"
            if (ledgerOpen) AiCreditsManager.loadRecentLedger { if (dialog.isShowing) renderLedger(it) }
        }

        val purchaseListener: (AiCreditPurchaseEvent) -> Unit = { event ->
            if (dialog.isShowing) {
                when (event) {
                    is AiCreditPurchaseEvent.Credited -> {
                        showStatus(tr(R.string.c_listo_se_sumaron_creditos_a_tu, event.credits))
                        if (ledgerOpen) AiCreditsManager.loadRecentLedger { renderLedger(it) }
                    }
                    AiCreditPurchaseEvent.Pending -> showStatus(tr(R.string.c_tu_pago_esta_pendiente_los_creditos))
                    AiCreditPurchaseEvent.Canceled -> showStatus(null)
                    is AiCreditPurchaseEvent.Failed -> showStatus(
                        if (event.code == "PLAY_API_NOT_CONFIGURED") "⏳ ${event.message}" else "⚠️ ${event.message}"
                    )
                }
            }
        }
        BillingManager.addAiCreditListener(purchaseListener)

        dialog.setOnDismissListener {
            BillingManager.removeAiCreditListener(purchaseListener)
            RewardedAdManager.setListener(null)
            walletRegistration?.remove()
            if (ownsBilling) billing.destroy()
            onDismiss?.invoke()
        }
        dialog.show()
    }
}
