package com.gomezmart.app.pos

import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import java.util.UUID
import kotlin.math.roundToLong
import com.gomezmart.app.util.tr

data class PosCartItem(
    val lineId: String,
    val product: ProductEntity?,
    val productId: String,
    val nombre: String,
    val categoria: String,
    val precioVenta: Double,
    val costoUnitario: Double,
    val cantidad: Int,
    val localPhotoPath: String? = null
) {
    val subtotal: Double
        get() = ((cantidad * precioVenta) * 100.0).roundToLong() / 100.0
}

data class PosCartMutation(
    val item: PosCartItem,
    val exceedsStock: Boolean,
    val availableStock: Int
)

/**
 * Motor puro del carrito POS.
 * - Maneja ítems de inventario y ventas manuales sin inventario.
 * - Corrige el cálculo de costo unitario: usa `product.precioCosto.coerceAtLeast(0.0)` directamente.
 */
class PosCartEngine {

    private val lines = mutableListOf<PosCartItem>()

    fun items(): List<PosCartItem> = lines.toList()

    fun isEmpty(): Boolean = lines.isEmpty()

    fun totalAmount(): Double {
        val raw = lines.sumOf { it.subtotal }
        return (raw * 100.0).roundToLong() / 100.0
    }

    fun totalUnits(): Int = lines.sumOf { it.cantidad }

    fun quantityForProduct(productId: String): Int {
        if (productId.isBlank()) return 0
        return lines.firstOrNull { it.productId == productId }?.cantidad ?: 0
    }

    fun quantityByProductId(): Map<String, Int> {
        val map = HashMap<String, Int>(lines.size)
        for (line in lines) {
            if (line.productId.isNotBlank()) {
                map[line.productId] = line.cantidad
            }
        }
        return map
    }

    fun addProduct(product: ProductEntity): PosCartMutation {
        val existingIdx = lines.indexOfFirst { it.productId == product.id }
        val unitCost = product.precioCosto.coerceAtLeast(0.0)
        val unitPrice = product.precioVenta.coerceAtLeast(0.0)

        val updated = if (existingIdx != -1) {
            val current = lines[existingIdx]
            val next = current.copy(
                product = product,
                nombre = product.nombre,
                categoria = product.categoria,
                precioVenta = unitPrice,
                costoUnitario = unitCost,
                cantidad = current.cantidad + 1
            )
            lines[existingIdx] = next
            next
        } else {
            val created = PosCartItem(
                lineId = UUID.randomUUID().toString(),
                product = product,
                productId = product.id,
                nombre = product.nombre,
                categoria = product.categoria,
                precioVenta = unitPrice,
                costoUnitario = unitCost,
                cantidad = 1
            )
            lines.add(0, created)
            created
        }

        return PosCartMutation(
            item = updated,
            exceedsStock = updated.cantidad > product.stock,
            availableStock = product.stock
        )
    }

    fun addManualItem(
        nombre: String,
        precioVenta: Double,
        cantidad: Int = 1,
        categoria: String = "Varios",
        localPhotoPath: String? = null
    ): PosCartItem? {
        val cleanName = nombre.trim().ifEmpty { tr(com.gomezmart.app.R.string.c_venta_rapida_3) }
        val safeQty = cantidad.coerceAtLeast(1)
        if (precioVenta <= 0.0 || precioVenta.isNaN() || precioVenta.isInfinite()) {
            return null
        }
        val created = PosCartItem(
            lineId = UUID.randomUUID().toString(),
            product = null,
            productId = "",
            nombre = cleanName,
            categoria = categoria.ifBlank { "Varios" },
            precioVenta = precioVenta,
            costoUnitario = 0.0,
            cantidad = safeQty,
            localPhotoPath = localPhotoPath?.takeIf { it.isNotBlank() }
        )
        lines.add(0, created)
        return created
    }

    fun decrementProduct(productId: String): Boolean {
        val idx = lines.indexOfFirst { it.productId == productId }
        if (idx == -1) return false
        return decrementAt(idx)
    }

    fun incrementLine(lineId: String): PosCartMutation? {
        val idx = lines.indexOfFirst { it.lineId == lineId }
        if (idx == -1) return null
        val current = lines[idx]
        val next = current.copy(cantidad = current.cantidad + 1)
        lines[idx] = next
        val stock = next.product?.stock ?: Int.MAX_VALUE
        return PosCartMutation(
            item = next,
            exceedsStock = next.product != null && next.cantidad > stock,
            availableStock = stock
        )
    }

    fun decrementLine(lineId: String): Boolean {
        val idx = lines.indexOfFirst { it.lineId == lineId }
        if (idx == -1) return false
        return decrementAt(idx)
    }

    fun setQuantity(lineId: String, newQty: Int): PosCartMutation? {
        val idx = lines.indexOfFirst { it.lineId == lineId }
        if (idx == -1) return null
        if (newQty <= 0) {
            lines.removeAt(idx)
            return null
        }
        val current = lines[idx]
        val next = current.copy(cantidad = newQty)
        lines[idx] = next
        val stock = next.product?.stock ?: Int.MAX_VALUE
        return PosCartMutation(
            item = next,
            exceedsStock = next.product != null && next.cantidad > stock,
            availableStock = stock
        )
    }

    fun removeLine(lineId: String): Boolean {
        val idx = lines.indexOfFirst { it.lineId == lineId }
        if (idx == -1) return false
        lines.removeAt(idx)
        return true
    }

    fun clear() {
        lines.clear()
    }

    fun buildSaleEntities(
        transactionId: String,
        paymentMethod: String,
        documentType: String = "NOTA_VENTA",
        series: String = "NV01",
        correlative: Int = 0,
        customerDoc: String = "",
        customerName: String = "",
        customerAddress: String = "",
        timestamp: Long = System.currentTimeMillis()
    ): List<Pair<SaleEntity, ProductEntity?>> {
        return lines.map { line ->
            val entity = SaleEntity(
                id = UUID.randomUUID().toString(),
                transactionId = transactionId,
                productId = line.productId,
                nombreProducto = line.nombre,
                categoria = line.categoria,
                cantidad = line.cantidad,
                precioVenta = line.precioVenta,
                costoUnitario = line.costoUnitario,
                total = line.subtotal,
                paymentMethod = paymentMethod,
                timestamp = timestamp,
                isSynced = false,
                isDeleted = false,
                documentType = documentType,
                series = series,
                correlative = correlative,
                customerDoc = customerDoc,
                customerName = customerName,
                customerAddress = customerAddress
            )
            entity to line.product
        }
    }

    private fun decrementAt(index: Int): Boolean {
        val current = lines[index]
        if (current.cantidad > 1) {
            lines[index] = current.copy(cantidad = current.cantidad - 1)
        } else {
            lines.removeAt(index)
        }
        return true
    }
}
