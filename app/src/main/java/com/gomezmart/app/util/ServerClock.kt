package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hora corregida con la del servidor. Si un teléfono tiene la hora adelantada o atrasada, sus
 * mensajes quedarían desordenados frente a los del otro teléfono; con esta corrección todos los
 * mensajes usan (casi) la misma hora de referencia.
 *
 * La diferencia se mide escribiendo `serverTimestamp()` en `users/{uid}/private/clock` (el dueño
 * ya puede escribir ahí) y comparándola con el reloj local. Se guarda en el teléfono.
 */
object ServerClock {

    private const val TAG = "ServerClock"
    private const val PREFS = "server_clock"
    private const val KEY_OFFSET = "offset_ms"
    private const val KEY_MEASURED_AT = "measured_at"
    private const val REMEASURE_MS = 6 * 60 * 60 * 1000L
    /** Diferencias mayores no se aplican (dato raro, mejor no tocar la hora). */
    private const val MAX_TRUSTED_OFFSET_MS = 7 * 24 * 60 * 60 * 1000L

    @Volatile private var cachedOffset: Long? = null

    fun offsetMs(context: Context): Long =
        cachedOffset ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_OFFSET, 0L).also { cachedOffset = it }

    /** Hora actual corregida (milisegundos). */
    fun now(context: Context): Long = System.currentTimeMillis() + offsetMs(context)

    /**
     * Cálculo puro (para tests): diferencia servidor − teléfono usando el punto medio del viaje de ida
     * y vuelta. Devuelve null si el dato no es confiable.
     */
    fun computeOffset(localBeforeMs: Long, localAfterMs: Long, serverMs: Long): Long? {
        if (serverMs <= 0L || localAfterMs < localBeforeMs) return null
        val offset = serverMs - (localBeforeMs + localAfterMs) / 2
        return if (kotlin.math.abs(offset) > MAX_TRUSTED_OFFSET_MS) null else offset
    }

    /** Mide de nuevo si pasaron más de 6 h desde la última vez (se llama al abrir la app). */
    suspend fun refreshIfStale(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(KEY_MEASURED_AT, 0L) < REMEASURE_MS) return
        val user = FirebaseAuth.getInstance().currentUser ?: return
        if (user.isAnonymous) return
        try {
            val ref = FirebaseFirestore.getInstance()
                .collection("users").document(user.uid)
                .collection("private").document("clock")
            val before = System.currentTimeMillis()
            var after = before
            val serverMs = withTimeoutOrNull(8_000L) {
                ref.set(mapOf("t" to FieldValue.serverTimestamp())).await()
                // La hora del servidor se fija al guardar: el punto medio es el de esa escritura, sin contar
                // la lectura posterior (antes se sumaba su viaje y la hora quedaba corrida).
                after = System.currentTimeMillis()
                ref.get(Source.SERVER).await().getTimestamp("t")?.toDate()?.time
            } ?: return
            val offset = computeOffset(before, after, serverMs) ?: return
            cachedOffset = offset
            prefs.edit().putLong(KEY_OFFSET, offset).putLong(KEY_MEASURED_AT, after).apply()
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo medir la hora del servidor: ${e.message}")
        }
    }
}
