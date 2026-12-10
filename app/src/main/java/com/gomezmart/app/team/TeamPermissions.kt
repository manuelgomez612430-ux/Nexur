package com.gomezmart.app.team

/**
 * Claves de permiso del equipo y su relación con las colecciones de Firestore.
 *
 * Espejo de `functions/teamCatalog.js` (catálogo, lo manda el servidor con `teamGetCatalog`) y de
 * `firestore.moderation.rules` (que es quien de verdad protege los datos). Aquí solo se usa para
 * no pedir colecciones que las reglas van a negar y para mostrar u ocultar pantallas.
 */
object TeamPermissions {

    // Comunes
    const val CASH = "cash"
    const val EXPENSES = "expenses"
    const val CREDIT = "credit"
    const val HISTORY = "history"
    const val METRICS = "metrics"

    // Trabajo en equipo (functions/teamWork.js)
    const val TEAM_TASKS = "team.tasks"
    const val TEAM_ACTIVITY = "team.activity"
    const val TEAM_PAYROLL = "team.payroll"

    // Chat del negocio (functions/businessChat.js, business_inbox/{dueño}/threads/...)
    const val CHAT_BUSINESS = "chat.business"

    // Hotel
    const val HOTEL_FRONTDESK = "hotel.frontdesk"
    const val HOTEL_BOOKINGS = "hotel.bookings"
    const val HOTEL_GUESTS = "hotel.guests"
    const val HOTEL_HOUSEKEEPING = "hotel.housekeeping"
    const val HOTEL_MAINTENANCE = "hotel.maintenance"
    const val HOTEL_TOOLS = "hotel.tools"
    const val HOTEL_ROOMS_EDIT = "hotel.rooms.edit"
    const val HOTEL_MAP = "hotel.map"

    // Productos
    const val PRODUCTS_SELL = "products.sell"
    const val PRODUCTS_CATALOG = "products.catalog"

    // Préstamos
    const val LOANS_COLLECT = "loans.collect"
    const val LOANS_MANAGE = "loans.manage"
    const val LOANS_EXPENSES = "loans.expenses"

    /** Marca "cualquier miembro del hotel" para el plano. */
    private const val ANY_HOTEL_MEMBER = "@HOTEL"

    /**
     * Colección de users/{dueño}/… → permisos que la abren (basta uno). Las que no están aquí las
     * puede leer cualquier miembro activo (catálogo público, configuración, registro de borrados).
     * `null` = solo el dueño.
     */
    private val COLLECTION_PERMISSIONS: Map<String, List<String>?> = mapOf(
        "sales" to listOf(PRODUCTS_SELL),
        "customers" to listOf(PRODUCTS_SELL),
        "orders" to listOf(PRODUCTS_SELL),
        "expenses" to listOf(EXPENSES),
        "expense_categories" to listOf(EXPENSES),
        "expense_settings" to listOf(EXPENSES),
        "providers" to listOf(EXPENSES),
        "business_debts" to listOf(EXPENSES),
        "commitments" to listOf(EXPENSES),
        "accounts" to listOf(EXPENSES),
        "cash_sessions" to listOf(CASH),
        "debtors" to listOf(CREDIT),
        "debt_details" to listOf(CREDIT),
        "movement_logs" to listOf(HISTORY),
        "loan_budgets" to listOf(LOANS_EXPENSES),
        "loan_expenses" to listOf(LOANS_EXPENSES),
        "loan_expenses_system" to listOf(LOANS_EXPENSES),
        "loan_clients" to listOf(LOANS_MANAGE, LOANS_COLLECT),
        "loans" to listOf(LOANS_MANAGE, LOANS_COLLECT),
        "loan_installments" to listOf(LOANS_COLLECT, LOANS_MANAGE),
        "loan_payments" to listOf(LOANS_COLLECT, LOANS_MANAGE),
        "hotel_bookings" to listOf(HOTEL_FRONTDESK, HOTEL_BOOKINGS),
        "booking_requests" to listOf(HOTEL_FRONTDESK, HOTEL_BOOKINGS),
        "hotel_clients" to listOf(HOTEL_FRONTDESK, HOTEL_GUESTS),
        "hotel_charges" to listOf(HOTEL_FRONTDESK),
        "hotel_payments" to listOf(HOTEL_FRONTDESK),
        "hotel_maintenance" to listOf(HOTEL_MAINTENANCE),
        "hotel_tools" to listOf(HOTEL_TOOLS),
        "hotel_layouts" to listOf(ANY_HOTEL_MEMBER),
        "hotel_room_layouts" to listOf(ANY_HOTEL_MEMBER),
        "collaborators" to null,
        "collaborator_requests" to null,
        "team" to null,
        "team_log" to null,
        "team_activity" to listOf(TEAM_ACTIVITY),
        "team_payroll" to listOf(TEAM_PAYROLL),
        "team_payments" to listOf(TEAM_PAYROLL),
        "private" to null,
    )

    /** ¿Un miembro con estos permisos y negocios puede leer la colección? Pura. */
    fun canReadCollection(collection: String, permissions: Set<String>, businessTypes: Set<String>): Boolean {
        if (!COLLECTION_PERMISSIONS.containsKey(collection)) return true
        val needed = COLLECTION_PERMISSIONS[collection] ?: return false
        return needed.any { p -> if (p == ANY_HOTEL_MEMBER) "HOTEL" in businessTypes else p in permissions }
    }

    /**
     * Claves antiguas de `CollabPermissions` que ya leen las pantallas (HotelHomeFragment,
     * MainActivity, HotelRoomsFragment…) calculadas desde los permisos nuevos. Pura.
     */
    fun legacyFlags(permissions: Set<String>): Map<String, Boolean> {
        fun has(vararg keys: String) = keys.any { it in permissions }
        return mapOf(
            "can_manage_rooms" to has(HOTEL_FRONTDESK, HOTEL_HOUSEKEEPING),
            "can_edit_room_info" to has(HOTEL_ROOMS_EDIT),
            "can_delete_rooms" to has(HOTEL_ROOMS_EDIT),
            "can_manage_bookings" to has(HOTEL_FRONTDESK, HOTEL_BOOKINGS),
            "can_view_history" to has(HOTEL_FRONTDESK, HOTEL_GUESTS),
            "can_manage_failures" to has(HOTEL_MAINTENANCE),
            "can_manage_tools" to has(HOTEL_TOOLS),
            "can_manage_debts" to has(EXPENSES, CREDIT),
            "can_view_metrics" to has(METRICS),
            "can_view_cash" to has(CASH),
            "can_edit_map" to has(HOTEL_MAP),
            "can_manage_inventory" to has(PRODUCTS_CATALOG),
            "can_edit_store_info" to false,
            "can_manage_team" to false,
        )
    }

    /** Nombres de rol de respaldo (si aún no se descargó el catálogo). */
    fun roleLabel(businessType: String, role: String): String = when ("$businessType.$role") {
        "HOTEL.frontdesk" -> "Recepción"
        "HOTEL.housekeeping" -> "Limpieza"
        "HOTEL.maintenance" -> "Mantenimiento"
        "PRODUCTS.seller" -> "Ventas"
        "PRODUCTS.stock" -> "Almacén"
        "LOANS.collector" -> "Cobranza"
        "LOANS.advisor" -> "Asesor"
        else -> when (role) {
            "admin" -> "Administración"
            "finance" -> "Finanzas"
            else -> "Equipo"
        }
    }

    fun businessLabel(businessType: String): String = when (businessType) {
        "HOTEL" -> "Hotel"
        "LOANS" -> "Préstamos"
        "PRODUCTS" -> "Productos"
        else -> "Negocio"
    }
}
