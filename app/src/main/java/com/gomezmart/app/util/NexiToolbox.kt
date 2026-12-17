package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.performance.LoansPerformanceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Herramientas locales de Nexi (agente híbrido).
 *
 * La IA no suma ni inventa: cuando necesita un dato concreto pide una herramienta y la app lo
 * calcula aquí, en el teléfono, con las mismas reglas que las pantallas (PaymentGuard para el
 * hotel, LoansPerformanceEngine para la ganancia de préstamos, NexiNameMatcher para nombres).
 * Las herramientas solo LEEN; las acciones siguen pasando por la tarjeta de confirmación.
 */
object NexiToolbox {

    private const val MAX_ROWS = 12

    /** Bloque del prompt que explica a la IA qué herramientas puede pedir. */
    /** Herramientas (datos exactos) que hay en cada negocio, una por línea. */
    fun toolCatalog(businessType: String): String = when (businessType) {
            "HOTEL" -> """
- "habitacion" {"numero":"101"}: estado, huésped, salida, estancia, consumos, pagado y saldo exactos.
- "ocupacion" {}: habitaciones libres, ocupadas, sucias, en mantenimiento y salidas vencidas o de hoy.
- "buscar_huesped" {"texto":"nombre o documento"}: en qué habitación está y su saldo.
- "resumen_dia" {}: cómo va el día: ocupación, llegadas, salidas y cobros pendientes.
- "consejos" {}: ocupación y noches por habitación de los últimos 30 días, tarifa promedio (para aconsejar precios o promociones).
- "meta" {}: meta del mes y cuánto falta.
- "pronostico" {}: noches y ocupación ya reservadas para los próximos 7 días.
- "alertas" {}: avisos importantes ahora (salidas vencidas, llegadas de hoy).
- "tareas_equipo" {}: tareas del equipo abiertas y terminadas hoy.
- "mensajes_clientes" {}: clientes del Mercado esperando respuesta, con sus últimos mensajes.
- "tarifas" {}: qué días de las próximas 2 semanas conviene subir o bajar la tarifa según lo reservado.
- "clientes_frecuentes" {}: huéspedes frecuentes que hace tiempo no vienen.
- "resumen_semana" {}: la semana comparada con la anterior.""".trimIndent()
            "LOANS" -> """
- "cliente" {"texto":"nombre del cliente"}: saldo pendiente, cuotas pendientes y vencidas, próxima cuota, mora diaria y mora acumulada.
- "cobros" {"tipo":"hoy" | "vencidos"}: lista de cuotas a cobrar hoy o vencidas con monto exacto.
- "cartera" {}: capital prestado, saldo por cobrar, ganancia por cobrar y ganancia neta (igual que la app).
- "resumen_dia" {}: cómo va el día: cuotas de hoy, vencidas y saldo de la cartera.
- "consejos" {}: clientes puntuales que más interés dejan y clientes con atraso (para decidir a quién prestar más o a quién no).
- "meta" {}: meta del mes y cuánto falta.
- "ruta_cobro" {}: ruta de cobro de hoy por zona, del más atrasado al menos.
- "puntaje_clientes" {}: puntaje de puntualidad (0-100) de cada cliente.
- "pronostico" {}: cuánto deberías cobrar en los próximos 7 días, día por día.
- "alertas" {}: avisos importantes ahora (clientes atrasados).
- "tareas_equipo" {}: tareas del equipo abiertas y terminadas hoy.
- "mensajes_clientes" {}: clientes del Mercado esperando respuesta, con sus últimos mensajes.
- "evaluar_cliente" {"texto":"nombre"}: si conviene prestarle, hasta cuánto y qué cuota puede pagar.
- "clientes_frecuentes" {}: buenos clientes que ya pagaron y no tienen préstamo activo.
- "resumen_semana" {}: lo cobrado esta semana comparado con la anterior.""".trimIndent()
            else -> """
- "buscar_producto" {"texto":"nombre o código"}: precio, costo, stock y margen de los productos que coinciden.
- "ventas" {"periodo":"hoy" | "ayer" | "semana" | "mes"}: ventas, utilidad, tickets, unidades, gastos de Tienda y productos más vendidos.
- "deudor" {"texto":"nombre"}: saldo y fecha de cobro del deudor.
- "deudores" {}: todos los deudores con saldo, ordenados de mayor a menor.
- "stock_bajo" {}: productos agotados o con 5 unidades o menos.
- "resumen_dia" {}: cómo va el día: ventas y utilidad de hoy comparadas con ayer, stock bajo y deudores.
- "consejos" {}: más vendidos con su margen, productos sin ventas (dinero parado) y productos con margen bajo (para aconsejar precios, promociones o qué no reponer).
- "meta" {}: meta del mes y cuánto falta.
- "pedidos" {}: pedidos del Mercado pendientes o en curso.
- "pedido_proveedor" {}: qué y cuánto pedir al proveedor según el ritmo de venta (para 2 semanas).
- "pronostico" {}: cuánto venderías en los próximos 7 días, día por día.
- "alertas" {}: avisos importantes ahora (productos que se acaban en 2 días, ventas inusuales).
- "tareas_equipo" {}: tareas del equipo abiertas y terminadas hoy.
- "mensajes_clientes" {}: clientes del Mercado esperando respuesta, con sus últimos mensajes.
- "arqueo" {}: arqueo de la caja abierta: efectivo esperado, Yape/Plin, tarjeta, gastos.
- "precios" {}: productos con muy poco margen y el precio sugerido.
- "sin_ventas" {}: productos sin ventas en 30 días y la oferta sugerida.
- "clientes_frecuentes" {}: clientes frecuentes que dejaron de venir.
- "resumen_semana" {}: ventas y ganancia de la semana comparadas con la anterior.""".trimIndent()
        }

    fun promptGuide(businessType: String): String {
        val tools = toolCatalog(businessType)
        return """
ERES UN AGENTE QUE HACE EL TRABAJO: si existe una acción para lo que pide el usuario (incluido "hazlo tú"), devuélvela en "action" aunque falten datos; la app muestra un formulario para completar y confirmar. No lo mandes a otra pantalla si hay una acción.

HERRAMIENTAS (datos exactos calculados por la app):
Si la pregunta necesita un dato que NO aparece en el estado actual (un producto, cliente, deudor o habitación concreta, otro periodo o una lista completa), NO lo adivines: responde SOLO con
{"tool":{"name":"<herramienta>","args":{...}}}
$tools
Cuando recibas RESULTADOS DE HERRAMIENTAS, responde con el JSON normal usando esas cifras tal cual (no las recalcules). Si la herramienta dice que no encontró algo, dilo.

CONSEJOS: si pide un consejo ("¿qué precio le subo?", "¿qué no se vende?", "¿a quién le presto más?", "¿cómo mejoro?"), pide primero la herramienta "consejos" y responde con 2 o 3 recomendaciones concretas usando esas cifras (nombres, montos y porcentajes). Si recomiendas cambiar un precio, propón la acción para hacerlo (en Tienda, UPDATE_PRODUCT con el precio nuevo).

MEMORIA: en HISTORIAL RECIENTE ves las notas guardadas, la conversación y lo que la App hizo de verdad ([Hecho], [Cancelado por el usuario], [Deshecho], [No se pudo]). Úsalo para seguir el flujo: si dice "lo mismo", "otra vez", "a él también" o "el de antes", toma los datos de ahí. No vuelvas a proponer algo que ya figura como [Hecho] salvo que lo pida de nuevo; si algo quedó [Cancelado], no insistas.

ACCIONES DISPONIBLES EN TODOS LOS NEGOCIOS (además de las de la lista de abajo):
- "SET_GOAL": poner o cambiar la meta del mes (amount = monto de la meta). Si dice "quita mi meta", amount = 0.
- "REMEMBER": guardar un dato que el usuario quiere que recuerdes para siempre (description = el dato, corto y claro, por ejemplo "Proveedor de gaseosas: Backus, viene los lunes"). Úsalo cuando diga "recuerda que…", "no te olvides…", "anota que…" (sin monto), o cuando cuente una preferencia fija de cómo trabaja.
- "FORGET": borrar una nota guardada (description = de qué trata; "todo" borra todas).
- "SUPPLIER_ORDER": solo Tienda. Armar el pedido al proveedor con lo que se está acabando y dejarlo listo para WhatsApp (clientName = nombre del proveedor si lo sabe por las notas; description = su teléfono si lo sabe).
- "REMIND_DEBTORS": solo Tienda y Préstamos. Preparar los recordatorios de WhatsApp para todos los que deben o están atrasados.
- "TEAM_TASK": darle una tarea a alguien del equipo (description = la tarea, clientName = la persona o vacío si no dice). Ejemplo: "dile a Ana que limpie la 204".
- "MONTH_REPORT": crear el reporte del mes en PDF para compartir.
- "REPLY_CUSTOMER": responder a un cliente del Mercado que escribió al chat del negocio (clientName = el cliente; description = tu respuesta propuesta, amable, corta y con datos reales). Antes usa la herramienta "mensajes_clientes" para leer qué preguntó.
- "SET_ALERTS": encender o apagar los avisos de Nexi durante el día (description = "on" u "off").
- "PRICE_FIX": solo Tienda. Revisar y corregir los precios que dejan muy poco margen (sin producto concreto; si nombra un producto y precio, usa UPDATE_PRODUCT).
- "PROMOTE_IDLE": solo Tienda. Armar ofertas para lo que no se vende y compartir la promo.
- "INVITE_CLIENTS": invitar a volver a los clientes frecuentes que dejaron de venir (en Préstamos: ofrecer otro préstamo a los buenos pagadores).
- "CHANGE_SETTING": cambiar un ajuste de la app. En "description" pon EXACTO uno de: "lang:es" | "lang:en" | "lang:pt" | "lang:it" (idioma), "cur:CODIGO:PAIS" (moneda, ej. "cur:PEN:PE", "cur:USD:US", "cur:MXN:MX"), "sound:on" | "sound:off" (sonidos de Nexi), "open:notifications" | "open:account" | "open:settings" (abrir pantallas).
- "SET_CLOSE_REMINDER": solo Tienda. Que Nexi le recuerde cerrar la caja todos los días a una hora (description = la hora, por ejemplo "21:00" o "9 pm"; "apágalo" o "ya no" = description "off").
- "ADVANCE_ORDER": solo Tienda. Avanzar un pedido del Mercado al siguiente paso: aceptarlo, marcarlo listo o en camino, o entregado (clientName = nombre del comprador). Antes, si no sabes qué pedidos hay, usa la herramienta "pedidos".

VARIAS ACCIONES EN UN MENSAJE:
Si el usuario pide varias cosas a la vez (por ejemplo "vende 2 gaseosas y anota un gasto de 10"), pon la primera en "action" y las demás, en orden, en "actions": [ {...}, {...} ] con el mismo formato que "action" (máximo 3 más). Cada una se confirmará por separado. En "reply" NO digas que ya las hiciste: di que las preparaste para confirmar.
        """.trimIndent()
    }

    /** Máximo de acciones extra que se encadenan en un mensaje. */
    const val MAX_CHAINED_ACTIONS = 3

    /**
     * Preguntas frecuentes que la app responde sola, sin IA (gratis e instantáneo). Devuelve la
     * herramienta y sus argumentos, o null si hace falta la IA (órdenes, análisis, redacción…).
     */
    fun detectQuickIntent(businessType: String, message: String): Pair<String, Map<String, String>>? =
        detectExactIntent(businessType, message) ?: NexiIntentMatcher.match(businessType, NexiNameMatcher.normalize(message))

    private fun detectExactIntent(businessType: String, message: String): Pair<String, Map<String, String>>? {
        val q = NexiNameMatcher.normalize(message)
        if (q.isBlank() || q.length > 80) return null
        // Órdenes o pedidos que necesitan la IA: nunca se responden con el atajo.
        val needsAi = Regex(
            "\\b(vende|vendele|registra|anota|cobra|cobrale|cobrar a|paga|abona|agrega|suma|resta|cambia|marca|extiende|prorroga|" +
                "haz|hazme|manda|mandale|envia|enviale|redacta|escribe|analiza|por que|porque|recomienda|compara|explica|" +
                "sube|baja|crea|borra|elimina|reporta|libera|y luego|despues)\\b"
        )
        if (needsAi.containsMatchIn(q)) return null
        fun args(vararg kv: Pair<String, String>) = mapOf(*kv)
        if (Regex("\\b(como voy|cuanto me falta|como va|ver)\\b.*\\bmeta\\b").containsMatchIn(q)) return "meta" to emptyMap()
        if (Regex("\\b(que (recuerdas|sabes de mi|tienes anotado)|tus notas|mis notas)\\b").containsMatchIn(q)) return "notas" to emptyMap()
        if (Regex("\\b(que (avisos|alertas) tengo|mis (avisos|alertas)|hay (avisos|alertas))\\b").containsMatchIn(q)) return "alertas" to emptyMap()
        if (Regex("\\b(pronostico|cuanto (voy a vender|vendere|voy a cobrar|cobrare)|como (me ira|ira) (la|esta) semana)\\b").containsMatchIn(q)) return "pronostico" to emptyMap()
        if (Regex("\\b(mensajes de (mis )?clientes|me (escribieron|escribio) (algun )?client|clientes (esperando|sin responder))").containsMatchIn(q)) return "mensajes_clientes" to emptyMap()
        if (Regex("\\b(tareas (del|de mi) equipo|que hizo (mi|el) equipo|tareas pendientes del equipo)\\b").containsMatchIn(q)) return "tareas_equipo" to emptyMap()
        if (businessType == "PRODUCTS" && Regex("\\b(que (tengo que|debo|deberia) (pedir|comprar)|que (pido|compro)|pedido (al|para el) proveedor)\\b").containsMatchIn(q)) return "pedido_proveedor" to emptyMap()
        if (businessType == "LOANS" && Regex("\\b(ruta (de cobro|del dia|de hoy)|a quien (cobro|le cobro) primero|por donde (cobro|empiezo))\\b").containsMatchIn(q)) return "ruta_cobro" to emptyMap()
        if (businessType == "LOANS" && Regex("\\b(puntaje|que tan puntual|mejores pagadores|peores pagadores)\\b").containsMatchIn(q)) return "puntaje_clientes" to emptyMap()
        if (Regex("\\b(como me fue|como me va|como voy|como va (el|mi) (dia|negocio|hotel)|resumen del dia|resumen de hoy|como estuvo (el dia|hoy))").containsMatchIn(q) && !q.contains("semana")) {
            return "resumen_dia" to emptyMap()
        }
        if (businessType == "PRODUCTS" && Regex("\\b((tengo|hay) pedidos|pedidos (nuevos|pendientes)|mis pedidos)\\b").containsMatchIn(q)) return "pedidos" to emptyMap()
        return when (businessType) {
            "HOTEL" -> when {
                Regex("\\b(habitacion|hab|cuarto)\\s*(\\w*\\d\\w*)").find(q)?.let { m ->
                    Regex("\\b(como esta|estado|saldo|debe|cuenta|quien esta|ocupad|libre)").containsMatchIn(q)
                } == true -> "habitacion" to args("numero" to Regex("\\b(habitacion|hab|cuarto)\\s*(\\w*\\d\\w*)").find(q)!!.groupValues[2])
                Regex("\\b(ocupacion|habitaciones libres|cuartos libres|cuantas (habitaciones )?(libres|ocupadas)|que habitaciones|salidas de hoy|quien sale hoy|resumen del hotel)").containsMatchIn(q) ->
                    "ocupacion" to emptyMap()
                else -> null
            }
            "LOANS" -> when {
                Regex("\\b(vencid|atrasad|moros)").containsMatchIn(q) && Regex("\\b(quien|quienes|que|cuant|lista|cuales|ver)").containsMatchIn(q) ->
                    "cobros" to args("tipo" to "vencidos")
                Regex("\\bcobr").containsMatchIn(q) && Regex("\\bhoy\\b").containsMatchIn(q) ->
                    "cobros" to args("tipo" to "hoy")
                Regex("\\b(cartera|cuanto (gane|he ganado|tengo por cobrar|me deben)|ganancia (neta|total)?|resumen de prestamos)").containsMatchIn(q) ->
                    "cartera" to emptyMap()
                else -> null
            }
            else -> when {
                Regex("\\b(cuanto|cuantas|cuantos|que|resumen|total|como)\\b").containsMatchIn(q) && Regex("\\b(vend|venta)").containsMatchIn(q) -> {
                    val periodo = when {
                        Regex("\\bayer\\b").containsMatchIn(q) -> "ayer"
                        Regex("\\bsemana\\b").containsMatchIn(q) -> "semana"
                        Regex("\\bmes\\b").containsMatchIn(q) -> "mes"
                        else -> "hoy"
                    }
                    "ventas" to args("periodo" to periodo)
                }
                Regex("\\b(stock bajo|poco stock|agotad|se acab|sin stock|que me falta|que debo reponer)").containsMatchIn(q) ->
                    "stock_bajo" to emptyMap()
                Regex("\\b(quien(es)? me debe|deudores|cuanto me deben)").containsMatchIn(q) ->
                    "deudores" to emptyMap()
                else -> null
            }
        }
    }

    suspend fun run(context: Context, businessType: String, name: String, args: JSONObject): String = try {
        val text = args.optString("texto", args.optString("numero", "")).trim()
        when (name.trim().lowercase(Locale.ROOT)) {
            "buscar_producto" -> buscarProducto(context, text)
            "ventas" -> ventas(context, args.optString("periodo", "hoy"))
            "deudor" -> deudor(context, text)
            "deudores" -> deudores(context)
            "stock_bajo" -> stockBajo(context)
            "cliente" -> clientePrestamo(context, text)
            "cobros" -> cobros(context, args.optString("tipo", "hoy"))
            "cartera" -> cartera(context)
            "habitacion" -> habitacion(context, text)
            "ocupacion" -> ocupacion(context)
            "buscar_huesped" -> buscarHuesped(context, text)
            "resumen_dia" -> resumenDia(context, businessType) + (NexiGoals.progressLine(context, businessType)?.let { "\n$it" } ?: "")
            "consejos" -> consejos(context, businessType)
            "meta" -> meta(context, businessType)
            "pedidos" -> pedidos(context)
            "arqueo" -> NexiSkillsPlus.cashCloseText(context) ?: "No hay una caja abierta ahora."
            "precios" -> NexiSkillsPlus.priceTipsText(context)
            "sin_ventas" -> NexiSkillsPlus.idleText(context)
            "clientes_frecuentes" -> NexiSkillsPlus.awayText(context, businessType)
            "tarifas" -> NexiSkillsPlus.hotelRatesText(context)
            "evaluar_cliente" -> if (text.isBlank()) "¿A qué cliente quieres evaluar?" else NexiSkillsPlus.loanAdviceText(context, text)
            "resumen_semana" -> NexiSkillsPlus.weekText(context, businessType)
            "pedido_proveedor" -> NexiSkills.supplierOrderText(context).first
            "pronostico" -> NexiSkills.forecast(context, businessType)
            "alertas" -> NexiSkills.insights(context, businessType).let { l -> if (l.isEmpty()) "Todo en orden, no hay avisos importantes ahora. 👌" else l.joinToString("\n") { "• ${it.second}" } }
            "ruta_cobro" -> NexiSkills.collectionRoute(context)
            "puntaje_clientes" -> NexiSkills.clientScores(context).let { l -> if (l.isEmpty()) "Todavía no hay cuotas vencidas para calcular puntajes." else l.take(20).joinToString("\n") { "- ${it.first}: ${it.second}/100 ${NexiSkills.scoreLabel(it.second)} (${it.third})" } }
            "mensajes_clientes" -> NexiSkills.customerMessagesText(context)
            "tareas_equipo" -> NexiSkills.teamTasksText(context, businessType)
            "notas" -> NexiMemory.notes(context, businessType).let { n -> if (n.isEmpty()) "Todavía no me pediste recordar nada. Dime, por ejemplo: \"recuerda que mi proveedor de gaseosas viene los lunes\"." else "📝 Lo que recuerdo:\n" + n.joinToString("\n") { "- $it" } }
            else -> "Herramienta desconocida: $name. Herramientas válidas para $businessType: ver lista."
        }
    } catch (e: Exception) {
        ErrorReporter.report("NexiToolbox", e, "Herramienta $name falló")
        "No se pudo leer ese dato ahora (${e.javaClass.simpleName})."
    }

    private fun money(context: Context, v: Double) = CurrencyManager.format(v, context)

    private fun startOfDay(offsetDays: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, offsetDays)
    }.timeInMillis

    // ------------------------------------------------------------------ TIENDA

    private fun buscarProducto(context: Context, query: String): String {
        val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted }
        val outcome = NexiNameMatcher.match(query, products) { it.nombre }
        val byCode = products.filter { query.isNotBlank() && it.codigo.equals(query, ignoreCase = true) }
        val found = (byCode + outcome.ranked).distinctBy { it.id }.take(MAX_ROWS)
        if (found.isEmpty()) return "No hay ningún producto que coincida con \"$query\" (${products.size} productos en total)."
        return found.joinToString("\n") { p ->
            val margin = if (p.precioVenta > 0) ((p.precioVenta - p.precioCosto) / p.precioVenta * 100).toInt() else 0
            "- ${p.nombre} (${p.categoria}): precio ${money(context, p.precioVenta)}, costo ${money(context, p.precioCosto)}, margen $margin %, stock ${p.stock}"
        } + if (outcome.ambiguous) "\n(Hay varios parecidos: pregunta cuál si vas a actuar.)" else ""
    }

    private suspend fun ventas(context: Context, periodo: String): String {
        val db = AppDatabase.getDatabase(context)
        val now = System.currentTimeMillis()
        val p = periodo.trim().lowercase(Locale.ROOT)
        val (from, to, label) = when (p) {
            "ayer" -> Triple(startOfDay(-1), startOfDay() - 1, "ayer")
            "semana" -> Triple(startOfDay(-6), now, "últimos 7 días")
            "mes" -> Triple(Calendar.getInstance().apply {
                timeInMillis = startOfDay(); set(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis, now, "este mes")
            else -> Triple(startOfDay(), now, "hoy")
        }
        val sales = db.saleDao().getSalesInRange(from, to)
        val revenue = sales.sumOf { it.total }
        val profit = sales.sumOf { it.total - it.costoUnitario * it.cantidad }
        val tickets = sales.map { it.transactionId.ifBlank { it.id } }.toSet().size
        val units = sales.sumOf { it.cantidad }
        val expenses = if (p == "ayer") {
            (db.expenseDao().getExpensesAmountFromForSystem(from, "PRODUCTS") ?: 0.0) -
                (db.expenseDao().getExpensesAmountFromForSystem(startOfDay(), "PRODUCTS") ?: 0.0)
        } else {
            db.expenseDao().getExpensesAmountFromForSystem(from, "PRODUCTS") ?: 0.0
        }
        val top = sales.groupBy { it.nombreProducto }
            .map { (n, rows) -> Triple(n, rows.sumOf { it.cantidad }, rows.sumOf { it.total }) }
            .sortedByDescending { it.third }.take(5)
        val sb = StringBuilder()
        sb.append("Ventas $label: ${money(context, revenue)} en $tickets tickets ($units unidades). ")
        sb.append("Utilidad bruta: ${money(context, profit)}. Gastos de Tienda: ${money(context, expenses)}. ")
        sb.append("Resultado: ${money(context, profit - expenses)}.")
        if (top.isNotEmpty()) {
            sb.append("\nMás vendidos: ").append(top.joinToString("; ") { "${it.first} ×${it.second} (${money(context, it.third)})" })
        }
        return sb.toString()
    }

    private suspend fun deudor(context: Context, query: String): String {
        val debtors = AppDatabase.getDatabase(context).debtorDao().getAllDebtors().filter { !it.isDeleted }
        val outcome = NexiNameMatcher.match(query, debtors) { it.nombre }
        if (outcome.ranked.isEmpty()) return "No hay ningún deudor que coincida con \"$query\"."
        val df = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        return outcome.ranked.take(5).joinToString("\n") { d ->
            val cobro = if (d.fechaCobro > 0) ", cobrar el ${df.format(Date(d.fechaCobro))}" else ""
            "- ${d.nombre}: debe ${money(context, d.deudaTotal.coerceAtLeast(0.0))}$cobro"
        }
    }

    private suspend fun deudores(context: Context): String {
        val debtors = AppDatabase.getDatabase(context).debtorDao().getAllDebtors()
            .filter { !it.isDeleted && it.deudaTotal > 0.004 }.sortedByDescending { it.deudaTotal }
        if (debtors.isEmpty()) return "No hay deudores con saldo."
        val total = debtors.sumOf { it.deudaTotal }
        return "Deudores: ${debtors.size}, total por cobrar ${money(context, total)}.\n" +
            debtors.take(MAX_ROWS * 2).joinToString("\n") { "- ${it.nombre}: ${money(context, it.deudaTotal)}" } +
            if (debtors.size > MAX_ROWS * 2) "\n(y ${debtors.size - MAX_ROWS * 2} más)" else ""
    }

    private fun stockBajo(context: Context): String {
        val dao = AppDatabase.getDatabase(context).productDao()
        val out = dao.getAgotados()
        val low = dao.getPocoStock()
        if (out.isEmpty() && low.isEmpty()) return "Ningún producto agotado ni con stock bajo."
        return "Agotados (${out.size}): " + out.take(MAX_ROWS * 2).joinToString(", ") { it.nombre } +
            "\nStock bajo (${low.size}): " + low.take(MAX_ROWS * 2).joinToString(", ") { "${it.nombre} (${it.stock})" }
    }


    // ------------------------------------------------------------------ RESUMEN DEL DÍA

    /** "¿Cómo me fue hoy?": junta los datos del día del negocio activo, sin IA. */
    private suspend fun resumenDia(context: Context, businessType: String): String = when (businessType) {
        "HOTEL" -> {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            val from = startOfDay()
            val to = startOfDay(1)
            val rooms = dao.getAllRoomsOnce().filter { !it.isDeleted }.associateBy { it.id }
            val arrivals = dao.getAllBookingsOnce()
                .filter { !it.isDeleted && it.status == "CONFIRMED" && it.checkInDate in from until to }
            "Resumen de hoy.\n" + ocupacion(context) +
                "\nLlegadas con reserva hoy: " + arrivals.joinToString(", ") { "${it.guestName} (hab. ${rooms[it.roomId]?.number ?: "?"})" }
                    .ifBlank { "ninguna" } + "."
        }
        "LOANS" -> "Resumen de hoy.\n" + cobros(context, "hoy") + "\n" + cobros(context, "vencidos") + "\n" + cartera(context)
        else -> {
            val db = AppDatabase.getDatabase(context)
            val now = System.currentTimeMillis()
            val today = db.saleDao().getSalesInRange(startOfDay(), now)
            // Ayer a la misma hora, para comparar justo.
            val yesterday = db.saleDao().getSalesInRange(startOfDay(-1), now - 24L * 60 * 60 * 1000)
            val rToday = today.sumOf { it.total }
            val rYest = yesterday.sumOf { it.total }
            val comp = when {
                rYest <= 0.0 && rToday <= 0.0 -> "Ni hoy ni ayer a esta hora había ventas."
                rYest <= 0.0 -> "Ayer a esta hora no había ventas."
                else -> {
                    val pct = ((rToday - rYest) / rYest * 100).toInt()
                    "Ayer a esta hora llevabas ${money(context, rYest)} (" + (if (pct >= 0) "+$pct %" else "$pct %") + ")."
                }
            }
            val dao = db.productDao()
            val debtors = db.debtorDao().getAllDebtors().filter { !it.isDeleted && it.deudaTotal > 0.004 }
            "Resumen de hoy.\n" + ventas(context, "hoy") + "\n" + comp +
                "\nStock: ${dao.getAgotados().size} agotados y ${dao.getPocoStock().size} con poco stock." +
                "\nDeudores: ${debtors.size}, por cobrar ${money(context, debtors.sumOf { it.deudaTotal })}."
        }
    }

    // ------------------------------------------------------------------ CONSEJOS, METAS Y PEDIDOS

    /** Datos para aconsejar con números reales (la IA da la recomendación; esto solo calcula). */
    private suspend fun consejos(context: Context, businessType: String): String = when (businessType) {
        "LOANS" -> {
            val dao = AppDatabase.getDatabase(context).loanDao()
            val clients = dao.getAllClientsOnce().filter { !it.isDeleted }.associateBy { it.id }
            val loans = dao.getAllLoansOnce().filter { !it.isDeleted }
            val insts = dao.getAllInstallmentsOnce().filter { !it.isDeleted }.groupBy { it.loanId }
            val now = System.currentTimeMillis()
            data class Row(val name: String, val interest: Double, val late: Int, val maxDays: Long, val active: Boolean)
            val rows = loans.groupBy { it.clientId }.mapNotNull { (cid, ls) ->
                val name = clients[cid]?.name ?: return@mapNotNull null
                var interest = 0.0; var late = 0; var maxDays = 0L
                ls.forEach { l ->
                    interest += (l.totalToPay - l.amount).coerceAtLeast(0.0)
                    insts[l.id].orEmpty().filter { it.status != "PAID" && it.dueDate in 1 until now }.forEach { i ->
                        late++
                        maxDays = maxOf(maxDays, TimeUnit.MILLISECONDS.toDays(now - i.dueDate))
                    }
                }
                Row(name, interest, late, maxDays, ls.any { it.status == "ACTIVE" || it.status == "OVERDUE" })
            }
            if (rows.isEmpty()) "No hay clientes con préstamos todavía." else {
                val best = rows.filter { it.late == 0 }.sortedByDescending { it.interest }.take(5)
                val risky = rows.filter { it.late > 0 }.sortedByDescending { it.maxDays }.take(5)
                "Clientes puntuales que más interés dejan: " +
                    best.joinToString("; ") { "${it.name} (interés pactado ${money(context, it.interest)})" }.ifBlank { "ninguno" } +
                    "\nClientes con atraso: " +
                    risky.joinToString("; ") { "${it.name} (${it.late} cuotas vencidas, hasta ${it.maxDays} días)" }.ifBlank { "ninguno" }
            }
        }
        "HOTEL" -> {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            val rooms = dao.getAllRoomsOnce().filter { !it.isDeleted }
            val from = startOfDay(-30)
            val bookings = dao.getAllBookingsOnce().filter { !it.isDeleted && it.status != "CANCELLED" && it.checkInDate >= from }
            val nightsByRoom = bookings.groupBy { it.roomId }.mapValues { e ->
                e.value.sumOf { b -> if (b.checkOutDate > b.checkInDate) ((b.checkOutDate - b.checkInDate) / (24L * 60 * 60 * 1000)).toInt().coerceAtLeast(1) else 1 }
            }
            val capacity = (rooms.size * 30).coerceAtLeast(1)
            val occupied = nightsByRoom.values.sum()
            val revenue = bookings.sumOf { it.totalAmount }
            "Últimos 30 días: ocupación ${(occupied * 100 / capacity)} % ($occupied noches de $capacity posibles), estadías ${bookings.size}, " +
                "ingresos pactados ${money(context, revenue)}, tarifa promedio por noche ${money(context, if (occupied > 0) revenue / occupied else 0.0)}.\n" +
                "Por habitación (noches ocupadas · tarifa): " + rooms.sortedBy { nightsByRoom[it.id] ?: 0 }
                    .joinToString("; ") { "${it.number}: ${nightsByRoom[it.id] ?: 0} · ${money(context, it.baseRate)}" }
        }
        else -> {
            val db = AppDatabase.getDatabase(context)
            val products = db.productDao().allProducts.filter { !it.isDeleted }
            val last = db.saleDao().getLastSalePerProduct().associate { it.productId to it.lastSale }
            val top = db.saleDao().getTopSellingProductIds(startOfDay(-30), 8)
            val byId = products.associateBy { it.id }
            val limit = startOfDay(-30)
            val stuck = products.filter { it.stock > 0 && (last[it.id] ?: 0L) < limit }
                .sortedByDescending { it.stock * it.precioCosto }.take(8)
            val lowMargin = products.filter { it.precioVenta > 0 && (it.precioVenta - it.precioCosto) / it.precioVenta < 0.15 }
                .sortedBy { (it.precioVenta - it.precioCosto) / it.precioVenta }.take(8)
            fun margin(p: com.gomezmart.app.data.ProductEntity) = if (p.precioVenta > 0) ((p.precioVenta - p.precioCosto) / p.precioVenta * 100).toInt() else 0
            "Más vendidos (30 días): " + top.mapNotNull { r -> byId[r.productId]?.let { "${it.nombre} ×${r.totalUnits} (margen ${margin(it)} %, precio ${money(context, it.precioVenta)})" } }
                .joinToString("; ").ifBlank { "sin ventas" } +
                "\nSin ventas en 30 días o más (dinero parado = stock × costo): " +
                stuck.joinToString("; ") { "${it.nombre}: ${it.stock} u., ${money(context, it.stock * it.precioCosto)}" }.ifBlank { "ninguno" } +
                "\nMargen menor a 15 %: " +
                lowMargin.joinToString("; ") { "${it.nombre} (costo ${money(context, it.precioCosto)}, precio ${money(context, it.precioVenta)}, margen ${margin(it)} %)" }.ifBlank { "ninguno" }
        }
    }

    private suspend fun meta(context: Context, businessType: String): String =
        NexiGoals.progressLine(context, businessType) ?: "No hay una meta para este mes. Puedes ponerla diciendo, por ejemplo, \"mi meta es 3000 este mes\"."

    /** Pedidos del Mercado del negocio (solo lectura). */
    private suspend fun pedidos(context: Context): String = withContext(Dispatchers.IO) {
        val list = NexiOrders.loadActive(context)
            ?: return@withContext "No pude leer los pedidos ahora (sin conexión o sin permiso)."
        if (list.isEmpty()) return@withContext "No tienes pedidos pendientes ni en curso."
        list.take(MAX_ROWS).joinToString("\n") { o ->
            "- ${o.buyerName.ifBlank { o.buyerNickname.ifBlank { "Cliente" } }}: ${NexiOrders.statusLabel(o.status)}, " +
                "${o.items.size} producto(s), total ${money(context, o.totalAmount + o.deliveryFee)}" +
                if (o.deliveryType == "PICKUP") ", recoge en tienda" else ", delivery"
        }
    }
    // ------------------------------------------------------------------ PRÉSTAMOS

    private suspend fun clientePrestamo(context: Context, query: String): String {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val clients = dao.getAllClientsOnce().filter { !it.isDeleted }
        val outcome = NexiNameMatcher.match(query, clients) { it.name }
        val client = outcome.unique ?: return if (outcome.ranked.isEmpty()) {
            "No hay ningún cliente que coincida con \"$query\"."
        } else {
            "Varios clientes coinciden: " + outcome.ranked.take(5).joinToString(", ") { it.name } + ". Pregunta cuál."
        }
        val loans = dao.getLoansByClientSync(client.id).filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
        if (loans.isEmpty()) return "${client.name} no tiene préstamos activos."
        val now = System.currentTimeMillis()
        val df = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val sb = StringBuilder()
        loans.forEach { loan ->
            val insts = dao.getInstallmentsByLoanSync(loan.id).filter { !it.isDeleted }
            val pending = insts.filter { it.status != "PAID" }
            val balance = pending.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }
            val paid = insts.sumOf { it.amountPaid }
            val overdue = pending.filter { it.dueDate in 1 until now }
            val next = pending.minByOrNull { if (it.dueDate > 0) it.dueDate else Long.MAX_VALUE }
            // Mora como la calcula la pantalla de cobro: días de atraso de la cuota más antigua - gracia.
            val oldest = overdue.minByOrNull { it.dueDate }
            val daysLate = oldest?.let { TimeUnit.MILLISECONDS.toDays(now - it.dueDate).toInt() } ?: 0
            val mora = if (daysLate > loan.graceDays) (daysLate - loan.graceDays) * loan.lateFeeAmount else 0.0
            sb.append("${client.name}: prestado ${money(context, loan.amount)}, total a pagar ${money(context, loan.totalToPay)}, ")
            sb.append("pagado ${money(context, paid)}, saldo pendiente ${money(context, balance)}. ")
            sb.append("Cuotas pendientes ${pending.size} de ${insts.size}, vencidas ${overdue.size}. ")
            next?.let {
                val rem = (it.amount - it.amountPaid).coerceAtLeast(0.0)
                val fecha = if (it.dueDate > 0) " vence ${df.format(Date(it.dueDate))}" else " sin fecha"
                sb.append("Próxima: cuota #${it.installmentNumber} por ${money(context, rem)}$fecha. ")
            }
            sb.append("Mora diaria ${money(context, loan.lateFeeAmount)} (gracia ${loan.graceDays} días)")
            if (mora > 0) sb.append(", mora acumulada ${money(context, mora)} ($daysLate días de atraso)")
            sb.append(".\n")
        }
        return sb.toString().trim()
    }

    private suspend fun cobros(context: Context, tipo: String): String {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val loans = dao.getAllLoansOnce().filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }.associateBy { it.id }
        val clients = dao.getAllClientsOnce().associateBy { it.id }
        val todayStart = startOfDay()
        val todayEnd = startOfDay(1) - 1
        val vencidos = tipo.trim().lowercase(Locale.ROOT).startsWith("venc")
        val list = dao.getAllInstallmentsOnce()
            .filter { !it.isDeleted && it.loanId in loans && it.status != "PAID" && (it.amount - it.amountPaid) > 0.009 }
            .filter { if (vencidos) it.dueDate in 1 until todayStart else it.dueDate in todayStart..todayEnd }
            .sortedBy { it.dueDate }
        if (list.isEmpty()) return if (vencidos) "No hay cuotas vencidas." else "No hay cuotas para cobrar hoy."
        val df = SimpleDateFormat("dd/MM", Locale.getDefault())
        val total = list.sumOf { it.amount - it.amountPaid }
        return "${if (vencidos) "Vencidas" else "Para hoy"}: ${list.size} cuotas, total ${money(context, total)}.\n" +
            list.take(MAX_ROWS * 2).joinToString("\n") { i ->
                val name = loans[i.loanId]?.let { clients[it.clientId]?.name } ?: "Cliente"
                "- $name: cuota #${i.installmentNumber} ${money(context, i.amount - i.amountPaid)} (vence ${df.format(Date(i.dueDate))})"
            }
    }

    private suspend fun cartera(context: Context): String {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val loans = dao.getAllLoansOnce().filter { !it.isDeleted }
        val active = loans.filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        val insts = dao.getAllInstallmentsOnce().filter { !it.isDeleted }
        val paidByLoan = insts.groupBy { it.loanId }.mapValues { e -> e.value.sumOf { it.amountPaid } }
        var outstanding = 0.0
        var pendingInterest = 0.0
        active.forEach { loan ->
            val ratio = if (loan.totalToPay > 0) (loan.totalToPay - loan.amount) / loan.totalToPay else 0.0
            val paid = paidByLoan[loan.id] ?: 0.0
            val remCapital = (loan.amount - paid * (1 - ratio)).coerceAtLeast(0.0)
            val remInterest = ((loan.totalToPay - loan.amount) - paid * ratio).coerceAtLeast(0.0)
            outstanding += remCapital + remInterest
            pendingInterest += remInterest
        }
        val net = LoansPerformanceEngine.summarize(
            loans = loans.associateBy { it.id },
            payments = dao.getAllPaymentsOnce().filter { !it.isDeleted },
            insts = emptyList(),
            expenses = dao.getAllLoanExpensesOnce().filter { !it.isDeleted && !it.isPersonal && it.isPaid },
            from = 0L, to = Long.MAX_VALUE - 1, now = System.currentTimeMillis()
        )
        return "Préstamos activos ${active.size}. Capital prestado (activos) ${money(context, active.sumOf { it.amount })}. " +
            "Saldo por cobrar ${money(context, outstanding)}, de eso ganancia por cobrar ${money(context, pendingInterest)}. " +
            "Ganancia neta histórica ${money(context, net.net)} (intereses y mora cobrados ${money(context, net.interest)} - gastos ${money(context, net.expenses)})."
    }

    // ------------------------------------------------------------------ HOTEL

    private suspend fun cuentaHuesped(context: Context, bookingId: String, booking: com.gomezmart.app.data.HotelBookingEntity): String {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val charges = dao.getChargesForBooking(bookingId).first()
        val payments = dao.getPaymentsForBooking(bookingId).first()
        val paid = PaymentGuard.hotelTotalPaid(booking, payments)
        val balance = PaymentGuard.hotelPendingBalance(booking, charges, payments)
        return "estancia ${money(context, booking.totalAmount)}, consumos ${money(context, charges.sumOf { it.amount })}, " +
            "pagado ${money(context, paid)}, saldo ${money(context, balance)}"
    }

    private suspend fun habitacion(context: Context, numero: String): String {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val room = dao.getAllRoomsOnce().filter { !it.isDeleted }
            .firstOrNull { it.number.trim().equals(numero.trim(), ignoreCase = true) }
            ?: return "No existe la habitación \"$numero\"."
        val df = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val sb = StringBuilder("Habitación ${room.number} (${room.type}, ${money(context, room.baseRate)}/noche): estado ${room.status}.")
        val booking = dao.getActiveBookingForRoom(room.id)
        if (booking != null) {
            sb.append(" Huésped ${booking.guestName}")
            if (booking.checkOutDate > 0) {
                val vencida = if (booking.checkOutDate < System.currentTimeMillis()) " (VENCIDA)" else ""
                sb.append(", salida ${df.format(Date(booking.checkOutDate))}$vencida")
            }
            sb.append(": ").append(cuentaHuesped(context, booking.id, booking)).append('.')
        }
        return sb.toString()
    }

    private suspend fun ocupacion(context: Context): String {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val rooms = dao.getAllRoomsOnce().filter { !it.isDeleted }
        if (rooms.isEmpty()) return "No hay habitaciones registradas."
        val byStatus = rooms.groupBy { it.status }
        fun list(s: String) = byStatus[s].orEmpty().joinToString(", ") { it.number }.ifBlank { "ninguna" }
        val now = System.currentTimeMillis()
        val todayEnd = startOfDay(1) - 1
        val inHouse = dao.getAllBookingsOnce().filter { !it.isDeleted && it.status == "CHECKED_IN" }
        val roomNum = rooms.associate { it.id to it.number }
        val overdue = inHouse.filter { it.checkOutDate in 1 until now }
        val today = inHouse.filter { it.checkOutDate in now..todayEnd }
        val occupied = byStatus["OCCUPIED"].orEmpty().size
        return "Habitaciones ${rooms.size}: ocupadas $occupied (${occupied * 100 / rooms.size} %). " +
            "Libres: ${list("FREE")}. Ocupadas: ${list("OCCUPIED")}. Sucias: ${list("DIRTY")}. Mantenimiento: ${list("MAINTENANCE")}.\n" +
            "Salidas vencidas: " + overdue.joinToString(", ") { "${roomNum[it.roomId] ?: "?"} (${it.guestName})" }.ifBlank { "ninguna" } +
            ". Salidas de hoy: " + today.joinToString(", ") { "${roomNum[it.roomId] ?: "?"} (${it.guestName})" }.ifBlank { "ninguna" } + "."
    }

    private suspend fun buscarHuesped(context: Context, query: String): String {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val inHouse = dao.getAllBookingsOnce().filter { !it.isDeleted && it.status == "CHECKED_IN" }
        val byDoc = inHouse.filter { query.isNotBlank() && it.guestDoc.trim() == query.trim() }
        val outcome = NexiNameMatcher.match(query, inHouse) { it.guestName }
        val found = (byDoc + outcome.ranked).distinctBy { it.id }.take(5)
        if (found.isEmpty()) return "No hay ningún huésped alojado que coincida con \"$query\"."
        val roomNum = dao.getAllRoomsOnce().associate { it.id to it.number }
        val lines = mutableListOf<String>()
        for (b in found) {
            lines += "- ${b.guestName} en habitación ${roomNum[b.roomId] ?: "?"}: " + cuentaHuesped(context, b.id, b)
        }
        return lines.joinToString("\n")
    }
}
