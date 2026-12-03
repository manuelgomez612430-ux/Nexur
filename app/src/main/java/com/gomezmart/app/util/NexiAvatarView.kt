package com.gomezmart.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Vista personalizada de Nexi renderizada a 60/120fps con Canvas y física orgánica.
 *
 * Mantiene el diseño icónico de Nexi (cápsula blanca, diadema y auriculares morados,
 * antena con gema dorada, visor tech oscuro y ojos cian) con animación independiente
 * por partes (ojos, parpadeo, mirada aleatoria con paralaje 2.5D, boca animada,
 * manitas flotantes, chispas de pensamiento y partículas "zZ" al dormir).
 */
class NexiAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mood {
        IDLE,           // Despierto, flotación suave, parpadeo y miradas aleatorias
        TYPING_WATCH,   // Atento mirando hacia abajo mientras el usuario escribe
        LISTENING,      // Escuchando voz por micrófono con ondas reactivas
        THINKING,       // Procesando con IA: pose pensativa y antena con chispas
        RESEARCHING,    // Investigando producto en línea: lupa animada, escaneo en visor y señal
        SPEAKING,       // Respondiendo: boca animada y gestos con las manos
        HAPPY,          // Celebración alegre con salto y chispas
        SURPRISE,       // Despertar o toque inesperado
        ALERT,          // Aviso importante o error de conexión
        SLEEPING,       // Cuerpo quieto reposado; solo las "zZ" flotan hacia arriba
        DRAGGING,           // Arrastrado por pantalla con inclinación física
        FAREWELL,           // Despedida divertida agitando la mano al presionar cerrar (X)
        PULL_DISMISS,       // Reacción en vivo cuando el usuario desliza el panel hacia abajo
        SHY_HIDE,           // "Privacidad / ¡aquí no me meto!" tapándose los ojitos al entrar a Mensajes
        MONEY_HAPPY,        // Ojos $ $ dorados celebrando cobro / check-in
        SPARKLE_CLEAN,      // Destellos celestes de habitación limpia / impecable
        WORRIED_CLOCK,      // Nervioso atento por salida vencida urgente
        CROWN_CELEBRATION,  // Coronita dorada y chispas por hotel al 100%
        DIZZY,              // Ojos en espiral @ @ al sacudirlo rápido
        GIGGLE,             // Cosquillas alegres por toques rápidos seguidos
        WINK,               // Guiño cómplice con un solo ojo
        OFFLINE_CONFUSED,   // Ojos O o + "?" flotando cuando no hay internet
        SHUSH_MUTE          // Manita cerca de la boca ("shhh") al activar Silencio
    }

    // Modo noche (después de las 10 PM o antes de las 6 AM): parpadeo más sereno y brillo nocturno
    var isNightMode: Boolean = false

    // Estado actual
    var currentMood: Mood = Mood.IDLE
        private set

    var onMoodChanged: ((Mood) -> Unit)? = null

    private var isLoopActive = false
    private var lastFrameMs = 0L
    private var elapsedSec = 0f

    // Cinemática suave del cuerpo (interpolada en cada frame)
    private var bodyOffsetY = 0f
    private var bodyOffsetX = 0f
    private var bodyRotation = 0f
    private var bodyScaleX = 1f
    private var bodyScaleY = 1f

    // Metas de orientación / paralaje facial 2.5D (-1..1)
    private var targetLookX = 0f
    private var targetLookY = 0f
    private var currentLookX = 0f
    private var currentLookY = 0f

    // Parpadeo natural (0 = abierto, 1 = cerrado)
    private var blinkAmount = 0f
    private var isBlinking = false
    private var blinkPhase = 0f
    private var nextBlinkAtSec = 2.5f
    private var pendingDoubleBlink = false

    // Miradas aleatorias en IDLE
    private var nextGlanceAtSec = 3.0f
    private var glanceHoldUntilSec = 0f

    // Saludo y guiño espontáneos en IDLE
    private var waveRemainingSec = 0f
    private var nextWaveAtSec = 16.0f
    private var winkRemainingSec = 0f
    private var nextWinkAtSec = 11.0f

    // Impulsos transitorios (salto, asentimiento, sacudida, pulso suave al cambiar de ánimo)
    private var hopTimerSec = 0f
    private var hopDurationSec = 0.45f
    private var hopAmplitude = 0f
    private var shakeTimerSec = 0f
    private var nodTimerSec = 0f
    private var transitionBeatSec = 0f

    // Transición fluida entre animaciones (evita cortes abruptos en 1ms)
    private var previousMood: Mood = Mood.IDLE
    private var moodTransitionProgress = 1f
    private var useFaceTransitionBlink = false

    // Cinemática suave de manitas (interpoladas continuamente entre poses)
    private var leftHandX = 13f
    private var leftHandY = 44.5f
    private var rightHandX = 51f
    private var rightHandY = 43.5f
    private var shyHideBlend = 0f

    // Pesos de aparición/desaparición suave (crossfade 0..1) de efectos y accesorios
    private var researchBlend = 0f
    private var warmSparklesBlend = 0f
    private var cleanSparklesBlend = 0f
    private var listeningWavesBlend = 0f
    private var sleepZBlend = 0f
    private var crownBlend = 0f
    private var dizzyBlend = 0f
    private var questionMarkBlend = 0f

    // Interpolación suave de antena y colores (evita parpadeos bruscos al cambiar de estado)
    private var currentGemRadius = 3.8f
    private var currentGemGlowAlpha = 0f
    private var currentEyeColor = Color.parseColor("#22D3EE")
    private var currentMouthColor = Color.parseColor("#38BDF8")
    private var currentGemColor = Color.parseColor("#F59E0B")
    private var currentGemGlowColor = Color.parseColor("#FDE68A")

    // Reactividad al audio del micrófono (0..1)
    private var targetVoiceLevel = 0f
    private var smoothVoiceLevel = 0f

    // Inclinación durante arrastre
    private var dragTargetTilt = 0f
    private var dragLookX = 0f
    private var dragLookY = 0f

    // Progreso de deslizamiento para cerrar el panel (0..1)
    private var pullDismissProgress = 0f

    // Partículas "z" para modo SLEEPING (solo ellas se mueven al dormir)
    private data class SleepZParticle(var phase: Float, val speed: Float, val xOffset: Float, val size: Float)
    private val sleepParticles = listOf(
        SleepZParticle(0.00f, 0.34f, 0.0f, 5.2f),
        SleepZParticle(0.33f, 0.34f, 2.2f, 4.3f),
        SleepZParticle(0.66f, 0.34f, -1.2f, 3.6f)
    )

    // Pinceles reutilizados (cero asignaciones en onDraw)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6D28D9")
        style = Paint.Style.FILL
    }
    private val headbandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6D28D9")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val antennaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7C3AED")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val gemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val gemGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FDE68A")
        style = Paint.Style.FILL
    }
    private val gemHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FEF3C7")
        style = Paint.Style.FILL
    }
    private val earPurplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7C3AED")
        style = Paint.Style.FILL
    }
    private val earAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val bodyWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val bodyShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EEF2FF")
        style = Paint.Style.FILL
    }
    private val bodyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        style = Paint.Style.STROKE
    }
    private val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL
    }
    private val visorShinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E293B")
        style = Paint.Style.FILL
    }
    private val cheekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F472B6")
        style = Paint.Style.FILL
    }
    private val eyeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eyeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val eyeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#67E8F9")
        style = Paint.Style.FILL
    }
    private val eyeSparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val mouthStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val mouthFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE")
        style = Paint.Style.FILL
    }
    private val sleepZPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A855F7")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val waveRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8B5CF6")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val lensFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }
    private val lensStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7C3AED")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val lensGlintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val scanBeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }

    // Objetos geométricos reutilizados
    private val tmpRect = RectF()
    private val tmpPath = Path()

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!isLoopActive || !isAttachedToWindow || visibility != VISIBLE) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
            lastFrameMs = now
            stepSimulation(dt)
            invalidate()
            postOnAnimation(this)
        }
    }

    /** true si alguien detuvo el bucle a propósito: entonces no se reactiva solo al volver a mostrarse. */
    private var stoppedByCaller = false

    /** Respeta "Quitar animaciones" del sistema (escala de animación en 0). */
    private fun systemAnimationsEnabled(): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            android.animation.ValueAnimator.areAnimatorsEnabled()
        } else true

    fun startAnimationLoop() {
        stoppedByCaller = false
        if (isLoopActive) return
        if (!systemAnimationsEnabled()) {
            invalidate()
            return
        }
        isLoopActive = true
        lastFrameMs = SystemClock.uptimeMillis()
        if (isAttachedToWindow && visibility == VISIBLE) {
            removeCallbacks(frameRunnable)
            postOnAnimation(frameRunnable)
        }
    }

    fun stopAnimationLoop() {
        stoppedByCaller = true
        isLoopActive = false
        removeCallbacks(frameRunnable)
    }

    fun isLoopRunning(): Boolean = isLoopActive

    fun setMood(mood: Mood) {
        if (currentMood == mood) return
        val prev = currentMood
        previousMood = prev
        currentMood = mood
        moodTransitionProgress = 0f
        useFaceTransitionBlink = mood != Mood.DRAGGING &&
            mood != Mood.PULL_DISMISS &&
            prev != Mood.DRAGGING &&
            prev != Mood.PULL_DISMISS

        if (mood != Mood.IDLE) {
            waveRemainingSec = 0f
        }
        var triggeredImpulse = false
        when (mood) {
            Mood.SLEEPING -> {
                targetLookX = 0f
                targetLookY = 0.2f
                isBlinking = false
                blinkAmount = 0f
                hopTimerSec = 0f
                shakeTimerSec = 0f
                nodTimerSec = 0f
                triggeredImpulse = true
            }
            Mood.TYPING_WATCH -> {
                targetLookY = 0.72f
            }
            Mood.LISTENING -> {
                targetLookX = 0f
                targetLookY = -0.05f
                targetVoiceLevel = 0.2f
            }
            Mood.THINKING -> {
                targetLookX = 0.65f
                targetLookY = -0.65f
            }
            Mood.RESEARCHING -> {
                targetLookX = 0.45f
                targetLookY = 0.22f
            }
            Mood.SPEAKING -> {
                targetLookX = 0f
                targetLookY = 0f
                if (prev == Mood.SLEEPING || prev == Mood.THINKING || prev == Mood.RESEARCHING) {
                    triggerNod()
                    triggeredImpulse = true
                }
            }
            Mood.HAPPY -> {
                targetLookX = 0f
                targetLookY = -0.1f
                triggerHop(amplitude = 6.2f, duration = 0.48f)
                triggeredImpulse = true
            }
            Mood.SURPRISE -> {
                targetLookX = 0f
                targetLookY = -0.1f
                triggerHop(amplitude = if (prev == Mood.SLEEPING) 6.5f else 4.2f, duration = 0.38f)
                triggeredImpulse = true
            }
            Mood.ALERT -> {
                targetLookX = 0f
                targetLookY = 0f
                triggerShake()
                triggeredImpulse = true
            }
            Mood.IDLE -> {
                targetLookX = 0f
                targetLookY = 0f
                nextGlanceAtSec = elapsedSec + Random.nextFloat() * 2.5f + 2.0f
                nextBlinkAtSec = elapsedSec + Random.nextFloat() * 2.0f + 1.4f
                nextWaveAtSec = elapsedSec + Random.nextFloat() * 14f + 16f
            }
            Mood.DRAGGING -> {
                isBlinking = false
                blinkAmount = 0f
                triggeredImpulse = true
            }
            Mood.FAREWELL -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0.25f
                targetLookY = -0.15f
                triggerHop(amplitude = 4.6f, duration = 0.34f)
                triggeredImpulse = true
            }
            Mood.PULL_DISMISS -> {
                isBlinking = false
                blinkAmount = 0f
                triggeredImpulse = true
            }
            Mood.SHY_HIDE -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = -0.6f
                targetLookY = -0.2f
                triggerHop(amplitude = 4.2f, duration = 0.28f)
            }
            Mood.MONEY_HAPPY, Mood.CROWN_CELEBRATION -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0f
                targetLookY = -0.1f
                triggerHop(amplitude = 6.5f, duration = 0.48f)
            }
            Mood.SPARKLE_CLEAN -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0.15f
                targetLookY = -0.1f
                triggerHop(amplitude = 4.8f, duration = 0.40f)
            }
            Mood.WORRIED_CLOCK -> {
                isBlinking = false
                blinkAmount = 0f
                triggerShake()
            }
            Mood.DIZZY -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0f
                targetLookY = 0f
            }
            Mood.GIGGLE -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0f
                targetLookY = -0.15f
                // Limpiamos cualquier salto/sacudida previa para que la risita sea limpia y fluida
                hopTimerSec = 0f
                shakeTimerSec = 0f
                nodTimerSec = 0f
            }
            Mood.WINK -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0.22f
                targetLookY = -0.05f
            }
            Mood.OFFLINE_CONFUSED -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0.3f
                targetLookY = -0.35f
                triggerShake() // sacudida breve al fallar
            }
            Mood.SHUSH_MUTE -> {
                isBlinking = false
                blinkAmount = 0f
                targetLookX = 0f
                targetLookY = 0.05f
                triggerNod()
                triggeredImpulse = true
            }
        }
        if (!triggeredImpulse) {
            // Pulso corporal sutil y orgánico que enlaza una pose con la siguiente
            transitionBeatSec = 0.32f
        }
        if (isLoopActive && isAttachedToWindow && visibility == VISIBLE) {
            invalidate()
        }
        onMoodChanged?.invoke(mood)
    }

    fun triggerHop(amplitude: Float = 5.5f, duration: Float = 0.44f) {
        hopAmplitude = amplitude
        hopDurationSec = duration
        hopTimerSec = duration
    }

    fun triggerNod() {
        nodTimerSec = 0.36f
    }

    fun triggerShake() {
        shakeTimerSec = 0.46f
    }

    fun triggerWave(durationSec: Float = 1.6f) {
        if (currentMood == Mood.IDLE) {
            waveRemainingSec = durationSec
        }
    }

    fun setLookTarget(x: Float, y: Float) {
        targetLookX = x.coerceIn(-1f, 1f)
        targetLookY = y.coerceIn(-1f, 1f)
    }

    fun setVoiceLevel(normalized: Float) {
        targetVoiceLevel = normalized.coerceIn(0f, 1f)
    }

    fun setDragMotion(dx: Float, dy: Float) {
        dragTargetTilt = (dx * 0.42f).coerceIn(-16f, 16f)
        dragLookX = (dx / 18f).coerceIn(-1f, 1f)
        dragLookY = (dy / 18f).coerceIn(-0.8f, 0.8f)
    }

    fun setPullDismissProgress(progress: Float) {
        pullDismissProgress = progress.coerceIn(0f, 1f)
        if (currentMood == Mood.PULL_DISMISS) {
            targetLookX = sin(elapsedSec * 7f) * 0.25f * pullDismissProgress
            targetLookY = (0.35f + pullDismissProgress * 0.55f).coerceAtMost(0.95f)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Nexi siempre está vivo: al mostrarse empieza a animarse solo, aunque la pantalla no lo pida
        // (salvo que se haya detenido a propósito o el sistema tenga las animaciones desactivadas).
        if (!isLoopActive && !stoppedByCaller && systemAnimationsEnabled()) {
            isLoopActive = true
        }
        if (isLoopActive && visibility == VISIBLE) {
            lastFrameMs = SystemClock.uptimeMillis()
            removeCallbacks(frameRunnable)
            postOnAnimation(frameRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frameRunnable)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isLoopActive && isAttachedToWindow) {
            lastFrameMs = SystemClock.uptimeMillis()
            removeCallbacks(frameRunnable)
            postOnAnimation(frameRunnable)
        } else if (visibility != VISIBLE) {
            removeCallbacks(frameRunnable)
        }
    }

    private fun lerp(current: Float, target: Float, rate: Float, dt: Float): Float {
        val factor = 1f - kotlin.math.exp((-rate * dt).toDouble()).toFloat()
        return current + (target - current) * factor
    }

    private fun blendColor(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(from) + ((Color.alpha(to) - Color.alpha(from)) * f)).toInt().coerceIn(0, 255)
        val r = (Color.red(from) + ((Color.red(to) - Color.red(from)) * f)).toInt().coerceIn(0, 255)
        val g = (Color.green(from) + ((Color.green(to) - Color.green(from)) * f)).toInt().coerceIn(0, 255)
        val b = (Color.blue(from) + ((Color.blue(to) - Color.blue(from)) * f)).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    private fun stepSimulation(dt: Float) {
        elapsedSec += dt

        // Progreso de transición fluida entre estados (0 -> 1 en ~0.34s)
        if (moodTransitionProgress < 1f) {
            moodTransitionProgress = (moodTransitionProgress + dt / 0.34f).coerceAtMost(1f)
            if (moodTransitionProgress >= 1f) {
                previousMood = currentMood
                useFaceTransitionBlink = false
            }
        }

        // 1. Parpadeo natural (en todos los estados despiertos excepto dormido/sorpresa/feliz)
        val allowBlink = currentMood == Mood.IDLE ||
            currentMood == Mood.TYPING_WATCH ||
            currentMood == Mood.LISTENING ||
            currentMood == Mood.SPEAKING ||
            currentMood == Mood.THINKING ||
            currentMood == Mood.RESEARCHING

        if (!allowBlink) {
            isBlinking = false
            blinkAmount = lerp(blinkAmount, 0f, 20f, dt)
        } else {
            if (!isBlinking && elapsedSec >= nextBlinkAtSec) {
                isBlinking = true
                blinkPhase = 0f
                pendingDoubleBlink = !pendingDoubleBlink && Random.nextInt(100) < 28
            }
            if (isBlinking) {
                val blinkDuration = if (isNightMode) 0.20f else 0.14f
                blinkPhase += dt / blinkDuration
                if (blinkPhase >= 1f) {
                    isBlinking = false
                    blinkAmount = 0f
                    val baseDelay = if (isNightMode) 3.4f else 2.2f
                    nextBlinkAtSec = if (pendingDoubleBlink) {
                        elapsedSec + 0.11f
                    } else {
                        elapsedSec + Random.nextFloat() * 2.8f + baseDelay
                    }
                } else {
                    blinkAmount = sin(blinkPhase * PI.toFloat())
                }
            } else {
                blinkAmount = 0f
            }
        }

        // 2. Comportamiento autónomo en IDLE: miradas aleatorias + saludo y guiño ocasional
        if (currentMood == Mood.IDLE) {
            if (elapsedSec >= nextGlanceAtSec) {
                val angleChoice = Random.nextInt(7)
                when (angleChoice) {
                    0 -> { targetLookX = -0.85f; targetLookY = -0.15f }
                    1 -> { targetLookX = 0.85f; targetLookY = -0.15f }
                    2 -> { targetLookX = -0.7f; targetLookY = -0.55f }
                    3 -> { targetLookX = 0.7f; targetLookY = -0.55f }
                    4 -> { targetLookX = -0.55f; targetLookY = 0.45f }
                    5 -> { targetLookX = 0.55f; targetLookY = 0.45f }
                    else -> { targetLookX = 0f; targetLookY = -0.45f }
                }
                glanceHoldUntilSec = elapsedSec + Random.nextFloat() * 1.1f + 0.85f
                nextGlanceAtSec = glanceHoldUntilSec + Random.nextFloat() * 2.6f + 1.6f
            } else if (glanceHoldUntilSec > 0f && elapsedSec >= glanceHoldUntilSec) {
                targetLookX = 0f
                targetLookY = 0f
                glanceHoldUntilSec = 0f
            }

            if (waveRemainingSec > 0f) {
                waveRemainingSec = (waveRemainingSec - dt).coerceAtLeast(0f)
            } else if (elapsedSec >= nextWaveAtSec) {
                waveRemainingSec = 1.6f
                nextWaveAtSec = elapsedSec + Random.nextFloat() * 18f + 18f
            }

            if (winkRemainingSec > 0f) {
                winkRemainingSec = (winkRemainingSec - dt).coerceAtLeast(0f)
            } else if (elapsedSec >= nextWinkAtSec && waveRemainingSec <= 0f) {
                winkRemainingSec = 0.52f
                nextWinkAtSec = elapsedSec + Random.nextFloat() * 10f + 9f
            }
        } else {
            winkRemainingSec = 0f
        }

        // 3. Mirada dinámica en THINKING, RESEARCHING y WORRIED_CLOCK
        if (currentMood == Mood.THINKING) {
            targetLookX = sin(elapsedSec * 2.1f) * 0.75f
            targetLookY = -0.58f + cos(elapsedSec * 1.4f) * 0.14f
        } else if (currentMood == Mood.RESEARCHING) {
            // Mirada enfocada escaneando suavemente de lado a lado siguiendo la lupa
            targetLookX = sin(elapsedSec * 2.0f) * 0.72f
            targetLookY = 0.24f + cos(elapsedSec * 1.3f) * 0.14f
        } else if (currentMood == Mood.WORRIED_CLOCK) {
            targetLookX = sin(elapsedSec * 7.5f) * 0.8f
            targetLookY = -0.1f
        } else if (currentMood == Mood.DRAGGING) {
            targetLookX = dragLookX
            targetLookY = dragLookY
            dragTargetTilt = lerp(dragTargetTilt, 0f, 6f, dt)
        }

        // Suavizar mirada actual con inercia orgánica
        val lookSpeed = if (currentMood == Mood.TYPING_WATCH || currentMood == Mood.DRAGGING) 12f else 7.2f
        currentLookX = lerp(currentLookX, targetLookX, lookSpeed, dt)
        currentLookY = lerp(currentLookY, targetLookY, lookSpeed, dt)

        // Suavizar nivel de voz
        smoothVoiceLevel = lerp(smoothVoiceLevel, if (currentMood == Mood.LISTENING) targetVoiceLevel else 0f, 14f, dt)

        // 4. Cinemática del cuerpo según estado
        var desiredY = 0f
        var desiredX = 0f
        var desiredRot = 0f
        var desiredScaleX = 1f
        var desiredScaleY = 1f

        when (currentMood) {
            Mood.SLEEPING -> {
                // QUIETO AL DORMIR: el cuerpo descansa abajo sin flotar ni moverse;
                // únicamente las partículas "zZ" se animan subiendo.
                desiredY = 3.2f
                desiredX = 0f
                desiredRot = 0f
                desiredScaleX = 1f
                desiredScaleY = 1f

                for (p in sleepParticles) {
                    p.phase = (p.phase + dt * p.speed) % 1f
                }
            }
            Mood.IDLE -> {
                val floatSpeed = if (isNightMode) 1.75f else 2.3f
                val floatAmp = if (isNightMode) 1.9f else 2.5f
                val floatWave = sin(elapsedSec * floatSpeed)
                desiredY = floatWave * floatAmp
                desiredX = currentLookX * 1.2f
                desiredRot = currentLookX * 4.5f + if (waveRemainingSec > 0f) sin(elapsedSec * 10f) * 4.5f else 0f
                val breath = (1f - floatWave) * 0.014f
                desiredScaleX = 1f + breath
                desiredScaleY = 1f + breath
            }
            Mood.TYPING_WATCH -> {
                val subtleFloat = sin(elapsedSec * 2.8f) * 1.2f
                desiredY = 1.6f + subtleFloat
                desiredX = currentLookX * 1.6f
                desiredRot = currentLookX * 6.5f
                desiredScaleX = 1.015f
                desiredScaleY = 0.99f
            }
            Mood.LISTENING -> {
                val pulse = smoothVoiceLevel * 0.06f
                desiredY = sin(elapsedSec * 3.2f) * 1.6f - smoothVoiceLevel * 1.4f
                desiredX = 0f
                desiredRot = -5.5f + sin(elapsedSec * 2.4f) * 2.0f
                desiredScaleX = 1.02f + pulse
                desiredScaleY = 1.02f + pulse
            }
            Mood.THINKING -> {
                val orbit = sin(elapsedSec * 3.1f)
                desiredY = -1.2f + cos(elapsedSec * 2.6f) * 2.2f
                desiredX = orbit * 1.5f
                desiredRot = orbit * 7.5f
                desiredScaleX = 1f
                desiredScaleY = 1f
            }
            Mood.RESEARCHING -> {
                // Inclinación curiosa de investigador siguiendo la lupa con suavidad
                val scan = sin(elapsedSec * 2.0f)
                desiredY = -0.6f + sin(elapsedSec * 2.5f) * 1.5f
                desiredX = scan * 1.6f
                desiredRot = scan * 6.0f
                desiredScaleX = 1.015f
                desiredScaleY = 0.995f
            }
            Mood.SPEAKING -> {
                val talkBounce = abs(sin(elapsedSec * 7.2f))
                desiredY = -talkBounce * 2.1f + sin(elapsedSec * 2.5f) * 0.9f
                desiredX = sin(elapsedSec * 2.2f) * 0.8f
                desiredRot = sin(elapsedSec * 3.6f) * 4.2f
                desiredScaleX = 1.01f + talkBounce * 0.025f
                desiredScaleY = 1.01f + talkBounce * 0.03f
            }
            Mood.HAPPY -> {
                desiredY = -abs(sin(elapsedSec * 6.5f)) * 2.4f
                desiredRot = sin(elapsedSec * 8f) * 5.5f
                desiredScaleX = 1.03f
                desiredScaleY = 1.03f
            }
            Mood.SURPRISE -> {
                desiredY = -1.2f
                desiredRot = 0f
                desiredScaleX = 1.04f
                desiredScaleY = 1.04f
            }
            Mood.ALERT -> {
                desiredY = sin(elapsedSec * 4.2f) * 1.2f
                desiredRot = 0f
            }
            Mood.DRAGGING -> {
                desiredY = -1.0f
                desiredRot = dragTargetTilt
                desiredScaleX = 0.97f
                desiredScaleY = 1.04f
            }
            Mood.FAREWELL -> {
                // Despedida alegre: balanceo simpático diciendo "¡chao!"
                desiredY = -abs(sin(elapsedSec * 9f)) * 2.2f
                desiredRot = sin(elapsedSec * 14f) * 8.5f
                desiredScaleX = 1.03f
                desiredScaleY = 1.03f
            }
            Mood.PULL_DISMISS -> {
                // Reacción divertida en vivo al deslizar el panel hacia abajo:
                // inercia hacia arriba (como bajando en tobogán) + balanceo juguetón
                val p = pullDismissProgress
                desiredY = -p * 4.8f
                desiredX = sin(elapsedSec * 11f) * (1.2f * p)
                desiredRot = sin(elapsedSec * 10f) * (5f + 9f * p)
                desiredScaleX = 1f - p * 0.08f
                desiredScaleY = 1f + p * 0.11f
            }
            Mood.SHY_HIDE -> {
                // Pequeño encogimiento coqueto y balanceo apenado de "¡ups, privacidad!"
                desiredY = 1.2f
                desiredRot = -10f + sin(elapsedSec * 18f) * 4.5f
                desiredScaleX = 0.96f
                desiredScaleY = 0.96f
            }
            Mood.MONEY_HAPPY, Mood.CROWN_CELEBRATION -> {
                desiredY = -abs(sin(elapsedSec * 7.5f)) * 2.8f
                desiredRot = sin(elapsedSec * 9f) * 6.5f
                desiredScaleX = 1.04f
                desiredScaleY = 1.04f
            }
            Mood.SPARKLE_CLEAN -> {
                desiredY = sin(elapsedSec * 4.0f) * 2.0f
                desiredRot = 5.5f + sin(elapsedSec * 5f) * 3.0f
                desiredScaleX = 1.02f
                desiredScaleY = 1.02f
            }
            Mood.WORRIED_CLOCK -> {
                desiredY = sin(elapsedSec * 10f) * 1.2f
                desiredX = sin(elapsedSec * 14f) * 1.1f
                desiredRot = sin(elapsedSec * 11f) * 5.0f
            }
            Mood.DIZZY -> {
                // Balanceo circular mareado
                desiredX = cos(elapsedSec * 9f) * 2.8f
                desiredY = sin(elapsedSec * 9f) * 1.8f
                desiredRot = sin(elapsedSec * 8f) * 13f
            }
            Mood.GIGGLE -> {
                // Risita suave y juguetona por cosquillas (sin choques ni temblor brusco)
                val bounce = abs(sin(elapsedSec * 12.5f))
                desiredY = -bounce * 2.4f
                desiredX = sin(elapsedSec * 14.5f) * 1.15f
                desiredRot = sin(elapsedSec * 14.5f) * 7.0f
                desiredScaleX = 1.045f - bounce * 0.03f
                desiredScaleY = 0.965f + bounce * 0.075f
            }
            Mood.WINK -> {
                desiredY = sin(elapsedSec * 2.5f) * 1.6f
                desiredRot = 7.5f
                desiredScaleX = 1.02f
                desiredScaleY = 1.02f
            }
            Mood.OFFLINE_CONFUSED -> {
                desiredY = sin(elapsedSec * 2.4f) * 1.4f
                desiredRot = -11.5f
            }
            Mood.SHUSH_MUTE -> {
                desiredY = 1.0f + sin(elapsedSec * 2.0f) * 0.9f
                desiredRot = -4.0f
                desiredScaleX = 0.98f
                desiredScaleY = 0.98f
            }
        }

        // Impulso de salto elástico (squash & stretch)
        if (hopTimerSec > 0f) {
            hopTimerSec = (hopTimerSec - dt).coerceAtLeast(0f)
            val progress = 1f - (hopTimerSec / hopDurationSec)
            val arc = sin(progress * PI.toFloat())
            desiredY -= arc * hopAmplitude
            val stretch = sin(progress * 2f * PI.toFloat()) * 0.09f
            desiredScaleX -= stretch * 0.6f
            desiredScaleY += stretch
        }

        // Impulso de asentimiento rápido
        if (nodTimerSec > 0f) {
            nodTimerSec = (nodTimerSec - dt).coerceAtLeast(0f)
            val p = 1f - (nodTimerSec / 0.36f)
            desiredY += sin(p * PI.toFloat()) * 2.6f
            desiredRot += sin(p * PI.toFloat()) * 4.0f
        }

        // Impulso de sacudida en alerta/error
        if (shakeTimerSec > 0f) {
            shakeTimerSec = (shakeTimerSec - dt).coerceAtLeast(0f)
            val decay = shakeTimerSec / 0.46f
            desiredX += sin(elapsedSec * 36f) * 3.4f * decay
            desiredRot += sin(elapsedSec * 36f) * 8.5f * decay
        }

        // Pulso suave de anticipación y respiro al cambiar de expresión
        if (transitionBeatSec > 0f) {
            transitionBeatSec = (transitionBeatSec - dt).coerceAtLeast(0f)
            val p = 1f - (transitionBeatSec / 0.32f)
            val dip = sin(p * PI.toFloat())
            val wave = sin(p * 2f * PI.toFloat())
            desiredY += dip * 1.35f
            desiredScaleX += wave * 0.032f
            desiredScaleY -= wave * 0.032f
        }

        val interpSpeed = when (currentMood) {
            Mood.SLEEPING -> 5.5f
            Mood.DRAGGING, Mood.PULL_DISMISS -> 14f
            else -> 8.5f
        }
        bodyOffsetY = lerp(bodyOffsetY, desiredY, interpSpeed, dt)
        bodyOffsetX = lerp(bodyOffsetX, desiredX, interpSpeed, dt)
        bodyRotation = lerp(bodyRotation, desiredRot, interpSpeed, dt)
        bodyScaleX = lerp(bodyScaleX, desiredScaleX, interpSpeed, dt)
        bodyScaleY = lerp(bodyScaleY, desiredScaleY, interpSpeed, dt)

        // 5. Cinemática suave de manitas (nunca se teletransportan entre animaciones)
        var targetLeftX = 13f
        var targetLeftY = 44.5f
        var targetRightX = 51f
        var targetRightY = 43.5f

        when (currentMood) {
            Mood.SLEEPING -> {
                targetLeftX = 14f; targetLeftY = 45.5f
                targetRightX = 50f; targetRightY = 45.5f
            }
            Mood.IDLE, Mood.WINK -> {
                targetLeftY = 44.5f + sin(elapsedSec * 2.3f - 0.8f) * 1.4f
                if (waveRemainingSec > 0f) {
                    targetRightX = 53.5f + sin(elapsedSec * 16f) * 2.2f
                    targetRightY = 27.5f + cos(elapsedSec * 16f) * 1.4f
                } else {
                    targetRightY = 43.5f + sin(elapsedSec * 2.3f - 0.4f) * 1.5f
                }
            }
            Mood.TYPING_WATCH -> {
                targetLeftX = 16.5f; targetLeftY = 45.5f + sin(elapsedSec * 5f) * 0.7f
                targetRightX = 47.5f; targetRightY = 45.5f + cos(elapsedSec * 5f) * 0.7f
            }
            Mood.LISTENING -> {
                val v = smoothVoiceLevel * 2.2f
                targetLeftX = 11.5f; targetLeftY = 41.5f - v
                targetRightX = 52.5f; targetRightY = 41.5f - v
            }
            Mood.THINKING -> {
                targetLeftX = 13f; targetLeftY = 45f + sin(elapsedSec * 2.5f) * 1.0f
                targetRightX = 43.5f + sin(elapsedSec * 3.5f) * 0.8f
                targetRightY = 41.0f + cos(elapsedSec * 3.5f) * 0.8f
            }
            Mood.RESEARCHING -> {
                // Manita izquierda serena; manita derecha guía suavemente la lupa en arco
                targetLeftX = 14.2f
                targetLeftY = 44.2f + sin(elapsedSec * 2.3f) * 0.8f
                targetRightX = 45.8f + sin(elapsedSec * 2.0f) * 3.4f
                targetRightY = 39.2f + cos(elapsedSec * 2.0f) * 2.0f
            }
            Mood.SPEAKING -> {
                targetLeftX = 12.2f + sin(elapsedSec * 5.2f) * 1.6f
                targetLeftY = 41.0f + sin(elapsedSec * 6.8f) * 3.4f
                targetRightX = 51.8f + cos(elapsedSec * 5.2f) * 1.6f
                targetRightY = 40.5f + cos(elapsedSec * 6.8f) * 3.6f
            }
            Mood.HAPPY, Mood.SURPRISE, Mood.MONEY_HAPPY, Mood.CROWN_CELEBRATION -> {
                val cheer = sin(elapsedSec * 11f) * 2.0f
                targetLeftX = 11.0f; targetLeftY = 30.5f + cheer
                targetRightX = 53.0f; targetRightY = 30.5f - cheer
            }
            Mood.GIGGLE -> {
                val laugh = sin(elapsedSec * 14.5f) * 2.5f
                targetLeftX = 13.5f; targetLeftY = 36.5f + laugh
                targetRightX = 50.5f; targetRightY = 36.5f - laugh
            }
            Mood.SPARKLE_CLEAN -> {
                targetLeftX = 13.0f; targetLeftY = 42.5f
                targetRightX = 53.0f + sin(elapsedSec * 12f) * 1.8f
                targetRightY = 29.0f + cos(elapsedSec * 12f) * 1.4f
            }
            Mood.SHUSH_MUTE -> {
                targetLeftX = 14.0f; targetLeftY = 44.5f
                targetRightX = 33.8f; targetRightY = 39.2f + sin(elapsedSec * 4f) * 0.4f
            }
            Mood.DIZZY -> {
                targetLeftX = 11.5f + cos(elapsedSec * 9f) * 2.0f; targetLeftY = 38.0f
                targetRightX = 52.5f - cos(elapsedSec * 9f) * 2.0f; targetRightY = 38.0f
            }
            Mood.OFFLINE_CONFUSED -> {
                targetLeftX = 13.0f; targetLeftY = 44.0f
                targetRightX = 46.0f; targetRightY = 37.0f
            }
            Mood.ALERT, Mood.WORRIED_CLOCK -> {
                targetLeftX = 12.5f; targetLeftY = 39.5f + sin(elapsedSec * 12f) * 1.2f
                targetRightX = 51.5f; targetRightY = 39.5f - sin(elapsedSec * 12f) * 1.2f
            }
            Mood.DRAGGING -> {
                targetLeftX = 11.5f; targetLeftY = 42f
                targetRightX = 52.5f; targetRightY = 42f
            }
            Mood.FAREWELL -> {
                targetLeftX = 13f; targetLeftY = 44.5f
                targetRightX = 53.5f + sin(elapsedSec * 22f) * 3.0f
                targetRightY = 25.5f + cos(elapsedSec * 22f) * 1.8f
            }
            Mood.PULL_DISMISS -> {
                val p = pullDismissProgress
                val wave = sin(elapsedSec * 18f) * (2.2f * p)
                targetLeftX = 11.5f - p * 1.2f
                targetLeftY = 42f - p * 14.5f + wave
                targetRightX = 52.5f + p * 1.2f
                targetRightY = 42f - p * 14.5f - wave
            }
            Mood.SHY_HIDE -> {
                val wiggle = sin(elapsedSec * 12f) * 0.65f
                targetLeftX = 25.2f + wiggle; targetLeftY = 31.2f
                targetRightX = 38.8f - wiggle; targetRightY = 31.2f
            }
        }

        val handSpeed = if (currentMood == Mood.FAREWELL || currentMood == Mood.GIGGLE || currentMood == Mood.PULL_DISMISS) 15f else 9.5f
        leftHandX = lerp(leftHandX, targetLeftX, handSpeed, dt)
        leftHandY = lerp(leftHandY, targetLeftY, handSpeed, dt)
        rightHandX = lerp(rightHandX, targetRightX, handSpeed, dt)
        rightHandY = lerp(rightHandY, targetRightY, handSpeed, dt)
        shyHideBlend = lerp(shyHideBlend, if (currentMood == Mood.SHY_HIDE) 1f else 0f, 10f, dt)

        // 6. Crossfade suave de efectos, lupa y colores (cero aparición/desaparición instantánea)
        val effectRate = 7.5f
        researchBlend = lerp(researchBlend, if (currentMood == Mood.RESEARCHING) 1f else 0f, effectRate, dt)
        warmSparklesBlend = lerp(
            warmSparklesBlend,
            if (currentMood == Mood.THINKING || currentMood == Mood.HAPPY || currentMood == Mood.MONEY_HAPPY || currentMood == Mood.CROWN_CELEBRATION) 1f else 0f,
            effectRate,
            dt
        )
        cleanSparklesBlend = lerp(cleanSparklesBlend, if (currentMood == Mood.SPARKLE_CLEAN) 1f else 0f, effectRate, dt)
        listeningWavesBlend = lerp(listeningWavesBlend, if (currentMood == Mood.LISTENING) 1f else 0f, effectRate, dt)
        sleepZBlend = lerp(sleepZBlend, if (currentMood == Mood.SLEEPING) 1f else 0f, effectRate, dt)
        crownBlend = lerp(crownBlend, if (currentMood == Mood.CROWN_CELEBRATION) 1f else 0f, effectRate, dt)
        dizzyBlend = lerp(dizzyBlend, if (currentMood == Mood.DIZZY) 1f else 0f, effectRate, dt)
        questionMarkBlend = lerp(questionMarkBlend, if (currentMood == Mood.OFFLINE_CONFUSED) 1f else 0f, effectRate, dt)

        val targetGemRadius = when (currentMood) {
            Mood.SLEEPING -> 3.1f
            Mood.THINKING, Mood.MONEY_HAPPY, Mood.CROWN_CELEBRATION -> 4.0f + sin(elapsedSec * 9f) * 0.55f
            Mood.RESEARCHING -> 4.0f + sin(elapsedSec * 7.5f) * 0.45f
            Mood.LISTENING -> 3.9f + smoothVoiceLevel * 1.1f
            Mood.ALERT, Mood.WORRIED_CLOCK -> 4.0f + sin(elapsedSec * 13f) * 0.5f
            else -> 3.8f
        }
        currentGemRadius = lerp(currentGemRadius, targetGemRadius, 9f, dt)

        val showGlow = currentMood == Mood.THINKING || currentMood == Mood.RESEARCHING ||
            currentMood == Mood.LISTENING || currentMood == Mood.HAPPY ||
            currentMood == Mood.ALERT || currentMood == Mood.WORRIED_CLOCK ||
            currentMood == Mood.MONEY_HAPPY || currentMood == Mood.SPARKLE_CLEAN ||
            currentMood == Mood.CROWN_CELEBRATION || (isNightMode && currentMood != Mood.SLEEPING)
        val targetGlowAlpha = if (!showGlow) {
            0f
        } else if (isNightMode && currentMood == Mood.IDLE) {
            0.28f + 0.18f * abs(sin(elapsedSec * 2.2f))
        } else {
            0.35f + 0.35f * abs(sin(elapsedSec * 6f))
        }
        currentGemGlowAlpha = lerp(currentGemGlowAlpha, targetGlowAlpha, 8f, dt)

        val colorFactor = (1f - kotlin.math.exp((-9.5f * dt).toDouble()).toFloat())
        val targetEyeColor = when (currentMood) {
            Mood.ALERT, Mood.WORRIED_CLOCK -> Color.parseColor("#FBBF24")
            Mood.MONEY_HAPPY -> Color.parseColor("#34D399")
            Mood.CROWN_CELEBRATION -> Color.parseColor("#FDE047")
            Mood.RESEARCHING -> Color.parseColor("#38BDF8")
            Mood.SLEEPING -> Color.parseColor("#06B6D4")
            else -> Color.parseColor("#22D3EE")
        }
        val targetMouthColor = if (currentMood == Mood.ALERT) Color.parseColor("#FBBF24") else Color.parseColor("#38BDF8")
        val targetGemColor = when (currentMood) {
            Mood.SLEEPING, Mood.SHUSH_MUTE -> Color.parseColor("#D97706")
            Mood.ALERT, Mood.WORRIED_CLOCK -> Color.parseColor("#EF4444")
            Mood.SPARKLE_CLEAN, Mood.RESEARCHING -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#F59E0B")
        }
        val targetGemGlowColor = when (currentMood) {
            Mood.ALERT, Mood.WORRIED_CLOCK -> Color.parseColor("#FCA5A5")
            Mood.LISTENING -> Color.parseColor("#C4B5FD")
            Mood.SPARKLE_CLEAN, Mood.RESEARCHING -> Color.parseColor("#BAE6FD")
            else -> Color.parseColor("#FDE68A")
        }
        currentEyeColor = blendColor(currentEyeColor, targetEyeColor, colorFactor)
        currentMouthColor = blendColor(currentMouthColor, targetMouthColor, colorFactor)
        currentGemColor = blendColor(currentGemColor, targetGemColor, colorFactor)
        currentGemGlowColor = blendColor(currentGemGlowColor, targetGemGlowColor, colorFactor)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Espacio virtual 64x64 centrado con margen para evitar recortes al saltar
        val scale = minOf(w, h) / 68f
        val offsetX = (w - 64f * scale) / 2f
        val offsetY = (h - 64f * scale) / 2f

        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale)

        // 1. SOMBRA EN EL SUELO (FÍSICA INVERSA DESACOPLADA)
        drawFloorShadow(canvas)

        // 2. ONDAS DE ESCUCHA DETRÁS DEL CUERPO (CON CROSSFADE SUAVE)
        if (listeningWavesBlend > 0.01f) {
            drawListeningWaves(canvas, listeningWavesBlend)
        }

        // 3. CUERPO COMPLETO CON TRANSFORMACIONES ORGÁNICAS
        canvas.save()
        canvas.translate(bodyOffsetX, bodyOffsetY)
        canvas.rotate(bodyRotation, 32f, 32f)
        canvas.scale(bodyScaleX, bodyScaleY, 32f, 34f)

        drawHeadbandAndAntenna(canvas)
        drawHeadphones(canvas)
        drawBodyCapsule(canvas)
        drawFaceVisor(canvas)
        drawHands(canvas)

        canvas.restore()

        // 4. EFECTOS SUPERIORES CON CROSSFADE SUAVE (NUNCA CORTAN EN 1MS)
        if (sleepZBlend > 0.01f) drawSleepZParticles(canvas, sleepZBlend)
        if (warmSparklesBlend > 0.01f) drawSparkles(canvas, cyanClean = false, alphaScale = warmSparklesBlend)
        if (cleanSparklesBlend > 0.01f) drawSparkles(canvas, cyanClean = true, alphaScale = cleanSparklesBlend)
        if (crownBlend > 0.01f) drawCrown(canvas, crownBlend)
        if (dizzyBlend > 0.01f) drawDizzyStars(canvas, dizzyBlend)
        if (questionMarkBlend > 0.01f) drawQuestionMark(canvas, questionMarkBlend)

        canvas.restore()
    }

    private fun drawFloorShadow(canvas: Canvas) {
        // Sombra interior compacta, difusa y sutil con física inversa
        val heightFactor = ((-bodyOffsetY) / 9f).coerceIn(-0.35f, 1f)
        val shadowScale = (1.0f - heightFactor * 0.28f).coerceIn(0.65f, 1.12f)
        val baseAlpha = (0.14f - heightFactor * 0.06f).coerceIn(0.05f, 0.18f)

        // Halo exterior muy suave
        shadowPaint.alpha = (baseAlpha * 0.55f * 255).toInt()
        val outerRx = 10.6f * shadowScale
        val outerRy = 2.2f * shadowScale
        tmpRect.set(32f - outerRx, 55.6f - outerRy, 32f + outerRx, 55.6f + outerRy)
        canvas.drawOval(tmpRect, shadowPaint)

        // Núcleo interior pequeño y natural
        shadowPaint.alpha = (baseAlpha * 255).toInt()
        val innerRx = 7.4f * shadowScale
        val innerRy = 1.4f * shadowScale
        tmpRect.set(32f - innerRx, 55.6f - innerRy, 32f + innerRx, 55.6f + innerRy)
        canvas.drawOval(tmpRect, shadowPaint)
    }

    private fun drawListeningWaves(canvas: Canvas, alphaScale: Float = 1f) {
        val pulse = (elapsedSec * 1.8f) % 1f
        val extra = smoothVoiceLevel * 4.5f
        val alpha = ((1f - pulse) * (0.45f + smoothVoiceLevel * 0.45f) * 255 * alphaScale).toInt().coerceIn(0, 220)
        waveRingPaint.strokeWidth = 1.6f
        waveRingPaint.alpha = alpha
        waveRingPaint.color = Color.parseColor("#8B5CF6")

        val expand = pulse * 6.5f + extra
        // Arco izquierdo
        tmpRect.set(3f - expand, 21f - expand * 0.4f, 13f, 41f + expand * 0.4f)
        canvas.drawArc(tmpRect, 125f, 110f, false, waveRingPaint)
        // Arco derecho
        tmpRect.set(51f, 21f - expand * 0.4f, 61f + expand, 41f + expand * 0.4f)
        canvas.drawArc(tmpRect, -55f, 110f, false, waveRingPaint)
    }

    private fun drawHeadbandAndAntenna(canvas: Canvas) {
        // Diadema
        headbandPaint.strokeWidth = 3.4f
        tmpPath.reset()
        tmpPath.moveTo(16f, 28f)
        tmpPath.cubicTo(16f, 14f, 48f, 14f, 48f, 28f)
        canvas.drawPath(tmpPath, headbandPaint)

        // Antena con leve flexión inercial
        val tipSway = (-bodyRotation * 0.18f + sin(elapsedSec * 3.4f) * 0.5f) * (1f - sleepZBlend)
        val tipX = 32f + tipSway
        val tipY = 7f

        antennaPaint.strokeWidth = 2.4f
        canvas.drawLine(32f, 15.5f, tipX, tipY, antennaPaint)

        // Ondas de búsqueda en línea desde la antena en RESEARCHING (con fade suave)
        if (researchBlend > 0.01f) {
            drawResearchSignals(canvas, tipX, tipY, researchBlend)
        }

        // Halo y gema con color, radio y brillo interpolados suavemente
        if (currentGemGlowAlpha > 0.01f) {
            gemGlowPaint.color = currentGemGlowColor
            gemGlowPaint.alpha = (currentGemGlowAlpha * 255).toInt().coerceIn(0, 255)
            canvas.drawCircle(tipX, tipY, currentGemRadius + 2.5f, gemGlowPaint)
        }

        gemPaint.color = currentGemColor
        canvas.drawCircle(tipX, tipY, currentGemRadius, gemPaint)

        val highlightAlpha = ((1f - sleepZBlend) * 255).toInt().coerceIn(0, 255)
        if (highlightAlpha > 4) {
            gemHighlightPaint.alpha = highlightAlpha
            canvas.drawCircle(tipX + 0.8f, tipY - 0.9f, 1.3f, gemHighlightPaint)
        }
    }

    /** Ondas de búsqueda en línea emitidas desde la antena cuando Nexi está investigando. */
    private fun drawResearchSignals(canvas: Canvas, tipX: Float, tipY: Float, alphaScale: Float) {
        waveRingPaint.color = Color.parseColor("#38BDF8")
        waveRingPaint.strokeWidth = 1.3f
        for (i in 0 until 2) {
            val phase = (elapsedSec * 1.15f + i * 0.5f) % 1f
            val r = 4.2f + phase * 6.5f
            val fade = sin(phase * PI.toFloat()).coerceIn(0f, 1f)
            waveRingPaint.alpha = (fade * alphaScale * 210).toInt().coerceIn(0, 210)
            tmpRect.set(tipX - r, tipY - r, tipX + r, tipY + r)
            canvas.drawArc(tmpRect, -145f, 110f, false, waveRingPaint)
        }
    }

    private fun drawHeadphones(canvas: Canvas) {
        val earGlow = currentMood == Mood.LISTENING || currentMood == Mood.RESEARCHING
        earAccentPaint.color = when {
            currentMood == Mood.SHUSH_MUTE -> Color.parseColor("#94A3B8")
            earGlow && sin(elapsedSec * 9f) > 0f -> Color.parseColor("#38BDF8")
            else -> Color.parseColor("#F59E0B")
        }

        // Auricular izquierdo
        tmpRect.set(8.2f, 24f, 17f, 38f)
        canvas.drawRoundRect(tmpRect, 3.2f, 3.2f, earPurplePaint)
        tmpRect.set(10f, 28f, 12.2f, 34f)
        canvas.drawRoundRect(tmpRect, 1.1f, 1.1f, earAccentPaint)

        // Auricular derecho
        tmpRect.set(47f, 24f, 55.8f, 38f)
        canvas.drawRoundRect(tmpRect, 3.2f, 3.2f, earPurplePaint)
        tmpRect.set(51.8f, 28f, 54f, 34f)
        canvas.drawRoundRect(tmpRect, 1.1f, 1.1f, earAccentPaint)
    }

    private fun drawBodyCapsule(canvas: Canvas) {
        // Cápsula blanca principal
        tmpRect.set(15f, 15.5f, 49f, 49f)
        canvas.drawRoundRect(tmpRect, 16.5f, 16.5f, bodyWhitePaint)

        // Sombra inferior suave
        canvas.save()
        tmpPath.reset()
        tmpPath.addRoundRect(tmpRect, 16.5f, 16.5f, Path.Direction.CW)
        canvas.clipPath(tmpPath)
        tmpRect.set(14f, 39f, 50f, 52f)
        canvas.drawOval(tmpRect, bodyShadowPaint)
        canvas.restore()

        // Contorno sutil
        bodyStrokePaint.strokeWidth = 0.8f
        tmpRect.set(15f, 15.5f, 49f, 49f)
        canvas.drawRoundRect(tmpRect, 16.5f, 16.5f, bodyStrokePaint)
    }

    private fun drawFaceVisor(canvas: Canvas) {
        // Paralaje 2.5D sutil del visor según la mirada
        val visorShiftX = currentLookX * 1.4f
        val visorShiftY = currentLookY * 1.0f

        canvas.save()
        canvas.translate(visorShiftX, visorShiftY)

        // Pantalla visor oscura
        tmpRect.set(19f, 22f, 45f, 41f)
        canvas.drawRoundRect(tmpRect, 9.5f, 9.5f, visorPaint)

        // Reflejo superior del visor
        tmpRect.set(20.5f, 23.2f, 43.5f, 27.6f)
        canvas.drawRoundRect(tmpRect, 3.5f, 3.5f, visorShinePaint)

        // Haz de escaneo sutil dentro del visor durante RESEARCHING
        if (researchBlend > 0.01f) {
            canvas.save()
            tmpPath.reset()
            tmpRect.set(19f, 22f, 45f, 41f)
            tmpPath.addRoundRect(tmpRect, 9.5f, 9.5f, Path.Direction.CW)
            canvas.clipPath(tmpPath)

            val scanX = 32f + sin(elapsedSec * 2.0f) * 10.5f
            scanBeamPaint.alpha = (researchBlend * 48).toInt().coerceIn(0, 64)
            tmpRect.set(scanX - 2.6f, 22f, scanX + 2.6f, 41f)
            canvas.drawRect(tmpRect, scanBeamPaint)
            scanBeamPaint.alpha = (researchBlend * 115).toInt().coerceIn(0, 140)
            tmpRect.set(scanX - 0.65f, 22f, scanX + 0.65f, 41f)
            canvas.drawRect(tmpRect, scanBeamPaint)
            canvas.restore()
        }

        // Mejillas rosadas
        val cheekAlpha = if (currentMood == Mood.HAPPY || currentMood == Mood.SHY_HIDE || currentMood == Mood.GIGGLE) 248 else if (currentMood == Mood.SLEEPING) 170 else 200
        cheekPaint.alpha = cheekAlpha
        val cheekRadius = if (currentMood == Mood.SHY_HIDE || currentMood == Mood.GIGGLE) 2.1f else 1.55f
        val cheekX = currentLookX * 0.8f
        val cheekY = currentLookY * 0.5f
        canvas.drawCircle(21.6f + cheekX, 35.6f + cheekY, cheekRadius, cheekPaint)
        canvas.drawCircle(42.4f + cheekX, 35.6f + cheekY, cheekRadius, cheekPaint)

        // Desplazamiento independiente de ojos dentro del visor
        val eyeX = currentLookX * 2.5f
        val eyeY = currentLookY * 2.0f

        // Transición facial fluida con micro-parpadeo orgánico: evita el corte seco en 1ms
        val faceMood: Mood
        val faceScaleY: Float
        if (useFaceTransitionBlink && moodTransitionProgress < 1f) {
            val swapPoint = 0.44f
            if (moodTransitionProgress < swapPoint) {
                faceMood = previousMood
                val u = moodTransitionProgress / swapPoint
                val easeIn = u * u
                faceScaleY = (1f - easeIn * 0.86f).coerceIn(0.14f, 1f)
            } else {
                faceMood = currentMood
                val u = (moodTransitionProgress - swapPoint) / (1f - swapPoint)
                val inv = 1f - u
                val easeOut = 1f - inv * inv * inv
                // Ligero rebote elástico al abrir la nueva expresión
                val bloom = sin(u * PI.toFloat()) * 0.06f
                faceScaleY = (0.14f + easeOut * 0.86f + bloom).coerceIn(0.14f, 1.06f)
            }
        } else {
            faceMood = currentMood
            faceScaleY = 1f
        }

        val eyeCenterY = 30.8f + eyeY
        canvas.save()
        if (faceScaleY != 1f) {
            canvas.scale(1f + (1f - faceScaleY) * 0.08f, faceScaleY, 32f + eyeX, eyeCenterY)
        }
        drawEyes(canvas, eyeX, eyeY, faceMood)
        canvas.restore()

        val mouthCenterY = 36.2f + eyeY * 0.45f
        val mouthScaleY = if (faceScaleY < 1f) (0.45f + faceScaleY * 0.55f) else faceScaleY
        canvas.save()
        if (mouthScaleY != 1f) {
            canvas.scale(1f, mouthScaleY, 32f + eyeX * 0.55f, mouthCenterY)
        }
        drawMouth(canvas, eyeX * 0.55f, eyeY * 0.45f, faceMood)
        canvas.restore()

        canvas.restore()
    }

    private fun drawEyes(canvas: Canvas, dx: Float, dy: Float, mood: Mood) {
        val leftX = 27f + dx
        val rightX = 37f + dx
        val centerY = 30.8f + dy

        eyeStrokePaint.color = currentEyeColor
        eyeFillPaint.color = currentEyeColor

        when {
            mood == Mood.SLEEPING -> {
                // Ojos cerrados relajados (arcos suaves hacia abajo)
                eyeStrokePaint.strokeWidth = 2.4f
                tmpPath.reset()
                tmpPath.moveTo(leftX - 3f, centerY - 0.5f)
                tmpPath.cubicTo(leftX - 1.5f, centerY + 2.4f, leftX + 1.5f, centerY + 2.4f, leftX + 3f, centerY - 0.5f)
                canvas.drawPath(tmpPath, eyeStrokePaint)

                tmpPath.reset()
                tmpPath.moveTo(rightX - 3f, centerY - 0.5f)
                tmpPath.cubicTo(rightX - 1.5f, centerY + 2.4f, rightX + 1.5f, centerY + 2.4f, rightX + 3f, centerY - 0.5f)
                canvas.drawPath(tmpPath, eyeStrokePaint)
            }

            mood == Mood.HAPPY || mood == Mood.FAREWELL ||
                mood == Mood.CROWN_CELEBRATION || mood == Mood.GIGGLE -> {
                // Ojos felices en arco pronunciado (^ ^)
                eyeStrokePaint.strokeWidth = 2.8f
                tmpPath.reset()
                tmpPath.moveTo(leftX - 3.2f, centerY + 1.4f)
                tmpPath.cubicTo(leftX - 1.5f, centerY - 2.8f, leftX + 1.5f, centerY - 2.8f, leftX + 3.2f, centerY + 1.4f)
                canvas.drawPath(tmpPath, eyeStrokePaint)

                tmpPath.reset()
                tmpPath.moveTo(rightX - 3.2f, centerY + 1.4f)
                tmpPath.cubicTo(rightX - 1.5f, centerY - 2.8f, rightX + 1.5f, centerY - 2.8f, rightX + 3.2f, centerY + 1.4f)
                canvas.drawPath(tmpPath, eyeStrokePaint)
            }

            mood == Mood.WINK || mood == Mood.SPARKLE_CLEAN ||
                (mood == Mood.IDLE && winkRemainingSec > 0f) -> {
                // Guiño cómplice: ojo izquierdo abierto brillante + ojo derecho en arco feliz
                tmpRect.set(leftX - 2.55f, centerY - 2.8f, leftX + 2.55f, centerY + 2.8f)
                canvas.drawRoundRect(tmpRect, 2.0f, 2.0f, eyeFillPaint)
                canvas.drawCircle(leftX + 0.6f, centerY - 1.1f, 0.9f, eyeSparklePaint)

                eyeStrokePaint.strokeWidth = 2.7f
                tmpPath.reset()
                tmpPath.moveTo(rightX - 3.0f, centerY + 1.2f)
                tmpPath.cubicTo(rightX - 1.4f, centerY - 2.4f, rightX + 1.4f, centerY - 2.4f, rightX + 3.0f, centerY + 1.2f)
                canvas.drawPath(tmpPath, eyeStrokePaint)
            }

            mood == Mood.MONEY_HAPPY -> {
                // Ojos "$" brillantes (cobro / check-in exitoso)
                drawDollarEye(canvas, leftX, centerY)
                drawDollarEye(canvas, rightX, centerY)
            }

            mood == Mood.DIZZY -> {
                // Ojos en espiral girando (@ @)
                drawSpiralEye(canvas, leftX, centerY, elapsedSec * 9f)
                drawSpiralEye(canvas, rightX, centerY, -elapsedSec * 9f)
            }

            mood == Mood.OFFLINE_CONFUSED -> {
                // Un ojo grande y otro pequeñito (O o)
                canvas.drawCircle(leftX, centerY, 3.2f, eyeFillPaint)
                canvas.drawCircle(leftX - 0.8f, centerY - 1.0f, 1.0f, eyeSparklePaint)
                canvas.drawCircle(rightX, centerY + 0.3f, 1.9f, eyeFillPaint)
                canvas.drawCircle(rightX - 0.4f, centerY - 0.4f, 0.65f, eyeSparklePaint)
            }

            mood == Mood.SURPRISE -> {
                canvas.drawCircle(leftX, centerY, 3.0f, eyeFillPaint)
                canvas.drawCircle(rightX, centerY, 3.0f, eyeFillPaint)
                canvas.drawCircle(leftX - 0.9f, centerY - 1.0f, 1.05f, eyeSparklePaint)
                canvas.drawCircle(rightX - 0.9f, centerY - 1.0f, 1.05f, eyeSparklePaint)
            }

            mood == Mood.PULL_DISMISS -> {
                val r = 2.5f + pullDismissProgress * 0.85f
                canvas.drawCircle(leftX, centerY, r, eyeFillPaint)
                canvas.drawCircle(rightX, centerY, r, eyeFillPaint)
                canvas.drawCircle(leftX - 0.7f, centerY - 0.8f, 1.0f, eyeSparklePaint)
                canvas.drawCircle(rightX - 0.7f, centerY - 0.8f, 1.0f, eyeSparklePaint)
            }

            mood == Mood.SHY_HIDE -> {
                eyeStrokePaint.strokeWidth = 2.5f
                tmpPath.reset()
                tmpPath.moveTo(leftX - 2.6f, centerY - 2.1f)
                tmpPath.lineTo(leftX + 1.8f, centerY)
                tmpPath.lineTo(leftX - 2.6f, centerY + 2.1f)
                canvas.drawPath(tmpPath, eyeStrokePaint)

                tmpPath.reset()
                tmpPath.moveTo(rightX + 2.6f, centerY - 2.1f)
                tmpPath.lineTo(rightX - 1.8f, centerY)
                tmpPath.lineTo(rightX + 2.6f, centerY + 2.1f)
                canvas.drawPath(tmpPath, eyeStrokePaint)
            }

            mood == Mood.ALERT || mood == Mood.WORRIED_CLOCK -> {
                val h = 2.6f * (1f - blinkAmount * 0.85f)
                tmpRect.set(leftX - 2.4f, centerY - h, leftX + 2.4f, centerY + h)
                canvas.drawRoundRect(tmpRect, 1.8f, 1.8f, eyeFillPaint)
                tmpRect.set(rightX - 2.4f, centerY - h, rightX + 2.4f, centerY + h)
                canvas.drawRoundRect(tmpRect, 1.8f, 1.8f, eyeFillPaint)
                canvas.drawCircle(leftX - 0.7f, centerY - 0.9f, 0.8f, eyeSparklePaint)
                canvas.drawCircle(rightX - 0.7f, centerY - 0.9f, 0.8f, eyeSparklePaint)
            }

            mood == Mood.THINKING -> {
                val openH = (2.4f * (1f - blinkAmount * 0.88f)).coerceAtLeast(0.45f)
                tmpRect.set(leftX - 2.6f, centerY - openH * 0.85f, leftX + 2.6f, centerY + openH)
                canvas.drawRoundRect(tmpRect, 1.9f, 1.9f, eyeFillPaint)
                tmpRect.set(rightX - 2.6f, centerY - openH, rightX + 2.6f, centerY + openH)
                canvas.drawRoundRect(tmpRect, 1.9f, 1.9f, eyeFillPaint)
                if (blinkAmount < 0.5f) {
                    canvas.drawCircle(leftX + 0.6f, centerY - 0.7f, 0.85f, eyeSparklePaint)
                    canvas.drawCircle(rightX + 0.6f, centerY - 0.7f, 0.85f, eyeSparklePaint)
                }
            }

            mood == Mood.RESEARCHING -> {
                // Ojos curiosos y concentrados inspeccionando de cerca (uno ligeramente más abierto)
                val openH = (2.75f * (1f - blinkAmount * 0.88f)).coerceAtLeast(0.45f)
                if (blinkAmount < 0.4f) {
                    eyeGlowPaint.alpha = 70
                    canvas.drawCircle(leftX, centerY, 3.6f, eyeGlowPaint)
                    canvas.drawCircle(rightX, centerY, 3.9f, eyeGlowPaint)
                }
                tmpRect.set(leftX - 2.5f, centerY - openH * 0.92f, leftX + 2.5f, centerY + openH * 0.92f)
                canvas.drawRoundRect(tmpRect, 2.0f, 2.0f, eyeFillPaint)

                tmpRect.set(rightX - 2.75f, centerY - openH * 1.06f, rightX + 2.75f, centerY + openH * 1.06f)
                canvas.drawRoundRect(tmpRect, 2.2f, 2.2f, eyeFillPaint)

                if (blinkAmount < 0.45f) {
                    val sparkX = 0.7f * (if (currentLookX < -0.2f) -1f else 1f)
                    canvas.drawCircle(leftX + sparkX * 0.6f, centerY - openH * 0.35f, 0.9f, eyeSparklePaint)
                    canvas.drawCircle(rightX + sparkX * 0.6f, centerY - openH * 0.42f, 1.05f, eyeSparklePaint)
                }
            }

            else -> {
                val baseH = when (mood) {
                    Mood.LISTENING -> 3.0f + smoothVoiceLevel * 0.55f
                    Mood.TYPING_WATCH -> 2.7f
                    Mood.SPEAKING -> 2.85f
                    Mood.SHUSH_MUTE -> 2.35f
                    else -> 2.75f
                }
                val openH = (baseH * (1f - blinkAmount * 0.90f)).coerceAtLeast(0.45f)
                val halfW = if (blinkAmount > 0.65f) 3.1f else 2.55f

                if (blinkAmount < 0.4f) {
                    eyeGlowPaint.alpha = 55
                    canvas.drawCircle(leftX, centerY, halfW + 1.1f, eyeGlowPaint)
                    canvas.drawCircle(rightX, centerY, halfW + 1.1f, eyeGlowPaint)
                }

                tmpRect.set(leftX - halfW, centerY - openH, leftX + halfW, centerY + openH)
                canvas.drawRoundRect(tmpRect, 2.0f, 2.0f, eyeFillPaint)

                tmpRect.set(rightX - halfW, centerY - openH, rightX + halfW, centerY + openH)
                canvas.drawRoundRect(tmpRect, 2.0f, 2.0f, eyeFillPaint)

                if (blinkAmount < 0.45f) {
                    val sparkX = 0.75f * (if (currentLookX < -0.3f) -1f else 1f)
                    canvas.drawCircle(leftX + sparkX * 0.6f, centerY - openH * 0.42f, 0.9f, eyeSparklePaint)
                    canvas.drawCircle(rightX + sparkX * 0.6f, centerY - openH * 0.42f, 0.9f, eyeSparklePaint)
                }
            }
        }
    }

    private fun drawDollarEye(canvas: Canvas, cx: Float, cy: Float) {
        eyeStrokePaint.strokeWidth = 1.6f
        canvas.drawLine(cx, cy - 3.3f, cx, cy + 3.3f, eyeStrokePaint)
        tmpPath.reset()
        tmpPath.moveTo(cx + 1.8f, cy - 2.0f)
        tmpPath.cubicTo(cx - 2.0f, cy - 2.5f, cx - 2.0f, cy, cx, cy)
        tmpPath.cubicTo(cx + 2.2f, cy, cx + 2.2f, cy + 2.5f, cx - 1.8f, cy + 2.0f)
        canvas.drawPath(tmpPath, eyeStrokePaint)
    }

    private fun drawSpiralEye(canvas: Canvas, cx: Float, cy: Float, angleOffset: Float) {
        eyeStrokePaint.strokeWidth = 1.5f
        tmpPath.reset()
        val steps = 16
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val angle = angleOffset + t * 3.4f * PI.toFloat()
            val r = 0.5f + t * 2.7f
            val px = cx + cos(angle) * r
            val py = cy + sin(angle) * r
            if (i == 0) tmpPath.moveTo(px, py) else tmpPath.lineTo(px, py)
        }
        canvas.drawPath(tmpPath, eyeStrokePaint)
    }

    private fun drawMouth(canvas: Canvas, dx: Float, dy: Float, mood: Mood) {
        val cx = 32f + dx
        val cy = 36.2f + dy
        mouthStrokePaint.strokeWidth = 1.65f
        mouthStrokePaint.color = currentMouthColor

        when (mood) {
            Mood.SPEAKING -> {
                // Boca hablando: modula suavemente entre abierta y semi-abierta
                val openness = 0.7f + 1.55f * abs(sin(elapsedSec * 12.5f)) * (0.65f + 0.35f * sin(elapsedSec * 4.3f))
                val halfW = 2.1f + 0.6f * abs(cos(elapsedSec * 9.0f))
                tmpRect.set(cx - halfW, cy - openness * 0.55f, cx + halfW, cy + openness * 0.75f)
                canvas.drawRoundRect(tmpRect, 1.5f, 1.5f, mouthFillPaint)
            }
            Mood.SURPRISE -> {
                // Boquita en "o"
                canvas.drawCircle(cx, cy + 0.3f, 1.45f, mouthStrokePaint)
            }
            Mood.PULL_DISMISS -> {
                // Boquita divertida "ooooh!" que crece al deslizar hacia abajo
                val r = 1.05f + pullDismissProgress * 0.85f
                canvas.drawCircle(cx, cy + 0.3f, r, mouthStrokePaint)
            }
            Mood.HAPPY, Mood.FAREWELL, Mood.MONEY_HAPPY, Mood.CROWN_CELEBRATION, Mood.GIGGLE, Mood.SPARKLE_CLEAN -> {
                // Sonrisa amplia alegre
                tmpPath.reset()
                tmpPath.moveTo(cx - 2.6f, cy - 0.3f)
                tmpPath.cubicTo(cx - 1.4f, cy + 2.3f, cx + 1.4f, cy + 2.3f, cx + 2.6f, cy - 0.3f)
                canvas.drawPath(tmpPath, mouthStrokePaint)
            }
            Mood.DIZZY, Mood.OFFLINE_CONFUSED -> {
                // Boquita ondulada confundida/mareada
                tmpPath.reset()
                tmpPath.moveTo(cx - 2.4f, cy + 0.3f)
                tmpPath.cubicTo(cx - 1.0f, cy - 1.2f, cx + 1.0f, cy + 1.8f, cx + 2.4f, cy + 0.1f)
                canvas.drawPath(tmpPath, mouthStrokePaint)
            }
            Mood.SHUSH_MUTE -> {
                // Boquita pequeñita en "o" de silencio ("shhh")
                canvas.drawCircle(cx, cy + 0.2f, 1.05f, mouthStrokePaint)
            }
            Mood.THINKING -> {
                canvas.drawLine(cx - 1.5f, cy + 0.4f, cx + 1.6f, cy - 0.1f, mouthStrokePaint)
            }
            Mood.RESEARCHING -> {
                // Expresión curiosa concentrada al leer etiquetas e investigar
                val pulseR = 1.0f + 0.2f * abs(sin(elapsedSec * 2.4f))
                canvas.drawCircle(cx + 0.3f, cy + 0.25f, pulseR, mouthStrokePaint)
            }
            Mood.ALERT, Mood.WORRIED_CLOCK -> {
                tmpPath.reset()
                tmpPath.moveTo(cx - 2.0f, cy + 1.1f)
                tmpPath.cubicTo(cx - 0.9f, cy - 0.5f, cx + 0.9f, cy - 0.5f, cx + 2.0f, cy + 1.1f)
                canvas.drawPath(tmpPath, mouthStrokePaint)
            }
            Mood.SLEEPING -> {
                // Sonrisa pequeñita en paz
                tmpPath.reset()
                tmpPath.moveTo(cx - 1.1f, cy)
                tmpPath.cubicTo(cx - 0.4f, cy + 0.9f, cx + 0.4f, cy + 0.9f, cx + 1.1f, cy)
                canvas.drawPath(tmpPath, mouthStrokePaint)
            }
            else -> {
                // Sonrisa tierna estándar
                tmpPath.reset()
                tmpPath.moveTo(cx - 1.8f, cy - 0.2f)
                tmpPath.cubicTo(cx - 0.8f, cy + 1.4f, cx + 0.8f, cy + 1.4f, cx + 1.8f, cy - 0.2f)
                canvas.drawPath(tmpPath, mouthStrokePaint)
            }
        }
    }

    private fun drawHands(canvas: Canvas) {
        // Las posiciones de las manitas ya vienen interpoladas en stepSimulation(dt),
        // garantizando transiciones orgánicas sin saltos entre animaciones.
        if (shyHideBlend > 0.02f) {
            // Transición fluida entre manitas redondas y patitas ovaladas tapándose los ojos
            val halfW = 3.0f + shyHideBlend * 1.8f
            val halfH = 3.0f + shyHideBlend * 0.1f
            val tilt = shyHideBlend * 22f
            bodyStrokePaint.strokeWidth = 1.0f + shyHideBlend * 0.2f

            canvas.save()
            canvas.translate(leftHandX, leftHandY)
            canvas.rotate(-tilt)
            tmpRect.set(-halfW, -halfH, halfW, halfH)
            canvas.drawRoundRect(tmpRect, halfH, halfH, bodyWhitePaint)
            canvas.drawRoundRect(tmpRect, halfH, halfH, bodyStrokePaint)
            canvas.restore()

            canvas.save()
            canvas.translate(rightHandX, rightHandY)
            canvas.rotate(tilt)
            tmpRect.set(-halfW, -halfH, halfW, halfH)
            canvas.drawRoundRect(tmpRect, halfH, halfH, bodyWhitePaint)
            canvas.drawRoundRect(tmpRect, halfH, halfH, bodyStrokePaint)
            canvas.restore()
            return
        }

        // Lupa de investigación sostenida por la manita derecha (aparece y desaparece suavemente)
        if (researchBlend > 0.01f) {
            drawMagnifyingGlass(canvas, rightHandX, rightHandY, researchBlend)
        }

        bodyStrokePaint.strokeWidth = 1.0f
        canvas.drawCircle(leftHandX, leftHandY, 3.0f, bodyWhitePaint)
        canvas.drawCircle(leftHandX, leftHandY, 3.0f, bodyStrokePaint)

        canvas.drawCircle(rightHandX, rightHandY, 3.0f, bodyWhitePaint)
        canvas.drawCircle(rightHandX, rightHandY, 3.0f, bodyStrokePaint)
    }

    /** Lupa animada que Nexi mueve suavemente mientras investiga el producto en línea. */
    private fun drawMagnifyingGlass(canvas: Canvas, handX: Float, handY: Float, blend: Float) {
        val lensScale = 0.55f + 0.45f * blend
        val alpha = blend.coerceIn(0f, 1f)
        val swingAngle = -14f + sin(elapsedSec * 2.0f) * 10f

        canvas.save()
        canvas.translate(handX, handY)
        canvas.rotate(swingAngle)
        canvas.scale(lensScale, lensScale)

        // Mango de la lupa conectado a la manita
        lensStrokePaint.color = Color.parseColor("#6D28D9")
        lensStrokePaint.strokeWidth = 2.1f
        lensStrokePaint.alpha = (alpha * 245).toInt()
        canvas.drawLine(0f, 0f, -2.8f, -5.6f, lensStrokePaint)

        val lensCx = -5.2f
        val lensCy = -10.5f
        val lensR = 5.4f

        // Cristal cian traslúcido
        lensFillPaint.color = Color.parseColor("#38BDF8")
        lensFillPaint.alpha = (alpha * 78).toInt()
        canvas.drawCircle(lensCx, lensCy, lensR, lensFillPaint)

        // Aro morado + brillo interior cian
        lensStrokePaint.color = Color.parseColor("#7C3AED")
        lensStrokePaint.strokeWidth = 1.85f
        lensStrokePaint.alpha = (alpha * 250).toInt()
        canvas.drawCircle(lensCx, lensCy, lensR, lensStrokePaint)

        // Reflejo blanco curvo sobre el lente
        lensGlintPaint.strokeWidth = 1.25f
        lensGlintPaint.alpha = (alpha * 220).toInt()
        tmpRect.set(lensCx - 3.3f, lensCy - 3.3f, lensCx + 3.3f, lensCy + 3.3f)
        canvas.drawArc(tmpRect, -145f, 58f, false, lensGlintPaint)

        canvas.restore()
    }

    private fun drawSleepZParticles(canvas: Canvas, alphaScale: Float = 1f) {
        // Solo las "z" flotan suavemente hacia arriba en trayectoria sinusoidal
        for (p in sleepParticles) {
            val t = p.phase // 0..1
            // Aparece suavemente al inicio y se desvanece al subir
            val alphaFrac = when {
                t < 0.2f -> t / 0.2f
                t > 0.7f -> (1f - t) / 0.3f
                else -> 1f
            }.coerceIn(0f, 1f)

            val scaleZ = 0.65f + t * 0.55f
            val x = 44.5f + p.xOffset + sin(t * 2f * PI.toFloat()) * 2.8f + t * 5.5f
            val y = 22.5f - t * 18.5f
            val half = (p.size * scaleZ) * 0.5f

            sleepZPaint.color = Color.parseColor("#A855F7")
            sleepZPaint.alpha = (alphaFrac * alphaScale * 235).toInt().coerceIn(0, 235)
            sleepZPaint.strokeWidth = 1.35f * scaleZ

            tmpPath.reset()
            tmpPath.moveTo(x - half, y - half)
            tmpPath.lineTo(x + half, y - half)
            tmpPath.lineTo(x - half, y + half)
            tmpPath.lineTo(x + half, y + half)
            canvas.drawPath(tmpPath, sleepZPaint)
        }
    }

    private fun drawSparkles(canvas: Canvas, cyanClean: Boolean = false, alphaScale: Float = 1f) {
        val count = 4
        for (i in 0 until count) {
            val phase = (elapsedSec * 1.45f + i * 0.25f) % 1f
            val angle = (i * 1.7f) + elapsedSec * 2.2f
            val dist = 8f + phase * 8f
            val sx = 32f + cos(angle) * dist
            val sy = 10f + sin(angle) * (dist * 0.5f) - phase * 4f
            val alpha = ((1f - phase) * alphaScale * 230).toInt().coerceIn(0, 230)
            val r = (1.6f * (1f - phase * 0.45f)).coerceAtLeast(0.55f)

            sparklePaint.color = if (cyanClean) {
                if (i % 2 == 0) Color.parseColor("#38BDF8") else Color.parseColor("#67E8F9")
            } else {
                if (i % 2 == 0) Color.parseColor("#F59E0B") else Color.parseColor("#A855F7")
            }
            sparklePaint.alpha = alpha
            canvas.drawCircle(sx, sy, r, sparklePaint)
        }
    }

    private fun drawCrown(canvas: Canvas, alphaScale: Float = 1f) {
        // Mini coronita dorada flotando sobre la cabeza (Hotel 100% lleno)
        val hoverY = 6.5f + bodyOffsetY + sin(elapsedSec * 5f) * 1.0f
        sparklePaint.color = Color.parseColor("#F59E0B")
        sparklePaint.alpha = (245 * alphaScale).toInt().coerceIn(0, 245)
        tmpPath.reset()
        tmpPath.moveTo(25.5f, hoverY + 4.5f)
        tmpPath.lineTo(24.5f, hoverY)
        tmpPath.lineTo(28.5f, hoverY + 2.2f)
        tmpPath.lineTo(32f, hoverY - 1.5f)
        tmpPath.lineTo(35.5f, hoverY + 2.2f)
        tmpPath.lineTo(39.5f, hoverY)
        tmpPath.lineTo(38.5f, hoverY + 4.5f)
        tmpPath.close()
        canvas.drawPath(tmpPath, sparklePaint)
    }

    private fun drawDizzyStars(canvas: Canvas, alphaScale: Float = 1f) {
        for (i in 0 until 3) {
            val angle = elapsedSec * 6.5f + i * (2f * PI.toFloat() / 3f)
            val sx = 32f + cos(angle) * 11f
            val sy = 9.5f + sin(angle) * 3.2f
            sparklePaint.color = if (i % 2 == 0) Color.parseColor("#FACC15") else Color.parseColor("#A855F7")
            sparklePaint.alpha = (230 * alphaScale).toInt().coerceIn(0, 230)
            canvas.drawCircle(sx, sy, 1.7f, sparklePaint)
        }
    }

    private fun drawQuestionMark(canvas: Canvas, alphaScale: Float = 1f) {
        val hoverY = 9.5f + sin(elapsedSec * 4.5f) * 1.6f
        sleepZPaint.color = Color.parseColor("#8B5CF6")
        sleepZPaint.alpha = (235 * alphaScale).toInt().coerceIn(0, 235)
        sleepZPaint.strokeWidth = 1.9f
        tmpPath.reset()
        tmpPath.moveTo(45.5f, hoverY)
        tmpPath.cubicTo(45.5f, hoverY - 3.2f, 51f, hoverY - 3.2f, 51f, hoverY)
        tmpPath.cubicTo(51f, hoverY + 2.0f, 48.2f, hoverY + 1.8f, 48.2f, hoverY + 3.8f)
        canvas.drawPath(tmpPath, sleepZPaint)
        sparklePaint.color = Color.parseColor("#8B5CF6")
        sparklePaint.alpha = (235 * alphaScale).toInt().coerceIn(0, 235)
        canvas.drawCircle(48.2f, hoverY + 6.2f, 1.1f, sparklePaint)
    }
}
