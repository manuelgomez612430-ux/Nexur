package com.gomezmart.app.util

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cuenta el uso de Nexi del día (respuestas con IA, respuestas locales gratis, acciones hechas,
 * deshechas y tareas pagadas con créditos) y lo reporta al servidor (función reportNexiUsage)
 * como mucho cada 10 minutos. Los valores son absolutos del día: un reintento no duplica.
 */
object NexiUsageTracker {

    private const val PREFS = "NexiUsagePrefs"
    private const val KEY_DAY = "day"
    private const val KEY_LAST_FLUSH = "last_flush"
    private const val FLUSH_EVERY_MS = 10 * 60 * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    enum class Event(val key: String) {
        AI_QUERY("aiQueries"),
        LOCAL_ANSWER("localAnswers"),
        ACTION_DONE("actionsDone"),
        ACTION_UNDONE("actionsUndone"),
        PAID_TASK("paidTasks")
    }

    /** Día en UTC, igual que el servidor. */
    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun rollDay(context: Context) {
        val p = prefs(context)
        val day = today()
        if (p.getString(KEY_DAY, "") != day) {
            // Antes de empezar un día nuevo se manda lo del día anterior.
            val old = snapshot(context)
            p.edit().clear().putString(KEY_DAY, day).apply()
            if (old != null) send(old)
        }
    }

    fun record(context: Context, event: Event, actionType: String? = null) {
        runCatching {
            rollDay(context)
            val p = prefs(context)
            val edit = p.edit().putInt(event.key, p.getInt(event.key, 0) + 1)
            if (event == Event.ACTION_DONE && !actionType.isNullOrBlank()) {
                val k = "t_" + actionType.uppercase(Locale.ROOT).filter { it.isLetter() || it == '_' }.take(40)
                edit.putInt(k, p.getInt(k, 0) + 1)
            }
            edit.apply()
            maybeFlush(context)
        }
    }

    private fun snapshot(context: Context): JSONObject? {
        val p = prefs(context)
        val day = p.getString(KEY_DAY, null) ?: return null
        val counters = JSONObject()
        Event.values().forEach { counters.put(it.key, p.getInt(it.key, 0)) }
        val types = JSONObject()
        p.all.forEach { (k, v) -> if (k.startsWith("t_") && v is Int) types.put(k.removePrefix("t_"), v) }
        return JSONObject()
            .put("day", day)
            .put("counters", counters)
            .put("actionTypes", types)
            .put("plan", BillingManager.getActiveTier(context))
            .put("businessType", context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", "").orEmpty())
    }

    private fun maybeFlush(context: Context) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (now - p.getLong(KEY_LAST_FLUSH, 0L) < FLUSH_EVERY_MS) return
        p.edit().putLong(KEY_LAST_FLUSH, now).apply()
        snapshot(context)?.let { send(it) }
    }

    private fun send(payload: JSONObject) {
        val user = FirebaseAuth.getInstance().currentUser ?: return
        if (user.isAnonymous) return
        scope.launch { runCatching { AiCreditsApi.call("reportNexiUsage", payload) } }
    }
}
