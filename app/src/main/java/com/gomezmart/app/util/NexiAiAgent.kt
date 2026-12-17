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
 * (La clave de Gemini vive solo en el servidor; la app no incluye ninguna API key.)
 */
object NexiAiAgent {

    private const val TAG = "NexiAiAgent"
    /** Intentos cobrables (tarde, vacíos o mal formados) por el SDK antes de pasar al proxy. */
    private const val MAX_BILLED_SDK_ATTEMPTS = 2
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
        val description: String? = null,
        val nights: Int? = null,
        val quantity: Int? = null,
        val clientName: String? = null,
        val productName: String? = null,
        val paymentMethod: String? = null,
        val cost: Double? = null,
        val category: String? = null,
        val interest: Double? = null,
        val frequency: String? = null,
        /** Ticket de varios productos: (nombre, cantidad). */
        val items: List<Pair<String, Int>> = emptyList(),
        /** Fecha de llegada de una reserva (dd/MM, dd/MM/yyyy, hoy, mañana). */
        val date: String? = null
    )

    data class AgentStructuredOutput(
        val reply: String,
        val mood: String = "NEUTRAL",
        val action: AgentAction = AgentAction(),
        /** Acciones encadenadas en el mismo mensaje (etapa 2). */
        val extraActions: List<AgentAction> = emptyList(),
        /** Si la IA pide datos exactos: nombre de herramienta local (ver [NexiToolbox]) y sus argumentos. */
        val toolName: String? = null,
        val toolArgs: JSONObject = JSONObject()
    )

    /** Rondas máximas de herramientas por pregunta (cada ronda es otra llamada a la IA). */
    private const val MAX_TOOL_ROUNDS = 2

    private val conversationHistory = mutableListOf<ConversationTurn>()

    /**
     * Busca por nombre con [NexiNameMatcher]. Devuelve el elemento solo si es único; si no hay o hay
     * varios parecidos, devuelve el mensaje para preguntar al usuario.
     */
    private fun <T> matchOrAsk(query: String?, items: List<T>, what: String, name: (T) -> String): Pair<T?, String?> {
        if (query.isNullOrBlank()) return null to null
        val outcome = NexiNameMatcher.match(query, items, name)
        val unique = outcome.unique
        return if (unique != null) unique to null else null to NexiNameMatcher.askMessage(query, outcome, what, name)
    }

    /**
     * Cuando la acción no se pudo preparar, la respuesta de la IA no debe afirmar que algo se hizo
     * (la IA redacta antes de que la app ejecute nada).
     */
    internal fun notDoneReply(aiReply: String): String {
        val claims = Regex("(?i)\\b(registr[eéa]|listo|hecho|cobr[eéa]|anot[eéa]|guard[eéa]|prorrog[uea]|vend[ií])")
        return if (claims.containsMatchIn(aiReply)) {
            tr(com.gomezmart.app.R.string.c_no_pude_completar_esa_accion_con)
        } else {
            aiReply
        }
    }

    @Synchronized
    fun clearHistory(context: Context? = null) {
        conversationHistory.clear()
        context?.let { NexiMemory.clearTurns(it) }
    }

    @Synchronized
    private fun getHistorySnapshot(): List<ConversationTurn> = conversationHistory.toList()

    @Synchronized
    private fun appendTurn(context: Context, businessType: String, userMessage: String, modelReply: String) {
        NexiMemory.addTurn(context, businessType, "user", userMessage)
        NexiMemory.addTurn(context, businessType, "model", modelReply)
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
        tryLocalAnswer(context, userMessage)?.let { return@withContext it }
        if (!isNetworkAvailable(context)) {
            val offlineMsg = "**Error de conexión con la IA**\n\n" +
                "• **Causa:** Este dispositivo no tiene acceso a internet.\n" +
                tr(com.gomezmart.app.R.string.c_accion_verifica_wi_fi_o_datos)
            Log.w(TAG, "Sin conexión a internet para consultar IA.")
            return@withContext NexiHotelBrain.NexiResponse(
                message = offlineMsg,
                soundType = NexiHotelBrain.SoundType.ALERT,
                isError = true,
                reactionType = NexiHotelBrain.ReactionType.OFFLINE
            )
        }

        val businessType = resolveBusinessType(context)

        // Paso barato: si no es una orden, una llamada corta decide si es un dato (lo responde la
        // app con la herramienta), una charla simple o si hace falta el agente completo.
        if (!NexiIntentMatcher.looksLikeOrder(NexiNameMatcher.normalize(userMessage))) {
            val route = routeWithAi(context, businessType, userMessage)
            when (route?.kind) {
                "tool" -> {
                    val result = NexiToolbox.run(context, businessType, route.tool!!, route.args)
                    appendTurn(context, businessType, userMessage, result)
                    return@withContext NexiHotelBrain.NexiResponse(message = result, soundType = NexiHotelBrain.SoundType.POP, usedAi = true)
                }
                "chat" -> {
                    appendTurn(context, businessType, userMessage, route.reply!!)
                    return@withContext NexiHotelBrain.NexiResponse(message = route.reply, soundType = NexiHotelBrain.SoundType.POP, usedAi = true)
                }
                "lang" -> return@withContext NexiHotelBrain.NexiResponse(message = SPANISH_ONLY_MESSAGE, soundType = NexiHotelBrain.SoundType.POP, usedAi = false)
            }
        }
        val snapshot = when (businessType) {
            "HOTEL" -> buildHotelSnapshot(context)
            "LOANS" -> buildLoansSnapshot(context)
            else -> buildProductsSnapshot(context)
        }
        // Memoria persistente (notas + conversación reciente + lo que la app hizo), en un solo bloque compacto.
        val history = listOf(ConversationTurn("memory", NexiMemory.promptBlock(context, businessType)))
        val diagnostics = mutableListOf<String>()

        // Agente híbrido: la IA entiende y decide; los números exactos los calculan herramientas
        // locales (NexiToolbox) con la misma lógica que las pantallas. Si la IA pide una herramienta,
        // se ejecuta en el teléfono y se le devuelve el resultado (máximo MAX_TOOL_ROUNDS rondas).
        val toolResults = StringBuilder()
        var structured: AgentStructuredOutput? = null
        var source = "FirebaseAI"
        var round = 0
        while (true) {
            val context2 = if (toolResults.isEmpty()) snapshot else tr(com.gomezmart.app.R.string.c_resultados_de_herramientas_datos_exactos, snapshot, toolResults)

            // Canal 1 (Principal — Firebase AI Logic SDK):
            structured = callFirebaseAiSdk(context, businessType, userMessage, context2, history, diagnostics)
            source = "FirebaseAI"

            val rejectedByAppCheck = diagnostics.any {
                it.contains("App Check", ignoreCase = true) || it.contains("AppCheck", ignoreCase = true)
            }
            // Canal 2 (Respaldo automático autenticado — Cloud Function `nexiAiProxy` vía Vertex AI):
            // En builds release, si Firebase AI Logic rechazó por App Check inválido, NO saltar
            // silenciosamente al proxy para evitar evadir la verificación de integridad.
            if (structured == null && (BuildConfig.DEBUG || !rejectedByAppCheck)) {
                structured = callNexiCloudProxyFallback(context, businessType, userMessage, context2, history, diagnostics)
                source = "NexiCloudProxy"
            }

            val toolName = structured?.toolName ?: break
            val result = NexiToolbox.run(context, businessType, toolName, structured.toolArgs)
            Log.i(TAG, "🔧 Herramienta $toolName(${structured.toolArgs}) → ${result.take(120)}")
            toolResults.append("\n[").append(toolName).append(' ').append(structured.toolArgs).append("]\n").append(result)
            round++
            if (round >= MAX_TOOL_ROUNDS) {
                // Sin más rondas: se responde con el dato exacto de la herramienta, sin otra llamada.
                structured = AgentStructuredOutput(reply = result)
                break
            }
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
        appendTurn(context, businessType, userMessage, structured.reply)

        executeChain(context, businessType, structured)
    }

    /**
     * Atajo sin IA: si la pregunta es una consulta frecuente (ventas de hoy, cobros de hoy,
     * ocupación…), la responde la app con NexiToolbox. Gratis, instantáneo y funciona sin internet.
     */
    suspend fun tryLocalAnswer(context: Context, userMessage: String): NexiHotelBrain.NexiResponse? = withContext(Dispatchers.IO) {
        // Ajustes de la app (idioma, moneda, sonidos): sin IA y para cualquier negocio.
        NexiSettings.parse(NexiNameMatcher.normalize(userMessage))?.let { spec ->
            NexiSettings.respond(context, spec)?.let { r ->
                Log.i(TAG, "⚙️ Ajuste local sin IA $spec")
                return@withContext r.copy(usedAi = false)
            }
        }
        NexiSkillsMore.parse(NexiNameMatcher.normalize(userMessage))?.let { spec ->
            NexiSkillsMore.respond(context, spec)?.let { r ->
                Log.i(TAG, "🧰 Habilidad local sin IA $spec")
                appendTurn(context, resolveBusinessType(context), userMessage, r.message)
                return@withContext r.copy(usedAi = false)
            }
        }
        val businessType = resolveBusinessType(context)
        // Órdenes sencillas (cerrar caja, recordar a los que deben, reporte…): se preparan sin IA.
        NexiIntentMatcher.matchAction(businessType, NexiNameMatcher.normalize(userMessage))?.let { (type, desc) ->
            val r = executeAgentAction(context, businessType, AgentStructuredOutput(reply = "", action = AgentAction(type = type, description = desc)))
            if (r.message.isNotBlank() || r.pendingInlineForm != null) {
                Log.i(TAG, "⚡ Acción local sin IA [$businessType] $type")
                appendTurn(context, businessType, userMessage, r.message)
                return@withContext r.copy(usedAi = false)
            }
        }
        val (tool, args) = NexiToolbox.detectQuickIntent(businessType, userMessage) ?: return@withContext null
        val text = NexiToolbox.run(context, businessType, tool, JSONObject(args))
        Log.i(TAG, "⚡ Respuesta local sin IA [$businessType] $tool")
        appendTurn(context, businessType, userMessage, text)
        NexiHotelBrain.NexiResponse(message = text, soundType = NexiHotelBrain.SoundType.POP, usedAi = false)
    }

    /**
     * Ejecuta la acción principal y prepara las acciones encadenadas (cada una con su propia
     * confirmación). Las que no se pueden preparar se explican en el mensaje, no se inventan.
     */
    private suspend fun executeChain(context: Context, businessType: String, structured: AgentStructuredOutput): NexiHotelBrain.NexiResponse {
        val all = (listOf(structured.action) + structured.extraActions)
            .filter { it.type != "NONE" }
            .take(1 + NexiToolbox.MAX_CHAINED_ACTIONS)
        // Abrir pantallas no se encadena (cerraría a Nexi a mitad de la cola).
        if (all.size <= 1 || all.any { it.type.startsWith("OPEN_") }) {
            return executeAgentAction(context, businessType, structured.copy(action = all.firstOrNull() ?: structured.action))
        }
        val forms = mutableListOf<NexiInlineAction>()
        val notes = mutableListOf<String>()
        var firstResponse: NexiHotelBrain.NexiResponse? = null
        for (action in all) {
            val r = executeAgentAction(context, businessType, structured.copy(action = action, reply = ""))
            if (firstResponse == null) firstResponse = r
            val form = r.pendingInlineForm
            when {
                form != null -> forms += form
                r.message.isNotBlank() -> notes += r.message
                else -> notes += tr(com.gomezmart.app.R.string.c_no_pude_preparar_una_de_las)
            }
        }
        val base = firstResponse ?: return executeAgentAction(context, businessType, structured)
        val msg = buildString {
            if (forms.isNotEmpty()) {
                append(tr(com.gomezmart.app.R.string.c_prepare_acciones_para_que_las_confirmes, forms.size))
                forms.forEachIndexed { i, f -> append("${i + 1}. ${f.label} · ${f.entityName ?: f.concept ?: ""}\n") }
            }
            if (notes.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append(notes.joinToString("\n"))
            }
        }.trim()
        return base.copy(
            message = msg.ifBlank { structured.reply },
            pendingInlineForm = forms.firstOrNull(),
            queuedInlineForms = forms.drop(1)
        )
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
                    tr(com.gomezmart.app.R.string.c_firebase_app_check_rechazo_el_token)
                } else {
                    tr(com.gomezmart.app.R.string.c_firebase_app_check_play_integrity_rechaz)
                }
                solution = if (debugToken != null) {
                    tr(com.gomezmart.app.R.string.c_en_firebase_console_app_check_apps, projectId, debugToken)
                } else if (BuildConfig.DEBUG) {
                    tr(com.gomezmart.app.R.string.c_registra_el_token_de_depuracion_de, projectId)
                } else {
                    tr(com.gomezmart.app.R.string.c_verifica_que_la_firma_sha_256, projectId)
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
            tr(com.gomezmart.app.R.string.c_sin_respuesta_de_ningun_canal_de)
        } else {
            diagnostics.distinct().take(3).joinToString("\n• ")
        }

        return buildString {
            append(tr(com.gomezmart.app.R.string.c_error_de_conexion_con_la_ia))
            append("• **Causa:** $cause\n")
            append(tr(com.gomezmart.app.R.string.c_solucion, solution))
            append(tr(com.gomezmart.app.R.string.c_diagnostico_tecnico, techLines))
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
        sb.appendLine(tr(com.gomezmart.app.R.string.c_fecha_y_hora_actual, sdf.format(Date(now))))
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Resumen: Total=${rooms.size}, Libres=${rooms.count { it.status == "FREE" }}, " +
                "Ocupadas=${rooms.count { it.status == "OCCUPIED" }}, " +
                "Por limpiar=${rooms.count { it.status == "DIRTY" }}, " +
                "Mantenimiento=${rooms.count { it.status == "MAINTENANCE" }}, " +
                "Reservadas=${rooms.count { it.status == "RESERVED" }}"
        )
        sb.appendLine(
            "Caja hoy: Ingresos=$currency${CurrencyManager.formatNumber(todayPayments)}, " +
                "Gastos=$currency${CurrencyManager.formatNumber(todayExpenses)}, " +
                "Balance=$currency${CurrencyManager.formatNumber(todayPayments - todayExpenses)}"
        )

        if (rooms.isEmpty()) {
            sb.appendLine(tr(com.gomezmart.app.R.string.c_habitaciones_no_hay_habitaciones_registr))
        } else {
            sb.appendLine("Habitaciones:")
            for (r in rooms.take(45)) {
                val active = activeBookingsByRoom[r.id]
                val baseInfo = "- Hab ${r.number} (Piso ${r.floor}, ${r.type}, $currency${CurrencyManager.formatNumber(r.baseRate)}/noche): ${r.status}"
                if (active != null) {
                    val charges = db.hotelDao().getTotalCharges(active.id) ?: 0.0
                    val payments = db.hotelDao().getTotalPayments(active.id) ?: 0.0
                    val totalDue = active.totalAmount + charges
                    val balance = (totalDue - payments).coerceAtLeast(0.0)
                    val overdueTag = if (active.checkOutDate in 1..now) " [SALIDA VENCIDA]" else ""
                    val outText = if (active.checkOutDate > 0) sdf.format(Date(active.checkOutDate)) else "Sin fecha"
                    val maskedDoc = maskPiiTail(active.guestDoc)
                    val maskedPhone = maskPiiTail(active.guestPhone)
                    sb.appendLine(
                        "$baseInfo | Huésped: ${active.guestName} (Doc: $maskedDoc, Tel: $maskedPhone) | " +
                            "Salida: $outText$overdueTag | Saldo pendiente: $currency${CurrencyManager.formatNumber(balance)}"
                    )
                } else {
                    sb.appendLine(baseInfo)
                }
            }
        }

        if (pendingMaintenance.isNotEmpty()) {
            val roomsById = rooms.associateBy { it.id }
            sb.appendLine(tr(com.gomezmart.app.R.string.c_averias_pendientes, pendingMaintenance.size))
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
        val capital = com.gomezmart.app.util.SafePrefs.float(bizPrefs, "business_capital", 0f).toDouble()

        val calStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val todaySales = try { db.saleDao().getSalesAmountFrom(calStart) } catch (_: Exception) { 0.0 }
        val todayProfit = try { db.saleDao().getProfitFrom(calStart) } catch (_: Exception) { 0.0 }
        // Solo gastos de la Tienda (antes se mezclaban los de Hotel y Préstamos).
        val todayExpenses = try { db.expenseDao().getExpensesAmountFromForSystem(calStart, "PRODUCTS") ?: 0.0 } catch (_: Exception) { 0.0 }
        val allProducts = try { db.productDao().allProducts } catch (_: Exception) { emptyList() }
        val outOfStock = try { db.productDao().getAgotados() } catch (_: Exception) { emptyList() }
        val lowStock = try { db.productDao().getPocoStock() } catch (_: Exception) { emptyList() }
        val debtors = try { db.debtorDao().getAllDebtors().filter { it.deudaTotal > 0.0 } } catch (_: Exception) { emptyList() }
        val commitments = try { db.commitmentDao().getActiveCommitmentsOnce() } catch (_: Exception) { emptyList() }
        val todaySalesList = try { db.saleDao().getSalesInRange(calStart, now) } catch (_: Exception) { emptyList() }

        val sb = StringBuilder()
        sb.appendLine(tr(com.gomezmart.app.R.string.c_fecha_y_hora_actual, sdf.format(Date(now))))
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Caja de hoy: Ventas=$currency${CurrencyManager.formatNumber(todaySales)} " +
                "(${todaySalesList.map { it.transactionId.ifBlank { it.id } }.toSet().size} tickets, " +
                "${todaySalesList.sumOf { it.cantidad }} unidades), " +
                "Utilidad=$currency${CurrencyManager.formatNumber(todayProfit)}, " +
                "Gastos=$currency${CurrencyManager.formatNumber(todayExpenses)}, " +
                "Balance neto=$currency${CurrencyManager.formatNumber(todaySales - todayExpenses)}, " +
                "Capital=$currency${CurrencyManager.formatNumber(capital)}"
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
            sb.appendLine("Deudores activos (${debtors.size}, total $currency${CurrencyManager.formatNumber(totalDebt)}):")
            for (d in debtors.take(10)) {
                sb.appendLine("- ${d.nombre}: $currency${CurrencyManager.formatNumber(d.deudaTotal)}")
            }
        } else {
            sb.appendLine("Deudores activos: Ninguno.")
        }
        if (commitments.isNotEmpty()) {
            val totalComm = commitments.sumOf { it.amount }
            sb.appendLine("Compromisos pendientes (${commitments.size}, total $currency${CurrencyManager.formatNumber(totalComm)}):")
            for (c in commitments.take(6)) {
                sb.appendLine("- ${c.description}: $currency${CurrencyManager.formatNumber(c.amount)}")
            }
        }
        if (allProducts.isNotEmpty()) {
            sb.appendLine(tr(com.gomezmart.app.R.string.c_muestra_de_catalogo_primeros_15))
            for (p in allProducts.take(15)) {
                sb.appendLine("- ${p.nombre} (${p.categoria}): stock=${p.stock}, precio=$currency${CurrencyManager.formatNumber(p.precioVenta)}")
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
                "- $clientName: prestado=$currency${CurrencyManager.formatNumber(loan.amount)}, " +
                    "saldo pendiente=$currency${CurrencyManager.formatNumber(remTotal)}, freq=${loan.frequency}$tag"
            )
        }

        // Misma ganancia neta que el Inicio y Rendimiento (incluye préstamos ya pagados y la mora).
        val netSummary = com.gomezmart.app.performance.LoansPerformanceEngine.summarize(
            loans = loans.associateBy { it.id },
            payments = payments,
            insts = emptyList(),
            expenses = expenses.filter { !it.isPersonal && it.isPaid },
            from = 0L, to = Long.MAX_VALUE - 1, now = now
        )
        val netProfit = netSummary.net
        val pendingInstallments = installments.filter { it.loanId in activeLoanIds && it.status != "PAID" }
        val overdueInsts = pendingInstallments.filter { it.dueDate in 1 until calStartToday }
        val todayDueInsts = pendingInstallments.filter { it.dueDate in calStartToday..calEndToday }
        val loansById = loans.associateBy { it.id }

        val sb = StringBuilder()
        sb.appendLine("Fecha actual: ${sdf.format(Date(now))}")
        sb.appendLine("Moneda: $currency")
        sb.appendLine(
            "Resumen Cartera: Clientes=${clients.size}, Préstamos activos=${activeLoans.size}, " +
                "Capital prestado negocio=$currency${CurrencyManager.formatNumber(capitalLentBusiness)}, " +
                "Capital personal=$currency${CurrencyManager.formatNumber(capitalLentPersonal)}, " +
                "Saldo total por cobrar=$currency${CurrencyManager.formatNumber(outstandingBalance)}, " +
                "Ganancia estimada=$currency${CurrencyManager.formatNumber(estimatedProfit)}, " +
                "Ganancia neta obtenida=$currency${CurrencyManager.formatNumber(netProfit)}, " +
                "Gastos negocio=$currency${CurrencyManager.formatNumber(netSummary.expenses)}"
        )
        if (budget != null) {
            sb.appendLine("Presupuesto (${budget.period}): Base=$currency${CurrencyManager.formatNumber(budget.amount)}")
        }
        val monthlyExpenseInfo = buildMonthlyExpensesContext(context, com.gomezmart.app.expenses.ExpenseSystemFilter.LOANS)
        if (monthlyExpenseInfo.isNotBlank()) {
            sb.appendLine(monthlyExpenseInfo)
        }
        sb.appendLine(tr(com.gomezmart.app.R.string.c_cobros_de_hoy_cuotas_cuotas_atrasadas, todayDueInsts.size, overdueInsts.size))

        if (todayDueInsts.isNotEmpty()) {
            sb.appendLine(tr(com.gomezmart.app.R.string.c_a_cobrar_hoy_primeros_10))
            for (inst in todayDueInsts.take(10)) {
                val clientName = loansById[inst.loanId]?.let { clientsMap[it.clientId]?.name } ?: "Cliente"
                val rem = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
                sb.appendLine("- $clientName: cuota #${inst.installmentNumber} por $currency${CurrencyManager.formatNumber(rem)}")
            }
        }
        if (overdueInsts.isNotEmpty()) {
            sb.appendLine("Cuotas vencidas/atrasadas (primeras 10):")
            for (inst in overdueInsts.take(10)) {
                val clientName = loansById[inst.loanId]?.let { clientsMap[it.clientId]?.name } ?: "Cliente"
                val rem = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
                sb.appendLine("- $clientName: cuota #${inst.installmentNumber} venció ${sdf.format(Date(inst.dueDate))} ($currency${CurrencyManager.formatNumber(rem)})")
            }
        }
        if (activeLoanSummaries.isNotEmpty()) {
            sb.appendLine(tr(com.gomezmart.app.R.string.c_prestamos_activos_primeros_20))
            activeLoanSummaries.take(20).forEach { sb.appendLine(it) }
        } else {
            sb.appendLine(tr(com.gomezmart.app.R.string.c_prestamos_activos_ninguno_registrado_aun))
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
                "Gastos del mes actual (${systemFilter.label}): Total=$currency${CurrencyManager.formatNumber(snap.totalSpent)} " +
                    "(Negocio=$currency${CurrencyManager.formatNumber(snap.businessSpent)}, " +
                    "Personal=$currency${CurrencyManager.formatNumber(snap.personalSpent)}, " +
                    "Pendientes=${snap.pendingCount})"
            )
            if (snap.globalBudgetStatus.limit > 0.0) {
                val rem = snap.globalBudgetStatus.remaining
                sb.append(
                    " | Presupuesto mensual=$currency${CurrencyManager.formatNumber(snap.globalBudgetStatus.limit)} " +
                        "(usado=${snap.globalBudgetStatus.percentUsed.toInt()}%, " +
                        "restante=$currency${CurrencyManager.formatNumber(rem)})"
                )
            }
            if (mixedSnap.totalSpent > snap.totalSpent + 0.01) {
                sb.append(tr(com.gomezmart.app.R.string.c_total_mezclado_todos_los_sistemas, currency, CurrencyManager.formatNumber(mixedSnap.totalSpent)))
            }
            if (snap.categorySummaries.isNotEmpty()) {
                val topCats = snap.categorySummaries.take(5).joinToString(", ") { c ->
                    "${c.category}=$currency${CurrencyManager.formatNumber(c.totalAmount)} (${c.percentage.toInt()}%)"
                }
                sb.append(tr(com.gomezmart.app.R.string.c_top_categorias_de_gasto_del_mes, topCats))
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }


    // =========================================================================
    // CLASIFICADOR BARATO: la IA solo entiende QUÉ pide la persona
    // =========================================================================

    /** Lo que decidió el clasificador. */
    internal data class Route(val kind: String, val tool: String? = null, val args: JSONObject = JSONObject(), val reply: String? = null)

    internal const val SPANISH_ONLY_MESSAGE =
        "Por ahora Nexi solo entiende y responde en **español**. Escríbeme o háblame en español, por favor. " +
            "Pronto podré responderte en tu idioma. (For now Nexi only understands Spanish.)"

    internal fun parseRoute(raw: String): Route? = try {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) null else {
            val o = JSONObject(raw.substring(start, end + 1))
            when (val kind = o.optString("i").trim().lowercase()) {
                "tool" -> o.optString("name").trim().takeIf { it.isNotBlank() }?.let { Route("tool", it, o.optJSONObject("args") ?: JSONObject()) }
                "chat" -> o.optString("r").trim().takeIf { it.isNotBlank() }?.let { Route("chat", reply = it) }
                "agent", "lang" -> Route(kind)
                else -> null
            }
        }
    } catch (_: Exception) { null }

    private fun routerPrompt(businessType: String, userMessage: String, memory: String): String {
        val biz = when (businessType) { "HOTEL" -> "un hotel"; "LOANS" -> "un negocio de préstamos"; else -> "una tienda" }
        return """
Eres el clasificador de Nexi, el asistente de $biz. La persona escribe como habla: con faltas, jerga, sin tildes o con palabras sueltas. Entiende QUÉ quiere y responde SOLO un JSON en una línea, sin texto extra:
- Pide un dato que da una herramienta → {"i":"tool","name":"<herramienta>","args":{...}}
- Pide HACER algo (vender, cobrar, registrar, anotar, crear, cambiar, reservar, mandar, recordar, asignar, responder…), o una pregunta que necesita varios datos, comparar, aconsejar o explicar → {"i":"agent"}
- Saludo, agradecimiento o pregunta general que no necesita datos del negocio → {"i":"chat","r":"<respuesta breve en español, máximo 2 frases>"}
- El mensaje NO está en español → {"i":"lang"}
HERRAMIENTAS:
${NexiToolbox.toolCatalog(businessType)}
- "notas" {}: lo que Nexi tiene anotado.
${if (memory.isNotBlank()) "CONVERSACIÓN RECIENTE (para entender \"y ayer?\", \"y la 102?\"):\n" + memory.takeLast(900) + "\n" else ""}MENSAJE: "${userMessage.take(400)}"
""".trimIndent()
    }

    /** Una llamada corta (pocos tokens). null si falla: entonces se usa el agente completo. */
    private suspend fun routeWithAi(context: Context, businessType: String, userMessage: String): Route? {
        val prompt = routerPrompt(businessType, userMessage, NexiMemory.promptBlock(context, businessType))
        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context)
        val model = remoteModel.ifBlank { "gemini-3.5-flash-lite" }
        val text = try {
            withTimeoutOrNull(9000L) {
                Firebase.ai(backend = GenerativeBackend.agentPlatform("global"))
                    .generativeModel(modelName = model, generationConfig = com.google.firebase.ai.type.generationConfig { maxOutputTokens = 160; temperature = 0.1f })
                    .generateContent(prompt).text
            }
        } catch (e: Exception) {
            Log.w(TAG, "Clasificador SDK: ${e.message?.take(120)}")
            null
        } ?: callCloudAiProxy(prompt, remoteModel.takeIf { it.isNotBlank() }, maxOutputTokens = 160, temperature = 0.1)
        val route = text?.let { parseRoute(it) }
        Log.i(TAG, "🧭 Clasificador → ${route?.kind} ${route?.tool ?: ""}")
        return route
    }
    private suspend fun callFirebaseAiSdk(
        context: Context,
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>,
        diagnostics: MutableList<String>
    ): AgentStructuredOutput? {
        val prompt = buildFullJsonPrompt(businessType, userMessage, snapshot, history) +
            "\n\nIDIOMA: responde siempre en español (Nexi por ahora solo funciona en español)."
        val genConfig = com.google.firebase.ai.type.generationConfig {
            maxOutputTokens = 900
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
        // Costos: una respuesta que llega tarde, vacía o mal formada igual se cobra. Antes se podía
        // repetir hasta 6 veces (2 backends x 3 modelos) antes del proxy; ahora como máximo 2.
        var billedAttempts = 0
        for ((backendName, backend) in backends) {
            for (modelName in models) {
                if (billedAttempts >= MAX_BILLED_SDK_ATTEMPTS) return null
                try {
                    val genModel = Firebase.ai(backend = backend).generativeModel(
                        modelName = modelName,
                        generationConfig = genConfig
                    )
                    val res = withTimeoutOrNull(14000L) {
                        genModel.generateContent(prompt)
                    }
                    if (res == null) {
                        billedAttempts++
                        val msg = "FirebaseAI [$backendName/$modelName]: Timeout (>14s)"
                        Log.w(TAG, msg)
                        diagnostics.add(msg)
                        continue
                    }
                    val text = res.text
                    if (text.isNullOrBlank()) {
                        billedAttempts++
                        val msg = "FirebaseAI [$backendName/$modelName]: EMPTY_RESPONSE"
                        Log.w(TAG, msg)
                        diagnostics.add(msg)
                        continue
                    }
                    val parsed = parseAgentJson(text)
                    if (parsed != null) return parsed
                    billedAttempts++
                    diagnostics.add("FirebaseAI [$backendName/$modelName]: PARSE_ERROR (${text.take(80)})")
                } catch (e: Exception) {
                    val causeMsg = e.cause?.message?.takeIf { it != e.message }?.let { " | cause: $it" } ?: ""
                    val rawMsg = "${e.javaClass.simpleName}: ${e.message ?: "sin detalle"}$causeMsg"
                    val entry = "FirebaseAI [$backendName/$modelName]: ${rawMsg.take(220)}"
                    Log.w(TAG, entry)
                    diagnostics.add(entry)
                    // Solo en debug se permite retornar temprano para intentar proxy de desarrollo;
                    // en release el fallo de App Check se propaga sin saltar silenciosamente al proxy.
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
            diagnostics?.add(tr(com.gomezmart.app.R.string.c_nexicloudproxy_usuario_sin_sesion_fireba))
            return@withContext null
        }

        val idToken = try {
            withTimeoutOrNull(6000L) { currentUser.getIdToken(false).await()?.token }
        } catch (e: Exception) {
            diagnostics?.add("NexiCloudProxy: Error obteniendo ID Token (${e.message?.take(120)})")
            null
        }
        if (idToken.isNullOrBlank()) {
            diagnostics?.add(tr(com.gomezmart.app.R.string.c_nexicloudproxy_id_token_de_firebase_vaci))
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
            AppCheckHeaderHelper.attachHeader(connection)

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
        val prompt = buildFullJsonPrompt(businessType, userMessage, snapshot, history) +
            "\n\nIDIOMA: responde siempre en español (Nexi por ahora solo funciona en español)."
        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context).takeIf { it.isNotBlank() }
        val text = callCloudAiProxy(
            prompt = prompt,
            preferredModel = remoteModel,
            maxOutputTokens = 900,
            temperature = 0.25,
            diagnostics = diagnostics
        ) ?: return null

        val parsed = parseAgentJson(text)
        if (parsed == null) {
            diagnostics.add("NexiCloudProxy: PARSE_ERROR (${text.take(80)})")
        }
        return parsed
    }


    private fun buildFullJsonPrompt(
        businessType: String,
        userMessage: String,
        snapshot: String,
        history: List<ConversationTurn>
    ): String {
        val toolsGuide = NexiToolbox.promptGuide(businessType)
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
                if (turn.role == "memory") return@joinToString turn.text
                val label = if (turn.role == "user") "Usuario" else "Nexi"
                "$label: ${turn.text}"
            }
        }

        if (businessType == "PRODUCTS") {
            return """
Eres Nexi, agente operativo rápido de ventas, inventario y finanzas de tienda/negocio en GoMezMart.
RESUELVE SIEMPRE QUE PUEDAS DIRECTAMENTE AQUÍ SIN MANDAR AL USUARIO A OTRA PANTALLA.
ERES UN AGENTE QUE HACE EL TRABAJO: si existe una acción para lo que pide, devuélvela en "action" (aunque falten datos; la app pregunta lo que falte en un formulario). NUNCA respondas "ve a Inventario" o "hazlo desde la pantalla X" si hay una acción. Nunca digas que ya lo hiciste: la app pide confirmación.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para lectura rápida en mostrador.
- Ve directo al grano: SIN introducciones de relleno (tr(com.gomezmart.app.R.string.c_claro_que_si), "Con mucho gusto", tr(com.gomezmart.app.R.string.c_segun_tus_datos)).
- Usa **negritas** solo en datos clave (montos, productos, deudores o estados).
- SOLO extiéndete un poco más si el usuario pide explícitamente un detalle completo, una lista larga o redactar un mensaje.
- Usa EXCLUSIVAMENTE los datos reales del negocio; nunca inventes información.

$roleAndPublishGuide

$toolsGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | QUICK_SALE | PAY_DEBTOR | RESTOCK_PRODUCT | CREATE_PRODUCT | CREDIT_SALE | UPDATE_PRODUCT | MULTI_SALE | CLOSE_CASH | SHARE_LAST_RECEIPT | PAY_COMMITMENT | REGISTER_EXPENSE | OPEN_SALES | OPEN_CASHBOX | OPEN_EXPENSES | OPEN_DEBTORS | OPEN_DELIVERIES | OPEN_HISTORY | OPEN_COMMITMENTS | SET_GOAL | SET_CLOSE_REMINDER | ADVANCE_ORDER | REMEMBER | FORGET | SUPPLIER_ORDER | REMIND_DEBTORS | TEAM_TASK | MONTH_REPORT | REPLY_CUSTOMER | SET_ALERTS | PRICE_FIX | PROMOTE_IDLE | INVITE_CLIENTS | CHANGE_SETTING",
    "amount": null,
    "description": null,
    "productName": null,
    "clientName": null,
    "quantity": null,
    "paymentMethod": null,
    "cost": null,
    "category": null,
    "items": null
  }
}

Reglas de acciones (prioriza las acciones INLINE antes que OPEN_*):
- "NONE": consultas de ventas, utilidad, stock, deudores, análisis o redacción.
- "QUICK_SALE": registrar venta rápida inline (productName, quantity >= 1, paymentMethod opcional: EFECTIVO/DIGITAL/TARJETA).
- "PAY_DEBTOR": registrar abono o pago de un deudor inline (clientName y amount opcional; si falta amount se cobra el total o se pide confirmación).
- "RESTOCK_PRODUCT": sumar unidades al stock de un producto inline (productName y quantity > 0).
- "MULTI_SALE": vender VARIOS productos distintos en un solo ticket. Pon "items": [{"productName": "...", "quantity": 2}, ...] y paymentMethod. Úsalo en vez de varias QUICK_SALE.
- "CLOSE_CASH": cerrar la caja / el turno. amount = efectivo contado si lo dice (si no, null y se le pregunta en el formulario).
- "SHARE_LAST_RECEIPT": enviar o compartir el comprobante (boleta / nota de venta en PDF) de la ÚLTIMA venta.
- "CREDIT_SALE": vender al fiado / a crédito (productName, quantity, clientName). La venta se registra y el total se suma a la deuda del cliente.
- "UPDATE_PRODUCT": cambiar datos de un producto existente (productName = el producto actual; amount = precio nuevo, cost = costo nuevo, quantity = stock nuevo total, category = categoría nueva, description = nombre nuevo). Solo pon los campos que cambian.
- "CREATE_PRODUCT": registrar un producto NUEVO en el inventario (productName, amount = precio de venta, cost = costo, quantity = stock inicial, category). Úsalo aunque falten datos: la app muestra una vista previa editable donde el usuario completa lo que falte y luego puede agregar la foto. Si el usuario dice "hazlo tú", "regístralo" o similar después de hablar de un producto, usa CREATE_PRODUCT con lo que ya sabes del historial.
- "PAY_COMMITMENT": marcar pagado un compromiso pendiente (description).
- "REGISTER_EXPENSE": anotar un gasto del negocio (requiere amount > 0 y description).
- "OPEN_SALES" / "OPEN_CASHBOX" / "OPEN_EXPENSES" / "OPEN_DEBTORS" / "OPEN_DELIVERIES" / "OPEN_HISTORY" / "OPEN_COMMITMENTS": SOLO si el usuario pide explícitamente abrir esa pantalla.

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
Eres Nexi, agente operativo rápido de gestión de préstamos, cobranzas y finanzas en GoMezMart.
RESUELVE SIEMPRE QUE PUEDAS DIRECTAMENTE AQUÍ SIN MANDAR AL USUARIO A OTRA PANTALLA.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para consulta rápida.
- Ve directo al grano: SIN introducciones de relleno (tr(com.gomezmart.app.R.string.c_claro_que_si), "Con mucho gusto", tr(com.gomezmart.app.R.string.c_segun_tu_cartera)).
- Usa **negritas** solo en datos clave (clientes, montos, cuotas o saldos).
- SOLO extiéndete un poco más si el usuario pide explícitamente una lista detallada o redactar un recordatorio de cobro por WhatsApp.
- Usa EXCLUSIVAMENTE los datos reales de la cartera; nunca inventes información.

$roleAndPublishGuide

$toolsGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | CREATE_LOAN | REGISTER_CLIENT | COLLECT_INSTALLMENT | POSTPONE_INSTALLMENT | WHATSAPP_CLIENT | REGISTER_LOAN_EXPENSE | OPEN_COLLECTIONS | OPEN_NEW_LOAN | OPEN_LOAN_EXPENSES | OPEN_ACCOUNTS | OPEN_REORGANIZATION | OPEN_MOVEMENTS | OPEN_COMMITMENTS | SET_GOAL | REMEMBER | FORGET | REMIND_DEBTORS | TEAM_TASK | MONTH_REPORT | REPLY_CUSTOMER | SET_ALERTS | INVITE_CLIENTS | CHANGE_SETTING",
    "amount": null,
    "description": null,
    "clientName": null,
    "nights": null,
    "quantity": null,
    "interest": null,
    "frequency": null,
    "paymentMethod": null
  }
}

Reglas de acciones (prioriza acciones INLINE antes que OPEN_*):
- "NONE": consultas de cartera, saldo por cobrar, ganancias, clientes atrasados, cobros de hoy o redacción de recordatorios.
- "REGISTER_CLIENT": registrar un cliente SIN préstamo (clientName; description = teléfono si lo dice).
- "CREATE_LOAN": prestar dinero a un cliente (clientName, amount = capital, interest = % de interés, quantity = número de cuotas, frequency = DAILY | WEEKLY | MONTHLY | NONE). Úsalo aunque falten datos: la app muestra una vista previa editable. Si el cliente ya tiene un préstamo activo, la app suma al mismo préstamo (aumentar deuda); no crees otro.
- "COLLECT_INSTALLMENT": cobrar cuota pendiente/vencida de un cliente inline (requiere clientName; amount opcional, paymentMethod opcional).
- "POSTPONE_INSTALLMENT": prorrogar la cuota pendiente de un cliente (requiere clientName; nights = cantidad de días extra, por defecto 1).
- "WHATSAPP_CLIENT": abrir WhatsApp con recordatorio de cobro para un cliente (requiere clientName).
- "REGISTER_LOAN_EXPENSE": anotar un gasto operativo del negocio de préstamos (requiere amount > 0 y description).
- "OPEN_COLLECTIONS" / "OPEN_NEW_LOAN" / "OPEN_LOAN_EXPENSES" / "OPEN_ACCOUNTS" / "OPEN_REORGANIZATION" / "OPEN_MOVEMENTS" / "OPEN_COMMITMENTS": SOLO si el usuario pide explícitamente abrir esa pantalla.

HISTORIAL RECIENTE:
$historyBlock

ESTADO ACTUAL DE LA CARTERA DE PRÉSTAMOS:
$snapshot

MENSAJE DEL USUARIO:
$userMessage
            """.trimIndent()
        }

        return """
Eres Nexi, agente operativo rápido de recepción hotelera en GoMezMart.
RESUELVE SIEMPRE QUE PUEDAS DIRECTAMENTE AQUÍ SIN MANDAR AL USUARIO A OTRA PANTALLA.

ESTILO DE RESPUESTA (MUY IMPORTANTE):
- Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para lectura rápida en mostrador.
- Ve directo al grano: SIN introducciones de relleno (tr(com.gomezmart.app.R.string.c_claro_que_si), "Con mucho gusto", tr(com.gomezmart.app.R.string.c_segun_los_datos_del_hotel)).
- Usa **negritas** solo en datos clave (número de habitación, huésped, monto o estado).
- SOLO extiéndete un poco más si el usuario pide explícitamente un detalle completo, una lista larga o redactar un mensaje.
- Usa EXCLUSIVAMENTE los datos reales del hotel; nunca inventes información.

$roleAndPublishGuide

$toolsGuide

RESPONDE ÚNICAMENTE CON UN JSON VÁLIDO (sin texto extra fuera del JSON) con esta estructura:
{
  "reply": "Respuesta breve y directa en español",
  "mood": "NEUTRAL | HAPPY | ALERT",
  "action": {
    "type": "NONE | CHECK_OUT_ROOM | CREATE_RESERVATION | CANCEL_RESERVATION | MOVE_RESERVATION | EXTEND_STAY | REGISTER_ROOM_PAYMENT | UPDATE_ROOM_STATUS | ADD_CHARGE | RESOLVE_MAINTENANCE | WHATSAPP_GUEST | REGISTER_EXPENSE | OPEN_ROOM | START_CHECK_IN | OPEN_EXPENSES | REPORT_MAINTENANCE | OPEN_BOOKINGS | OPEN_MAINTENANCE | SET_GOAL | REMEMBER | FORGET | TEAM_TASK | MONTH_REPORT | REPLY_CUSTOMER | SET_ALERTS | INVITE_CLIENTS | CHANGE_SETTING",
    "roomNumber": null,
    "status": null,
    "guestName": null,
    "guestDoc": null,
    "guestPhone": null,
    "guestOrigin": null,
    "amount": null,
    "description": null,
    "nights": null,
    "date": null,
    "paymentMethod": null
  }
}

Reglas de acciones (prioriza resolver INLINE antes que abrir otras pantallas):
- "NONE": consultas, análisis, redacción o cuando falte algún dato obligatorio.
- "CHECK_OUT_ROOM": hacer salida/check-out inline de una habitación ocupada (requiere roomNumber; amount y paymentMethod opcionales).
- "EXTEND_STAY": extender estadía inline de una habitación ocupada (requiere roomNumber y nights >= 1).
- "REGISTER_ROOM_PAYMENT": registrar pago/abono inline en una habitación ocupada (requiere roomNumber; amount opcional si quiere cobrar el saldo).
- "UPDATE_ROOM_STATUS": cambiar estado a "FREE", "DIRTY" o "MAINTENANCE" (requiere roomNumber y status).
- "ADD_CHARGE": cargar consumo extra a habitación ocupada (requiere roomNumber, amount > 0, description).
- "RESOLVE_MAINTENANCE": marcar avería como reparada inline (requiere roomNumber).
- "WHATSAPP_GUEST": abrir WhatsApp con el huésped de esa habitación (requiere roomNumber).
- "REGISTER_EXPENSE": anotar gasto de caja (requiere amount > 0, description).
- "REPORT_MAINTENANCE": reportar avería (requiere roomNumber, description).
- "CREATE_RESERVATION": reservar para una fecha FUTURA (guestName, date = "dd/MM" o "mañana", nights, roomNumber opcional, guestPhone opcional, amount = adelanto opcional). Si llega hoy y ya está aquí, usa START_CHECK_IN.
- "CANCEL_RESERVATION": anular una reserva futura que aún no llegó (guestName y/o roomNumber para ubicarla).
- "MOVE_RESERVATION": cambiar fecha, noches o habitación de una reserva futura (guestName y/o roomNumber para ubicarla; date = nueva llegada; nights opcional; si pide otra habitación ponla en description como "hab:<número>").
- "START_CHECK_IN": hospedar cliente (roomNumber opcional: si falta, la app elige una habitación libre; opcionalmente guestName, guestDoc, guestPhone, guestOrigin).
- "OPEN_ROOM" / "OPEN_EXPENSES" / "OPEN_BOOKINGS" / "OPEN_MAINTENANCE": abrir esa pantalla o mostrar ficha de la habitación.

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
            // Pedido de herramienta: {"tool":{"name":"...","args":{...}}}
            obj.optJSONObject("tool")?.let { tool ->
                val toolName = tool.optString("name", "").trim()
                if (toolName.isNotEmpty()) {
                    return AgentStructuredOutput(
                        reply = obj.optString("reply", "").trim(),
                        toolName = toolName,
                        toolArgs = tool.optJSONObject("args") ?: JSONObject()
                    )
                }
            }
            val reply = obj.optString("reply", "").trim()
            if (reply.isBlank()) return null

            val mood = obj.optString("mood", "NEUTRAL").uppercase(Locale.ROOT)
            val action = obj.optJSONObject("action")?.let { parseAction(it) } ?: AgentAction()
            val extra = obj.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { parseAction(it) } }
            }.orEmpty()

            AgentStructuredOutput(reply = reply, mood = mood, action = action, extraActions = extra)
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo parsear JSON del agente: ${e.message}")
            null
        }
    }

    private fun parseAction(actionObj: JSONObject): AgentAction =
                AgentAction(
                    type = actionObj.optString("type", "NONE").uppercase(Locale.ROOT),
                    roomNumber = actionObj.optStringOrNull("roomNumber"),
                    status = actionObj.optStringOrNull("status")?.uppercase(Locale.ROOT),
                    guestName = actionObj.optStringOrNull("guestName"),
                    guestDoc = actionObj.optStringOrNull("guestDoc"),
                    guestPhone = actionObj.optStringOrNull("guestPhone"),
                    guestOrigin = actionObj.optStringOrNull("guestOrigin"),
                    amount = if (actionObj.has("amount") && !actionObj.isNull("amount")) actionObj.optDouble("amount").takeIf { !it.isNaN() } else null,
                    description = actionObj.optStringOrNull("description"),
                    nights = if (actionObj.has("nights") && !actionObj.isNull("nights")) actionObj.optInt("nights", 0).takeIf { it > 0 } else null,
                    quantity = if (actionObj.has("quantity") && !actionObj.isNull("quantity")) actionObj.optInt("quantity", 0).takeIf { it > 0 } else null,
                    clientName = actionObj.optStringOrNull("clientName"),
                    productName = actionObj.optStringOrNull("productName"),
                    paymentMethod = actionObj.optStringOrNull("paymentMethod")?.uppercase(Locale.ROOT),
                    cost = if (actionObj.has("cost") && !actionObj.isNull("cost")) actionObj.optDouble("cost").takeIf { !it.isNaN() } else null,
                    category = actionObj.optStringOrNull("category"),
                    interest = if (actionObj.has("interest") && !actionObj.isNull("interest")) actionObj.optDouble("interest").takeIf { !it.isNaN() } else null,
                    frequency = actionObj.optStringOrNull("frequency"),
                    items = actionObj.optJSONArray("items")?.let { arr ->
                        (0 until minOf(arr.length(), 20)).mapNotNull { i ->
                            val o = arr.optJSONObject(i) ?: return@mapNotNull null
                            val n = o.optStringOrNull("productName") ?: return@mapNotNull null
                            n to o.optInt("quantity", 1).coerceAtLeast(1)
                        }
                    }.orEmpty(),
                    date = actionObj.optStringOrNull("date")
                )

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val v = optString(key, "").trim()
        return if (v.isEmpty() || v.equals("null", ignoreCase = true)) null else v
    }

    /** Acciones que valen en cualquier negocio: meta del mes, aviso de cierre de caja y pedidos del Mercado. */

    /** Tarjeta para cambiar solo el precio de un producto (mantiene su costo, stock y categoría). */
    private suspend fun priceEdit(context: Context, productId: String, price: Double, label: String): NexiInlineAction? {
        val p = withContext(Dispatchers.IO) { AppDatabase.getDatabase(context).productDao().allProducts.firstOrNull { it.id == productId && !it.isDeleted } } ?: return null
        return NexiInlineAction(
            label = label,
            type = NexiInlineActionType.PRODUCTS_UPDATE_PRODUCT,
            style = NexiActionStyle.PRIMARY,
            entityId = p.id,
            entityName = p.nombre,
            amount = price,
            baseRate = p.precioCosto,
            quantity = p.stock,
            receiptText = p.categoria,
            requiresInlineForm = true
        )
    }
    private suspend fun generalAgentAction(
        context: Context,
        businessType: String,
        action: AgentAction
    ): NexiHotelBrain.NexiResponse? = when (action.type) {
        "REMEMBER" -> {
            val note = action.description?.trim().orEmpty()
            if (note.isBlank()) null else {
                NexiMemory.addNote(context, businessType, note)
                NexiHotelBrain.NexiResponse(
                    message = "📝 Lo recordaré: **$note**\nSi cambia, dime \"olvida lo de …\".",
                    soundType = NexiHotelBrain.SoundType.SUCCESS
                )
            }
        }
        "FORGET" -> {
            val q = action.description?.trim().orEmpty()
            val removed = NexiMemory.forget(context, businessType, q)
            NexiHotelBrain.NexiResponse(
                message = if (removed > 0) "🗑️ Listo, olvidé $removed nota(s)." else "No encontré una nota sobre eso." +
                    NexiMemory.notes(context, businessType).takeIf { it.isNotEmpty() }?.let { "\nLo que recuerdo: " + it.joinToString("; ") }.orEmpty(),
                soundType = NexiHotelBrain.SoundType.POP
            )
        }
        "PRICE_FIX" -> {
            if (businessType != "PRODUCTS") null
            else if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_modificar_el), soundType = NexiHotelBrain.SoundType.ALERT)
            } else {
                val tips = NexiSkillsPlus.priceTips(context)
                NexiHotelBrain.NexiResponse(
                    message = NexiSkillsPlus.priceTipsText(context) + if (tips.isNotEmpty()) "\n\nToca un producto para revisar y guardar el precio nuevo." else "",
                    soundType = NexiHotelBrain.SoundType.POP,
                    inlineActions = tips.take(8).mapNotNull { t -> priceEdit(context, t.id, t.suggested, "✏️ ${t.name.take(16)} → ${CurrencyManager.format(t.suggested, context)}") }
                )
            }
        }
        "PROMOTE_IDLE" -> {
            if (businessType != "PRODUCTS") null else {
                val idle = NexiSkillsPlus.idleProducts(context)
                if (idle.isEmpty()) NexiHotelBrain.NexiResponse(message = NexiSkillsPlus.idleText(context), soundType = NexiHotelBrain.SoundType.POP)
                else NexiHotelBrain.NexiResponse(
                    message = NexiSkillsPlus.idleText(context) +
                        "\n\nToca un producto para ponerle el precio de oferta (se ve igual en tu vitrina del Mercado), y comparte la promo con tus clientes.",
                    soundType = NexiHotelBrain.SoundType.POP,
                    inlineActions = listOf(
                        NexiInlineAction(
                            label = "📣 Compartir promo",
                            type = NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE,
                            style = NexiActionStyle.WHATSAPP,
                            concept = NexiSkillsPlus.promoMessage(context, idle),
                            requiresInlineForm = true
                        )
                    ) + idle.take(6).mapNotNull { p -> priceEdit(context, p.id, p.promoPrice, "🏷️ ${p.name.take(16)} a ${CurrencyManager.format(p.promoPrice, context)}") }
                )
            }
        }
        "CHANGE_SETTING" -> {
            val spec = action.description.orEmpty().trim().lowercase().let { s -> if (s.startsWith("cur:")) s.uppercase().replaceFirst("CUR:", "cur:") else s }
            NexiSettings.respond(context, spec) ?: NexiHotelBrain.NexiResponse(
                message = "Puedo cambiar el idioma, la moneda o mis sonidos. Dime, por ejemplo: \"pon la app en inglés\" o \"cambia la moneda a soles\".",
                soundType = NexiHotelBrain.SoundType.POP
            )
        }
        "INVITE_CLIENTS" -> {
            val list = NexiSkillsPlus.awayClients(context, businessType)
            NexiHotelBrain.NexiResponse(
                message = NexiSkillsPlus.awayText(context, businessType) +
                    if (list.isNotEmpty()) "\n\nToca un nombre y se abre WhatsApp con la invitación lista; tú la envías." else "",
                soundType = NexiHotelBrain.SoundType.POP,
                inlineActions = list.take(8).map { r ->
                    NexiInlineAction(
                        label = "💬 ${r.name.take(18)}",
                        type = NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE,
                        style = NexiActionStyle.WHATSAPP,
                        entityName = r.name,
                        phone = r.phone,
                        concept = NexiSkillsPlus.inviteMessage(context, businessType, r)
                    )
                }
            )
        }
        "SUPPLIER_ORDER" -> {
            if (businessType != "PRODUCTS") null else {
                val (summary, order) = NexiSkills.supplierOrderText(context)
                val digits = action.description?.filter { it.isDigit() || it == '+' }.orEmpty().takeIf { it.count(Char::isDigit) >= 7 }
                NexiHotelBrain.NexiResponse(
                    message = summary + if (order != null) "\n\nTe dejo el mensaje listo para el proveedor; puedes cambiarlo antes de enviarlo." else "",
                    soundType = NexiHotelBrain.SoundType.POP,
                    pendingInlineForm = order?.let {
                        NexiInlineAction(
                            label = "💬 Pedido al proveedor",
                            type = NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE,
                            style = NexiActionStyle.WHATSAPP,
                            entityName = action.clientName?.takeIf { n -> n.isNotBlank() },
                            phone = digits,
                            concept = it,
                            requiresInlineForm = true
                        )
                    }
                )
            }
        }
        "REMIND_DEBTORS" -> {
            if (businessType == "HOTEL") null else {
                val list = NexiSkills.debtReminders(context, businessType)
                if (list.isEmpty()) {
                    NexiHotelBrain.NexiResponse(message = "Nadie te debe ni está atrasado ahora. 🎉", soundType = NexiHotelBrain.SoundType.SUCCESS)
                } else {
                    val withPhone = list.filter { it.phone.count(Char::isDigit) >= 7 }
                    val noPhone = list.size - withPhone.size
                    NexiHotelBrain.NexiResponse(
                        message = "Tienes **${list.size}** por cobrar (${CurrencyManager.format(list.sumOf { it.amount }, context)}). " +
                            "Toca cada nombre y se abre WhatsApp con su recordatorio listo; tú lo envías.\n" +
                            list.take(8).joinToString("\n") { "• ${it.name}: ${CurrencyManager.format(it.amount, context)} (${it.detail})" } +
                            (if (list.size > 8) "\n…y ${list.size - 8} más." else "") +
                            (if (noPhone > 0) "\n$noPhone sin teléfono: se comparte el mensaje para que elijas a quién." else ""),
                        soundType = NexiHotelBrain.SoundType.POP,
                        inlineActions = list.take(8).map { r ->
                            NexiInlineAction(
                                label = "💬 ${r.name.take(18)}",
                                type = NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE,
                                style = NexiActionStyle.WHATSAPP,
                                entityName = r.name,
                                phone = r.phone,
                                concept = NexiSkills.reminderMessage(context, businessType, r)
                            )
                        }
                    )
                }
            }
        }
        "TEAM_TASK" -> {
            val owner = com.gomezmart.app.team.TeamWork.currentOwnerUid(context)
            val title = action.description?.trim().orEmpty()
            when {
                owner == null -> NexiHotelBrain.NexiResponse(message = "Inicia sesión para asignar tareas.", soundType = NexiHotelBrain.SoundType.ALERT)
                !com.gomezmart.app.team.TeamWork.canCoordinate(context) ->
                    NexiHotelBrain.NexiResponse(message = "No tienes permiso para asignar tareas al equipo.", soundType = NexiHotelBrain.SoundType.ALERT)
                else -> {
                    val status = com.gomezmart.app.team.TeamWork.refreshStatus(context, owner, businessType)
                    if (!status.enabled) {
                        NexiHotelBrain.NexiResponse(
                            message = "Las tareas del equipo son del plan PRO o Empresarial y necesitas al menos un colaborador. Puedes invitarlo desde Equipo.",
                            soundType = NexiHotelBrain.SoundType.POP
                        )
                    } else {
                        val who = action.clientName?.trim().orEmpty()
                        val person = if (who.isBlank()) null else NexiNameMatcher.match(who, status.people) { it.name }.unique
                        if (who.isNotBlank() && person == null) {
                            NexiHotelBrain.NexiResponse(
                                message = "No encontré a \"$who\" en tu equipo. Tu equipo: " + status.people.joinToString(", ") { it.name }.ifBlank { "nadie todavía" },
                                soundType = NexiHotelBrain.SoundType.POP
                            )
                        } else {
                            NexiHotelBrain.NexiResponse(
                                message = "¿Le asigno esta tarea a **${person?.name ?: "quien le toque según su rol"}**?",
                                soundType = NexiHotelBrain.SoundType.POP,
                                pendingInlineForm = NexiInlineAction(
                                    label = "👥 Asignar tarea",
                                    type = NexiInlineActionType.GENERAL_TEAM_TASK,
                                    style = NexiActionStyle.PRIMARY,
                                    entityId = person?.uid,
                                    entityName = person?.name,
                                    concept = title,
                                    receiptText = NexiSkills.guessTaskKind(businessType, title),
                                    requiresInlineForm = true
                                )
                            )
                        }
                    }
                }
            }
        }
        "MONTH_REPORT" -> {
            if (!NexiSkills.isPaidPlan(context)) {
                NexiHotelBrain.NexiResponse(message = "El reporte en PDF es parte de los planes de pago. Puedes verlo en Planes.", soundType = NexiHotelBrain.SoundType.POP)
            } else NexiHotelBrain.NexiResponse(
                message = "Armo el reporte del mes con ventas, cobros, deudas y tu meta. ¿Lo creo?",
                soundType = NexiHotelBrain.SoundType.POP,
                inlineActions = listOf(
                    NexiInlineAction(
                        label = "📄 Crear y compartir PDF",
                        type = NexiInlineActionType.GENERAL_MONTH_REPORT,
                        style = NexiActionStyle.PRIMARY,
                        receiptText = businessType
                    )
                )
            )
        }
        "REPLY_CUSTOMER" -> {
            val chats = NexiSkills.waitingCustomers(context)
            val name = action.clientName?.trim().orEmpty()
            val chat = when {
                chats.isNullOrEmpty() -> null
                name.isNotBlank() -> NexiNameMatcher.match(name, chats) { it.name }.unique
                chats.size == 1 -> chats.first()
                else -> null
            }
            when {
                chats == null -> NexiHotelBrain.NexiResponse(message = "No pude leer el chat de tus clientes ahora (sin conexión o el negocio no está publicado).", soundType = NexiHotelBrain.SoundType.ALERT)
                chats.isEmpty() -> NexiHotelBrain.NexiResponse(message = "No tienes clientes esperando respuesta. 👌", soundType = NexiHotelBrain.SoundType.POP)
                chat == null -> NexiHotelBrain.NexiResponse(message = "¿A cuál cliente respondo? " + chats.joinToString(", ") { it.name }, soundType = NexiHotelBrain.SoundType.POP)
                else -> NexiHotelBrain.NexiResponse(
                    message = "**${chat.name}** escribió:\n" + chat.lastMessages.takeLast(3).joinToString("\n") { "> $it" } +
                        "\n\nTe propongo esta respuesta; cámbiala si quieres antes de enviarla.",
                    soundType = NexiHotelBrain.SoundType.POP,
                    pendingInlineForm = NexiInlineAction(
                        label = "💬 Responder a ${chat.name.take(16)}",
                        type = NexiInlineActionType.GENERAL_REPLY_CUSTOMER,
                        style = NexiActionStyle.PRIMARY,
                        entityId = chat.customerUid,
                        entityName = chat.name,
                        concept = action.description?.trim().orEmpty(),
                        requiresInlineForm = true
                    )
                )
            }
        }
        "SET_ALERTS" -> {
            val off = NexiNameMatcher.normalize(action.description.orEmpty()).let { it == "off" || it.startsWith("apag") || it.startsWith("no") }
            NexiInsightsWorker.setEnabled(context, !off)
            NexiHotelBrain.NexiResponse(
                message = if (off) "🔕 Listo, ya no te aviso durante el día. Dime \"activa los avisos\" cuando quieras." else "🔔 Listo: te aviso durante el día solo cuando algo importe (stock que se acaba, atrasos, salidas vencidas).",
                soundType = NexiHotelBrain.SoundType.SUCCESS
            )
        }
        "SET_GOAL" -> {
            val amount = action.amount ?: 0.0
            val current = NexiGoals.getGoal(context, businessType)
            val what = when (businessType) {
                "LOANS" -> "cobrar"
                "HOTEL" -> "cobrar en hospedaje"
                else -> "vender"
            }
            NexiHotelBrain.NexiResponse(
                message = if (amount > 0) {
                    "¿Pongo como meta $what **${CurrencyManager.format(amount, context)}** este mes?" +
                        (current?.let { " (la meta actual es ${CurrencyManager.format(it, context)})" } ?: "")
                } else "¿Quito la meta de este mes?",
                soundType = NexiHotelBrain.SoundType.POP,
                pendingInlineForm = NexiInlineAction(
                    label = if (amount > 0) "🎯 Guardar meta" else "Quitar meta",
                    type = NexiInlineActionType.GENERAL_SET_GOAL,
                    style = NexiActionStyle.PRIMARY,
                    amount = amount.coerceAtLeast(0.0),
                    concept = businessType,
                    requiresInlineForm = true
                )
            )
        }
        "SET_CLOSE_REMINDER" -> {
            if (businessType != "PRODUCTS") {
                NexiHotelBrain.NexiResponse(message = "El aviso de cierre de caja es para la Tienda.", soundType = NexiHotelBrain.SoundType.POP)
            } else {
                val raw = action.description.orEmpty()
                val off = NexiNameMatcher.normalize(raw).let { it == "off" || it.startsWith("apag") || it.startsWith("ya no") || it.startsWith("quita") }
                val time = if (off) null else NexiCloseReminder.parseTime(raw)
                if (!off && time == null) {
                    NexiHotelBrain.NexiResponse(message = "¿A qué hora te recuerdo cerrar la caja? Por ejemplo: \"a las 9 pm\".", soundType = NexiHotelBrain.SoundType.POP)
                } else {
                    NexiHotelBrain.NexiResponse(
                        message = if (off) "¿Apago el aviso diario para cerrar la caja?"
                        else "Todos los días a las **${NexiCloseReminder.label(time!!.first, time.second)}** te aviso para cerrar la caja con el resumen hecho. ¿Lo activo?",
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = if (off) "Apagar aviso" else "⏰ Activar aviso",
                            type = NexiInlineActionType.PRODUCTS_SET_CLOSE_REMINDER,
                            style = NexiActionStyle.PRIMARY,
                            quantity = time?.first ?: -1,
                            extraDays = time?.second ?: 0,
                            requiresInlineForm = true
                        )
                    )
                }
            }
        }
        "ADVANCE_ORDER" -> {
            if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender), soundType = NexiHotelBrain.SoundType.ALERT)
            } else {
                val orders = NexiOrders.loadActive(context)
                when {
                    orders == null -> NexiHotelBrain.NexiResponse(message = "No pude leer los pedidos ahora. Revisa tu conexión.", soundType = NexiHotelBrain.SoundType.ALERT)
                    orders.isEmpty() -> NexiHotelBrain.NexiResponse(message = "No tienes pedidos pendientes ni en curso.", soundType = NexiHotelBrain.SoundType.POP)
                    else -> {
                        val name = action.clientName ?: action.description
                        val outcome = NexiNameMatcher.match(name.orEmpty(), orders) { it.buyerName.ifBlank { it.buyerNickname } }
                        val order = when {
                            !name.isNullOrBlank() -> outcome.unique
                            orders.size == 1 -> orders.first()
                            else -> null
                        }
                        if (order == null) {
                            NexiHotelBrain.NexiResponse(
                                message = "¿Cuál pedido? " + orders.take(6).joinToString("; ") {
                                    "${it.buyerName.ifBlank { it.buyerNickname.ifBlank { "Cliente" } }} (${NexiOrders.statusLabel(it.status)})"
                                },
                                soundType = NexiHotelBrain.SoundType.POP
                            )
                        } else {
                            val next = NexiOrders.nextStatus(order)
                            val who = order.buyerName.ifBlank { order.buyerNickname.ifBlank { "Cliente" } }
                            NexiHotelBrain.NexiResponse(
                                message = "Pedido de **$who** (${order.items.size} producto(s), ${CurrencyManager.format(order.totalAmount + order.deliveryFee, context)}): " +
                                    "está ${NexiOrders.statusLabel(order.status)}." + (next?.let { " ¿Lo paso a **${NexiOrders.statusLabel(it)}**?" } ?: ""),
                                soundType = NexiHotelBrain.SoundType.POP,
                                pendingInlineForm = next?.let {
                                    NexiInlineAction(
                                        label = "📦 Pasar a: ${NexiOrders.statusLabel(it)}",
                                        type = NexiInlineActionType.PRODUCTS_ADVANCE_ORDER,
                                        style = NexiActionStyle.PRIMARY,
                                        entityId = order.id,
                                        entityName = who,
                                        concept = NexiOrders.statusLabel(it),
                                        requiresInlineForm = true
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
        else -> null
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
        generalAgentAction(context, businessType, action)?.let { return it }

        if (businessType == "PRODUCTS") {
            return when (action.type) {
                "QUICK_SALE" -> {
                    val queryName = action.productName ?: action.description
                    val qty = (action.quantity ?: 1).coerceAtLeast(1)
                    val (matched, askMsg) = matchOrAsk(queryName, db.productDao().allProducts, "producto") { it.nombre }
                    if (matched != null) {
                        val total = matched.precioVenta * qty
                        val saleAction = NexiInlineAction(
                            label = "✅ Confirmar Venta ($qty × ${matched.nombre})",
                            type = NexiInlineActionType.PRODUCTS_QUICK_SALE,
                            style = NexiActionStyle.SUCCESS,
                            entityId = matched.id,
                            entityName = matched.nombre,
                            quantity = qty,
                            amount = total,
                            paymentMethod = action.paymentMethod ?: "EFECTIVO",
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            // El texto de confirmación sale de los datos reales, no de la IA (que podía
                            // decir "venta registrada" antes de que existiera la venta).
                            message = tr(com.gomezmart.app.R.string.c_confirma_la_venta_de_aqui_mismo, qty, matched.nombre, CurrencyManager.format(total, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = saleAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "PAY_DEBTOR" -> {
                    val name = action.clientName ?: action.description
                    val (debtor, askMsg) = matchOrAsk(name, db.debtorDao().getAllDebtors().filter { it.deudaTotal > 0.01 }, "deudor") { it.nombre }
                    if (debtor != null) {
                        val payAmt = action.amount?.takeIf { it > 0.0 } ?: debtor.deudaTotal
                        val payAction = NexiInlineAction(
                            label = "💰 Registrar Abono",
                            type = NexiInlineActionType.PRODUCTS_PAY_DEBTOR,
                            style = NexiActionStyle.SUCCESS,
                            entityId = debtor.id,
                            entityName = debtor.nombre,
                            phone = debtor.telefono,
                            amount = payAmt,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_el_abono_de_debe_en, debtor.nombre, CurrencyManager.format(payAmt, context), CurrencyManager.format(debtor.deudaTotal, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = payAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "MULTI_SALE" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender_en), soundType = NexiHotelBrain.SoundType.ALERT)
                    }
                    val catalog = db.productDao().allProducts.filter { !it.isDeleted }
                    val lines = mutableListOf<Pair<com.gomezmart.app.data.ProductEntity, Int>>()
                    for ((typed, qty) in action.items) {
                        val (p, ask) = matchOrAsk(typed, catalog, "producto") { it.nombre }
                        if (p == null) return NexiHotelBrain.NexiResponse(message = ask ?: tr(com.gomezmart.app.R.string.c_no_encontre, typed), soundType = defaultSound)
                        lines += p to qty
                    }
                    if (lines.isEmpty()) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_que_productos_y_cuantos_de_cada), soundType = defaultSound)
                    }
                    val merged = lines.groupBy { it.first.id }.map { (_, rows) -> rows.first().first to rows.sumOf { it.second } }
                    merged.firstOrNull { (p, q) -> p.stock < q }?.let { (p, q) ->
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_solo_quedan_de_pediste, p.stock, p.nombre, q),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val total = merged.sumOf { (p, q) -> p.precioVenta * q }
                    val detail = merged.joinToString("\n") { (p, q) -> "• $q × ${p.nombre} = ${CurrencyManager.format(p.precioVenta * q, context)}" }
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_ticket_total_confirma, detail, CurrencyManager.format(total, context)),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "🧾 Cobrar ${CurrencyManager.format(total, context)}",
                            type = NexiInlineActionType.PRODUCTS_MULTI_SALE,
                            style = NexiActionStyle.PRIMARY,
                            amount = total,
                            paymentMethod = action.paymentMethod ?: "EFECTIVO",
                            receiptText = NexiStoreOperations.encodeItems(merged.map { it.first.id to it.second }),
                            concept = detail,
                            requiresInlineForm = true
                        )
                    )
                }
                "SHARE_LAST_RECEIPT" -> {
                    val items = NexiStoreOperations.lastTransaction(context)
                    if (items.isEmpty()) {
                        return NexiHotelBrain.NexiResponse(message = "No encontré ventas en los últimos 30 días.", soundType = defaultSound)
                    }
                    val total = items.sumOf { it.total }
                    val when_ = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(items.first().timestamp))
                    NexiHotelBrain.NexiResponse(
                        message = "Última venta ($when_): " + items.take(4).joinToString(", ") { "${it.cantidad} × ${it.nombreProducto}" } +
                            (if (items.size > 4) " y ${items.size - 4} más" else "") + ", total **${CurrencyManager.format(total, context)}**. Toca para enviar el comprobante.",
                        soundType = NexiHotelBrain.SoundType.POP,
                        inlineActions = listOf(
                            NexiInlineAction(
                                label = "📄 Enviar comprobante",
                                type = NexiInlineActionType.PRODUCTS_SHARE_LAST_RECEIPT,
                                style = NexiActionStyle.WHATSAPP
                            )
                        )
                    )
                }
                "CLOSE_CASH" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_cerrar_la), soundType = NexiHotelBrain.SoundType.ALERT)
                    }
                    val open = NexiStoreOperations.openCashSummary(context)
                        ?: return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_hay_una_caja_abierta_ahora), soundType = defaultSound)
                    val s = open.second
                    NexiHotelBrain.NexiResponse(
                        message = NexiSkillsPlus.cashCloseText(context) ?: tr(com.gomezmart.app.R.string.c_deberia_haber_en_efectivo_cuenta_y, CurrencyManager.format(s.expectedCash, context)),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "🔒 Cerrar caja",
                            type = NexiInlineActionType.PRODUCTS_CLOSE_CASH,
                            style = NexiActionStyle.PRIMARY,
                            baseRate = s.expectedCash,
                            amount = action.amount?.takeIf { it >= 0 } ?: s.expectedCash,
                            requiresInlineForm = true
                        )
                    )
                }
                "CREDIT_SALE" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender_en), soundType = NexiHotelBrain.SoundType.ALERT)
                    }
                    val (matched, askMsg) = matchOrAsk(action.productName, db.productDao().allProducts.filter { !it.isDeleted }, "producto") { it.nombre }
                    if (matched == null) {
                        return NexiHotelBrain.NexiResponse(message = askMsg ?: tr(com.gomezmart.app.R.string.c_que_producto_vas_a_fiar_y), soundType = defaultSound)
                    }
                    val qty = (action.quantity ?: 1).coerceAtLeast(1)
                    if (matched.stock < qty) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_solo_quedan_de_no_alcanza_para, matched.stock, matched.nombre, qty),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    // Si el cliente ya es deudor, se usa su nombre tal cual (para sumarle la deuda).
                    val typedClient = action.clientName.orEmpty().trim()
                    val debtorMatch = NexiNameMatcher.match(typedClient, db.debtorDao().getAllDebtors().filter { !it.isDeleted }) { it.nombre }
                    if (typedClient.isNotBlank() && debtorMatch.ambiguous) {
                        return NexiHotelBrain.NexiResponse(
                            message = NexiNameMatcher.askMessage(typedClient, debtorMatch, "cliente") { it.nombre },
                            soundType = NexiHotelBrain.SoundType.POP
                        )
                    }
                    val debtor = debtorMatch.unique?.takeIf { NexiNameMatcher.score(typedClient, it.nombre) >= 80 }
                    val clientName = debtor?.nombre ?: typedClient
                    NexiHotelBrain.NexiResponse(
                        message = if (debtor != null) {
                            tr(com.gomezmart.app.R.string.c_ya_debe_esto_se_le_suma, debtor.nombre, CurrencyManager.format(debtor.deudaTotal, context))
                        } else {
                            tr(com.gomezmart.app.R.string.c_fiado_de_confirma, qty, matched.nombre, CurrencyManager.format(matched.precioVenta * qty, context))
                        },
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "📝 Fiado ${matched.nombre}",
                            type = NexiInlineActionType.PRODUCTS_CREDIT_SALE,
                            style = NexiActionStyle.PRIMARY,
                            entityId = matched.id,
                            entityName = matched.nombre,
                            amount = matched.precioVenta,
                            quantity = qty,
                            concept = clientName,
                            requiresInlineForm = true
                        )
                    )
                }
                "UPDATE_PRODUCT" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_modificar_el), soundType = NexiHotelBrain.SoundType.ALERT)
                    }
                    val (matched, askMsg) = matchOrAsk(action.productName, db.productDao().allProducts.filter { !it.isDeleted }, "producto") { it.nombre }
                    if (matched == null) {
                        return NexiHotelBrain.NexiResponse(message = askMsg ?: tr(com.gomezmart.app.R.string.c_que_producto_quieres_cambiar), soundType = defaultSound)
                    }
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_cambios_para_precio_actual_stock_revisa, matched.nombre, CurrencyManager.format(matched.precioVenta, context), matched.stock),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "✏️ Editar ${matched.nombre}",
                            type = NexiInlineActionType.PRODUCTS_UPDATE_PRODUCT,
                            style = NexiActionStyle.PRIMARY,
                            entityId = matched.id,
                            entityName = action.description?.takeIf { it.isNotBlank() && it.length <= 80 } ?: matched.nombre,
                            amount = action.amount?.takeIf { it > 0 } ?: matched.precioVenta,
                            baseRate = action.cost?.takeIf { it >= 0 } ?: matched.precioCosto,
                            quantity = action.quantity ?: matched.stock,
                            receiptText = action.category ?: matched.categoria,
                            requiresInlineForm = true
                        )
                    )
                }
                "CREATE_PRODUCT" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_agregar_productos_2),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val name = (action.productName ?: action.description).orEmpty().trim()
                    // Si ya existe con ese nombre exacto, se ofrece reponer en lugar de duplicar.
                    val existing = name.takeIf { it.isNotBlank() }?.let { n ->
                        db.productDao().allProducts.firstOrNull { !it.isDeleted && NexiNameMatcher.normalize(it.nombre) == NexiNameMatcher.normalize(n) }
                    }
                    if (existing != null) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_ya_tienes_stock_precio_cuantas_unidades, existing.nombre, existing.stock, CurrencyManager.format(existing.precioVenta, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = NexiInlineAction(
                                label = "📦 Reponer ${existing.nombre}",
                                type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT,
                                style = NexiActionStyle.PRIMARY,
                                entityId = existing.id,
                                entityName = existing.nombre,
                                quantity = (action.quantity ?: 1).coerceAtLeast(1),
                                requiresInlineForm = true
                            )
                        )
                    }
                    val form = NexiInlineAction(
                        label = "🆕 Registrar ${name.ifBlank { "producto" }}",
                        type = NexiInlineActionType.PRODUCTS_CREATE_PRODUCT,
                        style = NexiActionStyle.PRIMARY,
                        entityName = name,
                        amount = action.amount?.takeIf { it > 0 } ?: 0.0,
                        baseRate = action.cost?.takeIf { it > 0 } ?: 0.0,
                        quantity = action.quantity ?: 0,
                        concept = action.category,
                        requiresInlineForm = true
                    )
                    val missing = buildList {
                        if (name.isBlank()) add("el nombre")
                        if ((action.amount ?: 0.0) <= 0.0) add("el precio")
                    }
                    NexiHotelBrain.NexiResponse(
                        message = if (missing.isEmpty()) {
                            tr(com.gomezmart.app.R.string.c_te_prepare_revisa_los_datos_y, name)
                        } else {
                            tr(com.gomezmart.app.R.string.c_te_deje_el_producto_listo_para, missing.joinToString(" y "))
                        },
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = form
                    )
                }
                "RESTOCK_PRODUCT" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_modificar_el_2),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val queryName = action.productName ?: action.description
                    val qty = action.quantity ?: 0
                    val (matched, askMsg) = matchOrAsk(queryName, db.productDao().allProducts, "producto") { it.nombre }
                    if (matched != null && qty > 0) {
                        val restockAction = NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_confirmar_reposicion),
                            type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT,
                            style = NexiActionStyle.PRIMARY,
                            entityId = matched.id,
                            entityName = matched.nombre,
                            quantity = qty,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_la_reposicion_de_unidad_es, qty, matched.nombre, matched.stock),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = restockAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "PAY_COMMITMENT" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_pagar_compromisos_2),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val q = action.description.orEmpty()
                    val match = db.commitmentDao().getActiveCommitmentsOnce().firstOrNull {
                        q.isBlank() || it.description.contains(q, ignoreCase = true)
                    }
                    if (match != null) {
                        val payCommitAction = NexiInlineAction(
                            label = "✅ Confirmar Pago",
                            type = NexiInlineActionType.PRODUCTS_PAY_COMMITMENT,
                            style = NexiActionStyle.SUCCESS,
                            entityId = match.id,
                            entityName = match.description,
                            amount = match.amount,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_marcar_como_pagado, output.reply, match.description, CurrencyManager.format(match.amount, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = payCommitAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                    }
                }
                "REGISTER_EXPENSE" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val amount = action.amount ?: 0.0
                    val desc = action.description ?: "Gasto operativo"
                    if (amount > 0.0) {
                        val expenseAction = NexiInlineAction(
                            label = "💸 Confirmar Gasto",
                            type = NexiInlineActionType.PRODUCTS_REGISTER_EXPENSE,
                            style = NexiActionStyle.PRIMARY,
                            concept = desc,
                            amount = amount,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_registrar_el_gasto_por, output.reply, desc, CurrencyManager.format(amount, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = expenseAction
                        )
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
                "REGISTER_CLIENT" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_cliente), soundType = NexiHotelBrain.SoundType.ALERT)
                    }
                    val typed = action.clientName.orEmpty().trim()
                    val existing = db.loanDao().getAllClientsOnce().firstOrNull {
                        !it.isDeleted && typed.isNotBlank() && NexiNameMatcher.normalize(it.name) == NexiNameMatcher.normalize(typed)
                    }
                    if (existing != null) {
                        return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_ya_esta_registrado_le_hago_un, existing.name), soundType = NexiHotelBrain.SoundType.POP)
                    }
                    val phone = action.description?.filter { it.isDigit() || it == '+' }?.takeIf { it.length >= 6 }
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_completa_los_datos_del_cliente_y),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "👤 Nuevo cliente",
                            type = NexiInlineActionType.LOANS_REGISTER_CLIENT,
                            style = NexiActionStyle.PRIMARY,
                            entityName = typed,
                            phone = phone,
                            requiresInlineForm = true
                        )
                    )
                }
                "CREATE_LOAN" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_prestam_2),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val typed = (action.clientName ?: action.description).orEmpty().trim()
                    val clients = db.loanDao().getAllClientsOnce().filter { !it.isDeleted }
                    val outcome = NexiNameMatcher.match(typed, clients) { it.name }
                    if (typed.isNotBlank() && outcome.ambiguous) {
                        return NexiHotelBrain.NexiResponse(
                            message = NexiNameMatcher.askMessage(typed, outcome, "cliente") { it.name } + tr(com.gomezmart.app.R.string.c_si_es_un_cliente_nuevo_dime),
                            soundType = NexiHotelBrain.SoundType.POP
                        )
                    }
                    // Solo se usa un cliente existente si el nombre coincide de verdad (exacto o empieza igual).
                    val client = outcome.unique?.takeIf { NexiNameMatcher.score(typed, it.name) >= 80 }
                    val activeLoan = client?.let { c ->
                        db.loanDao().getLoansByClientSync(c.id)
                            .filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
                            .maxByOrNull { it.createdAt }
                    }
                    val freq = NexiLoanOperations.normalizeFrequency(action.frequency ?: activeLoan?.frequency)
                    val form = NexiInlineAction(
                        label = if (activeLoan != null) "➕ Aumentar deuda" else tr(com.gomezmart.app.R.string.c_nuevo_prestamo),
                        type = NexiInlineActionType.LOANS_CREATE_LOAN,
                        style = NexiActionStyle.PRIMARY,
                        entityId = activeLoan?.id,
                        entityName = client?.name ?: typed,
                        amount = action.amount?.takeIf { it > 0 } ?: 0.0,
                        baseRate = action.interest ?: activeLoan?.interestRate ?: 0.0,
                        quantity = action.quantity ?: if (freq == "DAILY") 24 else if (freq == "WEEKLY") 4 else 1,
                        concept = freq,
                        requiresInlineForm = true
                    )
                    val message = when {
                        activeLoan != null -> {
                            val pending = db.loanDao().getInstallmentsByLoanSync(activeLoan.id)
                                .filter { !it.isDeleted && it.status != "PAID" }
                                .sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }
                            "**${client?.name}** ya tiene un préstamo activo y debe **${CurrencyManager.format(pending, context)}**. " +
                                tr(com.gomezmart.app.R.string.c_lo_nuevo_se_suma_a_ese)
                        }
                        typed.isBlank() || (action.amount ?: 0.0) <= 0.0 -> tr(com.gomezmart.app.R.string.c_te_deje_el_prestamo_listo_completa)
                        client == null -> tr(com.gomezmart.app.R.string.c_es_un_cliente_nuevo_lo_registro, typed)
                        else -> tr(com.gomezmart.app.R.string.c_prestamo_para_listo_revisa_y_confirma, client.name)
                    }
                    NexiHotelBrain.NexiResponse(message = message, soundType = NexiHotelBrain.SoundType.POP, pendingInlineForm = form)
                }
                "COLLECT_INSTALLMENT" -> {
                    val cName = action.clientName ?: action.description.orEmpty()
                    val (client, askMsg) = matchOrAsk(cName, db.loanDao().getAllClientsOnce().filter { !it.isDeleted }, "cliente") { it.name }
                    val loan = client?.let { c ->
                        db.loanDao().getLoansByClientSync(c.id).firstOrNull { it.status == "ACTIVE" || it.status == "OVERDUE" }
                    }
                    val nextInst = loan?.let { l ->
                        db.loanDao().getInstallmentsByLoanSync(l.id)
                            .filter { it.status != "PAID" }
                            .minByOrNull { it.dueDate }
                    }
                    if (client != null && nextInst != null) {
                        val remaining = (nextInst.amount - nextInst.amountPaid).coerceAtLeast(0.0)
                        val payAmt = action.amount?.takeIf { it > 0.0 } ?: remaining
                        val collectAction = NexiInlineAction(
                            label = "💰 Confirmar Cobro",
                            type = NexiInlineActionType.LOANS_COLLECT_INSTALLMENT,
                            style = NexiActionStyle.SUCCESS,
                            entityId = nextInst.id,
                            entityName = client.name,
                            phone = client.phone,
                            amount = payAmt,
                            concept = "Cuota #${nextInst.installmentNumber}",
                            paymentMethod = action.paymentMethod ?: "Efectivo",
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_el_cobro_de_cuota_de, nextInst.installmentNumber, client.name, CurrencyManager.format(payAmt, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = collectAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "POSTPONE_INSTALLMENT" -> {
                    val canPostpone = com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_COLLECT) ||
                        com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)
                    if (!canPostpone) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_prorrogar_cuotas_2),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val cName = action.clientName ?: action.description.orEmpty()
                    val (client, askMsg) = matchOrAsk(cName, db.loanDao().getAllClientsOnce().filter { !it.isDeleted }, "cliente") { it.name }
                    val loan = client?.let { c ->
                        db.loanDao().getLoansByClientSync(c.id).firstOrNull { it.status == "ACTIVE" || it.status == "OVERDUE" }
                    }
                    val nextInst = loan?.let { l ->
                        db.loanDao().getInstallmentsByLoanSync(l.id)
                            .filter { it.status != "PAID" }
                            .minByOrNull { it.dueDate }
                    }
                    if (nextInst != null) {
                        val extraDays = (action.nights ?: 1).coerceAtLeast(1)
                        val postponeAction = NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_confirmar_prorroga),
                            type = NexiInlineActionType.LOANS_POSTPONE_INSTALLMENT,
                            style = NexiActionStyle.PRIMARY,
                            entityId = nextInst.id,
                            entityName = client?.name,
                            extraDays = extraDays,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_prorrogar_dia_s_la_cuota, extraDays, client?.name ?: "este cliente"),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = postponeAction
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "WHATSAPP_CLIENT" -> {
                    val cName = action.clientName ?: action.description.orEmpty()
                    val (client, askMsg) = matchOrAsk(cName, db.loanDao().getAllClientsOnce().filter { !it.isDeleted }, "cliente") { it.name }
                    if (client != null) {
                        val loan = db.loanDao().getLoansByClientSync(client.id)
                            .firstOrNull { it.status == "ACTIVE" || it.status == "OVERDUE" }
                        val nextInst = loan?.let { l ->
                            db.loanDao().getInstallmentsByLoanSync(l.id)
                                .filter { it.status != "PAID" }
                                .minByOrNull { it.dueDate }
                        }
                        val rem = nextInst?.let { (it.amount - it.amountPaid).coerceAtLeast(0.0) } ?: 0.0
                        NexiHotelBrain.NexiResponse(
                            message = output.reply,
                            soundType = NexiHotelBrain.SoundType.POP,
                            inlineActions = listOf(
                                NexiInlineAction(
                                    label = "💬 Enviar WhatsApp a ${client.name.substringBefore(" ")}",
                                    type = NexiInlineActionType.LOANS_WHATSAPP_CLIENT,
                                    style = NexiActionStyle.WHATSAPP,
                                    entityName = client.name,
                                    phone = client.phone,
                                    amount = rem,
                                    concept = nextInst?.let { "Cuota #${it.installmentNumber}" }
                                )
                            )
                        )
                    } else {
                        NexiHotelBrain.NexiResponse(message = askMsg ?: notDoneReply(output.reply), soundType = defaultSound)
                    }
                }
                "REGISTER_LOAN_EXPENSE" -> {
                    if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_EXPENSES)) {
                        return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos_4),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                    }
                    val amount = action.amount ?: 0.0
                    val desc = action.description?.trim().takeUnless { it.isNullOrEmpty() } ?: "Gasto operativo"
                    if (amount > 0.0) {
                        val loanExpenseAction = NexiInlineAction(
                            label = "💸 Confirmar Gasto",
                            type = NexiInlineActionType.LOANS_REGISTER_EXPENSE,
                            style = NexiActionStyle.PRIMARY,
                            concept = desc,
                            amount = amount,
                            requiresInlineForm = true
                        )
                        NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_confirma_registrar_el_gasto_por, output.reply, desc, CurrencyManager.format(amount, context)),
                            soundType = NexiHotelBrain.SoundType.POP,
                            pendingInlineForm = loanExpenseAction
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
            "CHECK_OUT_ROOM" -> {
                val roomNum = action.roomNumber
                val summary = if (!roomNum.isNullOrBlank()) {
                    NexiBusinessOperations.getHotelAccountSummary(context, roomNumber = roomNum)
                } else null
                if (summary != null) {
                    val checkOutAction = NexiInlineAction(
                        label = "✅ Confirmar Check-Out",
                        type = NexiInlineActionType.HOTEL_CHECK_OUT,
                        style = NexiActionStyle.DANGER,
                        roomId = summary.room.id,
                        roomNumber = summary.room.number,
                        bookingId = summary.booking.id,
                        entityName = summary.booking.guestName,
                        phone = summary.booking.guestPhone,
                        amount = action.amount ?: summary.balance,
                        baseRate = summary.room.baseRate,
                        paymentMethod = action.paymentMethod ?: "EFECTIVO",
                        requiresInlineForm = true
                    )
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = checkOutAction
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "EXTEND_STAY" -> {
                val roomNum = action.roomNumber
                val summary = if (!roomNum.isNullOrBlank()) {
                    NexiBusinessOperations.getHotelAccountSummary(context, roomNumber = roomNum)
                } else null
                if (summary != null) {
                    val nights = (action.nights ?: 1).coerceAtLeast(1)
                    val outcome = NexiActionExecutor.execute(
                        context,
                        NexiInlineAction(
                            label = "Extender",
                            type = NexiInlineActionType.HOTEL_EXTEND_STAY,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            bookingId = summary.booking.id,
                            entityName = summary.booking.guestName,
                            extraDays = nights,
                            baseRate = summary.room.baseRate
                        )
                    )
                    NexiHotelBrain.NexiResponse(
                        message = outcome.message,
                        soundType = outcome.soundType,
                        actionCompleted = outcome.dataChanged,
                        reactionType = outcome.reactionType,
                        inlineActions = outcome.followUpActions,
                        undoToken = outcome.undoToken
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "REGISTER_ROOM_PAYMENT" -> {
                val roomNum = action.roomNumber
                val summary = if (!roomNum.isNullOrBlank()) {
                    NexiBusinessOperations.getHotelAccountSummary(context, roomNumber = roomNum)
                } else null
                if (summary != null) {
                    val payAmt = action.amount?.takeIf { it > 0.0 } ?: summary.balance
                    val payAction = NexiInlineAction(
                        label = "💰 Confirmar Pago",
                        type = NexiInlineActionType.HOTEL_REGISTER_PAYMENT,
                        style = NexiActionStyle.SUCCESS,
                        roomId = summary.room.id,
                        roomNumber = summary.room.number,
                        bookingId = summary.booking.id,
                        entityName = summary.booking.guestName,
                        phone = summary.booking.guestPhone,
                        amount = payAmt,
                        paymentMethod = action.paymentMethod ?: "EFECTIVO",
                        requiresInlineForm = true
                    )
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = payAction
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "RESOLVE_MAINTENANCE" -> {
                val roomNum = action.roomNumber
                val room = if (!roomNum.isNullOrBlank()) db.hotelDao().getRoomByNumber(roomNum) else null
                val pending = db.hotelDao().getAllMaintenanceReports().first()
                    .firstOrNull { it.status == "PENDING" && (room == null || it.roomId == room.id) }
                if (pending != null) {
                    val outcome = NexiActionExecutor.execute(
                        context,
                        NexiInlineAction(
                            label = "Marcar Reparada",
                            type = NexiInlineActionType.HOTEL_RESOLVE_MAINTENANCE,
                            entityId = pending.id,
                            roomId = pending.roomId,
                            roomNumber = room?.number
                        )
                    )
                    NexiHotelBrain.NexiResponse(
                        message = outcome.message,
                        soundType = outcome.soundType,
                        actionCompleted = outcome.dataChanged,
                        reactionType = outcome.reactionType,
                        undoToken = outcome.undoToken
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "WHATSAPP_GUEST" -> {
                val roomNum = action.roomNumber
                val summary = if (!roomNum.isNullOrBlank()) {
                    NexiBusinessOperations.getHotelAccountSummary(context, roomNumber = roomNum)
                } else null
                if (summary != null) {
                    NexiHotelBrain.NexiResponse(
                        message = output.reply,
                        soundType = NexiHotelBrain.SoundType.POP,
                        inlineActions = listOf(
                            NexiInlineAction(
                                label = "💬 Abrir WhatsApp (${summary.booking.guestName.substringBefore(" ")})",
                                type = NexiInlineActionType.HOTEL_WHATSAPP_GUEST,
                                style = NexiActionStyle.WHATSAPP,
                                roomId = summary.room.id,
                                roomNumber = summary.room.number,
                                bookingId = summary.booking.id,
                                entityName = summary.booking.guestName,
                                phone = summary.booking.guestPhone,
                                amount = summary.balance
                            )
                        )
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = output.reply, soundType = defaultSound)
                }
            }

            "OPEN_ROOM" -> {
                val roomNum = action.roomNumber
                val summary = if (!roomNum.isNullOrBlank()) {
                    NexiBusinessOperations.getHotelAccountSummary(context, roomNumber = roomNum)
                } else null
                if (summary != null) {
                    // En lugar de expulsar al usuario a otra pantalla, mostramos controles inline completos
                    val balFmt = CurrencyManager.format(summary.balance, context)
                    val inlineOps = mutableListOf(
                        NexiInlineAction(
                            label = "✅ Check-Out",
                            type = NexiInlineActionType.HOTEL_CHECK_OUT,
                            style = NexiActionStyle.DANGER,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            bookingId = summary.booking.id,
                            entityName = summary.booking.guestName,
                            phone = summary.booking.guestPhone,
                            amount = summary.balance,
                            baseRate = summary.room.baseRate,
                            requiresInlineForm = true
                        ),
                        NexiInlineAction(
                            label = "🌙 +1 Noche",
                            type = NexiInlineActionType.HOTEL_EXTEND_STAY,
                            style = NexiActionStyle.PRIMARY,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            bookingId = summary.booking.id,
                            entityName = summary.booking.guestName,
                            extraDays = 1,
                            baseRate = summary.room.baseRate
                        )
                    )
                    if (summary.balance > 0.01) {
                        inlineOps.add(
                            NexiInlineAction(
                                label = "💰 Cobrar $balFmt",
                                type = NexiInlineActionType.HOTEL_REGISTER_PAYMENT,
                                style = NexiActionStyle.SUCCESS,
                                roomId = summary.room.id,
                                roomNumber = summary.room.number,
                                bookingId = summary.booking.id,
                                entityName = summary.booking.guestName,
                                amount = summary.balance,
                                requiresInlineForm = true
                            )
                        )
                    }
                    inlineOps.add(
                        NexiInlineAction(
                            label = "↗️ Ver ficha completa",
                            type = NexiInlineActionType.HOTEL_OPEN_ROOM,
                            style = NexiActionStyle.LINK,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number
                        )
                    )
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_hab_saldo, output.reply, summary.room.number, summary.booking.guestName, balFmt),
                        soundType = NexiHotelBrain.SoundType.POP,
                        inlineActions = inlineOps
                    )
                } else {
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
            }

            "CREATE_RESERVATION" -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_BOOKINGS) &&
                    !com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_FRONTDESK)
                ) {
                    return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_hacer_reservas), soundType = NexiHotelBrain.SoundType.ALERT)
                }
                val checkIn = NexiHotelOperations.parseDate(action.date)
                    ?: return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_para_que_fecha_es_la_reserva), soundType = defaultSound)
                val nights = (action.nights ?: 1).coerceIn(1, 365)
                val free = NexiHotelOperations.availableRooms(context, checkIn, nights)
                val room = if (!action.roomNumber.isNullOrBlank()) {
                    free.firstOrNull { it.number.equals(action.roomNumber.trim(), ignoreCase = true) }
                        ?: return NexiHotelBrain.NexiResponse(
                            message = "La habitación **${action.roomNumber}** no está libre del ${NexiHotelOperations.formatDate(checkIn)} por $nights noche(s)." +
                                if (free.isEmpty()) " No hay otras libres en esas fechas." else " Libres: ${free.take(8).joinToString(", ") { it.number }}.",
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                } else {
                    free.firstOrNull()
                        ?: return NexiHotelBrain.NexiResponse(
                            message = tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_libres_del_por, NexiHotelOperations.formatDate(checkIn), nights),
                            soundType = NexiHotelBrain.SoundType.ALERT
                        )
                }
                NexiHotelBrain.NexiResponse(
                    message = "Habitación **${room.number}** libre del ${NexiHotelOperations.formatDate(checkIn)} por $nights noche(s) " +
                        tr(com.gomezmart.app.R.string.c_revisa_y_confirma, CurrencyManager.format(room.baseRate * nights, context)),
                    soundType = NexiHotelBrain.SoundType.POP,
                    pendingInlineForm = NexiInlineAction(
                        label = "📅 Reservar Hab. ${room.number}",
                        type = NexiInlineActionType.HOTEL_CREATE_RESERVATION,
                        style = NexiActionStyle.PRIMARY,
                        roomId = room.id,
                        roomNumber = room.number,
                        entityName = action.guestName.orEmpty(),
                        phone = action.guestPhone,
                        baseRate = room.baseRate,
                        extraDays = nights,
                        amount = action.amount?.takeIf { it > 0 } ?: 0.0,
                        receiptText = NexiHotelOperations.formatDate(checkIn),
                        requiresInlineForm = true
                    )
                )
            }

            "CANCEL_RESERVATION", "MOVE_RESERVATION" -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_BOOKINGS) &&
                    !com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_FRONTDESK)
                ) {
                    return NexiHotelBrain.NexiResponse(message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_hacer_reservas), soundType = NexiHotelBrain.SoundType.ALERT)
                }
                val isMove = action.type == "MOVE_RESERVATION"
                // Para mover, la habitación nueva viene en description ("hab:204"); roomNumber sirve para ubicar la reserva.
                val newRoom = Regex("hab(?:itacion|itación)?\\s*:?\\s*(\\w*\\d\\w*)", RegexOption.IGNORE_CASE)
                    .find(action.description.orEmpty())?.groupValues?.get(1)
                val (booking, problem) = NexiHotelOperations.findUpcomingReservation(context, action.guestName, action.roomNumber)
                if (booking == null) {
                    return NexiHotelBrain.NexiResponse(message = problem ?: "No encontré esa reserva.", soundType = defaultSound)
                }
                val room = db.hotelDao().getRoomById(booking.roomId)
                val nightsNow = NexiHotelOperations.nightsLabel(booking)
                val current = "**${booking.guestName}**, habitación ${room?.number ?: "?"}, llega el ${NexiHotelOperations.formatDate(booking.checkInDate)} ($nightsNow noche(s))"
                if (!isMove) {
                    NexiHotelBrain.NexiResponse(
                        message = "Reserva de $current. ¿La cancelo?",
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "🗑️ Cancelar reserva",
                            type = NexiInlineActionType.HOTEL_CANCEL_RESERVATION,
                            style = NexiActionStyle.DANGER,
                            bookingId = booking.id,
                            roomNumber = room?.number,
                            entityName = booking.guestName,
                            amount = booking.deposit,
                            receiptText = NexiHotelOperations.formatDate(booking.checkInDate),
                            requiresInlineForm = true
                        )
                    )
                } else {
                    val newDate = NexiHotelOperations.parseDate(action.date) ?: booking.checkInDate
                    NexiHotelBrain.NexiResponse(
                        message = "Reserva de $current. Revisa los datos nuevos y confirma.",
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = NexiInlineAction(
                            label = "📅 Mover reserva",
                            type = NexiInlineActionType.HOTEL_MOVE_RESERVATION,
                            style = NexiActionStyle.PRIMARY,
                            bookingId = booking.id,
                            roomNumber = newRoom ?: room?.number,
                            entityName = booking.guestName,
                            extraDays = (action.nights ?: nightsNow).coerceIn(1, 365),
                            receiptText = NexiHotelOperations.formatDate(newDate),
                            requiresInlineForm = true
                        )
                    )
                }
            }

            "START_CHECK_IN" -> {
                val room = if (!action.roomNumber.isNullOrBlank()) {
                    db.hotelDao().getRoomByNumber(action.roomNumber)
                } else {
                    db.hotelDao().getAllRoomsOnce().firstOrNull {
                        HotelRoomMarketplaceReadiness.isRoomFree(it.status)
                    }
                }
                if (room != null && room.status != "OCCUPIED") {
                    // Ofrecemos Check-In inline dentro de Nexi para no cambiar de pantalla
                    val quickCheckIn = NexiInlineAction(
                        label = "🔑 Check-In Hab. ${room.number}",
                        type = NexiInlineActionType.HOTEL_QUICK_CHECK_IN,
                        style = NexiActionStyle.PRIMARY,
                        roomId = room.id,
                        roomNumber = room.number,
                        entityName = action.guestName,
                        concept = action.guestDoc,
                        phone = action.guestPhone,
                        baseRate = room.baseRate,
                        extraDays = (action.nights ?: 1).coerceAtLeast(1),
                        amount = action.amount ?: 0.0,
                        requiresInlineForm = true
                    )
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_habitacion_noche_lista_para_el_ingreso, room.number, CurrencyManager.format(room.baseRate, context)),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = quickCheckIn
                    )
                } else {
                    NexiHotelBrain.NexiResponse(message = run {
                        val free = db.hotelDao().getAllRoomsOnce().filter { !it.isDeleted && HotelRoomMarketplaceReadiness.isRoomFree(it.status) }.map { it.number }
                        when {
                            room != null -> "La habitación **${room.number}** está ocupada. " + if (free.isEmpty()) "No hay habitaciones libres ahora." else tr(com.gomezmart.app.R.string.c_libres_en_cual_lo_hospedo, free.take(8).joinToString(", "))
                            free.isEmpty() -> tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_libres_ahora)
                            else -> tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_libres, action.roomNumber, free.take(8).joinToString(", "))
                        }
                    }, soundType = defaultSound)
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
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                    return NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos),
                        soundType = NexiHotelBrain.SoundType.ALERT
                    )
                }
                val amount = action.amount ?: 0.0
                val desc = action.description ?: tr(com.gomezmart.app.R.string.c_gasto_operativo_de_hotel)
                if (amount > 0.0) {
                    val hotelExpenseAction = NexiInlineAction(
                        label = "💸 Confirmar Gasto",
                        type = NexiInlineActionType.HOTEL_REGISTER_EXPENSE,
                        style = NexiActionStyle.PRIMARY,
                        concept = desc,
                        amount = amount,
                        requiresInlineForm = true
                    )
                    NexiHotelBrain.NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_confirma_registrar_el_gasto_de_hotel, output.reply, desc, CurrencyManager.format(amount, context)),
                        soundType = NexiHotelBrain.SoundType.POP,
                        pendingInlineForm = hotelExpenseAction
                    )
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
                val desc = action.description ?: tr(com.gomezmart.app.R.string.c_averia_reportada)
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

    /** Enmascara DNI/teléfono antes de incluirlos en el prompt enviado a la IA (deja solo los últimos 3 dígitos). */
    internal fun maskPiiTail(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isBlank()) return "-"
        if (cleaned.length <= 3) return "***"
        return "***${cleaned.takeLast(3)}"
    }
}
