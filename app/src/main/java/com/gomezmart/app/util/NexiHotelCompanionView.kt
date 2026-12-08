package com.gomezmart.app.util

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import com.gomezmart.app.databinding.LayoutNexiHotelCompanionBinding
import kotlin.math.abs

/**
 * Componente flotante interactivo de Nexi para el sistema hotelero.
 * Ofrece animaciones físicas reactivas, gestos de arrastre con anclaje a bordes
 * y llamadas al asistente.
 */
class NexiHotelCompanionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding: LayoutNexiHotelCompanionBinding =
        LayoutNexiHotelCompanionBinding.inflate(LayoutInflater.from(context), this, true)

    var onCompanionClicked: (() -> Unit)? = null

    private val characterAnimator = NexiCharacterAnimator(binding.ivNexiAvatar, binding.viewNexiShadow)
    private var bubbleHideRunnable: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var dX = 0f
    private var dY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var isDragging = false
    private var isPausedForDialog = false
    private var isAnimatingSectionHide = false
    private var isBubbleShiftedLeft = false
    private var isSleepingVisual = false
    private var isWakingUpForChat = false
    private var touchedWhileSleeping = false
    private var pendingWakeOpenRunnable: Runnable? = null
    private var anchorAvatarX = -1f
    private var anchorAvatarY = -1f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var persistentEmergencyText: String? = null
    private var persistentEmergencyCount: Int = 0
    private var persistentWarningCount: Int = 0
    private var badgePulseAnimator: AnimatorSet? = null

    init {
        clipChildren = false
        clipToPadding = false
        binding.ivNexiAvatar.onMoodChanged = { mood ->
            handleAvatarMoodChanged(mood)
        }
        setupInteractions()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restorePosition()
        post { restorePosition() }
        startIdleFloatingAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelPendingWakeOpen()
        stopBadgePulse()
        binding.cardNexiAvatar.animate().cancel()
        stopIdleAnimation()
        bubbleHideRunnable?.let { mainHandler.removeCallbacks(it) }
    }

    private fun setupInteractions() {
        binding.cardNexiBubble.setOnClickListener {
            if (isWakingUpForChat) return@setOnClickListener
            restoreAwakeBubbleVisual()
            NexiSoundManager.playPop(context)
            characterAnimator.playJoyfulHop()
            onCompanionClicked?.invoke()
        }

        val avatarTouchListener = OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (isAnimatingSectionHide || isPausedForDialog || isWakingUpForChat) return@OnTouchListener false
                    // Evita que DrawerLayout o ScrollView roben el gesto táctil ("pared invisible")
                    parent?.requestDisallowInterceptTouchEvent(true)
                    this.animate().cancel()
                    // Si había un mensaje flotante abierto, lo cerramos de inmediato para arrastrar solo el avatar exacto
                    val hadShiftedBubble = isBubbleShiftedLeft
                    dismissTextBubbleImmediate()

                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    val startX = if (hadShiftedBubble && anchorAvatarX >= 0f) anchorAvatarX else this.x
                    val startY = if (hadShiftedBubble && anchorAvatarY >= 0f) anchorAvatarY else this.y
                    dX = startX - event.rawX
                    dY = startY - event.rawY
                    isDragging = false

                    touchedWhileSleeping = isSleepingVisual ||
                        binding.ivNexiAvatar.currentMood == NexiAvatarView.Mood.SLEEPING
                    if (touchedWhileSleeping) {
                        // Al tocar mientras duerme: despierta al instante y comienza a recuperar opacidad con rebote suave
                        isSleepingVisual = false
                        binding.cardNexiAvatar.animate().cancel()
                        binding.cardNexiAvatar.animate()
                            .alpha(1f)
                            .scaleX(1.06f)
                            .scaleY(1.06f)
                            .setDuration(WAKE_RESTORE_DURATION_MS)
                            .setInterpolator(OvershootInterpolator(1.35f))
                            .start()
                    }
                    characterAnimator.playTapReaction()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    val diffX = abs(event.rawX - touchDownX)
                    val diffY = abs(event.rawY - touchDownY)
                    if (!isDragging && (diffX > touchSlop || diffY > touchSlop)) {
                        isDragging = true
                        touchedWhileSleeping = false
                        this.animate().cancel()
                        restoreAwakeBubbleVisual()
                        dismissTextBubbleImmediate()
                    }
                    if (isDragging) {
                        val deltaX = event.rawX - lastRawX
                        val deltaY = event.rawY - lastRawY
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                        characterAnimator.onDragMove(deltaX, deltaY)
                        val parentView = parent as? View
                        if (parentView != null && parentView.width > 0 && parentView.height > 0) {
                            val avatarW = getAvatarBoxWidth()
                            val avatarH = getAvatarBoxHeight()
                            val newX = (event.rawX + dX).coerceIn(0f, (parentView.width - avatarW).coerceAtLeast(0f))
                            val newY = (event.rawY + dY).coerceIn(0f, (parentView.height - avatarH).coerceAtLeast(0f))
                            this.x = newX
                            this.y = newY
                            anchorAvatarX = newX
                            anchorAvatarY = newY
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (!isDragging) {
                        val wasSleepingTap = touchedWhileSleeping
                        touchedWhileSleeping = false
                        NexiSoundManager.playPop(context)
                        if (wasSleepingTap) {
                            triggerChainedWakeAndOpenChat()
                        } else {
                            onCompanionClicked?.invoke()
                        }
                    } else {
                        isDragging = false
                        touchedWhileSleeping = false
                        characterAnimator.onDragEnd()
                        snapToNearestEdge()
                    }
                    view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (touchedWhileSleeping) {
                        touchedWhileSleeping = false
                        restoreAwakeBubbleVisual()
                    }
                    if (isDragging) {
                        isDragging = false
                        characterAnimator.onDragEnd()
                        snapToNearestEdge()
                    }
                    true
                }
                else -> false
            }
        }

        binding.cardNexiAvatar.setOnTouchListener(avatarTouchListener)
        binding.layoutNexiAvatarContainer.setOnTouchListener(avatarTouchListener)
        binding.viewNexiStatusDot.setOnTouchListener(avatarTouchListener)
    }

    private fun handleAvatarMoodChanged(mood: NexiAvatarView.Mood) {
        if (mood == NexiAvatarView.Mood.SLEEPING) {
            if (isPausedForDialog || isAnimatingSectionHide || isDragging || isWakingUpForChat || persistentEmergencyCount > 0) return
            if (!isSleepingVisual) {
                isSleepingVisual = true
                binding.cardNexiAvatar.animate().cancel()
                binding.cardNexiAvatar.animate()
                    .alpha(SLEEP_BUBBLE_ALPHA)
                    .scaleX(SLEEP_BUBBLE_SCALE)
                    .scaleY(SLEEP_BUBBLE_SCALE)
                    .setDuration(SLEEP_FADE_DURATION_MS)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .start()
            }
        } else if (isSleepingVisual && !isWakingUpForChat) {
            restoreAwakeBubbleVisual()
        }
    }

    private fun restoreAwakeBubbleVisual() {
        isSleepingVisual = false
        binding.cardNexiAvatar.animate().cancel()
        if (binding.cardNexiAvatar.alpha >= 0.99f &&
            abs(binding.cardNexiAvatar.scaleX - 1f) < 0.01f &&
            abs(binding.cardNexiAvatar.scaleY - 1f) < 0.01f
        ) {
            binding.cardNexiAvatar.alpha = 1f
            binding.cardNexiAvatar.scaleX = 1f
            binding.cardNexiAvatar.scaleY = 1f
            return
        }
        binding.cardNexiAvatar.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(WAKE_RESTORE_DURATION_MS)
            .setInterpolator(OvershootInterpolator(1.2f))
            .start()
    }

    /**
     * Secuencia encadenada y fluida al tocar a Nexi mientras duerme:
     * 1) Nexi despierta con salto de sorpresa y la burbuja recupera 100% de opacidad y escala.
     * 2) En cuanto completa el despertar (~250ms), abre el chat encadenando con el despegue suave.
     */
    private fun triggerChainedWakeAndOpenChat() {
        cancelPendingWakeOpen()
        isWakingUpForChat = true
        isSleepingVisual = false

        binding.cardNexiAvatar.animate().cancel()
        binding.cardNexiAvatar.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(OvershootInterpolator(1.35f))
            .start()

        val openRunnable = Runnable {
            pendingWakeOpenRunnable = null
            val canOpen = isWakingUpForChat && isAttachedToWindow && !isPausedForDialog && !isAnimatingSectionHide
            isWakingUpForChat = false
            if (canOpen) {
                onCompanionClicked?.invoke()
            }
        }
        pendingWakeOpenRunnable = openRunnable
        mainHandler.postDelayed(openRunnable, WAKE_TO_CHAT_CHAIN_DELAY_MS)
    }

    private fun cancelPendingWakeOpen() {
        pendingWakeOpenRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingWakeOpenRunnable = null
        isWakingUpForChat = false
        touchedWhileSleeping = false
    }

    private fun getAvatarBoxWidth(): Float {
        val avatarW = binding.layoutNexiAvatarContainer.width
        val pad = (20 * resources.displayMetrics.density).toInt() // 10dp izquierda + 10dp derecha
        return if (avatarW > 0) (avatarW + pad).toFloat() else (76 * resources.displayMetrics.density)
    }

    private fun getAvatarBoxHeight(): Float {
        val avatarH = binding.layoutNexiAvatarContainer.height
        val pad = (20 * resources.displayMetrics.density).toInt() // 10dp arriba + 10dp abajo
        return if (avatarH > 0) (avatarH + pad).toFloat() else (76 * resources.displayMetrics.density)
    }

    private fun applyViewPosition(targetX: Float, targetY: Float) {
        val lp = layoutParams as? FrameLayout.LayoutParams
        if (lp != null && (lp.gravity == (Gravity.TOP or Gravity.START) || lp.gravity == Gravity.NO_GRAVITY)) {
            lp.leftMargin = targetX.toInt()
            lp.topMargin = targetY.toInt()
            layoutParams = lp
            this.translationX = 0f
            this.translationY = 0f
        } else {
            this.x = targetX
            this.y = targetY
        }
    }

    private fun dismissTextBubbleImmediate() {
        bubbleHideRunnable?.let { mainHandler.removeCallbacks(it) }
        bubbleHideRunnable = null
        binding.cardNexiBubble.animate().cancel()
        if (binding.cardNexiBubble.visibility != View.GONE) {
            binding.cardNexiBubble.visibility = View.GONE
            binding.cardNexiBubble.alpha = 1f
            binding.cardNexiBubble.translationX = 0f
            binding.cardNexiBubble.scaleX = 1f
            binding.cardNexiBubble.scaleY = 1f
        }
        if (isBubbleShiftedLeft) {
            isBubbleShiftedLeft = false
            if (anchorAvatarX >= 0f && anchorAvatarY >= 0f) {
                applyViewPosition(anchorAvatarX, anchorAvatarY)
            }
        }
    }

    private fun updateBubbleOrientation() {
        try {
            val isLeft = isAnchoredOnLeftEdge()
            val bubbleView = binding.cardNexiBubble
            val avatarView = binding.layoutNexiAvatarContainer

            val alreadyLeft = binding.layoutNexiCompanionRoot.indexOfChild(avatarView) == 0
            if ((isLeft && alreadyLeft) || (!isLeft && !alreadyLeft)) {
                return
            }

            binding.layoutNexiCompanionRoot.removeAllViews()
            if (isLeft) {
                val lp = bubbleView.layoutParams as? android.widget.LinearLayout.LayoutParams
                lp?.marginStart = (6 * resources.displayMetrics.density).toInt()
                lp?.marginEnd = 0
                bubbleView.layoutParams = lp

                binding.layoutNexiCompanionRoot.addView(avatarView)
                binding.layoutNexiCompanionRoot.addView(bubbleView)
            } else {
                val lp = bubbleView.layoutParams as? android.widget.LinearLayout.LayoutParams
                lp?.marginStart = 0
                lp?.marginEnd = (6 * resources.displayMetrics.density).toInt()
                bubbleView.layoutParams = lp

                binding.layoutNexiCompanionRoot.addView(bubbleView)
                binding.layoutNexiCompanionRoot.addView(avatarView)
            }
        } catch (_: Exception) {}
    }

    /**
     * Anima el anclaje suave al borde izquierdo o derecho de la pantalla cuando se arrastra.
     * Usa SIEMPRE el ancho real del avatar circular (sin distorsión ni paredes invisibles).
     */
    private fun snapToNearestEdge() {
        val parentView = parent as? View ?: return
        val parentWidth = parentView.width.toFloat()
        val parentHeight = parentView.height.toFloat()
        if (parentWidth <= 0f || parentHeight <= 0f) return

        val avatarW = getAvatarBoxWidth()
        val avatarH = getAvatarBoxHeight()
        val middle = parentWidth / 2f
        val density = resources.displayMetrics.density
        val margin = 8f * density

        val currentAvatarCenterX = (if (anchorAvatarX >= 0f) anchorAvatarX else this.x) + avatarW / 2f
        val targetX = if (currentAvatarCenterX < middle) {
            margin
        } else {
            (parentWidth - avatarW - margin).coerceAtLeast(margin)
        }
        val currentY = if (anchorAvatarY >= 0f) anchorAvatarY else this.y
        val targetY = currentY.coerceIn(margin, (parentHeight - avatarH - margin).coerceAtLeast(margin))

        anchorAvatarX = targetX
        anchorAvatarY = targetY

        this.animate().cancel()
        this.animate()
            .x(targetX)
            .y(targetY)
            .setDuration(260)
            .setInterpolator(OvershootInterpolator(1.05f))
            .withEndAction {
                NexiPositionManager.savePosition(context, targetX, targetY)
                applyViewPosition(targetX, targetY)
                updateBubbleOrientation()
                restorePersistentEmergencyBubbleIfNeeded()
            }
            .start()
    }

    fun restorePosition() {
        if (isDragging || isAnimatingSectionHide || isPausedForDialog) return
        try {
            dismissTextBubbleImmediate()
            val (savedX, savedY) = NexiPositionManager.getPosition(context)
            val parentView = parent as? View
            val avatarW = getAvatarBoxWidth().toInt()
            val avatarH = getAvatarBoxHeight().toInt()
            val targetX: Float
            val targetY: Float
            if (parentView != null && parentView.width > 0 && parentView.height > 0) {
                val clamped = NexiPositionManager.clampPosition(savedX, savedY, parentView.width, parentView.height, avatarW, avatarH)
                targetX = clamped.first
                targetY = clamped.second
            } else {
                targetX = savedX
                targetY = savedY
            }

            anchorAvatarX = targetX
            anchorAvatarY = targetY
            applyViewPosition(targetX, targetY)
            post { updateBubbleOrientation() }
        } catch (_: Exception) {}
    }

    fun saveCurrentPosition() {
        try {
            val saveX = if (anchorAvatarX >= 0f) anchorAvatarX else this.x
            val saveY = if (anchorAvatarY >= 0f) anchorAvatarY else this.y
            if (saveX >= 0f && saveY >= 0f && (saveX > 0f || saveY > 0f)) {
                NexiPositionManager.savePosition(context, saveX, saveY)
            }
        } catch (_: Exception) {}
    }

    /**
     * Inicia la animación de personaje vivo en el robot interior.
     * No reinicia si la burbuja está pausada mientras el diálogo de Nexi está abierto.
     */
    fun startIdleFloatingAnimation() {
        if (isPausedForDialog) return
        binding.cardNexiAvatar.translationY = 0f
        if (!characterAnimator.isRunning()) {
            characterAnimator.startLivingLoop()
        }
    }

    fun stopIdleAnimation() {
        cancelPendingWakeOpen()
        characterAnimator.stop()
        binding.cardNexiAvatar.translationY = 0f
    }

    /**
     * Animación fluida de despegue al abrir el diálogo de Nexi.
     * Pausa por completo las animaciones y el temporizador de siesta detrás del diálogo
     * para evitar consumo innecesario y desincronización.
     */
    fun animateLaunchIntoDialog() {
        cancelPendingWakeOpen()
        isSleepingVisual = false
        isPausedForDialog = true
        binding.cardNexiAvatar.animate().cancel()
        binding.cardNexiAvatar.alpha = 1f
        binding.cardNexiAvatar.scaleX = 1f
        binding.cardNexiAvatar.scaleY = 1f
        bubbleHideRunnable?.let { mainHandler.removeCallbacks(it) }
        binding.cardNexiBubble.animate().cancel()
        binding.cardNexiBubble.visibility = View.GONE

        val liftPx = -24f * resources.displayMetrics.density
        binding.layoutNexiAvatarContainer.animate().cancel()
        binding.layoutNexiAvatarContainer.animate()
            .scaleX(0.35f)
            .scaleY(0.35f)
            .translationY(liftPx)
            .alpha(0f)
            .setDuration(210L)
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.4f))
            .withEndAction {
                characterAnimator.stop()
                if (isPausedForDialog) {
                    visibility = View.INVISIBLE
                }
            }
            .start()
    }

    /**
     * Animación fluida de aterrizaje al cerrar el diálogo de Nexi.
     * Reanuda a Nexi totalmente despierto y continuo (temporizador de sueño reiniciado).
     */
    fun animateReturnFromDialog(celebrate: Boolean = false) {
        if (!isPausedForDialog) return
        cancelPendingWakeOpen()
        isSleepingVisual = false
        isPausedForDialog = false
        isAnimatingSectionHide = false
        visibility = View.VISIBLE
        binding.cardNexiAvatar.animate().cancel()
        binding.cardNexiAvatar.alpha = 1f
        binding.cardNexiAvatar.scaleX = 1f
        binding.cardNexiAvatar.scaleY = 1f

        val dropStartPx = -26f * resources.displayMetrics.density
        binding.layoutNexiAvatarContainer.animate().cancel()
        binding.layoutNexiAvatarContainer.apply {
            scaleX = 0.42f
            scaleY = 0.42f
            translationX = 0f
            translationY = dropStartPx
            rotation = 0f
            alpha = 0f
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .alpha(1f)
                .setDuration(320L)
                .setInterpolator(OvershootInterpolator(1.65f))
                .start()
        }

        characterAnimator.playLandingBounce(celebrate = celebrate)
        if (celebrate) {
            NexiSoundManager.playSuccess(context)
        }
        postDelayed({
            restorePersistentEmergencyBubbleIfNeeded()
        }, 360L)
    }

    private fun isAnchoredOnLeftEdge(): Boolean {
        val parentView = parent as? View ?: return true
        if (parentView.width <= 0) return true
        val avatarX = if (anchorAvatarX >= 0f) anchorAvatarX else this.x
        return (avatarX + getAvatarBoxWidth() / 2f) < (parentView.width / 2f)
    }

    /**
     * Animación divertida al cambiar a secciones privadas como Mensajes:
     * Nexi se tapa los ojitos ("¡aquí no me meto!"), el globito se encoge,
     * toma un pequeño impulso y se escabulle girando suavemente hacia el borde.
     */
    fun animateHideForPrivateSection() {
        if (visibility != View.VISIBLE || isAnimatingSectionHide) return
        cancelPendingWakeOpen()
        isSleepingVisual = false
        isAnimatingSectionHide = true
        isPausedForDialog = false
        bubbleHideRunnable?.let { mainHandler.removeCallbacks(it) }

        // 1. Si hay burbuja de texto abierta, se cierra fluidamente
        if (binding.cardNexiBubble.visibility == View.VISIBLE) {
            binding.cardNexiBubble.animate().cancel()
            binding.cardNexiBubble.animate()
                .alpha(0f)
                .scaleX(0.65f)
                .scaleY(0.65f)
                .setDuration(140L)
                .withEndAction {
                    binding.cardNexiBubble.visibility = View.GONE
                    binding.cardNexiBubble.scaleX = 1f
                    binding.cardNexiBubble.scaleY = 1f
                    binding.cardNexiBubble.alpha = 1f
                }
                .start()
        }

        // 2. Reacción graciosa de Nexi tapándose los ojitos (🙈) + anticipación
        characterAnimator.playShyPrivacyHide()

        val density = resources.displayMetrics.density
        val onLeft = isAnchoredOnLeftEdge()
        val dirSign = if (onLeft) -1f else 1f
        val anticipationX = -dirSign * 10f * density
        val exitX = dirSign * 92f * density
        val exitRot = dirSign * 30f

        binding.layoutNexiAvatarContainer.animate().cancel()
        binding.layoutNexiAvatarContainer.animate()
            .translationX(anticipationX)
            .scaleX(1.08f)
            .scaleY(0.94f)
            .rotation(-dirSign * 8f)
            .setDuration(240L)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                if (!isAnimatingSectionHide) return@withEndAction
                // 3. Se escabulle rápido y fluido hacia el borde de la pantalla
                binding.layoutNexiAvatarContainer.animate()
                    .translationX(exitX)
                    .translationY(10f * density)
                    .rotation(exitRot)
                    .scaleX(0.25f)
                    .scaleY(0.25f)
                    .alpha(0f)
                    .setDuration(260L)
                    .setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
                    .withEndAction {
                        if (!isAnimatingSectionHide) return@withEndAction
                        isAnimatingSectionHide = false
                        characterAnimator.stop()
                        visibility = View.GONE
                        binding.layoutNexiAvatarContainer.apply {
                            translationX = 0f
                            translationY = 0f
                            rotation = 0f
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                        }
                    }
                    .start()
            }
            .start()
    }

    /**
     * Entrada fluida y divertida al salir de Mensajes y regresar a las pantallas del hotel:
     * Nexi se asoma desde el borde, entra saltando con rebote elástico y saluda alegremente.
     */
    fun animateAppearFromHidden() {
        val wasHiding = isAnimatingSectionHide
        cancelPendingWakeOpen()
        isSleepingVisual = false
        isAnimatingSectionHide = false
        isPausedForDialog = false
        binding.cardNexiAvatar.animate().cancel()
        binding.cardNexiAvatar.alpha = 1f
        binding.cardNexiAvatar.scaleX = 1f
        binding.cardNexiAvatar.scaleY = 1f
        if (visibility == View.VISIBLE && !wasHiding) {
            startIdleFloatingAnimation()
            return
        }

        restorePosition()
        visibility = View.VISIBLE

        val density = resources.displayMetrics.density
        val onLeft = isAnchoredOnLeftEdge()
        val dirSign = if (onLeft) -1f else 1f
        val startX = dirSign * 84f * density

        binding.layoutNexiAvatarContainer.animate().cancel()
        binding.layoutNexiAvatarContainer.apply {
            translationX = startX
            translationY = -8f * density
            rotation = -dirSign * 24f
            scaleX = 0.35f
            scaleY = 0.35f
            alpha = 0f
            animate()
                .translationX(0f)
                .translationY(0f)
                .rotation(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(380L)
                .setInterpolator(OvershootInterpolator(1.7f))
                .start()
        }

        characterAnimator.playPeekReturn()
    }

    /**
     * Salto alegre y sonido festivo cuando se completa una tarea con éxito.
     */
    fun playCelebrationAnimation() {
        if (isPausedForDialog) return
        NexiSoundManager.playSuccess(context)
        characterAnimator.playJoyfulHop()
    }

    /**
     * Destellos celestes y guiño cuando una habitación queda limpia y lista.
     */
    fun playCleanSparkleAnimation() {
        if (isPausedForDialog) return
        NexiSoundManager.playSuccess(context)
        characterAnimator.playCleanSparkle()
    }

    /**
     * Ojos de dinero ($) y destellos dorados al registrar un cobro o check-in.
     */
    fun playMoneyCelebrationAnimation() {
        if (isPausedForDialog) return
        NexiSoundManager.playSuccess(context)
        characterAnimator.playMoneyCelebration()
    }

    /**
     * Reloj nervioso (sin sonido) para avisar algo vencido o urgente, como deudas pasadas de fecha.
     */
    fun playWorriedAnimation() {
        if (isPausedForDialog) return
        characterAnimator.playWorriedUrgent()
    }

    /**
     * Pose pensativa mientras se prepara un archivo o reporte. Llamar con false al terminar.
     */
    fun setWorking(working: Boolean) {
        if (isPausedForDialog && working) return
        characterAnimator.setThinkingMode(working)
    }

    /**
     * Muestra una burbuja flotante de diálogo que se oculta automáticamente.
     * Si el avatar está anclado a la derecha, desplaza el contenedor hacia la izquierda
     * exactamente el ancho del texto para que el avatar circular NUNCA salga de la pantalla.
     */
    fun showBubbleMessage(text: String, durationMs: Long = 4500L, persistent: Boolean = false) {
        if (isPausedForDialog || isDragging || isAnimatingSectionHide) return
        dismissTextBubbleImmediate()

        val isLeft = isAnchoredOnLeftEdge()
        if (anchorAvatarX < 0f) {
            anchorAvatarX = this.x
            anchorAvatarY = this.y
        }

        updateBubbleOrientation()
        if (persistent) {
            binding.cardNexiBubble.setCardBackgroundColor(android.graphics.Color.parseColor("#FEF2F2"))
            binding.cardNexiBubble.strokeColor = android.graphics.Color.parseColor("#FCA5A5")
            binding.tvNexiBubbleText.setTextColor(android.graphics.Color.parseColor("#B91C1C"))
            characterAnimator.playWorriedUrgent()
        } else {
            binding.cardNexiBubble.setCardBackgroundColor(android.graphics.Color.WHITE)
            binding.cardNexiBubble.strokeColor = android.graphics.Color.parseColor("#C4B5FD")
            binding.tvNexiBubbleText.setTextColor(android.graphics.Color.parseColor("#5B21B6"))
            when {
                text.contains("100%", ignoreCase = true) || text.contains("hotel lleno", ignoreCase = true) ->
                    characterAnimator.playFullHotelCrown()
                text.contains("limpia", ignoreCase = true) ->
                    characterAnimator.playCleanSparkle()
                else ->
                    characterAnimator.setSpeakingMode(true)
            }
        }
        binding.tvNexiBubbleText.text = text

        if (!isLeft) {
            val parentWidth = (parent as? View)?.width ?: resources.displayMetrics.widthPixels
            val maxBubbleWidth = ((parentWidth - getAvatarBoxWidth()) * 0.72f).toInt().coerceAtLeast(120)
            binding.cardNexiBubble.measure(
                MeasureSpec.makeMeasureSpec(maxBubbleWidth, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
            val marginPx = (6 * resources.displayMetrics.density).toInt()
            val extraWidth = binding.cardNexiBubble.measuredWidth + marginPx
            val shiftedX = (anchorAvatarX - extraWidth).coerceAtLeast(4f * resources.displayMetrics.density)
            isBubbleShiftedLeft = true
            applyViewPosition(shiftedX, anchorAvatarY)
        }

        binding.cardNexiBubble.apply {
            visibility = View.VISIBLE
            alpha = 0f
            translationX = if (isLeft) -10f else 10f
            scaleX = 0.86f
            scaleY = 0.86f
            animate()
                .alpha(1f)
                .translationX(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220)
                .setInterpolator(OvershootInterpolator(1.15f))
                .start()
        }

        if (persistent) {
            // Las emergencias NO se ocultan automáticamente: permanecen visibles hasta resolverse.
            bubbleHideRunnable = null
            return
        }

        bubbleHideRunnable = Runnable {
            if (!isPausedForDialog && !isDragging && !isAnimatingSectionHide) {
                characterAnimator.setSpeakingMode(false)
            }
            binding.cardNexiBubble.animate()
                .alpha(0f)
                .scaleX(0.85f)
                .scaleY(0.85f)
                .setDuration(170)
                .withEndAction {
                    binding.cardNexiBubble.visibility = View.GONE
                    binding.cardNexiBubble.alpha = 1f
                    binding.cardNexiBubble.scaleX = 1f
                    binding.cardNexiBubble.scaleY = 1f
                    if (isBubbleShiftedLeft) {
                        isBubbleShiftedLeft = false
                        if (!isDragging && anchorAvatarX >= 0f && anchorAvatarY >= 0f) {
                            applyViewPosition(anchorAvatarX, anchorAvatarY)
                        }
                    }
                    restorePersistentEmergencyBubbleIfNeeded()
                }
                .start()
        }
        mainHandler.postDelayed(bubbleHideRunnable!!, durationMs)
    }

    /**
     * Sincroniza la burbuja flotante y el contador de emergencias con el estado real de NexiAlertCenter.
     * Mientras exista una emergencia sin resolver, la alerta permanece fija y visible.
     */
    fun syncPersistentAlerts(alerts: List<NexiAlert>) {
        val emergencies = alerts.filter { it.severity == NexiAlertSeverity.EMERGENCY }
        val warnings = alerts.filter { it.severity == NexiAlertSeverity.WARNING }
        persistentEmergencyCount = emergencies.size
        persistentWarningCount = warnings.size

        if (emergencies.isNotEmpty()) {
            val primary = emergencies.first()
            val extra = if (emergencies.size > 1) " (+${emergencies.size - 1})" else ""
            persistentEmergencyText = "${primary.bubbleShortText}$extra"
            restoreAwakeBubbleVisual()
            setStatusBadge(true, NexiHotelBrain.AlertSeverity.URGENT, emergencies.size)
            if (!isPausedForDialog && !isDragging && !isAnimatingSectionHide) {
                showBubbleMessage(persistentEmergencyText!!, persistent = true)
            }
        } else if (warnings.isNotEmpty()) {
            persistentEmergencyText = null
            stopBadgePulse()
            dismissTextBubbleImmediate()
            setStatusBadge(true, NexiHotelBrain.AlertSeverity.NOTICE, warnings.size)
        } else {
            persistentEmergencyText = null
            stopBadgePulse()
            dismissTextBubbleImmediate()
            setStatusBadge(false)
        }
    }

    private fun restorePersistentEmergencyBubbleIfNeeded() {
        val text = persistentEmergencyText
        if (persistentEmergencyCount > 0 && !text.isNullOrBlank() && !isPausedForDialog && !isDragging && !isAnimatingSectionHide) {
            setStatusBadge(true, NexiHotelBrain.AlertSeverity.URGENT, persistentEmergencyCount)
            showBubbleMessage(text, persistent = true)
        }
    }

    private fun startBadgePulse() {
        stopBadgePulse()
        val dot = binding.viewNexiStatusDot
        val sx = ObjectAnimator.ofFloat(dot, View.SCALE_X, 1f, 1.18f, 1f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val sy = ObjectAnimator.ofFloat(dot, View.SCALE_Y, 1f, 1.18f, 1f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        badgePulseAnimator = AnimatorSet().apply {
            playTogether(sx, sy)
            duration = 1200L
            start()
        }
    }

    private fun stopBadgePulse() {
        badgePulseAnimator?.cancel()
        badgePulseAnimator = null
        binding.viewNexiStatusDot.scaleX = 1f
        binding.viewNexiStatusDot.scaleY = 1f
    }

    fun setStatusBadge(
        visible: Boolean,
        severity: NexiHotelBrain.AlertSeverity = NexiHotelBrain.AlertSeverity.NORMAL,
        count: Int = 0
    ) {
        if (visible) {
            val badgeColor = when (severity) {
                NexiHotelBrain.AlertSeverity.URGENT -> android.graphics.Color.parseColor("#DC2626")
                NexiHotelBrain.AlertSeverity.NOTICE -> android.graphics.Color.parseColor("#7C3AED")
                NexiHotelBrain.AlertSeverity.NORMAL -> android.graphics.Color.parseColor("#EF4444")
            }
            if (!isPausedForDialog) {
                if (severity == NexiHotelBrain.AlertSeverity.URGENT) {
                    characterAnimator.playWorriedUrgent()
                } else {
                    characterAnimator.wakeUp()
                }
            }
            binding.viewNexiStatusDot.setCardBackgroundColor(badgeColor)
            binding.tvNexiStatusCount.text = when {
                count > 9 -> "9+"
                count > 0 -> count.toString()
                else -> ""
            }
            binding.viewNexiStatusDot.visibility = View.VISIBLE
            binding.viewNexiStatusDot.scaleX = 0f
            binding.viewNexiStatusDot.scaleY = 0f
            binding.viewNexiStatusDot.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240)
                .setInterpolator(OvershootInterpolator(1.4f))
                .withEndAction {
                    if (severity == NexiHotelBrain.AlertSeverity.URGENT) {
                        startBadgePulse()
                    } else {
                        stopBadgePulse()
                    }
                }
                .start()
        } else {
            stopBadgePulse()
            binding.tvNexiStatusCount.text = ""
            binding.viewNexiStatusDot.visibility = View.GONE
        }
    }

    private companion object {
        const val SLEEP_BUBBLE_ALPHA = 0.44f
        const val SLEEP_BUBBLE_SCALE = 0.94f
        const val SLEEP_FADE_DURATION_MS = 480L
        const val WAKE_RESTORE_DURATION_MS = 230L
        const val WAKE_TO_CHAT_CHAIN_DELAY_MS = 250L
    }
}
