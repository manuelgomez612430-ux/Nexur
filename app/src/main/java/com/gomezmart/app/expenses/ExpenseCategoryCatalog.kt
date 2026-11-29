package com.gomezmart.app.expenses

import androidx.annotation.DrawableRes
import com.gomezmart.app.R
import com.gomezmart.app.data.ExpenseCategoryEntity
import java.util.Locale

/**
 * Catálogo visual de categorías de gastos adaptadas a cada sistema de negocio
 * (Productos, Préstamos, Hotel) + categorías personales, iconos vectoriales y paleta de colores.
 */
object ExpenseCategoryCatalog {

    data class IconOption(
        val key: String,
        val label: String,
        @DrawableRes val resId: Int
    )

    val colorPalette: List<String> = listOf(
        "#EF4444", // Rojo coral
        "#F97316", // Naranja
        "#F59E0B", // Ámbar
        "#10B981", // Esmeralda
        "#06B6D4", // Cian
        "#3B82F6", // Azul
        "#6366F1", // Índigo
        "#8B5CF6", // Violeta Nexur
        "#EC4899", // Rosa
        "#14B8A6", // Turquesa
        "#84CC16", // Lima
        "#64748B"  // Slate
    )

    val iconOptions: List<IconOption> = listOf(
        IconOption("food", "Comida", R.drawable.ic_exp_food),
        IconOption("merchandise", "Mercadería", R.drawable.ic_exp_box),
        IconOption("rent", "Alquiler", R.drawable.ic_exp_home),
        IconOption("utilities", "Servicios", R.drawable.ic_exp_bolt),
        IconOption("transport", "Transporte", R.drawable.ic_exp_car),
        IconOption("fuel", "Combustible", R.drawable.ic_exp_fuel),
        IconOption("salary", "Personal", R.drawable.ic_exp_people),
        IconOption("maintenance", "Mantenimiento", R.drawable.ic_exp_wrench),
        IconOption("cleaning", "Limpieza", R.drawable.ic_exp_clean),
        IconOption("marketing", "Publicidad", R.drawable.ic_exp_megaphone),
        IconOption("phone", "Telefonía", R.drawable.ic_exp_phone),
        IconOption("health", "Salud", R.drawable.ic_exp_health),
        IconOption("shopping", "Compras", R.drawable.ic_exp_bag),
        IconOption("entertainment", "Ocio", R.drawable.ic_exp_star),
        IconOption("education", "Educación", R.drawable.ic_exp_book),
        IconOption("receipt", "Impuestos", R.drawable.ic_exp_receipt),
        IconOption("other", "Otros", R.drawable.ic_exp_more)
    )

    @DrawableRes
    fun resolveIconRes(iconKey: String?, categoryName: String = ""): Int {
        val cleanKey = iconKey?.trim()?.lowercase(Locale.ROOT).orEmpty()
        iconOptions.firstOrNull { it.key == cleanKey }?.let { return it.resId }
        val inferred = inferKeyAndColor(categoryName).first
        return iconOptions.firstOrNull { it.key == inferred }?.resId ?: R.drawable.ic_exp_more
    }

    fun resolveColorHex(colorHex: String?, categoryName: String = ""): String {
        val clean = colorHex?.trim().orEmpty()
        if (clean.startsWith("#") && (clean.length == 7 || clean.length == 9)) return clean
        return inferKeyAndColor(categoryName).second
    }

    /**
     * Infiere icono y color coherentes para gastos históricos (anteriores al rediseño)
     * o cuando el usuario dicta una categoría por voz.
     */
    fun inferKeyAndColor(categoryOrText: String): Pair<String, String> {
        val text = categoryOrText.trim().lowercase(Locale.ROOT)
        return when {
            text.containsAny("comida", "alimento", "pollo", "almuerzo", "cena", "desayuno", "café", "cafe", "restaurante", "menu", "menú") ->
                "food" to "#F97316"
            text.containsAny("mercader", "mercanc", "stock", "proveedor", "insumo", "empaque", "bolsa") ->
                "merchandise" to "#8B5CF6"
            // Servicios va antes que Alquiler: "luz del local" es un servicio, no un alquiler.
            text.containsAny("luz", "agua", "servicio", "internet", "gas", "electric") ->
                "utilities" to "#F59E0B"
            text.containsAny("alquiler", "renta", "local", "hogar", "casa", "departamento") ->
                "rent" to "#6366F1"
            text.containsAny("combustible", "gasolina", "petroleo", "grifo", "tanque") ->
                "fuel" to "#EF4444"
            text.containsAny("transporte", "taxi", "pasaje", "delivery", "envio", "envío", "moto", "flete", "uber") ->
                "transport" to "#06B6D4"
            text.containsAny("sueldo", "salario", "planilla", "cobrador", "personal", "colaborador", "pago empleado") ->
                "salary" to "#10B981"
            text.containsAny("manten", "repar", "taller", "aver", "ferreter") ->
                "maintenance" to "#64748B"
            text.containsAny("limpieza", "lavander", "detergente", "jabon", "jabón", "amenities", "toalla") ->
                "cleaning" to "#14B8A6"
            text.containsAny("publicidad", "anuncio", "marketing", "volante", "facebook", "tiktok") ->
                "marketing" to "#EC4899"
            text.containsAny("teléfono", "telefono", "celular", "recarga", "chip", "saldo") ->
                "phone" to "#3B82F6"
            text.containsAny("salud", "farmacia", "médico", "medico", "clínica", "clinica", "medicina") ->
                "health" to "#EF4444"
            text.containsAny("compra", "ropa", "zapato", "tienda", "super", "mercado") ->
                "shopping" to "#EC4899"
            text.containsAny("ocio", "cine", "viaje", "entreten", "regalo", "salida", "fiesta") ->
                "entertainment" to "#8B5CF6"
            text.containsAny("educa", "curso", "colegio", "universidad", "libro") ->
                "education" to "#3B82F6"
            text.containsAny("impuesto", "sunat", "comisi", "banco", "legal", "notar", "oficina") ->
                "receipt" to "#64748B"
            else -> "other" to "#64748B"
        }
    }

    fun defaultCategoriesFor(
        system: ExpenseSystemContext,
        isPersonal: Boolean
    ): List<ExpenseCategoryEntity> {
        if (isPersonal) {
            return listOf(
                preset("pers_food", "Comida", "food", "#F97316", true, "ALL", 1),
                preset("pers_transport", "Transporte", "transport", "#06B6D4", true, "ALL", 2),
                preset("pers_home", "Hogar", "rent", "#6366F1", true, "ALL", 3),
                preset("pers_shopping", "Compras", "shopping", "#EC4899", true, "ALL", 4),
                preset("pers_health", "Salud", "health", "#EF4444", true, "ALL", 5),
                preset("pers_utilities", "Servicios", "utilities", "#F59E0B", true, "ALL", 6),
                preset("pers_phone", "Telefonía", "phone", "#3B82F6", true, "ALL", 7),
                preset("pers_entertainment", "Ocio", "entertainment", "#8B5CF6", true, "ALL", 8),
                preset("pers_education", "Educación", "education", "#14B8A6", true, "ALL", 9),
                preset("pers_other", "Otros", "other", "#64748B", true, "ALL", 10)
            )
        }

        return when (system) {
            ExpenseSystemContext.PRODUCTS -> listOf(
                preset("prod_merch", "Mercadería", "merchandise", "#8B5CF6", false, "PRODUCTS", 1),
                preset("prod_rent", "Alquiler", "rent", "#6366F1", false, "PRODUCTS", 2),
                preset("prod_util", "Servicios", "utilities", "#F59E0B", false, "PRODUCTS", 3),
                preset("prod_delivery", "Delivery", "transport", "#06B6D4", false, "PRODUCTS", 4),
                preset("prod_salary", "Sueldos", "salary", "#10B981", false, "PRODUCTS", 5),
                preset("prod_pack", "Empaques", "shopping", "#EC4899", false, "PRODUCTS", 6),
                preset("prod_maint", "Mantenimiento", "maintenance", "#64748B", false, "PRODUCTS", 7),
                preset("prod_ads", "Publicidad", "marketing", "#F97316", false, "PRODUCTS", 8),
                preset("prod_tax", "Impuestos", "receipt", "#3B82F6", false, "PRODUCTS", 9),
                preset("prod_other", "Otros", "other", "#64748B", false, "PRODUCTS", 10)
            )
            ExpenseSystemContext.LOANS -> listOf(
                preset("loan_fuel", "Combustible", "fuel", "#EF4444", false, "LOANS", 1),
                preset("loan_collector", "Cobrador", "salary", "#10B981", false, "LOANS", 2),
                preset("loan_transport", "Transporte", "transport", "#06B6D4", false, "LOANS", 3),
                preset("loan_phone", "Telefonía", "phone", "#3B82F6", false, "LOANS", 4),
                preset("loan_ads", "Publicidad", "marketing", "#EC4899", false, "LOANS", 5),
                preset("loan_office", "Oficina", "rent", "#6366F1", false, "LOANS", 6),
                preset("loan_comm", "Comisiones", "receipt", "#F59E0B", false, "LOANS", 7),
                preset("loan_maint", "Moto/Taller", "maintenance", "#64748B", false, "LOANS", 8),
                preset("loan_food", "Viáticos", "food", "#F97316", false, "LOANS", 9),
                preset("loan_other", "Otros", "other", "#64748B", false, "LOANS", 10)
            )
            ExpenseSystemContext.HOTEL -> listOf(
                preset("hotel_clean", "Limpieza", "cleaning", "#14B8A6", false, "HOTEL", 1),
                preset("hotel_laundry", "Lavandería", "shopping", "#06B6D4", false, "HOTEL", 2),
                preset("hotel_supplies", "Insumos", "merchandise", "#8B5CF6", false, "HOTEL", 3),
                preset("hotel_util", "Servicios", "utilities", "#F59E0B", false, "HOTEL", 4),
                preset("hotel_maint", "Mantenimiento", "maintenance", "#64748B", false, "HOTEL", 5),
                preset("hotel_staff", "Personal", "salary", "#10B981", false, "HOTEL", 6),
                preset("hotel_food", "Desayunos", "food", "#F97316", false, "HOTEL", 7),
                preset("hotel_ads", "Publicidad", "marketing", "#EC4899", false, "HOTEL", 8),
                preset("hotel_rent", "Alquiler", "rent", "#6366F1", false, "HOTEL", 9),
                preset("hotel_other", "Otros", "other", "#64748B", false, "HOTEL", 10)
            )
        }
    }

    private fun preset(
        id: String,
        name: String,
        iconKey: String,
        colorHex: String,
        isPersonal: Boolean,
        system: String,
        order: Int
    ) = ExpenseCategoryEntity(
        id = id,
        name = name,
        iconKey = iconKey,
        colorHex = colorHex,
        isPersonal = isPersonal,
        businessSystem = system,
        monthlyBudget = 0.0,
        sortOrder = order,
        isCustom = false,
        isSynced = true
    )

    private fun String.containsAny(vararg keywords: String): Boolean {
        return keywords.any { this.contains(it) }
    }
}
