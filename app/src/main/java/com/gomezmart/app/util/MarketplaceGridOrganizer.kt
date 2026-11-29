package com.gomezmart.app.util

/**
 * Ordena tarjetas para una grilla escalonada de 2 columnas:
 * - Intercala tarjetas cuadradas (1:1) y verticales (3:4) para que no se agrupen todas iguales.
 * - Equilibra la altura de las columnas simulando el llenado (cada tarjeta va a la columna más baja).
 * - Conserva el orden relativo dentro de cada formato (el ranking original no se pierde).
 * Es determinista: el prefijo del resultado no cambia al paginar más elementos.
 */
object MarketplaceGridOrganizer {

    /** Alto relativo del bloque de texto bajo la imagen (precio + título + tienda) respecto al ancho. */
    private const val TEXT_BLOCK_RATIO = 0.62

    fun <T> arrange(items: List<T>, isPortrait: (T) -> Boolean): List<T> {
        if (items.size <= 2) return items
        val squares = ArrayDeque(items.filterNot(isPortrait))
        val portraits = ArrayDeque(items.filter(isPortrait))
        if (squares.isEmpty() || portraits.isEmpty()) return items

        val heights = doubleArrayOf(0.0, 0.0)
        val lastWasPortrait = arrayOfNulls<Boolean>(2)
        val result = ArrayList<T>(items.size)

        while (squares.isNotEmpty() || portraits.isNotEmpty()) {
            val col = if (heights[0] <= heights[1]) 0 else 1
            val other = 1 - col
            val diff = heights[other] - heights[col]
            val wantPortrait = when {
                squares.isEmpty() -> true
                portraits.isEmpty() -> false
                // Columna muy por debajo: una vertical la empareja más rápido.
                diff > 0.3 -> true
                // Alternar respecto a lo último que se puso en esta columna.
                lastWasPortrait[col] == true -> false
                lastWasPortrait[col] == false -> true
                else -> col == 1
            }
            val next = if (wantPortrait) portraits.removeFirst() else squares.removeFirst()
            result.add(next)
            heights[col] += (if (wantPortrait) 4.0 / 3.0 else 1.0) + TEXT_BLOCK_RATIO
            lastWasPortrait[col] = wantPortrait
        }
        return result
    }
}
