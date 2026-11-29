package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.gomezmart.app.BuildConfig
import com.gomezmart.app.data.AppDatabase
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Agente IA real de Nexi (100% IA, sin respuestas predeterminadas).
 *
 * Canales con conmutación automática:
 * 1. Firebase AI Logic SDK (Vertex AI / Google AI).
 * 2. Cloud Function autenticada `nexiAiProxy` (Vertex AI vía ADC, protegida con Firebase Auth),
 *    que garantiza operación continua incluso ante rechazos de App Check en depuración o APKs locales.
 * 3. Respaldo HTTP directo únicamente si `BuildConfig.GEMINI_API_KEY` está configurado.
 */
object NexiAiAgent {

    private const val TAG = "NexiAiAgent"
    private const val MAX_HISTORY_TURNS = 10
    private const val NEXI_CLOUD_PROXY_URL = "https://us-central1-naxor-9d571.cloudfunctions.net/nexiAiProxy"

    data class ConversationTurn(
        val role: String, // "user" | "model"
        val text: String
    )

    data class AgentAction(
        val type: String = "NONE",
        val roomNumber: String? = null,
        val status: String? = null,
        val guestName: String? = null,
        val guestDoc: String? = null,
        val guestPhone: String? = null,
        val guestOrigin: String? = null,
        val amount: Double? = null,
        val description: String? = null
    )

    data class AgentStructuredOutput(
        val reply: String,
        val mood: String = "NEUTRAL",
        val action: AgentAction = AgentAction()
    )

    private val conversationHistory = mutableListOf<ConversationTurn>()

    @Synchronized
    fun clearHistory() {
        conversationHistory.clear()
    }

    @Synchronized
    private fun getHistorySnapshot(): List<ConversationTurn> = conversationHistory.toList()

    @Synchronized
    private fun appendTurn(userMessage: String, modelReply: String) {
        conversationHistory.add(ConversationTurn("user", userMessage.take(500)))
        conversationHistory.add(ConversationTurn("model", modelReply.take(600)))
        while (conversationHistory.size > MAX_HISTORY_TURNS) {
            conversationHistory.removeAt(0)
        }
    }

    private fun resolveBusinessType(context: Context): String {
        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return when (prefs.getString("business_type", "PRODUCTS")) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }
    }

    /**
     * Procesa la consulta exclusivamente con IA real (cero respuestas predeterminadas).
     * Se adapta automáticamente al sistema activo: HOTEL, PRODUCTS o LOANS.
     */
    suspend fun processQueryWithAi(
        context: Context,
        userMessage: String
    ): NexiHotelBrain.NexiResponse = withContext(Dispatchers.IO) {
        if (!isNetworkAvailable(context)) {
            val offlineMsg = "**Error de conexión con la IA**\n\n" +
                "• **Causa:** Este dispositivo no tiene acceso a internet.\n" +
                "• **Acción:** Verifica Wi-Fi o datos móviles e intenta de nuevo."
            Log.w(TAG, "Sin conexión a internet para consultar IA.")
            return@withContext NexiHotelBrain.NexiResponse(
                message = offlineMsg,
                soundType = NexiHotelBrain.SoundType.ALERT,
                isError = true,
                reactionType = NexiHotelBrain.ReactionType.OFFLINE
            )
        }

        val businessType = resolveBusinessType(context)
        val snapshot = when (businessType) {
            "HOTEL" -> buildHotelSnapshot(context)
            "LOANS" -> buildLoansSnapshot(context)
            else -> buildProductsSnapshot(context)
        }
        val history = getHistorySnapshot()
        val diagnostics = mutableListOf<String>()

        // Canal 1 (Principal — Firebase AI Logic SDK):
        var structured = callFirebaseAiSdk(context, businessType, userMessage, snapshot, history, diagnostics)
        var source = "FirebaseAI"

        // Canal 2 (Respaldo automático autenticado — Cloud Function `nexiAiProxy` vía Vertex AI):
        if (structured == null) {
            structured = callNexiCloudProxyFallback(context, businessType, userMessage, snapshot, history, diagnostics)
            source = "NexiCloudProxy"
        }

        // Canal 3 (Opcional — solo si BuildConfig.GEMINI_API_KEY fue provisto manualmente)
        if (structured == null && BuildConfig.GEMINI_API_KEY.isNotBlank()) {
            structured = callDirectGeminiFallback(context, businessType, userMessage, snapshot, history, diagnostics)
            source = "GeminiDirect"
        }

        if (structured == null) {
            val diagnosticMessage = buildDiagnosticErrorMessage(context, diagnostics)
            Log.e(TAG, "❌ IA falló para '$userMessage'. Diagnóstico:\n${diagnostics.joinToString("\n")}")
            return@withContext NexiHotelBrain.NexiResponse(
                message = diagnosticMessage,
                soundType = NexiHotelBrain.SoundType.ALERT,
                isError = true
            )
        }

        Log.i(TAG, "✅ Respuesta IA real [$businessType] vía $source | action=${structured.action.type}")
        appendTurn(userMessage, structured.reply)

        executeAgentAction(context, businessType, structured)
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun getAppCheckDebugTokenIfAvailable(context: Context): String? {
        if (!BuildConfig.DEBUG) return null
        return try {
            val persistenceKey = FirebaseApp.getInstance().persistenceKey
            val prefs = context.getSharedPreferences(
                "com.google.firebase.appcheck.debug.store.$persistenceKey",
                Context.MODE_PRIVATE
            )
            prefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildDiagnosticErrorMessage(
        context: Context,
        diagnostics: List<String>
    ): String {
        val joined = diagnostics.joinToString("\n")
        val lower = joined.lowercase(Locale.ROOT)
        val projectId = try {
            FirebaseApp.getInstance().options.projectId ?: "naxor-9d571"
        } catch (_: Exception) {
            "naxor-9d571"
        }

        val cause: String
        val solution: String

        when {
            lower.contains("app check") || lower.contains("appcheck") -> {
                val debugToken = getAppCheckDebugTokenIfAvailable(context)
                cause = if (BuildConfig.DEBUG) {
                    "Firebase App Check rechazó el token de depuración de este dispositivo."
                } else {
                    "Firebase App Check (Play Integrity) rechazó la verificación de la app."
                }
                solution = if (debugToken != null) {
                    "En Firebase Console ($projectId) → **App Check → Apps → Administrar tokens de depuración**, agrega este token:\n**$debugToken**"
                } else if (BuildConfig.DEBUG) {
                    "Registra el token de depuración de App Check en Firebase Console ($projectId) o prueba en versión Release."
                } else {
                    "Verifica que la firma SHA-256 de Release esté registrada en Firebase Console ($projectId) y Play Integrity habilitado."
                }
            }

            lower.contains("prepayment") || lower.contains("credits are depleted") ||
                lower.contains("429") || lower.contains("resource_exhausted") ||
                lower.contains("quota") || lower.contains("billing") -> {
                cause = "Créditos prepago agotados o límite de cuota/facturación en Gemini Developer API ($projectId)."
                solution = "Recarga créditos / revisa facturación en **https://ai.studio/projects**, O activa **Vertex AI Gemini API** en Firebase Console ($projectId) → **AI Logic** (usa directamente tu plan Blaze de Firebase)."
            }

            lower.contains("permission_denied") || lower.contains("403") ||
                lower.contains("api has not been used") || lower.contains("not enabled") ||
                lower.contains("firebasevertexai") -> {
                cause = "Permiso denegado / API deshabilitada: la API de Firebase AI Logic no está habilitada en el proyecto **$projectId**."
                solution = "Abre Firebase Console ($projectId) → **AI Logic** y activa **Gemini Developer API** o **Vertex AI Gemini API**."
            }

            lower.contains("404") || lower.contains("not_found") || lower.contains("model") && lower.contains("not found") -> {
                cause = "El modelo solicitado no está disponible para tu proyecto **$projectId** en esa región/backend."
                solution = "Verifica en Firebase Console → AI Logic qué modelos Gemini están activos."
            }

            lower.contains("timeout") || lower.contains("unknownhost") ||
                lower.contains("failed to connect") || lower.contains("unable to resolve host") -> {
                cause = "Tiempo de espera agotado o fallo de red al contactar los servidores de Firebase AI."
                solution = "Comprueba tu conexión a internet o si hay un firewall/VPN bloqueando Google/Firebase."
            }

            lower.contains("parse_error") || lower.contains("empty_response") -> {
                cause = "La IA respondió pero devolvió un formato vacío o inválido."
                solution = "Intenta enviar la consulta nuevamente."
            }

            else -> {
                cause = "No se pudo establecer conexión con Firebase AI Logic ($projectId)."
                solution = "Revisa el detalle técnico abajo para identificar la falla exacta."
            }
        }

        val techLines = if (diagnostics.isEmpty()) {
            "Sin respuesta de ningún canal de IA."
        } else {
            diagnostics.distinct().take(3).joinToString("\n• ")
        }

        return buildString {
            append("**Error de conexión con la IA**\n\n")
            append("• **Causa:** $cause\n")
            append("• **Solución:** $solution\n")
            append("• **Diagnóstico técnico:**\n• $techLines")
        }
    }

    private suspend fun buildHotelSnapshot(context: Context): String {
        val db = AppDatabase.getDatabase(context)
        val now = System.currentTimeMillis()
        val sdf = SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale("es", "PE"))
        val currency = CurrencyManager.getSymbol(context)

        val rooms = db.hotelDao().getAllRoomsOnce()
            .sortedWith(compareBy({ it.floor }, { it.number.toIntOrNull() ?: Int.MAX_VALUE }, { it.number }))
        val bookings = db.hotelDao().getAllBookingsOnce()
        val activeBookingsByRoom = bookings
            .filter { it.status == "CHECKED_IN" }
            .associateBy { it.roomId }

        val pendingMaintenance = try {
            db.hotelDao().getAllMaintenanceReports().first().filter { it.status == "PENDING" }
        } catch (_: Exception) {
            emptyList()
        }

        // Caja de hoy
        val calStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todayPayments = try {
            db.hotelDao().getAllPaymentsFlow().first()
                .filter { it.timestamp >= calStart }
                .sumOf { it.amount }
        } catch (_: Exception) {
            0.0
        }
        val todayExpenses = try {
            db.expenseDao().getExpensesAmountFrom(calStart) ?: 0.0
        } catch (_: Exception) {
            0.0
        }

        val sb = StringBuilder()
        sb.appendLine("Fecha y hora actual: ${sdf.format(Date(now))}")
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Resumen: Total=${rooms.size}, Libres=${rooms.count { it.status == "FREE" }}, " +
                "Ocupadas=${rooms.count { it.status == "OCCUPIED" }}, " +
                "Por limpiar=${rooms.count { it.status == "DIRTY" }}, " +
                "Mantenimiento=${rooms.count { it.status == "MAINTENANCE" }}, " +
                "Reservadas=${rooms.count { it.status == "RESERVED" }}"
        )
        sb.appendLine(
            "Caja hoy: Ingresos=$currency${String.format(Locale.US, "%.2f", todayPayments)}, " +
                "Gastos=$currency${String.format(Locale.US, "%.2f", todayExpenses)}, " +
                "Balance=$currency${String.format(Locale.US, "%.2f", todayPayments - todayExpenses)}"
        )

        if (rooms.isEmpty()) {
            sb.appendLine("Habitaciones: No hay habitaciones registradas aún.")
        } else {
            sb.appendLine("Habitaciones:")
            for (r in rooms.take(45)) {
                val active = activeBookingsByRoom[r.id]
                val baseInfo = "- Hab ${r.number} (Piso ${r.floor}, ${r.type}, $currency${String.format(Locale.US, "%.2f", r.baseRate)}/noche): ${r.status}"
                if (active != null) {
                    val charges = db.hotelDao().getTotalCharges(active.id) ?: 0.0
                    val payments = db.hotelDao().getTotalPayments(active.id) ?: 0.0
                    val totalDue = active.totalAmount + charges
                    val balance = (totalDue - payments).coerceAtLeast(0.0)
                    val overdueTag = if (active.checkOutDate in 1..now) " [SALIDA VENCIDA]" else ""
                    val outText = if (active.checkOutDate > 0) sdf.format(Date(active.checkOutDate)) else "Sin fecha"
                    sb.appendLine(
                        "$baseInfo | Huésped: ${active.guestName} (Doc: ${active.guestDoc}, Tel: ${active.guestPhone.ifBlank { "-" }}) | " +
                            "Salida: $outText$overdueTag | Saldo pendiente: $currency${String.format(Locale.US, "%.2f", balance)}"
                    )
                } else {
                    sb.appendLine(baseInfo)
                }
            }
        }

        if (pendingMaintenance.isNotEmpty()) {
            val roomsById = rooms.associateBy { it.id }
            sb.appendLine("Averías pendientes (${pendingMaintenance.size}):")
            for (m in pendingMaintenance.take(10)) {
                val num = roomsById[m.roomId]?.number ?: "?"
                sb.appendLine("- Hab $num: ${m.description}")
            }
        }

        val monthlyExpenseInfo = buildMonthlyExpensesContext(context, com.gomezmart.app.expenses.ExpenseSystemFilter.HOTEL)
        if (monthlyExpenseInfo.isNotBlank()) {
            sb.appendLine(monthlyExpenseInfo)
        }

        return sb.toString().trim()
    }

    private suspend fun buildProductsSnapshot(context: Context): String {
        val db = AppDatabase.getDatabase(context)
        val now = System.currentTimeMillis()
        val sdf = SimpleDateFormat("dd/MM/yyyy hh:mm a", Locale("es", "PE"))
        val currency = CurrencyManager.getSymbol(context)
        val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val capital = bizPrefs.getFloat("business_capital", 0f).toDouble()

        val calStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val todaySales = try { db.saleDao().getSalesAmountFrom(calStart) } catch (_: Exception) { 0.0 }
        val todayProfit = try { db.saleDao().getProfitFrom(calStart) } catch (_: Exception) { 0.0 }
        val todayExpenses = try { db.expenseDao().getExpensesAmountFrom(calStart) ?: 0.0 } catch (_: Exception) { 0.0 }
        val allProducts = try { db.productDao().allProducts } catch (_: Exception) { emptyList() }
        val outOfStock = try { db.productDao().getAgotados() } catch (_: Exception) { emptyList() }
        val lowStock = try { db.productDao().getPocoStock() } catch (_: Exception) { emptyList() }
        val debtors = try { db.debtorDao().getAllDebtors().filter { it.deudaTotal > 0.0 } } catch (_: Exception) { emptyList() }
        val commitments = try { db.commitmentDao().getActiveCommitmentsOnce() } catch (_: Exception) { emptyList() }
        val todaySalesList = try { db.saleDao().getSalesInRange(calStart, now) } catch (_: Exception) { emptyList() }

        val sb = StringBuilder()
        sb.appendLine("Fecha y hora actual: ${sdf.format(Date(now))}")
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Caja de hoy: Ventas=$currency${String.format(Locale.US, "%.2f", todaySales)} (${todaySalesList.size} ítems vendidos), " +
                "Utilidad=$currency${String.format(Locale.US, "%.2f", todayProfit)}, " +
                "Gastos=$currency${String.format(Locale.US, "%.2f", todayExpenses)}, " +
                "Balance neto=$currency${String.format(Locale.US, "%.2f", todaySales - todayExpenses)}, " +
                "Capital=$currency${String.format(Locale.US, "%.2f", capital)}"
        )
        sb.appendLine(
            "Inventario: Total productos=${allProducts.size}, Agotados=${outOfStock.size}, Bajo stock (1-5)=${lowStock.size}"
        )

        if (outOfStock.isNotEmpty()) {
            sb.appendLine("Agotados (primeros 10): " + outOfStock.take(10).joinToString(", ") { it.nombre })
        }
        if (lowStock.isNotEmpty()) {
            sb.appendLine("Bajo stock (primeros 10): " + lowStock.take(10).joinToString(", ") { "${it.nombre} (${it.stock})" })
        }
        if (debtors.isNotEmpty()) {
            val totalDebt = debtors.sumOf { it.deudaTotal }
            sb.appendLine("Deudores activos (${debtors.size}, total $currency${String.format(Locale.US, "%.2f", totalDebt)}):")
            for (d in debtors.take(10)) {
                sb.appendLine("- ${d.nombre}: $currency${String.format(Locale.US, "%.2f", d.deudaTotal)}")
            }
        } else {
            sb.appendLine("Deudores activos: Ninguno.")
        }
        if (commitments.isNotEmpty()) {
            val totalComm = commitments.sumOf { it.amount }
            sb.appendLine("Compromisos pendientes (${commitments.size}, total $currency${String.format(Locale.US, "%.2f", totalComm)}):")
            for (c in commitments.take(6)) {
                sb.appendLine("- ${c.description}: $currency${String.format(Locale.US, "%.2f", c.amount)}")
            }
        }
        if (allProducts.isNotEmpty()) {
            sb.appendLine("Muestra de catálogo (primeros 15):")
            for (p in allProducts.take(15)) {
                sb.appendLine("- ${p.nombre} (${p.categoria}): stock=${p.stock}, precio=$currency${String.format(Locale.US, "%.2f", p.precioVenta)}")
            }
        }

        val monthlyExpenseInfo = buildMonthlyExpensesContext(context, com.gomezmart.app.expenses.ExpenseSystemFilter.PRODUCTS)
        if (monthlyExpenseInfo.isNotBlank()) {
            sb.appendLine(monthlyExpenseInfo)
        }

        return sb.toString().trim()
    }

    private suspend fun buildLoansSnapshot(context: Context): String {
        val db = AppDatabase.getDatabase(context)
        val now = System.currentTimeMillis()
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale("es", "PE"))
        val currency = CurrencyManager.getSymbol(context)

        val clients = try { db.loanDao().getAllClientsOnce().filter { !it.isDeleted } } catch (_: Exception) { emptyList() }
        val clientsMap = clients.associateBy { it.id }
        val loans = try { db.loanDao().getAllLoansOnce().filter { !it.isDeleted } } catch (_: Exception) { emptyList() }
        val activeLoans = loans.filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        val installments = try { db.loanDao().getAllInstallmentsOnce().filter { !it.isDeleted } } catch (_: Exception) { emptyList() }
        val expenses = try { db.loanDao().getAllLoanExpensesOnce().filter { !it.isDeleted } } catch (_: Exception) { emptyList() }
        val payments = try { db.loanDao().getAllPaymentsOnce().filter { !it.isDeleted } } catch (_: Exception) { emptyList() }
        val budget = try { db.loanDao().getLatestBudgetOnce()?.takeIf { !it.isDeleted } } catch (_: Exception) { null }

        val calEndToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
        }.timeInMillis
        val calStartToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        var outstandingBalance = 0.0
        var estimatedProfit = 0.0
        var interestCollected = 0.0
        val capitalLentBusiness = activeLoans.filter { !it.isPersonal }.sumOf { it.amount }
        val capitalLentPersonal = activeLoans.filter { it.isPersonal }.sumOf { it.amount }
        val totalLateFees = payments.sumOf { it.lateFeeAmount }
        val businessExpenses = expenses.filter { !it.isPersonal }.sumOf { it.amount }

        val activeLoanSummaries = mutableListOf<String>()
        val activeLoanIds = activeLoans.map { it.id }.toSet()

        for (loan in activeLoans) {
            val loanInsts = installments.filter { it.loanId == loan.id }
            val totalPaid = loanInsts.sumOf { it.amountPaid }
            val totalToPay = loan.totalToPay
            val interestRatio = if (totalToPay > 0.0) (totalToPay - loan.amount) / totalToPay else 0.0
            val capitalPaid = totalPaid * (1.0 - interestRatio)
            val interestPaid = totalPaid * interestRatio
            val remCapital = (loan.amount - capitalPaid).coerceAtLeast(0.0)
            val remInterest = ((totalToPay - loan.amount) - interestPaid).coerceAtLeast(0.0)
            val remTotal = remCapital + remInterest

            estimatedProfit += remInterest
            outstandingBalance += remTotal
            interestCollected += interestPaid

            val clientName = clientsMap[loan.clientId]?.name ?: "Cliente"
            val overdueCount = loanInsts.count { it.status != "PAID" && it.dueDate in 1 until calStartToday }
            val tag = if (overdueCount > 0) " [ATRASADO: $overdueCount cuotas]" else ""
            activeLoanSummaries.add(
                "- $clientName: prestado=$currency${String.format(Locale.US, "%.2f", loan.amount)}, " +
                    "saldo pendiente=$currency${String.format(Locale.US, "%.2f", remTotal)}, freq=${loan.frequency}$tag"
            )
        }

        val netProfit = interestCollected + totalLateFees - businessExpenses
        val pendingInstallments = installments.filter { it.loanId in activeLoanIds && it.status != "PAID" }
        val overdueInsts = pendingInstallments.filter { it.dueDate in 1 until calStartToday }
        val todayDueInsts = pendingInstallments.filter { it.dueDate in calStartToday..calEndToday }
        val loansById = loans.associateBy { it.id }

        val sb = StringBuilder()
        sb.appendLine("Fecha actual: ${sdf.format(Date(now))}")
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Resumen Cartera: Clientes=${clients.size}, Préstamos activos=${activeLoans.size}, " +
                "Capital prestado negocio=$currency${String.format(Locale.US, "%.2f", capitalLentBusiness)}, " +
                "Capital personal=$currency${String.format(Locale.US, "%.2f", capitalLentPersonal)}, " +
                "Saldo total por cobrar=$currency${String.format(Locale.US, "%.2f", outstandingBalance)}, " +
                "Ganancia estimada=$currency${String.format(Locale.US, "%.2f", estimatedProfit)}, " +
                "Ganancia neta obtenida=$currency${String.format(Locale.US, "%.2f", netProfit)}, " +
                "Gastos negocio=$currency${String.format(Locale.US, "%.2f", businessExpenses)}"
        )
        if (budget != null) {
            sb.appendLine("Presupuesto (${budget.period}): Base=$currency${String.format(Locale.US, "%.2f", budget.amount)}")
        }
        val monthlyExpenseInfo = buildMonthlyExpensesContext(context, com.gomezmart.app.expenses.ExpenseSystemFilter.LOANS)
        if (monthlyExpenseInfo.isNotBlank()) {
            sb.appendLine(monthlyExpenseInfo)
        }
        sb.appendLine("Cobros de hoy: ${todayDueInsts.size} cuotas | Cuotas atrasadas: ${overdueInsts.size}")

        if (todayDueInsts.isNotEmpty()) {
            sb.appendLine("A cobrar hoy (primeros 10):")
            for (inst in todayDueInsts.take(10)) {
                val clientName = loansById[inst.loanId]?.let { clientsMap[it.clientId]?.name } ?: "Cliente"
                val rem = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
                sb.appendLine("- $clientName: cuota #${inst.installmentNumber} por $currency${String.format(Locale.US, "%.2f", rem)}")
            }
        }
        if (overdueInsts.isNotEmpty()) {
            sb.appendLine("Cuotas vencidas/atrasadas (primeras 10):")
            for (inst in overdueInsts.take(10)) {
                val clientName = loansById[inst.loanId]?.let { clientsMap[it.clientId]?.name } ?: "Cliente"
                val rem = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
                sb.appendLine("- $clientName: cuota #${inst.installmentNumber} venció ${sdf.format(Date(inst.dueDate))} ($currency${String.format(Locale.US, "%.2f", rem)})")
            }
        }
        if (activeLoanSummaries.isNotEmpty()) {
            sb.appendLine("Préstamos activos (primeros 20):")
            activeLoanSummaries.take(20).forEach { sb.appendLine(it) }
        } else {
            sb.appendLine("Préstamos activos: Ninguno registrado aún.")
        }

        return sb.toString().trim()
    }

    private suspend fun buildMonthlyExpensesContext(
        context: Context,
        systemFilter: com.gomezmart.app.expenses.ExpenseSystemFilter
    ): String {
        return try {
            val repo = com.gomezmart.app.expenses.UnifiedExpenseRepository(context)
            val allItems = repo.getAllUnifiedExpenses()
            val currency = CurrencyManager.getSymbol(context)
            val now = System.currentTimeMillis()
            val globalBudget = repo.getGlobalMonthlyBudget(systemFilter)
            val catBudgets = repo.getCategoryBudgetsMap()

            val snap = com.gomezmart.app.expenses.ExpenseAnalyticsEngine.computeSnapshot(
                allItems = allItems,
                systemFilter = systemFilter,
                scopeFilter = com.gomezmart.app.expenses.ExpenseScopeFilter.ALL,
                periodFilter = com.gomezmart.app.expenses.ExpensePeriodFilter.MONTH,
                anchorTimeMs = now,
                searchQuery = "",
                globalMonthlyBudget = globalBudget,
                categoryBudgets = catBudgets,
                nowMs = now
            )
            val mixedSnap = com.gomezmart.app.expenses.ExpenseAnalyticsEngine.computeSnapshot(
                allItems = allItems,
                systemFilter = com.gomezmart.app.expenses.ExpenseSystemFilter.ALL,
                scopeFilter = com.gomezmart.app.expenses.ExpenseScopeFilter.ALL,
                periodFilter = com.gomezmart.app.expenses.ExpensePeriodFilter.MONTH,
                anchorTimeMs = now,
                searchQuery = "",
                globalMonthlyBudget = repo.getGlobalMonthlyBudget(com.gomezmart.app.expenses.ExpenseSystemFilter.ALL),
                categoryBudgets = catBudgets,
                nowMs = now
            )

            val sb = StringBuilder()
            sb.append(
                "Gastos del mes actual (${systemFilter.label}): Total=$currency${String.format(Locale.US, "%.2f", snap.totalSpent)} " +
                    "(Negocio=$currency${String.format(Locale.US, "%.2f", snap.businessSpent)}, " +
                    "Personal=$currency${String.format(Locale.US, "%.2f", snap.personalSpent)}, " +
                    "Pendientes=${snap.pendingCount})"
            )
            if (snap.globalBudgetStatus.limit > 0.0) {
                val rem = snap.globalBudgetStatus.remaining
                sb.append(
                    " | Presupuesto mensual=$currency${String.format(Locale.US, "%.2f", snap.globalBudgetStatus.limit)} " +
                        "(usado=${snap.globalBudgetStatus.percentUsed.toInt()}%, " +
                        "restante=$currency${String.format(Locale.US, "%.2f", rem)})"
                )
            }
            if (mixedSnap.totalSpent > snap.totalSpent + 0.01) {
                sb.append(" | Total mezclado todos los sistemas=$currency${String.format(Locale.US, "%.2f", mixedSnap.totalSpent)}")
            }
            if (snap.categorySummaries.isNotEmpty()) {
                val topCats = snap.categorySummaries.take(5).joinToString(", ") { c ->
                    "${c.category}=$currency${String.format(Locale.US, "%.2f", c.totalAmount)} (${c.percentage.toInt()}%)"
                }
                sb.append("\nTop categorías de gasto del mes: $topCats")
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private suspend fun callFirebaseAiSdk(
        context: Context,
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>,
        diagnostics: MutableList<String>
    ): AgentStructuredOutput? {
        val prompt = buildFullJsonPrompt(businessType, userMessage, snapshot, history)
        val genConfig = com.google.firebase.ai.type.generationConfig {
            maxOutputTokens = 650
        }
        // Prioridad: Vertex AI / Agent Platform en ubicación "global" (requerido para Gemini 3.x / 4.x en plan Blaze).
        val backends = listOf(
            "agentPlatform/global" to GenerativeBackend.agentPlatform("global"),
            "googleAI" to GenerativeBackend.googleAI()
        )
        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context)
        val models = buildList {
            if (remoteModel.isNotBlank()) add(remoteModel)
            listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen").forEach {
                if (it !in this) add(it)
            }
        }
        for ((backendName, backend) in backends) {
            for (modelName in models) {
                try {
                    val genModel = Firebase.ai(backend = backend).generativeModel(
                        modelName = modelName,
                        generationConfig = genConfig
                    )
                    val res = withTimeoutOrNull(14000L) {
                        genModel.generateContent(prompt)
                    }
                    if (res == null) {
                        val msg = "FirebaseAI [$backendName/$modelName]: Timeout (>14s)"
                        Log.w(TAG, msg)
                        diagnostics.add(msg)
                        continue
                    }
                    val text = res.text
                    if (text.isNullOrBlank()) {
                        val msg = "FirebaseAI [$backendName/$modelName]: EMPTY_RESPONSE"
                        Log.w(TAG, msg)
                        diagnostics.add(msg)
                        continue
                    }
                    val parsed = parseAgentJson(text)
                    if (parsed != null) return parsed
                    diagnostics.add("FirebaseAI [$backendName/$modelName]: PARSE_ERROR (${text.take(80)})")
                } catch (e: Exception) {
                    val causeMsg = e.cause?.message?.takeIf { it != e.message }?.let { " | cause: $it" } ?: ""
                    val rawMsg = "${e.javaClass.simpleName}: ${e.message ?: "sin detalle"}$causeMsg"
                    val entry = "FirebaseAI [$backendName/$modelName]: ${rawMsg.take(220)}"
                    Log.w(TAG, entry)
                    diagnostics.add(entry)
                    // Si falla por App Check inválido, saltar inmediatamente al respaldo autenticado Cloud Proxy
                    if (rawMsg.contains("App Check", ignoreCase = true) ||
                        rawMsg.contains("AppCheck", ignoreCase = true)
                    ) {
                        return null
                    }
                    // Si este backend está deshabilitado o sin créditos, pasar al siguiente backend sin repetir modelos
                    if (rawMsg.contains("ServiceDisabled", ignoreCase = true) ||
                        rawMsg.contains("has not been used", ignoreCase = true) ||
                        rawMsg.contains("prepayment", ignoreCase = true) ||
                        rawMsg.contains("credits are depleted", ignoreCase = true)
                    ) {
                        break
                    }
                }
            }
        }
        return null
    }

    /**
     * Invoca la Cloud Function autenticada `nexiAiProxy` (Vertex AI vía ADC en el servidor).
     * Reutilizable tanto por [NexiAiAgent] como por [GeminiHelper].
     */
    internal suspend fun callCloudAiProxy(
        prompt: String,
        preferredModel: String? = null,
        maxOutputTokens: Int = 650,
        temperature: Double = 0.3,
        diagnostics: MutableList<String>? = null
    ): String? = withContext(Dispatchers.IO) {
        val currentUser = try {
            FirebaseAuth.getInstance().currentUser
        } catch (_: Exception) {
            null
        }
        if (currentUser == null) {
            diagnostics?.add("NexiCloudProxy: Usuario sin sesión Firebase Auth activa")
            return@withContext null
        }

        val idToken = try {
            withTimeoutOrNull(6000L) { currentUser.getIdToken(false).await()?.token }
        } catch (e: Exception) {
            diagnostics?.add("NexiCloudProxy: Error obteniendo ID Token (${e.message?.take(120)})")
            null
        }
        if (idToken.isNullOrBlank()) {
            diagnostics?.add("NexiCloudProxy: ID Token de Firebase vacío")
            return@withContext null
        }

        var connection: HttpURLConnection? = null
        try {
            val url = URL(NEXI_CLOUD_PROXY_URL)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $idToken")
            }

            val payload = JSONObject().apply {
                put("prompt", prompt)
                if (!preferredModel.isNullOrBlank()) put("preferredModel", preferredModel)
                put("maxOutputTokens", maxOutputTokens)
                put("temperature", temperature)
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val rawBody = if (code in 200..299) {
                connection.inputStream.bufferedReader().use { it.readText() }
            } else {
                connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            }

            if (code !in 200..299) {
                val entry = "NexiCloudProxy: HTTP $code ${rawBody.take(180)}"
                Log.w(TAG, entry)
                diagnostics?.add(entry)
                return@withContext null
            }

            val json = JSONObject(rawBody)
            if (!json.optBoolean("ok", false)) {
                val err = json.optString("error", "error desconocido")
                diagnostics?.add("NexiCloudProxy: $err")
                return@withContext null
            }
            val text = json.optString("text", "").trim()
            if (text.isBlank()) {
                diagnostics?.add("NexiCloudProxy: EMPTY_RESPONSE")
                null
            } else {
                Log.i(TAG, "✅ Respuesta OK vía NexiCloudProxy (${json.optString("model", "vertex")})")
                text
            }
        } catch (e: Exception) {
            val entry = "NexiCloudProxy: ${e.javaClass.simpleName}: ${(e.message ?: "sin detalle").take(180)}"
            Log.w(TAG, entry)
            diagnostics?.add(entry)
            null
        } finally {
            connection?.disconnect()
        }
    }

    private suspend fun callNexiCloudProxyFallback(
        context: Context,
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>,
        diagnostics: MutableList<String>
    ): AgentStructuredOutput? {
        val prompt = buildFullJsonPrompt(businessType, userMessage, snapshot, history)
        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context).takeIf { it.isNotBlank() }
        val text = callCloudAiProxy(
            prompt = prompt,
            preferredModel = remoteModel,
            maxOutputTokens = 650,
            temperature = 0.25,
            diagnostics = diagnostics
        ) ?: return null

        val parsed = parseAgentJson(text)
        if (parsed == null) {
            diagnostics.add("NexiCloudProxy: PARSE_ERROR (${text.take(80)})")
        }
        return parsed
    }

    private suspend fun callDirectGeminiFallback(
        context: Context,
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>,
        diagnostics: MutableList<String>
    ): AgentStructuredOutput? {
        val prompt = buildFullJsonPrompt(businessType, userMessage, snapshot, history)
        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context)
        val models = buildList {
            if (remoteModel.isNotBlank()) add(remoteModel)
            listOf(GeminiHelper.PRIMARY_MODEL, "gemini-4-hydrogen").forEach {
                if (it !in this) add(it)
            }
        }
        for (modelName in models) {
            try {
                val text = GeminiDirectClient.generate(
                    context = context,
                    model = modelName,
                    prompt = prompt,
                    timeoutMs = 12000
                )
                if (!text.isNullOrBlank()) {
                    val parsed = parseAgentJson(text)
                    if (parsed != null) return parsed
                    diagnostics.add("GeminiDirect [$modelName]: PARSE_ERROR")
                } else {
                    diagnostics.add("GeminiDirect [$modelName]: EMPTY_RESPONSE")
                }
            } catch (e: Exception) {
                val entry = "GeminiDirect [$modelName]: ${e.javaClass.simpleName}: ${(e.message ?: "sin detalle").take(180)}"
                Log.w(TAG, entry)
                diagnostics.add(entry)
            }
        }
        return null
    }

    private fun buildFullJsonPrompt(
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>
    ): String {
        val roleAndPublishGuide = """
CONOCIMIENTO OFICIAL SOBRE ROLES Y PUBLICACIÓN EN GOMEZMART (úsalos si el usuario pregunta cómo funciona su rol, por qué aparece como Comprador o cómo publicar su negocio):
1. Gestión privada: El usuario puede registrar productos, habitaciones, préstamos o clientes de forma privada para su uso personal; mientras no publique su página, su perfil público sigue siendo **Comprador** y nadie ve una tienda vacía.
2. Borrador sin prisa: Puede diseñar su página con fotos, logo y descripción poco a poco en modo privado antes de lanzarla.
3. Publicar en el Mercado: Recién al activar y publicar su negocio en el Mercado, su perfil público recibe automáticamente el rol **Dueño de <Negocio>** y el botón de tienda aparece visible para clientes. Si la pausa temporalmente, su perfil vuelve a **Comprador** y al republicarla recupera el rol de **Dueño**.
        """.trimIndent()

        val historyBlock = if (history.isEmpty()) {
            "Sin historial previo."
        } else {
            history.joinToString("\n") { turn ->
                val label = if (turn.role == "user") "Usuario" else "Nexi"
                "$label: ${turn.text}"
            }
        }

        if (businessType == "PRODUCTS") {
            return """
Eres Nexi, asistente rápido de ventas, inventario y finanzas de tienda/negocio en Nexur / GoMezMart.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para lectura rápida en mostrador.
- Ve directo al grano: SIN introducciones de relleno ("Claro que sí", "Con mucho gusto", "Según tus datos...").
- Usa **negritas** solo en datos clave (montos, productos, deudores o estados).
- SOLO extiéndete un poco más si el usuario pide explícitamente un detalle completo, una lista larga o redactar un mensaje.
- Usa EXCLUSIVAMENTE los datos reales del negocio; nunca inventes información.

$roleAndPublishGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | REGISTER_EXPENSE | OPEN_SALES | OPEN_CASHBOX | OPEN_EXPENSES | OPEN_DEBTORS | OPEN_DELIVERIES | OPEN_HISTORY | OPEN_COMMITMENTS",
    "amount": null,
    "description": null
  }
}

Reglas de acciones:
- "NONE": consultas de ventas, utilidad, stock, deudores, análisis o redacción.
- "REGISTER_EXPENSE": anotar un gasto del negocio (requiere amount > 0 y description).
- "OPEN_SALES": abrir pantalla para realizar venta.
- "OPEN_CASHBOX": abrir Caja / arqueo.
- "OPEN_EXPENSES": abrir pantalla de Gastos.
- "OPEN_DEBTORS": abrir pantalla de Deudores / fiados.
- "OPEN_DELIVERIES": abrir pantalla de Delivery / pedidos.
- "OPEN_HISTORY": abrir Historial de ventas.
- "OPEN_COMMITMENTS": abrir Compromisos y pagos.

HISTORIAL RECIENTE:
$historyBlock

ESTADO ACTUAL DEL NEGOCIO:
$snapshot

MENSAJE DEL USUARIO:
$userMessage
            """.trimIndent()
        }

        if (businessType == "LOANS") {
            return """
Eres Nexi, asistente rápido de gestión de préstamos, cobranzas y finanzas en Nexur / GoMezMart.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para consulta rápida.
- Ve directo al grano: SIN introducciones de relleno ("Claro que sí", "Con mucho gusto", "Según tu cartera...").
- Usa **negritas** solo en datos clave (clientes, montos, cuotas o saldos).
- SOLO extiéndete un poco más si el usuario pide explícitamente una lista detallada o redactar un recordatorio de cobro por WhatsApp.
- Usa EXCLUSIVAMENTE los datos reales de la cartera; nunca inventes información.

$roleAndPublishGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | REGISTER_LOAN_EXPENSE | OPEN_COLLECTIONS | OPEN_NEW_LOAN | OPEN_LOAN_EXPENSES | OPEN_ACCOUNTS | OPEN_REORGANIZATION | OPEN_MOVEMENTS | OPEN_COMMITMENTS",
    "amount": null,
    "description": null
  }
}

Reglas de acciones:
- "NONE": consultas de cartera, saldo por cobrar, ganancias, clientes atrasados, cobros de hoy o redacción de recordatorios.
- "REGISTER_LOAN_EXPENSE": anotar un gasto operativo del negocio de préstamos (requiere amount > 0 y description).
- "OPEN_COLLECTIONS": abrir lista de Cobros de hoy ("¿A quién cobramos hoy?").
- "OPEN_NEW_LOAN": abrir registro de nuevo préstamo.
- "OPEN_LOAN_EXPENSES": abrir historial de gastos de préstamos.
- "OPEN_ACCOUNTS": abrir Mis Cuentas / bancos.
- "OPEN_REORGANIZATION": abrir Reorganizar cuotas y mora.
- "OPEN_MOVEMENTS": abrir Historial de movimientos.
- "OPEN_COMMITMENTS": abrir Fechas y compromisos.

HISTORIAL RECIENTE:
$historyBlock

ESTADO ACTUAL DE LA CARTERA DE PRÉSTAMOS:
$snapshot

MENSAJE DEL USUARIO:
$userMessage
            """.trimIndent()
        }

        return """
Eres Nexi, asistente rápido de recepción hotelera en Nexur / GoMezMart.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para lectura rápida en mostrador.
- Ve directo al grano: SIN introducciones de relleno ("Claro que sí", "Con mucho gusto", "Según los datos del hotel...").
- Usa **negritas** solo en datos clave (número de habitación, huésped, monto o estado).
- SOLO extiéndete un poco más si el usuario pide explícitamente un detalle completo, una lista larga o redactar un mensaje.
- Usa EXCLUSIVAMENTE los datos reales del hotel; nunca inventes información.

$roleAndPublishGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | OPEN_ROOM | START_CHECK_IN | UPDATE_ROOM_STATUS | ADD_CHARGE | REGISTER_EXPENSE | OPEN_EXPENSES | REPORT_MAINTENANCE | OPEN_BOOKINGS | OPEN_MAINTENANCE",
    "roomNumber": null,
    "status": null,
    "guestName": null,
    "guestDoc": null,
    "guestPhone": null,
    "guestOrigin": null,
    "amount": null,
    "description": null
  }
}

Reglas de acciones:
- "NONE": consultas, análisis, redacción o cuando falte algún dato obligatorio.
- "OPEN_ROOM": abrir la cuenta/gestión de una habitación ocupada (requiere roomNumber).
- "START_CHECK_IN": abrir el check-in de una habitación libre (roomNumber y opcionalmente guestName, guestDoc, guestPhone, guestOrigin).
- "UPDATE_ROOM_STATUS": cambiar estado a "FREE", "DIRTY" o "MAINTENANCE" (requiere roomNumber y status).
- "ADD_CHARGE": cargar consumo extra a habitación ocupada (requiere roomNumber, amount > 0, description).
- "REGISTER_EXPENSE": anotar gasto de caja (requiere amount > 0, description).
- "OPEN_EXPENSES": abrir Centro de Gastos del hotel.
- "REPORT_MAINTENANCE": reportar avería (requiere roomNumber, description).
- "OPEN_BOOKINGS" / "OPEN_MAINTENANCE": abrir esa pantalla.

HISTORIAL RECIENTE:
$historyBlock

ESTADO ACTUAL DEL HOTEL:
$snapshot

MENSAJE DEL USUARIO:
$userMessage
        """.trimIndent()
    }

    private fun parseAgentJson(raw: String): AgentStructuredOutput? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val startIdx = cleaned.indexOf('{')
        val endIdx = cleaned.lastIndexOf('}')
        if (startIdx == -1 || endIdx <= startIdx) {
            // Si la IA devolvió texto natural limpio sin JSON, usarlo igual como respuesta real
            return if (cleaned.isNotBlank()) AgentStructuredOutput(reply = cleaned) else null
        }

        return try {
            val obj = JSONObject(cleaned.substring(startIdx, endIdx + 1))
            val reply = obj.optString("reply", "").trim()
            if (reply.isBlank()) return null

            val mood = obj.optString("mood", "NEUTRAL").uppercase(Locale.ROOT)
            val actionObj = obj.optJSONObject("action")
            val action = if (actionObj != null) {
                AgentAction(
                    type = actionObj.optString("type", "NONE").uppercase(Locale.ROOT),
                    roomNumber = actionObj.optStringOrNull("roomNumber"),
                    status = actionObj.optStringOrNull("status")?.uppercase(Locale.ROOT),
                    guestName = actionObj.optStringOrNull("guestName"),
                    guestDoc = actionObj.optStringOrNull("guestDoc"),
                    guestPhone = actionObj.optStringOrNull("guestPhone"),
                    guestOrigin = actionObj.optStringOrNull("guestOrigin"),
                    amount = if (actionObj.has("amount") && !actionObj.isNull("amount")) actionObj.optDouble("amount").takeIf { !it.isNaN() } else null,
                    description = actionObj.optStringOrNull("description")
                )
            } else {
                AgentAction()
            }

            AgentStructuredOutput(reply = reply, mood = mood, action = action)
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo parsear JSON del agente: ${e.message}")
            null
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = optString(key, "").trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) null else v
    }

    private suspend fun executeAgentAction(
        context: Context,
        businessType: String,
        output: AgentStructuredOutput
    ): NexiHotelBrain.NexiResponse {
        val defaultSound = when (output.mood) {
            "HAPPY" -> NexiHotelBrain.SoundType.SUCCESS
            "ALERT" -> NexiHotelBrain.SoundType.ALERT
            else -> NexiHotelBrain.SoundType.POP
        }

        val action = output.action
        val db = AppDatabase.getDatabase(context)

        if (businessType == "PRODUCTS") {
            return when (action.type) {
                "REGISTER_EXPENSE" -> {
                    val amount = action.amount ?: 0.0
                    val desc = action.description ?: "Gasto operativo"
                    if (amount > 0.0) {
                        val exec = NexiHotelBrain.registerExpense(
                            context = context,
                            amount = amount,
                            concept = desc,
                            category = "Negocio",
                            businessSystem = "PRODUCTS"
                        )
                        if (exec.actionCompleted) {
                            NexiHotelBrain.NexiResponse(
                                message = output.reply,
                                soundType = NexiHotelBrain.SoundType.SUCCESS,
                                actionCompleted = true,
                                reactionType = NexiHotelBrain.ReactionType.MONEY
                            )
                        } else exec
                    } else {
                        NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                    }
                }
                "OPEN_SALES" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.VentasActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_CASHBOX" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.CajaActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_EXPENSES" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = com.gomezmart.app.GastosActivity.createIntent(
                        context,
                        com.gomezmart.app.expenses.ExpenseSystemContext.PRODUCTS
                    ),
                    actionCompleted = true
                )
                "OPEN_DEBTORS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.DeudoresActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_DELIVERIES" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.DeliveriesActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_HISTORY" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.SalesHistoryActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_COMMITMENTS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.CommitmentsActivity::class.java),
                    actionCompleted = true
                )
                else -> {
                    val replyLower = output.reply.lowercase()
                    val inferredReaction = when {
                        output.mood == "ALERT" && (replyLower.contains("agotad") || replyLower.contains("deuda") || replyLower.contains("vencid")) ->
                            NexiHotelBrain.ReactionType.URGENT
                        replyLower.contains("venta") || replyLower.contains("utilidad") || replyLower.contains("ganancia") ->
                            NexiHotelBrain.ReactionType.MONEY
                        else -> NexiHotelBrain.ReactionType.NONE
                    }
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = defaultSound,
                        reactionType = inferredReaction
                    )
                }
            }
        }

        if (businessType == "LOANS") {
            return when (action.type) {
                "REGISTER_LOAN_EXPENSE" -> {
                    val amount = action.amount ?: 0.0
                    val desc = action.description?.trim().takeUnless { it.isNullOrEmpty() } ?: "Gasto operativo"
                    if (amount > 0.0) {
                        val expense = com.gomezmart.app.data.LoanExpenseEntity(
                            concept = desc,
                            category = "Operativo",
                            amount = amount,
                            timestamp = System.currentTimeMillis(),
                            isPersonal = false
                        )
                        db.loanDao().insertExpense(expense)
                        try {
                            val sm = com.gomezmart.app.SyncManager(context.applicationContext)
                            val log = com.gomezmart.app.data.MovementLogEntity(
                                type = "EXPENSE_QUICK",
                                title = "Gasto Registrado por Nexi",
                                description = "Operativo: $desc",
                                value = "${CurrencyManager.getPrefix(context)}${String.format(Locale.US, "%.2f", amount)}",
                                colorHex = "#DC2626",
                                iconRes = android.R.drawable.ic_menu_send
                            )
                            db.movementLogDao().insert(log)
                            sm.syncLogToCloud(log)
                            sm.syncLoanExpenseToCloud(expense)
                            sm.scheduleOfflineSync()
                        } catch (_: Exception) {}
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.SUCCESS,
                            actionCompleted = true,
                            reactionType = NexiHotelBrain.ReactionType.MONEY
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                    }
                }
                "OPEN_COLLECTIONS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity"),
                    actionCompleted = true
                )
                "OPEN_NEW_LOAN" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.AddLoanActivity"),
                    actionCompleted = true
                )
                "OPEN_LOAN_EXPENSES" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = com.gomezmart.app.GastosActivity.createIntent(
                        context,
                        com.gomezmart.app.expenses.ExpenseSystemContext.LOANS
                    ),
                    actionCompleted = true
                )
                "OPEN_ACCOUNTS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.AccountsActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_REORGANIZATION" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.FinancialReorganizationActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_MOVEMENTS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.MovementsActivity::class.java),
                    actionCompleted = true
                )
                "OPEN_COMMITMENTS" -> NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = Intent(context, com.gomezmart.app.CommitmentsActivity::class.java),
                    actionCompleted = true
                )
                else -> {
                    val replyLower = output.reply.lowercase()
                    val inferredReaction = when {
                        output.mood == "ALERT" && (replyLower.contains("atras") || replyLower.contains("vencid") || replyLower.contains("mora")) ->
                            NexiHotelBrain.ReactionType.URGENT
                        replyLower.contains("cobrad") || replyLower.contains("ganancia") || replyLower.contains("inter") ->
                            NexiHotelBrain.ReactionType.MONEY
                        else -> NexiHotelBrain.ReactionType.NONE
                    }
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = defaultSound,
                        reactionType = inferredReaction
                    )
                }
            }
        }

        return when (action.type) {
            "OPEN_ROOM" -> {
                val roomNum = action.roomNumber
                val room = if (!roomNum.isNullOrBlank()) db.hotelDao().getRoomByNumber(roomNum) else null
                if (room != null) {
                    val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity").apply {
                        putExtra("ROOM_ID", room.id)
                        putExtra("ROOM_NUMBER", room.number)
                    }
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = NexiHotelBrain.SoundType.SUCCESS,
                        navigationIntent = intent,
                        actionCompleted = true
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "START_CHECK_IN" -> {
                val room = if (!action.roomNumber.isNullOrBlank()) {
                    db.hotelDao().getRoomByNumber(action.roomNumber)
                } else {
                    db.hotelDao().getAllRoomsOnce().firstOrNull { it.status == "FREE" }
                }
                if (room != null && room.status != "OCCUPIED") {
                    val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity").apply {
                        putExtra("ROOM_ID", room.id)
                        putExtra("ROOM_NUMBER", room.number)
                        putExtra("BASE_RATE", room.baseRate)
                        action.guestName?.let { putExtra("GUEST_NAME", it) }
                        action.guestDoc?.let { putExtra("GUEST_DOC", it) }
                        action.guestPhone?.let { putExtra("GUEST_PHONE", it) }
                        action.guestOrigin?.let { putExtra("GUEST_ORIGIN", it) }
                    }
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = NexiHotelBrain.SoundType.SUCCESS,
                        navigationIntent = intent,
                        actionCompleted = true,
                        reactionType = NexiHotelBrain.ReactionType.MONEY
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "UPDATE_ROOM_STATUS" -> {
                val roomNum = action.roomNumber
                val newStatus = action.status
                if (!roomNum.isNullOrBlank() && newStatus in setOf("FREE", "DIRTY", "MAINTENANCE")) {
                    val exec = NexiHotelBrain.updateRoomStatusByNumber(context, roomNum, newStatus!!)
                    if (exec.actionCompleted) {
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.SUCCESS,
                            actionCompleted = true,
                            reactionType = if (newStatus == "FREE") NexiHotelBrain.ReactionType.CLEAN else NexiHotelBrain.ReactionType.NONE
                        )
                    } else {
                        exec
                    }
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "ADD_CHARGE" -> {
                val roomNum = action.roomNumber
                val amount = action.amount ?: 0.0
                val desc = action.description ?: "Consumo extra"
                if (!roomNum.isNullOrBlank() && amount > 0.0) {
                    val exec = NexiHotelBrain.addExtraChargeToRoom(context, roomNum, desc, amount)
                    if (exec.actionCompleted) {
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.SUCCESS,
                            actionCompleted = true,
                            reactionType = NexiHotelBrain.ReactionType.MONEY
                        )
                    } else {
                        exec
                    }
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "REGISTER_EXPENSE" -> {
                val amount = action.amount ?: 0.0
                val desc = action.description ?: "Gasto operativo de hotel"
                if (amount > 0.0) {
                    val exec = NexiHotelBrain.registerExpense(
                        context = context,
                        amount = amount,
                        concept = desc,
                        category = "Hotel",
                        businessSystem = "HOTEL"
                    )
                    if (exec.actionCompleted) {
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.SUCCESS,
                            actionCompleted = true,
                            reactionType = NexiHotelBrain.ReactionType.MONEY
                        )
                    } else {
                        exec
                    }
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "OPEN_EXPENSES" -> NexiHotelBrain.NexiResponse(
                message = output.reply,
                soundType = NexiHotelBrain.SoundType.SUCCESS,
                navigationIntent = com.gomezmart.app.GastosActivity.createIntent(
                    context,
                    com.gomezmart.app.expenses.ExpenseSystemContext.HOTEL
                ),
                actionCompleted = true
            )

            "REPORT_MAINTENANCE" -> {
                val roomNum = action.roomNumber
                val desc = action.description ?: "Avería reportada"
                if (!roomNum.isNullOrBlank()) {
                    val exec = NexiHotelBrain.reportMaintenance(context, roomNum, desc)
                    if (exec.actionCompleted) {
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.ALERT,
                            actionCompleted = true,
                            reactionType = NexiHotelBrain.ReactionType.URGENT
                        )
                    } else {
                        exec
                    }
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "OPEN_BOOKINGS" -> {
                val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelBookingsActivity")
                NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = intent,
                    actionCompleted = true
                )
            }

            "OPEN_MAINTENANCE" -> {
                val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity")
                NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    navigationIntent = intent,
                    actionCompleted = true
                )
            }

            else -> {
                val rooms = try { db.hotelDao().getAllRoomsOnce() } catch (_: Exception) { emptyList() }
                val isFullHotel = rooms.isNotEmpty() && rooms.all { it.status == "OCCUPIED" }
                val replyLower = output.reply.lowercase()
                val inferredReaction = when {
                    isFullHotel && (replyLower.contains("100%") || replyLower.contains("lleno") || replyLower.contains("ocupad")) ->
                        NexiHotelBrain.ReactionType.FULL_HOTEL
                    output.mood == "ALERT" && (replyLower.contains("vencid") || replyLower.contains("salida") || replyLower.contains("atras")) ->
                        NexiHotelBrain.ReactionType.URGENT
                    replyLower.contains("s/") && (replyLower.contains("ingreso") || replyLower.contains("ganancia") || replyLower.contains("cobrad")) ->
                        NexiHotelBrain.ReactionType.MONEY
                    else -> NexiHotelBrain.ReactionType.NONE
                }
                NexiHotelBrain.NexiResponse(
                    message = output.reply,
                    soundType = defaultSound,
                    reactionType = inferredReaction
                )
            }
        }
    }
}
