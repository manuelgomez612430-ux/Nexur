package com.gomezmart.app.util

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.util.Locale

/**
 * Tasas de cambio (base USD) para mostrar, en el Mercado Global, cuánto sería un precio en la
 * moneda del usuario. Las guarda una vez al día la función `refreshExchangeRates` en
 * `app_config/exchange_rates` (fuente: ExchangeRate-API). Aquí se leen como mucho cada 12 h y se
 * guardan en el teléfono, así que abrir el Mercado no cuesta lecturas extra.
 *
 * Reglas de precios del Mercado:
 * - Local y Nacional: solo el precio en su moneda original.
 * - Global: precio original y, debajo y en letra pequeña, "≈ monto" en la moneda del usuario.
 */
object ExchangeRates {

    private const val PREFS = "ExchangeRatesCache"
    private const val KEY_JSON = "rates_json"
    private const val KEY_FETCHED_AT = "fetched_at"
    private const val REFRESH_MS = 12L * 60 * 60 * 1000

    /** Crédito que pide ExchangeRate-API donde se muestran conversiones. */
    const val ATTRIBUTION = "Tasas por ExchangeRate-API"

    @Volatile
    private var rates: Map<String, Double> = emptyMap()

    @Volatile
    private var fetchedAt: Long = 0L

    fun hasRates(): Boolean = rates.isNotEmpty()

    /** Carga desde el teléfono y, si son viejas, desde Firestore. Nunca lanza excepciones. */
    suspend fun ensureLoaded(context: Context) {
        if (rates.isEmpty()) loadFromPrefs(context)
        if (rates.isNotEmpty() && System.currentTimeMillis() - fetchedAt < REFRESH_MS) return
        try {
            val snap = FirebaseFirestore.getInstance()
                .collection("app_config").document("exchange_rates")
                .get().await()
            val raw = snap.get("rates") as? Map<*, *> ?: return
            val parsed = parseRates(raw)
            if (parsed.isEmpty()) return
            rates = parsed
            fetchedAt = System.currentTimeMillis()
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_JSON, JSONObject(parsed as Map<*, *>).toString())
                .putLong(KEY_FETCHED_AT, fetchedAt)
                .apply()
        } catch (e: Exception) {
            android.util.Log.w("ExchangeRates", "No se pudieron leer las tasas: ${e.message}")
        }
    }

    private fun loadFromPrefs(context: Context) {
        try {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_JSON, null) ?: return
            val obj = JSONObject(json)
            val map = HashMap<String, Double>()
            obj.keys().forEach { k -> map[k] = obj.optDouble(k) }
            rates = parseRates(map)
            fetchedAt = prefs.getLong(KEY_FETCHED_AT, 0L)
        } catch (_: Exception) {
        }
    }

    internal fun parseRates(raw: Map<*, *>): Map<String, Double> {
        val out = HashMap<String, Double>()
        for ((k, v) in raw) {
            val code = (k as? String)?.trim()?.uppercase(Locale.ROOT) ?: continue
            if (!code.matches(Regex("^[A-Z]{3}$"))) continue
            val n = (v as? Number)?.toDouble() ?: continue
            if (!n.isFinite() || n <= 0.0) continue
            out[code] = n
        }
        return if (out["USD"] == 1.0) out else emptyMap()
    }

    /** Convierte usando tasas base USD. null si falta alguna tasa. */
    fun convert(amount: Double, from: String, to: String, table: Map<String, Double> = rates): Double? {
        val f = from.trim().uppercase(Locale.ROOT)
        val t = to.trim().uppercase(Locale.ROOT)
        if (f == t) return amount
        val rf = table[f] ?: return null
        val rt = table[t] ?: return null
        return amount / rf * rt
    }

    /**
     * Texto del precio de un anuncio del Mercado.
     * @param listingCurrency moneda en la que se publicó el anuncio.
     * @param global true en el modo Global: se agrega la conversión a la moneda del usuario.
     * @param suffix texto tras el precio original, como " / noche".
     */
    fun listingPriceText(
        context: Context,
        amount: Double,
        listingCurrency: String?,
        global: Boolean,
        suffix: String = ""
    ): CharSequence {
        val listingCode = listingCurrency?.trim()?.uppercase(Locale.ROOT).orEmpty()
            .ifEmpty { CurrencyManager.getCurrency(context).code }
        val viewer = CurrencyManager.getCurrency(context)
        val sameCurrency = listingCode == viewer.code
        val symbol = if (global && !sameCurrency) {
            CurrencyManager.intlSymbolFor(listingCode)
        } else {
            CurrencyManager.symbolFor(listingCode)
        }
        val main = "${CurrencyManager.format(amount, symbol)}$suffix"
        if (!global || sameCurrency || amount <= 0.0) return main

        val converted = convert(amount, listingCode, viewer.code) ?: return main
        val sb = SpannableStringBuilder(main)
        val start = sb.length
        // Es una referencia: sin céntimos en montos grandes para que se lea rápido.
        val approx = if (converted >= 100.0) kotlin.math.round(converted) else converted
        sb.append("\n≈ ").append(viewer.intlSymbol).append(" ").append(CurrencyManager.formatNumberGrouped(approx))
        sb.setSpan(RelativeSizeSpan(0.72f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(0xFF64748B.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }
}
