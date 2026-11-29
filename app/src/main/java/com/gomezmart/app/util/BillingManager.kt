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
import java.util.Locale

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

                    val remoteStatus = snapshot.getString("subscription_status")?.trim()?.uppercase().orEmpty()
                    val remoteTier = snapshot.getString("subscription_tier")?.trim()?.uppercase().orEmpty()
                    val hasPlaySub = prefs.getBoolean("has_play_subscription", false)

                    val resolvedTier = resolveEffectiveTier(
                        revoked = revoked,
                        courtesyTier = courtesyTier,
                        courtesyExpiresAt = courtesyExpiresAt,
                        remoteStatus = remoteStatus,
                        remoteTier = remoteTier,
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
            remoteStatus: String?,
            remoteTier: String?,
            hasPlaySub: Boolean,
            localSubTier: String?,
            nowMs: Long = System.currentTimeMillis()
        ): String {
            if (revoked) return TIER_FREE
            val cleanCourtesy = courtesyTier?.trim()?.uppercase().orEmpty()
            if ((cleanCourtesy == TIER_PRO_15 || cleanCourtesy == TIER_VIP_30) && courtesyExpiresAt > nowMs) {
                return cleanCourtesy
            }
            val cleanRemoteStatus = remoteStatus?.trim()?.uppercase().orEmpty()
            val cleanRemoteTier = remoteTier?.trim()?.uppercase().orEmpty()
            if (cleanRemoteStatus == "ACTIVE" && (cleanRemoteTier == TIER_PRO_15 || cleanRemoteTier == TIER_VIP_30)) {
                return cleanRemoteTier
            }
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
            defaultTier: String = TIER_PRO_15
        ) {
            val dialog = BottomSheetDialog(activity)
            val sheetView = activity.layoutInflater.inflate(R.layout.dialog_store_verification_subscription, null)
            dialog.setContentView(sheetView)

            val cardPlan15 = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlan15)
            val cardPlan30 = sheetView.findViewById<MaterialCardView>(R.id.cardSelectPlan30)
            val tvCardPlan15Price = sheetView.findViewById<TextView>(R.id.tvCardPlan15Price)
            val tvCardPlan30Price = sheetView.findViewById<TextView>(R.id.tvCardPlan30Price)

            val tvCloudUsageTitle = sheetView.findViewById<TextView>(R.id.tvCloudUsageTitle)
            val tvCloudUsageBadge = sheetView.findViewById<TextView>(R.id.tvCloudUsageBadge)
            val pbCloudStorageUsage = sheetView.findViewById<ProgressBar>(R.id.pbCloudStorageUsage)
            val tvCloudUsageSub = sheetView.findViewById<TextView>(R.id.tvCloudUsageSub)

            val tvSelectedPlanHeader = sheetView.findViewById<TextView>(R.id.tvSelectedPlanHeader)
            val tvBenefit1Icon = sheetView.findViewById<TextView>(R.id.tvBenefit1Icon)
            val tvBenefit1Text = sheetView.findViewById<TextView>(R.id.tvBenefit1Text)
            val tvBenefit2Icon = sheetView.findViewById<TextView>(R.id.tvBenefit2Icon)
            val tvBenefit2Text = sheetView.findViewById<TextView>(R.id.tvBenefit2Text)
            val tvBenefit3Icon = sheetView.findViewById<TextView>(R.id.tvBenefit3Icon)
            val tvBenefit3Text = sheetView.findViewById<TextView>(R.id.tvBenefit3Text)
            val tvBenefit4Icon = sheetView.findViewById<TextView>(R.id.tvBenefit4Icon)
            val tvBenefit4Text = sheetView.findViewById<TextView>(R.id.tvBenefit4Text)
            val tvBenefit5Icon = sheetView.findViewById<TextView>(R.id.tvBenefit5Icon)
            val tvBenefit5Text = sheetView.findViewById<TextView>(R.id.tvBenefit5Text)

            val tvPrice = sheetView.findViewById<TextView>(R.id.tvSubscriptionPrice)
            val btnSubscribe = sheetView.findViewById<MaterialButton>(R.id.btnSubscribeWithGooglePlay)

            // 1. Poblar barra de almacenamiento en la nube desde preferencias y Firestore
            fun renderCloudQuota(usedBytes: Long, tier: String) {
                val limitMb = getCloudLimitMb(tier)
                val usedMb = (usedBytes.toDouble() / (1024.0 * 1024.0)).coerceAtLeast(1.2)
                val percent = ((usedMb / limitMb.toDouble()) * 100.0).toInt().coerceIn(5, 100)

                val isCourtesy = hasActiveCourtesyPlan(activity)
                val planLabel = when (tier) {
                    TIER_VIP_30 -> if (isCourtesy) "Empresarial · Cortesía" else "Plan Empresarial"
                    TIER_PRO_15 -> if (isCourtesy) "Profesional · Cortesía" else "Plan Profesional"
                    else -> "Plan Básico Gratis"
                }
                tvCloudUsageTitle?.text = "☁️ Tu Nube Actual ($planLabel)"
                val limitText = if (limitMb >= 1000) "1.5 GB" else "$limitMb MB"
                tvCloudUsageBadge?.text = String.format(Locale.US, "%.1f MB / %s", usedMb, limitText)
                pbCloudStorageUsage?.progress = percent

                if (percent >= 80 && tier == TIER_FREE) {
                    pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.amber_600))
                    tvCloudUsageSub?.text = "⚠️ Tu nube gratuita está casi llena. Amplía a 250 MB o 1.5 GB para subir más fotos."
                } else {
                    pbCloudStorageUsage?.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_600))
                    tvCloudUsageSub?.text = "Fotos de catálogo, habitaciones, galerías y respaldo seguro en línea."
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

                val proBlue = Color.parseColor("#2563EB")
                val proBlueDark = Color.parseColor("#1D4ED8")
                val proBlueBg = Color.parseColor("#EFF6FF")
                val goldDark = Color.parseColor("#B45309")
                val goldStroke = Color.parseColor("#D97706")
                val goldBg = Color.parseColor("#FFFBEB")
                val white = ContextCompat.getColor(activity, R.color.white)
                val slate200 = ContextCompat.getColor(activity, R.color.slate_200)
                val slate800 = ContextCompat.getColor(activity, R.color.slate_800)

                if (!isVip) {
                    cardPlan15?.strokeColor = proBlue
                    cardPlan15?.strokeWidth = (2 * activity.resources.displayMetrics.density).toInt()
                    cardPlan15?.setCardBackgroundColor(proBlueBg)

                    cardPlan30?.strokeColor = slate200
                    cardPlan30?.strokeWidth = (1.2f * activity.resources.displayMetrics.density).toInt()
                    cardPlan30?.setCardBackgroundColor(white)
                    tvCardPlan15Price?.setTextColor(proBlueDark)
                    tvCardPlan30Price?.setTextColor(slate800)

                    tvSelectedPlanHeader?.text = "Beneficios del Plan Pro ($formattedPrice15/mes):"
                    tvSelectedPlanHeader?.setTextColor(proBlueDark)

                    tvBenefit1Icon?.text = "🛡️"
                    tvBenefit1Text?.text = "Aro azul Pro, etiqueta oficial y derecho a solicitar Verificación Oficial (✓)."
                    tvBenefit2Icon?.text = "☁️"
                    tvBenefit2Text?.text = "250 MB de Almacenamiento en la Nube (~350 fotos de catálogo y respaldo)."
                    tvBenefit3Icon?.text = "🎨"
                    tvBenefit3Text?.text = "Personalización completa de tienda, publicación de ofertas y novedades."
                    tvBenefit4Icon?.text = "📄"
                    tvBenefit4Text?.text = "Comprobantes digitales 100% con el logo de tu empresa y estadísticas de visitas."
                    tvBenefit5Icon?.text = "🤖"
                    tvBenefit5Text?.text = "Copiloto Nexi IA: 10 peticiones diarias para gestionar tu hotel y negocio."

                    tvPrice?.text = "$formattedPrice15 / mes"
                    tvPrice?.setTextColor(proBlueDark)
                    btnSubscribe?.text = "Activar Plan Pro ($formattedPrice15/mes)"
                    btnSubscribe?.backgroundTintList = ColorStateList.valueOf(proBlue)
                } else {
                    cardPlan30?.strokeColor = goldStroke
                    cardPlan30?.strokeWidth = (2.2f * activity.resources.displayMetrics.density).toInt()
                    cardPlan30?.setCardBackgroundColor(goldBg)

                    cardPlan15?.strokeColor = slate200
                    cardPlan15?.strokeWidth = (1.2f * activity.resources.displayMetrics.density).toInt()
                    cardPlan15?.setCardBackgroundColor(white)
                    tvCardPlan30Price?.setTextColor(goldDark)
                    tvCardPlan15Price?.setTextColor(slate800)

                    tvSelectedPlanHeader?.text = "Beneficios del Plan Premium ($formattedPrice30/mes):"
                    tvSelectedPlanHeader?.setTextColor(goldDark)

                    tvBenefit1Icon?.text = "👑"
                    tvBenefit1Text?.text = "Aro dorado Premium, etiqueta 👑 Premium, Top Mercado y derecho a solicitar Verificación Oficial (✓)."
                    tvBenefit2Icon?.text = "☁️"
                    tvBenefit2Text?.text = "1.5 GB (1,500 MB) de Almacenamiento en la Nube para miles de fotos y respaldos."
                    tvBenefit3Icon?.text = "🤖"
                    tvBenefit3Text?.text = "Copiloto Nexi IA Premium: 50 peticiones diarias para tu Hotel y Negocio + Soporte prioritario."
                    tvBenefit4Icon?.text = "🔥"
                    tvBenefit4Text?.text = "Etiquetas de urgencia en el Mercado ('🔥 Oferta', '⚡ Últimas unidades') + Comprobantes propios."
                    tvBenefit5Icon?.text = "📊"
                    tvBenefit5Text?.text = "Panel completo de conversión (clics a WhatsApp, visitas) y respaldo total prioritario."

                    tvPrice?.text = "$formattedPrice30 / mes"
                    tvPrice?.setTextColor(goldDark)
                    btnSubscribe?.text = "Activar Plan Premium ($formattedPrice30/mes)"
                    btnSubscribe?.backgroundTintList = ColorStateList.valueOf(goldStroke)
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

        val billingFlowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(productDetailsParamsList)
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
                handlePurchase(purchase)
            }
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.d(TAG, "Compra cancelada por el usuario.")
            notifySubscriptionStatusChanged(false, "Compra cancelada")
        } else {
            Log.e(TAG, "Error en compra: ${billingResult.debugMessage}")
            notifySubscriptionStatusChanged(false, billingResult.debugMessage)
        }
    }

    private fun handlePurchase(purchase: Purchase) {
        if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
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
                    notifySubscriptionStatusChanged(false, null)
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
        if (purchaseToken != null) {
            data["purchase_token"] = purchaseToken
        }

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

    fun destroy() {
        if (billingClient.isReady) {
            billingClient.endConnection()
        }
    }
}
