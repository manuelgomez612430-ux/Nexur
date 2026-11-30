package com.gomezmart.app.expenses

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.gomezmart.app.util.AppRemoteConfigGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Parser híbrido de gastos:
 *  1) Offline instantáneo (0 ms) para dictado por voz en español natural.
 *  2) Multimodal con Firebase AI / Gemini para escanear boletas, tickets y capturas de Yape/Plin.
 */
object ExpenseSmartParser {

    private const val TAG = "ExpenseSmartParser"

    private val numberRegex = Regex("""(?<!\d)(\d{1,6}(?:[.,]\d{1,2})?)(?!\d)""")

    /**
     * Extrae monto, categoría, concepto, cuenta sugerida, alcance (Personal/Negocio) y fecha
     * desde una frase hablada o escrita sin requerir internet.
     *
     * Ejemplos:
     *  - "35 soles pollo a la brasa con yape personal"
     *  - "Pagué 180 de luz del local ayer"
     *  - "Gasolina moto 45 efectivo"
     */
    fun parseVoiceTextOffline(
        rawText: String,
        availableCategories: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): ParsedExpenseDraft {
        val text = rawText.trim()
        if (text.isEmpty()) return ParsedExpenseDraft()

        val lower = text.lowercase(Locale.ROOT)

        // 1) Monto
        val amountMatch = numberRegex.find(lower)
        val amount = amountMatch?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()

        // 2) Alcance (Personal vs Negocio)
        val isPersonal: Boolean? = when {
            lower.containsAny("personal", "mío", "mio", "casa", "familia", "almuerzo", "cena", "pollo a la brasa", "desayuno", "café", "cafe", "farmacia", "cine") -> true
            lower.containsAny("negocio", "local", "tienda", "hotel", "empresa", "mercader", "cobrador", "cliente", "habitación", "habitacion") -> false
            else -> null
        }

        // 3) Fecha relativa (hoy / ayer / anteayer)
        val timestamp: Long? = when {
            lower.contains("anteayer") -> shiftDays(nowMs, -2)
            lower.contains("ayer") -> shiftDays(nowMs, -1)
            lower.contains("hoy") -> nowMs
            else -> null
        }

        // 4) Pista de cuenta (Yape, Plin, BCP, BBVA, Interbank, Scotiabank, Efectivo)
        val accountHint: String? = when {
            lower.contains("yape") -> "Yape"
            lower.contains("plin") -> "Plin"
            lower.contains("bcp") -> "BCP"
            lower.contains("bbva") -> "BBVA"
            lower.contains("interbank") -> "Interbank"
            lower.contains("scotia") -> "Scotiabank"
            lower.contains("efectivo") || lower.contains("caja") -> "Efectivo"
            else -> null
        }

        // 5) Categoría (primero coincidencia directa con categorías disponibles, luego inferencia semántica)
        val directCat = availableCategories.firstOrNull { cat ->
            cat.length >= 3 && lower.contains(cat.lowercase(Locale.ROOT))
        }
        val category = directCat ?: inferCategoryName(lower)

        // 6) Concepto limpio (remueve verbos de relleno, monedas y etiquetas detectadas)
        var concept = text
        if (amountMatch != null) {
            concept = concept.replaceFirst(amountMatch.value, " ")
        }
        val noisePatterns = listOf(
            Regex("""\b(gast[eé]|pagu[eé]|compr[eé]|anota|registra|un gasto|gasto|soles?|s/|dólares?|dolares?|pesos?|en|de|por|con|del|la|el|ayer|anteayer|hoy|personal|negocio)\b""", RegexOption.IGNORE_CASE),
            Regex("""\b(yape|plin|bcp|bbva|interbank|scotiabank|efectivo)\b""", RegexOption.IGNORE_CASE)
        )
        noisePatterns.forEach { concept = concept.replace(it, " ") }
        concept = concept.replace(Regex("""\s+"""), " ").trim(' ', ',', '.', '-', ':')
        if (concept.isNotEmpty()) {
            concept = concept.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
        } else {
            concept = category
        }

        val confidence = buildList {
            if (amount != null && amount > 0) add(0.5f)
            if (category != "Otros") add(0.3f)
            if (concept.isNotBlank()) add(0.2f)
        }.sum()

        return ParsedExpenseDraft(
            amount = amount,
            category = category,
            concept = concept,
            isPersonal = isPersonal,
            accountHint = accountHint,
            timestamp = timestamp,
            confidence = confidence,
            sourceLabel = "Voz"
        )
    }

    /**
     * Analiza una foto de boleta, ticket o captura de Yape/Plin con Gemini Multimodal
     * para prellenar el registro de gasto.
     */
    suspend fun parseReceiptImageWithGemini(
        context: Context,
        bitmap: Bitmap,
        availableCategories: List<String>
    ): ParsedExpenseDraft? = withContext(Dispatchers.IO) {
        val scaled = downscaleBitmap(bitmap, maxDim = 1024)
        val catsText = availableCategories.distinct().take(24).joinToString(", ")
        val prompt = """
            Analiza esta imagen de boleta, ticket, factura o captura de transferencia (Yape, Plin, banco).
            Extrae los datos del gasto y responde ÚNICAMENTE con un objeto JSON válido (sin markdown ni texto adicional):
            {
              "amount": 0.00,
              "category": "Una de: $catsText (o la más adecuada en español)",
              "concept": "Nombre corto del comercio o descripción (máx 45 caracteres)",
              "accountHint": "Yape | Plin | BCP | BBVA | Interbank | Efectivo | ''",
              "isPersonal": false
            }
            Reglas:
            - "amount" debe ser el TOTAL final pagado como número decimal.
            - Si no se distingue un campo, usa null o "".
        """.trimIndent()

        val genConfig = generationConfig {
            maxOutputTokens = 260
        }

        val remoteModel = AppRemoteConfigGuard.getNexiGeminiModel(context)
        val models = buildList {
            if (remoteModel.isNotBlank()) add(remoteModel)
            listOf("gemini-2.5-flash", "gemini-3.5-flash-lite", "gemini-2.0-flash").forEach {
                if (it !in this) add(it)
            }
        }
        val backends = listOf(
            GenerativeBackend.agentPlatform("global"),
            GenerativeBackend.googleAI()
        )

        // Costos: cada intento envía la imagen completa y se cobra aunque no sirva. Antes se repetía con
        // hasta 6 combinaciones si la foto no tenía un monto legible; ahora, si el modelo respondió bien
        // pero no encontró monto, se acepta esa respuesta, y hay un máximo de 2 intentos cobrables.
        var billedAttempts = 0
        for (backend in backends) {
            for (modelName in models) {
                if (billedAttempts >= 2) return@withContext null
                try {
                    val model = Firebase.ai(backend = backend).generativeModel(
                        modelName = modelName,
                        generationConfig = genConfig
                    )
                    val input = content {
                        image(scaled)
                        text(prompt)
                    }
                    val response = withTimeoutOrNull(18_000L) { model.generateContent(input) }
                    val rawText = response?.text?.trim().orEmpty()
                    if (rawText.isBlank()) {
                        billedAttempts++
                        continue
                    }

                    val parsed = parseJsonDraft(rawText, source = "Escáner IA")
                    if (parsed != null && (parsed.amount ?: 0.0) > 0.0) {
                        return@withContext parsed
                    }
                    // Respuesta válida sin monto: la foto no tiene un total legible; otro modelo no lo arreglará.
                    if (parsed != null) return@withContext null
                    billedAttempts++
                } catch (e: Exception) {
                    Log.w(TAG, "Escáner IA falló con $modelName: ${e.message}")
                    val msg = e.message.orEmpty()
                    if (msg.contains("ServiceDisabled", ignoreCase = true) ||
                        msg.contains("credits are depleted", ignoreCase = true)
                    ) {
                        break
                    }
                }
            }
        }
        null
    }

    private fun parseJsonDraft(raw: String, source: String): ParsedExpenseDraft? {
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val json = JSONObject(raw.substring(start, end + 1))
            val amount = json.optDouble("amount", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
            val category = json.optString("category", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
            val concept = json.optString("concept", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
            val accountHint = json.optString("accountHint", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
            val isPersonal = if (json.has("isPersonal") && !json.isNull("isPersonal")) json.optBoolean("isPersonal") else null
            ParsedExpenseDraft(
                amount = amount,
                category = category,
                concept = concept,
                accountHint = accountHint,
                isPersonal = isPersonal,
                confidence = if (amount != null) 0.9f else 0.4f,
                sourceLabel = source
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun inferCategoryName(lower: String): String {
        val (key, _) = ExpenseCategoryCatalog.inferKeyAndColor(lower)
        return when (key) {
            "food" -> "Comida"
            "merchandise" -> "Mercadería"
            "rent" -> "Alquiler"
            "utilities" -> "Servicios"
            "fuel" -> "Combustible"
            "transport" -> "Transporte"
            "salary" -> "Personal"
            "maintenance" -> "Mantenimiento"
            "cleaning" -> "Limpieza"
            "marketing" -> "Publicidad"
            "phone" -> "Telefonía"
            "health" -> "Salud"
            "shopping" -> "Compras"
            "entertainment" -> "Ocio"
            "education" -> "Educación"
            "receipt" -> "Impuestos"
            else -> "Otros"
        }
    }

    private fun downscaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        return Bitmap.createScaledBitmap(src, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
    }

    private fun shiftDays(baseMs: Long, deltaDays: Int): Long {
        return Calendar.getInstance().apply {
            timeInMillis = baseMs
            add(Calendar.DAY_OF_YEAR, deltaDays)
        }.timeInMillis
    }

    private fun String.containsAny(vararg keywords: String): Boolean = keywords.any { this.contains(it) }
}
