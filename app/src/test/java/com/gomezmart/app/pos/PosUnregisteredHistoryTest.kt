package com.gomezmart.app.pos

import com.gomezmart.app.data.UnregisteredSaleRow
import org.junit.Assert.assertEquals
import org.junit.Test

class PosUnregisteredHistoryTest {

    @Test
    fun buildSuggestions_keepsLatestPricePerDistinctNameAndIgnoresGeneric() {
        val rows = listOf(
            UnregisteredSaleRow("Colonia", 60.0, 1_000L),
            UnregisteredSaleRow("Colonia", 64.0, 3_000L),
            UnregisteredSaleRow("Colonia Ésika", 75.0, 2_000L),
            UnregisteredSaleRow("Venta rápida", 10.0, 4_000L),
            UnregisteredSaleRow("Varios", 5.0, 5_000L)
        )

        val suggestions = PosUnregisteredHistory.buildSuggestions(rows)
        assertEquals(2, suggestions.size)
        assertEquals("Colonia", suggestions[0].name)
        assertEquals(64.0, suggestions[0].lastPrice, 0.001)
        assertEquals("Colonia Ésika", suggestions[1].name)
        assertEquals(75.0, suggestions[1].lastPrice, 0.001)
    }

    @Test
    fun filter_matchesAccentInsensitivelyAndReturnsBothVariants() {
        val suggestions = listOf(
            UnregisteredProductSuggestion("Colonia", 64.0, 3_000L),
            UnregisteredProductSuggestion("Colonia Ésika", 75.0, 2_000L),
            UnregisteredProductSuggestion("Bolsa de regalo", 3.0, 1_000L)
        )

        val forColonia = PosUnregisteredHistory.filter(suggestions, "colonia")
        assertEquals(listOf("Colonia", "Colonia Ésika"), forColonia.map { it.name })

        val forEsika = PosUnregisteredHistory.filter(suggestions, "esika")
        assertEquals(listOf("Colonia Ésika"), forEsika.map { it.name })
    }

    @Test
    fun pendingForInventory_excludesProductsAlreadyRegistered() {
        val rows = listOf(
            UnregisteredSaleRow("Colonia", 64.0, 3_000L),
            UnregisteredSaleRow("Colonia Ésika", 75.0, 2_000L),
            UnregisteredSaleRow("Polo Básico", 35.0, 1_000L)
        )
        val existing = listOf(
            com.gomezmart.app.data.ProductEntity(
                id = "p1",
                nombre = "Colonia Esika", // sin tilde, debe coincidir igualmente
                categoria = "Perfumería",
                stock = 5,
                precioVenta = 75.0
            )
        )
        val pending = PosUnregisteredHistory.pendingForInventory(rows, existing)
        assertEquals(listOf("Colonia", "Polo Básico"), pending.map { it.name })
    }
}
