package com.gomezmart.app.util

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query

/**
 * Saldo de créditos IA (`ai_wallets/{uid}`) e historial (`ai_ledger`, últimos 20).
 * Solo lectura: el servidor es el único que escribe créditos.
 */
object AiCreditsManager {

    const val STUDIO_COST = 3
    const val PACK_BONUS_BASIC_PERCENT = 5
    const val PACK_BONUS_PRO_15_PERCENT = 10
    const val PACK_BONUS_VIP_30_PERCENT = 20
    const val PACK_BONUS_VIP_PERCENT = 25
    private const val PREFS = "AppPrefs"
    private const val KEY_PLAN = "ai_credits_plan_cache"
    private const val KEY_PURCHASED = "ai_credits_purchased_cache"
    private const val KEY_UID = "ai_credits_uid_cache"
    private const val KEY_REWARD = "ai_credits_reward_cache"

    /**
     * Billetera. `rewardCredits` son los ganados viendo anuncios; `adProgress` los anuncios ya
     * vistos hacia el próximo crédito (de `adViewsPerCredit`, 0 = aún sin dato del servidor).
     */
    data class Wallet(
        val planCredits: Int,
        val purchasedCredits: Int,
        val rewardCredits: Int = 0,
        val adProgress: Int = 0,
        val adViewsPerCredit: Int = 0,
        val adViewsDay: String = "",
        val adViewsToday: Int = 0,
        val adDailyCap: Int = 0,
        /** Prueba gratuita del Estudio IA: null = aún no se sabe (caché local), true/false del servidor. */
        val freeTrialClaimed: Boolean? = null
    ) {
        val total: Int get() = planCredits + rewardCredits + purchasedCredits

        /** Anuncios vistos hoy (día UTC, igual que el servidor). */
        fun adViewsTodayAt(nowMs: Long): Int = if (adViewsDay == utcDay(nowMs)) adViewsToday else 0
        val canGenerate: Boolean get() = total >= STUDIO_COST
        /** "30 créditos = 10 productos": cada producto usa hasta 3 créditos. */
        val productsEquivalent: Int get() = (total.coerceAtLeast(0)) / STUDIO_COST
    }

    /** Desglose de un pack de recarga con el bono del plan activo (+10% Pro, +20% Empresarial). */
    data class PackOffer(
        val baseCredits: Int,
        val bonusPercent: Int,
        val bonusCredits: Int,
        val totalCredits: Int
    ) {
        val productsEquivalent: Int get() = (totalCredits.coerceAtLeast(0)) / STUDIO_COST
    }

    /** Opción A (2026-12-09): las recargas no tienen bono por plan (igual que functions/aiCredits.js). */
    @Suppress("UNUSED_PARAMETER")
    fun packBonusPercentForTier(tier: String): Int = 0

    fun packCreditsForTier(baseCredits: Int, tier: String): PackOffer {
        val base = baseCredits.coerceAtLeast(0)
        val pct = packBonusPercentForTier(tier)
        val bonus = (base * pct) / 100
        return PackOffer(
            baseCredits = base,
            bonusPercent = pct,
            bonusCredits = bonus,
            totalCredits = base + bonus
        )
    }

    /** Resumen previo a generar en el Estudio IA: cuántas fotos, costo y saldo que quedará. */
    data class StudioSpendPreview(
        val photos: Int,
        val cost: Int,
        val total: Int,
        val planCredits: Int,
        val purchasedCredits: Int,
        val enough: Boolean,
        /** Saldo después de cobrar el costo completo (si todas las fotos salen bien). */
        val remainingTotal: Int,
        val remainingPlan: Int,
        val remainingPurchased: Int
    )

    /**
     * Calcula el aviso de confirmación. Igual que el servidor: primero se gastan los créditos del
     * plan y luego los comprados. Si no alcanza, el saldo restante es el mismo de ahora.
     */
    fun previewStudioSpend(wallet: Wallet, cost: Int = STUDIO_COST, photos: Int = STUDIO_COST): StudioSpendPreview {
        val enough = wallet.total >= cost && cost >= 0
        val fromPlan = if (enough) minOf(wallet.planCredits, cost) else 0
        val fromPurchased = if (enough) cost - fromPlan else 0
        return StudioSpendPreview(
            photos = photos,
            cost = cost,
            total = wallet.total,
            planCredits = wallet.planCredits,
            purchasedCredits = wallet.purchasedCredits,
            enough = enough,
            remainingTotal = wallet.total - fromPlan - fromPurchased,
            remainingPlan = wallet.planCredits - fromPlan,
            remainingPurchased = wallet.purchasedCredits - fromPurchased
        )
    }

    data class LedgerEntry(
        val id: String,
        val type: String,
        val amount: Int,
        val planDelta: Int,
        val purchasedDelta: Int,
        val balanceAfter: Int,
        val createdAt: Long,
        val productId: String?,
        val rewardDelta: Int = 0
    ) {
        val delta: Int get() = planDelta + purchasedDelta + rewardDelta
    }

    /** Configuración pública de créditos por anuncios (`app_config/ai_ad_rewards`). */
    data class AdRewardConfig(val enabled: Boolean, val viewsPerCredit: Int, val dailyViewCap: Int)

    /**
     * Igual que normalizeConfig de functions/adRewards.js: anuncios por crédito = costo de la foto
     * con margen ÷ lo que paga cada anuncio (eCPM/1000), salvo que se fije `viewsPerCredit`.
     */
    fun parseAdRewardConfig(data: Map<String, Any?>?): AdRewardConfig {
        fun num(key: String, def: Double, min: Double, max: Double): Double {
            val v = (data?.get(key) as? Number)?.toDouble() ?: return def
            return if (v.isFinite()) v.coerceIn(min, max) else def
        }
        val enabled = data?.get("enabled")?.let { it == true } ?: true
        val fixed = num("viewsPerCredit", 0.0, 0.0, 100.0).toInt()
        val views = if (fixed > 0) {
            fixed.coerceAtLeast(2)
        } else {
            val ecpm = num("ecpmUsd", 3.0, 0.1, 100.0)
            val margin = num("marginPercent", 20.0, 0.0, 500.0)
            val cost = num("costPerPhotoUsd", 0.0336, 0.001, 1.0)
            kotlin.math.ceil(cost * (1 + margin / 100) / (ecpm / 1000) - 1e-9).toInt().coerceAtLeast(2)
        }
        val cap = num("dailyViewCap", 45.0, 1.0, 300.0).toInt()
        return AdRewardConfig(enabled, views, cap)
    }

    /** Día UTC "yyyy-MM-dd" (el tope diario de anuncios del servidor se cuenta en UTC). */
    fun utcDay(ms: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date(ms))
    }

    private fun toInt(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> value.toIntOrNull() ?: 0
        else -> 0
    }

    private fun toLong(value: Any?): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: 0L
        is com.google.firebase.Timestamp -> value.toDate().time
        else -> 0L
    }

    /** Parseo tolerante del documento de billetera (null o vacío = sin créditos). */
    fun parseWallet(data: Map<String, Any?>?): Wallet =
        Wallet(
            planCredits = toInt(data?.get("planCredits")).coerceAtLeast(0),
            purchasedCredits = toInt(data?.get("purchasedCredits")),
            rewardCredits = toInt(data?.get("rewardCredits")).coerceAtLeast(0),
            adProgress = toInt(data?.get("adProgress")).coerceAtLeast(0),
            adViewsPerCredit = toInt(data?.get("adViewsPerCredit")).coerceAtLeast(0),
            adViewsDay = data?.get("adViewsDay") as? String ?: "",
            adViewsToday = toInt(data?.get("adViewsToday")).coerceAtLeast(0),
            adDailyCap = toInt(data?.get("adDailyCap")).coerceAtLeast(0),
            freeTrialClaimed = data?.get("freeTrialClaimed") == true
        )

    fun parseLedgerEntry(id: String, data: Map<String, Any?>?): LedgerEntry? {
        if (data == null) return null
        val type = data["type"] as? String ?: return null
        return LedgerEntry(
            id = id,
            type = type,
            amount = toInt(data["amount"]),
            planDelta = toInt(data["planDelta"]),
            purchasedDelta = toInt(data["purchasedDelta"]),
            balanceAfter = toInt(data["balanceAfter"]),
            createdAt = toLong(data["createdAt"]),
            productId = data["productId"] as? String,
            rewardDelta = toInt(data["rewardDelta"])
        )
    }

    fun ledgerLabel(type: String): String = when (type) {
        "WELCOME_GRANT" -> tr(com.gomezmart.app.R.string.c_regalo_de_bienvenida_del_plan)
        "MONTHLY_PLAN_GRANT" -> tr(com.gomezmart.app.R.string.c_regalo_mensual_del_plan)
        "PACK_PURCHASE" -> tr(com.gomezmart.app.R.string.c_compra_de_creditos)
        "PACK_VOIDED" -> "↩️ Compra reembolsada"
        "STUDIO_SPEND" -> "📸 Estudio IA"
        "STUDIO_REFUND" -> tr(com.gomezmart.app.R.string.c_devolucion_por_fotos_no_logradas)
        "AD_REWARD" -> tr(com.gomezmart.app.R.string.c_credito_por_ver_anuncios)
        "FREE_TRIAL" -> tr(com.gomezmart.app.R.string.c_prueba_gratis_del_estudio_ia)
        "ADMIN_ADJUST" -> tr(com.gomezmart.app.R.string.c_ajuste_de_soporte)
        "FEATURED" -> tr(com.gomezmart.app.R.string.c_destacado_en_el_mercado)
        "FEATURED_REFUND" -> tr(com.gomezmart.app.R.string.c_devolucion_de_un_destacado)
        "NEXI_SPEND" -> tr(com.gomezmart.app.R.string.c_tarea_de_nexi)
        else -> "Movimiento"
    }

    /** Último saldo conocido (para pintar al instante antes de que llegue Firestore). */
    fun cachedWallet(context: Context): Wallet? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_UID, null) != uid) return null
        return Wallet(prefs.getInt(KEY_PLAN, 0), prefs.getInt(KEY_PURCHASED, 0), prefs.getInt(KEY_REWARD, 0))
    }

    private fun cache(context: Context, uid: String, wallet: Wallet) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_UID, uid)
            .putInt(KEY_PLAN, wallet.planCredits)
            .putInt(KEY_PURCHASED, wallet.purchasedCredits)
            .putInt(KEY_REWARD, wallet.rewardCredits)
            .apply()
    }

    /** Escucha la billetera mientras `owner` esté vivo. Devuelve false si no hay sesión. */
    fun observeWallet(context: Context, owner: LifecycleOwner, onChange: (Wallet) -> Unit): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        val appContext = context.applicationContext
        cachedWallet(appContext)?.let(onChange)
        var registration: ListenerRegistration? = FirebaseFirestore.getInstance()
            .collection("ai_wallets").document(uid)
            .addSnapshotListener { snap, error ->
                if (error != null) return@addSnapshotListener
                val wallet = parseWallet(snap?.data)
                cache(appContext, uid, wallet)
                onChange(wallet)
            }
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                registration?.remove()
                registration = null
            }
        })
        return true
    }

    /**
     * Escucha sin ciclo de vida (p. ej. dentro de un BottomSheetDialog); quitar con remove().
     * Con `includeCached = false` solo avisa con datos llegados de Firestore (saldo real).
     */
    fun listenWallet(context: Context, includeCached: Boolean = true, onChange: (Wallet) -> Unit): ListenerRegistration? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        val appContext = context.applicationContext
        if (includeCached) cachedWallet(appContext)?.let(onChange)
        return FirebaseFirestore.getInstance()
            .collection("ai_wallets").document(uid)
            .addSnapshotListener { snap, error ->
                if (error != null) return@addSnapshotListener
                val wallet = parseWallet(snap?.data)
                cache(appContext, uid, wallet)
                onChange(wallet)
            }
    }

    fun loadRecentLedger(onResult: (List<LedgerEntry>) -> Unit) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return onResult(emptyList())
        FirebaseFirestore.getInstance().collection("ai_ledger")
            .whereEqualTo("uid", uid)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(20)
            .get()
            .addOnSuccessListener { qs ->
                onResult(qs.documents.mapNotNull { parseLedgerEntry(it.id, it.data) })
            }
            .addOnFailureListener { onResult(emptyList()) }
    }
}
