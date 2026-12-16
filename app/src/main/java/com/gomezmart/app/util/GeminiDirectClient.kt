package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Punto único para pedir texto (o transcripción de audio) a Gemini desde la app.
 *
 * Antes este cliente llamaba directamente a `generativelanguage.googleapis.com` con una API key
 * incluida en el APK (BuildConfig o la clave de Firebase), que cualquiera podía extraer y usar.
 * Ahora:
 *  1. Usa Firebase AI Logic, protegido por App Check (Play Integrity en release).
 *  2. Si falla, usa la Cloud Function autenticada `nexiAiProxy` (la clave vive en el servidor).
 *
 * Se conserva el nombre y la firma de las funciones para no tocar a quienes lo llaman.
 */
object GeminiDirectClient {

    private const val TAG = "GeminiClient"

    private fun model(name: String, temperature: Float, maxOutputTokens: Int) =
        Firebase.ai(backend = GenerativeBackend.agentPlatform("global")).generativeModel(
            modelName = name,
            generationConfig = generationConfig {
                this.temperature = temperature
                this.maxOutputTokens = maxOutputTokens
            }
        )

    /** Envía un prompt a Gemini y devuelve el texto de la respuesta, o null si falla. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun generate(
        context: Context,
        model: String,
        basePrompt: String,
        timeoutMs: Int = 25000
    ): String? = withContext(Dispatchers.IO) {
        val prompt = basePrompt + AppLanguage.aiReplyInstruction(context)
        val fromSdk = try {
            withTimeoutOrNull(timeoutMs.toLong()) {
                model(model, temperature = 0.7f, maxOutputTokens = 2048).generateContent(prompt).text
            }
        } catch (e: Exception) {
            Log.w(TAG, "Firebase AI ($model): ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (!fromSdk.isNullOrBlank()) return@withContext fromSdk

        NexiAiAgent.callCloudAiProxy(
            prompt = prompt,
            preferredModel = model,
            maxOutputTokens = 2048,
            temperature = 0.7
        )?.takeIf { it.isNotBlank() }
    }

    /** Envía audio + instrucciones a Gemini (transcripción y comprensión). Devuelve null si falla. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun generateWithAudio(
        context: Context,
        model: String,
        prompt: String,
        audioBytes: ByteArray,
        mimeType: String = "audio/mp4",
        timeoutMs: Int = 30000
    ): String? = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(timeoutMs.toLong()) {
                model(model, temperature = 0.2f, maxOutputTokens = 2048).generateContent(
                    content {
                        inlineData(audioBytes, mimeType)
                        text(prompt)
                    }
                ).text
            }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.w(TAG, "Firebase AI audio ($model): ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }
}
