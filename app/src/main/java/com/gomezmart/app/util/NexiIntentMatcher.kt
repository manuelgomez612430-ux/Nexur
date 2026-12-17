package com.gomezmart.app.util

/**
 * Entiende cómo escribe la gente de verdad (faltas, jerga, sin tildes, palabras sueltas) para
 * responder sin IA las preguntas de datos. Primero corrige faltas comunes contra un vocabulario
 * del negocio y luego busca la idea (concepto) de la pregunta. Si duda entre dos ideas, no decide
 * y deja que la IA clasifique.
 */
object NexiIntentMatcher {

    /** Palabras que significan "haz algo": esas van a la IA (o al agente), nunca a un atajo. */
    val ORDER_WORDS = Regex(
        "\\b(vende|vendele|vendi(le|me)|registra|registrame|anota|anotame|apunta|cobra|cobrale|cobrar a|paga|pagale|abona|agrega|agregale|" +
            "suma|resta|cambia|cambiale|marca|extiende|prorroga|haz|hazme|manda|mandale|envia|enviale|redacta|escribe|escribele|" +
            "analiza|por que|porque|recomienda|compara|explica|sube|subele|baja|bajale|crea|creame|borra|elimina|reporta|libera|" +
            "y luego|despues|recuerda|recuerdale|recuerdales|olvida|dile|diles|asigna|responde|respondele|contesta|contestale|" +
            "reserva|separa|hospeda|ingresa|check ?in|check ?out|presta|prestale|refinancia|posterga|aplaza|devuelve|descuenta|" +
            "pon|ponle|programa|activa|desactiva|apaga|enciende|arma|prepara|genera|comparte|exporta|imprime)\\b"
    )

    fun looksLikeOrder(normalized: String): Boolean = ORDER_WORDS.containsMatchIn(normalized)

    /** Vocabulario para corregir faltas (la forma correcta, ya normalizada). */
    private val VOCAB = listOf(
        "vendi", "venta", "ventas", "vendido", "vendimos", "ganancia", "ganancias", "utilidad", "ingresos", "gastos", "gaste",
        "deudores", "deuda", "deudas", "deben", "fiado", "fiados", "credito", "stock", "inventario", "agotado", "agotados",
        "agotando", "reponer", "proveedor", "pedido", "pedidos", "pedir", "comprar", "pronostico", "proyeccion", "semana",
        "mes", "hoy", "ayer", "manana", "meta", "objetivo", "avisos", "alertas", "tareas", "equipo", "empleados",
        "trabajadores", "mensajes", "clientes", "cliente", "habitacion", "habitaciones", "cuarto", "cuartos", "libres",
        "ocupadas", "ocupacion", "disponibles", "huesped", "huespedes", "reservas", "llegadas", "salidas", "cobros",
        "cobrar", "cobranza", "cuotas", "vencidos", "vencidas", "atrasados", "morosos", "cartera", "prestamos", "ruta",
        "puntaje", "puntuales", "resumen", "cuanto", "cuantos", "cuantas", "quien", "quienes", "tengo", "falta", "faltan",
        "productos", "producto", "caja", "notas", "recuerdas", "negocio", "tienda", "hotel", "como", "voy", "estoy"
    )

    private fun lev(a: String, b: String): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
        return prev[b.length]
    }

    /** Jerga y formas cortas frecuentes → palabra que entiende el resto del sistema. */
    private val SLANG = mapOf(
        "q" to "que", "k" to "que", "xq" to "por que", "pq" to "por que", "cuant" to "cuanto",
        "hab" to "habitacion", "habs" to "habitaciones", "hbt" to "habitacion", "x" to "por", "d" to "de", "tmb" to "tambien",
        "vnts" to "ventas", "vtas" to "ventas", "prod" to "productos", "prods" to "productos", "kiero" to "quiero",
        "ai" to "hay", "ay" to "hay", "aki" to "aqui", "oy" to "hoy", "llo" to "yo", "plata" to "dinero", "luca" to "soles",
        "lucas" to "soles", "chamba" to "trabajo", "jato" to "casa"
    )

    /** Corrige faltas y jerga palabra por palabra (texto ya normalizado). */
    fun correct(normalized: String): String = normalized.split(' ').filter { it.isNotBlank() }.joinToString(" ") { w ->
        SLANG[w] ?: when {
            w.length < 4 || w.any(Char::isDigit) || w in VOCAB -> w
            else -> {
                val max = if (w.length >= 8) 2 else 1
                VOCAB.map { it to lev(w, it) }.filter { it.second <= max }.minByOrNull { it.second }?.first ?: w
            }
        }
    }

    private class Concept(val tool: String, val types: Set<String>, val words: Regex, val args: (String) -> Map<String, String> = { emptyMap() })

    private fun period(q: String) = when {
        Regex("\\bayer\\b").containsMatchIn(q) -> "ayer"
        Regex("\\bsemana\\b").containsMatchIn(q) -> "semana"
        Regex("\\bmes\\b").containsMatchIn(q) -> "mes"
        else -> "hoy"
    }

    private val ALL = setOf("PRODUCTS", "HOTEL", "LOANS")
    private val CONCEPTS = listOf(
        Concept("ventas", setOf("PRODUCTS"), Regex("\\b(vendi|vendimos|vendido|ventas?|facture|facturado|ingresos?|cuanto entro|cuanto hice|caja de hoy|gane|ganancias?|utilidad)\\b")) { mapOf("periodo" to period(it)) },
        Concept("stock_bajo", setOf("PRODUCTS"), Regex("\\b(agotad\\w*|agotando|se (acaba|acabo|termina|termino)|queda poco|quedan pocos|poco stock|sin stock|reponer|que falta|que me falta)\\b")),
        Concept("deudores", setOf("PRODUCTS"), Regex("\\b(deudores|me deben|me debe la gente|fiados?|quien(es)? debe|deudas?)\\b")),
        Concept("pedido_proveedor", setOf("PRODUCTS"), Regex("\\b(proveedor|que (pido|compro|pedir|comprar)|surtir|abastecer|hacer pedido)\\b")),
        Concept("pedidos", setOf("PRODUCTS"), Regex("\\b(pedidos? (del mercado|online|nuevos?|pendientes?)|me (pidieron|compraron) (por|en) (el mercado|la app))\\b")),
        Concept("pronostico", ALL, Regex("\\b(pronostico|proyeccion|prevision|cuanto (vendere|cobrare|voy a (vender|cobrar))|proxima semana|semana que viene)\\b")),
        Concept("alertas", ALL, Regex("\\b(avisos?|alertas?|algo urgente|algo importante|novedades)\\b")),
        Concept("tareas_equipo", ALL, Regex("\\b(tareas?|equipo|empleados?|trabajadores?|colaboradores?)\\b")),
        Concept("mensajes_clientes", ALL, Regex("\\b(mensajes?|me escribi\\w*|chats? de (los )?clientes)\\b")),
        Concept("meta", ALL, Regex("\\b(meta|objetivo)\\b")),
        Concept("notas", ALL, Regex("\\b(que (recuerdas|sabes)|tus notas|mis notas|que anotaste)\\b")),
        Concept("ocupacion", setOf("HOTEL"), Regex("\\b(libres?|ocupad\\w*|ocupacion|disponibles?|desocupad\\w*|vacias?|llegadas|salidas|quien(es)? (sale|llega)n?)\\b")),
        Concept("ruta_cobro", setOf("LOANS"), Regex("\\b(ruta|recorrido|por donde (empiezo|cobro)|a quien (cobro|voy) primero)\\b")),
        Concept("puntaje_clientes", setOf("LOANS"), Regex("\\b(puntaje|puntual\\w*|buenos pagadores|malos pagadores|quien paga mejor)\\b")),
        Concept("cobros", setOf("LOANS"), Regex("\\b(vencid\\w*|atrasad\\w*|morosos?)\\b")) { mapOf("tipo" to "vencidos") },
        Concept("cobros", setOf("LOANS"), Regex("\\b(cobrar hoy|cobros? de hoy|toca cobrar|cobranza de hoy|cuotas de hoy)\\b")) { mapOf("tipo" to "hoy") },
        Concept("cartera", setOf("LOANS"), Regex("\\b(cartera|cuanto (tengo prestado|me deben)|capital|ganancia)\\b")),
        Concept("arqueo", setOf("PRODUCTS"), Regex("\\b(arqueo|cuanto (debe|deberia) haber en (la )?caja|como esta la caja|cuadre de caja)\\b")),
        Concept("precios", setOf("PRODUCTS"), Regex("\\b(margen|margenes|precios? (bajos?|mal puestos?)|pierdo plata|estoy perdiendo|vendo (muy )?barato|vendo al costo)\\b")),
        Concept("sin_ventas", setOf("PRODUCTS"), Regex("\\b(no se vende\\w*|sin ventas|dinero parado|estancad\\w*|que no sale\\w*|no rota\\w*)\\b")),
        Concept("clientes_frecuentes", ALL, Regex("\\b(clientes? (frecuentes?|fieles)|huespedes frecuentes|ya no (vienen?|regresan?)|dejaron de venir|no (han|ha) vuelto|no volvieron)\\b")),
        Concept("tarifas", setOf("HOTEL"), Regex("\\b(tarifas?|temporada|subir (el |los )?precios?|cuanto cobro (la|por) noche)\\b")),
        Concept("evaluar_cliente", setOf("LOANS"), Regex("\\b(le presto|prestarle|puedo prestar(le)?|le prestaria|es (buen|confiable)\\w*|conviene prestar(le)?)\\b")) { q ->
            mapOf("texto" to q.substringAfterLast(" a ", "").trim().ifBlank { q.substringAfterLast("prestarle", "").trim() })
        },
        Concept("resumen_semana", ALL, Regex("\\b(resumen (de la|semanal|de esta) semana|como (me|nos)? ?fue (la|esta) semana|la semana pasada|esta semana como)\\b")),
        Concept("resumen_dia", ALL, Regex("\\b(como (voy|vamos|estoy|va todo|va el negocio)|resumen|que tal (el dia|hoy|va todo))\\b")),
    )


    /**
     * Órdenes sencillas que no necesitan datos extra: se ejecutan sin IA (gratis e
     * instantáneo). Devuelve el tipo de acción del agente y su descripción.
     */
    fun matchAction(businessType: String, normalized: String): Pair<String, String?>? {
        val q = correct(normalized)
        if (q.isBlank() || q.length > 120) return null
        val noNumbers = q.none(Char::isDigit)
        fun has(r: String) = Regex(r).let { it.containsMatchIn(normalized) || it.containsMatchIn(q) }
        return when {
            businessType == "PRODUCTS" && has("\\b(cierra|cierre|cerrar|cerremos|cierro|cuadra|cuadrar|cuadremos)\\b.*\\b(caja|dia|turno)\\b") -> "CLOSE_CASH" to null
            businessType != "HOTEL" && has("\\b(recuerda\\w*|avisa\\w*|manda\\w*|envia\\w*|cobra\\w*|escribe\\w*)\\b.*\\b(todos|deben|deudores|atrasados|morosos)\\b") -> "REMIND_DEBTORS" to null
            businessType == "PRODUCTS" && has("\\b(arma\\w*|prepara\\w*|haz|hazme|genera\\w*)\\b.*\\bpedido\\b") && !has("\\bcliente") -> "SUPPLIER_ORDER" to null
            has("\\b(reporte|informe)\\b.*\\b(mes|mensual|pdf)\\b") -> "MONTH_REPORT" to null
            has("\\b(apaga|desactiva|quita|ya no (quiero|me mandes))\\b.*\\b(avisos?|alertas?)\\b") -> "SET_ALERTS" to "off"
            has("\\b(activa|enciende|prende)\\b.*\\b(avisos?|alertas?)\\b") -> "SET_ALERTS" to "on"
            businessType == "PRODUCTS" && noNumbers && has("\\b(arregla\\w*|corrige|ajusta|revisa|mejora)\\b.*\\bprecios\\b") -> "PRICE_FIX" to null
            businessType == "PRODUCTS" && noNumbers && has("\\b(arma\\w*|haz|hazme|crea\\w*|prepara\\w*)\\b.*\\b(ofertas?|promo\\w*|descuentos?)\\b") -> "PROMOTE_IDLE" to null
            noNumbers && has("\\b(invita\\w*|escribe\\w*|manda\\w*|recupera\\w*)\\b.*\\bclientes\\b") -> "INVITE_CLIENTS" to null
            else -> null
        }
    }
    /**
     * Herramienta que responde la pregunta, o null si hay que hacer algo, si no se entiende o si
     * encaja con dos ideas distintas (entonces decide la IA).
     */
    fun match(businessType: String, normalized: String): Pair<String, Map<String, String>>? {
        if (normalized.isBlank() || normalized.length > 120 || looksLikeOrder(normalized)) return null
        val q = correct(normalized)
        if (looksLikeOrder(q)) return null
        val hits = CONCEPTS.filter { businessType in it.types && it.words.containsMatchIn(q) }
        val tools = hits.map { it.tool }.distinct()
        // "resumen" es general: si además hay una idea concreta, gana la concreta.
        val chosen = when {
            tools.size == 1 -> hits.first()
            tools.size == 2 && "resumen_dia" in tools -> hits.first { it.tool != "resumen_dia" }
            else -> return null
        }
        return chosen.tool to chosen.args(q)
    }
}

/** Aviso corto, una sola vez: Nexi por ahora solo funciona en español. */
object NexiLanguageNotice {
    private const val PREFS = "NexiLanguageNotice"
    private const val KEY = "shown_v1"

    fun showOnce(activity: android.app.Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val prefs = activity.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY, false)) return
        prefs.edit().putBoolean(KEY, true).apply()
        val spanish = AppLanguage.isSpanish(activity)
        val body = "Para usarlo, escríbele o háblale en español. Pronto Nexi podrá responderte en tu idioma." +
            if (spanish) "" else "\n\nFor now Nexi only works in Spanish. Please write or speak to it in Spanish. Your language is coming soon."
        try {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle("🇪🇸 Nexi por ahora solo habla español")
                .setMessage(body)
                .setPositiveButton(if (spanish) "Entendido" else "Entendido / OK", null)
                .show()
        } catch (_: Exception) {}
    }
}
