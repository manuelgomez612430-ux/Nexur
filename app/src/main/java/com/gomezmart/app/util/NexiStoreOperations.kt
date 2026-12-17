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
        if (name.length < 2) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_a_quien_le_fias))
        val db = AppDatabase.getDatabase(context)
        val product = db.productDao().getProductById(productId)
            ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_producto))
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
            description = tr(com.gomezmart.app.R.string.c_cliente_fiado_por_nexi, debtor.nombre, quantity, product.nombre),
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
                    tr(com.gomezmart.app.R.string.c_fiado_anulado_la_venta_se_anulo, debtor.nombre, CurrencyManager.format(before?.deudaTotal ?: 0.0, context))
                }
            }
        )
    }

    /** Resumen de la caja abierta (null si no hay caja abierta). Mismo cálculo que la pantalla Caja. */
    suspend fun openCashSummary(context: Context): Pair<com.gomezmart.app.data.CashSessionEntity, com.gomezmart.app.cash.CashRegisterMath.Summary>? =
        withContext(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(context)
            val session = db.cashDao().getOpenSession()?.takeIf { !it.isDeleted } ?: return@withContext null
            session to com.gomezmart.app.cash.CashRegisterMath.summarize(session, db.saleDao().allSales, db.expenseDao().getAllExpenses())
        }

    /** Cierra la caja con el efectivo contado. Deshacer la vuelve a abrir tal como estaba. */
    suspend fun closeCash(context: Context, counted: Double, note: String): NexiBusinessOperations.OperationResult =
        withContext(Dispatchers.IO) {
            if (counted < 0.0) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_el_efectivo_contado_no_puede_ser))
            val db = AppDatabase.getDatabase(context)
            val dao = db.cashDao()
            val fresh = dao.getOpenSession()?.takeIf { !it.isDeleted }
                ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_hay_una_caja_abierta))
            val now = System.currentTimeMillis()
            val summary = com.gomezmart.app.cash.CashRegisterMath.summarize(fresh, db.saleDao().allSales, db.expenseDao().getAllExpenses(), now = now)
            val who = runCatching {
                com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.let { u ->
                    u.displayName?.trim()?.takeIf { it.isNotEmpty() }?.split(" ")?.firstOrNull() ?: u.email?.substringBefore("@")
                }
            }.getOrNull().orEmpty().take(40)
            val closed = com.gomezmart.app.cash.CashRegisterMath.closeSession(fresh, summary, counted, emptyMap(), note, null, who, now)
            dao.update(closed)
            val sm = SyncManager(context)
            sm.syncCashSessionToCloud(closed)
            sm.scheduleOfflineSync()
            val diff = counted - summary.expectedCash
            val result = when (com.gomezmart.app.cash.CashRegisterMath.balanceOf(diff)) {
                com.gomezmart.app.cash.CashRegisterMath.Balance.EXACT -> "cuadrada al céntimo 🎉"
                com.gomezmart.app.cash.CashRegisterMath.Balance.OVER -> "sobran **${CurrencyManager.format(diff, context)}**"
                com.gomezmart.app.cash.CashRegisterMath.Balance.SHORT -> "faltan **${CurrencyManager.format(-diff, context)}**"
            }
            NexiBusinessOperations.OperationResult(
                success = true,
                message = "🔒 **Caja cerrada:** $result. Ventas **${CurrencyManager.format(summary.totalSales, context)}** " +
                    "(efectivo ${CurrencyManager.format(summary.cashSales, context)}, digital ${CurrencyManager.format(summary.digitalSales, context)}, " +
                    "tarjeta ${CurrencyManager.format(summary.cardSales, context)}) en ${summary.ticketCount} tickets; gastos " +
                    tr(com.gomezmart.app.R.string.c_esperado_en_efectivo_contado, CurrencyManager.format(summary.expenses, context), CurrencyManager.format(summary.expectedCash, context), CurrencyManager.format(counted, context)),
                undoAction = {
                    withContext(Dispatchers.IO) {
                        val reopened = fresh.copy(updatedAt = System.currentTimeMillis(), isSynced = false)
                        dao.update(reopened)
                        sm.syncCashSessionToCloud(reopened)
                        tr(com.gomezmart.app.R.string.c_la_caja_volvio_a_quedar_abierta)
                    }
                }
            )
        }

    /** Líneas de un ticket codificadas como "productId|cantidad;productId|cantidad". */
    fun encodeItems(items: List<Pair<String, Int>>): String = items.joinToString(";") { "${it.first}|${it.second}" }

    fun decodeItems(raw: String?): List<Pair<String, Int>> = raw.orEmpty().split(';').mapNotNull { part ->
        val bits = part.split('|')
        val id = bits.getOrNull(0)?.trim().orEmpty()
        val qty = bits.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        if (id.isBlank() || qty <= 0) null else id to qty
    }

    /**
     * Varios productos en un solo ticket (mismo transactionId, como el punto de venta): todo o nada,
     * stock descontado en la base. Deshacer anula el ticket completo y devuelve el stock.
     */
    suspend fun multiSale(
        context: Context,
        items: List<Pair<String, Int>>,
        paymentMethod: String
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_hay_productos_en_el_ticket))
        val db = AppDatabase.getDatabase(context)
        val productDao = db.productDao()
        val saleDao = db.saleDao()
        val merged = items.groupBy { it.first }.map { (id, rows) -> id to rows.sumOf { it.second } }
        val products = merged.map { (id, qty) ->
            val p = productDao.getProductById(id)?.takeIf { !it.isDeleted }
                ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_uno_de_los_productos_ya_no))
            if (p.stock < qty) {
                return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_solo_quedan_de_pediste, p.stock, p.nombre, qty))
            }
            p to qty
        }
        val txId = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val method = paymentMethod.ifBlank { "EFECTIVO" }.uppercase()
        val sales = products.map { (p, qty) ->
            com.gomezmart.app.data.SaleEntity(
                transactionId = txId, productId = p.id, nombreProducto = p.nombre, categoria = p.categoria,
                cantidad = qty, precioVenta = p.precioVenta, costoUnitario = p.precioCosto,
                total = DebtMath.roundMoney(p.precioVenta * qty), paymentMethod = method,
                timestamp = now, isSynced = false
            )
        }
        db.runInTransaction {
            sales.forEach { s ->
                saleDao.insert(s)
                productDao.adjustStock(s.productId, -s.cantidad)
            }
        }
        val sm = SyncManager(context)
        sales.forEach { sm.syncSaleToCloud(it) }
        products.forEach { (p, _) -> productDao.getProductById(p.id)?.let { sm.syncProductToCloud(it) } }
        val total = sales.sumOf { it.total }
        val log = MovementLogEntity(
            type = "SALE", title = "Venta Realizada",
            description = tr(com.gomezmart.app.R.string.c_productos_por_nexi, sales.size),
            value = "+ ${CurrencyManager.format(total, context)}",
            colorHex = "#059669", iconRes = android.R.drawable.ic_menu_add
        )
        db.movementLogDao().insert(log)
        sm.syncLogToCloud(log)
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "🛒 **Ticket registrado ($method):** " +
                sales.joinToString(", ") { "${it.cantidad} × ${it.nombreProducto}" } +
                ". Total **${CurrencyManager.format(total, context)}**.",
            undoAction = {
                withContext(Dispatchers.IO) {
                    val voided = sales.map { it.copy(isDeleted = true, isSynced = false) }
                    db.runInTransaction {
                        voided.forEach { v ->
                            saleDao.update(v)
                            productDao.adjustStock(v.productId, v.cantidad)
                        }
                    }
                    voided.forEach { sm.syncSaleToCloud(it) }
                    products.forEach { (p, _) -> productDao.getProductById(p.id)?.let { sm.syncProductToCloud(it) } }
                    tr(com.gomezmart.app.R.string.c_ticket_anulado_y_stock_devuelto)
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
            ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_producto))
        if (name.trim().length < 2) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_el_nombre_es_muy_corto))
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
        if (changes.isEmpty()) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_hay_cambios_que_guardar_en, before.nombre))
        dao.update(updated)
        val log = MovementLogEntity(
            type = "PRODUCT_UPDATED",
            title = "Producto Modificado",
            description = tr(com.gomezmart.app.R.string.c_en_se_cambio_por_nexi, updated.nombre, changes.joinToString(", ")),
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
                    tr(com.gomezmart.app.R.string.c_quedo_como_estaba, before.nombre)
                }
            }
        )
    }

    /** Líneas de la última venta (mismo ticket) de los últimos 30 días, o vacío si no hay ventas. */
    suspend fun lastTransaction(context: Context): List<com.gomezmart.app.data.SaleEntity> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val sales = AppDatabase.getDatabase(context).saleDao()
            .getSalesInRange(now - 30L * 24 * 60 * 60 * 1000, now)
            .filter { !it.isDeleted }
        val last = sales.maxByOrNull { it.timestamp } ?: return@withContext emptyList()
        val key = last.transactionId.ifBlank { last.id }
        sales.filter { it.transactionId.ifBlank { it.id } == key }
    }

    /** Genera el PDF del comprobante y devuelve el intent para compartirlo (WhatsApp, correo…). */
    suspend fun receiptShareIntent(context: Context, items: List<com.gomezmart.app.data.SaleEntity>): android.content.Intent? = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext null
        val pdf = ComprobantePdfGenerator(context).generateComprobantePdf(items) ?: return@withContext null
        if (!pdf.exists()) return@withContext null
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.provider", pdf)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        android.content.Intent.createChooser(send, tr(com.gomezmart.app.R.string.c_enviar_comprobante_pdf))
    }
}
