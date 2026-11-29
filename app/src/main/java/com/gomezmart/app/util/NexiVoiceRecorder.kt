package com.gomezmart.app.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Grabador de audio HD para Nexi optimizado para modelos multimodales (Gemini 2.0 Flash).
 * Graba en formato AAC HD (44.1 kHz, 64kbps) con aislamiento de voz y cancelación de ruido.
 */
class NexiVoiceRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var currentOutputFile: File? = null
    private var isCurrentlyRecording = false

    fun isRecording(): Boolean = isCurrentlyRecording

    fun startRecording(): Boolean {
        if (isCurrentlyRecording) return true
        return try {
            val audioFile = File(context.cacheDir, "nexi_audio_input.m4a")
            if (audioFile.exists()) audioFile.delete()
            currentOutputFile = audioFile

            val newRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            newRecorder.apply {
                // VOICE_RECOGNITION activa cancelación de ruido acústico y filtros de voz en el hardware
                setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64000)
                setAudioSamplingRate(44100)
                setOutputFile(audioFile.absolutePath)
                prepare()
                start()
            }

            recorder = newRecorder
            isCurrentlyRecording = true
            Log.i("NexiVoiceRecorder", "🎙️ Grabación iniciada en: ${audioFile.absolutePath}")
            true
        } catch (e: Exception) {
            Log.e("NexiVoiceRecorder", "Error al iniciar grabación: ${e.message}")
            cancelRecording()
            false
        }
    }

    fun stopRecording(): File? {
        if (!isCurrentlyRecording) return null
        return try {
            recorder?.apply {
                stop()
                release()
            }
            recorder = null
            isCurrentlyRecording = false
            val file = currentOutputFile
            if (file != null && file.exists() && file.length() > 0) {
                Log.i("NexiVoiceRecorder", "✅ Grabación finalizada exitosamente: ${file.length()} bytes")
                file
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e("NexiVoiceRecorder", "Error al detener grabación: ${e.message}")
            cancelRecording()
            null
        }
    }

    fun cancelRecording() {
        try {
            recorder?.apply {
                reset()
                release()
            }
        } catch (_: Exception) {}
        recorder = null
        isCurrentlyRecording = false
        try {
            currentOutputFile?.delete()
        } catch (_: Exception) {}
        currentOutputFile = null
    }

    fun getMaxAmplitude(): Int {
        return try {
            if (isCurrentlyRecording) recorder?.maxAmplitude ?: 0 else 0
        } catch (_: Exception) {
            0
        }
    }
}
