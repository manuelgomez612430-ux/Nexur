package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.util.Log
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
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.dialog.SubscriptionPlansBottomSheet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Gestor oficial de Google Play Billing para los 5 planes de suscripción de GoMezMart
 * (modelo Greenter + CDT gratuito):
 * - Plan Gratuito (FREE - S/ 0 - 20 MB Nube · logo GoMezMart)
 * - Plan Básico (BASIC - S/ 19.90/mes - 150 MB Nube · 15 IA/mes · logo propio en Mi ticketera)
 * - Plan Profesional (PRO - S/ 29.90/mes - 500 MB Nube · 2 colab · 40 IA/mes · Sync + Marcos Pro + ✓)
 * - Plan Empresarial (BUSINESS - S/ 89.90/mes - 1.5 GB Nube · 5 colab · 100 IA/mes)
 * - Plan VIP (VIP - S/ 179.90/mes - 5 GB Nube · 15 colab · 250 IA/mes · Todos los sistemas)
 *
 * Mantiene 100 % compatibilidad hacia atrás con los planes legacy `PRO_15` y `VIP_30`.
 */
class BillingManager(
    private val appContext: Context,
    private val onSubscriptionStatusChanged: ((Boolean, String?) -> Unit)? = null
) : PurchasesUpdatedListener {

    companion object {
        const val TAG = "BillingManager"

        // Product IDs legacy (mantener intactos para retrocompatibilidad con suscriptores activos)
        const val PRODUCT_ID_VERIFIED_STORE = "verified_store_monthly"
        const val PRODUCT_ID_VIP_ENTERPRISE = "business_vip_monthly"

        // Nuevos Product IDs de Google Play (5 planes GoMezMart)
        const val PRODUCT_ID_BASIC = "plan_basic_monthly"
        const val PRODUCT_ID_PRO_MONTHLY = "plan_pro_monthly"
        const val PRODUCT_ID_BUSINESS = "plan_business_monthly"
        const val PRODUCT_ID_VIP_MONTHLY = "plan_vip_monthly"

        /**
         * Únicos Product IDs consultables y comprables en la tienda de nuevos planes.
         * Los SKUs legacy (`verified_store_monthly`, `business_vip_monthly`) nunca se ofrecen
         * a usuarios nuevos y solo se conservan para reconocer suscriptores activos existentes.
         */
        val NEW_SUBSCRIPTION_PRODUCT_IDS: List<String> = listOf(
            PRODUCT_ID_BASIC,
            PRODUCT_ID_PRO_MONTHLY,
            PRODUCT_ID_BUSINESS,
            PRODUCT_ID_VIP_MONTHLY
        )

        val ALL_SUBSCRIPTION_PRODUCT_IDS: List<String> = listOf(
            PRODUCT_ID_BASIC,
            PRODUCT_ID_PRO_MONTHLY,
            PRODUCT_ID_BUSINESS,
            PRODUCT_ID_VIP_MONTHLY,
            PRODUCT_ID_VERIFIED_STORE,
            PRODUCT_ID_VIP_ENTERPRISE
        )

        // Tiers canónicos (5 planes)
        const val TIER_FREE = "FREE"
        const val TIER_BASIC = "BASIC"
        const val TIER_PRO = "PRO"
        const val TIER_BUSINESS = "BUSINESS"
        const val TIER_VIP = "VIP"

        // Tiers legacy (mantener intactos para retrocompatibilidad)
        const val TIER_PRO_15 = "PRO_15"
        const val TIER_VIP_30 = "VIP_30"

        // Límites legacy (compatibilidad con pruebas y lectores existentes)
        const val LIMIT_MB_FREE = 15
        const val LIMIT_MB_PRO_15 = 250
        const val LIMIT_MB_VIP_30 = 1500

        // Límites canónicos de los 5 planes (MB)
        const val STORAGE_LIMIT_MB_FREE = 20L
        const val STORAGE_LIMIT_MB_BASIC = 150L
        const val STORAGE_LIMIT_MB_PRO = 500L
        const val STORAGE_LIMIT_MB_BUSINESS = 1536L
        const val STORAGE_LIMIT_MB_VIP = 5120L

        /** Precios de respaldo (modelo Greenter + CDT gratuito) si Google Play aún no respondió. */
        val PLAN_FALLBACK_PRICES: Map<String, String> = linkedMapOf(
            TIER_BASIC to "S/ 19.90",
            TIER_PRO to "S/ 29.90",
            TIER_BUSINESS to "S/ 89.90",
            TIER_VIP to "S/ 179.90"
        )

        /**
         * Normaliza cualquier código de plan (canónico, legacy o Product ID) al tier canónico:
         * `FREE`, `BASIC`, `PRO`, `BUSINESS`, `VIP`.
         */
        fun normalizeTier(raw: String?): String {
            return when (raw?.trim()?.uppercase(Locale.ROOT).orEmpty()) {
                TIER_BASIC, "BASIC_20", "BASICO", "BÁSICO", "PLAN_BASIC_MONTHLY" -> TIER_BASIC
                TIER_PRO, TIER_PRO_15, "PRO_30", "PROFESIONAL", "VERIFIED_STORE_MONTHLY", "PLAN_PRO_MONTHLY" -> TIER_PRO
                TIER_BUSINESS, "BUSINESS_90", TIER_VIP_30, "PREMIUM", "EMPRESARIAL", "BUSINESS_VIP_MONTHLY", "PLAN_BUSINESS_MONTHLY" -> TIER_BUSINESS
                TIER_VIP, "VIP_180", "PLAN_VIP_MONTHLY" -> TIER_VIP
                else -> TIER_FREE
            }
        }

        fun getStorageLimitMb(tier: String): Long {
            return when (normalizeTier(tier)) {
                TIER_VIP -> STORAGE_LIMIT_MB_VIP
                TIER_BUSINESS -> STORAGE_LIMIT_MB_BUSINESS
                TIER_PRO -> STORAGE_LIMIT_MB_PRO
                TIER_BASIC -> STORAGE_LIMIT_MB_BASIC
                else -> STORAGE_LIMIT_MB_FREE
            }
        }

        fun getMaxCollaborators(tier: String): Int {
            return when (normalizeTier(tier)) {
                TIER_VIP -> 15
                TIER_BUSINESS -> 5
                TIER_PRO -> 2
                TIER_BASIC -> 0
                else -> 0
            }
        }

        fun getMonthlyAiCredits(tier: String): Int {
            return when (normalizeTier(tier)) {
                TIER_VIP -> 250
                TIER_BUSINESS -> 100
                TIER_PRO -> 40
                TIER_BASIC -> 15
                else -> 0
            }
        }

        fun getSunatMonthlyQuota(tier: String): Int {
            return when (normalizeTier(tier)) {
                TIER_VIP -> 5000
                TIER_BUSINESS -> 1500
                TIER_PRO -> 500
                TIER_BASIC -> 250
                else -> 25
            }
        }

        fun canUseCustomTicketLogo(tier: String): Boolean = normalizeTier(tier) != TIER_FREE

        fun canUseRealtimeSync(tier: String): Boolean {
            return when (normalizeTier(tier)) {
                TIER_PRO, TIER_BUSINESS, TIER_VIP -> true
                else -> false
            }
        }

        fun isPaidTier(tier: String): Boolean = normalizeTier(tier) != TIER_FREE

        fun getDisplayName(tier: String): String {
            return when (normalizeTier(tier)) {
                TIER_BASIC -> "Básico"
                TIER_PRO -> "Profesional"
                TIER_BUSINESS -> "Empresarial"
                TIER_VIP -> "VIP"
                else -> "Gratuito"
            }
        }

        fun getProductIdForTier(tier: String): String {
            return when (normalizeTier(tier)) {
                TIER_BASIC -> PRODUCT_ID_BASIC
                TIER_PRO -> PRODUCT_ID_PRO_MONTHLY
                TIER_BUSINESS -> PRODUCT_ID_BUSINESS
                TIER_VIP -> PRODUCT_ID_VIP_MONTHLY
                else -> PRODUCT_ID_PRO_MONTHLY
            }
        }

        fun getTierForProductId(productId: String): String {
            return when (productId.trim().lowercase(Locale.ROOT)) {
                PRODUCT_ID_BASIC -> TIER_BASIC
                PRODUCT_ID_PRO_MONTHLY, PRODUCT_ID_VERIFIED_STORE -> TIER_PRO
                PRODUCT_ID_BUSINESS, PRODUCT_ID_VIP_ENTERPRISE -> TIER_BUSINESS
                PRODUCT_ID_VIP_MONTHLY -> TIER_VIP
                else -> TIER_FREE
            }
        }

        fun getTierRank(tier: String): Int {
            return when (normalizeTier(tier)) {
                TIER_VIP -> 4
                TIER_BUSINESS -> 3
                TIER_PRO -> 2
                TIER_BASIC -> 1
                else -> 0
            }
        }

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

        private val featuredListeners = CopyOnWriteArraySet<(FeaturedPurchaseEvent) -> Unit>()

        /** Eventos de las compras de Destacados con Google Play (ver FeaturedPromoteActivity). */
        fun addFeaturedListener(listener: (FeaturedPurchaseEvent) -> Unit) { featuredListeners.add(listener) }
        fun removeFeaturedListener(listener: (FeaturedPurchaseEvent) -> Unit) { featuredListeners.remove(listener) }

        private fun emitFeaturedEvent(event: FeaturedPurchaseEvent) {
            mainLooperHandler.post { featuredListeners.forEach { runCatching { it(event) } } }
        }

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
            val tier = prefs.getString("courtesy_plan_tier", null)?.trim()?.uppercase(Locale.ROOT)
            val expiresAt = prefs.getLong("courtesy_expires_at", 0L)
            if (!tier.isNullOrEmpty() && isPaidTier(tier) && expiresAt > System.currentTimeMillis()) {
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

                val courtesyTier = snapshot.getString("courtesy_plan_tier")?.trim()?.uppercase(Locale.ROOT).orEmpty()
                val courtesyExpiresAt = when (val raw = snapshot.get("courtesy_expires_at")) {
                    is Number -> raw.toLong()
                    is String -> raw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val isCourtesyActive = isPaidTier(courtesyTier) &&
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
            val cleanCourtesy = courtesyTier?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (isPaidTier(cleanCourtesy) && courtesyExpiresAt > nowMs) {
                return cleanCourtesy
            }
            val cleanVerified = verifiedTier?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (isPaidTier(cleanVerified) && verifiedExpiresAt > nowMs) {
                return cleanVerified
            }
            // Respaldo local: la compra de Play que ve este mismo dispositivo.
            val cleanLocal = localSubTier?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (hasPlaySub && isPaidTier(cleanLocal)) {
                return cleanLocal
            }
            return TIER_FREE
        }

        fun getCloudLimitMb(tier: String): Int {
            return when (tier.trim().uppercase(Locale.ROOT)) {
                TIER_VIP, "VIP_180" -> STORAGE_LIMIT_MB_VIP.toInt()
                TIER_BUSINESS, "BUSINESS_90" -> STORAGE_LIMIT_MB_BUSINESS.toInt()
                TIER_VIP_30 -> LIMIT_MB_VIP_30
                TIER_PRO, "PRO_30" -> STORAGE_LIMIT_MB_PRO.toInt()
                TIER_PRO_15 -> LIMIT_MB_PRO_15
                TIER_BASIC, "BASIC_20" -> STORAGE_LIMIT_MB_BASIC.toInt()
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
         * Muestra el BottomSheet unificado de los 5 planes de suscripción de GoMezMart
         * delegando a [SubscriptionPlansBottomSheet].
         */
        fun showSubscriptionBottomSheet(
            activity: Activity,
            billingManager: BillingManager?,
            defaultTier: String = TIER_BUSINESS
        ) {
            val resolvedTier = normalizeTier(defaultTier).takeIf { isPaidTier(it) } ?: TIER_BUSINESS
            SubscriptionPlansBottomSheet.show(
                activity = activity,
                billingManager = billingManager ?: BillingManager(activity),
                defaultTier = resolvedTier
            )
        }
    }

    private var billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build()

    private var cachedProductDetails: ProductDetails? = null
    private var cachedVipProductDetails: ProductDetails? = null
    private val cachedSubscriptionDetailsByTier = mutableMapOf<String, ProductDetails>()
    private val cachedSubscriptionDetailsByProductId = mutableMapOf<String, ProductDetails>()
    private var pendingPurchaseTier: String = TIER_PRO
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
                    querySubscriptionPlans { plansMap ->
                        onReady?.invoke(plansMap[TIER_PRO] ?: plansMap.values.firstOrNull())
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
        querySubscriptionPlans { plansMap ->
            onResult(plansMap[TIER_PRO] ?: plansMap.values.firstOrNull())
        }
    }

    /**
     * Consulta en Google Play ÚNICAMENTE los 4 nuevos planes (`plan_basic_monthly`,
     * `plan_pro_monthly`, `plan_business_monthly`, `plan_vip_monthly`) y devuelve un mapa
     * indexado por tier canónico (`BASIC`, `PRO`, `BUSINESS`, `VIP`).
     *
     * No hace fallback a los SKUs legacy (`verified_store_monthly`, `business_vip_monthly`)
     * para evitar mostrar o vender precios antiguos a usuarios nuevos.
     */
    fun querySubscriptionPlans(onResult: (Map<String, ProductDetails>) -> Unit) {
        val runQuery = {
            val productList = NEW_SUBSCRIPTION_PRODUCT_IDS.map { productId ->
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(productId)
                    .setProductType(BillingClient.ProductType.SUBS)
                    .build()
            }
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(productList)
                .build()

            billingClient.queryProductDetailsAsync(params) { billingResult, queryProductDetailsResult ->
                val productDetailsList = queryProductDetailsResult.productDetailsList
                if (billingResult.responseCode == BillingClient.BillingResponseCode.OK && productDetailsList.isNotEmpty()) {
                    val byProductId = productDetailsList
                        .filter { it.productId in NEW_SUBSCRIPTION_PRODUCT_IDS }
                        .associateBy { it.productId }
                    cachedSubscriptionDetailsByProductId.clear()
                    cachedSubscriptionDetailsByProductId.putAll(byProductId)

                    val resolvedByTier = linkedMapOf<String, ProductDetails>()
                    byProductId[PRODUCT_ID_BASIC]?.let { resolvedByTier[TIER_BASIC] = it }
                    byProductId[PRODUCT_ID_PRO_MONTHLY]?.let { resolvedByTier[TIER_PRO] = it }
                    byProductId[PRODUCT_ID_BUSINESS]?.let { resolvedByTier[TIER_BUSINESS] = it }
                    byProductId[PRODUCT_ID_VIP_MONTHLY]?.let { resolvedByTier[TIER_VIP] = it }

                    cachedSubscriptionDetailsByTier.clear()
                    cachedSubscriptionDetailsByTier.putAll(resolvedByTier)
                    cachedProductDetails = resolvedByTier[TIER_PRO]
                    cachedVipProductDetails = resolvedByTier[TIER_BUSINESS] ?: resolvedByTier[TIER_VIP]

                    onResult(resolvedByTier)
                } else {
                    cachedSubscriptionDetailsByProductId.clear()
                    cachedSubscriptionDetailsByTier.clear()
                    cachedProductDetails = null
                    cachedVipProductDetails = null
                    Log.d(TAG, "No se encontraron suscripciones nuevas activas en Play Console: ${billingResult.debugMessage}")
                    onResult(emptyMap())
                }
            }
        }
        if (billingClient.isReady) {
            runQuery()
        } else {
            startConnection { runQuery() }
        }
    }

    fun queryAllSubscriptions(onResult: (ProductDetails?, ProductDetails?) -> Unit) {
        querySubscriptionPlans { plansMap ->
            val pro = plansMap[TIER_PRO]
            val businessOrVip = plansMap[TIER_BUSINESS] ?: plansMap[TIER_VIP]
            onResult(pro, businessOrVip)
        }
    }

    /**
     * Inicia el flujo de suscripción de Google Play para cualquiera de los 4 planes pagos canónicos
     * (`BASIC`, `PRO`, `BUSINESS`, `VIP`) usando únicamente los 4 nuevos Product IDs.
     */
    fun launchSubscriptionFlow(
        activity: Activity,
        tier: String,
        productDetails: ProductDetails? = null
    ): Boolean {
        val canonicalTier = normalizeTier(tier)
        if (!isPaidTier(canonicalTier)) {
            Log.e(TAG, "Tier inválido para iniciar compra: $tier")
            return false
        }
        val expectedProductId = getProductIdForTier(canonicalTier)
        val details = (productDetails
            ?: cachedSubscriptionDetailsByTier[canonicalTier]
            ?: cachedSubscriptionDetailsByProductId[expectedProductId])
            ?.takeIf { it.productId == expectedProductId }
        if (details == null) {
            Log.e(TAG, "No hay detalles del SKU nuevo '$expectedProductId' para iniciar compra ($tier).")
            return false
        }
        return launchPurchaseFlow(activity, details, canonicalTier)
    }

    fun launchPurchaseFlow(
        activity: Activity,
        productDetails: ProductDetails? = cachedProductDetails,
        requestedTier: String = TIER_PRO
    ): Boolean {
        val canonicalTier = normalizeTier(requestedTier)
        val expectedProductId = getProductIdForTier(canonicalTier)
        val details = (productDetails
            ?: cachedSubscriptionDetailsByTier[canonicalTier]
            ?: cachedSubscriptionDetailsByProductId[expectedProductId])
            ?.takeIf { it.productId in NEW_SUBSCRIPTION_PRODUCT_IDS }
        if (details == null) {
            Log.e(TAG, "No hay detalles del producto nuevo ($expectedProductId) para iniciar compra ($requestedTier).")
            return false
        }
        pendingPurchaseTier = canonicalTier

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
            lastFlowWasFeatured = false
            for (purchase in purchases) {
                if (isFeaturedPurchase(purchase)) {
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> redeemFeaturedAndConsume(purchase, silent = false)
                        Purchase.PurchaseState.PENDING -> emitFeaturedEvent(FeaturedPurchaseEvent.Pending)
                        else -> Unit
                    }
                } else if (isAiCreditPurchase(purchase)) {
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> redeemAndConsume(purchase, silent = false)
                        Purchase.PurchaseState.PENDING -> emitAiCreditEvent(AiCreditPurchaseEvent.Pending)
                        else -> Unit
                    }
                } else {
                    handlePurchase(purchase, isNewPurchase = true)
                }
            }
        } else if (lastFlowWasFeatured) {
            lastFlowWasFeatured = false
            when (billingResult.responseCode) {
                BillingClient.BillingResponseCode.USER_CANCELED -> emitFeaturedEvent(FeaturedPurchaseEvent.Canceled)
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> recoverPendingAiCreditPurchases()
                else -> emitFeaturedEvent(FeaturedPurchaseEvent.Failed(tr(com.gomezmart.app.R.string.c_google_play_no_pudo_completar_la)))
            }
        } else if (lastFlowWasAiCredits) {
            lastFlowWasAiCredits = false
            if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
                emitAiCreditEvent(AiCreditPurchaseEvent.Canceled)
            } else if (billingResult.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                // Pack pagado pero sin consumir: se canjea ahora.
                recoverPendingAiCreditPurchases()
            } else {
                emitAiCreditEvent(AiCreditPurchaseEvent.Failed(tr(com.gomezmart.app.R.string.c_google_play_no_pudo_completar_la)))
            }
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.d(TAG, "Compra cancelada por el usuario.")
            notifySubscriptionStatusChanged(false, "Compra cancelada")
        } else {
            Log.e(TAG, "Error en compra: ${billingResult.debugMessage}")
            notifySubscriptionStatusChanged(false, billingResult.debugMessage)
        }
    }

    private fun resolvePurchaseTier(purchase: Purchase): String {
        val matchedTiers = purchase.products
            .map { getTierForProductId(it) }
            .filter { isPaidTier(it) }
        return matchedTiers.maxByOrNull { getTierRank(it) } ?: normalizeTier(pendingPurchaseTier)
    }

    private fun handlePurchase(purchase: Purchase, isNewPurchase: Boolean = false) {
        if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED) {
            // Regalo de créditos IA del plan: forzado al activar/renovar, si no una vez al día.
            syncAiPlanCredits(appContext, purchase.purchaseToken, force = isNewPurchase)
            val tier = resolvePurchaseTier(purchase)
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
                val activePurchase = purchases
                    .filter { p ->
                        p.purchaseState == Purchase.PurchaseState.PURCHASED &&
                            p.products.any { prod -> isPaidTier(getTierForProductId(prod)) }
                    }
                    .maxByOrNull { p ->
                        p.products.maxOfOrNull { prod -> getTierRank(getTierForProductId(prod)) } ?: 0
                    }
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
                        isPaidTier(effectiveTier),
                        effectiveTier.takeIf { isPaidTier(it) }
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
            "subscription_plan" to getProductIdForTier(effectiveTier),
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
            // Destacados pagados que no se alcanzaron a activar: la compra lleva el id del intento
            // (obfuscatedProfileId), así el servidor sabe qué destacar aunque la app se haya cerrado.
            purchases
                .filter { isFeaturedPurchase(it) && it.purchaseState == Purchase.PurchaseState.PURCHASED }
                .forEach { redeemFeaturedAndConsume(it, silent = true) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Destacados pagados (INAPP consumibles; una unidad destaca un producto o una página)
    // ---------------------------------------------------------------------------------------

    private var lastFlowWasFeatured = false

    private fun isFeaturedPurchase(purchase: Purchase): Boolean =
        purchase.products.any { it in com.gomezmart.app.featured.FeaturedApi.PLAY_PRODUCT_IDS }

    /** Precio local de los 4 productos de Destacados. Mapa vacío si Play no responde o aún no existen. */
    fun queryFeaturedProducts(onResult: (Map<String, ProductDetails>) -> Unit) {
        val run = {
            val params = QueryProductDetailsParams.newBuilder()
                .setProductList(com.gomezmart.app.featured.FeaturedApi.PLAY_PRODUCT_IDS.map { id ->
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

    /**
     * Abre la compra de un Destacado. `intentId` (de prepareFeaturedPurchase) viaja como
     * obfuscatedProfileId: el servidor lo usa para saber qué destacar.
     */
    fun launchFeaturedPurchase(activity: Activity, details: ProductDetails, intentId: String): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        lastFlowWasFeatured = true
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build())
            )
            .setObfuscatedAccountId(AiCreditsApi.obfuscatedAccountId(uid))
            .setObfuscatedProfileId(intentId)
            .build()
        return billingClient.launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
    }

    /** Activa en el servidor y SOLO si responde ok (o ya estaba activado) consume la compra. */
    private fun redeemFeaturedAndConsume(purchase: Purchase, silent: Boolean) {
        val token = purchase.purchaseToken
        val productId = purchase.products.firstOrNull { it in com.gomezmart.app.featured.FeaturedApi.PLAY_PRODUCT_IDS } ?: return
        if (!redeemingTokens.add(token)) return
        creditsScope.launch {
            try {
                val reply = com.gomezmart.app.featured.FeaturedApi.redeem(token, productId)
                if (reply.ok) {
                    consume(token)
                    val already = reply.result?.optBoolean("alreadyRedeemed", false) ?: false
                    if (!silent || !already) emitFeaturedEvent(FeaturedPurchaseEvent.Activated(already))
                } else if (!silent) {
                    emitFeaturedEvent(FeaturedPurchaseEvent.Failed(reply.message, reply.code))
                }
            } finally {
                redeemingTokens.remove(token)
            }
        }
    }

    fun destroy() {
        if (billingClient.isReady) {
            billingClient.endConnection()
        }
    }
}

/** Eventos de la compra de un Destacado con Google Play. */
sealed class FeaturedPurchaseEvent {
    data class Activated(val alreadyRedeemed: Boolean) : FeaturedPurchaseEvent()
    object Pending : FeaturedPurchaseEvent()
    object Canceled : FeaturedPurchaseEvent()
    data class Failed(val message: String, val code: String = "") : FeaturedPurchaseEvent()
}

/** Eventos del canje de créditos IA para la tienda de créditos y el Estudio IA. */
sealed class AiCreditPurchaseEvent {
    data class Credited(val credits: Int, val alreadyRedeemed: Boolean) : AiCreditPurchaseEvent()
    object Pending : AiCreditPurchaseEvent()
    object Canceled : AiCreditPurchaseEvent()
    data class Failed(val message: String, val code: String = "") : AiCreditPurchaseEvent()
}
