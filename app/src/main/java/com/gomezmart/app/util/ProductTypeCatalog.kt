package com.gomezmart.app.util

import org.json.JSONObject

/**
 * Tipos de producto del inventario y los "Detalles del producto" de cada uno
 * (talla, color, material, marca, garantía…), que se muestran en el Mercado.
 *
 * Se guardan en [com.gomezmart.app.data.ProductEntity]:
 *  - `productType`: código del tipo ("" o GENERAL = producto genérico, como siempre).
 *  - `productAttributes`: JSON plano { clave: valor } solo con los campos llenos.
 *
 * Los productos viejos no tienen tipo ni atributos y se siguen viendo igual.
 */
object ProductTypeCatalog {

    const val TYPE_GENERAL = "GENERAL"
    const val TYPE_CLOTHING = "CLOTHING"
    const val TYPE_SHOES = "SHOES"
    const val TYPE_ELECTRONICS = "ELECTRONICS"

    const val MAX_VALUE_LENGTH = 60

    data class Field(
        val key: String,
        val label: String,
        val hint: String = "",
        val suggestions: List<String> = emptyList()
    )

    data class ProductType(
        val code: String,
        val label: String,
        val emoji: String,
        val fields: List<Field>
    )

    private val BRAND = Field("brand", "Marca")
    private val MATERIAL = Field("material", "Material", "Ej. algodón, cuero, sintético")

    val TYPES: List<ProductType> = listOf(
        ProductType(TYPE_GENERAL, "General", "📦", emptyList()),
        ProductType(
            TYPE_CLOTHING, "Prenda", "👕", listOf(
                Field("size", "Talla(s)", "Ej. S, M, L, XL"),
                Field("color", "Color(es)", "Ej. negro, blanco"),
                MATERIAL,
                BRAND,
                Field("gender", "Para", "Hombre, mujer…", listOf("Hombre", "Mujer", "Unisex", "Niños", "Niñas", "Bebés"))
            )
        ),
        ProductType(
            TYPE_SHOES, "Zapatillas", "👟", listOf(
                Field("size", "Talla(s)", "Ej. 38, 39, 40, 41"),
                Field("color", "Color(es)", tr(com.gomezmart.app.R.string.c_ej_blanco_con_negro)),
                BRAND,
                Field("model", "Modelo"),
                MATERIAL,
                Field("gender", "Para", "Hombre, mujer…", listOf("Hombre", "Mujer", "Unisex", "Niños", "Niñas"))
            )
        ),
        ProductType(
            TYPE_ELECTRONICS, "Electrónico", "📱", listOf(
                BRAND,
                Field("model", "Modelo"),
                Field("capacity", "Capacidad / memoria", "Ej. 128 GB, 8 GB RAM"),
                Field("color", "Color"),
                Field("condition", "Estado", "Nuevo, usado…", listOf("Nuevo", "Seminuevo", "Reacondicionado", "Usado")),
                Field("warranty", "Garantía", tr(com.gomezmart.app.R.string.c_ej_12_meses_sin_garantia))
            )
        )
    )

    /** Tipo por código; vacío o desconocido = General (comportamiento de siempre). */
    fun typeFor(code: String?): ProductType =
        TYPES.firstOrNull { it.code == code?.trim()?.uppercase() } ?: TYPES.first()

    fun normalizeTypeCode(code: String?): String {
        val type = typeFor(code)
        return if (type.code == TYPE_GENERAL) "" else type.code
    }

    /** JSON → mapa ordenado. Tolera vacío o JSON roto (devuelve vacío). */
    fun decode(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val out = LinkedHashMap<String, String>()
            obj.keys().forEach { key ->
                val value = obj.optString(key).trim()
                if (key.isNotBlank() && value.isNotBlank()) out[key] = value.take(MAX_VALUE_LENGTH)
            }
            out
        }.getOrDefault(emptyMap())
    }

    /** Guarda solo los campos del tipo elegido que tienen valor. "" si no hay nada. */
    fun encode(typeCode: String?, values: Map<String, String>): String {
        val type = typeFor(typeCode)
        val obj = JSONObject()
        type.fields.forEach { field ->
            val value = values[field.key]?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_VALUE_LENGTH).orEmpty()
            if (value.isNotBlank()) obj.put(field.key, value)
        }
        return if (obj.length() == 0) "" else obj.toString()
    }

    /**
     * Filas (etiqueta, valor) para mostrar en el Mercado, en el orden del tipo.
     * Vacío para productos genéricos o sin detalles.
     */
    fun displayRows(typeCode: String?, json: String?): List<Pair<String, String>> {
        val type = typeFor(typeCode)
        if (type.fields.isEmpty()) return emptyList()
        val values = decode(json)
        if (values.isEmpty()) return emptyList()
        return type.fields.mapNotNull { field ->
            values[field.key]?.takeIf { it.isNotBlank() }?.let { field.label to it }
        }
    }
}
