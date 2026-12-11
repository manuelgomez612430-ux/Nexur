package com.gomezmart.app.performance

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Periodo elegido en Rendimiento. Por defecto "Este mes" (antes era "Hoy" y la pantalla salía
 * en S/ 0 hasta la primera venta del día). Cada periodo se compara con el anterior equivalente:
 * el mes en curso con el mismo tramo del mes pasado, 7 días con los 7 previos, etc.
 */
data class PerformancePeriod(val kind: Kind, val from: Long, val to: Long, val prevFrom: Long, val prevTo: Long) {

    enum class Kind { TODAY, WEEK, MONTH, CUSTOM }

    val days: Int get() = (((to - from) / StorePerformanceEngine.DAY_MS) + 1).toInt()

    /** Texto para la tarjeta principal: "de diciembre", "de hoy", "de los últimos 7 días"… */
    fun heroSuffix(): String = when (kind) {
        Kind.TODAY -> "de hoy"
        Kind.WEEK -> "de los últimos 7 días"
        Kind.MONTH -> "de " + SimpleDateFormat("MMMM", LOCALE).format(from)
        Kind.CUSTOM -> "del ${short(from)} al ${short(to)}"
    }

    fun compareLabel(): String = when (kind) {
        Kind.TODAY -> "vs ayer"
        Kind.WEEK -> "vs 7 días antes"
        Kind.MONTH -> "vs " + SimpleDateFormat("MMM", LOCALE).format(prevFrom).trimEnd('.') + "."
        Kind.CUSTOM -> "vs periodo anterior"
    }

    companion object {
        val LOCALE: Locale = Locale.forLanguageTag("es-PE")
        private const val PREFS = "PerformancePrefs"

        private fun short(ms: Long) = SimpleDateFormat("dd/MM", LOCALE).format(ms)

        private fun startOfDay(ms: Long): Calendar = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }

        fun today(now: Long = System.currentTimeMillis()): PerformancePeriod {
            val s = startOfDay(now).timeInMillis
            return PerformancePeriod(Kind.TODAY, s, now, s - StorePerformanceEngine.DAY_MS, now - StorePerformanceEngine.DAY_MS)
        }

        fun week(now: Long = System.currentTimeMillis()): PerformancePeriod {
            val s = startOfDay(now).apply { add(Calendar.DAY_OF_YEAR, -6) }.timeInMillis
            val ps = startOfDay(s).apply { add(Calendar.DAY_OF_YEAR, -7) }.timeInMillis
            return PerformancePeriod(Kind.WEEK, s, now, ps, s - 1)
        }

        /** Mes en curso hasta ahora, comparado con el mismo número de días del mes anterior. */
        fun month(now: Long = System.currentTimeMillis()): PerformancePeriod {
            val start = startOfDay(now).apply { set(Calendar.DAY_OF_MONTH, 1) }
            val prevStart = (start.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
            val elapsed = now - start.timeInMillis
            val prevEnd = minOf(prevStart.timeInMillis + elapsed, start.timeInMillis - 1)
            return PerformancePeriod(Kind.MONTH, start.timeInMillis, now, prevStart.timeInMillis, prevEnd)
        }

        fun custom(fromDay: Long, toDay: Long): PerformancePeriod {
            val s = startOfDay(fromDay).timeInMillis
            val e = startOfDay(toDay).apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }.timeInMillis
            val (pf, pt) = StorePerformanceEngine.previousRange(s, e)
            return PerformancePeriod(Kind.CUSTOM, s, e, pf, pt)
        }

        fun load(ctx: Context, system: String): PerformancePeriod {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return when (p.getString("period_$system", "MONTH")) {
                "TODAY" -> today()
                "WEEK" -> week()
                else -> month()
            }
        }

        /** Personalizado no se guarda: al volver se abre en el último periodo fijo. */
        fun save(ctx: Context, system: String, kind: Kind) {
            if (kind == Kind.CUSTOM) return
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("period_$system", kind.name).apply()
        }
    }
}
