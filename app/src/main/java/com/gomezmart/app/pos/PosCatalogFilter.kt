package com.gomezmart.app.pos

import com.gomezmart.app.data.ProductEntity
import java.text.Normalizer
import java.util.Locale

/**
 * Motor puro de filtrado, búsqueda y ordenamiento del catálogo POS.
 */
object PosCatalogFilter {

    const val CATEGORY_TOP_SELLING = "__TOP_SELLING__"
    const val CATEGORY_ALL = "__ALL__"

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun normalize(text: String): String {
        if (text.isEmpty()) return ""
        val decomposed = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").lowercase(Locale.ROOT)
    }

    fun extractCategories(products: List<ProductEntity>): List<String> {
        return products
            .map { it.categoria.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { normalize(it) }
            .sortedBy { normalize(it) }
    }

    fun findByBarcode(products: List<ProductEntity>, rawCode: String): ProductEntity? {
        val code = rawCode.trim()
        if (code.isEmpty()) return null
        return products.firstOrNull { product ->
            val stored = product.codigo.trim()
            if (stored.isEmpty()) {
                false
            } else {
                stored.equals(code, ignoreCase = true) ||
                    stored.split(",").any { it.trim().equals(code, ignoreCase = true) }
            }
        }
    }

    fun filterAndSort(
        products: List<ProductEntity>,
        query: String,
        selectedCategory: String,
        topSellingUnits: Map<String, Int>
    ): List<ProductEntity> {
        val normQuery = normalize(query)

        if (normQuery.isNotEmpty()) {
            return products
                .filter { p ->
                    val normName = normalize(p.nombre)
                    val normCat = normalize(p.categoria)
                    val normCode = normalize(p.codigo)
                    normName.contains(normQuery) ||
                        normCat.contains(normQuery) ||
                        normCode.contains(normQuery)
                }
                .sortedWith(
                    compareByDescending<ProductEntity> { p ->
                        p.codigo.split(",").any { it.trim().equals(query.trim(), ignoreCase = true) }
                    }
                        .thenByDescending { p -> normalize(p.nombre).startsWith(normQuery) }
                        .thenByDescending { p -> topSellingUnits[p.id] ?: 0 }
                        .thenBy { p -> normalize(p.nombre) }
                )
        }

        return when (selectedCategory) {
            CATEGORY_TOP_SELLING -> {
                products.sortedWith(
                    compareByDescending<ProductEntity> { p -> topSellingUnits[p.id] ?: 0 }
                        .thenByDescending { p -> p.stock > 0 }
                        .thenBy { p -> normalize(p.nombre) }
                )
            }
            CATEGORY_ALL -> {
                products.sortedBy { normalize(it.nombre) }
            }
            else -> {
                val targetCat = normalize(selectedCategory)
                products
                    .filter { normalize(it.categoria) == targetCat }
                    .sortedWith(
                        compareByDescending<ProductEntity> { p -> topSellingUnits[p.id] ?: 0 }
                            .thenBy { p -> normalize(p.nombre) }
                    )
            }
        }
    }
}
