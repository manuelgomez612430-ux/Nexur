package com.gomezmart.app.dialog

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.android.billingclient.api.ProductDetails
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.R
import com.gomezmart.app.util.BillingManager
import java.util.Locale
import kotlin.math.max

/**
 * BottomSheet unificado de los 5 planes de GoMezMart (Greenter + CDT gratuito):
 * - Gratis (S/ 0 · Local · 20 MB · 25 SUNAT/mes)
 * - Básico (S/ 19.90/mes · 250 SUNAT/mes)
 * - Profesional (S/ 29.90/mes · 500 SUNAT/mes)
 * - Empresarial (S/ 89.90/mes · 1,500 SUNAT/mes · Recomendado)
 * - VIP (S/ 179.90/mes · 5,000 SUNAT/mes · Alto Volumen / Hoteles)
 */
object SubscriptionPlansBottomSheet {

    private data class PlanTheme(
        val tier: String,
        val strokeColor: Int,
        val accentDark: Int,
        val softBg: Int,
        val iconBg: Int,
        val stripBorder: Int,
        val defaultBadgeText: String,
        val ctaPrefix: String
    )

    private val PLAN_THEMES: Map<String, PlanTheme> = mapOf(
        BillingManager.TIER_BASIC to PlanTheme(
            tier = BillingManager.TIER_BASIC,
            strokeColor = 0xFF059669.toInt(),
            accentDark = 0xFF047857.toInt(),
            softBg = 0xFFECFDF5.toInt(),
            iconBg = 0xFFD1FAE5.toInt(),
            stripBorder = 0xFFA7F3D0.toInt(),
            defaultBadgeText = "INICIO",
            ctaPrefix = "Activar Plan Básico"
        ),
        BillingManager.TIER_PRO to PlanTheme(
            tier = BillingManager.TIER_PRO,
            strokeColor = 0xFF2563EB.toInt(),
            accentDark = 0xFF1D4ED8.toInt(),
            softBg = 0xFFF0F7FF.toInt(),
            iconBg = 0xFFDBEAFE.toInt(),
            stripBorder = 0xFFBFDBFE.toInt(),
            defaultBadgeText = "POPULAR",
            ctaPrefix = "Activar Plan Profesional"
        ),
        BillingManager.TIER_BUSINESS to PlanTheme(
            tier = BillingManager.TIER_BUSINESS,
            strokeColor = 0xFFD97706.toInt(),
            accentDark = 0xFFB45309.toInt(),
            softBg = 0xFFFFFBEB.toInt(),
            iconBg = 0xFFFEF3C7.toInt(),
            stripBorder = 0xFFFDE68A.toInt(),
            defaultBadgeText = "RECOMENDADO",
            ctaPrefix = "👑 Activar Plan Empresarial"
        ),
        BillingManager.TIER_VIP to PlanTheme(
            tier = BillingManager.TIER_VIP,
            strokeColor = 0xFF7C3AED.toInt(),
            accentDark = 0xFF6D28D9.toInt(),
            softBg = 0xFFF5F3FF.toInt(),
            iconBg = 0xFFEDE9FE.toInt(),
            stripBorder = 0xFFDDD6FE.toInt(),
            defaultBadgeText = "ALTO VOLUMEN",
            ctaPrefix = "💎 Activar Plan VIP"
        )
    )

    fun show(
        activity: Activity,
        billingManager: BillingManager?,
        defaultTier: String = BillingManager.TIER_BUSINESS
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val ownedBillingManager = if (billingManager == null) BillingManager(activity) else null
        val activeBilling = billingManager ?: ownedBillingManager!!

        val dialog = BottomSheetDialog(activity)
        val sheetView = activity.layoutInflater.inflate(R.layout.dialog_store_verification_subscription, null)
        dialog.setContentView(sheetView)

        val contentContainer = sheetView.findViewById<View>(R.id.subscriptionSheetContent)
        val baseLeft = contentContainer?.paddingLeft ?: 0
        val baseTop = contentContainer?.paddingTop ?: 0
        val baseRight = contentContainer?.paddingRight ?: 0
        val baseBottom = contentContainer?.paddingBottom ?: 0

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
                // Respaldo: si los insets no llegan al contenido, igual baja título y X bajo la barra de estado.
                com.gomezmart.app.util.SheetStatusBarInsets.attach(dialog, bottomSheet, contentContainer ?: sheetView)

                ViewCompat.setOnApplyWindowInsetsListener(sheetView) { _, insets ->
                    val topBars = insets.getInsets(
                        WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                    )
                    val navBars = insets.getInsets(
                        WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
                    )
                    val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

                    // Respetar status bar / display cutout en la parte superior cuando el sheet se expande
                    val lp = bottomSheet.layoutParams as? ViewGroup.MarginLayoutParams
                    if (lp != null && lp.topMargin != topBars.top) {
                        lp.topMargin = topBars.top
                        bottomSheet.layoutParams = lp
                    }

                    // Respetar navigation bar / gestos e IME en la parte inferior
                    val extraBottom = max(navBars.bottom, ime.bottom)
                    contentContainer?.setPadding(baseLeft, baseTop, baseRight, baseBottom + extraBottom)
                    insets
                }
                ViewCompat.requestApplyInsets(sheetView)
            }
        }

        dialog.setOnDismissListener {
            ownedBillingManager?.destroy()
        }

        val btnClose = sheetView.findViewById<View>(R.id.btnCloseSubscriptionSheet)
        btnClose?.setOnClickListener { dialog.dismiss() }

        // Plan Gratis indicator
        val cardFreePlanSummary = sheetView.findViewById<MaterialCardView>(R.id.cardFreePlanSummary)
        val tvFreePlanActiveBadge = sheetView.findViewById<TextView>(R.id.tvFreePlanActiveBadge)

        // 4 Paid Plan Cards
        val cardBasic = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlanBasic)
        val cardPro = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlanPro)
        val cardBusiness = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlanBusiness)
        val cardVip = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlanVip)

        val badgeBasic = sheetView.findViewById<TextView>(R.id.tvPlanBasicBadge)
        val badgePro = sheetView.findViewById<TextView>(R.id.tvPlanProBadge)
        val badgeBusiness = sheetView.findViewById<TextView>(R.id.tvPlanBusinessBadge)
        val badgeVip = sheetView.findViewById<TextView>(R.id.tvPlanVipBadge)

        val checkBasic = sheetView.findViewById<TextView>(R.id.tvPlanBasicCheck)
        val checkPro = sheetView.findViewById<TextView>(R.id.tvPlanProCheck)
        val checkBusiness = sheetView.findViewById<TextView>(R.id.tvPlanBusinessCheck)
        val checkVip = sheetView.findViewById<TextView>(R.id.tvPlanVipCheck)

        val priceBasic = sheetView.findViewById<TextView>(R.id.tvCardPlanBasicPrice)
        val pricePro = sheetView.findViewById<TextView>(R.id.tvCardPlanProPrice)
        val priceBusiness = sheetView.findViewById<TextView>(R.id.tvCardPlanBusinessPrice)
        val priceVip = sheetView.findViewById<TextView>(R.id.tvCardPlanVipPrice)

        // Benefits section
        val tvSelectedPlanHeader = sheetView.findViewById<TextView>(R.id.tvSelectedPlanHeader)
        val cardAiGiftStrip = sheetView.findViewById<MaterialCardView>(R.id.cardAiGiftStrip)
        val tvPlanAiCreditsGift = sheetView.findViewById<TextView>(R.id.tvPlanAiCreditsGift)

        val tvBenefit1Icon = sheetView.findViewById<TextView>(R.id.tvBenefit1Icon)
        val tvBenefit1Title = sheetView.findViewById<TextView>(R.id.tvBenefit1Title)
        val tvBenefit1Text = sheetView.findViewById<TextView>(R.id.tvBenefit1Text)
        val tvBenefit2Icon = sheetView.findViewById<TextView>(R.id.tvBenefit2Icon)
        val tvBenefit2Title = sheetView.findViewById<TextView>(R.id.tvBenefit2Title)
        val tvBenefit2Text = sheetView.findViewById<TextView>(R.id.tvBenefit2Text)
        val tvBenefit3Icon = sheetView.findViewById<TextView>(R.id.tvBenefit3Icon)
        val tvBenefit3Title = sheetView.findViewById<TextView>(R.id.tvBenefit3Title)
        val tvBenefit3Text = sheetView.findViewById<TextView>(R.id.tvBenefit3Text)
        val tvBenefit4Icon = sheetView.findViewById<TextView>(R.id.tvBenefit4Icon)
        val tvBenefit4Title = sheetView.findViewById<TextView>(R.id.tvBenefit4Title)
        val tvBenefit4Text = sheetView.findViewById<TextView>(R.id.tvBenefit4Text)

        // Cloud quota banner
        val tvCloudUsageTitle = sheetView.findViewById<TextView>(R.id.tvCloudUsageTitle)
        val tvCloudUsageBadge = sheetView.findViewById<TextView>(R.id.tvCloudUsageBadge)
        val pbCloudStorageUsage = sheetView.findViewById<ProgressBar>(R.id.pbCloudStorageUsage)
        val tvCloudUsageSub = sheetView.findViewById<TextView>(R.id.tvCloudUsageSub)

        // CTA + Footer
        val btnSubscribe = sheetView.findViewById<MaterialButton>(R.id.btnSubscribeWithGooglePlay)
        val tvPriceFooter = sheetView.findViewById<TextView>(R.id.tvSubscriptionPrice)

        fun makeCircleBadge(bgColor: Int): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bgColor)
        }

        fun makeRoundedIconBg(bgColor: Int): GradientDrawable {
            val density = activity.resources.displayMetrics.density
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 9f * density
                setColor(bgColor)
            }
        }

        checkBasic?.background = makeCircleBadge(PLAN_THEMES.getValue(BillingManager.TIER_BASIC).strokeColor)
        checkPro?.background = makeCircleBadge(PLAN_THEMES.getValue(BillingManager.TIER_PRO).strokeColor)
        checkBusiness?.background = makeCircleBadge(PLAN_THEMES.getValue(BillingManager.TIER_BUSINESS).strokeColor)
        checkVip?.background = makeCircleBadge(PLAN_THEMES.getValue(BillingManager.TIER_VIP).strokeColor)

        val formattedPrices = mutableMapOf(
            BillingManager.TIER_BASIC to (BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BASIC] ?: "S/ 19.90"),
            BillingManager.TIER_PRO to (BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_PRO] ?: "S/ 29.90"),
            BillingManager.TIER_BUSINESS to (BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BUSINESS] ?: "S/ 89.90"),
            BillingManager.TIER_VIP to (BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_VIP] ?: "S/ 179.90")
        )
        val loadedDetails = mutableMapOf<String, ProductDetails>()

        var currentActiveTier = BillingManager.normalizeTier(BillingManager.getActiveTier(activity))
        val normalizedDefault = BillingManager.normalizeTier(defaultTier)
        var selectedTier = if (normalizedDefault in PLAN_THEMES.keys) {
            normalizedDefault
        } else {
            BillingManager.TIER_BUSINESS
        }

        fun formatStorageLimit(limitMb: Long): String {
            return when {
                limitMb >= 1024L && limitMb % 1024L == 0L -> "${limitMb / 1024L} GB"
                limitMb >= 1024L -> String.format(Locale.US, "%.1f GB", limitMb / 1024.0)
                else -> "$limitMb MB"
            }
        }

        fun renderCloudQuota(usedBytes: Long, rawTier: String) {
            val tier = BillingManager.normalizeTier(rawTier)
            val limitMb = BillingManager.getStorageLimitMb(tier).coerceAtLeast(1L)
            val usedMb = (usedBytes.toDouble() / (1024.0 * 1024.0)).coerceAtLeast(0.5)
            val percent = ((usedMb / limitMb.toDouble()) * 100.0).toInt().coerceIn(4, 100)

            val isCourtesy = BillingManager.hasActiveCourtesyPlan(activity)
            val planName = BillingManager.getDisplayName(tier)
            val planLabel = if (isCourtesy && tier != BillingManager.TIER_FREE) {
                "$planName · Cortesía"
            } else {
                planName
            }

            tvCloudUsageTitle?.text = "☁️ Tu nube actual ($planLabel)"
            tvCloudUsageBadge?.text = String.format(Locale.US, "%.1f MB / %s", usedMb, formatStorageLimit(limitMb))
            pbCloudStorageUsage?.progress = percent

            if (percent >= 80 && tier == BillingManager.TIER_FREE) {
                pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(0xFFD97706.toInt())
                tvCloudUsageSub?.visibility = View.VISIBLE
                tvCloudUsageSub?.text = "⚠️ Tu nube gratuita (20 MB) está casi llena. Amplía desde 150 MB hasta 5 GB."
            } else {
                val barColor = PLAN_THEMES[tier]?.strokeColor ?: 0xFF2563EB.toInt()
                pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(barColor)
                tvCloudUsageSub?.visibility = View.GONE
            }
        }

        fun renderCardPrices() {
            priceBasic?.text = "${formattedPrices[BillingManager.TIER_BASIC]} / mes"
            pricePro?.text = "${formattedPrices[BillingManager.TIER_PRO]} / mes"
            priceBusiness?.text = "${formattedPrices[BillingManager.TIER_BUSINESS]} / mes"
            priceVip?.text = "${formattedPrices[BillingManager.TIER_VIP]} / mes"
        }

        fun updateSelectedPlanUI(tier: String) {
            selectedTier = tier
            val density = activity.resources.displayMetrics.density
            val white = ContextCompat.getColor(activity, R.color.white)
            val slate200 = ContextCompat.getColor(activity, R.color.slate_200)
            val slate900 = ContextCompat.getColor(activity, R.color.slate_900)

            // Mostrar insignia de plan actual en el bloque Gratis si el usuario está en FREE
            val isOnFree = currentActiveTier == BillingManager.TIER_FREE
            tvFreePlanActiveBadge?.visibility = if (isOnFree) View.VISIBLE else View.GONE
            cardFreePlanSummary?.strokeColor = if (isOnFree) 0xFF64748B.toInt() else slate200

            data class CardBinding(
                val tier: String,
                val card: MaterialCardView?,
                val badge: TextView?,
                val check: TextView?,
                val priceView: TextView?
            )

            val cards = listOf(
                CardBinding(BillingManager.TIER_BASIC, cardBasic, badgeBasic, checkBasic, priceBasic),
                CardBinding(BillingManager.TIER_PRO, cardPro, badgePro, checkPro, pricePro),
                CardBinding(BillingManager.TIER_BUSINESS, cardBusiness, badgeBusiness, checkBusiness, priceBusiness),
                CardBinding(BillingManager.TIER_VIP, cardVip, badgeVip, checkVip, priceVip)
            )

            cards.forEach { binding ->
                val theme = PLAN_THEMES.getValue(binding.tier)
                val isSelected = binding.tier == selectedTier
                val isCurrentUserPlan = binding.tier == currentActiveTier

                binding.badge?.text = if (isCurrentUserPlan) "✓ TU PLAN" else theme.defaultBadgeText

                if (isSelected) {
                    binding.card?.strokeColor = theme.strokeColor
                    binding.card?.strokeWidth = (2.0f * density).toInt()
                    binding.card?.setCardBackgroundColor(theme.softBg)
                    binding.check?.visibility = View.VISIBLE
                    binding.priceView?.setTextColor(theme.accentDark)
                } else {
                    binding.card?.strokeColor = if (isCurrentUserPlan) theme.strokeColor else slate200
                    binding.card?.strokeWidth = ((if (isCurrentUserPlan) 1.5f else 1.2f) * density).toInt()
                    binding.card?.setCardBackgroundColor(white)
                    binding.check?.visibility = View.INVISIBLE
                    binding.priceView?.setTextColor(slate900)
                }
            }

            val activeTheme = PLAN_THEMES.getValue(selectedTier)
            val iconViews = listOf(tvBenefit1Icon, tvBenefit2Icon, tvBenefit3Icon, tvBenefit4Icon)
            iconViews.forEach { it?.background = makeRoundedIconBg(activeTheme.iconBg) }

            cardAiGiftStrip?.setCardBackgroundColor(activeTheme.softBg)
            cardAiGiftStrip?.strokeColor = activeTheme.stripBorder
            tvPlanAiCreditsGift?.setTextColor(activeTheme.accentDark)
            tvSelectedPlanHeader?.setTextColor(activeTheme.accentDark)

            val storageLabel = formatStorageLimit(BillingManager.getStorageLimitMb(selectedTier))
            val aiCredits = BillingManager.getMonthlyAiCredits(selectedTier)
            val collaborators = BillingManager.getMaxCollaborators(selectedTier)
            val sunatQuota = BillingManager.getSunatMonthlyQuota(selectedTier)
            val sunatQuotaLabel = String.format(Locale.US, "%,d", sunatQuota)

            when (selectedTier) {
                BillingManager.TIER_BASIC -> {
                    tvSelectedPlanHeader?.text = "Incluido en Plan Básico"
                    tvPlanAiCreditsGift?.text = "✨ $aiCredits créditos IA/mes · $sunatQuotaLabel SUNAT/mes · $storageLabel nube"

                    tvBenefit1Icon?.text = "🧾"
                    tvBenefit1Title?.text = "Facturación SUNAT ($sunatQuotaLabel/mes) + Logo propio"
                    tvBenefit1Text?.text = "Emite boletas y facturas electrónicas ante SUNAT y tickets con tu propia marca."

                    tvBenefit2Icon?.text = "☁️"
                    tvBenefit2Title?.text = "$storageLabel de Almacenamiento en la Nube"
                    tvBenefit2Text?.text = "Respaldo seguro para tu catálogo, fotos y movimientos del negocio."

                    tvBenefit3Icon?.text = "🤖"
                    tvBenefit3Title?.text = "$aiCredits créditos IA cada mes"
                    tvBenefit3Text?.text = "Mejora fotos de productos y redacta descripciones con Estudio IA y Nexi."

                    tvBenefit4Icon?.text = "🏪"
                    tvBenefit4Title?.text = "Sistemas base de GoMezMart incluidos"
                    tvBenefit4Text?.text = "Ventas, inventario, clientes y reportes listos para trabajar."
                }

                BillingManager.TIER_PRO -> {
                    tvSelectedPlanHeader?.text = "Incluido en Plan Profesional"
                    tvPlanAiCreditsGift?.text = "✨ $aiCredits IA/mes · $sunatQuotaLabel SUNAT/mes · Sync + $collaborators colab"

                    tvBenefit1Icon?.text = "🧾"
                    tvBenefit1Title?.text = "Facturación Electrónica SUNAT ($sunatQuotaLabel/mes)"
                    tvBenefit1Text?.text = "Emite boletas y facturas electrónicas válidas ante SUNAT con logo propio."

                    tvBenefit2Icon?.text = "🔄"
                    tvBenefit2Title?.text = "Sync en tiempo real + $collaborators colaboradores"
                    tvBenefit2Text?.text = "Trabaja en paralelo con tu equipo manteniendo caja y stock al día."

                    tvBenefit3Icon?.text = "✓"
                    tvBenefit3Title?.text = "Verificación Oficial (✓) y Marcos Pro"
                    tvBenefit3Text?.text = "Elegible para la insignia azul oficial ✓ y marcos exclusivos para tu logo."

                    tvBenefit4Icon?.text = "☁️"
                    tvBenefit4Title?.text = "$storageLabel en la Nube + $aiCredits IA/mes"
                    tvBenefit4Text?.text = "Amplio espacio para catálogo, galerías y Mi ticketera con tu marca."
                }

                BillingManager.TIER_BUSINESS -> {
                    tvSelectedPlanHeader?.text = "Incluido en Plan Empresarial · Recomendado"
                    tvPlanAiCreditsGift?.text = "✨ $aiCredits créditos IA/mes · Facturación SUNAT ($sunatQuotaLabel/mes)"

                    tvBenefit1Icon?.text = "🧾"
                    tvBenefit1Title?.text = "Facturación Electrónica SUNAT ($sunatQuotaLabel/mes)"
                    tvBenefit1Text?.text = "Emite boletas y facturas electrónicas válidas ante SUNAT desde GoMezMart."

                    tvBenefit2Icon?.text = "🚀"
                    tvBenefit2Title?.text = "Top Mercado + Marcos Empresariales"
                    tvBenefit2Text?.text = "Prioridad de visibilidad en el Mercado y elegible a Verificación Oficial ✓."

                    tvBenefit3Icon?.text = "👥"
                    tvBenefit3Title?.text = "Hasta $collaborators colaboradores en tiempo real"
                    tvBenefit3Text?.text = "Controla múltiples cajas, ventas e inventario sincronizados al instante."

                    tvBenefit4Icon?.text = "☁️"
                    tvBenefit4Title?.text = "$storageLabel en la Nube + Logo propio en tickets"
                    tvBenefit4Text?.text = "Gran capacidad para fotos, respaldos y Mi ticketera personalizada."
                }

                else -> {
                    tvSelectedPlanHeader?.text = "Incluido en Plan VIP · Ideal Hoteles y Alto Volumen"
                    tvPlanAiCreditsGift?.text = "✨ $aiCredits créditos IA/mes · Facturación SUNAT ($sunatQuotaLabel/mes)"

                    tvBenefit1Icon?.text = "🧾"
                    tvBenefit1Title?.text = "Facturación SUNAT Alto Volumen ($sunatQuotaLabel/mes)"
                    tvBenefit1Text?.text = "Diseñado para hoteles, distribuidoras y negocios de alta emisión diaria."

                    tvBenefit2Icon?.text = "👥"
                    tvBenefit2Title?.text = "Hasta $collaborators colaboradores + Todos los sistemas"
                    tvBenefit2Text?.text = "Operación multi-equipo en tiempo real en tienda, hotel y préstamos."

                    tvBenefit3Icon?.text = "👑"
                    tvBenefit3Title?.text = "Prioridad máxima Mercado + Marcos VIP"
                    tvBenefit3Text?.text = "Máxima exposición, marcos exclusivos y elegible a Verificación Oficial ✓."

                    tvBenefit4Icon?.text = "☁️"
                    tvBenefit4Title?.text = "$storageLabel en la Nube + Logo propio en tickets"
                    tvBenefit4Text?.text = "Almacenamiento masivo para catálogos extensos, galerías y respaldos."
                }
            }

            val selectedPrice = formattedPrices[selectedTier].orEmpty()
            val isCurrentSelected = selectedTier == currentActiveTier
            if (isCurrentSelected) {
                val isCourtesy = BillingManager.hasActiveCourtesyPlan(activity)
                val planName = BillingManager.getDisplayName(selectedTier)
                btnSubscribe?.text = if (isCourtesy) {
                    "✓ Plan $planName activo (Cortesía)"
                } else {
                    "✓ Plan $planName activo actualmente"
                }
                btnSubscribe?.isEnabled = false
                btnSubscribe?.backgroundTintList = ColorStateList.valueOf(0xFF059669.toInt())
                tvPriceFooter?.text = "Tu suscripción actual cubre este plan · Puedes elegir otro nivel para actualizar"
            } else {
                btnSubscribe?.isEnabled = true
                btnSubscribe?.text = "${activeTheme.ctaPrefix} · $selectedPrice/mes"
                btnSubscribe?.backgroundTintList = ColorStateList.valueOf(activeTheme.strokeColor)
                tvPriceFooter?.text = "Facturación mensual segura con Google Play · Cancela cuando quieras"
            }
        }

        // Poblar estado inicial de nube y precios fallback
        val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val initialBytes = prefs.getLong("cloud_storage_commercial_bytes", 1_650_000L)
        renderCloudQuota(initialBytes, currentActiveTier)
        renderCardPrices()
        updateSelectedPlanUI(selectedTier)

        // Sincronizar cuota real de nube y plan activo desde Firestore
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (!uid.isNullOrEmpty()) {
            FirebaseFirestore.getInstance().collection("users").document(uid).get()
                .addOnSuccessListener { snap ->
                    if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) return@addOnSuccessListener
                    if (snap != null && snap.exists()) {
                        BillingManager.syncFromUserDocument(activity, snap)
                        val cloudBytes = snap.getLong("cloud_storage_commercial_bytes") ?: initialBytes
                        prefs.edit().putLong("cloud_storage_commercial_bytes", cloudBytes).apply()
                        currentActiveTier = BillingManager.normalizeTier(BillingManager.getActiveTier(activity))
                        renderCloudQuota(cloudBytes, currentActiveTier)
                        updateSelectedPlanUI(selectedTier)
                    }
                }
        }

        // Listeners de selección de los 4 planes de pago
        cardBasic?.setOnClickListener { updateSelectedPlanUI(BillingManager.TIER_BASIC) }
        cardPro?.setOnClickListener { updateSelectedPlanUI(BillingManager.TIER_PRO) }
        cardBusiness?.setOnClickListener { updateSelectedPlanUI(BillingManager.TIER_BUSINESS) }
        cardVip?.setOnClickListener { updateSelectedPlanUI(BillingManager.TIER_VIP) }

        fun applyLoadedProducts(productsByTier: Map<String, ProductDetails>) {
            productsByTier.forEach { (tier, details) ->
                val canonical = BillingManager.normalizeTier(tier)
                loadedDetails[canonical] = details
                val livePrice = details.subscriptionOfferDetails?.firstOrNull()
                    ?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
                if (!livePrice.isNullOrBlank()) {
                    formattedPrices[canonical] = livePrice
                }
            }
            if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                renderCardPrices()
                updateSelectedPlanUI(selectedTier)
            }
        }

        // Cargar precios en vivo desde Google Play
        activeBilling.startConnection {
            activeBilling.querySubscriptionPlans { productsByTier ->
                activity.runOnUiThread { applyLoadedProducts(productsByTier) }
            }
        }

        // Acción de suscripción con Google Play
        btnSubscribe?.setOnClickListener {
            if (selectedTier == currentActiveTier) return@setOnClickListener
            val targetDetails = loadedDetails[selectedTier]
            if (targetDetails != null) {
                val launched = activeBilling.launchPurchaseFlow(activity, targetDetails, selectedTier)
                if (launched) dialog.dismiss()
            } else {
                Toast.makeText(
                    activity,
                    "Conectando con Google Play... Por favor espera un momento",
                    Toast.LENGTH_SHORT
                ).show()
                activeBilling.startConnection {
                    activeBilling.querySubscriptionPlans { refreshed ->
                        activity.runOnUiThread {
                            applyLoadedProducts(refreshed)
                            val retryDetails = loadedDetails[selectedTier]
                            if (retryDetails != null) {
                                val launched = activeBilling.launchPurchaseFlow(activity, retryDetails, selectedTier)
                                if (launched) dialog.dismiss()
                            } else {
                                val expectedProductId = when (selectedTier) {
                                    BillingManager.TIER_BASIC -> BillingManager.PRODUCT_ID_BASIC
                                    BillingManager.TIER_PRO -> BillingManager.PRODUCT_ID_PRO_MONTHLY
                                    BillingManager.TIER_BUSINESS -> BillingManager.PRODUCT_ID_BUSINESS
                                    BillingManager.TIER_VIP -> BillingManager.PRODUCT_ID_VIP_MONTHLY
                                    else -> BillingManager.PRODUCT_ID_BUSINESS
                                }
                                Toast.makeText(
                                    activity,
                                    "Plan '$expectedProductId' aún no está disponible en Google Play Console.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            }
        }

        dialog.show()
    }
}
