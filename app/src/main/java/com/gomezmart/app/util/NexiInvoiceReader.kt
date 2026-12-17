package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.gomezmart.app.data.AppDatabase
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Foto de la factura o guía del proveedor → reposición de stock y gasto, listos para confirmar.
 * La IA solo LEE la foto; cada cambio pasa por su tarjeta de confirmación (con deshacer).
 */
object NexiInvoiceReader {

    private const val TAG = "NexiInvoiceReader"

    data class Line(val name: String, val quantity: Int, val unitCost: Double?)
    data class Invoice(val supplier: String, val total: Double?, val lines: List<Line>)

    /** Pura (probada en JVM): interpreta el JSON que devuelve la IA. */
    fun parse(raw: String): Invoice? = try {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) null else {
            val json = JSONObject(raw.substring(start, end + 1))
            val arr = json.optJSONArray("items")
            val lines = buildList {
                if (arr != null) for (i in 0 until minOf(arr.length(), 40)) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name", "").trim()
                    val qty = o.optDouble("quantity", 0.0).toInt()
                    if (name.isBlank() || name.equals("null", true) || qty <= 0) continue
                    val cost = o.optDouble("unitCost", Double.NaN).takeIf { !it.isNaN() && it > 0 }
                    add(Line(name, qty, cost))
                }
            }
            val total = json.optDouble("total", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            val supplier = json.optString("supplier", "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) } ?: "proveedor"
            if (lines.isEmpty() && total == null) null else Invoice(supplier, total, lines)
        }
    } catch (_: Exception) {
        null
    }

    suspend fun read(context: Context, bitmap: Bitmap): Invoice? = withContext(Dispatchers.IO) {
        val scaled = downscale(bitmap, 1400)
        val prompt = """
            Esta es la foto de una factura, boleta o guía de un PROVEEDOR (compra de mercadería para una tienda).
            Responde ÚNICAMENTE con un JSON válido, sin markdown:
            {"supplier":"nombre del proveedor","total":0.00,"items":[{"name":"producto","quantity":1,"unitCost":0.00}]}
            Reglas: "quantity" = unidades compradas (si dice cajas o paquetes con unidades, usa las unidades totales si se ven); "unitCost" = costo por unidad; "total" = total pagado. Si algo no se lee, usa null. No inventes productos.
        """.trimIndent()
        val remote = AppRemoteConfigGuard.getNexiGeminiModel(context)
        val models = buildList {
            if (remote.isNotBlank()) add(remote)
            listOf("gemini-2.5-flash", "gemini-2.0-flash").forEach { if (it !in this) add(it) }
        }
        var attempts = 0
        for (backend in listOf(GenerativeBackend.agentPlatform("global"), GenerativeBackend.googleAI())) {
            for (modelName in models) {
                if (attempts >= 2) return@withContext null
                try {
                    val model = Firebase.ai(backend = backend).generativeModel(
                        modelName = modelName,
                        generationConfig = generationConfig { maxOutputTokens = 1200 }
                    )
                    val response = withTimeoutOrNull(25_000L) {
                        model.generateContent(content { image(scaled); text(prompt) })
                    }
                    attempts++
                    val text = response?.text?.trim().orEmpty()
                    if (text.isBlank()) continue
                    return@withContext parse(text)
                } catch (e: Exception) {
                    Log.w(TAG, "Lectura de factura falló con $modelName: ${e.message}")
                }
            }
        }
        null
    }

    /** Convierte la factura leída en tarjetas: reponer cada producto que existe y anotar el gasto. */
    suspend fun toResponse(context: Context, invoice: Invoice): NexiHotelBrain.NexiResponse = withContext(Dispatchers.IO) {
        val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted }
        val forms = mutableListOf<NexiInlineAction>()
        val missing = mutableListOf<String>()
        val canCatalog = com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)
        invoice.lines.forEach { line ->
            val match = NexiNameMatcher.match(line.name, products) { it.nombre }.unique
            if (match != null && canCatalog) {
                forms += NexiInlineAction(
                    label = "📦 Reponer ${match.nombre.take(18)}",
                    type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT,
                    style = NexiActionStyle.PRIMARY,
                    entityId = match.id,
                    entityName = match.nombre,
                    quantity = line.quantity,
                    requiresInlineForm = true
                )
            } else {
                missing += "${line.quantity} × ${line.name}"
            }
        }
        val total = invoice.total ?: invoice.lines.sumOf { (it.unitCost ?: 0.0) * it.quantity }.takeIf { it > 0 }
        if (total != null && com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
            forms += NexiInlineAction(
                label = "💸 Anotar gasto",
                type = NexiInlineActionType.PRODUCTS_REGISTER_EXPENSE,
                style = NexiActionStyle.PRIMARY,
                concept = "Compra a ${invoice.supplier}".take(60),
                amount = total,
                requiresInlineForm = true
            )
        }
        val msg = buildString {
            append("🧾 Leí la factura de **${invoice.supplier}**")
            if (total != null) append(" por **${CurrencyManager.format(total, context)}**")
            append(". ")
            if (forms.isNotEmpty()) append("Preparé ${forms.size} paso(s) para que los confirmes uno por uno. ")
            if (missing.isNotEmpty()) {
                append("No encontré en tu inventario: ").append(missing.take(6).joinToString(", "))
                append(". Si quieres, dime \"registra ese producto\" y lo creo.")
            }
        }
        NexiHotelBrain.NexiResponse(
            message = msg,
            soundType = if (forms.isEmpty()) NexiHotelBrain.SoundType.POP else NexiHotelBrain.SoundType.SUCCESS,
            pendingInlineForm = forms.firstOrNull(),
            queuedInlineForms = forms.drop(1),
            usedAi = true
        )
    }

    private fun downscale(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val r = maxDim.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(src, (w * r).toInt().coerceAtLeast(1), (h * r).toInt().coerceAtLeast(1), true)
    }
}
