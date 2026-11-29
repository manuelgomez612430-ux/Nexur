package com.gomezmart.app.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Gestor de audio para Nexi con síntesis procedural de micro-sonidos limpios.
 * Produce efectos de audio de baja latencia sin necesidad de archivos externos pesados.
 */
object NexiSoundManager {

    private const val PREFS_NAME = "AppPrefs"
    private const val KEY_NEXI_SOUND = "hotel_nexi_sound_enabled"
    private const val SAMPLE_RATE = 22050

    // Buffers de audio pre-renderizados en memoria para latencia cero
    private val popBuffer: ByteArray by lazy { generatePopSound() }
    private val successBuffer: ByteArray by lazy { generateSuccessSound() }
    private val thinkingBuffer: ByteArray by lazy { generateThinkingSound() }
    private val alertBuffer: ByteArray by lazy { generateAlertSound() }
    private val dismissBuffer: ByteArray by lazy { generateDismissSound() }

    fun isSoundEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_NEXI_SOUND, true)
    }

    fun setSoundEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_NEXI_SOUND, enabled).apply()
    }

    fun playPop(context: Context) {
        if (!isSoundEnabled(context)) return
        playPcmAsync(popBuffer)
    }

    fun playSuccess(context: Context) {
        if (!isSoundEnabled(context)) return
        playPcmAsync(successBuffer)
    }

    fun playThinking(context: Context) {
        if (!isSoundEnabled(context)) return
        playPcmAsync(thinkingBuffer)
    }

    fun playAlert(context: Context) {
        if (!isSoundEnabled(context)) return
        playPcmAsync(alertBuffer)
    }

    fun playDismiss(context: Context) {
        if (!isSoundEnabled(context)) return
        playPcmAsync(dismissBuffer)
    }

    private fun playPcmAsync(buffer: ByteArray) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(buffer.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(buffer, 0, buffer.size)
                track.play()
                // Liberar recursos cuando termine de reproducir
                val durationMs = (buffer.size.toDouble() / (SAMPLE_RATE * 2) * 1000).toLong() + 50
                Thread.sleep(durationMs)
                track.stop()
                track.release()
            } catch (_: Exception) {
                // Silencioso ante interrupciones de audio
            }
        }
    }

    // --- GENERADORES SINTÉTICOS DE SONIDO (Armónicos cálidos con envolvente ADSR) ---

    private fun generatePopSound(): ByteArray {
        val durationMs = 80
        val numSamples = (SAMPLE_RATE * durationMs / 1000)
        val buffer = ByteArray(numSamples * 2)

        for (i in 0 until numSamples) {
            val progress = i.toDouble() / numSamples
            // Chirp ascendente rápido (600Hz -> 1050Hz)
            val freq = 600.0 + (450.0 * progress)
            val envelope = (1.0 - progress) * (1.0 - progress) // Decaimiento suave
            val sampleVal = (sin(2.0 * PI * freq * (i.toDouble() / SAMPLE_RATE)) * envelope * 0.7 * Short.MAX_VALUE).toInt()
            val shortVal = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[i * 2] = (shortVal.toInt() and 0xFF).toByte()
            buffer[i * 2 + 1] = ((shortVal.toInt() shr 8) and 0xFF).toByte()
        }
        return buffer
    }

    private fun generateSuccessSound(): ByteArray {
        // Acorde alegre de dos campanas (Do5 -> Sol5)
        val note1Ms = 65
        val note2Ms = 120
        val totalMs = note1Ms + note2Ms
        val numSamples = (SAMPLE_RATE * totalMs / 1000)
        val buffer = ByteArray(numSamples * 2)

        val note1Samples = (SAMPLE_RATE * note1Ms / 1000)
        for (i in 0 until numSamples) {
            val (freq, localProgress) = if (i < note1Samples) {
                Pair(523.25, i.toDouble() / note1Samples) // C5
            } else {
                Pair(783.99, (i - note1Samples).toDouble() / (numSamples - note1Samples)) // G5
            }
            val envelope = (1.0 - localProgress) * (1.0 - localProgress)
            val sampleVal = (sin(2.0 * PI * freq * (i.toDouble() / SAMPLE_RATE)) * envelope * 0.65 * Short.MAX_VALUE).toInt()
            val shortVal = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[i * 2] = (shortVal.toInt() and 0xFF).toByte()
            buffer[i * 2 + 1] = ((shortVal.toInt() shr 8) and 0xFF).toByte()
        }
        return buffer
    }

    private fun generateThinkingSound(): ByteArray {
        val durationMs = 140
        val numSamples = (SAMPLE_RATE * durationMs / 1000)
        val buffer = ByteArray(numSamples * 2)

        for (i in 0 until numSamples) {
            val progress = i.toDouble() / numSamples
            val baseFreq = 520.0 + (sin(progress * PI * 4) * 40.0) // Vibrato sutil
            val envelope = sin(progress * PI) * 0.5 // Campana de volumen
            val sampleVal = (sin(2.0 * PI * baseFreq * (i.toDouble() / SAMPLE_RATE)) * envelope * Short.MAX_VALUE).toInt()
            val shortVal = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[i * 2] = (shortVal.toInt() and 0xFF).toByte()
            buffer[i * 2 + 1] = ((shortVal.toInt() shr 8) and 0xFF).toByte()
        }
        return buffer
    }

    private fun generateAlertSound(): ByteArray {
        // Tono doble de alerta amigable (Mi5 -> Si4)
        val durationMs = 150
        val numSamples = (SAMPLE_RATE * durationMs / 1000)
        val buffer = ByteArray(numSamples * 2)
        val half = numSamples / 2

        for (i in 0 until numSamples) {
            val (freq, localProgress) = if (i < half) {
                Pair(659.25, i.toDouble() / half) // E5
            } else {
                Pair(493.88, (i - half).toDouble() / (numSamples - half)) // B4
            }
            val envelope = (1.0 - localProgress) * 0.6
            val sampleVal = (sin(2.0 * PI * freq * (i.toDouble() / SAMPLE_RATE)) * envelope * Short.MAX_VALUE).toInt()
            val shortVal = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[i * 2] = (shortVal.toInt() and 0xFF).toByte()
            buffer[i * 2 + 1] = ((shortVal.toInt() shr 8) and 0xFF).toByte()
        }
        return buffer
    }

    private fun generateDismissSound(): ByteArray {
        val durationMs = 90
        val numSamples = (SAMPLE_RATE * durationMs / 1000)
        val buffer = ByteArray(numSamples * 2)

        for (i in 0 until numSamples) {
            val progress = i.toDouble() / numSamples
            // Chirp descendente (800Hz -> 400Hz)
            val freq = 800.0 - (400.0 * progress)
            val envelope = (1.0 - progress) * 0.6
            val sampleVal = (sin(2.0 * PI * freq * (i.toDouble() / SAMPLE_RATE)) * envelope * Short.MAX_VALUE).toInt()
            val shortVal = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            buffer[i * 2] = (shortVal.toInt() and 0xFF).toByte()
            buffer[i * 2 + 1] = ((shortVal.toInt() shr 8) and 0xFF).toByte()
        }
        return buffer
    }
}
