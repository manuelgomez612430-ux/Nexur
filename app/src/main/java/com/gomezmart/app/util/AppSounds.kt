package com.gomezmart.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import androidx.annotation.RawRes
import com.gomezmart.app.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Sonidos de momentos especiales dentro de la app (familia sonora de GoMezMart, `res/raw/gm_app_*.ogg`).
 *
 * - Respetan el interruptor "Sonidos de la app" (Ajustes › Notificaciones).
 * - No suenan con el teléfono en silencio o vibración.
 * - Usan el volumen de sonidos del sistema (sonificación), no el de música.
 * - Se cargan una vez con SoundPool: suenan al instante y casi no ocupan memoria.
 */
object AppSounds {

    enum class Sound(@RawRes val res: Int, val volume: Float) {
        /** Código escaneado y producto encontrado. */
        ESCANEO(R.raw.gm_app_escaneo, 0.8f),
        /** Algo no salió (código no encontrado, acción rechazada). */
        ERROR(R.raw.gm_app_error, 0.8f),
        /** Mensaje de chat enviado. Muy suave a propósito. */
        ENVIADO(R.raw.gm_app_enviado, 0.6f),
        /** Pedido enviado, check-in hecho: algo importante salió bien. */
        EXITO(R.raw.gm_app_exito, 0.9f),
        /** Venta registrada o cobro/abono recibido. */
        DINERO(R.raw.gm_app_dinero, 0.9f),
        /** El pedido avanzó de estado mientras lo miras. */
        ESTADO(R.raw.gm_app_estado, 0.8f),
        /** Momento especial: deuda liquidada, pedido entregado, regalo Pro/VIP. */
        CELEBRACION(R.raw.gm_app_celebracion, 1.0f),
    }

    private const val PREFS = "AppPrefs"
    const val KEY_ENABLED = "app_sounds_enabled"
    private const val MIN_GAP_MS = 150L

    @Volatile private var pool: SoundPool? = null
    private val soundIds = ConcurrentHashMap<Sound, Int>()
    private val loaded = ConcurrentHashMap.newKeySet<Int>()
    private val pendingPlay = ConcurrentHashMap<Int, Float>()
    private val lastPlayed = ConcurrentHashMap<Sound, Long>()

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** Carga los sonidos en segundo plano (llamar al iniciar la app; es opcional). */
    fun preload(context: Context) {
        try { ensurePool(context.applicationContext) } catch (_: Exception) {}
    }

    fun play(context: Context, sound: Sound) {
        try {
            val appContext = context.applicationContext
            if (!isEnabled(appContext) || !ringerAllowsSound(appContext)) return
            val now = SystemClock.elapsedRealtime()
            val last = lastPlayed[sound] ?: 0L
            if (now - last < MIN_GAP_MS) return
            lastPlayed[sound] = now

            val p = ensurePool(appContext)
            val id = soundIds[sound] ?: return
            if (id in loaded) {
                p.play(id, sound.volume, sound.volume, 1, 0, 1f)
            } else {
                // Primera vez: suena apenas termine de cargar.
                pendingPlay[id] = sound.volume
            }
        } catch (_: Exception) {
            // Un sonido nunca debe romper un flujo de la app.
        }
    }

    private fun ringerAllowsSound(context: Context): Boolean {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        return audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    @Synchronized
    private fun ensurePool(context: Context): SoundPool {
        pool?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val created = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build()
        created.setOnLoadCompleteListener { sp, sampleId, status ->
            if (status == 0) {
                loaded.add(sampleId)
                pendingPlay.remove(sampleId)?.let { vol -> sp.play(sampleId, vol, vol, 1, 0, 1f) }
            }
        }
        Sound.values().forEach { s -> soundIds[s] = created.load(context, s.res, 1) }
        pool = created
        return created
    }
}
