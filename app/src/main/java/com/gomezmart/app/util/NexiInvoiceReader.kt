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

/** Buscar con foto: la IA reconoce el producto y Nexi lo busca en el inventario o lo deja listo para registrarlo. */
object NexiProductPhoto {

    data class Guess(val name: String, val category: String?, val price: Double?)

    fun parse(raw: String): Guess? = try {
        val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) null else {
            val o = JSONObject(raw.substring(s, e + 1))
            val name = o.optString("name").trim()
            if (name.isBlank() || name.equals("null", true)) null
            else Guess(name.take(80), o.optString("category").trim().takeIf { it.isNotBlank() && !it.equals("null", true) },
                o.optDouble("price", Double.NaN).takeIf { !it.isNaN() && it > 0 })
        }
    } catch (_: Exception) { null }

    suspend fun identify(context: Context, bitmap: Bitmap): Guess? = withContext(Dispatchers.IO) {
        val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap,
            if (bitmap.width >= bitmap.height) 900 else (900f * bitmap.width / bitmap.height).toInt().coerceAtLeast(1),
            if (bitmap.height > bitmap.width) 900 else (900f * bitmap.height / bitmap.width).toInt().coerceAtLeast(1), true)
        val currency = CurrencyManager.format(0.0, context).replace(Regex("[0-9.,\\s]"), "").ifBlank { "S/" }
        val prompt = """
            Foto de un producto de una tienda. Responde SOLO un JSON válido, sin markdown:
            {"name":"marca + producto + tamaño (ej: Inca Kola 500 ml)","category":"categoría corta","price":0.00}
            "price" = precio de venta al público típico en $currency si lo sabes, si no null. Si no es un producto, name = null.
        """.trimIndent()
        val remote = AppRemoteConfigGuard.getNexiGeminiModel(context)
        for (modelName in listOf(remote, "gemini-2.5-flash").filter { it.isNotBlank() }.distinct()) {
            try {
                val text = withTimeoutOrNull(20_000L) {
                    Firebase.ai(backend = GenerativeBackend.agentPlatform("global"))
                        .generativeModel(modelName = modelName, generationConfig = generationConfig { maxOutputTokens = 200 })
                        .generateContent(content { image(scaled); text(prompt) }).text
                }
                parse(text.orEmpty())?.let { return@withContext it }
            } catch (e: Exception) {
                Log.w("NexiProductPhoto", "Falló con $modelName: ${e.message}")
            }
        }
        null
    }

    suspend fun toResponse(context: Context, guess: Guess): NexiHotelBrain.NexiResponse = withContext(Dispatchers.IO) {
        val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted }
        val match = NexiNameMatcher.match(guess.name, products) { it.nombre }
        val found = match.unique ?: match.best?.takeIf { NexiNameMatcher.score(guess.name, it.nombre) >= 60 }
        if (found != null) {
            NexiHotelBrain.NexiResponse(
                message = "📷 Es **${found.nombre}**: precio ${CurrencyManager.format(found.precioVenta, context)}, costo ${CurrencyManager.format(found.precioCosto, context)}, stock **${found.stock}**.",
                soundType = NexiHotelBrain.SoundType.SUCCESS,
                inlineActions = listOf(
                    NexiInlineAction(label = "🛒 Vender 1", type = NexiInlineActionType.PRODUCTS_QUICK_SALE, style = NexiActionStyle.SUCCESS,
                        entityId = found.id, entityName = found.nombre, quantity = 1, amount = found.precioVenta, requiresInlineForm = true),
                    NexiInlineAction(label = "📦 Reponer", type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT, style = NexiActionStyle.PRIMARY,
                        entityId = found.id, entityName = found.nombre, quantity = 1, requiresInlineForm = true)
                ),
                usedAi = true
            )
        } else {
            val canCatalog = com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)
            NexiHotelBrain.NexiResponse(
                message = "📷 Parece **${guess.name}** y no está en tu inventario." +
                    (guess.price?.let { " Suele venderse a unos ${CurrencyManager.format(it, context)}." } ?: "") +
                    if (canCatalog) " Te dejo el formulario listo para registrarlo." else "",
                soundType = NexiHotelBrain.SoundType.POP,
                pendingInlineForm = if (canCatalog) NexiInlineAction(
                    label = "🆕 Registrar ${guess.name.take(20)}",
                    type = NexiInlineActionType.PRODUCTS_CREATE_PRODUCT,
                    style = NexiActionStyle.PRIMARY,
                    entityName = guess.name,
                    amount = guess.price ?: 0.0,
                    concept = guess.category,
                    quantity = 0,
                    requiresInlineForm = true
                ) else null,
                usedAi = true
            )
        }
    }
}

/** Foto de una lista de productos (cuaderno, pizarra o lista impresa): Nexi deja cada registro listo. */
object NexiProductList {

    data class Item(val name: String, val price: Double?, val cost: Double?, val stock: Int?)

    fun parse(raw: String): List<Item> = try {
        val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) emptyList() else {
            val arr = JSONObject(raw.substring(s, e + 1)).optJSONArray("items")
            (0 until minOf(arr?.length() ?: 0, 40)).mapNotNull { i ->
                val o = arr?.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name").trim()
                if (name.isBlank() || name.equals("null", true)) null
                else Item(name.take(80),
                    o.optDouble("price", Double.NaN).takeIf { !it.isNaN() && it > 0 },
                    o.optDouble("cost", Double.NaN).takeIf { !it.isNaN() && it > 0 },
                    o.optDouble("stock", Double.NaN).takeIf { !it.isNaN() && it >= 0 }?.toInt())
            }
        }
    } catch (_: Exception) { emptyList() }

    suspend fun read(context: Context, bitmap: Bitmap): List<Item> = withContext(Dispatchers.IO) {
        val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap,
            if (bitmap.width >= bitmap.height) 1400 else (1400f * bitmap.width / bitmap.height).toInt().coerceAtLeast(1),
            if (bitmap.height > bitmap.width) 1400 else (1400f * bitmap.height / bitmap.width).toInt().coerceAtLeast(1), true)
        val prompt = """
            Foto de una LISTA de productos de una tienda (cuaderno, pizarra, hoja o lista impresa).
            Responde SOLO un JSON válido, sin markdown:
            {"items":[{"name":"producto","price":0.00,"cost":0.00,"stock":0}]}
            "price" = precio de venta, "cost" = costo, "stock" = cantidad. Si algo no aparece usa null. No inventes productos.
        """.trimIndent()
        val remote = AppRemoteConfigGuard.getNexiGeminiModel(context)
        for (modelName in listOf(remote, "gemini-2.5-flash").filter { it.isNotBlank() }.distinct()) {
            try {
                val text = withTimeoutOrNull(30_000L) {
                    Firebase.ai(backend = GenerativeBackend.agentPlatform("global"))
                        .generativeModel(modelName = modelName, generationConfig = generationConfig { maxOutputTokens = 2000 })
                        .generateContent(content { image(scaled); text(prompt) }).text
                }
                val items = parse(text.orEmpty())
                if (items.isNotEmpty()) return@withContext items
            } catch (e: Exception) {
                Log.w("NexiProductList", "Falló con $modelName: ${e.message}")
            }
        }
        emptyList()
    }

    suspend fun toResponse(context: Context, items: List<Item>): NexiHotelBrain.NexiResponse = withContext(Dispatchers.IO) {
        val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted }
        val existing = mutableListOf<String>()
        val forms = items.mapNotNull { item ->
            if (NexiNameMatcher.match(item.name, products) { it.nombre }.unique?.let { NexiNameMatcher.score(item.name, it.nombre) >= 80 } == true) {
                existing += item.name; null
            } else NexiInlineAction(
                label = "🆕 ${item.name.take(22)}",
                type = NexiInlineActionType.PRODUCTS_CREATE_PRODUCT,
                style = NexiActionStyle.PRIMARY,
                entityName = item.name,
                amount = item.price ?: 0.0,
                baseRate = item.cost ?: 0.0,
                quantity = item.stock ?: 0,
                requiresInlineForm = true
            )
        }
        val msg = buildString {
            append("📋 Leí **${items.size}** producto(s) de tu lista. ")
            if (forms.isNotEmpty()) append("Te dejo ${forms.size} registro(s) listos: revisa el precio de cada uno y confirma. ")
            if (existing.isNotEmpty()) append("Ya tenías: ").append(existing.take(6).joinToString(", ")).append(".")
        }
        NexiHotelBrain.NexiResponse(
            message = msg,
            soundType = if (forms.isEmpty()) NexiHotelBrain.SoundType.POP else NexiHotelBrain.SoundType.SUCCESS,
            pendingInlineForm = forms.firstOrNull(),
            queuedInlineForms = forms.drop(1),
            usedAi = true
        )
    }
}
