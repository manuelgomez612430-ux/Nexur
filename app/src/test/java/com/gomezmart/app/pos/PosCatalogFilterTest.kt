package com.gomezmart.app.pos

import com.gomezmart.app.data.ProductEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PosCatalogFilterTest {

    private val catalog = listOf(
        ProductEntity(id = "1", codigo = "775001,9991", nombre = "Azúcar Rubia 1kg", categoria = "Abarrotes", stock = 12, precioVenta = 4.20),
        ProductEntity(id = "2", codigo = "775002", nombre = "Gaseosa Inca Kola 500ml", categoria = "Bebidas", stock = 5, precioVenta = 3.50),
        ProductEntity(id = "3", codigo = "775003", nombre = "Agua Cielo 625ml", categoria = "Bebidas", stock = 0, precioVenta = 1.50),
        ProductEntity(id = "4", codigo = "775004", nombre = "Panetón Clásico", categoria = "Panadería", stock = 4, precioVenta = 22.00)
    )

    @Test
    fun filterAndSort_ordersTopSellingFirst() {
        val ranks = mapOf("3" to 40, "2" to 25)
        val sorted = PosCatalogFilter.filterAndSort(
            products = catalog,
            query = "",
            selectedCategory = PosCatalogFilter.CATEGORY_TOP_SELLING,
            topSellingUnits = ranks
        )
        assertEquals(listOf("3", "2", "1", "4"), sorted.map { it.id })
    }

    @Test
    fun filterAndSort_accentInsensitiveSearchByNameAndBarcode() {
        val byAccentlessName = PosCatalogFilter.filterAndSort(
            products = catalog,
            query = "azucar",
            selectedCategory = "Bebidas", // la búsqueda busca en todo el catálogo
            topSellingUnits = emptyMap()
        )
        assertEquals(listOf("1"), byAccentlessName.map { it.id })

        val byCode = PosCatalogFilter.filterAndSort(
            products = catalog,
            query = "9991",
            selectedCategory = PosCatalogFilter.CATEGORY_ALL,
            topSellingUnits = emptyMap()
        )
        assertEquals(listOf("1"), byCode.map { it.id })
    }

    @Test
    fun filterAndSort_filtersByCategoryAndFindsMultiBarcode() {
        val bebidas = PosCatalogFilter.filterAndSort(
            products = catalog,
            query = "",
            selectedCategory = "Bebidas",
            topSellingUnits = mapOf("2" to 10)
        )
        assertEquals(listOf("2", "3"), bebidas.map { it.id })

        assertNotNull(PosCatalogFilter.findByBarcode(catalog, "9991"))
        assertEquals("1", PosCatalogFilter.findByBarcode(catalog, "775001")?.id)
        assertNull(PosCatalogFilter.findByBarcode(catalog, "000000"))
    }
}
