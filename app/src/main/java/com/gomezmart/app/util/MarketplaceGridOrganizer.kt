package com.gomezmart.app.util

/**
 * Ordena tarjetas para una grilla escalonada de 2 columnas:
 * - Intercala tarjetas cuadradas (1:1) y horizontales (16:9) para que no se agrupen todas iguales.
 * - Equilibra la altura de las columnas simulando el llenado (cada tarjeta va a la columna más baja).
 * - Conserva el orden relativo dentro de cada formato (el ranking original no se pierde).
 * Es determinista: el prefijo del resultado no cambia al paginar más elementos.
 */
object MarketplaceGridOrganizer {

    /** Alto relativo del bloque de texto bajo la imagen (precio + título + tienda) respecto al ancho. */
    private const val TEXT_BLOCK_RATIO = 0.62

    /** Alto de la imagen 16:9 respecto a su ancho (la cuadrada es 1.0). */
    const val LANDSCAPE_HEIGHT_RATIO = 9.0 / 16.0

    /**
     * @param isAlternate true para las tarjetas del formato alternativo (horizontal 16:9).
     * @param alternateHeightRatio alto de la imagen alternativa respecto a su ancho.
     */
    fun <T> arrange(
        items: List<T>,
        alternateHeightRatio: Double = LANDSCAPE_HEIGHT_RATIO,
        isAlternate: (T) -> Boolean
    ): List<T> {
        if (items.size <= 2) return items
        val squares = ArrayDeque(items.filterNot(isAlternate))
        val alternates = ArrayDeque(items.filter(isAlternate))
        if (squares.isEmpty() || alternates.isEmpty()) return items

        val alternateIsTaller = alternateHeightRatio > 1.0
        val heights = doubleArrayOf(0.0, 0.0)
        val lastWasAlternate = arrayOfNulls<Boolean>(2)
        val result = ArrayList<T>(items.size)

        while (squares.isNotEmpty() || alternates.isNotEmpty()) {
            val col = if (heights[0] <= heights[1]) 0 else 1
            val other = 1 - col
            val diff = heights[other] - heights[col]
            val wantAlternate = when {
                squares.isEmpty() -> true
                alternates.isEmpty() -> false
                // Columna muy por debajo: la tarjeta más alta la empareja más rápido.
                diff > 0.3 -> alternateIsTaller
                // Alternar respecto a lo último que se puso en esta columna.
                lastWasAlternate[col] == true -> false
                lastWasAlternate[col] == false -> true
                else -> col == 1
            }
            val next = if (wantAlternate) alternates.removeFirst() else squares.removeFirst()
            result.add(next)
            heights[col] += (if (wantAlternate) alternateHeightRatio else 1.0) + TEXT_BLOCK_RATIO
            lastWasAlternate[col] = wantAlternate
        }
        return result
    }
}
