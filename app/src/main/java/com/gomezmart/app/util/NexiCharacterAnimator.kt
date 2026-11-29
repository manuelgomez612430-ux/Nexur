package com.gomezmart.app.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

/**
 * Orquestador de comportamiento y personalidad viva de Nexi.
 *
 * Controla la máquina de estados de [NexiAvatarView]:
 * - IDLE: despierto, flotación orgánica, parpadeo natural, miradas aleatorias, guiños y saludos.
 * - TYPING_WATCH: atento mirando hacia abajo y siguiendo con la mirada mientras escribes.
 * - LISTENING: escuchando voz por micrófono con ondas reactivas al volumen.
 * - THINKING: pose pensativa continua con chispas en la antena mientras responde la IA.
 * - SPEAKING: boca animada y gestos expresivos mientras genera o habla la respuesta.
 * - HOTEL EVENTS: MONEY_HAPPY, SPARKLE_CLEAN, WORRIED_CLOCK, CROWN_CELEBRATION.
 * - PLAYFUL: DIZZY (sacudida rápida), GIGGLE (cosquillas), WINK, OFFLINE_CONFUSED, SHUSH_MUTE.
 * - NIGHT MODE: comportamiento más sereno después de las 10 PM y saludo de turno diario.
 * - SLEEPING: cuerpo completamente quieto; únicamente las partículas "zZ" flotan hacia arriba.
 */
class NexiCharacterAnimator(
    private val bodyView: View,
    private val shadowView: View? = null,
    private val sleepTimeoutMs: Long = 55_000L
) {

    private val avatarView: NexiAvatarView? = bodyView as? NexiAvatarView
    private val handler = Handler(Looper.getMainLooper())

    private var sleepRunnable: Runnable? = null
    private var typingIdleRunnable: Runnable? = null
    private var transientResetRunnable: Runnable? = null

    private var isThinking = false
    private var isListening = false
    private var isSpeaking = false
    private var isDragging = false

    // Detector de cosquillas (toques rápidos repetidos)
    private var lastTapUptimeMs = 0L
    private var rapidTapCount = 0

    // Detector de mareo al sacudir rápido de lado a lado
    private var lastShakeDir = 0
    private var lastShakeUptimeMs = 0L
    private var shakeFlipCount = 0
    private var pendingDizzyOnRelease = false

    init {
        // NexiAvatarView dibuja su propia sombra sincronizada con física inversa;
        // ocultamos la vista de sombra heredada para evitar doble sombra.
        if (avatarView != null) {
            shadowView?.visibility = View.GONE
            refreshTimeOfDayMode()
        }
    }

    private fun refreshTimeOfDayMode() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        avatarView?.isNightMode = (hour >= 22 || hour < 6)
    }

    private fun effectiveSleepTimeoutMs(): Long {
        return if (avatarView?.isNightMode == true) {
            minOf(sleepTimeoutMs, 35_000L)
        } else {
            sleepTimeoutMs
        }
    }

    fun isRunning(): Boolean = avatarView?.isLoopRunning() == true

    fun startLivingLoop() {
        val avatar = avatarView ?: return
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        isDragging = false
        refreshTimeOfDayMode()

        avatar.setMood(NexiAvatarView.Mood.IDLE)
        avatar.startAnimationLoop()
        scheduleSleepTimer()
    }

    /**
     * Despierta a Nexi si estaba en siesta o inactivo, reiniciando el temporizador de sueño.
     */
    fun wakeUp(withSurprise: Boolean = false) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) {
            avatar.startAnimationLoop()
        }
        val wasSleeping = avatar.currentMood == NexiAvatarView.Mood.SLEEPING
        scheduleSleepTimer()
        if (wasSleeping || withSurprise) {
            transientResetRunnable?.let { handler.removeCallbacks(it) }
            avatar.setMood(NexiAvatarView.Mood.SURPRISE)
            transientResetRunnable = Runnable {
                if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                    avatar.setMood(NexiAvatarView.Mood.IDLE)
                }
            }
            handler.postDelayed(transientResetRunnable!!, 550L)
        }
    }

    /**
     * Saludo amigable con la manita al abrir el diálogo o saludar al usuario.
     */
    fun playGreetingWave() {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        refreshTimeOfDayMode()
        scheduleSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }
        avatar.setMood(NexiAvatarView.Mood.IDLE)
        avatar.triggerWave(1.6f)
    }

    /**
     * Saludo inteligente según el turno del día (mañana / tarde / noche).
     * La primera vez de cada turno hace un saludo efusivo con salto alegre.
     */
    fun playShiftGreeting(context: Context) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        refreshTimeOfDayMode()

        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val shift = when {
            hour in 5..11 -> "MORNING"
            hour in 12..18 -> "AFTERNOON"
            else -> "NIGHT"
        }
        val dayKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + "_" + shift
        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val lastGreeted = prefs.getString("nexi_last_shift_greeting", "")

        if (lastGreeted != dayKey) {
            prefs.edit().putString("nexi_last_shift_greeting", dayKey).apply()
            playTransientMood(NexiAvatarView.Mood.HAPPY, 900L, hopAmp = 5.8f) {
                avatar.triggerWave(1.4f)
            }
        } else {
            playGreetingWave()
        }
    }

    /**
     * Reacciona en vivo mientras el usuario escribe en el campo de texto.
     */
    fun onUserTyping(textLength: Int) {
        val avatar = avatarView ?: return
        if (isThinking || isListening || isSpeaking) return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()

        cancelSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }
        typingIdleRunnable?.let { handler.removeCallbacks(it) }

        if (textLength <= 0) {
            avatar.setMood(NexiAvatarView.Mood.IDLE)
            scheduleSleepTimer()
            return
        }

        avatar.setMood(NexiAvatarView.Mood.TYPING_WATCH)
        // Sigue suavemente de izquierda a derecha conforme avanza el texto escrito
        val sweep = sin(textLength * 0.42f) * 0.72f
        avatar.setLookTarget(sweep, 0.72f)

        typingIdleRunnable = Runnable {
            if (!isThinking && !isListening && !isSpeaking && avatar.currentMood == NexiAvatarView.Mood.TYPING_WATCH) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(typingIdleRunnable!!, 2200L)
    }

    /**
     * Reacción al enfocar el teclado / cuadro de texto.
     */
    fun onInputFocused(focused: Boolean) {
        val avatar = avatarView ?: return
        if (isThinking || isListening || isSpeaking) return
        if (focused) {
            cancelSleepTimer()
            avatar.setMood(NexiAvatarView.Mood.TYPING_WATCH)
            avatar.setLookTarget(0f, 0.65f)
        } else if (avatar.currentMood == NexiAvatarView.Mood.TYPING_WATCH) {
            avatar.setMood(NexiAvatarView.Mood.IDLE)
            scheduleSleepTimer()
        }
    }

    /**
     * Activa o desactiva el modo escucha activa con micrófono.
     */
    fun setListeningMode(listening: Boolean) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        isListening = listening
        typingIdleRunnable?.let { handler.removeCallbacks(it) }
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        if (listening) {
            cancelSleepTimer()
            isSpeaking = false
            isThinking = false
            avatar.setMood(NexiAvatarView.Mood.LISTENING)
            avatar.triggerNod()
        } else {
            avatar.setVoiceLevel(0f)
            if (!isThinking && !isSpeaking) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
    }

    /**
     * Actualiza la reactividad visual de Nexi al volumen de la voz (RMS en dB).
     */
    fun onVoiceLevel(rmsdB: Float) {
        if (!isListening) return
        val normalized = ((rmsdB + 2f) / 11f).coerceIn(0f, 1f)
        avatarView?.setVoiceLevel(normalized)
    }

    /**
     * Modo pensamiento continuo mientras la IA procesa la solicitud.
     * Despierta siempre a Nexi (nunca queda dormido al consultar).
     */
    fun setThinkingMode(thinking: Boolean) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        isThinking = thinking
        typingIdleRunnable?.let { handler.removeCallbacks(it) }
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        if (thinking) {
            cancelSleepTimer()
            isListening = false
            isSpeaking = false
            avatar.setMood(NexiAvatarView.Mood.THINKING)
        } else {
            if (!isSpeaking && !isListening) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
    }

    /**
     * Modo respuesta/habla: boca animada y manitas gesticulando mientras se escribe o lee la respuesta.
     */
    fun setSpeakingMode(speaking: Boolean) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        isSpeaking = speaking
        typingIdleRunnable?.let { handler.removeCallbacks(it) }
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        if (speaking) {
            cancelSleepTimer()
            isThinking = false
            isListening = false
            avatar.setMood(NexiAvatarView.Mood.SPEAKING)
        } else {
            if (!isThinking && !isListening) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
    }

    /**
     * Reacción al toque directo, despertar sorprendido o cosquillas (2+ toques rápidos).
     * Si ya está riéndose por cosquillas y sigues tocándolo, extiende suavemente la risa
     * sin reiniciar ni encimar animaciones.
     */
    fun playTapReaction() {
        val avatar = avatarView ?: return
        if (isThinking || isListening || isSpeaking || isDragging) return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        val wasSleeping = avatar.currentMood == NexiAvatarView.Mood.SLEEPING
        val alreadyGiggling = avatar.currentMood == NexiAvatarView.Mood.GIGGLE

        val now = SystemClock.uptimeMillis()
        if (!wasSleeping && (alreadyGiggling || now - lastTapUptimeMs < 750L)) {
            rapidTapCount++
        } else {
            rapidTapCount = 1
        }
        lastTapUptimeMs = now

        if (alreadyGiggling || rapidTapCount >= 2) {
            playGiggle()
            return
        }

        cancelSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        if (avatar.currentMood != NexiAvatarView.Mood.SURPRISE) {
            avatar.setMood(NexiAvatarView.Mood.SURPRISE)
        } else {
            avatar.triggerHop(amplitude = 4.2f, duration = 0.36f)
        }

        transientResetRunnable = Runnable {
            rapidTapCount = 0
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, if (wasSleeping) 750L else 550L)
    }

    private fun playTransientMood(
        mood: NexiAvatarView.Mood,
        durationMs: Long,
        hopAmp: Float = 0f,
        onFinished: (() -> Unit)? = null
    ) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        cancelSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        val moodChanged = avatar.currentMood != mood
        avatar.setMood(mood)
        if (hopAmp > 0f && moodChanged) {
            avatar.triggerHop(amplitude = hopAmp, duration = 0.44f)
        }

        transientResetRunnable = Runnable {
            if (mood == NexiAvatarView.Mood.GIGGLE) {
                rapidTapCount = 0
            }
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                onFinished?.invoke()
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, durationMs)
    }

    /** Celebración de cobro / caja / check-in con ojos $ $ dorados. */
    fun playMoneyCelebration() = playTransientMood(NexiAvatarView.Mood.MONEY_HAPPY, 1350L)

    /** Destellos celestes al marcar una habitación limpia/libre. */
    fun playCleanSparkle() = playTransientMood(NexiAvatarView.Mood.SPARKLE_CLEAN, 1300L)

    /** Coronita dorada y chispas por hotel lleno al 100%. */
    fun playFullHotelCrown() = playTransientMood(NexiAvatarView.Mood.CROWN_CELEBRATION, 1850L)

    /** Modo nervioso atento para salidas vencidas urgentes. */
    fun playWorriedUrgent() = playTransientMood(NexiAvatarView.Mood.WORRIED_CLOCK, 1850L)

    /** Cosquillas alegres al tocarlo varias veces rápido (sin salto superpuesto). */
    fun playGiggle() = playTransientMood(NexiAvatarView.Mood.GIGGLE, 1150L)

    /** Guiño cómplice con un solo ojo. */
    fun playWink() = playTransientMood(NexiAvatarView.Mood.WINK, 680L)

    /** Confusión con ojos O o y "?" flotando al no tener internet. */
    fun playOfflineConfused() = playTransientMood(NexiAvatarView.Mood.OFFLINE_CONFUSED, 1850L)

    /** Gesto simpático de "shhh" con la manita cerca de la boca al silenciar. */
    fun playShushMute() = playTransientMood(NexiAvatarView.Mood.SHUSH_MUTE, 1050L)

    /** Mareo divertido con ojos en espiral @ @ tras sacudirlo rápido. */
    fun playDizzy() {
        val avatar = avatarView ?: return
        playTransientMood(NexiAvatarView.Mood.DIZZY, 1650L) {
            avatar.triggerShake()
        }
    }

    /**
     * Celebración alegre con salto elástico y chispas al completar una acción.
     */
    fun playJoyfulHop() {
        playTransientMood(NexiAvatarView.Mood.HAPPY, 1150L, hopAmp = 6.4f)
    }

    /**
     * Animación de aterrizaje continuo al volver del diálogo a la burbuja flotante.
     * Garantiza despertar fresco (sin siesta) y un rebote amigable.
     */
    fun playLandingBounce(celebrate: Boolean = false) {
        val avatar = avatarView ?: return
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        isDragging = false
        refreshTimeOfDayMode()

        avatar.startAnimationLoop()
        avatar.setMood(NexiAvatarView.Mood.HAPPY)
        avatar.triggerHop(
            amplitude = if (celebrate) 6.2f else 4.2f,
            duration = if (celebrate) 0.46f else 0.36f
        )

        transientResetRunnable = Runnable {
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, if (celebrate) 950L else 520L)
    }

    /**
     * Reacción visual de alerta o error de conexión.
     */
    fun playAlertReaction() {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        cancelSleepTimer()
        isThinking = false
        isSpeaking = false
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        avatar.setMood(NexiAvatarView.Mood.ALERT)
        avatar.triggerShake()

        transientResetRunnable = Runnable {
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, 1600L)
    }

    /**
     * Interacción física cuando el usuario arrastra la burbuja flotante por pantalla.
     * Detecta sacudidas rápidas de lado a lado para activar mareo divertido (DIZZY).
     */
    fun onDragMove(dx: Float, dy: Float) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        isDragging = true
        cancelSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }

        val now = SystemClock.uptimeMillis()
        if (abs(dx) > 14f) {
            val dir = if (dx > 0f) 1 else -1
            if (now - lastShakeUptimeMs > 700L) {
                shakeFlipCount = 0
            } else if (lastShakeDir != 0 && dir != lastShakeDir) {
                shakeFlipCount++
                if (shakeFlipCount >= 4) {
                    pendingDizzyOnRelease = true
                }
            }
            lastShakeDir = dir
            lastShakeUptimeMs = now
        }

        avatar.setMood(if (pendingDizzyOnRelease) NexiAvatarView.Mood.DIZZY else NexiAvatarView.Mood.DRAGGING)
        avatar.setDragMotion(dx, dy)
    }

    fun onDragEnd() {
        val avatar = avatarView ?: return
        if (!isDragging) return
        isDragging = false
        val shouldBeDizzy = pendingDizzyOnRelease
        pendingDizzyOnRelease = false
        shakeFlipCount = 0
        lastShakeDir = 0

        if (shouldBeDizzy) {
            playDizzy()
            return
        }

        avatar.setMood(NexiAvatarView.Mood.HAPPY)
        avatar.triggerHop(amplitude = 3.6f, duration = 0.34f)
        transientResetRunnable?.let { handler.removeCallbacks(it) }
        transientResetRunnable = Runnable {
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, 550L)
    }

    /**
     * Despedida juguetona agitando la manita cuando el usuario presiona cerrar (X).
     */
    fun playFarewellWave() {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        avatar.setMood(NexiAvatarView.Mood.FAREWELL)
    }

    /**
     * Reacción en tiempo real mientras el usuario desliza el panel hacia abajo con el dedo.
     */
    fun onSheetSlide(progress: Float) {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        cancelSleepTimer()
        transientResetRunnable?.let { handler.removeCallbacks(it) }
        if (progress > 0.03f) {
            avatar.setMood(NexiAvatarView.Mood.PULL_DISMISS)
            avatar.setPullDismissProgress(progress)
        } else if (avatar.currentMood == NexiAvatarView.Mood.PULL_DISMISS) {
            avatar.setMood(NexiAvatarView.Mood.IDLE)
            scheduleSleepTimer()
        }
    }

    /**
     * Si el usuario empezó a deslizar hacia abajo pero se arrepintió y soltó arriba:
     * Nexi hace un pequeño salto de alegría por quedarse.
     */
    fun onSheetSlideCancelled() {
        val avatar = avatarView ?: return
        if (avatar.currentMood != NexiAvatarView.Mood.PULL_DISMISS) return
        avatar.setPullDismissProgress(0f)
        playJoyfulHop()
    }

    /**
     * Reacción divertida de privacidad ("¡ups, aquí no me meto! 🙈") al entrar a Mensajes.
     */
    fun playShyPrivacyHide() {
        val avatar = avatarView ?: return
        if (!avatar.isLoopRunning()) avatar.startAnimationLoop()
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        isDragging = false
        avatar.setMood(NexiAvatarView.Mood.SHY_HIDE)
    }

    /**
     * Reaparición alegre saludando ("¡Volví!") al salir de Mensajes u otra pestaña privada.
     */
    fun playPeekReturn() {
        val avatar = avatarView ?: return
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        isDragging = false

        avatar.startAnimationLoop()
        avatar.setMood(NexiAvatarView.Mood.HAPPY)
        avatar.triggerHop(amplitude = 5.6f, duration = 0.42f)

        transientResetRunnable = Runnable {
            if (!isThinking && !isListening && !isSpeaking && !isDragging) {
                avatar.setMood(NexiAvatarView.Mood.IDLE)
                avatar.triggerWave(1.3f)
                scheduleSleepTimer()
            }
        }
        handler.postDelayed(transientResetRunnable!!, 520L)
    }

    private fun scheduleSleepTimer() {
        cancelSleepTimer()
        if (isThinking || isListening || isSpeaking || isDragging) return
        sleepRunnable = Runnable {
            val avatar = avatarView ?: return@Runnable
            if (!avatar.isAttachedToWindow || isThinking || isListening || isSpeaking || isDragging) {
                return@Runnable
            }
            if (avatar.currentMood == NexiAvatarView.Mood.IDLE) {
                avatar.setMood(NexiAvatarView.Mood.SLEEPING)
            }
        }
        handler.postDelayed(sleepRunnable!!, effectiveSleepTimeoutMs())
    }

    private fun cancelSleepTimer() {
        sleepRunnable?.let { handler.removeCallbacks(it) }
        sleepRunnable = null
    }

    private fun cancelTimers() {
        cancelSleepTimer()
        typingIdleRunnable?.let { handler.removeCallbacks(it) }
        typingIdleRunnable = null
        transientResetRunnable?.let { handler.removeCallbacks(it) }
        transientResetRunnable = null
    }

    fun stop() {
        cancelTimers()
        isThinking = false
        isListening = false
        isSpeaking = false
        isDragging = false
        avatarView?.stopAnimationLoop()
    }
}
