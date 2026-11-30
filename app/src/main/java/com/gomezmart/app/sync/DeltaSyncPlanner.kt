package com.gomezmart.app.sync

import android.content.Context

/**
 * Reglas de la sincronización POR CAMBIOS de los datos del negocio (sin Android, para poder probarlas).
 *
 * Cada colección guarda un cursor: la mayor hora de servidor (`syncServerAt`) ya aplicada en Room.
 * - Sin cursor, sin carga completa reciente, o con la bandera apagada: se escucha la colección completa
 *   (igual que siempre) y esa carga fija el cursor.
 * - Con cursor: solo `syncServerAt > cursor - margen`. Los borrados llegan por `sync_deletions`.
 * - Cada [FULL_REFRESH_INTERVAL_MS] se repite una carga completa (los registros de borrado duran 30 días).
 */
object DeltaSyncPlanner {

    enum class Mode { FULL, DELTA }

    const val FULL_REFRESH_INTERVAL_MS = 25L * 24 * 60 * 60 * 1000
    /** Margen para escrituras confirmadas casi al mismo tiempo que el cursor. */
    const val CURSOR_OVERLAP_MS = 5L * 60 * 1000
    /** Cursor de una colección ya cargada pero sin documentos sellados todavía. */
    const val INITIALIZED_MARKER_MS = 1L

    fun modeFor(enabled: Boolean, cursorMs: Long, lastFullMs: Long, nowMs: Long): Mode {
        if (!enabled || cursorMs <= 0L || lastFullMs <= 0L) return Mode.FULL
        val age = nowMs - lastFullMs
        return if (age in 0..FULL_REFRESH_INTERVAL_MS) Mode.DELTA else Mode.FULL
    }

    fun querySinceMs(cursorMs: Long): Long = (cursorMs - CURSOR_OVERLAP_MS).coerceAtLeast(0L)

    /** El cursor solo avanza (nunca retrocede) y queda al menos en el marcador de "ya cargada". */
    fun advancedCursor(currentMs: Long, seenMaxStampMs: Long): Long =
        maxOf(currentMs, seenMaxStampMs, INITIALIZED_MARKER_MS)

    /**
     * Cursor inicial del registro de borrados: el menor cursor de las colecciones (así no se pierde ningún
     * borrado posterior a una carga). `0` = todavía no hay colecciones cargadas.
     */
    fun initialDeletionCursor(collectionCursorsMs: Collection<Long>): Long =
        collectionCursorsMs.filter { it > 0L }.minOrNull() ?: 0L
}

/** Cursores por cuenta y colección. Se borran al cerrar sesión o borrar datos ([clearAll]). */
object DeltaSyncCursorStore {

    private const val PREFS = "DeltaSyncCursors"
    const val DELETIONS_KEY = "__sync_deletions"

    data class State(val cursorMs: Long, val lastFullMs: Long)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cursorKey(uid: String, coll: String) = "$uid|$coll|cursor"
    private fun fullKey(uid: String, coll: String) = "$uid|$coll|full"

    fun read(context: Context, uid: String, coll: String): State {
        val p = prefs(context)
        return State(p.getLong(cursorKey(uid, coll), 0L), p.getLong(fullKey(uid, coll), 0L))
    }

    @Synchronized
    fun recordConfirmedSnapshot(context: Context, uid: String, coll: String, seenMaxStampMs: Long, fullLoad: Boolean) {
        val p = prefs(context)
        val current = p.getLong(cursorKey(uid, coll), 0L)
        val editor = p.edit().putLong(cursorKey(uid, coll), DeltaSyncPlanner.advancedCursor(current, seenMaxStampMs))
        if (fullLoad) editor.putLong(fullKey(uid, coll), System.currentTimeMillis())
        editor.apply()
    }

    /** Fuerza una carga completa de la colección la próxima vez (p. ej. si falló aplicar un lote). */
    @Synchronized
    fun invalidate(context: Context, uid: String, coll: String) {
        prefs(context).edit().remove(fullKey(uid, coll)).apply()
    }

    fun deletionCursor(context: Context, uid: String): Long {
        val p = prefs(context)
        val saved = p.getLong(cursorKey(uid, DELETIONS_KEY), 0L)
        if (saved > 0L) return saved
        val collectionCursors = p.all
            .filterKeys { it.startsWith("$uid|") && it.endsWith("|cursor") && !it.contains(DELETIONS_KEY) }
            .values.mapNotNull { (it as? Long) }
        return DeltaSyncPlanner.initialDeletionCursor(collectionCursors)
    }

    @Synchronized
    fun recordDeletionCursor(context: Context, uid: String, baseCursorMs: Long, seenMaxStampMs: Long) {
        val p = prefs(context)
        val current = maxOf(p.getLong(cursorKey(uid, DELETIONS_KEY), 0L), baseCursorMs)
        p.edit().putLong(cursorKey(uid, DELETIONS_KEY), DeltaSyncPlanner.advancedCursor(current, seenMaxStampMs)).apply()
    }

    /** Room se vació (cierre de sesión, borrar datos): la próxima vez hay que cargar todo. */
    fun clearAll(context: Context) {
        prefs(context).edit().clear().commit()
    }
}
