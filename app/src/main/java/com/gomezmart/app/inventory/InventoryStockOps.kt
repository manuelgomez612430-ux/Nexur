package com.gomezmart.app.inventory

import android.content.Context
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.util.BillingManager

/**
 * Cambios de stock desde el Inventario: guardan el producto, lo marcan para sincronizar y,
 * cuando hay motivo, dejan un movimiento STOCK_ADJUST ligado al producto (referenceId).
 * Llamar fuera del hilo principal.
 */
object InventoryStockOps {

    const val TYPE_STOCK_ADJUST = "STOCK_ADJUST"
    const val REASON_ARRIVED = "Llegó mercadería"
    const val REASON_LOSS = "Merma / dañado"
    const val REASON_COUNT = "Corrección de conteo"
    const val REASON_QUICK = "Ajuste rápido"

    private const val PREFS = "InventoryPrefs"
    private const val KEY_THRESHOLD = "low_stock_threshold"

    fun lowThreshold(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_THRESHOLD, InventoryInsights.DEFAULT_LOW_THRESHOLD)

    fun setLowThreshold(ctx: Context, value: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_THRESHOLD, value.coerceIn(0, 9999)).apply()
    }

    fun isPaid(ctx: Context): Boolean =
        BillingManager.isPaidTier(BillingManager.getActiveTier(ctx)) || BillingManager.hasActiveCourtesyPlan(ctx)

    /**
     * Suma [delta] al stock (sin bajar de 0). Con [reason] registra el movimiento.
     * Devuelve el cambio real aplicado.
     */
    suspend fun adjust(ctx: Context, product: ProductEntity, delta: Int, reason: String?, sync: Boolean = true): Int {
        val db = AppDatabase.getDatabase(ctx.applicationContext)
        val before = product.stock
        product.stock = (product.stock + delta).coerceAtLeast(0)
        val applied = product.stock - before
        if (applied == 0) return 0
        product.isSynced = false
        db.productDao().update(product)
        val sm = SyncManager(ctx.applicationContext)
        sm.syncProductToCloud(product)
        if (reason != null) {
            val log = MovementLogEntity(
                type = TYPE_STOCK_ADJUST,
                title = reason,
                description = "${product.nombre}: $before → ${product.stock}",
                value = if (applied > 0) "+$applied" else "−${-applied}",
                colorHex = if (applied > 0) "#047857" else "#B91C1C",
                iconRes = android.R.drawable.ic_menu_edit,
                referenceId = product.id
            )
            db.movementLogDao().insert(log)
            sm.syncLogToCloud(log)
        }
        if (sync) sm.scheduleOfflineSync()
        return applied
    }

    /** Lleva el stock a [target] (conteo físico). */
    suspend fun setTo(ctx: Context, product: ProductEntity, target: Int, reason: String): Int =
        adjust(ctx, product, target.coerceAtLeast(0) - product.stock, reason, sync = false)

    /** "+24" / "−3" de un movimiento → número con signo (0 si no se entiende). */
    fun parseSignedValue(value: String): Int =
        value.trim().replace("−", "-").replace("+", "").toIntOrNull() ?: 0
}
