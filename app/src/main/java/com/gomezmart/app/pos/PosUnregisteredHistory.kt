package com.gomezmart.app.pos

import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.UnregisteredSaleRow

data class UnregisteredProductSuggestion(
    val name: String,
    val lastPrice: Double,
    val lastUsedAt: Long
)

/**
 * Motor puro de historial y autocompletado para productos vendidos "sin registro".
 * - Conserva cada nombre distinto (ej. "Colonia" y "Colonia Ésika") con su último precio vendido.
 * - Excluye nombres genéricos como "Venta rápida".
 * - Filtra sin sensibilidad a tildes ni mayúsculas.
 */
object PosUnregisteredHistory {

    private val GENERIC_NAMES = setOf("venta rapida", "varios")

    fun buildSuggestions(rows: List<UnregisteredSaleRow>, maxItems: Int = 40): List<UnregisteredProductSuggestion> {
        val sorted = rows.sortedByDescending { it.timestamp }
        val seen = linkedMapOf<String, UnregisteredProductSuggestion>()
        for (row in sorted) {
            val cleanName = row.nombreProducto.trim()
            val key = PosCatalogFilter.normalize(cleanName)
            if (key.isEmpty() || key in GENERIC_NAMES) continue
            if (row.precioVenta <= 0.0 || row.precioVenta.isNaN() || row.precioVenta.isInfinite()) continue
            if (!seen.containsKey(key)) {
                seen[key] = UnregisteredProductSuggestion(
                    name = cleanName,
                    lastPrice = row.precioVenta,
                    lastUsedAt = row.timestamp
                )
                if (seen.size >= maxItems) break
            }
        }
        return seen.values.toList()
    }

    /**
     * Devuelve los productos vendidos sin registro que todavía NO existen en el inventario oficial.
     * Apenas el usuario registra uno en Inventario, desaparece automáticamente de esta lista.
     */
    fun pendingForInventory(
        rows: List<UnregisteredSaleRow>,
        existingProducts: List<ProductEntity>,
        maxItems: Int = 60
    ): List<UnregisteredProductSuggestion> {
        val existingKeys = existingProducts
            .filter { !it.isDeleted }
            .map { PosCatalogFilter.normalize(it.nombre) }
            .filter { it.isNotEmpty() }
            .toHashSet()
        return buildSuggestions(rows, maxItems = maxItems * 2)
            .filter { PosCatalogFilter.normalize(it.name) !in existingKeys }
            .take(maxItems)
    }

    fun filter(
        suggestions: List<UnregisteredProductSuggestion>,
        query: String,
        maxResults: Int = 6
    ): List<UnregisteredProductSuggestion> {
        val normQuery = PosCatalogFilter.normalize(query)
        if (normQuery.isEmpty()) {
            return suggestions.take(minOf(4, maxResults))
        }
        return suggestions
            .filter { item ->
                val normName = PosCatalogFilter.normalize(item.name)
                normName.contains(normQuery)
            }
            .sortedWith(
                compareByDescending<UnregisteredProductSuggestion> { PosCatalogFilter.normalize(it.name).startsWith(normQuery) }
                    .thenByDescending { it.lastUsedAt }
            )
            .take(maxResults)
    }
}
