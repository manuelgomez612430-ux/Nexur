package com.gomezmart.app.util

import android.content.Context
import android.content.Intent

/**
 * Nexi cambia ajustes de la app: idioma, moneda, sonidos y abre las pantallas de configuración.
 * Lo entiende sin IA ("pon la app en inglés", "cambia la moneda a soles", "quita los sonidos").
 * El cambio siempre pasa por un botón de confirmación; idioma y moneda reinician la app para que
 * todas las pantallas queden iguales.
 */
object NexiSettings {

    private val LANGS = listOf(
        "en" to Regex("""\b(ingles|english)\b"""),
        "es" to Regex("""\b(espanol|castellano|spanish)\b"""),
        "pt" to Regex("""\b(portugues|portuguese|brasileno)\b"""),
        "it" to Regex("""\b(italiano|italian)\b""")
    )

    /** (código de moneda, país) según lo que escribió la persona. */
    private val MONEY = listOf(
        Regex("""\b(soles?|sol peruano|pen|peru)\b""") to ("PEN" to "PE"),
        Regex("""\b(dolar(es)?|usd|dolares americanos|estados unidos)\b""") to ("USD" to "US"),
        Regex("""\b(euros?|eur|espana)\b""") to ("EUR" to "ES"),
        Regex("""\b(pesos? mexicanos?|mxn|mexico)\b""") to ("MXN" to "MX"),
        Regex("""\b(pesos? colombianos?|cop|colombia)\b""") to ("COP" to "CO"),
        Regex("""\b(pesos? chilenos?|clp|chile)\b""") to ("CLP" to "CL"),
        Regex("""\b(pesos? argentinos?|ars|argentina)\b""") to ("ARS" to "AR"),
        Regex("""\b(bolivianos?|bob|bolivia)\b""") to ("BOB" to "BO"),
        Regex("""\b(reais|real brasileno|brl|brasil)\b""") to ("BRL" to "BR"),
        Regex("""\b(guaranies?|pyg|paraguay)\b""") to ("PYG" to "PY"),
        Regex("""\b(pesos? uruguayos?|uyu|uruguay)\b""") to ("UYU" to "UY"),
        Regex("""\b(bolivares?|ves|venezuela)\b""") to ("VES" to "VE"),
        Regex("""\b(quetzales?|gtq|guatemala)\b""") to ("GTQ" to "GT"),
        Regex("""\b(lempiras?|hnl|honduras)\b""") to ("HNL" to "HN"),
        Regex("""\b(cordobas?|nio|nicaragua)\b""") to ("NIO" to "NI"),
        Regex("""\b(colones?|crc|costa rica)\b""") to ("CRC" to "CR"),
        Regex("""\b(pesos? dominicanos?|dop|republica dominicana)\b""") to ("DOP" to "DO"),
        Regex("""\b(ecuador)\b""") to ("USD" to "EC"),
        Regex("""\b(panama)\b""") to ("USD" to "PA"),
        Regex("""\b(el salvador)\b""") to ("USD" to "SV")
    )

    private val CHANGE = Regex("""\b(cambia\w*|pon\w*|pasa\w*|configura\w*|usa\w*|quiero|ponle|cambiar|poner|activa\w*|traduc\w*)\b""")

    /**
     * Pura (probada en JVM): devuelve "lang:en", "cur:USD:US", "sound:on|off" u "open:notifications|account|settings".
     */
    fun parse(q: String): String? {
        val idioma = Regex("""\b(idioma|lenguaje|language)\b""").containsMatchIn(q)
        val moneda = Regex("""\b(moneda|divisa|currency|tipo de cambio de la app)\b""").containsMatchIn(q)
        val changing = CHANGE.containsMatchIn(q) || q.startsWith("en ")
        if (idioma || (changing && Regex("""\b(app|aplicacion|todo)\b.*\ben\b""").containsMatchIn(q))) {
            LANGS.firstOrNull { it.second.containsMatchIn(q) }?.let { return "lang:${it.first}" }
            if (idioma) return "open:language"
        }
        if (moneda || (changing && Regex("""\b(precios?|montos?|cobrar)\b.*\ben\b""").containsMatchIn(q))) {
            MONEY.firstOrNull { it.first.containsMatchIn(q) }?.let { return "cur:${it.second.first}:${it.second.second}" }
            if (moneda) return "open:currency"
        }
        if (Regex("""\b(sonidos?|ruiditos?|efectos? de sonido)\b""").containsMatchIn(q)) {
            if (Regex("""\b(quita\w*|apaga\w*|desactiva\w*|silencia\w*|sin)\b""").containsMatchIn(q)) return "sound:off"
            if (Regex("""\b(pon\w*|activa\w*|prende\w*|enciende\w*|con)\b""").containsMatchIn(q)) return "sound:on"
        }
        if (Regex("""\b(abre|abrir|ir a|llevame a|muestrame)\b""").containsMatchIn(q)) {
            if (Regex("""\bnotificacion""").containsMatchIn(q)) return "open:notifications"
            if (Regex("""\b(mi cuenta|mi perfil|datos de mi cuenta)\b""").containsMatchIn(q)) return "open:account"
            if (Regex("""\b(ajustes|configuracion)\b""").containsMatchIn(q)) return "open:settings"
        }
        return null
    }

    private fun langLabel(tag: String) = AppLanguage.ALL.firstOrNull { it.tag == tag }?.label ?: tag

    /** Respuesta con el botón para confirmar el cambio. */
    fun respond(context: Context, spec: String): NexiHotelBrain.NexiResponse? {
        val parts = spec.split(":")
        fun button(label: String) = NexiInlineAction(
            label = label, type = NexiInlineActionType.GENERAL_APPLY_SETTING,
            style = NexiActionStyle.PRIMARY, concept = spec
        )
        return when (parts[0]) {
            "lang" -> {
                val tag = parts.getOrNull(1) ?: return null
                if (AppLanguage.current(context).tag == tag) {
                    NexiHotelBrain.NexiResponse(message = "La app ya está en **${langLabel(tag)}**.")
                } else NexiHotelBrain.NexiResponse(
                    message = "🌐 Pongo la app en **${langLabel(tag)}**. Se vuelve a abrir para aplicar el cambio." +
                        (if (tag != "es") " Yo, por ahora, te sigo respondiendo en español." else "") +
                        (if (tag == "en" && CurrencyManager.getCurrency(context).code != "USD") " La moneda pasa a dólares (US$); puedes cambiarla después." else ""),
                    inlineActions = listOf(button("🌐 Cambiar a ${langLabel(tag)}"))
                )
            }
            "cur" -> {
                val code = parts.getOrNull(1) ?: return null
                val target = CurrencyManager.findByCodeAndCountry(code, parts.getOrNull(2))
                val now = CurrencyManager.getCurrency(context)
                if (now.code == target.code && now.countryCode == target.countryCode) {
                    NexiHotelBrain.NexiResponse(message = "Ya estás usando **${target.displayName}**.")
                } else NexiHotelBrain.NexiResponse(
                    message = "💱 Cambio la moneda de **${now.code} (${now.symbol})** a **${target.code} (${target.symbol})** en toda la app. " +
                        "Ojo: solo cambia el símbolo, los montos que ya registraste no se convierten.",
                    inlineActions = listOf(button("${target.flagEmoji} Usar ${target.code} · ${target.symbol}"))
                )
            }
            "sound" -> {
                val on = parts.getOrNull(1) == "on"
                NexiSoundManager.setSoundEnabled(context, on)
                NexiHotelBrain.NexiResponse(message = if (on) "🔊 Listo, activé mis sonidos." else "🔇 Listo, quité mis sonidos.")
            }
            "open" -> {
                val target = when (parts.getOrNull(1)) {
                    "notifications" -> com.gomezmart.app.NotificationSettingsActivity::class.java to "los ajustes de notificaciones"
                    "account", "language", "currency" -> com.gomezmart.app.AccountSettingsActivity::class.java to "los ajustes de tu cuenta (idioma y moneda)"
                    else -> com.gomezmart.app.SettingsActivity::class.java to "los ajustes del negocio"
                }
                val extra = when (parts.getOrNull(1)) {
                    "language" -> " También puedes decirme, por ejemplo, \"pon la app en inglés\"."
                    "currency" -> " También puedes decirme, por ejemplo, \"cambia la moneda a soles\"."
                    else -> ""
                }
                NexiHotelBrain.NexiResponse(
                    message = "⚙️ Te abro ${target.second}.$extra",
                    navigationIntent = Intent(context, target.first)
                )
            }
            else -> null
        }
    }

    /** Aplica el cambio confirmado. Devuelve el intent que reinicia la app, si hace falta. */
    fun apply(context: Context, spec: String): Pair<String, Intent?> {
        val parts = spec.split(":")
        val restart = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return when (parts[0]) {
            "lang" -> {
                val option = AppLanguage.ALL.firstOrNull { it.tag == parts.getOrNull(1) } ?: return "No conozco ese idioma." to null
                AppLanguage.set(context, option)
                AppLanguage.applyDefaultCurrencyFor(context, option)
                CurrencyManager.healStoredSymbol(context)
                "🌐 Listo, la app queda en ${option.label}." to restart
            }
            "cur" -> {
                val config = CurrencyManager.findByCodeAndCountry(parts.getOrNull(1) ?: "PEN", parts.getOrNull(2))
                CurrencyManager.setCurrency(context, config)
                CurrencyManager.healStoredSymbol(context)
                "💱 Listo, ahora todo se muestra en ${config.code} (${config.symbol})." to restart
            }
            else -> "No pude aplicar ese cambio." to null
        }
    }
}
