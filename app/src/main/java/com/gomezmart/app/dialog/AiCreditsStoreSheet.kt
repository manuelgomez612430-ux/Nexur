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
import com.gomezmart.app.util.BillingManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tienda de créditos IA: saldo total y desglose, aviso de regalos de los planes (ocultable),
 * 3 packs con el precio local de Google Play e historial de movimientos.
 */
object AiCreditsStoreSheet {

    private const val PREF_GIFTS_HIDDEN = "ai_credits_plan_gifts_hidden"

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
            chip.text = "✨ ${w.total} crédito${if (w.total == 1) "" else "s"}"
        }
        if (!observing) chip.text = "✨ Créditos IA"
        chip.setOnClickListener {
            val activity = fragment.activity ?: return@setOnClickListener
            show(activity, billingProvider())
        }
    }

    fun show(activity: Activity, billingManager: BillingManager? = null, onDismiss: (() -> Unit)? = null) {
        if (FirebaseAuth.getInstance().currentUser == null) {
            Toast.makeText(activity, "Inicia sesión para ver tus créditos IA", Toast.LENGTH_SHORT).show()
            return
        }
        val ownsBilling = billingManager == null
        val billing = billingManager ?: BillingManager(activity.applicationContext).also { it.startConnection() }

        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_ai_credits_store, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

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

        view.findViewById<View>(R.id.btnCloseAiCredits).setOnClickListener { dialog.dismiss() }

        val activeTier = BillingManager.getActiveTier(activity)

        // Marco por plan: azul Profesional (+10%), dorado Empresarial (+20%).
        when (activeTier) {
            BillingManager.TIER_VIP_30 -> {
                cardBalance.strokeColor = Color.parseColor("#D97706")
                cardBalance.setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                tvPlanLabel.text = "👑 Plan Empresarial · +20% en recargas"
                tvPlanLabel.setTextColor(Color.parseColor("#B45309"))
                tvPlanGiftsText.text = "👑 Tu Plan Empresarial activo te regala 15 créditos cada mes y suma +20% extra automático en cada recarga."
                btnSeePlans.visibility = View.GONE
            }
            BillingManager.TIER_PRO_15 -> {
                cardBalance.strokeColor = Color.parseColor("#2563EB")
                cardBalance.setCardBackgroundColor(Color.parseColor("#EFF6FF"))
                tvPlanLabel.text = "🛡️ Plan Profesional · +10% en recargas"
                tvPlanLabel.setTextColor(Color.parseColor("#1D4ED8"))
                tvPlanGiftsText.text = "🛡️ Con tu Plan Profesional recibes +10% extra en cada recarga.\n👑 Sube a Empresarial: 45 créditos de bienvenida + 15/mes + 20% extra al recargar."
                btnSeePlans.visibility = View.VISIBLE
                btnSeePlans.text = "Subir a Empresarial 👑"
            }
            else -> {
                tvPlanLabel.text = "Tu saldo"
                tvPlanGiftsText.text = "🎁 Los planes regalan créditos y más valor al recargar:\n• Profesional: 18 bienvenida + 6/mes + 10% extra\n• Empresarial: 45 bienvenida + 15/mes + 20% extra"
                btnSeePlans.visibility = View.VISIBLE
                btnSeePlans.text = "Ver Planes y Regalos ⭐"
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

        fun renderWallet(w: AiCreditsManager.Wallet) {
            tvTotal.text = w.total.toString()
            val products = w.productsEquivalent
            tvEquivalent.text = "créditos · alcanza para $products producto${if (products == 1) "" else "s"} con fotos IA"
            tvFromPlan.text = "🎁 Del plan: ${w.planCredits}\nSe renuevan cada ciclo"
            tvPurchased.text = "🛒 Comprados: ${w.purchasedCredits}\nNo caducan"
        }
        renderWallet(AiCreditsManager.cachedWallet(activity) ?: AiCreditsManager.Wallet(0, 0))
        val walletRegistration = AiCreditsManager.listenWallet(activity) { w ->
            if (dialog.isShowing) renderWallet(w)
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
                texts.addView(TextView(activity).apply {
                    val baseTitle = if (offer.bonusCredits > 0) {
                        "✨ ${offer.totalCredits} créditos (+${offer.bonusCredits} gratis)"
                    } else {
                        "✨ $credits créditos"
                    }
                    text = baseTitle + if (best) "  ·  MEJOR PRECIO" else ""
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_900))
                })
                texts.addView(TextView(activity).apply {
                    text = if (offer.bonusCredits > 0) {
                        "$credits base + ${offer.bonusPercent}% de tu plan = ${offer.productsEquivalent} productos"
                    } else {
                        "$credits créditos = ${offer.productsEquivalent} productos · Hasta +20% con Plan"
                    }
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
                        showStatus("Conectando con Google Play… inténtalo en unos segundos.")
                        billing.queryAiCreditPacks { map ->
                            packDetails = map
                            if (dialog.isShowing) renderPacks()
                            if (map.isEmpty()) showStatus("Los paquetes de créditos aún no están disponibles en Google Play.")
                        }
                        return@OnClickListener
                    }
                    showStatus(null)
                    if (!billing.launchAiCreditPurchase(activity, details)) {
                        showStatus("No se pudo abrir Google Play. Inténtalo de nuevo.")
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
                    text = "Aún no hay movimientos."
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
                        showStatus("✅ ¡Listo! Se sumaron ${event.credits} créditos a tu saldo.")
                        if (ledgerOpen) AiCreditsManager.loadRecentLedger { renderLedger(it) }
                    }
                    AiCreditPurchaseEvent.Pending -> showStatus("⏳ Tu pago está pendiente. Los créditos llegarán cuando Google Play lo confirme.")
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
            walletRegistration?.remove()
            if (ownsBilling) billing.destroy()
            onDismiss?.invoke()
        }
        dialog.show()
    }
}
