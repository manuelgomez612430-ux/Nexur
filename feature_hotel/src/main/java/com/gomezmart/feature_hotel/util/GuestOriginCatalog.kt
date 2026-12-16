package com.gomezmart.feature_hotel.util

import java.text.Normalizer
import java.util.Locale
import com.gomezmart.app.util.tr

/** Lista de procedencias para el registro de huéspedes: departamentos del Perú y países. */
object GuestOriginCatalog {

    val PERU_DEPARTMENTS = listOf(
        "Lima", "Arequipa", "Cusco", "La Libertad", "Piura", "Lambayeque", "Junín", "Puno",
        tr(com.gomezmart.app.R.string.c_ancash), "Cajamarca", "Ica", "Loreto", "Ayacucho", "Huánuco", tr(com.gomezmart.app.R.string.c_san_martin), "Ucayali",
        "Tacna", "Apurímac", "Amazonas", "Huancavelica", "Pasco", "Tumbes", "Moquegua",
        tr(com.gomezmart.app.R.string.c_madre_de_dios), "Callao"
    )

    val COUNTRIES = listOf(
        "Venezuela", "Colombia", "Ecuador", "Bolivia", "Chile", "Argentina", "Brasil", "Estados Unidos",
        "México", "España", "Paraguay", "Uruguay", "Canadá", "Francia", "Alemania", "Italia",
        "Reino Unido", tr(com.gomezmart.app.R.string.c_paises_bajos), "Suiza", "Portugal", "China", "Japón", tr(com.gomezmart.app.R.string.c_corea_del_sur), "India",
        "Australia", "Israel", "Cuba", tr(com.gomezmart.app.R.string.c_republica_dominicana), "Panamá", "Costa Rica", "Guatemala",
        "Honduras", "El Salvador", "Nicaragua", "Puerto Rico", "Haití", "Rusia", "Ucrania", "Polonia",
        "Bélgica", "Suecia", "Noruega", "Dinamarca", "Finlandia", "Austria", "Irlanda", "Grecia",
        "Turquía", "Nueva Zelanda", "Sudáfrica", "Marruecos", "Egipto", "Filipinas", "Tailandia",
        "Vietnam", "Indonesia", "Taiwán", tr(com.gomezmart.app.R.string.c_otro_pais)
    )

    /**
     * Lista ordenada: primero las procedencias más usadas en este hospedaje,
     * luego los departamentos del Perú y después los países.
     */
    fun buildOrderedList(usageCounts: Map<String, Int>): List<String> {
        val catalog = PERU_DEPARTMENTS.map { "$it, Perú" } + COUNTRIES
        val byKey = LinkedHashMap<String, String>()
        usageCounts.entries
            .filter { it.key.isNotBlank() }
            .sortedByDescending { it.value }
            .take(8)
            .forEach { (origin, _) ->
                // Usar el nombre del catálogo si coincide, así no hay duplicados ("lima" ↔ "Lima, Perú")
                val match = catalog.firstOrNull { key(it) == key(origin) || key(it.substringBefore(",")) == key(origin) }
                val label = match ?: origin.trim()
                byKey.putIfAbsent(key(label), label)
            }
        catalog.forEach { byKey.putIfAbsent(key(it), it) }
        return byKey.values.toList()
    }

    fun key(s: String): String =
        Normalizer.normalize(s.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
}
