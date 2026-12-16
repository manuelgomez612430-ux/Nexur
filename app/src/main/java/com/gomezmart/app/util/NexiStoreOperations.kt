package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.DebtDetailEntity
import com.gomezmart.app.data.DebtorEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.debts.DebtMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Trabajo de Tienda que Nexi hace solo: venta al fiado y editar un producto. */
object NexiStoreOperations {

    const val METHOD_CREDIT = "FIADO"

    /**
     * Venta al fiado: registra la venta (método FIADO, no entra a la caja como efectivo) y suma el
     * total a la deuda del cliente en Deudores (lo crea si no existe). Deshacer revierte las dos cosas.
     */
    suspend fun creditSale(
        context: Context,
        productId: String,
        quantity: Int,
        clientName: String
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val name = clientName.trim().replace(Regex("\\s+"), " ")
        if (name.length < 2) return@withContext NexiBusinessOperations.OperationResult(false, "Dime a quién le fías.")
        val db = AppDatabase.getDatabase(context)
        val product = db.productDao().getProductById(productId)
            ?: return@withContext NexiBusinessOperations.OperationResult(false, "No encontré ese producto.")
        val sale = NexiBusinessOperations.performQuickSale(context, productId, quantity, METHOD_CREDIT)
        if (!sale.success) return@withContext sale

        val amount = DebtMath.roundMoney(product.precioVenta * quantity)
        val dao = db.debtorDao()
        val now = System.currentTimeMillis()
        val existing = dao.getAllDebtors().firstOrNull {
            !it.isDeleted && NexiNameMatcher.normalize(it.nombre) == NexiNameMatcher.normalize(name)
        }
        val before = existing
        val debtor = existing?.copy(
            deudaTotal = DebtMath.roundMoney(existing.deudaTotal + amount),
            ultimaActualizacion = now,
            isSynced = false
        ) ?: DebtorEntity(
            nombre = name.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } },
            deudaTotal = amount,
            ultimaActualizacion = now,
            isSynced = false
        )
        if (existing == null) dao.insertDebtor(debtor) else dao.updateDebtor(debtor)
        val detail = DebtDetailEntity(
            debtorId = debtor.id,
            concepto = "${DebtMath.CONCEPT_CHARGE}: $quantity × ${product.nombre}",
            monto = amount,
            fecha = now,
            isSynced = false
        )
        dao.insertDebtDetail(detail)
        val log = MovementLogEntity(
            type = if (existing == null) "DEBTOR_ADDED" else "DEBTOR_DEBT_INCREASE",
            title = if (existing == null) "Nuevo Deudor" else "Deuda Aumentada",
            description = "Cliente: ${debtor.nombre} · Fiado: $quantity × ${product.nombre} (por Nexi)",
            value = "- " + CurrencyManager.format(amount, context),
            colorHex = "#F43F5E",
            iconRes = android.R.drawable.ic_input_add
        )
        db.movementLogDao().insert(log)
        val sm = SyncManager(context)
        sm.syncDebtorToCloud(debtor)
        sm.syncLogToCloud(log)
        sm.scheduleOfflineSync()

        NexiBusinessOperations.OperationResult(
            success = true,
            message = "📝 **Fiado registrado:** $quantity × **${product.nombre}** = **${CurrencyManager.format(amount, context)}** a **${debtor.nombre}**. " +
                "Ahora debe **${CurrencyManager.format(debtor.deudaTotal, context)}**.",
            phone = debtor.telefono,
            undoAction = {
                withContext(Dispatchers.IO) {
                    sale.undoAction?.invoke()
                    dao.updateDebtDetail(detail.copy(isDeleted = true, isSynced = false))
                    val restored = before?.copy(ultimaActualizacion = System.currentTimeMillis(), isSynced = false)
                        ?: debtor.copy(deudaTotal = 0.0, isDeleted = true, isSynced = false)
                    dao.updateDebtor(restored)
                    sm.syncDebtorToCloud(restored)
                    sm.scheduleOfflineSync()
                    "↩️ Fiado anulado: la venta se anuló y **${debtor.nombre}** vuelve a deber **${CurrencyManager.format(before?.deudaTotal ?: 0.0, context)}**."
                }
            }
        )
    }

    /** Cambia nombre, precio, costo, stock o categoría de un producto (Deshacer lo deja como estaba). */
    suspend fun updateProduct(
        context: Context,
        productId: String,
        name: String,
        price: Double,
        cost: Double,
        stock: Int,
        category: String
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.productDao()
        val before = dao.getProductById(productId)?.takeIf { !it.isDeleted }
            ?: return@withContext NexiBusinessOperations.OperationResult(false, "No encontré ese producto.")
        if (name.trim().length < 2) return@withContext NexiBusinessOperations.OperationResult(false, "El nombre es muy corto.")
        if (price <= 0.0) return@withContext NexiBusinessOperations.OperationResult(false, "El precio debe ser mayor a 0.")
        val updated = before.copy(
            nombre = name.trim(),
            precioVenta = price,
            precioCosto = cost.coerceAtLeast(0.0),
            stock = stock.coerceAtLeast(0),
            categoria = category.trim().ifBlank { before.categoria },
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        val changes = buildList {
            if (updated.nombre != before.nombre) add("nombre: ${before.nombre} → ${updated.nombre}")
            if (updated.precioVenta != before.precioVenta) add("precio: ${CurrencyManager.format(before.precioVenta, context)} → ${CurrencyManager.format(updated.precioVenta, context)}")
            if (updated.precioCosto != before.precioCosto) add("costo: ${CurrencyManager.format(before.precioCosto, context)} → ${CurrencyManager.format(updated.precioCosto, context)}")
            if (updated.stock != before.stock) add("stock: ${before.stock} → ${updated.stock}")
            if (updated.categoria != before.categoria) add("categoría: ${before.categoria} → ${updated.categoria}")
        }
        if (changes.isEmpty()) return@withContext NexiBusinessOperations.OperationResult(false, "No hay cambios que guardar en **${before.nombre}**.")
        dao.update(updated)
        val log = MovementLogEntity(
            type = "PRODUCT_UPDATED",
            title = "Producto Modificado",
            description = "En ${updated.nombre} se cambió (por Nexi): ${changes.joinToString(", ")}",
            value = "Stock act: ${updated.stock}",
            colorHex = "#8E44AD",
            iconRes = android.R.drawable.ic_menu_edit
        )
        db.movementLogDao().insert(log)
        val sm = SyncManager(context)
        sm.syncLogToCloud(log)
        sm.syncProductToCloud(updated)
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "✏️ **${updated.nombre}** actualizado: " + changes.joinToString("; ") + ".",
            undoAction = {
                withContext(Dispatchers.IO) {
                    val reverted = before.copy(timestamp = System.currentTimeMillis(), isSynced = false)
                    dao.update(reverted)
                    sm.syncProductToCloud(reverted)
                    "↩️ **${before.nombre}** quedó como estaba."
                }
            }
        )
    }
}
