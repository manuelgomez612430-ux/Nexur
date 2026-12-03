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
    const val PACK_BONUS_PRO_15_PERCENT = 10
    const val PACK_BONUS_VIP_30_PERCENT = 20
    private const val PREFS = "AppPrefs"
    private const val KEY_PLAN = "ai_credits_plan_cache"
    private const val KEY_PURCHASED = "ai_credits_purchased_cache"
    private const val KEY_UID = "ai_credits_uid_cache"

    data class Wallet(val planCredits: Int, val purchasedCredits: Int) {
        val total: Int get() = planCredits + purchasedCredits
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

    fun packBonusPercentForTier(tier: String): Int = when (tier.trim().uppercase()) {
        BillingManager.TIER_VIP_30 -> PACK_BONUS_VIP_30_PERCENT
        BillingManager.TIER_PRO_15 -> PACK_BONUS_PRO_15_PERCENT
        else -> 0
    }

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
        val productId: String?
    ) {
        val delta: Int get() = planDelta + purchasedDelta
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
            purchasedCredits = toInt(data?.get("purchasedCredits"))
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
            productId = data["productId"] as? String
        )
    }

    fun ledgerLabel(type: String): String = when (type) {
        "WELCOME_GRANT" -> "🎁 Regalo de bienvenida del plan"
        "MONTHLY_PLAN_GRANT" -> "🎁 Regalo mensual del plan"
        "PACK_PURCHASE" -> "🛒 Compra de créditos"
        "PACK_VOIDED" -> "↩️ Compra reembolsada"
        "STUDIO_SPEND" -> "📸 Estudio IA"
        "STUDIO_REFUND" -> "↩️ Devolución por fotos no logradas"
        else -> "Movimiento"
    }

    /** Último saldo conocido (para pintar al instante antes de que llegue Firestore). */
    fun cachedWallet(context: Context): Wallet? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_UID, null) != uid) return null
        return Wallet(prefs.getInt(KEY_PLAN, 0), prefs.getInt(KEY_PURCHASED, 0))
    }

    private fun cache(context: Context, uid: String, wallet: Wallet) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_UID, uid)
            .putInt(KEY_PLAN, wallet.planCredits)
            .putInt(KEY_PURCHASED, wallet.purchasedCredits)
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
