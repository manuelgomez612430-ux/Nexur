package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.telephony.TelephonyManager
import androidx.appcompat.app.AlertDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Gestor oficial de monedas e internacionalización para GoMezMart.
 * Maneja las monedas oficiales soportadas:
 * - Sol peruano (PEN / S/) - Perú 🇵🇪
 * - Peso mexicano (MXN / $) - México 🇲🇽
 * - Euro (EUR / €) - Italia / Europa 🇮🇹
 */
object CurrencyManager {

    data class CurrencyConfig(
        val code: String,
        val symbol: String,
        val countryCode: String,
        val countryName: String,
        val flagEmoji: String,
        val displayName: String,
        val phoneDialCode: String = "51",
        /** Símbolo sin ambigüedad para el Mercado Global (ej. "MX$" en vez de "$"). */
        val intlSymbol: String = symbol
    )

    val CURRENCY_PEN = CurrencyConfig("PEN", "S/", "PE", "Perú", "🇵🇪", "Perú • Sol (S/)", "51")
    val CURRENCY_MXN = CurrencyConfig("MXN", "$", "MX", "México", "🇲🇽", "México • Peso ($)", "52", "MX$")
    val CURRENCY_EUR = CurrencyConfig("EUR", "€", "IT", "Italia", "🇮🇹", "Italia • Euro (€)", "39")

    /**
     * País + moneda. Varias entradas pueden compartir moneda (Ecuador y EE. UU. usan USD),
     * por eso la búsqueda guardada usa también el código de país.
     */
    val ALL_CURRENCIES = listOf(
        CURRENCY_PEN,
        CURRENCY_MXN,
        CURRENCY_EUR,
        CurrencyConfig("EUR", "€", "ES", "España", "🇪🇸", "España • Euro (€)", "34"),
        CurrencyConfig("USD", "$", "US", "Estados Unidos", "🇺🇸", tr(com.gomezmart.app.R.string.c_estados_unidos_dolar_us), "1", "US$"),
        CurrencyConfig("COP", "$", "CO", "Colombia", "🇨🇴", "Colombia • Peso (COL$)", "57", "COL$"),
        CurrencyConfig("CLP", "$", "CL", "Chile", "🇨🇱", "Chile • Peso (CLP$)", "56", "CLP$"),
        CurrencyConfig("ARS", "$", "AR", "Argentina", "🇦🇷", "Argentina • Peso (AR$)", "54", "AR$"),
        CurrencyConfig("BOB", "Bs", "BO", "Bolivia", "🇧🇴", "Bolivia • Boliviano (Bs)", "591"),
        CurrencyConfig("USD", "$", "EC", "Ecuador", "🇪🇨", "Ecuador • Dólar (US$)", "593", "US$"),
        CurrencyConfig("BRL", "R$", "BR", "Brasil", "🇧🇷", "Brasil • Real (R$)", "55"),
        CurrencyConfig("PYG", "₲", "PY", "Paraguay", "🇵🇾", "Paraguay • Guaraní (₲)", "595"),
        CurrencyConfig("UYU", "$", "UY", "Uruguay", "🇺🇾", "Uruguay • Peso (\$U)", "598", "\$U"),
        CurrencyConfig("VES", "Bs.", "VE", "Venezuela", "🇻🇪", "Venezuela • Bolívar (Bs.)", "58"),
        CurrencyConfig("GTQ", "Q", "GT", "Guatemala", "🇬🇹", "Guatemala • Quetzal (Q)", "502"),
        CurrencyConfig("HNL", "L", "HN", "Honduras", "🇭🇳", "Honduras • Lempira (L)", "504"),
        CurrencyConfig("USD", "$", "SV", "El Salvador", "🇸🇻", tr(com.gomezmart.app.R.string.c_el_salvador_dolar_us), "503", "US$"),
        CurrencyConfig("NIO", "C$", "NI", "Nicaragua", "🇳🇮", "Nicaragua • Córdoba (C$)", "505"),
        CurrencyConfig("CRC", "₡", "CR", "Costa Rica", "🇨🇷", tr(com.gomezmart.app.R.string.c_costa_rica_colon), "506"),
        CurrencyConfig("USD", "$", "PA", "Panamá", "🇵🇦", "Panamá • Dólar (US$)", "507", "US$"),
        CurrencyConfig("DOP", "RD$", "DO", tr(com.gomezmart.app.R.string.c_republica_dominicana), "🇩🇴", "Rep. Dominicana • Peso (RD$)", "1"),
    )

    private const val PREFS_APP = "AppPrefs"
    private const val PREFS_BUSINESS = "BusinessPrefs"
    private const val PREFS_BUYER = "BuyerPrefs"

    private const val KEY_CURRENCY_CODE = "currency_code"
    private const val KEY_CURRENCY_SYMBOL = "currency_symbol"
    private const val KEY_COUNTRY_NAME = "country_name"
    private const val KEY_COUNTRY_CODE = "country_code"

    /**
     * Obtiene la configuración de moneda activa para el contexto actual.
     */
    fun getCurrency(context: Context): CurrencyConfig {
        val bizPrefs = context.getSharedPreferences(PREFS_BUSINESS, Context.MODE_PRIVATE)
        val appPrefs = context.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)

        val savedCode = bizPrefs.getString(KEY_CURRENCY_CODE, null)
            ?: appPrefs.getString(KEY_CURRENCY_CODE, null)

        if (!savedCode.isNullOrBlank()) {
            val savedCountry = appPrefs.getString(KEY_COUNTRY_CODE, null)
            return findByCodeAndCountry(savedCode, savedCountry)
        }

        val savedSymbol = bizPrefs.getString(KEY_CURRENCY_SYMBOL, null)
            ?: appPrefs.getString(KEY_CURRENCY_SYMBOL, null)

        if (!savedSymbol.isNullOrBlank()) {
            return findBySymbol(savedSymbol)
        }

        // Sin moneda guardada: la del país ya registrado del negocio/usuario, antes que la red celular
        // (así una cuenta antigua de Perú no pasa a ver dólares por un SIM o emulador de otro país).
        val savedCountry = (bizPrefs.getString("business_country_code", null)
            ?: appPrefs.getString(KEY_COUNTRY_CODE, null))?.trim()?.uppercase(Locale.ROOT)
        if (!savedCountry.isNullOrBlank()) {
            ALL_CURRENCIES.firstOrNull { it.countryCode == savedCountry }?.let { return it }
        }

        // Si no está guardado, detectar automáticamente
        return detectDefaultCurrency(context)
    }

    /**
     * Símbolo actual (ej. "$", "€", "S/")
     */
    /** Último símbolo leído, para textos armados sin Context (por ejemplo, el motor de métricas). */
    @Volatile var lastSymbol: String = "S/"

    /**
     * Algunas pantallas antiguas guardaban solo el símbolo ("S/") sin tocar el código de moneda, y
     * quedaban soles en unas partes y dólares en otras. Al abrir la app se alinea todo con el código.
     */
    fun healStoredSymbol(context: Context) {
        try {
            val config = getCurrency(context)
            lastSymbol = config.symbol
            val biz = context.getSharedPreferences(PREFS_BUSINESS, Context.MODE_PRIVATE)
            val app = context.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
            val bType = biz.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
            if (biz.getString(KEY_CURRENCY_SYMBOL, null) != config.symbol || biz.getString("${bType}_currency", null) != config.symbol) {
                biz.edit().putString(KEY_CURRENCY_SYMBOL, config.symbol).putString("${bType}_currency", config.symbol).putString("currency", config.symbol).apply()
            }
            if (app.getString(KEY_CURRENCY_SYMBOL, null) != config.symbol) app.edit().putString(KEY_CURRENCY_SYMBOL, config.symbol).apply()
        } catch (_: Exception) {}
    }

    fun getSymbol(context: Context): String {
        return getCurrency(context).symbol.also { lastSymbol = it }
    }

    /**
     * Prefijo con espacio para TextInputLayouts (ej. "$ ", "€ ", "S/ ")
     */
    fun getPrefix(context: Context): String {
        val s = getSymbol(context)
        return if (s.endsWith(" ")) s else "$s "
    }

    /**
     * Formatea un monto numérico sin agregar ".00" innecesarios cuando el valor redondeado es entero.
     * Ejemplos: 60.0 -> "60", 173.0 -> "173", 10.5 -> "10.50", 10.25 -> "10.25", -0.0 -> "0".
     */
    fun formatNumber(amount: Double): String {
        if (!amount.isFinite()) return "0"
        val roundedCents = kotlin.math.round(amount * 100.0).toLong()
        if (roundedCents == 0L) return "0"
        val absCents = kotlin.math.abs(roundedCents)
        val sign = if (roundedCents < 0L) "-" else ""
        return if (absCents % 100L == 0L) {
            "$sign${absCents / 100L}"
        } else {
            val whole = absCents / 100L
            val cents = absCents % 100L
            "$sign$whole.${cents.toString().padStart(2, '0')}"
        }
    }

    /**
     * Formatea un monto numérico con separadores de miles y sin ".00" innecesarios cuando es entero.
     * Ejemplos: 1381.0 -> "1,381", 1381.5 -> "1,381.50".
     */
    fun formatNumberGrouped(amount: Double): String {
        if (!amount.isFinite()) return "0"
        val roundedCents = kotlin.math.round(amount * 100.0).toLong()
        if (roundedCents == 0L) return "0"
        val absCents = kotlin.math.abs(roundedCents)
        val sign = if (roundedCents < 0L) "-" else ""
        val whole = absCents / 100L
        val cents = absCents % 100L
        val groupedWhole = java.text.DecimalFormat(
            "#,##0",
            java.text.DecimalFormatSymbols(Locale.US)
        ).format(whole)
        return if (cents == 0L) {
            "$sign$groupedWhole"
        } else {
            "$sign$groupedWhole.${cents.toString().padStart(2, '0')}"
        }
    }

    /**
     * Formatea un monto numérico con la moneda activa.
     * Ejemplo: "$ 125.50", "€ 45", "S/ 80"
     */
    fun format(amount: Double, context: Context): String {
        val symbol = getSymbol(context)
        return format(amount, symbol)
    }

    /**
     * Formatea un monto numérico con un símbolo específico, con coma de miles y decimales
     * solo cuando el monto los tiene. Ejemplos: "S/ 40", "S/ 1,500", "S/ 1,999.99".
     * Para rellenar campos de texto editables usar [formatNumber] (sin comas).
     */
    fun format(amount: Double, symbol: String): String {
        val cleanSymbol = symbol.trim()
        return "$cleanSymbol ${formatNumberGrouped(amount)}"
    }

    /**
     * Obtiene el código de marcación telefónica internacional activo (ej. "51", "52", "39").
     */
    fun getPhoneDialCode(context: Context): String {
        return getCurrency(context).phoneDialCode
    }

    /**
     * Limpia y formatea un número de teléfono para enlaces de WhatsApp de forma internacional.
     * Si el número ya contiene código de país internacional (+ o código conocido), se preserva.
     * Si es un número local, se le antepone el prefijo del país activo (52 para México, 39 para Italia, 51 para Perú).
     */
    fun formatWhatsAppNumber(phone: String?, context: Context): String {
        if (phone.isNullOrBlank()) return ""
        val clean = phone.replace(Regex("[^0-9+]"), "")
        if (clean.isBlank()) return ""

        val dialCode = getPhoneDialCode(context)

        // Si empieza con '+', remover el signo '+'
        if (clean.startsWith("+")) {
            return clean.substring(1)
        }

        // Si ya empieza con el código de marcación de los países soportados o códigos internacionales comunes
        if (clean.startsWith("51") && clean.length >= 11) return clean // Perú (51 + 9 dígitos)
        if (clean.startsWith("52") && clean.length >= 12) return clean // México (52 + 10 dígitos)
        if (clean.startsWith("39") && clean.length >= 11) return clean // Italia (39 + 9-10 dígitos)
        if (clean.startsWith("1") && clean.length == 11) return clean  // USA / Canadá

        // Si es un número local (ej. 9 dígitos en Perú, 10 en México, etc.)
        return "$dialCode$clean"
    }

    /**
     * Limpia cadenas de texto de precio y extrae el valor Double numérico.
     * Soporta prefijos de Soles ("S/"), Pesos ("$"), Euros ("€") y texto como "la noche".
     */
    fun parseAmount(text: String?): Double {
        if (text.isNullOrBlank()) return 0.0
        val cleaned = text
            .replace("S/", "", ignoreCase = true)
            .replace("$", "")
            .replace("€", "")
            .replace("EUR", "", ignoreCase = true)
            .replace("MXN", "", ignoreCase = true)
            .replace("PEN", "", ignoreCase = true)
            .replace("la noche", "", ignoreCase = true)
            .replace("por noche", "", ignoreCase = true)
            .replace(",", "")
            .replace(Regex("\\s+"), "")
        return cleaned.toDoubleOrNull() ?: 0.0
    }

    /**
     * Guarda la moneda seleccionada en todos los almacenes locales y la sincroniza en Firestore.
     */
    fun setCurrency(context: Context, config: CurrencyConfig, syncToCloud: Boolean = true) {
        val bizPrefs = context.getSharedPreferences(PREFS_BUSINESS, Context.MODE_PRIVATE)
        val appPrefs = context.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
        val buyerPrefs = context.getSharedPreferences(PREFS_BUYER, Context.MODE_PRIVATE)

        val bType = bizPrefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"

        bizPrefs.edit()
            .putString(KEY_CURRENCY_CODE, config.code)
            .putString(KEY_CURRENCY_SYMBOL, config.symbol)
            .putString("${bType}_currency", config.symbol)
            .putString("business_country", config.countryName)
            .apply()

        appPrefs.edit()
            .putString(KEY_CURRENCY_CODE, config.code)
            .putString(KEY_CURRENCY_SYMBOL, config.symbol)
            .putString(KEY_COUNTRY_NAME, config.countryName)
            .putString(KEY_COUNTRY_CODE, config.countryCode)
            .apply()

        buyerPrefs.edit()
            .putString("buyer_country", config.countryName)
            .apply()

        if (syncToCloud) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid
            if (!uid.isNullOrBlank()) {
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val db = FirebaseFirestore.getInstance()
                        UserProfileSyncHelper.updatePartialProfileSafely(
                            db = db,
                            uid = uid,
                            extraFields = mapOf(
                                "country" to config.countryName,
                                "country_code" to config.countryCode,
                                "currency_code" to config.code,
                                "currency_symbol" to config.symbol
                            ),
                            deduplicate = true,
                            awaitCompletion = false
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        }
    }

    /**
     * Muestra un diálogo amigable para cambiar de país y moneda.
     */
    fun showCurrencyChooserDialog(
        activity: Activity,
        onCurrencySelected: ((CurrencyConfig) -> Unit)? = null
    ) {
        val options = ALL_CURRENCIES
        val labels = options.map { "${it.flagEmoji}  ${it.displayName}" }.toTypedArray()
        val current = getCurrency(activity)
        val currentIndex = indexOf(current)

        AlertDialog.Builder(activity)
            .setTitle(tr(com.gomezmart.app.R.string.c_selecciona_tu_pais_y_moneda))
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val chosen = options[which]
                setCurrency(activity, chosen, syncToCloud = true)
                onCurrencySelected?.invoke(chosen)
                dialog.dismiss()
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    /**
     * Detecta la moneda inicial recomendada según red celular o Locale del dispositivo.
     */
    fun detectDefaultCurrency(context: Context): CurrencyConfig {
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val netIso = tm?.networkCountryIso?.uppercase(Locale.ROOT)
            val simIso = tm?.simCountryIso?.uppercase(Locale.ROOT)
            val localeIso = Locale.getDefault().country.uppercase(Locale.ROOT)

            val iso = when {
                !netIso.isNullOrBlank() -> netIso
                !simIso.isNullOrBlank() -> simIso
                !localeIso.isNullOrBlank() -> localeIso
                else -> "PE"
            }

            return ALL_CURRENCIES.firstOrNull { it.countryCode == iso } ?: CURRENCY_PEN
        } catch (_: Exception) {
            return CURRENCY_PEN
        }
    }

    /** Moneda guardada respetando el país (USD de Ecuador ≠ USD de EE. UU.). */
    fun findByCodeAndCountry(code: String, countryCode: String?): CurrencyConfig {
        val cc = countryCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (cc.isNotEmpty()) {
            ALL_CURRENCIES.firstOrNull { it.code.equals(code, ignoreCase = true) && it.countryCode == cc }
                ?.let { return it }
        }
        return findByCode(code)
    }

    /** Posición de [current] en [ALL_CURRENCIES] para marcarla en los selectores. */
    fun indexOf(current: CurrencyConfig): Int {
        val exact = ALL_CURRENCIES.indexOfFirst { it.code == current.code && it.countryCode == current.countryCode }
        if (exact >= 0) return exact
        return ALL_CURRENCIES.indexOfFirst { it.code == current.code }.coerceAtLeast(0)
    }

    /** Símbolo para mostrar un precio en su moneda original (ej. "MX$" en el Mercado Global). */
    fun intlSymbolFor(code: String?): String {
        val c = code?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (c.isEmpty()) return CURRENCY_PEN.intlSymbol
        return ALL_CURRENCIES.firstOrNull { it.code == c }?.intlSymbol ?: c
    }

    /** Símbolo local de una moneda (ej. "$" para MXN); si no la conocemos, su código. */
    fun symbolFor(code: String?): String {
        val c = code?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (c.isEmpty()) return CURRENCY_PEN.symbol
        return ALL_CURRENCIES.firstOrNull { it.code == c }?.symbol ?: c
    }

    fun findByCode(code: String): CurrencyConfig {
        return ALL_CURRENCIES.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: CURRENCY_PEN
    }

    fun getByCode(code: String): CurrencyConfig = findByCode(code)
    fun getCurrencyByCode(code: String): CurrencyConfig = findByCode(code)

    fun findBySymbol(symbol: String): CurrencyConfig {
        val clean = symbol.trim()
        return ALL_CURRENCIES.firstOrNull { it.symbol == clean } ?: CURRENCY_PEN
    }

    fun findByCountry(country: String): CurrencyConfig {
        val clean = country.trim().lowercase(Locale.ROOT)
        return when {
            clean.contains("méxico") || clean.contains("mexico") -> CURRENCY_MXN
            clean.contains("italia") || clean.contains("italy") -> CURRENCY_EUR
            else -> ALL_CURRENCIES.firstOrNull { clean.isNotEmpty() && it.countryName.lowercase(Locale.ROOT) == clean }
                ?: CURRENCY_PEN
        }
    }
}
