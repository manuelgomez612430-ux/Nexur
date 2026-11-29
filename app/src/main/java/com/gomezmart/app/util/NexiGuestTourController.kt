package com.gomezmart.app.util

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.gomezmart.app.R
import com.gomezmart.app.RegisterActivity
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Controlador del tutorial interactivo adaptativo de Nexi para GoMezMart.
 *
 * Se adapta automáticamente tanto para **Modo Invitado** como para **Nuevos Usuarios Registrados**:
 * - Si el dispositivo tiene >= 1 sistema descargado ([NexiTourModeResolver.TourTrack.WITH_SYSTEMS]):
 *   Nexi lo detecta, saluda mencionando los módulos instalados, vuela al botón Interfaz 🌐 y abre
 *   una vista previa guiada del selector flotante (Mercado en Línea vs. Gestión).
 * - Si el dispositivo NO tiene sistemas descargados ([NexiTourModeResolver.TourTrack.BUYER_ONLY]):
 *   Nexi da la bienvenida normal de Comprador, recorre la interfaz y navega a Cuenta para mostrar
 *   exactamente dónde descargar sistemas (con vista previa visual de lo que se desbloqueará).
 *
 * Incluye motor de vuelo 2D en curva Bézier con inclinación física, estela luminosa y onda expansiva.
 */
class NexiGuestTourController(
    private val activity: AppCompatActivity,
    private val isGuestSession: () -> Boolean = { false },
    private val onNavigateToTab: (tabIndex: Int, scrollToViewId: Int?, onReady: () -> Unit) -> Unit = { _, _, onReady -> onReady() },
    private val onSetInterfaceMenuPreview: (visible: Boolean, onReady: () -> Unit) -> Unit = { _, onReady -> onReady() },
    private val onEnsureMarketplaceTab: () -> Unit = {}
) {

    companion object {
        const val EXTRA_START_GUEST_TOUR = "extra_start_guest_tour"
        private const val PREFS_NAME = "AppPrefs"
        private const val KEY_GUEST_TOUR_PENDING = "guest_tour_pending"
        private const val KEY_USER_TOUR_PENDING_PREFIX = "user_tour_pending_v2_"
        private const val KEY_USER_TOUR_DONE_PREFIX = "user_tour_done_v2_"

        fun markPendingForNewGuestSession(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GUEST_TOUR_PENDING, true)
                .apply()
        }

        fun isPending(context: Context): Boolean {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_GUEST_TOUR_PENDING, false)
        }

        fun clearPending(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GUEST_TOUR_PENDING, false)
                .apply()
        }

        fun markPendingForNewUser(context: Context, uid: String) {
            if (uid.isBlank()) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean("$KEY_USER_TOUR_DONE_PREFIX$uid", false)) return
            prefs.edit()
                .putBoolean("$KEY_USER_TOUR_PENDING_PREFIX$uid", true)
                .apply()
        }

        fun isPendingForUser(context: Context, uid: String): Boolean {
            if (uid.isBlank()) return false
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getBoolean("$KEY_USER_TOUR_PENDING_PREFIX$uid", false) &&
                !prefs.getBoolean("$KEY_USER_TOUR_DONE_PREFIX$uid", false)
        }

        fun clearPendingForUser(context: Context, uid: String) {
            if (uid.isBlank()) return
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("$KEY_USER_TOUR_PENDING_PREFIX$uid", false)
                .putBoolean("$KEY_USER_TOUR_DONE_PREFIX$uid", true)
                .apply()
        }
    }

    private enum class HorizontalBias {
        AUTO_TARGET,
        LEFT,
        CENTER,
        RIGHT
    }

    private data class TourStep(
        val title: String,
        val message: String,
        val targetViewIds: List<Int>,
        val targetTab: Int = 0,
        val scrollToViewId: Int? = null,
        val previewInterfaceMenu: Boolean = false,
        val showSystemUnlockPreview: Boolean = false,
        val accent: NexiTourSpotlightView.AccentStyle = NexiTourSpotlightView.AccentStyle.PURPLE,
        val nexiBias: HorizontalBias = HorizontalBias.AUTO_TARGET,
        val paddingDp: Float = 8f,
        val cornerRadiusDp: Float = 18f,
        val primaryLabel: String = "Siguiente",
        val secondaryLabel: String = "Atrás",
        val entryMood: NexiAvatarView.Mood = NexiAvatarView.Mood.SPEAKING,
        val restingMood: NexiAvatarView.Mood = NexiAvatarView.Mood.IDLE,
        val triggerWave: Boolean = false,
        val triggerHop: Float = 0f,
        val triggerNod: Boolean = false,
        val showCreateAccountLink: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayRoot: View? = null
    private var spotlightView: NexiTourSpotlightView? = null
    private var contentContainer: FrameLayout? = null
    private var cardTourBubble: MaterialCardView? = null
    private var nexiStage: FrameLayout? = null
    private var viewNexiGlow: View? = null
    private var nexiAvatar: NexiAvatarView? = null
    private var tvBrandTag: TextView? = null
    private var tvStepCounter: TextView? = null
    private var btnSkip: TextView? = null
    private var tvTitle: TextView? = null
    private var tvMessage: TextView? = null
    private var layoutSystemPreview: View? = null
    private var layoutDots: LinearLayout? = null
    private var btnSecondary: MaterialButton? = null
    private var btnPrimary: MaterialButton? = null
    private var btnCreateAccount: TextView? = null

    private var steps: List<TourStep> = emptyList()
    private var activeResolution: NexiTourModeResolver.TourResolution? = null
    private var currentStepIndex = 0
    private var stepRenderGeneration = 0
    private var hasPositionedOnce = false
    private var isDismissing = false
    private var pendingStartRunnable: Runnable? = null
    private var settleMoodRunnable: Runnable? = null
    private var tapResetRunnable: Runnable? = null
    private var flightAnimator: ValueAnimator? = null

    val isShowing: Boolean
        get() = overlayRoot != null && !isDismissing

    fun scheduleStartIfNeeded(
        fromIntent: Boolean,
        uid: String? = null,
        delayMs: Long = 520L
    ) {
        val isGuest = isGuestSession()
        val shouldStart = if (isGuest) {
            fromIntent || isPending(activity)
        } else {
            !uid.isNullOrBlank() && isPendingForUser(activity, uid)
        }
        if (!shouldStart) return

        cancelPendingStart()
        val runnable = Runnable {
            if (activity.isFinishing || activity.isDestroyed) return@Runnable
            if (isShowing) return@Runnable
            start(force = true)
        }
        pendingStartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    fun start(force: Boolean = false) {
        if (activity.isFinishing || activity.isDestroyed) return
        val isGuest = isGuestSession()
        val currentUid = if (isGuest) null else FirebaseAuth.getInstance().currentUser?.uid
        if (!force) {
            val pending = if (isGuest) isPending(activity) else (!currentUid.isNullOrBlank() && isPendingForUser(activity, currentUid))
            if (!pending) return
        }
        if (isShowing) return

        // Consumir banderas para no repetirse en la misma sesión/cuenta
        if (isGuest) {
            clearPending(activity)
        } else if (!currentUid.isNullOrBlank()) {
            clearPendingForUser(activity, currentUid)
        }
        cancelPendingStart()

        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fullName = prefs.getString("user_full_name", null)
            ?: FirebaseAuth.getInstance().currentUser?.displayName
        val resolution = NexiTourModeResolver.resolveFromDevice(
            context = activity,
            isGuest = isGuest,
            fullName = fullName
        )
        activeResolution = resolution
        steps = buildSteps(resolution)
        currentStepIndex = 0
        stepRenderGeneration++
        hasPositionedOnce = false
        isDismissing = false

        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val root = LayoutInflater.from(activity).inflate(R.layout.layout_nexi_guest_tour, contentRoot, false)
        overlayRoot = root
        spotlightView = root.findViewById(R.id.nexiTourSpotlight)
        contentContainer = root.findViewById(R.id.tourContentContainer)
        cardTourBubble = root.findViewById(R.id.cardTourBubble)
        nexiStage = root.findViewById(R.id.layoutNexiTourStage)
        viewNexiGlow = root.findViewById(R.id.viewNexiTourGlow)
        nexiAvatar = root.findViewById(R.id.nexiTourAvatar)
        tvBrandTag = root.findViewById(R.id.tvTourBrandTag)
        tvStepCounter = root.findViewById(R.id.tvTourStepCounter)
        btnSkip = root.findViewById(R.id.btnTourSkip)
        tvTitle = root.findViewById(R.id.tvTourTitle)
        tvMessage = root.findViewById(R.id.tvTourMessage)
        layoutSystemPreview = root.findViewById(R.id.layoutTourSystemPreview)
        layoutDots = root.findViewById(R.id.layoutTourDots)
        btnSecondary = root.findViewById(R.id.btnTourSecondary)
        btnPrimary = root.findViewById(R.id.btnTourPrimary)
        btnCreateAccount = root.findViewById(R.id.btnTourCreateAccount)

        tvBrandTag?.text = when (resolution.track) {
            NexiTourModeResolver.TourTrack.WITH_SYSTEMS -> "NEXI · SISTEMAS"
            NexiTourModeResolver.TourTrack.BUYER_ONLY -> if (resolution.isGuest) "NEXI · INVITADO" else "NEXI · GUÍA"
        }

        root.alpha = 0f
        contentRoot.addView(root)

        nexiAvatar?.startAnimationLoop()
        setupListeners()

        // Preparar interfaz limpia en Mercado antes de pintar el paso 0
        onSetInterfaceMenuPreview(false) {
            onNavigateToTab(0, null) {
                root.post {
                    if (activity.isFinishing || activity.isDestroyed || overlayRoot == null) return@post
                    showStep(0, animate = false)
                    NexiSoundManager.playSuccess(activity)
                    root.animate()
                        .alpha(1f)
                        .setDuration(240L)
                        .setInterpolator(FastOutSlowInInterpolator())
                        .start()
                }
            }
        }
    }

    private fun setupListeners() {
        btnSkip?.setOnClickListener {
            NexiSoundManager.playDismiss(activity)
            dismiss(animated = true)
        }

        btnSecondary?.setOnClickListener {
            if (currentStepIndex == 0) {
                NexiSoundManager.playDismiss(activity)
                dismiss(animated = true)
            } else {
                NexiSoundManager.playPop(activity)
                showStep(currentStepIndex - 1, animate = true)
            }
        }

        btnPrimary?.setOnClickListener {
            if (currentStepIndex >= steps.lastIndex) {
                NexiSoundManager.playSuccess(activity)
                dismiss(animated = true)
            } else {
                NexiSoundManager.playPop(activity)
                showStep(currentStepIndex + 1, animate = true)
            }
        }

        btnCreateAccount?.setOnClickListener {
            NexiSoundManager.playSuccess(activity)
            dismiss(animated = false, restoreMarketplaceTab = false)
            activity.startActivity(Intent(activity, RegisterActivity::class.java))
        }

        nexiAvatar?.setOnClickListener {
            val avatar = nexiAvatar ?: return@setOnClickListener
            NexiSoundManager.playPop(activity)
            avatar.triggerHop(5.8f)
            avatar.setMood(NexiAvatarView.Mood.GIGGLE)
            tapResetRunnable?.let { mainHandler.removeCallbacks(it) }
            val currentResting = steps.getOrNull(currentStepIndex)?.restingMood ?: NexiAvatarView.Mood.IDLE
            val reset = Runnable {
                if (isShowing) {
                    nexiAvatar?.setMood(currentResting)
                }
            }
            tapResetRunnable = reset
            mainHandler.postDelayed(reset, 750L)
        }
    }

    private fun buildSteps(resolution: NexiTourModeResolver.TourResolution): List<TourStep> {
        return when (resolution.track) {
            NexiTourModeResolver.TourTrack.WITH_SYSTEMS -> buildWithSystemsSteps(resolution)
            NexiTourModeResolver.TourTrack.BUYER_ONLY -> buildBuyerOnlySteps(resolution)
        }
    }

    /**
     * Versión 1: Usuario SIN sistemas descargados (Modo Invitado o Usuario Nuevo Comprador).
     * Enseña a usar la interfaz de Comprador y señala exactamente dónde descargar sistemas en Cuenta
     * con vista previa de cómo se habilitará el botón Interfaz 🌐.
     */
    private fun buildBuyerOnlySteps(resolution: NexiTourModeResolver.TourResolution): List<TourStep> {
        val welcomeTitle = when {
            resolution.isGuest -> "¡Bienvenido al Modo Invitado!"
            resolution.userFirstName.isNotBlank() -> "¡Bienvenido a GoMezMart, ${resolution.userFirstName}!"
            else -> "¡Bienvenido a GoMezMart!"
        }
        val welcomeMsg = if (resolution.isGuest) {
            "Hola, soy Nexi 👋 Estás en modo Comprador. Te daré un recorrido rápido para que explores y sepas dónde activar sistemas si creas tu negocio."
        } else {
            "Hola, soy Nexi 👋 Te daré un recorrido rápido de 20 segundos para que domines el Mercado y sepas dónde descargar sistemas para emprender."
        }

        val chatsMsg = if (resolution.isGuest) {
            "Aquí verás tus chats con negocios y contactos. Al crear tu cuenta podrás escribir y recibir respuestas en tiempo real."
        } else {
            "Aquí chateas en tiempo real con negocios, amigos y recibes notificaciones sobre tus pedidos o reservas."
        }

        val finalStep = if (resolution.isGuest) {
            TourStep(
                title = "Tu cuenta y respaldo",
                message = "Cuando quieras, regístrate gratis desde aquí para guardar tus datos en la nube ☁️ y acceder a todas las funciones.",
                targetViewIds = listOf(R.id.cardGuestActionPrompt, R.id.btnNavAccount),
                targetTab = 2,
                scrollToViewId = R.id.cardGuestActionPrompt,
                nexiBias = HorizontalBias.LEFT,
                paddingDp = 6f,
                cornerRadiusDp = 22f,
                primaryLabel = "¡Listo, a explorar!",
                secondaryLabel = "Atrás",
                entryMood = NexiAvatarView.Mood.HAPPY,
                restingMood = NexiAvatarView.Mood.HAPPY,
                triggerHop = 5.8f,
                showCreateAccountLink = true
            )
        } else {
            TourStep(
                title = "Menú rápido y ¡a explorar!",
                message = "Desde el menú lateral ☰ accedes rápido a tus pedidos, reservas, carrito y puedes repetir esta guía con Nexi cuando quieras.",
                targetViewIds = listOf(R.id.btnOpenMenu),
                targetTab = 0,
                nexiBias = HorizontalBias.LEFT,
                paddingDp = 6f,
                cornerRadiusDp = 22f,
                primaryLabel = "¡Listo, a explorar!",
                secondaryLabel = "Atrás",
                entryMood = NexiAvatarView.Mood.HAPPY,
                restingMood = NexiAvatarView.Mood.HAPPY,
                triggerHop = 5.8f
            )
        }

        return listOf(
            TourStep(
                title = welcomeTitle,
                message = welcomeMsg,
                targetViewIds = emptyList(),
                targetTab = 0,
                nexiBias = HorizontalBias.CENTER,
                primaryLabel = "Empezar tour",
                secondaryLabel = "Explorar solo",
                entryMood = NexiAvatarView.Mood.IDLE,
                restingMood = NexiAvatarView.Mood.IDLE,
                triggerWave = true,
                triggerHop = 5.0f
            ),
            TourStep(
                title = "Busca y guarda favoritos",
                message = "Usa el buscador para encontrar tiendas, productos u hoteles, y toca el corazón ❤️ para guardar tus lugares favoritos.",
                targetViewIds = listOf(R.id.cardSearchMarketplace, R.id.btnFavorites),
                targetTab = 0,
                nexiBias = HorizontalBias.RIGHT,
                paddingDp = 6f,
                cornerRadiusDp = 24f,
                entryMood = NexiAvatarView.Mood.SPEAKING,
                restingMood = NexiAvatarView.Mood.IDLE,
                triggerNod = true
            ),
            TourStep(
                title = "Ubicación, alcance y rubros",
                message = "Elige tu ubicación 📍, alterna entre Local, Nacional o Global y filtra por Productos, Hoteles o Préstamos al instante.",
                targetViewIds = listOf(R.id.btnLocationSelector, R.id.cardMarketScopeBar, R.id.hsvCategoryTabs),
                targetTab = 0,
                nexiBias = HorizontalBias.LEFT,
                paddingDp = 5f,
                cornerRadiusDp = 18f,
                entryMood = NexiAvatarView.Mood.SPARKLE_CLEAN,
                restingMood = NexiAvatarView.Mood.SPARKLE_CLEAN,
                triggerHop = 3.8f
            ),
            TourStep(
                title = "Mensajes directos",
                message = chatsMsg,
                targetViewIds = listOf(R.id.btnNavChats),
                targetTab = 0,
                nexiBias = HorizontalBias.AUTO_TARGET,
                paddingDp = 4f,
                cornerRadiusDp = 14f,
                entryMood = NexiAvatarView.Mood.WINK,
                restingMood = NexiAvatarView.Mood.WINK,
                triggerNod = true
            ),
            TourStep(
                title = "¿Tienes un negocio? Descarga sistemas aquí",
                message = "Ahora estás en modo Comprador. Cuando quieras emprender, entra a Cuenta → Sistemas y Módulos Descargados 📦 para instalar un sistema y habilitar tu botón Interfaz 🌐.",
                targetViewIds = listOf(R.id.cardDownloadedModulesAccount),
                targetTab = 2,
                scrollToViewId = R.id.cardDownloadedModulesAccount,
                showSystemUnlockPreview = true,
                accent = NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM,
                nexiBias = HorizontalBias.RIGHT,
                paddingDp = 6f,
                cornerRadiusDp = 22f,
                entryMood = NexiAvatarView.Mood.MONEY_HAPPY,
                restingMood = NexiAvatarView.Mood.MONEY_HAPPY,
                triggerHop = 4.8f
            ),
            finalStep
        )
    }

    /**
     * Versión 2: Usuario CON >= 1 sistema descargado (aplica a Modo Invitado y Usuario Registrado).
     * Nexi detecta los sistemas instalados, vuela al botón Interfaz 🌐 y abre la vista previa real
     * del menú flotante (Mercado en Línea vs. Gestión).
     */
    private fun buildWithSystemsSteps(resolution: NexiTourModeResolver.TourResolution): List<TourStep> {
        val greeting = if (resolution.userFirstName.isNotBlank()) {
            "Hola ${resolution.userFirstName}, soy Nexi 👋"
        } else {
            "Hola, soy Nexi 👋"
        }
        val systemsText = resolution.installedSystemsSummary.ifBlank { "tus sistemas de gestión" }
        val installedWord = if (resolution.installedSystems.size == 1) "instalado" else "instalados"
        val guestExtra = if (resolution.isGuest) {
            " Estás en Modo Invitado, así que podrás probar todo localmente."
        } else {
            ""
        }

        return listOf(
            TourStep(
                title = "¡Al parecer tienes sistemas descargados! 🚀",
                message = "$greeting Detecté $systemsText $installedWord en tu dispositivo. Te enseñaré rápido cómo usar esta interfaz dual.$guestExtra",
                targetViewIds = emptyList(),
                targetTab = 0,
                accent = NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM,
                nexiBias = HorizontalBias.CENTER,
                primaryLabel = "Ver interfaz",
                secondaryLabel = "Explorar solo",
                entryMood = NexiAvatarView.Mood.CROWN_CELEBRATION,
                restingMood = NexiAvatarView.Mood.MONEY_HAPPY,
                triggerWave = true,
                triggerHop = 5.6f
            ),
            TourStep(
                title = "Botón Interfaz 🌐: tu puente principal",
                message = "Como tienes sistemas descargados, este botón Interfaz 🌐 te permite cambiar en un toque entre el Mercado en Línea y la gestión de tu negocio.",
                targetViewIds = listOf(R.id.btnNavGestion),
                targetTab = 0,
                accent = NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM,
                nexiBias = HorizontalBias.AUTO_TARGET,
                paddingDp = 5f,
                cornerRadiusDp = 16f,
                entryMood = NexiAvatarView.Mood.MONEY_HAPPY,
                restingMood = NexiAvatarView.Mood.MONEY_HAPPY,
                triggerHop = 5.0f
            ),
            TourStep(
                title = "Vista previa: Mercado vs. Gestión",
                message = "Al tocar Interfaz 🌐 se abre este selector: elige Mercado en Línea para explorar o Gestión para entrar directo a $systemsText.",
                targetViewIds = listOf(R.id.cardInterfaceMenuOverlay),
                targetTab = 0,
                previewInterfaceMenu = true,
                accent = NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM,
                nexiBias = HorizontalBias.RIGHT,
                paddingDp = 6f,
                cornerRadiusDp = 24f,
                entryMood = NexiAvatarView.Mood.SPARKLE_CLEAN,
                restingMood = NexiAvatarView.Mood.SPARKLE_CLEAN,
                triggerNod = true
            ),
            TourStep(
                title = "Mercado, ubicación y rubros",
                message = "Desde la barra superior buscas negocios, cambias tu alcance (Local, Nacional o Global) y ves cómo lucen las tiendas publicadas.",
                targetViewIds = listOf(R.id.cardSearchMarketplace, R.id.btnLocationSelector, R.id.hsvCategoryTabs),
                targetTab = 0,
                nexiBias = HorizontalBias.LEFT,
                paddingDp = 6f,
                cornerRadiusDp = 20f,
                entryMood = NexiAvatarView.Mood.SPEAKING,
                restingMood = NexiAvatarView.Mood.IDLE,
                triggerNod = true
            ),
            TourStep(
                title = "Mensajes con clientes y contactos",
                message = "En Mensajes atiendes consultas de compradores, recibes pedidos en tiempo real y mantienes contacto con tu comunidad.",
                targetViewIds = listOf(R.id.btnNavChats),
                targetTab = 0,
                nexiBias = HorizontalBias.AUTO_TARGET,
                paddingDp = 4f,
                cornerRadiusDp = 14f,
                entryMood = NexiAvatarView.Mood.WINK,
                restingMood = NexiAvatarView.Mood.WINK,
                triggerNod = true
            ),
            TourStep(
                title = "Administra tus sistemas en Cuenta",
                message = "Aquí en Sistemas y Módulos Descargados 📦 puedes instalar más rubros, abrirlos o desinstalar alguno para liberar espacio.",
                targetViewIds = listOf(R.id.cardDownloadedModulesAccount),
                targetTab = 2,
                scrollToViewId = R.id.cardDownloadedModulesAccount,
                accent = NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM,
                nexiBias = HorizontalBias.RIGHT,
                paddingDp = 6f,
                cornerRadiusDp = 22f,
                primaryLabel = "¡Listo, a empezar!",
                secondaryLabel = "Atrás",
                entryMood = NexiAvatarView.Mood.HAPPY,
                restingMood = NexiAvatarView.Mood.HAPPY,
                triggerHop = 5.8f,
                showCreateAccountLink = resolution.showCreateAccountCta
            )
        )
    }

    private fun showStep(index: Int, animate: Boolean) {
        val root = overlayRoot ?: return
        val step = steps.getOrNull(index) ?: return
        currentStepIndex = index
        val generation = ++stepRenderGeneration

        settleMoodRunnable?.let { mainHandler.removeCallbacks(it) }
        tapResetRunnable?.let { mainHandler.removeCallbacks(it) }

        // 1. Actualizar textos, vista previa y acento de la tarjeta
        tvStepCounter?.text = "${index + 1} / ${steps.size}"
        tvTitle?.text = step.title
        tvMessage?.text = step.message
        btnPrimary?.text = step.primaryLabel
        btnSecondary?.text = step.secondaryLabel
        btnSkip?.visibility = if (index == steps.lastIndex) View.INVISIBLE else View.VISIBLE
        btnCreateAccount?.visibility = if (step.showCreateAccountLink) View.VISIBLE else View.GONE
        layoutSystemPreview?.visibility = if (step.showSystemUnlockPreview) View.VISIBLE else View.GONE

        val isGoldStep = step.accent == NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM
        viewNexiGlow?.setBackgroundResource(
            if (isGoldStep) R.drawable.bg_nexi_stage_glow_vip else R.drawable.bg_nexi_stage_glow
        )
        cardTourBubble?.strokeColor = Color.parseColor(if (isGoldStep) "#FCD34D" else "#E2D9F9")

        renderDots(index, steps.size, isGoldStep)

        // 2. Sincronizar pestaña, scroll y vista previa del menú flotante antes de medir coordenadas
        onSetInterfaceMenuPreview(step.previewInterfaceMenu) {
            if (!isShowing || generation != stepRenderGeneration) return@onSetInterfaceMenuPreview
            onNavigateToTab(step.targetTab, step.scrollToViewId) {
                if (!isShowing || generation != stepRenderGeneration) return@onNavigateToTab
                root.post {
                    if (!isShowing || generation != stepRenderGeneration) return@post
                    applyStepSpotlightAndFlight(root, step, index, animate)
                }
            }
        }
    }

    private fun applyStepSpotlightAndFlight(
        root: View,
        step: TourStep,
        index: Int,
        animate: Boolean
    ) {
        val targetRect = computeSpotlightRect(step)
        spotlightView?.setSpotlightTarget(
            targetRect = targetRect,
            cornerRadiusDp = step.cornerRadiusDp,
            animate = animate,
            accent = step.accent
        )

        val avatar = nexiAvatar
        if (avatar != null) {
            avatar.setMood(step.entryMood)
            if (step.triggerWave) {
                avatar.triggerWave(2.3f)
            }
            if (step.triggerHop > 0f && !animate) {
                avatar.triggerHop(step.triggerHop)
            }
            if (step.triggerNod) {
                avatar.triggerNod()
            }
            if (step.entryMood != step.restingMood) {
                val settle = Runnable {
                    if (isShowing && currentStepIndex == index) {
                        nexiAvatar?.setMood(step.restingMood)
                    }
                }
                settleMoodRunnable = settle
                mainHandler.postDelayed(settle, 1300L)
            }
        }

        // Medir tarjeta actualizada y ejecutar el vuelo 2D de Nexi hacia el objetivo
        contentContainer?.post {
            if (!isShowing || currentStepIndex != index) return@post
            positionCardAndFlyNexi(
                root = root,
                step = step,
                targetRect = targetRect,
                animate = animate && hasPositionedOnce
            )
            hasPositionedOnce = true
        }
    }

    private fun computeSpotlightRect(step: TourStep): RectF? {
        val root = overlayRoot ?: return null
        if (step.targetViewIds.isEmpty()) return null

        val rootLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)

        var unionRect: RectF? = null
        val viewLoc = IntArray(2)

        for (id in step.targetViewIds) {
            val view = activity.findViewById<View>(id) ?: continue
            if (!view.isVisible || view.width <= 0 || view.height <= 0) continue
            view.getLocationInWindow(viewLoc)
            val left = (viewLoc[0] - rootLoc[0]).toFloat()
            val top = (viewLoc[1] - rootLoc[1]).toFloat()
            val right = left + view.width
            val bottom = top + view.height
            // Ignorar vistas fuera de pantalla (por ejemplo en otra página del ViewPager2)
            if (right <= 0f || left >= root.width.toFloat() || bottom <= 0f || top >= root.height.toFloat()) {
                continue
            }
            val rect = RectF(left, top, right, bottom)
            if (unionRect == null) {
                unionRect = rect
            } else {
                unionRect.union(rect)
            }
        }

        val finalRect = unionRect ?: return null
        val padPx = dpToPx(step.paddingDp)
        finalRect.inset(-padPx, -padPx)
        finalRect.left = finalRect.left.coerceAtLeast(dpToPx(4f))
        finalRect.top = finalRect.top.coerceAtLeast(dpToPx(4f))
        finalRect.right = finalRect.right.coerceAtMost(root.width.toFloat() - dpToPx(4f))
        finalRect.bottom = finalRect.bottom.coerceAtMost(root.height.toFloat() - dpToPx(4f))
        return finalRect
    }

    private fun positionCardAndFlyNexi(
        root: View,
        step: TourStep,
        targetRect: RectF?,
        animate: Boolean
    ) {
        val container = contentContainer ?: return
        val stage = nexiStage ?: return
        val rootW = root.width.toFloat()
        val rootH = root.height.toFloat()
        if (rootW <= 0f || rootH <= 0f) return

        val insets = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())
        val safeTop = (insets?.top?.toFloat() ?: dpToPx(28f)) + dpToPx(10f)
        val safeBottom = rootH - (insets?.bottom?.toFloat() ?: dpToPx(24f)) - dpToPx(12f)

        val cardHeight = container.height.toFloat().coerceAtLeast(dpToPx(220f))
        val nexiW = stage.width.toFloat().coerceAtLeast(dpToPx(116f))
        val nexiH = stage.height.toFloat().coerceAtLeast(dpToPx(116f))
        val sideMargin = dpToPx(16f)
        val gap = dpToPx(14f)
        val overlapOnCard = dpToPx(22f)

        val minCardY = safeTop + nexiH - overlapOnCard
        val maxCardY = (safeBottom - cardHeight).coerceAtLeast(safeTop)

        val desiredCardY: Float
        val desiredNexiX: Float
        val desiredNexiY: Float

        if (targetRect == null) {
            desiredCardY = (safeTop + nexiH + ((safeBottom - safeTop - nexiH - cardHeight) * 0.42f))
                .coerceIn(minCardY.coerceAtMost(maxCardY), maxCardY)
            desiredNexiX = (rootW - nexiW) * 0.5f
            desiredNexiY = (desiredCardY - nexiH + overlapOnCard).coerceAtLeast(safeTop)
        } else {
            val spaceAbove = targetRect.top - safeTop
            val spaceBelow = safeBottom - targetRect.bottom
            val placeCardBelow = spaceBelow >= spaceAbove

            desiredNexiX = when (step.nexiBias) {
                HorizontalBias.LEFT -> sideMargin + dpToPx(6f)
                HorizontalBias.RIGHT -> (rootW - nexiW - sideMargin - dpToPx(6f)).coerceAtLeast(sideMargin)
                HorizontalBias.CENTER -> (rootW - nexiW) * 0.5f
                HorizontalBias.AUTO_TARGET -> (targetRect.centerX() - nexiW * 0.5f)
                    .coerceIn(sideMargin, (rootW - nexiW - sideMargin).coerceAtLeast(sideMargin))
            }

            if (placeCardBelow) {
                // El elemento está arriba: colocar a Nexi justo debajo del recorte y sobre el borde superior de la tarjeta
                val preferredCardY = targetRect.bottom + gap + (nexiH - overlapOnCard) * 0.72f
                desiredCardY = preferredCardY.coerceIn(minCardY.coerceAtMost(maxCardY), maxCardY)
                desiredNexiY = (desiredCardY - nexiH + overlapOnCard)
                    .coerceIn(safeTop, (safeBottom - nexiH).coerceAtLeast(safeTop))
            } else {
                // El elemento está abajo: colocar tarjeta arriba y decidir si Nexi vuela justo encima del botón o sobre la tarjeta
                val spaceBetweenCardAndTarget = targetRect.top - safeTop - cardHeight - gap
                if (spaceBetweenCardAndTarget >= nexiH + dpToPx(10f)) {
                    // ¡Espacio suficiente! Nexi vuela directamente justo encima del objetivo (ej. Interfaz 🌐 o Mensajes)
                    desiredCardY = (targetRect.top - nexiH - cardHeight - dpToPx(18f))
                        .coerceIn(safeTop, maxCardY)
                    desiredNexiY = (targetRect.top - nexiH - dpToPx(4f))
                        .coerceIn(safeTop, (safeBottom - nexiH).coerceAtLeast(safeTop))
                } else {
                    // Objetivo alto (ej. menú flotante Interfaz o tarjeta en Cuenta): Nexi sobre el borde superior de la tarjeta
                    desiredCardY = (targetRect.top - cardHeight - gap)
                        .coerceIn(minCardY.coerceAtMost(maxCardY), maxCardY)
                    desiredNexiY = (desiredCardY - nexiH + overlapOnCard)
                        .coerceIn(safeTop, (safeBottom - nexiH).coerceAtLeast(safeTop))
                }
            }
        }

        // Animar tarjeta
        if (!animate) {
            container.animate().cancel()
            container.translationY = desiredCardY
            container.scaleX = 0.94f
            container.scaleY = 0.94f
            container.alpha = 0f
            container.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()

            flightAnimator?.cancel()
            stage.translationX = desiredNexiX
            stage.translationY = desiredNexiY
            stage.rotation = 0f
            stage.scaleX = 0.85f
            stage.scaleY = 0.85f
            stage.alpha = 0f
            stage.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(300L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()

            updateNexiLookTarget(desiredNexiX + nexiW * 0.5f, desiredNexiY + nexiH * 0.5f, targetRect, rootW, rootH)
            if (targetRect != null) {
                spotlightView?.triggerArrivalFlare()
            }
            return
        }

        container.animate().cancel()
        container.animate()
            .translationY(desiredCardY)
            .setDuration(320L)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()

        // Motor de vuelo curvo Bézier 2D de Nexi con inclinación física y estela luminosa
        animateNexiCurvedFlight(
            stage = stage,
            targetX = desiredNexiX,
            targetY = desiredNexiY,
            nexiW = nexiW,
            nexiH = nexiH,
            safeTop = safeTop,
            targetRect = targetRect,
            rootW = rootW,
            rootH = rootH,
            step = step
        )
    }

    private fun animateNexiCurvedFlight(
        stage: FrameLayout,
        targetX: Float,
        targetY: Float,
        nexiW: Float,
        nexiH: Float,
        safeTop: Float,
        targetRect: RectF?,
        rootW: Float,
        rootH: Float,
        step: TourStep
    ) {
        flightAnimator?.cancel()
        val startX = stage.translationX
        val startY = stage.translationY
        val dist = hypot((targetX - startX).toDouble(), (targetY - startY).toDouble()).toFloat()

        // Si casi no se mueve, solo ajustar mirada y onda de llegada
        if (dist < dpToPx(8f)) {
            stage.translationX = targetX
            stage.translationY = targetY
            stage.rotation = 0f
            updateNexiLookTarget(targetX + nexiW * 0.5f, targetY + nexiH * 0.5f, targetRect, rootW, rootH)
            if (targetRect != null) {
                spotlightView?.triggerArrivalFlare()
            }
            if (step.triggerHop > 0f) {
                nexiAvatar?.triggerHop(step.triggerHop)
            }
            return
        }

        val ctrlX = (startX + targetX) * 0.5f
        val arcLift = (dist * 0.24f).coerceIn(dpToPx(26f), dpToPx(100f))
        val ctrlY = (minOf(startY, targetY) - arcLift).coerceAtLeast(safeTop)
        val isGold = step.accent == NexiTourSpotlightView.AccentStyle.GOLD_SYSTEM

        var prevX = startX
        var prevY = startY
        var lastTrailAtMs = 0L

        flightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (420L + (dist / rootH * 140L).toLong()).coerceIn(420L, 580L)
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                if (!isShowing) return@addUpdateListener
                val t = anim.animatedValue as Float
                val inv = 1f - t
                val curX = (inv * inv * startX) + (2f * inv * t * ctrlX) + (t * t * targetX)
                val curY = (inv * inv * startY) + (2f * inv * t * ctrlY) + (t * t * targetY)
                val dx = curX - prevX
                val dy = curY - prevY
                prevX = curX
                prevY = curY

                stage.translationX = curX
                stage.translationY = curY

                val bell = sin(t * PI).toFloat()
                stage.rotation = (dx * 0.72f).coerceIn(-16f, 16f) * bell
                val flightScale = 1f + 0.08f * bell
                stage.scaleX = flightScale
                stage.scaleY = flightScale

                nexiAvatar?.setDragMotion(dx * 1.35f, dy * 1.0f)

                val now = SystemClock.uptimeMillis()
                if (now - lastTrailAtMs >= 26L && t in 0.05f..0.94f) {
                    lastTrailAtMs = now
                    spotlightView?.addFlightTrailPoint(
                        centerX = curX + nexiW * 0.5f,
                        centerY = curY + nexiH * 0.52f,
                        isGoldAccent = isGold
                    )
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!isShowing) return
                    stage.translationX = targetX
                    stage.translationY = targetY
                    stage.rotation = 0f
                    stage.scaleX = 1f
                    stage.scaleY = 1f
                    nexiAvatar?.setDragMotion(0f, 0f)
                    updateNexiLookTarget(targetX + nexiW * 0.5f, targetY + nexiH * 0.5f, targetRect, rootW, rootH)
                    if (targetRect != null) {
                        spotlightView?.triggerArrivalFlare()
                    }
                    nexiAvatar?.triggerHop(if (step.triggerHop > 0f) step.triggerHop else 3.6f)
                }
            })
            start()
        }
    }

    private fun updateNexiLookTarget(
        nexiCenterX: Float,
        nexiCenterY: Float,
        targetRect: RectF?,
        rootW: Float,
        rootH: Float
    ) {
        val avatar = nexiAvatar ?: return
        if (targetRect == null) {
            avatar.setLookTarget(0f, 0f)
        } else {
            val lookX = ((targetRect.centerX() - nexiCenterX) / (rootW * 0.36f)).coerceIn(-0.95f, 0.95f)
            val lookY = ((targetRect.centerY() - nexiCenterY) / (rootH * 0.30f)).coerceIn(-0.85f, 0.92f)
            avatar.setLookTarget(lookX, lookY)
        }
    }

    private fun renderDots(activeIndex: Int, total: Int, isGoldAccent: Boolean) {
        val container = layoutDots ?: return
        container.removeAllViews()
        val activeColor = Color.parseColor(if (isGoldAccent) "#D97706" else "#6D28D9")
        val inactiveColor = Color.parseColor(if (isGoldAccent) "#FDE68A" else "#DDD6FE")
        val dotHeight = dpToPx(7f).toInt()
        val margin = dpToPx(4f).toInt()

        for (i in 0 until total) {
            val isActive = i == activeIndex
            val dot = View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    if (isActive) dpToPx(22f).toInt() else dotHeight,
                    dotHeight
                ).apply {
                    marginStart = margin
                    marginEnd = margin
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(99f)
                    setColor(if (isActive) activeColor else inactiveColor)
                }
            }
            container.addView(dot)
        }
    }

    fun handleBackPressed(): Boolean {
        if (!isShowing) return false
        if (currentStepIndex > 0) {
            NexiSoundManager.playPop(activity)
            showStep(currentStepIndex - 1, animate = true)
        } else {
            NexiSoundManager.playDismiss(activity)
            dismiss(animated = true)
        }
        return true
    }

    fun dismiss(animated: Boolean = true, restoreMarketplaceTab: Boolean = true) {
        val root = overlayRoot ?: return
        if (isDismissing) return
        isDismissing = true

        cancelPendingStart()
        flightAnimator?.cancel()
        flightAnimator = null
        settleMoodRunnable?.let { mainHandler.removeCallbacks(it) }
        tapResetRunnable?.let { mainHandler.removeCallbacks(it) }

        val cleanup = {
            nexiAvatar?.stopAnimationLoop()
            spotlightView?.release()
            (root.parent as? ViewGroup)?.removeView(root)
            overlayRoot = null
            spotlightView = null
            contentContainer = null
            cardTourBubble = null
            nexiStage = null
            viewNexiGlow = null
            nexiAvatar = null
            tvBrandTag = null
            tvStepCounter = null
            btnSkip = null
            tvTitle = null
            tvMessage = null
            layoutSystemPreview = null
            layoutDots = null
            btnSecondary = null
            btnPrimary = null
            btnCreateAccount = null
            activeResolution = null
            isDismissing = false

            if (!activity.isFinishing && !activity.isDestroyed) {
                onSetInterfaceMenuPreview(false) {
                    if (restoreMarketplaceTab) {
                        onEnsureMarketplaceTab()
                    }
                }
            }
        }

        if (!animated) {
            cleanup()
            return
        }

        root.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction { cleanup() }
            .start()
    }

    fun destroy() {
        cancelPendingStart()
        dismiss(animated = false, restoreMarketplaceTab = false)
    }

    private fun cancelPendingStart() {
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStartRunnable = null
    }

    private fun dpToPx(dp: Float): Float = dp * activity.resources.displayMetrics.density
}
