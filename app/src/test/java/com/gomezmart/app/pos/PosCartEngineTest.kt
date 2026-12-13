package com.gomezmart.app.pos

import com.gomezmart.app.data.ProductEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PosCartEngineTest {

    private fun sampleProduct(
        id: String = "p1",
        nombre: String = "Coca Cola 500ml",
        stock: Int = 10,
        precioCosto: Double = 2.10,
        precioVenta: Double = 3.50
    ) = ProductEntity(
        id = id,
        codigo = "7750001",
        nombre = nombre,
        categoria = "Bebidas",
        stock = stock,
        precioCosto = precioCosto,
        precioVenta = precioVenta
    )

    @Test
    fun addProduct_usesUnitCostDirectlyEvenWithHighOrZeroStock() {
        val engine = PosCartEngine()
        val withStock = sampleProduct(id = "p1", stock = 20, precioCosto = 4.25, precioVenta = 6.0)
        val zeroStock = sampleProduct(id = "p2", stock = 0, precioCosto = 3.80, precioVenta = 5.5)
        val negativeCost = sampleProduct(id = "p3", stock = 5, precioCosto = -1.5, precioVenta = 2.0)

        val m1 = engine.addProduct(withStock)
        val m2 = engine.addProduct(zeroStock)
        val m3 = engine.addProduct(negativeCost)

        assertEquals(4.25, m1.item.costoUnitario, 0.001)
        assertFalse(m1.exceedsStock)

        assertEquals(3.80, m2.item.costoUnitario, 0.001)
        assertTrue(m2.exceedsStock)

        assertEquals(0.0, m3.item.costoUnitario, 0.001)

        val sales = engine.buildSaleEntities("tx-1", "EFECTIVO")
        val byId = sales.associate { it.first.productId to it.first }
        assertEquals(4.25, byId.getValue("p1").costoUnitario, 0.001)
        assertEquals(3.80, byId.getValue("p2").costoUnitario, 0.001)
        assertEquals(0.0, byId.getValue("p3").costoUnitario, 0.001)
    }

    @Test
    fun incrementDecrementAndDirectQuantity_updateTotalsCorrectly() {
        val engine = PosCartEngine()
        val p = sampleProduct(id = "p1", stock = 2, precioVenta = 3.50)

        engine.addProduct(p)
        engine.addProduct(p)
        assertEquals(2, engine.quantityForProduct("p1"))
        assertEquals(7.0, engine.totalAmount(), 0.001)

        val third = engine.addProduct(p)
        assertTrue(third.exceedsStock)
        assertEquals(3, engine.totalUnits())
        assertEquals(10.50, engine.totalAmount(), 0.001)

        val lineId = engine.items().first().lineId
        engine.setQuantity(lineId, 10)
        assertEquals(10, engine.quantityForProduct("p1"))
        assertEquals(35.0, engine.totalAmount(), 0.001)

        engine.decrementProduct("p1")
        assertEquals(9, engine.quantityForProduct("p1"))

        engine.setQuantity(lineId, 0)
        assertTrue(engine.isEmpty())
        assertEquals(0.0, engine.totalAmount(), 0.001)
    }

    @Test
    fun manualItem_validatesPriceDefaultsNameAndSupportsQuantity() {
        val engine = PosCartEngine()
        assertNull(engine.addManualItem("Bolsa", 0.0))
        assertNull(engine.addManualItem("Bolsa", -2.0))

        val defaultNamed = engine.addManualItem("   ", 5.0, cantidad = 2)
        assertNotNull(defaultNamed)
        assertEquals("Venta rápida", defaultNamed!!.nombre)
        assertEquals(2, defaultNamed.cantidad)
        assertEquals(10.0, defaultNamed.subtotal, 0.001)

        val added = engine.addManualItem("Bolsa térmica", 4.50)
        assertNotNull(added)
        assertEquals(3, engine.totalUnits())
        assertEquals(14.50, engine.totalAmount(), 0.001)

        val built = engine.buildSaleEntities("tx-manual", "DIGITAL")
        assertEquals(2, built.size)
        assertEquals("", built[0].first.productId)
        assertEquals("DIGITAL", built[0].first.paymentMethod)
        assertNull(built[0].second)
    }
}
