package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.team.TeamAccess
import com.gomezmart.app.team.TeamPermissions
import com.gomezmart.app.team.TeamRepository
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Más habilidades de Nexi sin IA: copia de seguridad, datos del negocio, productos en el Mercado,
 * permisos del equipo, recordatorios, modo vacaciones y "¿cómo hago…?".
 *
 * [parse] entiende la frase (pura, probada en JVM) y devuelve una "spec" de texto. [respond] la
 * convierte en respuesta con botón de confirmación; el botón vuelve con la spec a [apply].
 */
object NexiSkillsMore {

    private const val DAY = 24L * 60 * 60 * 1000

    // ------------------------------------------------------------------ entender la frase

    fun parse(q: String, now: Calendar = Calendar.getInstance()): String? {
        // Copia de seguridad
        if (Regex("""\b(copia de seguridad|copias de seguridad|ultima copia|respaldo|respalda\w*|backup)\b""").containsMatchIn(q)) {
            return if (Regex("""\b(cuando|ultima|esta al dia|tengo)\b""").containsMatchIn(q)) "backup:status" else "backup:now"
        }
        // Recordatorios personales
        if (Regex("""\b(recuerdame|recordarme|recuerdeme|avisame|me recuerdas|recordatorio)\b""").containsMatchIn(q)) {
            val at = parseWhen(q, now) ?: return null
            val text = reminderText(q)
            return "remind:$at:${text.ifBlank { "lo que me pediste" }}"
        }
        // Modo vacaciones
        if (Regex("""\b(vacaciones|cierra la tienda|cerrar la tienda|pausa la tienda|pausar la tienda|me voy de viaje)\b""").containsMatchIn(q)) {
            if (Regex("""\b(vuelvo|volvi|regrese|regreso ya|termina\w*|quita\w*|reabre|abre la tienda|ya estoy)\b""").containsMatchIn(q) &&
                !Regex("""\bpor\b""").containsMatchIn(q)) return "vacation:off"
            val days = Regex("""(\d{1,2})\s*(dias|semanas?)""").find(q)?.let {
                it.groupValues[1].toInt() * if (it.groupValues[2].startsWith("semana")) 7 else 1
            } ?: if (Regex("""\buna semana\b""").containsMatchIn(q)) 7 else 0
            return "vacation:on:$days"
        }
        if (Regex("""\b(reabre|abre de nuevo|vuelve a abrir) (la )?tienda\b""").containsMatchIn(q)) return "vacation:off"
        // Productos en el Mercado
        Regex("""\b(oculta\w*|esconde\w*|saca\w*|quita\w*|publica\w*|muestra\w*|sube\w*|pon\w*)\b (el |la |los |las )?(.+?) (del|en el|al) mercado\b""").find(q)?.let { m ->
            val hide = Regex("""^(oculta|esconde|saca|quita)""").containsMatchIn(m.groupValues[1])
            return "market:${if (hide) "hide" else "show"}:${m.groupValues[3].trim()}"
        }
        // Permisos del equipo
        PERMS.firstOrNull { it.first.containsMatchIn(q) }?.let { (_, key) ->
            val deny = Regex("""\b(no pueda|no deja\w*|no dejes|quita\w*|ya no|sin permiso|bloquea\w*)\b""").containsMatchIn(q)
            val allow = Regex("""\b(pueda|dale|deja que|permite\w*|dejale|habilita\w*)\b""").containsMatchIn(q)
            if ((deny || allow) && Regex("""\b(permiso|pueda|dale|deja|dejale|bloquea\w*|habilita\w*|quitale|permite\w*)\b""").containsMatchIn(q)) {
                return "perm:${if (deny) "deny" else "allow"}:$key:$q"
            }
        }
        // Datos del negocio
        Regex("""\b(telefono|celular|numero|whatsapp) (del negocio|de la tienda|de mi negocio)?\s*(es|a|al|por)?\s*([0-9 ]{6,})""").find(q)?.let { m ->
            if (Regex("""\b(cambia\w*|pon\w*|actualiza\w*|mi|nuevo)\b""").containsMatchIn(q)) return "biz:phone:${m.groupValues[4].replace(" ", "")}"
        }
        Regex("""\b(direccion) (del negocio|de la tienda)?\s*(es|a|por)?\s+(.{5,})""").find(q)?.let { m ->
            if (Regex("""\b(cambia\w*|pon\w*|actualiza\w*|nueva|mi)\b""").containsMatchIn(q)) return "biz:address:${m.groupValues[4].trim()}"
        }
        if (Regex("""\b(horario|abro|abre|abrimos|cierro|cierra|cerramos)\b""").containsMatchIn(q) &&
            Regex("""\b(a las|de \d|desde las)\b""").containsMatchIn(q) &&
            !Regex("""\bcaja\b""").containsMatchIn(q)) {
            val range = parseHours(q)
            if (range != null) return "biz:hours:$range"
        }
        // ¿Cómo hago…?
        val asksHow = Regex("""\b(como|donde|ensename|explicame|tutorial|pasos para)\b""").containsMatchIn(q) &&
            !Regex("""\bcomo (voy|vamos|me fue|me va|va|van|esta|estan|estoy|ando)\b""").containsMatchIn(q)
        if (asksHow) {
            HOWTO.firstOrNull { it.match.containsMatchIn(q) }?.let { return "howto:${it.id}" }
        }
        if (Regex("""\b(importa\w*|carga\w*|sube\w*|registra\w*) (productos|mi lista|la lista|inventario) (desde|de|con) (una )?(foto|imagen|excel|lista)\b""").containsMatchIn(q)) return "howto:import"
        return null
    }

    private val PERMS = listOf(
        Regex("""\bcaja\b""") to TeamPermissions.CASH,
        Regex("""\bgastos?\b""") to TeamPermissions.EXPENSES,
        Regex("""\b(fiado|fiar|deudores|deudas|credito)\b""") to TeamPermissions.CREDIT,
        Regex("""\bhistorial\b""") to TeamPermissions.HISTORY,
        Regex("""\b(metricas|reportes|rendimiento|ganancias)\b""") to TeamPermissions.METRICS,
        Regex("""\b(inventario|catalogo|productos|precios)\b""") to TeamPermissions.PRODUCTS_CATALOG,
        Regex("""\b(vender|venda|ventas)\b""") to TeamPermissions.PRODUCTS_SELL,
        Regex("""\b(cobrar|cobre|cobranza|cobros)\b""") to TeamPermissions.LOANS_COLLECT,
        Regex("""\b(prestamos|prestar|preste)\b""") to TeamPermissions.LOANS_MANAGE,
        Regex("""\b(recepcion|check in|checkin)\b""") to TeamPermissions.HOTEL_FRONTDESK,
        Regex("""\breservas?\b""") to TeamPermissions.HOTEL_BOOKINGS,
        Regex("""\blimpieza\b""") to TeamPermissions.HOTEL_HOUSEKEEPING,
        Regex("""\bmantenimiento\b""") to TeamPermissions.HOTEL_MAINTENANCE,
        Regex("""\b(chat|mensajes de clientes)\b""") to TeamPermissions.CHAT_BUSINESS
    )

    private fun permLabel(key: String): String = when (key) {
        TeamPermissions.CASH -> "la caja"
        TeamPermissions.EXPENSES -> "los gastos"
        TeamPermissions.CREDIT -> "el fiado y los deudores"
        TeamPermissions.HISTORY -> "el historial"
        TeamPermissions.METRICS -> "las métricas"
        TeamPermissions.PRODUCTS_CATALOG -> "el inventario y los precios"
        TeamPermissions.PRODUCTS_SELL -> "vender"
        TeamPermissions.LOANS_COLLECT -> "cobrar cuotas"
        TeamPermissions.LOANS_MANAGE -> "los préstamos"
        TeamPermissions.HOTEL_FRONTDESK -> "la recepción"
        TeamPermissions.HOTEL_BOOKINGS -> "las reservas"
        TeamPermissions.HOTEL_HOUSEKEEPING -> "la limpieza"
        TeamPermissions.HOTEL_MAINTENANCE -> "el mantenimiento"
        TeamPermissions.CHAT_BUSINESS -> "el chat con clientes"
        else -> key
    }

    /** "de 8 a 8" → 08:00-20:00; "abro a las 7 y cierro a las 10 de la noche" → 07:00-22:00; solo "abro a las 9" → "09:00-". */
    fun parseHours(q: String): String? {
        fun hour(h: String, m: String?, tail: String): Int {
            var hh = h.toInt()
            if (Regex("""^\s*(de la )?(tarde|noche|pm)""").containsMatchIn(tail) && hh < 12) hh += 12
            return hh * 60 + (m?.toIntOrNull() ?: 0)
        }
        Regex("""\bde (\d{1,2})(?: (\d{2}))? (?:de la (?:manana|tarde|noche) |am |pm )?a (\d{1,2})(?: (\d{2}))?(.*)""").find(q)?.let { m ->
            val open = hour(m.groupValues[1], m.groupValues[2].ifBlank { null }, "")
            var close = hour(m.groupValues[3], m.groupValues[4].ifBlank { null }, m.groupValues[5])
            if (close <= open) close += 12 * 60
            return "${fmt(open)}-${fmt(close.coerceAtMost(23 * 60 + 59))}"
        }
        val openM = Regex("""\b(abro|abre|abrimos)\w* (desde )?a las (\d{1,2})(?: (\d{2}))?(.{0,15})""").find(q)
        val closeM = Regex("""\b(cierro|cierra|cerramos)\w* a las (\d{1,2})(?: (\d{2}))?(.{0,15})""").find(q)
        if (openM == null && closeM == null) return null
        val open = openM?.let { hour(it.groupValues[3], it.groupValues[4].ifBlank { null }, it.groupValues[5]) }
        var close = closeM?.let { hour(it.groupValues[2], it.groupValues[3].ifBlank { null }, it.groupValues[4]) }
        if (open != null && close != null && close <= open) close += 12 * 60
        if (open == null && close != null && close < 12 * 60) close += 12 * 60
        return "${open?.let { fmt(it) } ?: ""}-${close?.let { fmt(it.coerceAtMost(23 * 60 + 59)) } ?: ""}"
    }

    private fun fmt(min: Int) = "%02d:%02d".format(min / 60, min % 60)

    private val DAYS = mapOf("domingo" to Calendar.SUNDAY, "lunes" to Calendar.MONDAY, "martes" to Calendar.TUESDAY,
        "miercoles" to Calendar.WEDNESDAY, "jueves" to Calendar.THURSDAY, "viernes" to Calendar.FRIDAY, "sabado" to Calendar.SATURDAY)

    /** Cuándo avisar, en milisegundos; null si la frase no dice cuándo. */
    fun parseWhen(q: String, now: Calendar): Long? {
        Regex("""\ben (\d{1,3}|un|una|media) (minutos?|horas?|dias?)\b""").find(q)?.let { m ->
            val n = when (m.groupValues[1]) { "un", "una" -> 1.0; "media" -> 0.5; else -> m.groupValues[1].toDouble() }
            val ms = when {
                m.groupValues[2].startsWith("min") -> n * 60_000
                m.groupValues[2].startsWith("hora") -> n * 3_600_000
                else -> n * DAY
            }
            return now.timeInMillis + ms.toLong()
        }
        val cal = now.clone() as Calendar
        var dateSet = false
        when {
            Regex("""\bpasado manana\b""").containsMatchIn(q) -> { cal.add(Calendar.DAY_OF_YEAR, 2); dateSet = true }
            Regex("""\bmanana\b""").containsMatchIn(q.replace(Regex("""de la manana|en la manana|por la manana"""), "")) -> { cal.add(Calendar.DAY_OF_YEAR, 1); dateSet = true }
            Regex("""\bhoy\b""").containsMatchIn(q) -> dateSet = true
        }
        if (!dateSet) DAYS.entries.firstOrNull { Regex("""\b(el |este |el proximo )${it.key}\b""").containsMatchIn(q) }?.let { (_, dow) ->
            var add = (dow - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
            if (add == 0) add = 7
            cal.add(Calendar.DAY_OF_YEAR, add); dateSet = true
        }
        if (!dateSet) Regex("""\b(?:el|cada) (\d{1,2})\b(?! (?:minutos?|horas?|dias?))""").find(q)?.let { m ->
            val d = m.groupValues[1].toInt()
            if (d in 1..31 && !Regex("""a las ${d}\b""").containsMatchIn(q)) {
                if (cal.get(Calendar.DAY_OF_MONTH) >= d) cal.add(Calendar.MONTH, 1)
                cal.set(Calendar.DAY_OF_MONTH, d.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
                dateSet = true
            }
        }
        val time = Regex("""\ba las? (\d{1,2})(?: (\d{2}))?(?: y media)?(.{0,14})""").find(q)
        if (time != null) {
            var h = time.groupValues[1].toInt()
            val tail = time.groupValues[3]
            if (Regex("""^\s*(de la )?(tarde|noche|pm)""").containsMatchIn(tail) && h < 12) h += 12
            else if (!Regex("""^\s*(de la )?(manana|am)""").containsMatchIn(tail) && h in 1..6) h += 12
            val min = time.groupValues[2].toIntOrNull() ?: if (time.value.contains("y media")) 30 else 0
            cal.set(Calendar.HOUR_OF_DAY, h.coerceIn(0, 23)); cal.set(Calendar.MINUTE, min.coerceIn(0, 59))
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            if (!dateSet && cal.timeInMillis <= now.timeInMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }
        if (!dateSet) return null
        cal.set(Calendar.HOUR_OF_DAY, 9); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now.timeInMillis) cal.timeInMillis = now.timeInMillis + 60 * 60_000
        return cal.timeInMillis
    }

    /** Lo que hay que recordar, sin "recuérdame" ni la fecha. */
    fun reminderText(q: String): String = q
        .replace(Regex("""\b(oye|nexi|por favor|porfa)\b"""), " ")
        .replace(Regex("""\b(recuerdame|recordarme|recuerdeme|avisame|me recuerdas|pon(me)? un recordatorio( para)?|recordatorio( para)?)\b"""), " ")
        .replace(Regex("""\ben (\d{1,3}|un|una|media) (minutos?|horas?|dias?)\b"""), " ")
        .replace(Regex("""\b(pasado manana|manana|hoy)\b"""), " ")
        .replace(Regex("""\b(el |este |el proximo )?(lunes|martes|miercoles|jueves|viernes|sabado|domingo)\b"""), " ")
        .replace(Regex("""\ba las? \d{1,2}( \d{2})?( y media)?( de la (manana|tarde|noche)| am| pm)?"""), " ")
        .replace(Regex("""\b(el|cada) \d{1,2}\b"""), " ")
        .replace(Regex("""^\s*(que|de)\s+"""), "")
        .replace(Regex("""\s+"""), " ").trim()

    // ------------------------------------------------------------------ "¿cómo hago…?"

    data class HowTo(val id: String, val match: Regex, val title: String, val steps: String, val screen: String?)

    private val HOWTO = listOf(
        HowTo("receipt", Regex("""\b(boleta|factura|comprobante|ticket)\b"""), "Emitir una boleta",
            "1. Haz la venta con **Realizar venta**.\n2. Al terminar, toca **Comprobante** y elige boleta o factura.\n3. Compártela por WhatsApp o imprímela.\nTambién puedes decirme \"comparte la última boleta\".", "com.gomezmart.app.EmitirComprobanteActivity"),
        HowTo("product", Regex("""\b(producto|articulo|inventario)\b"""), "Agregar un producto",
            "1. Ve a **Productos** y toca **+**.\n2. Pon nombre, precio, costo y stock (la foto es opcional).\n3. Guarda. Si activas \"Mercado\", también se publica.\nO dime \"registra arroz a 3.50 con 20 unidades\".", "com.gomezmart.app.AddProductActivity"),
        HowTo("cash", Regex("""\bcaja\b"""), "Abrir y cerrar la caja",
            "1. Entra a **Caja** y ábrela con el efectivo inicial.\n2. Las ventas en efectivo se suman solas.\n3. Al final del día toca **Cerrar caja** y cuenta el dinero.\nO dime \"cierra la caja\" y te armo el arqueo.", "com.gomezmart.app.CajaActivity"),
        HowTo("debt", Regex("""\b(fiado|fiar|fio|fiarle|deudor\w*|deudas?|credito|cobro a)\b"""), "Vender al fiado y cobrar",
            "1. En la venta elige **Fiado** y el cliente.\n2. La deuda queda en **Deudores**.\n3. Cuando pague, abre su ficha y toca **Registrar pago**.\nO dime \"Juan me pagó 20\".", "com.gomezmart.app.DeudoresActivity"),
        HowTo("expense", Regex("""\bgastos?\b"""), "Anotar un gasto",
            "1. Entra a **Gastos** y toca **+**.\n2. Pon el monto y el concepto.\nO dime \"anota un gasto de 30 en luz\".", "com.gomezmart.app.GastosActivity"),
        HowTo("team", Regex("""\b(equipo|colaborador|empleado|trabajador|invito|invitar)\b"""), "Sumar a alguien a tu equipo",
            "1. Abre **Equipo**.\n2. Toca **Invitar**, elige su rol y comparte el código.\n3. Cuando entre, puedes cambiar sus permisos (o pídemelo: \"que Ana no pueda ver la caja\").", "com.gomezmart.app.team.TeamManageActivity"),
        HowTo("market", Regex("""\b(mercado|tienda online|tienda virtual|publico|publicar|catalogo online)\b"""), "Vender en el Mercado",
            "1. Abre **Mi Tienda** desde el inicio.\n2. Completa logo, horario y cómo entregas.\n3. Publica tus productos con foto.\nPara ocultar uno, dime \"oculta el cinturón del Mercado\".", "store"),
        HowTo("orders", Regex("""\b(pedidos?|delivery|envios?|ordenes)\b"""), "Atender pedidos",
            "1. Los pedidos del Mercado llegan a **Delivery**.\n2. Acéptalo, prepáralo y márcalo listo o en camino.\nO dime \"¿tengo pedidos?\".", "com.gomezmart.app.DeliveriesActivity"),
        HowTo("currency", Regex("""\b(moneda|idioma)\b"""), "Cambiar idioma o moneda",
            "Dime \"pon la app en inglés\" o \"cambia la moneda a soles\", o hazlo en los ajustes de tu cuenta.", "com.gomezmart.app.AccountSettingsActivity"),
        HowTo("import", Regex("""\b(importar|lista de productos|excel)\b"""), "Cargar muchos productos",
            "1. Toma una foto clara de tu lista de productos con precios.\n2. En mi panel toca **📋 Foto de lista**: leo cada producto y te dejo los registros listos para confirmar.\nDesde Excel todavía no se puede; por ahora usa la foto de la lista.", null),
        HowTo("backup", Regex("""\b(copia|respaldo|backup)\b"""), "Tus copias de seguridad",
            "Tus datos se guardan solos en la nube cuando hay internet. Dime \"haz una copia de seguridad\" para subir ahora lo pendiente.", null)
    )

    // ------------------------------------------------------------------ respuestas

    private fun confirm(label: String, spec: String) = NexiInlineAction(
        label = label, type = NexiInlineActionType.GENERAL_APPLY_SETTING, style = NexiActionStyle.PRIMARY, concept = spec
    )

    private fun reply(text: String, vararg buttons: NexiInlineAction) =
        NexiHotelBrain.NexiResponse(message = text, soundType = NexiHotelBrain.SoundType.POP, inlineActions = buttons.toList())

    private fun ownerOnly(context: Context): NexiHotelBrain.NexiResponse? =
        if (TeamAccess.isCollaboratorMode(context)) reply("Eso solo lo puede cambiar el dueño del negocio.") else null

    private fun bizType(context: Context) =
        context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", "PRODUCTS")?.uppercase() ?: "PRODUCTS"

    suspend fun respond(context: Context, spec: String): NexiHotelBrain.NexiResponse? = withContext(Dispatchers.IO) {
        val parts = spec.split(":", limit = 3)
        when (parts[0]) {
            "backup" -> if (parts[1] == "status") backupStatus(context) else backupNow(context)
            "remind" -> {
                if (parts[1] == "ask") return@withContext reply("¿Para cuándo te lo recuerdo? Por ejemplo: \"recuérdame pagar la luz el 5\" o \"mañana a las 3 llamar al proveedor\".")
                val at = parts[1].toLongOrNull() ?: return@withContext null
                val text = parts.getOrNull(2).orEmpty()
                scheduleReminder(context, at, text)
                reply("⏰ Listo, te aviso **${whenText(at)}**: $text.")
            }
            "vacation" -> {
                ownerOnly(context)?.let { return@withContext it }
                if (bizType(context) != "PRODUCTS") return@withContext reply("El modo vacaciones por ahora es para tiendas. En tu sistema puedes pausar la página desde su editor.")
                if (parts[1] == "off") reply("🏪 Vuelvo a abrir tu tienda en el Mercado con el horario de siempre.", confirm("🏪 Reabrir la tienda", "vacation:off"))
                else {
                    val days = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    reply("🏖️ Pongo tu tienda en pausa en el Mercado" + (if (days > 0) " por **$days día(s)**" else "") +
                        ": los clientes la verán como **Pausado · Solo consulta**. Si alguien igual te pide, el pedido te llega como programado para cuando vuelvas." +
                        (if (days > 0) " El día que vuelves te aviso para reabrirla." else " Cuando regreses dime \"reabre la tienda\"."),
                        confirm("🏖️ Pausar la tienda", "vacation:on:$days"))
                }
            }
            "market" -> {
                ownerOnly(context)?.let { return@withContext it }
                val hide = parts[1] == "hide"
                val name = parts.getOrNull(2).orEmpty()
                val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted }
                val m = NexiNameMatcher.match(name, products) { it.nombre }
                val p = m.unique ?: return@withContext reply(
                    if (m.ranked.isEmpty()) "No encontré \"$name\" en tus productos."
                    else "¿Cuál? " + m.ranked.take(4).joinToString(", ") { it.nombre } + "."
                )
                if (p.publishToMarketplace == !hide) return@withContext reply("**${p.nombre}** ya está ${if (hide) "oculto" else "publicado"} en el Mercado.")
                reply(if (hide) "🙈 Oculto **${p.nombre}** del Mercado. Sigue en tu inventario y lo puedes vender en tienda." else "🌐 Publico **${p.nombre}** en el Mercado.",
                    confirm(if (hide) "🙈 Ocultar ${p.nombre.take(18)}" else "🌐 Publicar ${p.nombre.take(18)}", "market:${if (hide) 0 else 1}:${p.id}"))
            }
            "perm" -> {
                ownerOnly(context)?.let { return@withContext it }
                val rest = parts.getOrNull(2).orEmpty()
                val key = rest.substringBefore(":")
                val query = rest.substringAfter(":")
                val deny = parts[1] == "deny"
                val members = loadMembers(context) ?: return@withContext reply("No pude leer tu equipo. Revisa tu internet.")
                if (members.isEmpty()) return@withContext reply("Aún no tienes colaboradores. Dime \"¿cómo invito a alguien a mi equipo?\".")
                val found = members.filter { mem -> NexiNameMatcher.normalize(mem.name).split(" ").any { it.length >= 3 && Regex("""\b$it\b""").containsMatchIn(query) } }
                val member = found.singleOrNull() ?: return@withContext reply(
                    "¿A quién de tu equipo? " + members.take(6).joinToString(", ") { it.name } + "."
                )
                val has = key in member.permissions
                if (has != deny) return@withContext reply("**${member.name}** ya ${if (deny) "no puede" else "puede"} usar ${permLabel(key)}.")
                reply("👥 ${if (deny) "Le quito" else "Le doy"} a **${member.name}** el permiso de ${permLabel(key)}.",
                    confirm(if (deny) "🔒 Quitar permiso" else "🔓 Dar permiso", "perm:${member.uid}:${if (deny) 0 else 1}:$key"))
            }
            "biz" -> {
                ownerOnly(context)?.let { return@withContext it }
                val value = parts.getOrNull(2).orEmpty()
                when (parts[1]) {
                    "phone" -> reply("📞 Cambio el teléfono del negocio a **$value**.", confirm("📞 Guardar teléfono", spec))
                    "address" -> reply("📍 Cambio la dirección del negocio a **$value**.", confirm("📍 Guardar dirección", spec))
                    "hours" -> {
                        if (bizType(context) != "PRODUCTS") return@withContext reply("El horario se cambia desde el editor de tu página.")
                        val (o, c) = value.split("-").let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
                        val txt = when {
                            o.isNotBlank() && c.isNotBlank() -> "de **$o** a **$c**"
                            o.isNotBlank() -> "abriendo a las **$o** (el cierre queda igual)"
                            else -> "cerrando a las **$c** (la apertura queda igual)"
                        }
                        reply("🕗 Cambio el horario de tu tienda en el Mercado $txt, en los días que abres. Los días cerrados siguen cerrados.", confirm("🕗 Guardar horario", spec))
                    }
                    else -> null
                }
            }
            "howto" -> {
                val h = HOWTO.firstOrNull { it.id == parts[1] } ?: return@withContext null
                reply("💡 **${h.title}**\n${h.steps}", *listOfNotNull(h.screen?.let { confirm("📲 Ir ahí", "screen:$it") }).toTypedArray())
            }
            else -> null
        }
    }

    private fun whenText(at: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val today = Calendar.getInstance()
        val day = when {
            c.get(Calendar.YEAR) == today.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) -> "hoy"
            c.get(Calendar.DAY_OF_YEAR) - today.get(Calendar.DAY_OF_YEAR) == 1 && c.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> "mañana"
            else -> java.text.SimpleDateFormat("EEEE d 'de' MMMM", java.util.Locale.forLanguageTag("es")).format(c.time)
        }
        return "$day a las " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(c.time).lowercase()
    }

    // ------------------------------------------------------------------ copia de seguridad

    private const val SYNC_PREFS = "SyncStatus"
    const val KEY_LAST_UPLOAD = "last_upload_ok"

    private fun pendingCount(context: Context): Int = try {
        val db = AppDatabase.getDatabase(context)
        db.productDao().allUnsyncedProducts.size + db.saleDao().allUnsyncedSales.size
    } catch (_: Exception) { 0 }

    private suspend fun backupStatus(context: Context): NexiHotelBrain.NexiResponse {
        val last = context.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_UPLOAD, 0L)
        val pending = pendingCount(context)
        val whenTxt = if (last > 0) whenAgo(last) else "todavía no la registré en este teléfono"
        return reply("☁️ Tu última copia en la nube: **$whenTxt**." +
            (if (pending > 0) " Hay $pending cambio(s) por subir." else " Todo está al día.") +
            " Tus datos se guardan solos cuando hay internet.",
            *(if (pending > 0) arrayOf(confirm("☁️ Subir ahora", "backup:now")) else emptyArray()))
    }

    private fun whenAgo(t: Long): String {
        val min = (System.currentTimeMillis() - t) / 60_000
        return when {
            min < 2 -> "hace un momento"
            min < 60 -> "hace $min minutos"
            min < 24 * 60 -> "hace ${min / 60} hora(s)"
            else -> "hace ${min / (24 * 60)} día(s)"
        }
    }

    private suspend fun backupNow(context: Context): NexiHotelBrain.NexiResponse {
        if (FirebaseAuth.getInstance().currentUser == null) return reply("Inicia sesión para guardar tus datos en la nube.")
        val pending = pendingCount(context)
        SyncManager(context).scheduleOfflineSync(immediate = true)
        return reply("☁️ Listo, estoy subiendo tu información a la nube" +
            (if (pending > 0) " ($pending cambio(s) pendientes)." else "; ya estaba casi todo al día.") +
            " Si no tienes internet, se sube sola apenas vuelva la conexión.")
    }

    // ------------------------------------------------------------------ equipo

    private suspend fun loadMembers(context: Context): List<com.gomezmart.app.team.TeamMember>? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        val type = bizType(context)
        return try {
            withTimeoutOrNull(8_000) {
                FirebaseFirestore.getInstance().collection("users").document(uid).collection("team").get().await()
            }?.documents?.map { TeamRepository.parseMember(it) }?.filter { type in it.businessTypes && it.isActive }
        } catch (_: Exception) { null }
    }

    // ------------------------------------------------------------------ recordatorios

    private const val VACATION_WORK = "nexi_vacation_return"

    fun scheduleReminder(context: Context, at: Long, text: String, uniqueName: String? = null) {
        val delay = (at - System.currentTimeMillis()).coerceAtLeast(5_000)
        val req = OneTimeWorkRequestBuilder<NexiReminderWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("text" to text.take(200), "id" to (at % 100_000).toInt() + 6000))
            .addTag("nexi_reminder")
            .build()
        val wm = WorkManager.getInstance(context)
        // El aviso de regreso de vacaciones es uno solo: se reemplaza al volver a pausar y se cancela al reabrir.
        if (uniqueName != null) wm.enqueueUniqueWork(uniqueName, androidx.work.ExistingWorkPolicy.REPLACE, req) else wm.enqueue(req)
    }

    // ------------------------------------------------------------------ aplicar lo confirmado

    /** "store" es el editor en vivo de la tienda (el mismo que abre "Mi Tienda" en el inicio). */
    private fun screenIntent(context: Context, target: String): Intent {
        if (target != "store") return Intent().setClassName(context, target)
        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        return Intent(context, com.gomezmart.app.StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", uid)
            putExtra("IS_OWNER", true)
            putExtra("FORCE_RUBRO", "PRODUCTS")
            putExtra("STORE_NAME", prefs.getString("PRODUCTS_name", prefs.getString("business_name", "Mi Tienda")) ?: "Mi Tienda")
        }
    }

    suspend fun apply(context: Context, spec: String): Pair<String, Intent?> = withContext(Dispatchers.IO) {
        val parts = spec.split(":", limit = 4)
        when (parts[0]) {
            "screen" -> "📲 Listo, te llevé a esa pantalla." to screenIntent(context, spec.removePrefix("screen:"))
            "backup" -> backupNow(context).message to null
            "market" -> {
                val dao = AppDatabase.getDatabase(context).productDao()
                val p = dao.allProducts.firstOrNull { it.id == parts.getOrNull(2) } ?: return@withContext "No encontré ese producto." to null
                val updated = p.copy(publishToMarketplace = parts[1] == "1", timestamp = System.currentTimeMillis(), isSynced = false)
                dao.update(updated)
                SyncManager(context).let { it.syncProductToCloud(updated); it.scheduleOfflineSync() }
                (if (updated.publishToMarketplace) "🌐 **${p.nombre}** ya se publica en el Mercado." else "🙈 **${p.nombre}** ya no aparece en el Mercado.") to null
            }
            "perm" -> {
                val uid = parts.getOrNull(1) ?: return@withContext "No encontré a esa persona." to null
                val allow = parts.getOrNull(2) == "1"
                val key = parts.getOrNull(3).orEmpty()
                val member = loadMembers(context)?.firstOrNull { it.uid == uid } ?: return@withContext "No pude leer tu equipo. Revisa tu internet." to null
                val perms = member.permissions.toMutableSet().apply { if (allow) add(key) else remove(key) }
                val r = TeamRepository.updateMember(uid, permissions = perms.associateWith { true })
                (if (r.value == true) "✅ Listo: **${member.name}** ${if (allow) "ya puede usar" else "ya no puede usar"} ${permLabel(key)}."
                else "No se pudo cambiar el permiso. ${r.message}") to null
            }
            "biz" -> {
                val value = spec.split(":", limit = 3).getOrNull(2).orEmpty()
                when (parts[1]) {
                    "phone", "address" -> {
                        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                        val type = bizType(context)
                        val k = if (parts[1] == "phone") "phone" else "address"
                        prefs.edit().putString("${type}_$k", value).putString("business_$k", value).apply()
                        SyncManager(context).syncBusinessSettingsToCloud()
                        (if (k == "phone") "📞 Teléfono del negocio guardado: **$value**." else "📍 Dirección del negocio guardada: **$value**.") to null
                    }
                    "hours" -> saveHours(context, value) to null
                    else -> "No pude aplicar ese cambio." to null
                }
            }
            "vacation" -> setVacation(context, parts[1] == "on", parts.getOrNull(2)?.toIntOrNull() ?: 0) to null
            else -> "No pude aplicar ese cambio." to null
        }
    }

    private fun settingsRef(): com.google.firebase.firestore.DocumentReference? {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return null
        return FirebaseFirestore.getInstance().collection("users").document(uid).collection("settings").document("PRODUCTS")
    }

    private suspend fun currentConfig(): Map<String, Any?> = try {
        @Suppress("UNCHECKED_CAST")
        (withTimeoutOrNull(8_000) { settingsRef()?.get()?.await() }?.get("product_store_config") as? Map<String, Any?>).orEmpty()
    } catch (_: Exception) { emptyMap() }

    private suspend fun saveHours(context: Context, range: String): String {
        val ref = settingsRef() ?: return "Inicia sesión para cambiar el horario."
        val (open, close) = range.split("-").let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
        @Suppress("UNCHECKED_CAST")
        val current = (currentConfig()["weekly_schedule"] as? Map<String, Any?>)?.mapValues { it.value.toString() }
            ?.takeIf { it.isNotEmpty() } ?: com.gomezmart.app.data.ProductStoreConfig.defaultWeeklySchedule()
        val updated = current.mapValues { (_, v) ->
            if (v.equals("CLOSED", true)) v else {
                val o = open.ifBlank { v.substringBefore("-") }
                val c = close.ifBlank { v.substringAfter("-") }
                "$o-$c"
            }
        }
        return try {
            ref.set(mapOf("product_store_config" to mapOf("weekly_schedule" to updated)), SetOptions.merge()).await()
            "🕗 Horario guardado: " + com.gomezmart.app.util.ProductStoreScheduleHelper.formatWeeklyScheduleSummary(updated)
        } catch (e: Exception) { "No se pudo guardar el horario. Revisa tu internet." }
    }

    private suspend fun setVacation(context: Context, on: Boolean, days: Int): String {
        val ref = settingsRef() ?: return "Inicia sesión para pausar la tienda."
        val cfg = currentConfig()
        val mode = cfg["availability_mode"]?.toString().orEmpty()
        return try {
            if (on) {
                val until = if (days > 0) System.currentTimeMillis() + days * DAY else 0L
                val prev = if (mode == com.gomezmart.app.data.ProductStoreConfig.AVAILABILITY_PAUSED) cfg["vacation_prev_mode"]?.toString().orEmpty() else mode
                ref.set(mapOf("product_store_config" to mapOf(
                    "availability_mode" to com.gomezmart.app.data.ProductStoreConfig.AVAILABILITY_PAUSED,
                    "vacation_until" to until,
                    "vacation_prev_mode" to prev.ifBlank { com.gomezmart.app.data.ProductStoreConfig.AVAILABILITY_AUTO_SCHEDULE }
                )), SetOptions.merge()).await()
                if (until > 0) scheduleReminder(context, until - 2 * 60 * 60_000, "hoy vuelves de vacaciones: dime \"reabre la tienda\"", VACATION_WORK)
                else WorkManager.getInstance(context).cancelUniqueWork(VACATION_WORK)
                "🏖️ Tu tienda quedó en pausa en el Mercado" + (if (days > 0) " por $days día(s)." else ".") + " ¡Buen descanso!"
            } else {
                val prev = cfg["vacation_prev_mode"]?.toString().orEmpty().ifBlank { com.gomezmart.app.data.ProductStoreConfig.AVAILABILITY_AUTO_SCHEDULE }
                ref.set(mapOf("product_store_config" to mapOf("availability_mode" to prev, "vacation_until" to 0L)), SetOptions.merge()).await()
                WorkManager.getInstance(context).cancelUniqueWork(VACATION_WORK)
                "🏪 Tu tienda volvió a abrir en el Mercado."
            }
        } catch (e: Exception) { "No se pudo cambiar el estado de la tienda. Revisa tu internet." }
    }
}

/** Avisa un recordatorio que se pidió a Nexi. */
class NexiReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val text = inputData.getString("text").orEmpty().ifBlank { "Tienes un recordatorio" }
        NexiNotifier.show(applicationContext, inputData.getInt("id", 6000), "⏰ Recordatorio de Nexi", text.replaceFirstChar { it.uppercase() }, "mis recordatorios")
        return Result.success()
    }
}
