package com.gomezmart.app.data

import androidx.annotation.NonNull
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "sales",
    indices = [
        Index(value = ["isDeleted", "timestamp"]),
        Index(value = ["isDeleted", "categoria"]),
        Index(value = ["productId"]),
        Index(value = ["transactionId"]),
        Index(value = ["isSynced", "isDeleted"])
    ]
)
data class SaleEntity(
    @PrimaryKey
    var id: String = UUID.randomUUID().toString(),
    var transactionId: String = "",
    var productId: String = "",
    var nombreProducto: String = "",
    var categoria: String = "General",
    var cantidad: Int = 1,
    var precioVenta: Double = 0.0,
    var costoUnitario: Double = 0.0,
    var total: Double = cantidad * precioVenta,
    var paymentMethod: String = "EFECTIVO", // EFECTIVO, DIGITAL, TARJETA
    var timestamp: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false,

    // Campos para Comprobantes Electrónicos (SUNAT)
    var documentType: String = "", // BOLETA, FACTURA, NOTA_VENTA
    var series: String = "",       // B001, F001, NV01
    var correlative: Int = 0,
    var customerDoc: String = "",
    var customerName: String = "",
    var customerAddress: String = ""
) {
    @Ignore
    constructor(
        transactionId: String?,
        productId: String?,
        nombreProducto: String?,
        categoria: String?,
        cantidad: Int,
        precioVenta: Double,
        costoUnitario: Double,
        paymentMethod: String?
    ) : this(
        id = UUID.randomUUID().toString(),
        transactionId = transactionId ?: "",
        productId = productId ?: "",
        nombreProducto = nombreProducto ?: "",
        categoria = categoria ?: "General",
        cantidad = cantidad,
        precioVenta = precioVenta,
        costoUnitario = costoUnitario,
        total = cantidad * precioVenta,
        paymentMethod = paymentMethod ?: "EFECTIVO",
        timestamp = System.currentTimeMillis(),
        isSynced = false,
        isDeleted = false,
        documentType = "",
        series = "",
        correlative = 0,
        customerDoc = "",
        customerName = "",
        customerAddress = ""
    )
}
