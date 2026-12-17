package com.gomezmart.app.util

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Memoria de Nexi, guardada solo en el teléfono y separada por negocio. Tiene tres partes,
 * pensadas para gastar pocos tokens:
 *  1. Conversación reciente: los últimos turnos (pregunta, respuesta y lo que la app hizo de verdad).
 *     Sobrevive al cerrar la app; se olvida sola tras [TURN_TTL_MS] sin usar, para no mezclar temas viejos.
 *  2. Notas: datos que el usuario pidió recordar ("mi proveedor de gaseosas es Backus"). Máximo [MAX_NOTES].
 *  3. Trabajo pendiente: tarjetas de confirmación que quedaron abiertas al cerrar Nexi, para retomarlas.
 */
object NexiMemory {

    private const val PREFS = "NexiMemory"
    const val MAX_TURNS = 16
    const val MAX_NOTES = 20
    const val TURN_TTL_MS = 12L * 60 * 60 * 1000
    const val PENDING_TTL_MS = 6L * 60 * 60 * 1000
    private const val MAX_TURN_CHARS = 400
    private const val MAX_NOTE_CHARS = 160

    /** role: "user" | "model" | "app" (lo que realmente pasó en la app). */
    data class Turn(val role: String, val text: String, val ts: Long = System.currentTimeMillis())

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ CONVERSACIÓN

    /** Pura: deja solo los turnos vigentes y los últimos [MAX_TURNS]. */
    fun trimTurns(turns: List<Turn>, now: Long = System.currentTimeMillis()): List<Turn> {
        val last = turns.maxOfOrNull { it.ts } ?: return emptyList()
        // Si la última actividad es vieja, se empieza de cero (otro día, otro tema).
        if (now - last > TURN_TTL_MS) return emptyList()
        return turns.takeLast(MAX_TURNS)
    }

    @Synchronized
    fun turns(context: Context, businessType: String): List<Turn> {
        val raw = prefs(context).getString("turns_$businessType", null) ?: return emptyList()
        val list = try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Turn(o.optString("r"), o.optString("t"), o.optLong("ts"))
            }
        } catch (_: Exception) { emptyList() }
        return trimTurns(list)
    }

    @Synchronized
    fun addTurn(context: Context, businessType: String, role: String, text: String) {
        val clean = text.replace("**", "").trim().take(MAX_TURN_CHARS)
        if (clean.isBlank()) return
        val list = trimTurns(turns(context, businessType) + Turn(role, clean))
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("r", it.role).put("t", it.text).put("ts", it.ts)) }
        prefs(context).edit().putString("turns_$businessType", arr.toString()).apply()
    }

    fun clearTurns(context: Context) {
        val p = prefs(context)
        p.edit().apply { p.all.keys.filter { it.startsWith("turns_") || it.startsWith("pending_") }.forEach { remove(it) } }.apply()
    }

    /** Registra lo que la app hizo de verdad (confirmado, cancelado o deshecho). */
    fun noteAppEvent(context: Context, text: String) {
        addTurn(context, currentBusiness(context), "app", text)
    }

    fun currentBusiness(context: Context): String =
        when (context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", "PRODUCTS")) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }

    // ------------------------------------------------------------------ NOTAS

    fun notes(context: Context, businessType: String): List<String> = try {
        val arr = JSONArray(prefs(context).getString("notes_$businessType", "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    } catch (_: Exception) { emptyList() }

    private fun saveNotes(context: Context, businessType: String, notes: List<String>) {
        prefs(context).edit().putString("notes_$businessType", JSONArray(notes).toString()).apply()
    }

    /** Pura: agrega sin duplicar (ignora mayúsculas y tildes) y conserva las [MAX_NOTES] más recientes. */
    fun mergeNote(existing: List<String>, note: String): List<String> {
        val clean = note.trim().take(MAX_NOTE_CHARS)
        if (clean.isBlank()) return existing
        val key = NexiNameMatcher.normalize(clean)
        return (existing.filter { NexiNameMatcher.normalize(it) != key } + clean).takeLast(MAX_NOTES)
    }

    /** Pura: quita las notas que contienen todas las palabras dadas. "todo" borra todas. */
    fun removeNotes(existing: List<String>, query: String): List<String> {
        val q = NexiNameMatcher.normalize(query).trim()
        if (q.isBlank()) return existing
        if (q == "todo" || q == "todas" || q == "todas las notas") return emptyList()
        val words = q.split(" ").filter { it.length > 2 }
        if (words.isEmpty()) return existing
        return existing.filterNot { n -> val nn = NexiNameMatcher.normalize(n); words.all { nn.contains(it) } }
    }

    fun addNote(context: Context, businessType: String, note: String) =
        saveNotes(context, businessType, mergeNote(notes(context, businessType), note))

    /** Devuelve cuántas notas se borraron. */
    fun forget(context: Context, businessType: String, query: String): Int {
        val before = notes(context, businessType)
        val after = removeNotes(before, query)
        saveNotes(context, businessType, after)
        return before.size - after.size
    }

    // ------------------------------------------------------------------ TRABAJO PENDIENTE

    private val gson by lazy { com.google.gson.Gson() }

    /** Guarda las tarjetas que quedaron sin confirmar (la primera es la que estaba abierta). */
    fun savePending(context: Context, actions: List<NexiInlineAction>) {
        val key = "pending_${currentBusiness(context)}"
        if (actions.isEmpty()) {
            prefs(context).edit().remove(key).apply()
            return
        }
        try {
            val o = JSONObject()
                .put("ts", System.currentTimeMillis())
                .put("v", com.gomezmart.app.BuildConfig.VERSION_CODE)
                .put("items", JSONArray(actions.take(5).map { gson.toJson(it) }))
            prefs(context).edit().putString(key, o.toString()).apply()
        } catch (_: Exception) {}
    }

    /** Las tarjetas pendientes (y las borra: se retoman una sola vez). */
    fun takePending(context: Context): List<NexiInlineAction> {
        val key = "pending_${currentBusiness(context)}"
        val raw = prefs(context).getString(key, null) ?: return emptyList()
        prefs(context).edit().remove(key).apply()
        return try {
            val o = JSONObject(raw)
            if (System.currentTimeMillis() - o.optLong("ts") > PENDING_TTL_MS) return emptyList()
            if (o.optInt("v") != com.gomezmart.app.BuildConfig.VERSION_CODE) return emptyList()
            val arr = o.getJSONArray("items")
            (0 until arr.length()).mapNotNull { runCatching { gson.fromJson(arr.getString(it), NexiInlineAction::class.java) }.getOrNull() }
                .filter { it.type != null }
        } catch (_: Exception) { emptyList() }
    }

    // ------------------------------------------------------------------ PARA EL PROMPT

    /** Bloque compacto para la IA: notas + conversación reciente con lo que la app hizo. */
    fun promptBlock(context: Context, businessType: String): String {
        val notes = notes(context, businessType)
        val turns = turns(context, businessType)
        return buildString {
            if (notes.isNotEmpty()) {
                append("LO QUE EL USUARIO TE PIDIÓ RECORDAR (notas guardadas, úsalas sin repetirlas):\n")
                notes.forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
            if (turns.isEmpty()) append("Sin conversación previa.")
            else turns.forEach { t ->
                val label = when (t.role) {
                    "user" -> "Usuario"
                    "app" -> "App (lo que de verdad pasó)"
                    else -> "Nexi"
                }
                append(label).append(": ").append(t.text).append('\n')
            }
        }.trimEnd()
    }
}
