package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Gestor oficial de Google Play Billing para los planes de suscripción:
 * - Plan Profesional (S/ 15/mes - 250 MB Nube + Insignia Oficial)
 * - Plan Empresarial VIP (S/ 30/mes - 1.5 GB Nube + Top Mercado + IA Ilimitada)
 */
class BillingManager(
    private val appContext: Context,
    private val onSubscriptionStatusChanged: ((Boolean, String?) -> Unit)? = null
) : PurchasesUpdatedListener {

    companion object {
        const val TAG = "BillingManager"
        const val PRODUCT_ID_VERIFIED_STORE = "verified_store_monthly"
        const val PRODUCT_ID_VIP_ENTERPRISE = "business_vip_monthly"

        const val TIER_FREE = "FREE"
        const val TIER_PRO_15 = "PRO_15"
        const val TIER_VIP_30 = "VIP_30"

        const val LIMIT_MB_FREE = 15
        const val LIMIT_MB_PRO_15 = 250
        const val LIMIT_MB_VIP_30 = 1500

        // Packs de créditos IA (productos INAPP consumibles). 1 crédito = 1 foto del Estudio IA.
        const val PRODUCT_ID_AI_CREDITS_30 = "ai_credits_30"
        const val PRODUCT_ID_AI_CREDITS_90 = "ai_credits_90"
        const val PRODUCT_ID_AI_CREDITS_210 = "ai_credits_210"
        val AI_CREDIT_PACKS: Map<String, Int> = linkedMapOf(
            PRODUCT_ID_AI_CREDITS_30 to 30,
            PRODUCT_ID_AI_CREDITS_90 to 90,
            PRODUCT_ID_AI_CREDITS_210 to 210
        )
        /** Precio de referencia si Play aún no respondió (el real siempre viene de ProductDetails). */
        val AI_CREDIT_PACK_FALLBACK_PRICES: Map<String, String> = mapOf(
            PRODUCT_ID_AI_CREDITS_30 to "S/ 10.00",
            PRODUCT_ID_AI_CREDITS_90 to "S/ 25.00",
            PRODUCT_ID_AI_CREDITS_210 to "S/ 55.00"
        )

        private val aiCreditListeners = CopyOnWriteArraySet<(AiCreditPurchaseEvent) -> Unit>()
        private val creditsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Perezoso: las pruebas en JVM usan el companion sin Looper de Android.
        private val mainLooperHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

        fun addAiCreditListener(listener: (AiCreditPurchaseEvent) -> Unit) { aiCreditListeners.add(listener) }
        fun removeAiCreditListener(listener: (AiCreditPurchaseEvent) -> Unit) { aiCreditListeners.remove(listener) }

        private fun emitAiCreditEvent(event: AiCreditPurchaseEvent) {
            mainLooperHandler.post { aiCreditListeners.forEach { runCatching { it(event) } } }
        }

        private const val PREF_AI_PLAN_SYNC_DAY = "ai_plan_credits_sync_day"

        /**
         * Pide al servidor el regalo de créditos del plan (Play o cortesía). `force` al activar o
         * renovar un plan; si no, como mucho una vez al día por cuenta.
         */
        fun syncAiPlanCredits(context: Context, subscriptionToken: String?, force: Boolean = false) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            val prefs = context.applicationContext.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val today = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
            val key = "$uid|$today"
            if (!force && prefs.getString(PREF_AI_PLAN_SYNC_DAY, null) == key) return
            prefs.edit().putString(PREF_AI_PLAN_SYNC_DAY, key).apply()
            creditsScope.launch {
                val reply = AiCreditsApi.syncPlanCredits(subscriptionToken)
                if (!reply.ok) {
                    Log.w(TAG, "syncAiPlanCredits: ${reply.code} ${reply.message}")
                    // Error de red: permitir reintento hoy mismo.
                    if (reply.code == "NETWORK") prefs.edit().remove(PREF_AI_PLAN_SYNC_DAY).apply()
                }
            }
        }

        fun getActiveCourtesyTier(context: Context): String? {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val tier = prefs.getString("courtesy_plan_tier", null)?.trim()?.uppercase()
            val expiresAt = prefs.getLong("courtesy_expires_at", 0L)
            if ((tier == TIER_PRO_15 || tier == TIER_VIP_30) && expiresAt > System.currentTimeMillis()) {
                return tier
            }
            return null
        }

        fun hasActiveCourtesyPlan(context: Context): Boolean = getActiveCourtesyTier(context) != null

        fun getCourtesyExpiresAt(context: Context): Long {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getLong("courtesy_expires_at", 0L)
        }

        fun getCourtesyMessage(context: Context): String {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getString("courtesy_message", "")?.trim().orEmpty()
        }

        fun getCourtesyReason(context: Context): String {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getString("courtesy_reason", "")?.trim()?.uppercase().orEmpty()
        }

        fun getCourtesyGrantedAt(context: Context): Long {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getLong("courtesy_granted_at", 0L)
        }

        fun getCourtesyGrantedBy(context: Context): String {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getString("courtesy_granted_by", "")?.trim().orEmpty()
                .ifEmpty { "Equipo GoMezMart" }
        }

        fun isVerificationRevoked(context: Context): Boolean {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getBoolean("verification_revoked", false)
        }

        fun getActiveTier(context: Context): String {
            val courtesyTier = getActiveCourtesyTier(context)
            if (courtesyTier != null) return courtesyTier

            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("verification_revoked", false)) return TIER_FREE
            return prefs.getString("subscription_tier", TIER_FREE) ?: TIER_FREE
        }

        /**
         * Sincroniza desde `users/{uid}` los planes de cortesía otorgados por el Panel Web SuperAdmin
         * y las revocaciones de verificación (`verification_revoked`), sin que Google Play sobrescriba cortesías vigentes.
         */
        fun syncFromUserDocument(context: Context, snapshot: DocumentSnapshot?) {
            if (snapshot == null || !snapshot.exists()) return
            try {
                val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                val editor = prefs.edit()

                val revoked = when (val raw = snapshot.get("verification_revoked")) {
                    is Boolean -> raw
                    is String -> raw.equals("true", ignoreCase = true)
                    else -> false
                }
                editor.putBoolean("verification_revoked", revoked)

                val courtesyTier = snapshot.getString("courtesy_plan_tier")?.trim()?.uppercase().orEmpty()
                val courtesyExpiresAt = when (val raw = snapshot.get("courtesy_expires_at")) {
                    is Number -> raw.toLong()
                    is String -> raw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val isCourtesyActive = (courtesyTier == TIER_PRO_15 || courtesyTier == TIER_VIP_30) &&
                    courtesyExpiresAt > System.currentTimeMillis() && !revoked

                if (isCourtesyActive) {
                    val courtesyMsg = snapshot.getString("courtesy_message")?.trim().orEmpty()
                    val courtesyReason = snapshot.getString("courtesy_reason")?.trim()?.uppercase().orEmpty()
                    val courtesyGrantedAt = when (val raw = snapshot.get("courtesy_granted_at")) {
                        is Number -> raw.toLong()
                        is String -> raw.toLongOrNull() ?: 0L
                        else -> 0L
                    }
                    val courtesyGrantedBy = snapshot.getString("courtesy_granted_by")?.trim().orEmpty()

                    editor.putString("courtesy_plan_tier", courtesyTier)
                    editor.putLong("courtesy_expires_at", courtesyExpiresAt)
                    editor.putString("courtesy_message", courtesyMsg)
                    editor.putString("courtesy_reason", courtesyReason)
                    editor.putLong("courtesy_granted_at", courtesyGrantedAt)
                    editor.putString("courtesy_granted_by", courtesyGrantedBy)
                    editor.putString("subscription_tier", courtesyTier)
                    editor.putInt("cloud_limit_mb", getCloudLimitMb(courtesyTier))
                } else {
                    editor.remove("courtesy_plan_tier")
                    editor.putLong("courtesy_expires_at", 0L)
                    editor.remove("courtesy_message")
                    editor.remove("courtesy_reason")
                    editor.remove("courtesy_granted_at")
                    editor.remove("courtesy_granted_by")

                    // Plan remoto: solo el que verificó el servidor con Google Play
                    // (`verified_plan_*`, escrito por Cloud Functions). `subscription_status` y
                    // `subscription_tier` los escribe el propio cliente: ya no deciden el plan.
                    val verifiedTier = snapshot.getString("verified_plan_tier")?.trim()?.uppercase().orEmpty()
                    val verifiedExpiresAt = when (val raw = snapshot.get("verified_plan_expires_at")) {
                        is Number -> raw.toLong()
                        is String -> raw.toLongOrNull() ?: 0L
                        else -> 0L
                    }
                    editor.putString("verified_plan_tier", verifiedTier)
                    editor.putLong("verified_plan_expires_at", verifiedExpiresAt)
                    val hasPlaySub = prefs.getBoolean("has_play_subscription", false)

                    val resolvedTier = resolveEffectiveTier(
                        revoked = revoked,
                        courtesyTier = courtesyTier,
                        courtesyExpiresAt = courtesyExpiresAt,
                        verifiedTier = verifiedTier,
                        verifiedExpiresAt = verifiedExpiresAt,
                        hasPlaySub = hasPlaySub,
                        localSubTier = prefs.getString("subscription_tier", TIER_FREE) ?: TIER_FREE
                    )
                    editor.putString("subscription_tier", resolvedTier)
                    editor.putInt("cloud_limit_mb", getCloudLimitMb(resolvedTier))
                }

                // Sincronizar también estado independiente de Verificación Oficial (nunca acoplado al plan)
                val identityState = UserPlanVisualHelper.resolveFromDocument(snapshot)
                editor.putString("verification_status", identityState.verificationStatus.rawCode)
                editor.putBoolean("is_verified_official", identityState.isOfficiallyVerified)
                editor.putBoolean("is_verification_paused_by_plan", identityState.isVerificationPausedByPlan)
                editor.putString("verified_scope", identityState.verifiedScope)
                editor.putString("verification_rejection_reason", identityState.rejectionReason)
                editor.apply()
            } catch (e: Exception) {
                Log.w(TAG, "Error sincronizando suscripción/cortesía desde users/{uid}", e)
            }
        }

        fun resolveEffectiveTier(
            revoked: Boolean,
            courtesyTier: String?,
            courtesyExpiresAt: Long,
            verifiedTier: String?,
            verifiedExpiresAt: Long,
            hasPlaySub: Boolean,
            localSubTier: String?,
            nowMs: Long = System.currentTimeMillis()
        ): String {
            if (revoked) return TIER_FREE
            val cleanCourtesy = courtesyTier?.trim()?.uppercase().orEmpty()
            if ((cleanCourtesy == TIER_PRO_15 || cleanCourtesy == TIER_VIP_30) && courtesyExpiresAt > nowMs) {
                return cleanCourtesy
            }
            val cleanVerified = verifiedTier?.trim()?.uppercase().orEmpty()
            if ((cleanVerified == TIER_PRO_15 || cleanVerified == TIER_VIP_30) && verifiedExpiresAt > nowMs) {
                return cleanVerified
            }
            // Respaldo local: la compra de Play que ve este mismo dispositivo.
            if (hasPlaySub && (localSubTier == TIER_PRO_15 || localSubTier == TIER_VIP_30)) {
                return localSubTier
            }
            return TIER_FREE
        }

        fun getCloudLimitMb(tier: String): Int {
            return when (tier) {
                TIER_VIP_30 -> LIMIT_MB_VIP_30
                TIER_PRO_15 -> LIMIT_MB_PRO_15
                else -> LIMIT_MB_FREE
            }
        }

        fun getCloudLimitBytes(tier: String): Long {
            return getCloudLimitMb(tier).toLong() * 1024L * 1024L
        }

        fun getUsedCloudBytes(context: Context): Long {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            return prefs.getLong("cloud_storage_commercial_bytes", 0L).coerceAtLeast(0L)
        }

        fun getUsedCloudMb(context: Context): Double {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val bytes = prefs.getLong("cloud_storage_commercial_bytes", 1_650_000L)
            return (bytes.toDouble() / (1024.0 * 1024.0)).coerceAtLeast(0.8)
        }

        fun hasCloudSpaceAvailable(context: Context): Boolean {
            val tier = getActiveTier(context)
            val limitMb = getCloudLimitMb(tier)
            val usedMb = getUsedCloudMb(context)
            return usedMb < limitMb
        }

        fun hasCloudSpaceForBytes(context: Context, additionalBytes: Long): Boolean {
            val tier = getActiveTier(context)
            val limitBytes = getCloudLimitBytes(tier)
            val usedBytes = getUsedCloudBytes(context)
            return (usedBytes + additionalBytes.coerceAtLeast(0L)) <= limitBytes
        }

        /**
         * Muestra el BottomSheet unificado con selector del Plan Profesional (S/ 15) y Plan Empresarial (S/ 30)
         * junto con la barra en vivo de almacenamiento en la nube.
         */
        fun showSubscriptionBottomSheet(
            activity: Activity,
            billingManager: BillingManager?,
            defaultTier: String = TIER_VIP_30
        ) {
            val dialog = BottomSheetDialog(activity)
            val sheetView = activity.layoutInflater.inflate(R.layout.dialog_store_verification_subscription, null)
            dialog.setContentView(sheetView)
            dialog.setOnShowListener {
                val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                if (bottomSheet != null) {
                    bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                    val behavior = com.google.android.material.bottomsheet.BottomSheetBehavior.from(bottomSheet)
                    behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                    behavior.skipCollapsed = true
                }
            }

            val btnClose = sheetView.findViewById<View>(R.id.btnCloseSubscriptionSheet)
            btnClose?.setOnClickListener { dialog.dismiss() }

            val cardPlan15 = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlan15)
            val cardPlan30 = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlan30)
            val tvCardPlan15Price = sheetView.findViewById<TextView>(R.id.tvCardPlan15Price)
            val tvCardPlan30Price = sheetView.findViewById<TextView>(R.id.tvCardPlan30Price)
            val tvCardPlan15Daily = sheetView.findViewById<TextView>(R.id.tvCardPlan15Daily)
            val tvCardPlan30Daily = sheetView.findViewById<TextView>(R.id.tvCardPlan30Daily)
            val tvPlan15Check = sheetView.findViewById<TextView>(R.id.tvPlan15Check)
            val tvPlan30Check = sheetView.findViewById<TextView>(R.id.tvPlan30Check)

            val tvCloudUsageTitle = sheetView.findViewById<TextView>(R.id.tvCloudUsageTitle)
            val tvCloudUsageBadge = sheetView.findViewById<TextView>(R.id.tvCloudUsageBadge)
            val pbCloudStorageUsage = sheetView.findViewById<ProgressBar>(R.id.pbCloudStorageUsage)
            val tvCloudUsageSub = sheetView.findViewById<TextView>(R.id.tvCloudUsageSub)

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
            val tvBenefit5Icon = sheetView.findViewById<TextView>(R.id.tvBenefit5Icon)
            val tvBenefit5Title = sheetView.findViewById<TextView>(R.id.tvBenefit5Title)
            val tvBenefit5Text = sheetView.findViewById<TextView>(R.id.tvBenefit5Text)

            val tvPriceFooter = sheetView.findViewById<TextView>(R.id.tvSubscriptionPrice)
            val btnSubscribe = sheetView.findViewById<MaterialButton>(R.id.btnSubscribeWithGooglePlay)

            // Helper visual para el chip circular de check y los iconos de beneficios
            fun makeCircleBadge(bgColor: Int): android.graphics.drawable.GradientDrawable {
                return android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(bgColor)
                }
            }

            fun makeRoundedIconBg(bgColor: Int): android.graphics.drawable.GradientDrawable {
                val density = activity.resources.displayMetrics.density
                return android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 9f * density
                    setColor(bgColor)
                }
            }

            tvPlan15Check?.background = makeCircleBadge(0xFF2563EB.toInt())
            tvPlan30Check?.background = makeCircleBadge(0xFFD97706.toInt())

            // 1. Poblar barra discreta de almacenamiento en la nube
            fun renderCloudQuota(usedBytes: Long, tier: String) {
                val limitMb = getCloudLimitMb(tier)
                val usedMb = (usedBytes.toDouble() / (1024.0 * 1024.0)).coerceAtLeast(1.2)
                val percent = ((usedMb / limitMb.toDouble()) * 100.0).toInt().coerceIn(5, 100)

                val isCourtesy = hasActiveCourtesyPlan(activity)
                val planLabel = when (tier) {
                    TIER_VIP_30 -> if (isCourtesy) "Empresarial · Cortesía" else "Empresarial"
                    TIER_PRO_15 -> if (isCourtesy) "Profesional · Cortesía" else "Profesional"
                    else -> "Plan Básico"
                }
                tvCloudUsageTitle?.text = "☁️ Tu nube ($planLabel)"
                val limitText = if (limitMb >= 1000) "1.5 GB" else "$limitMb MB"
                tvCloudUsageBadge?.text = String.format(Locale.US, "%.1f MB / %s", usedMb, limitText)
                pbCloudStorageUsage?.progress = percent

                if (percent >= 80 && tier == TIER_FREE) {
                    pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(0xFFD97706.toInt())
                    tvCloudUsageSub?.visibility = View.VISIBLE
                    tvCloudUsageSub?.text = "⚠️ Tu nube gratuita está casi llena. Amplía a 250 MB o 1.5 GB."
                } else {
                    val barColor = if (tier == TIER_VIP_30) 0xFFD97706.toInt() else 0xFF2563EB.toInt()
                    pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(barColor)
                    tvCloudUsageSub?.visibility = View.GONE
                }
            }

            val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val initialTier = getActiveTier(activity)
            val initialBytes = prefs.getLong("cloud_storage_commercial_bytes", 2_400_000L)
            renderCloudQuota(initialBytes, initialTier)

            val uid = FirebaseAuth.getInstance().currentUser?.uid
            if (!uid.isNullOrEmpty()) {
                FirebaseFirestore.getInstance().collection("users").document(uid).get()
                    .addOnSuccessListener { snap ->
                        if (snap != null && snap.exists()) {
                            syncFromUserDocument(activity, snap)
                            val cloudBytes = snap.getLong("cloud_storage_commercial_bytes") ?: initialBytes
                            prefs.edit()
                                .putLong("cloud_storage_commercial_bytes", cloudBytes)
                                .apply()
                            renderCloudQuota(cloudBytes, getActiveTier(activity))
                        }
                    }
            }

            var selectedTier = defaultTier
            var detailsPro15: ProductDetails? = null
            var detailsVip30: ProductDetails? = null
            var formattedPrice15 = "S/ 15.00"
            var formattedPrice30 = "S/ 30.00"

            fun updateSelectedPlanUI(tier: String) {
                selectedTier = tier
                val isVip = tier == TIER_VIP_30
                val density = activity.resources.displayMetrics.density

                val proBlue = 0xFF2563EB.toInt()
                val proBlueDark = 0xFF1D4ED8.toInt()
                val proBlueBg = 0xFFF0F7FF.toInt()
                val proBlueIconBg = 0xFFDBEAFE.toInt()
                val proBlueBorder = 0xFFBFDBFE.toInt()

                val goldDark = 0xFFB45309.toInt()
                val goldStroke = 0xFFD97706.toInt()
                val goldBg = 0xFFFFFBEB.toInt()
                val goldIconBg = 0xFFFEF3C7.toInt()
                val goldBorder = 0xFFFDE68A.toInt()

                val white = ContextCompat.getColor(activity, R.color.white)
                val slate200 = ContextCompat.getColor(activity, R.color.slate_200)
                val slate500 = ContextCompat.getColor(activity, R.color.slate_500)
                val slate900 = ContextCompat.getColor(activity, R.color.slate_900)

                val showSolesDaily15 = formattedPrice15.contains("S/")
                val showSolesDaily30 = formattedPrice30.contains("S/")
                tvCardPlan15Daily?.visibility = if (showSolesDaily15) View.VISIBLE else View.GONE
                tvCardPlan30Daily?.visibility = if (showSolesDaily30) View.VISIBLE else View.GONE

                val iconViews = listOf(tvBenefit1Icon, tvBenefit2Icon, tvBenefit3Icon, tvBenefit4Icon, tvBenefit5Icon)

                if (!isVip) {
                    cardPlan15?.strokeColor = proBlue
                    cardPlan15?.strokeWidth = (2.0f * density).toInt()
                    cardPlan15?.setCardBackgroundColor(proBlueBg)
                    tvPlan15Check?.visibility = View.VISIBLE

                    cardPlan30?.strokeColor = slate200
                    cardPlan30?.strokeWidth = (1.2f * density).toInt()
                    cardPlan30?.setCardBackgroundColor(white)
                    tvPlan30Check?.visibility = View.INVISIBLE

                    tvCardPlan15Price?.setTextColor(proBlueDark)
                    tvCardPlan15Daily?.setTextColor(proBlueDark)
                    tvCardPlan30Price?.setTextColor(slate900)
                    tvCardPlan30Daily?.setTextColor(slate500)

                    tvSelectedPlanHeader?.text = "Incluido en Plan Profesional"
                    tvSelectedPlanHeader?.setTextColor(proBlueDark)

                    cardAiGiftStrip?.setCardBackgroundColor(proBlueBg)
                    cardAiGiftStrip?.strokeColor = proBlueBorder
                    tvPlanAiCreditsGift?.setTextColor(proBlueDark)
                    tvPlanAiCreditsGift?.text = "🎁 Regalo IA: 18 créditos de bienvenida + 6 cada mes (+10% extra en recargas)"

                    iconViews.forEach { it?.background = makeRoundedIconBg(proBlueIconBg) }

                    tvBenefit1Icon?.text = "📸"
                    tvBenefit1Title?.text = "Estudio Fotográfico y Redacción IA"
                    tvBenefit1Text?.text = "Fotos profesionales y descripciones de venta en 1 toque."

                    tvBenefit2Icon?.text = "🎨"
                    tvBenefit2Title?.text = "15 marcos sólidos para tu logo"
                    tvBenefit2Text?.text = "Personaliza tu aro Profesional + derecho a Verificación (✓)."

                    tvBenefit3Icon?.text = "🤖"
                    tvBenefit3Title?.text = "Copiloto Nexi IA (10 consultas/día)"
                    tvBenefit3Text?.text = "Gestiona ventas, stock, hotel o préstamos por voz."

                    tvBenefit4Icon?.text = "📄"
                    tvBenefit4Title?.text = "Comprobantes y tienda personalizada"
                    tvBenefit4Text?.text = "Recibos con tu marca, ofertas y métricas de visitas."

                    tvBenefit5Icon?.text = "☁️"
                    tvBenefit5Title?.text = "250 MB de Almacenamiento en la Nube"
                    tvBenefit5Text?.text = "Hasta ~350 fotos de catálogo y respaldo seguro en línea."

                    btnSubscribe?.text = "Activar Plan Profesional · $formattedPrice15/mes"
                    btnSubscribe?.backgroundTintList = ColorStateList.valueOf(proBlue)
                    tvPriceFooter?.text = if (showSolesDaily15) {
                        "Solo S/ 0.50 al día · Facturación segura por Google Play · Cancela cuando quieras"
                    } else {
                        "Facturación mensual segura por Google Play · Cancela cuando quieras"
                    }
                } else {
                    cardPlan30?.strokeColor = goldStroke
                    cardPlan30?.strokeWidth = (2.0f * density).toInt()
                    cardPlan30?.setCardBackgroundColor(goldBg)
                    tvPlan30Check?.visibility = View.VISIBLE

                    cardPlan15?.strokeColor = slate200
                    cardPlan15?.strokeWidth = (1.2f * density).toInt()
                    cardPlan15?.setCardBackgroundColor(white)
                    tvPlan15Check?.visibility = View.INVISIBLE

                    tvCardPlan30Price?.setTextColor(goldDark)
                    tvCardPlan30Daily?.setTextColor(goldDark)
                    tvCardPlan15Price?.setTextColor(slate900)
                    tvCardPlan15Daily?.setTextColor(slate500)

                    tvSelectedPlanHeader?.text = "Todo lo de Profesional + exclusivo Empresarial"
                    tvSelectedPlanHeader?.setTextColor(goldDark)

                    cardAiGiftStrip?.setCardBackgroundColor(goldBg)
                    cardAiGiftStrip?.strokeColor = goldBorder
                    tvPlanAiCreditsGift?.setTextColor(0xFF92400E.toInt())
                    tvPlanAiCreditsGift?.text = "🎁 Regalo IA: 45 créditos de bienvenida + 15 cada mes (+20% extra en recargas)"

                    iconViews.forEach { it?.background = makeRoundedIconBg(goldIconBg) }

                    tvBenefit1Icon?.text = "🚀"
                    tvBenefit1Title?.text = "Top Mercado + etiquetas de urgencia"
                    tvBenefit1Text?.text = "Prioridad de visibilidad, '🔥 Oferta' y '⚡ Últimas unidades'."

                    tvBenefit2Icon?.text = "✨"
                    tvBenefit2Title?.text = "45 marcos exclusivos (20 animados)"
                    tvBenefit2Text?.text = "Desbloquea los 15 sólidos, 10 degradados y 20 marcos animados."

                    tvBenefit3Icon?.text = "🤖"
                    tvBenefit3Title?.text = "Nexi IA Empresarial (50 consultas/día)"
                    tvBenefit3Text?.text = "5x más capacidad para voz, reportes y redacción automática."

                    tvBenefit4Icon?.text = "📊"
                    tvBenefit4Title?.text = "Panel de conversión y comprobantes"
                    tvBenefit4Text?.text = "Clics a WhatsApp, visitas y recibos digitales con tu marca."

                    tvBenefit5Icon?.text = "☁️"
                    tvBenefit5Title?.text = "1.5 GB en la Nube + soporte prioritario"
                    tvBenefit5Text?.text = "6x más espacio para miles de fotos y Verificación Oficial (✓)."

                    btnSubscribe?.text = "👑 Activar Plan Empresarial · $formattedPrice30/mes"
                    btnSubscribe?.backgroundTintList = ColorStateList.valueOf(goldStroke)
                    tvPriceFooter?.text = if (showSolesDaily30) {
                        "Solo S/ 1.00 al día · Facturación segura por Google Play · Cancela cuando quieras"
                    } else {
                        "Facturación mensual segura por Google Play · Cancela cuando quieras"
                    }
                }
            }

            updateSelectedPlanUI(selectedTier)

            cardPlan15?.setOnClickListener { updateSelectedPlanUI(TIER_PRO_15) }
            cardPlan30?.setOnClickListener { updateSelectedPlanUI(TIER_VIP_30) }

            billingManager?.queryAllSubscriptions { proDetails, vipDetails ->
                activity.runOnUiThread {
                    if (proDetails != null) {
                        detailsPro15 = proDetails
                        val price = proDetails.subscriptionOfferDetails?.firstOrNull()
                            ?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
                        if (!price.isNullOrEmpty()) {
                            formattedPrice15 = price
                            tvCardPlan15Price?.text = "$price / mes"
                        }
                    }
                    if (vipDetails != null) {
                        detailsVip30 = vipDetails
                        val price = vipDetails.subscriptionOfferDetails?.firstOrNull()
                            ?.pricingPhases?.pricingPhaseList?.firstOrNull()?.formattedPrice
                        if (!price.isNullOrEmpty()) {
                            formattedPrice30 = price
                            tvCardPlan30Price?.text = "$price / mes"
                        }
                    }
                    updateSelectedPlanUI(selectedTier)
                }
            }

            btnSubscribe?.setOnClickListener {
                val targetDetails = if (selectedTier == TIER_VIP_30) (detailsVip30 ?: detailsPro15) else detailsPro15
                if (targetDetails != null) {
                    billingManager?.launchPurchaseFlow(activity, targetDetails, selectedTier)
                    dialog.dismiss()
                } else {
                    Toast.makeText(activity, "Conectando con Google Play... Por favor espera un momento", Toast.LENGTH_SHORT).show()
                    billingManager?.queryAllSubscriptions { rePro, reVip ->
                        activity.runOnUiThread {
                            detailsPro15 = rePro
                            detailsVip30 = reVip
                            val retryTarget = if (selectedTier == TIER_VIP_30) (reVip ?: rePro) else rePro
                            if (retryTarget != null) {
                                billingManager.launchPurchaseFlow(activity, retryTarget, selectedTier)
                                dialog.dismiss()
                            } else {
                                Toast.makeText(
                                    activity,
                                    "Asegúrate de tener activos los planes '$PRODUCT_ID_VERIFIED_STORE' y '$PRODUCT_ID_VIP_ENTERPRISE' en Google Play Console.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            }

            dialog.show()
        }
    }

    private var billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    private var cachedProductDetails: ProductDetails? = null
    private var cachedVipProductDetails: ProductDetails? = null
    private var pendingPurchaseTier: String = TIER_PRO_15
    private var isConnected = false

    fun startConnection(onReady: ((ProductDetails?) -> Unit)? = null) {
        if (isConnected && cachedProductDetails != null) {
            onReady?.invoke(cachedProductDetails)
            return
        }

        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    isConnected = true
                    Log.d(TAG, "BillingClient conectado con éxito.")
                    queryAllSubscriptions { proDetails, vipDetails ->
                        cachedProductDetails = proDetails
                        cachedVipProductDetails = vipDetails
                        onReady?.invoke(proDetails)
                    }
                    checkActivePurchases()
                    recoverPendingAiCreditPurchases()
                } else {
                    Log.w(TAG, "Fallo al conectar con Google Play: ${billingResult.debugMessage}")
                    onReady?.invoke(null)
                }
            }

            override fun onBillingServiceDisconnected() {
                isConnected = false
                Log.d(TAG, "BillingClient desconectado de Google Play.")
            }
        })
    }

    fun querySubscriptionDetails(onResult: (ProductDetails?) -> Unit) {
        queryAllSubscriptions { proDetails, _ ->
            onResult(proDetails)
        }
    }

    fun queryAllSubscriptions(onResult: (ProductDetails?, ProductDetails?) -> Unit) {
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_ID_VERIFIED_STORE)
                .setProductType(BillingClient.ProductType.SUBS)
                .build(),
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PRODUCT_ID_VIP_ENTERPRISE)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, queryProductDetailsResult ->
            val productDetailsList = queryProductDetailsResult.productDetailsList
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && productDetailsList.isNotEmpty()) {
                val pro = productDetailsList.firstOrNull { it.productId == PRODUCT_ID_VERIFIED_STORE }
                val vip = productDetailsList.firstOrNull { it.productId == PRODUCT_ID_VIP_ENTERPRISE }
                cachedProductDetails = pro
                cachedVipProductDetails = vip
                onResult(pro, vip)
            } else {
                Log.d(TAG, "No se encontraron suscripciones o aún no están activas en Play Console: ${billingResult.debugMessage}")
                onResult(null, null)
            }
        }
    }

    fun launchPurchaseFlow(
        activity: Activity,
        productDetails: ProductDetails? = cachedProductDetails,
        requestedTier: String = TIER_PRO_15
    ): Boolean {
        val details = productDetails ?: if (requestedTier == TIER_VIP_30) (cachedVipProductDetails ?: cachedProductDetails) else cachedProductDetails
        if (details == null) {
            Log.e(TAG, "No hay detalles del producto para iniciar compra.")
            return false
        }
        pendingPurchaseTier = requestedTier

        val offerToken = details.subscriptionOfferDetails?.firstOrNull()?.offerToken ?: ""
        val productDetailsParamsList = listOf(
            BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(details)
                .setOfferToken(offerToken)
                .build()
        )

        lastFlowWasAiCredits = false
        val billingFlowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(productDetailsParamsList)
            .apply {
                // El servidor comprueba que la suscripción sea de esta cuenta antes de dar créditos.
                FirebaseAuth.getInstance().currentUser?.uid?.let { setObfuscatedAccountId(AiCreditsApi.obfuscatedAccountId(it)) }
            }
            .build()

        val response = billingClient.launchBillingFlow(activity, billingFlowParams)
        return response.responseCode == BillingClient.BillingResponseCode.OK
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun notifySubscriptionStatusChanged(isVerified: Boolean, detail: String?) {
        val callback = onSubscriptionStatusChanged ?: return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            callback.invoke(isVerified, detail)
        } else {
            mainHandler.post { callback.invoke(isVerified, detail) }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: List<Purchase>?) {
        if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && purchases != null) {
            for (purchase in purchases) {
                if (isAiCreditPurchase(purchase)) {
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> redeemAndConsume(purchase, silent = false)
                        Purchase.PurchaseState.PENDING -> emitAiCreditEvent(AiCreditPurchaseEvent.Pending)
                        else -> Unit
                    }
                } else {
                    handlePurchase(purchase, isNewPurchase = true)
                }
            }
        } else if (lastFlowWasAiCredits) {
            lastFlowWasAiCredits = false
            if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
                emitAiCreditEvent(AiCreditPurchaseEvent.Canceled)
            } else if (billingResult.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                // Pack pagado pero sin consumir: se canjea ahora.
                recoverPendingAiCreditPurchases()
            } else {
                emitAiCreditEvent(AiCreditPurchaseEvent.Failed("Google Play no pudo completar la compra. Inténtalo de nuevo."))
            }
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.d(TAG, "Compra cancelada por el usuario.")
            notifySubscriptionStatusChanged(false, "Compra cancelada")
        } else {
            Log.e(TAG, "Error en compra: ${billingResult.debugMessage}")
            notifySubscriptionStatusChanged(false, billingResult.debugMessage)
        }
    }

    private fun handlePurchase(purchase: Purchase, isNewPurchase: Boolean = false) {
        if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
            // Regalo de créditos IA del plan: forzado al activar/renovar, si no una vez al día.
            syncAiPlanCredits(appContext, purchase.purchaseToken, force = isNewPurchase)
            val tier = when {
                purchase.products.contains(PRODUCT_ID_VIP_ENTERPRISE) -> TIER_VIP_30
                purchase.products.contains(PRODUCT_ID_VERIFIED_STORE) -> TIER_PRO_15
                else -> pendingPurchaseTier
            }
            if (!purchase.isAcknowledged) {
                val acknowledgeParams = AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(purchase.purchaseToken)
                    .build()

                billingClient.acknowledgePurchase(acknowledgeParams) { result ->
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        Log.d(TAG, "Compra reconocida correctamente ($tier).")
                        syncVerifiedStatusWithFirestore(isVerified = true, tier = tier, purchaseToken = purchase.purchaseToken)
                    } else {
                        Log.e(TAG, "Error al reconocer la compra: ${result.debugMessage}")
                    }
                }
            } else {
                syncVerifiedStatusWithFirestore(isVerified = true, tier = tier, purchaseToken = purchase.purchaseToken)
            }
        }
    }

    fun checkActivePurchases() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val vipPurchase = purchases.firstOrNull { p ->
                    p.products.contains(PRODUCT_ID_VIP_ENTERPRISE) &&
                            p.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                val proPurchase = purchases.firstOrNull { p ->
                    p.products.contains(PRODUCT_ID_VERIFIED_STORE) &&
                            p.purchaseState == Purchase.PurchaseState.PURCHASED
                }
                val activePurchase = vipPurchase ?: proPurchase
                val isVerified = activePurchase != null
                if (activePurchase != null) {
                    handlePurchase(activePurchase)
                } else {
                    // Sin suscripción activa en Google Play: limpiar has_play_subscription y recalcular
                    // el tier efectivo contra verified_plan_* y cortesía para que no quede pegado.
                    val prefs = appContext.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                    val effectiveTier = resolveEffectiveTier(
                        revoked = isVerificationRevoked(appContext),
                        courtesyTier = prefs.getString("courtesy_plan_tier", null),
                        courtesyExpiresAt = prefs.getLong("courtesy_expires_at", 0L),
                        verifiedTier = prefs.getString("verified_plan_tier", null),
                        verifiedExpiresAt = prefs.getLong("verified_plan_expires_at", 0L),
                        hasPlaySub = false,
                        localSubTier = TIER_FREE
                    )
                    prefs.edit()
                        .putBoolean("has_play_subscription", false)
                        .putString("subscription_tier", effectiveTier)
                        .putInt("cloud_limit_mb", getCloudLimitMb(effectiveTier))
                        .apply()

                    // El servidor revisa si hay cortesía del Super Admin o plan verificado vigente.
                    syncAiPlanCredits(appContext, null)
                    notifySubscriptionStatusChanged(
                        effectiveTier != TIER_FREE,
                        effectiveTier.takeIf { it != TIER_FREE }
                    )
                }
            }
        }
    }

    private fun syncVerifiedStatusWithFirestore(
        isVerified: Boolean,
        tier: String = TIER_PRO_15,
        purchaseToken: String? = null
    ) {
        val prefs = appContext.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("has_play_subscription", isVerified).apply()

        // Respetar cortesía vigente del Panel Web Admin si Google Play no tiene compra activa
        val activeCourtesy = getActiveCourtesyTier(appContext)
        val isRevoked = isVerificationRevoked(appContext)
        val effectiveTier = when {
            isRevoked -> TIER_FREE
            isVerified -> tier
            activeCourtesy != null -> activeCourtesy
            else -> TIER_FREE
        }
        val effectiveVerified = !isRevoked && (isVerified || activeCourtesy != null)
        val cloudLimitMb = getCloudLimitMb(effectiveTier)

        prefs.edit()
            .putString("subscription_tier", effectiveTier)
            .putInt("cloud_limit_mb", cloudLimitMb)
            .apply()

        // Si el plan proviene de cortesía activa y no hay compra Play, no sobreescribir Firestore
        if (!isVerified && activeCourtesy != null) return

        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid.isNullOrEmpty()) {
            notifySubscriptionStatusChanged(effectiveVerified, effectiveTier)
            return
        }
        val db = FirebaseFirestore.getInstance()

        // Plan y Verificación son independientes: comprar Pro/Premium actualiza la suscripción
        // y habilita solicitar verificación, pero NUNCA escribe `is_verified = true` en automático.
        val data = mutableMapOf<String, Any>(
            "subscription_status" to if (effectiveVerified) "ACTIVE" else "INACTIVE",
            "subscription_tier" to effectiveTier,
            "subscription_plan" to if (effectiveTier == TIER_VIP_30) PRODUCT_ID_VIP_ENTERPRISE else PRODUCT_ID_VERIFIED_STORE,
            "cloud_limit_mb" to cloudLimitMb,
            "subscription_updated_at" to System.currentTimeMillis()
        )
        // El token de compra ya NO se guarda en Firestore (cualquiera podía leerlo y reusarlo).
        // El servidor lo recibe solo por syncAiPlanCredits y lo verifica con Google Play.

        // 1. Guardar a nivel de usuario
        db.collection("users").document(uid)
            .set(data, SetOptions.merge())
            .addOnSuccessListener {
                Log.d(TAG, "Estado de suscripción ($effectiveTier) sincronizado en users.")
            }

        // 2. Guardar a nivel de settings en cada rubro (sin tocar `is_verified`)
        val rubros = listOf("HOTEL", "PRODUCTS", "LOANS")
        rubros.forEach { rubro ->
            db.collection("users").document(uid)
                .collection("settings").document(rubro)
                .set(data, SetOptions.merge())
        }

        notifySubscriptionStatusChanged(effectiveVerified, effectiveTier)
    }

    // ---------------------------------------------------------------------------------------
    // Créditos IA (packs INAPP consumibles)
    // ---------------------------------------------------------------------------------------

    private var lastFlowWasAiCredits = false
    private val redeemingTokens = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Consulta los 3 packs en Play (precio local formateado). Lista vacía si Play no responde. */
    fun queryAiCreditPacks(onResult: (Map<String, ProductDetails>) -> Unit) {
        val run = {
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(AI_CREDIT_PACKS.keys.map { id ->
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(id)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                })
                .build()
            billingClient.queryProductDetailsAsync(params) { result, details ->
                val map = if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    details.productDetailsList.associateBy { it.productId }
                } else emptyMap()
                mainHandler.post { onResult(map) }
            }
        }
        if (billingClient.isReady) run() else startConnection { run() }
    }

    /** Abre la compra de un pack con el id de cuenta ofuscado (= sha256(uid)) que el servidor exige. */
    fun launchAiCreditPurchase(activity: Activity, details: ProductDetails): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        lastFlowWasAiCredits = true
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build())
            )
            .setObfuscatedAccountId(AiCreditsApi.obfuscatedAccountId(uid))
            .build()
        return billingClient.launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
    }

    private fun isAiCreditPurchase(purchase: Purchase): Boolean =
        purchase.products.any { AI_CREDIT_PACKS.containsKey(it) }

    /**
     * Canjea en el servidor y SOLO si responde ok (o ya estaba acreditada) consume la compra.
     * Si falla, la compra queda sin consumir y se reintenta al abrir la app.
     */
    private fun redeemAndConsume(purchase: Purchase, silent: Boolean) {
        val token = purchase.purchaseToken
        val productId = purchase.products.firstOrNull { AI_CREDIT_PACKS.containsKey(it) } ?: return
        if (!redeemingTokens.add(token)) return
        creditsScope.launch {
            try {
                val reply = AiCreditsApi.redeemPurchase(token, productId)
                if (reply.ok) {
                    val credits = reply.result?.optInt("credits", AI_CREDIT_PACKS[productId] ?: 0) ?: 0
                    val already = reply.result?.optBoolean("alreadyRedeemed", false) ?: false
                    consume(token)
                    if (!silent || !already) emitAiCreditEvent(AiCreditPurchaseEvent.Credited(credits, already))
                } else if (!silent) {
                    emitAiCreditEvent(AiCreditPurchaseEvent.Failed(reply.message, reply.code))
                }
            } finally {
                redeemingTokens.remove(token)
            }
        }
    }

    private fun consume(token: String) {
        val params = ConsumeParams.newBuilder().setPurchaseToken(token).build()
        billingClient.consumeAsync(params) { result, _ ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                Log.w(TAG, "No se pudo consumir la compra de créditos (se reintentará): ${result.debugMessage}")
            }
        }
    }

    /** Recupera packs pagados que no se alcanzaron a canjear o consumir (app cerrada, sin red…). */
    fun recoverPendingAiCreditPurchases() {
        if (FirebaseAuth.getInstance().currentUser == null) return
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        billingClient.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryPurchasesAsync
            purchases
                .filter { isAiCreditPurchase(it) && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                .forEach { redeemAndConsume(it, silent = true) }
        }
    }

    fun destroy() {
        if (billingClient.isReady) {
            billingClient.endConnection()
        }
    }
}

/** Eventos del canje de créditos IA para la tienda de créditos y el Estudio IA. */
sealed class AiCreditPurchaseEvent {
    data class Credited(val credits: Int, val alreadyRedeemed: Boolean) : AiCreditPurchaseEvent()
    object Pending : AiCreditPurchaseEvent()
    object Canceled : AiCreditPurchaseEvent()
    data class Failed(val message: String, val code: String = "") : AiCreditPurchaseEvent()
}
