package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

object GeminiHelper {

    /**
     * Modelo principal y ultra-rápido de Google Gemini en Vertex AI (plan Blaze).
     */
    const val PRIMARY_MODEL = "gemini-3.5-flash-lite"

    /**
     * Envía un prompt a Gemini usando Firebase AI Logic (Vertex AI global) con respaldo
     * automático a la Cloud Function autenticada `nexiAiProxy`.
     */
    private suspend fun askGemini(prompt: String): String? {
        try {
            val genModel = Firebase.ai(backend = GenerativeBackend.agentPlatform("global"))
                .generativeModel(PRIMARY_MODEL)
            val res = withTimeoutOrNull(8000L) {
                genModel.generateContent(prompt)
            }
            val text = res?.text
            if (!text.isNullOrBlank()) {
                Log.i("GeminiHelper", "✅ Respuesta OK con $PRIMARY_MODEL (FirebaseAI)")
                return text
            }
        } catch (e: Exception) {
            Log.w("GeminiHelper", "⚠️ FirebaseAI ($PRIMARY_MODEL): ${e.message}")
        }

        // Respaldo autenticado en servidor (inmune a rechazos de App Check en depuración/APK local)
        val proxyText = NexiAiAgent.callCloudAiProxy(
            prompt = prompt,
            preferredModel = PRIMARY_MODEL,
            maxOutputTokens = 1024,
            temperature = 0.4
        )
        if (!proxyText.isNullOrBlank()) {
            Log.i("GeminiHelper", "✅ Respuesta OK vía NexiCloudProxy ($PRIMARY_MODEL)")
            return proxyText
        }
        return null
    }

    suspend fun askHotelAssistant(
        hotelContext: String,
        userQuestion: String
    ): String = withContext(Dispatchers.IO) {
        val prompt = """
            Actúa como Nexi ✨, el asistente inteligente y copiloto operativo del Hotel en Nexur / GoMezMart.
            Responde en español de forma cálida, ejecutiva y concisa (máximo 2 a 3 oraciones).
            
            $hotelContext
            
            Consulta del usuario: $userQuestion
        """.trimIndent()

        askGemini(prompt) ?: "Estoy a tu servicio en el hotel. Puedes consultarme por habitaciones libres, alquilar una habitación, registrar salidas o anotar gastos de caja."
    }

    suspend fun askBusinessAssistant(
        context: android.content.Context,
        totalLent: Double,
        pendingBalance: Double,
        netProfit: Double,
        expenses: Double,
        clientsCount: Int,
        overdueCount: Int,
        futureCommitments: Double,
        clientDetailsContext: String,
        conversationHistory: String,
        userQuestion: String
    ): String = withContext(Dispatchers.IO) {
        val prompt = """
            Actúa como Nexi, el Asesor Financiero IA experto y copiloto de la aplicación GoMezMart / Nexur.
            Tienes acceso total a la información financiera y de todos los clientes del negocio.
            
            DATOS GENERALES DE LA CARTERA:
            - Capital total prestado activo: S/ ${String.format(Locale.US, "%.2f", totalLent)}
            - Saldo por cobrar: S/ ${String.format(Locale.US, "%.2f", pendingBalance)}
            - Ganancia neta: S/ ${String.format(Locale.US, "%.2f", netProfit)}
            - Gastos operativos: S/ ${String.format(Locale.US, "%.2f", expenses)}
            - Clientes totales: $clientsCount | Morosos: $overdueCount
            - Compromisos futuros (deudas): S/ ${String.format(Locale.US, "%.2f", futureCommitments)}
            
            DETALLE DE CLIENTES Y DEUDAS ACTUALES:
            $clientDetailsContext
            
            HISTORIAL DE CONVERSACIÓN RECIENTE:
            $conversationHistory
            
            NUEVA PREGUNTA O SOLICITUD DEL USUARIO:
            "$userQuestion"
            
            INSTRUCCIONES:
            1. Usa los datos reales de los clientes (nombres y montos exactos de deuda) cuando te pidan redactar mensajes o consultar información.
            2. Si el usuario pide un mensaje para cobrar a un cliente específico, redacta el mensaje de WhatsApp entre comillas listo con su nombre y monto exacto.
            3. Responde de forma concisa, profesional y directa en español, usando emojis sutiles.
        """.trimIndent()

        // 1) Firebase AI Logic (Vertex AI global) + respaldo automático vía Cloud Proxy autenticado
        val aiAnswer = askGemini(prompt)
        if (!aiAnswer.isNullOrBlank()) {
            return@withContext aiAnswer
        }

        // 2) Respaldo directo HTTP (solo si GEMINI_API_KEY fue provisto manualmente)
        if (com.gomezmart.app.BuildConfig.GEMINI_API_KEY.isNotBlank()) {
            try {
                val direct = GeminiDirectClient.generate(context, PRIMARY_MODEL, prompt, timeoutMs = 4000)
                if (!direct.isNullOrBlank()) {
                    Log.i("GeminiHelper", "✅ Respuesta directa HTTP con $PRIMARY_MODEL")
                    return@withContext direct
                }
            } catch (e: Exception) {
                Log.w("GeminiHelper", "⚠️ Direct client ($PRIMARY_MODEL): ${e.message}")
            }
        }

        // 3) Resolución local inteligente instantánea (0 ms de espera)
        resolveSmartAssistantResponse(
            totalLent = totalLent,
            pendingBalance = pendingBalance,
            netProfit = netProfit,
            expenses = expenses,
            clientsCount = clientsCount,
            overdueCount = overdueCount,
            futureCommitments = futureCommitments,
            clientDetails = clientDetailsContext,
            question = userQuestion
        )
    }

    /**
     * Envía un prompt libre a Gemini con gemini-2.0-flash.
     */
    suspend fun askRaw(context: android.content.Context, prompt: String): String? {
        val fromSdk = askGemini(prompt)
        if (!fromSdk.isNullOrBlank()) return fromSdk
        return GeminiDirectClient.generate(context, PRIMARY_MODEL, prompt, timeoutMs = 4000)
    }

    private fun resolveSmartAssistantResponse(
        totalLent: Double,
        pendingBalance: Double,
        netProfit: Double,
        expenses: Double,
        clientsCount: Int,
        overdueCount: Int,
        futureCommitments: Double,
        clientDetails: String,
        question: String
    ): String {
        val q = question.trim().lowercase(Locale.ROOT)
            .replace("á", "a")
            .replace("é", "e")
            .replace("í", "i")
            .replace("ó", "o")
            .replace("ú", "u")

        // 1. Saludos y bienvenida
        val isGreeting = q in listOf(
            "hola", "buenas", "buen dia", "buenos dias", "buenas tardes", "buenas noches",
            "hey", "hola!", "holaa", "ola", "saludos", "que tal", "que tal?"
        ) || q.startsWith("hola ") || q.startsWith("buenos ") || q.startsWith("buenas ") ||
                q.contains("quien eres") || q.contains("que eres") || q.contains("como te llamas") || q.contains("como estas")

        if (isGreeting) {
            return "¡Hola! 👋 Soy **Nexi**, tu copiloto inteligente en **Nexur / GoMezMart** ✨.\n\n" +
                    "Estoy conectado en tiempo real a tus módulos de negocio para apoyarte en:\n\n" +
                    "• 📊 **Cobranzas y Préstamos:** Consultar cartera, saber a quién cobrar hoy y redactar mensajes.\n" +
                    "• 💰 **Rentabilidad y Caja:** Conocer ganancias netas, margen de retorno y control de egresos.\n" +
                    "• 🏨 **Hotel:** Supervisar habitaciones disponibles, ocupadas y estado de reservas.\n" +
                    "• 🛍️ **Tienda de Productos:** Gestionar catálogo, ventas y stock.\n\n" +
                    "¿En qué te gustaría que trabajemos hoy? Puedes pulsar una de las sugerencias o escribirme directamente."
        }

        // 2. Cobranzas / A quién cobrar hoy / Cuotas
        val isCollections = q.contains("cobrar") || q.contains("cobranza") || q.contains("a quien") ||
                q.contains("cuota") || q.contains("hoy") || q.contains("por cobrar") || q.contains("deud")

        if (isCollections) {
            val listText = if (clientDetails.isNotBlank()) {
                "**📋 Clientes con compromisos o saldo pendiente:**\n$clientDetails"
            } else {
                "No registras clientes con saldos pendientes por cobrar en este momento."
            }

            return "📊 **Reporte de Cobranzas y Clientes:**\n\n" +
                    "• **Saldo total por cobrar:** S/ ${String.format(Locale.US, "%.2f", pendingBalance)}\n" +
                    "• **Capital prestado activo:** S/ ${String.format(Locale.US, "%.2f", totalLent)}\n" +
                    "• **Clientes totales en cartera:** $clientsCount | **Con mora:** $overdueCount\n\n" +
                    "$listText\n\n" +
                    "💡 *Acción rápida:* Pulsa el botón **'📲 Enviar WhatsApp de Cobranza'** aquí abajo para contactar a tu cliente con su saldo exacto."
        }

        // 3. Morosidad y mora
        val isOverdue = q.contains("mora") || q.contains("moros") || q.contains("retras") ||
                q.contains("vencid") || q.contains("atrasad")

        if (isOverdue) {
            return if (overdueCount > 0) {
                "⚠️ **Alerta de Morosidad:**\n\n" +
                        "Detecté **$overdueCount cliente(s)** con cuotas vencidas en tu cartera de préstamos.\n\n" +
                        "• **Saldo total por cobrar:** S/ ${String.format(Locale.US, "%.2f", pendingBalance)}\n\n" +
                        "**📋 Detalle de cartera:**\n$clientDetails\n\n" +
                        "🎯 **Estrategia sugerida por Nexi:**\n" +
                        "1. Envía un recordatorio de cortesía hoy mismo antes de las 11:00 a. m.\n" +
                        "2. Ofrece refinanciamiento o cuotas partidas si el deudor atraviesa dificultades de liquidez.\n" +
                        "3. Toca **'📲 Enviar WhatsApp de Cobranza'** para agilizar la gestión de inmediato."
            } else {
                "✅ **¡Cartera Saludable!**\n\n" +
                        "No registras clientes morosos en este momento. Todos tus préstamos activos están al día.\n\n" +
                        "• **Capital en circulación:** S/ ${String.format(Locale.US, "%.2f", totalLent)}\n" +
                        "• **Saldo total por cobrar:** S/ ${String.format(Locale.US, "%.2f", pendingBalance)}"
            }
        }

        // 4. Rentabilidad, ganancias y caja
        val isProfit = q.contains("rentabilidad") || q.contains("ganancia") || q.contains("utilidad") ||
                q.contains("caja") || q.contains("balance") || q.contains("cuanto he ganado") ||
                q.contains("cuanto gane") || q.contains("beneficio")

        if (isProfit) {
            val margin = if (totalLent > 0) (netProfit / totalLent) * 100 else 0.0
            return "💰 **Diagnóstico de Rentabilidad y Caja:**\n\n" +
                    "• **Ganancia neta acumulada:** S/ ${String.format(Locale.US, "%.2f", netProfit)}\n" +
                    "• **Gastos operativos deducidos:** S/ ${String.format(Locale.US, "%.2f", expenses)}\n" +
                    "• **Capital prestado activo:** S/ ${String.format(Locale.US, "%.2f", totalLent)}\n" +
                    "• **Rendimiento neto de cartera:** ${String.format(Locale.US, "%.1f", margin)}%\n\n" +
                    "📈 **Consejo de Nexi:** Todo interés recaudado y reinvertido genera interés compuesto. Mantén tus egresos operativos por debajo del 15% de los intereses cobrados."
        }

        // 5. Gastos
        val isExpenses = q.contains("gasto") || q.contains("egreso") || q.contains("costo")

        if (isExpenses) {
            return "💸 **Control de Gastos Operativos:**\n\n" +
                    "• **Gastos acumulados registrados:** S/ ${String.format(Locale.US, "%.2f", expenses)}\n\n" +
                    "💡 Separar los gastos personales de los del negocio es fundamental para no distorsionar tu ganancia real.\n\n" +
                    "👉 Puedes presionar el botón **'💸 Registrar Gasto'** abajo para asentar nuevos costos de transporte, insumos o servicios."
        }

        // 6. Nuevo Préstamo
        val isNewLoan = q.contains("nuevo prestamo") || q.contains("prestar") || q.contains("crear prestamo") ||
                q.contains("otorgar")

        if (isNewLoan) {
            return "➕ **Nuevo Préstamo:**\n\n" +
                    "Para otorgar un nuevo crédito:\n" +
                    "1. Presiona el botón de acceso directo **'➕ Nuevo Préstamo'** en la barra inferior.\n" +
                    "2. Selecciona al cliente, define el capital, el número de cuotas (diario, semanal, mensual) y la tasa acordada.\n" +
                    "3. El cronograma de pagos y las alertas se generarán automáticamente."
        }

        // 7. Hotel
        val isHotel = q.contains("hotel") || q.contains("habitacion") || q.contains("huesped") ||
                q.contains("reserva") || q.contains("check-in") || q.contains("check-out") || q.contains("ocupacion")

        if (isHotel) {
            return "🏨 **Módulo de Hotelería:**\n\n" +
                    "Desde Nexur / GoMezMart puedes gestionar tu hotel de manera ágil:\n" +
                    "• **Control de Habitaciones:** Monitorea habitaciones ocupadas, disponibles y en mantenimiento.\n" +
                    "• **Huéspedes:** Registra ingresos (check-in), salidas (check-out) y pagos por noche.\n" +
                    "• **Ocupación:** Revisa el porcentaje de ocupación diaria para proyectar ingresos.\n\n" +
                    "💡 *Consejo:* Accede al módulo de **Hotel** desde el menú principal para ver el mapa de habitaciones."
        }

        // 8. Tienda y Productos
        val isStore = q.contains("tienda") || q.contains("producto") || q.contains("catalogo") ||
                q.contains("inventario") || q.contains("stock") || q.contains("vender") || q.contains("pedido")

        if (isStore) {
            return "🛍️ **Tienda y Catálogo Virtual:**\n\n" +
                    "En tu módulo de Tienda puedes:\n" +
                    "• Publicar productos con fotos de alta resolución, descripción y stock.\n" +
                    "• Generar un enlace de catálogo para que tus clientes te envíen pedidos directamente a WhatsApp.\n" +
                    "• Controlar precios de compra vs. precios de venta para asegurar tu margen.\n\n" +
                    "💡 *Consejo:* Administra tus existencias ingresando a **Tienda** en la pantalla principal."
        }

        // 9. Consejos o ayuda
        val isTips = q.contains("consejo") || q.contains("tip") || q.contains("recomienda") ||
                q.contains("estrategia") || q.contains("mejorar") || q.contains("ayuda")

        if (isTips) {
            return "💡 **Recomendaciones Clave de Nexi para tu Negocio:**\n\n" +
                    "1. **Cobranza matutina:** Los clientes a quienes se les recuerda su cuota a primera hora muestran una efectividad de pago superior al 85%.\n" +
                    "2. **Mensajes cordiales:** Un recordatorio claro y educado con el monto exacto preserva la relación comercial.\n" +
                    "3. **Capital en movimiento:** Mantienes **S/ ${String.format(Locale.US, "%.2f", totalLent)}** en préstamos. Reinvierte el retorno cobrado para maximizar tu flujo mensual.\n\n" +
                    "¿Deseas profundizar en algún cliente o aspecto de tu negocio?"
        }

        // 10. Consulta general
        return "🤖 **Nexi • Asesor Inteligente:**\n\n" +
                "He analizado tu consulta: *\"$question\"*.\n\n" +
                "Panorama actual de tu negocio:\n" +
                "• **Capital prestado activo:** S/ ${String.format(Locale.US, "%.2f", totalLent)}\n" +
                "• **Saldo pendiente de cobro:** S/ ${String.format(Locale.US, "%.2f", pendingBalance)}\n" +
                "• **Ganancia neta acumulada:** S/ ${String.format(Locale.US, "%.2f", netProfit)}\n" +
                "• **Clientes activos:** $clientsCount\n\n" +
                "¿Deseas gestionar una cobranza específica, registrar un préstamo o consultar sobre Hotel o Tienda?"
    }

    /**
     * Genera una propuesta de diseño COMPLETA para la tienda virtual, incluyendo temas, colores y secciones.
     * Ahora también propone mejoras para los campos principales del negocio.
     */
    suspend fun generateStoreDesignProposal(
        name: String,
        category: String,
        description: String,
        owner: String
    ): String = withContext(Dispatchers.IO) {
        val prompt = """
            Actúa como un Director Creativo de una agencia de diseño de interfaces (UI/UX) y Copywriter Senior.
            Tu misión es RE-DISEÑAR totalmente la identidad digital de este negocio en la app GoMezMart:
            
            DATOS ACTUALES:
            - Marca: $name
            - Rubro: $category
            - Descripción: $description
            - Fundador: $owner
            
            TAREA:
            Genera una propuesta de diseño integral en formato JSON. Debes mejorar los textos actuales y proponer un estilo visual.
            
            REGLAS DE ESTILO (Theming):
            1. primaryColor: Color hex que represente el rubro (ej: Verde esmeralda para naturaleza, Dorado/Azul para lujo).
            2. textColor: Color para los textos (debe ser muy legible sobre el fondo).
            3. backgroundColor: Color de fondo de la página.
            4. fontStyle: "MODERN", "CLASSIC", o "BOLD".
            5. decorations: "CIRCLES", "LINES", o "MIXED".
            
            MEJORA DE INFORMACIÓN PRINCIPAL:
            - improvedName: Optimiza el nombre comercial si es necesario para que suene más profesional.
            - improvedDescription: Reescribe la descripción para que sea mucho más vendedora, profesional y elegante.
            
            REGLAS DE CONTENIDO (Secciones Extra):
            Genera 3 secciones estratégicas nuevas con títulos potentes y descripciones persuasivas.
            
            FORMATO DE RESPUESTA (JSON PURO):
            {
              "businessInfo": {
                "name": "...",
                "description": "..."
              },
              "theme": {
                "primaryColor": "#HEX",
                "textColor": "#HEX",
                "backgroundColor": "#HEX",
                "fontStyle": "MODERN|CLASSIC|BOLD",
                "decorations": "CIRCLES|LINES|MIXED"
              },
              "sections": [
                {"title": "...", "description": "..."},
                {"title": "...", "description": "..."},
                {"title": "...", "description": "..."}
              ]
            }
            
            CRÍTICO: Responde SOLO con el JSON. Sin markdown, sin explicaciones.
        """.trimIndent()

        return@withContext try {
            askGemini(prompt)?.replace("```json", "")?.replace("```", "")?.trim() ?: "{}"
        } catch (e: Exception) {
            "{}"
        }
    }

    /**
     * Convierte el formato Markdown simple (**texto**) a texto enriquecido para Android
     * También limpia otros símbolos comunes de la IA
     */
    fun formatMarkdown(text: String): android.text.SpannableStringBuilder {
        // Limpiar símbolos extraños que a veces envía la IA
        val cleanText = text.replace("^^", "")
        
        val spannable = android.text.SpannableStringBuilder(cleanText)
        
        // 1. Manejar Negritas **texto**
        val pattern = java.util.regex.Pattern.compile("\\*\\*(.*?)\\*\\*")
        var matcher = pattern.matcher(spannable)
        
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            val content = matcher.group(1) ?: ""
            
            spannable.replace(start, end, content)
            spannable.setSpan(
                android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                start,
                start + content.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            // Reiniciar el matcher porque la longitud del texto cambió
            matcher = pattern.matcher(spannable)
        }
        
        // 2. Manejar Viñetas (Líneas que empiezan con *)
        val bulletPattern = java.util.regex.Pattern.compile("(?m)^\\* (.*)")
        var bulletMatcher = bulletPattern.matcher(spannable)
        while (bulletMatcher.find()) {
            val start = bulletMatcher.start()
            val content = bulletMatcher.group(1) ?: ""

            // Reemplazar "* " por "• "
            spannable.replace(start, start + 2, "• ")
            spannable.setSpan(
                android.text.style.BulletSpan(20),
                start,
                start + content.length + 2,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            bulletMatcher = bulletPattern.matcher(spannable)
        }

        // 3. Encabezados Markdown (### Título  /  ## Título  /  # Título) -> negrita
        val headingPattern = java.util.regex.Pattern.compile("(?m)^#{1,6}\\s*(.*)$")
        var headingMatcher = headingPattern.matcher(spannable)
        while (headingMatcher.find()) {
            val start = headingMatcher.start()
            val end = headingMatcher.end()
            val content = headingMatcher.group(1).orEmpty().trim()

            spannable.replace(start, end, content)
            spannable.setSpan(
                android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                start,
                start + content.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            spannable.setSpan(
                android.text.style.RelativeSizeSpan(1.06f),
                start,
                start + content.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            headingMatcher = headingPattern.matcher(spannable)
        }

        // 4. Cursivas *texto* (que no sean viñetas ni negritas)
        val italicPattern = java.util.regex.Pattern.compile("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)")
        var italicMatcher = italicPattern.matcher(spannable)
        while (italicMatcher.find()) {
            val start = italicMatcher.start()
            val end = italicMatcher.end()
            val content = italicMatcher.group(1) ?: ""

            spannable.replace(start, end, content)
            spannable.setSpan(
                android.text.style.StyleSpan(android.graphics.Typeface.ITALIC),
                start,
                start + content.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            italicMatcher = italicPattern.matcher(spannable)
        }

        // 5. Reglas horizontales "---" -> separador visual
        val rulePattern = java.util.regex.Pattern.compile("(?m)^-{3,}\\s*$")
        var ruleMatcher = rulePattern.matcher(spannable)
        while (ruleMatcher.find()) {
            val start = ruleMatcher.start()
            val end = ruleMatcher.end()
            spannable.replace(start, end, "\n")
            ruleMatcher = rulePattern.matcher(spannable)
        }

        return spannable
    }
}
