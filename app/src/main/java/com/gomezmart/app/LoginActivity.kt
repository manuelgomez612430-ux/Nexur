package com.gomezmart.app

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.util.Log
import android.util.Patterns
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.Checkable
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.databinding.ActivityLoginBinding
import com.gomezmart.app.network.FcmHelper
import com.gomezmart.app.util.AuthBootstrapRepository
import com.gomezmart.app.util.FavoritesManager
import com.gomezmart.app.util.GoogleAuthHelper
import com.gomezmart.app.util.NexiAvatarView
import com.gomezmart.app.util.NexiSoundManager
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.util.UserProfileSyncHelper
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import com.gomezmart.app.util.tr

data class EnvironmentItem(
    val id: String,
    val name: String,
    val businessType: String,
    val logoUrl: String? = null,
    val isCollab: Boolean = false,
    val role: String = "EQUIPO",
    val isOnline: Boolean = false,
    val hasData: Boolean = false,
    val isLastUsed: Boolean = false,
    val isInstalled: Boolean = true,
    val isConfiguredBusiness: Boolean = false
)

class LoginActivity : BaseActivity() {

    private lateinit var binding: ActivityLoginBinding
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }

    // Estado interactivo de Nexi (100% preprogramado, coherente y natural)
    private var speechJob: Job? = null
    private var idleSleepJob: Job? = null
    private var tapCooldownJob: Job? = null
    private var isAuthenticating = false
    private var isPasswordVisible = false
    private var hasNotifiedValidEmail = false
    private var hasNotifiedReadyToSubmit = false
    private var selectedChipView: TextView? = null
    private var lastTapAtMs = 0L
    private var lastTapSpeechAtMs = 0L
    private var tapStreakCount = 0
    private var isGiggleActive = false
    private var isDizzyActive = false
    private var tapTipIndex = 0

    private val nexiTapResponses = listOf(
        tr(R.string.c_aqui_estoy_si_me_necesitas),
        tr(R.string.c_dudas_toca_cualquiera_de_los_botones),
        tr(R.string.c_con_google_entras_en_un_segundo),
        tr(R.string.c_cuando_entres_nos_vemos_adentro_del)
    )

    private val googleSignInClient by lazy {
        GoogleAuthHelper.buildLegacySignInClient(this)
    }

    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        handleGoogleSignInOutcome(GoogleAuthHelper.parseLegacyGoogleSignInResult(result.data))
    }

    private fun handleGoogleSignInOutcome(outcome: GoogleAuthHelper.GoogleSignInOutcome) {
        when (outcome) {
            is GoogleAuthHelper.GoogleSignInOutcome.Success -> {
                val googlePhoto = outcome.account.photoUrl
                if (googlePhoto.isNotEmpty()) {
                    getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                        .putString("google_photo_url", googlePhoto)
                        .putString("user_photo_url", googlePhoto)
                        .apply()
                }
                firebaseAuthWithGoogle(outcome.account.idToken)
            }
            is GoogleAuthHelper.GoogleSignInOutcome.Cancelled -> {
                setAuthLoading(false)
                nexiSpeak(
                    message = tr(R.string.c_sin_problema_tomate_tu_tiempo),
                    moodWhileSpeaking = NexiAvatarView.Mood.SPEAKING,
                    restingMood = NexiAvatarView.Mood.IDLE,
                    label = "NEXI"
                )
            }
            is GoogleAuthHelper.GoogleSignInOutcome.FallbackToLegacy -> {
                lifecycleScope.launch {
                    GoogleAuthHelper.launchLegacySignInSafely(
                        activity = this@LoginActivity,
                        client = googleSignInClient,
                        launcher = googleSignInLauncher
                    )
                }
            }
            is GoogleAuthHelper.GoogleSignInOutcome.Error -> {
                setAuthLoading(false)
                nexiReactError(outcome.userMessage)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.gomezmart.app.util.AppLanguage.bindLanguageAndCurrencyButtons(this, binding.tvLanguageButton, binding.tvCurrencyButton)

        SessionManager.setLoginInProgress(this, false)

        // Si venimos forzados desde la selección de rol, ir al registro
        if (intent.getBooleanExtra("FORCE_REGISTER", false)) {
            startActivity(Intent(this, RegisterActivity::class.java))
            finish()
            return
        }

        configureSystemBarsAndInsets()
        setupNexiHost()
        setupListeners()
        setupValidationAndFormReactions()
        animateEntry()
        setupSavedAccounts()

        intent.getStringExtra(EXTRA_PREFILL_EMAIL)?.takeIf { it.isNotBlank() }?.let { prefillEmail(it) }

        // Viene de "Cambiar de cuenta": la sesión nueva ya está abierta, solo falta cargar sus datos.
        if (intent.getBooleanExtra(EXTRA_CONTINUE_ACCOUNT_SWITCH, false)) {
            intent.removeExtra(EXTRA_CONTINUE_ACCOUNT_SWITCH)
            val switchedUser = auth.currentUser
            if (switchedUser != null && !switchedUser.isAnonymous) {
                SessionManager.setLoginInProgress(this, true)
                setAuthLoading(true, tr(R.string.c_cambiando_de_cuenta))
                syncUserProfileAndProceed(switchedUser, isGoogleSignIn = false)
            }
        }
    }

    /** Botón "Entrar con una cuenta guardada" (solo si hay cuentas guardadas en este teléfono). */
    private fun setupSavedAccounts() {
        val hasSaved = com.gomezmart.app.accountswitch.AccountSwitcher.hasSwitchableAccounts(this)
        binding.btnSavedAccounts.visibility = if (hasSaved) View.VISIBLE else View.GONE
        binding.btnSavedAccounts.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            com.gomezmart.app.accountswitch.AccountSwitcherSheet.show(this, fromLoginScreen = true)
        }
    }

    /** Escribe el correo en el campo para que solo falte la contraseña. */
    fun prefillEmail(email: String) {
        if (!::binding.isInitialized || email.isBlank()) return
        binding.etLoginEmail.setText(email)
        binding.etLoginPassword.requestFocus()
    }

    companion object {
        const val EXTRA_CONTINUE_ACCOUNT_SWITCH = "EXTRA_CONTINUE_ACCOUNT_SWITCH"
        const val EXTRA_PREFILL_EMAIL = "EXTRA_PREFILL_EMAIL"
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            binding.nexiLoginAvatar.startAnimationLoop()
            if (!isAuthenticating) {
                resetIdleTimer()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        idleSleepJob?.cancel()
        tapCooldownJob?.cancel()
        if (::binding.isInitialized) {
            binding.nexiLoginAvatar.stopAnimationLoop()
        }
    }

    override fun onDestroy() {
        speechJob?.cancel()
        idleSleepJob?.cancel()
        tapCooldownJob?.cancel()
        if (::binding.isInitialized) {
            binding.nexiLoginAvatar.stopAnimationLoop()
        }
        super.onDestroy()
    }

    private fun configureSystemBarsAndInsets() {
        // Fondo superior midnight-indigo oscuro -> íconos blancos nítidos en la barra de estado
        try {
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        } catch (_: Exception) {}

        val heroTopBase = (12 * resources.displayMetrics.density).toInt()
        val formBottomBase = (24 * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLoginContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            binding.layoutLoginHero.setPadding(
                binding.layoutLoginHero.paddingLeft,
                sysBars.top + heroTopBase,
                binding.layoutLoginHero.paddingRight,
                binding.layoutLoginHero.paddingBottom
            )

            val bottomInset = maxOf(sysBars.bottom, ime.bottom)
            binding.layoutForm.setPadding(
                binding.layoutForm.paddingLeft,
                binding.layoutForm.paddingTop,
                binding.layoutForm.paddingRight,
                bottomInset + formBottomBase
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootLoginContainer)
    }

    private fun setupNexiHost() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isNight = hour >= 22 || hour < 6
        binding.nexiLoginAvatar.isNightMode = isNight
        binding.nexiLoginAvatar.startAnimationLoop()

        val greeting = when {
            isNight -> tr(R.string.c_aun_trabajando_aqui_te_acompano)
            hour in 6..11 -> tr(R.string.c_buenos_dias_abrimos_tu_negocio_hoy)
            hour in 12..18 -> tr(R.string.c_hola_soy_nexi_listo_para_continuar)
            else -> tr(R.string.c_buenas_noches_que_bueno_verte_por)
        }

        // Saludo inicial animado tras aparecer
        binding.nexiLoginAvatar.postDelayed({
            if (!isFinishing && !isDestroyed) {
                binding.nexiLoginAvatar.triggerHop(5.2f, 0.42f)
                binding.nexiLoginAvatar.triggerWave(2.2f)
                nexiSpeak(
                    message = greeting,
                    moodWhileSpeaking = NexiAvatarView.Mood.SPEAKING,
                    restingMood = NexiAvatarView.Mood.IDLE,
                    label = "NEXI"
                )
            }
        }, 360)

        // Interacción directa al tocar a Nexi (estable, sin cambiar texto alborotadamente)
        binding.nexiLoginAvatar.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            resetIdleTimer()

            val now = SystemClock.elapsedRealtime()
            val currentMood = binding.nexiLoginAvatar.currentMood

            if (currentMood == NexiAvatarView.Mood.SLEEPING) {
                resetTapPlayState()
                lastTapSpeechAtMs = now
                NexiSoundManager.playPop(this)
                binding.nexiLoginAvatar.triggerHop(6.5f)
                nexiSpeak(
                    message = tr(R.string.c_ah_perdon_me_distraje_un_segundo),
                    moodWhileSpeaking = NexiAvatarView.Mood.SURPRISE,
                    restingMood = NexiAvatarView.Mood.IDLE,
                    label = "NEXI"
                )
                return@setOnClickListener
            }

            highlightSelectedChip(null)

            // Si ya está mareado (DIZZY), cualquier toque adicional lo MANTIENE mareado
            // hasta que el usuario lo deje descansar por completo
            if (isDizzyActive || currentMood == NexiAvatarView.Mood.DIZZY) {
                isDizzyActive = true
                isGiggleActive = false
                lastTapAtMs = now
                binding.nexiLoginAvatar.triggerShake()
                scheduleReturnToIdleAfterPlay(2600L)
                return@setOnClickListener
            }

            // Solo reiniciar la racha si no está riéndose y pasó una pausa real (> 2.2s)
            if (!isGiggleActive && now - lastTapAtMs > 2200L) {
                tapStreakCount = 0
            }
            lastTapAtMs = now
            tapStreakCount++

            when {
                // Etapa 2: Muchos toques seguidos (14+) -> se marea y se queda mareado mientras sigas tocando
                tapStreakCount >= 14 -> {
                    isDizzyActive = true
                    isGiggleActive = false
                    lastTapSpeechAtMs = now
                    NexiSoundManager.playAlert(this)
                    binding.nexiLoginAvatar.triggerShake()
                    nexiSpeak(
                        message = tr(R.string.c_ay_me_maree_un_poquito),
                        moodWhileSpeaking = NexiAvatarView.Mood.DIZZY,
                        restingMood = NexiAvatarView.Mood.DIZZY,
                        label = "NEXI",
                        keepSpeakingMood = true
                    )
                    scheduleReturnToIdleAfterPlay(2800L)
                }

                // Etapa 1: Cosquillas (4 a 13 toques seguidos) -> mantiene risa sin cambiar texto
                tapStreakCount >= 4 -> {
                    binding.nexiLoginAvatar.triggerHop(6.8f, 0.34f)
                    if (!isGiggleActive) {
                        isGiggleActive = true
                        lastTapSpeechAtMs = now
                        NexiSoundManager.playPop(this)
                        nexiSpeak(
                            message = tr(R.string.c_jaja_para_que_tengo_cosquillas),
                            moodWhileSpeaking = NexiAvatarView.Mood.GIGGLE,
                            restingMood = NexiAvatarView.Mood.GIGGLE,
                            label = "NEXI",
                            keepSpeakingMood = true
                        )
                    } else if (tapStreakCount % 2 == 0) {
                        NexiSoundManager.playPop(this)
                    }
                    scheduleReturnToIdleAfterPlay(2000L)
                }

                // Toque normal (1 a 3): solo cambia texto si pasó un respiro natural
                else -> {
                    binding.nexiLoginAvatar.triggerHop(5.0f, 0.38f)
                    if (now - lastTapSpeechAtMs >= 1600L) {
                        lastTapSpeechAtMs = now
                        NexiSoundManager.playPop(this)
                        val reply = nexiTapResponses[tapTipIndex % nexiTapResponses.size]
                        tapTipIndex++
                        nexiSpeak(
                            message = reply,
                            moodWhileSpeaking = NexiAvatarView.Mood.HAPPY,
                            restingMood = NexiAvatarView.Mood.IDLE,
                            label = "NEXI"
                        )
                    }
                }
            }
        }

        // 3 Chips limpios de confianza
        binding.chipAskSecurity.setOnClickListener {
            onTrustChipClicked(
                chip = binding.chipAskSecurity,
                mood = NexiAvatarView.Mood.SPARKLE_CLEAN,
                label = "NEXI · SEGURIDAD",
                message = tr(R.string.c_tus_datos_se_cifran_en_la),
                doNod = true
            )
        }

        binding.chipAskGuest.setOnClickListener {
            onTrustChipClicked(
                chip = binding.chipAskGuest,
                mood = NexiAvatarView.Mood.WINK,
                label = "NEXI · INVITADO",
                message = tr(R.string.c_entras_gratis_sin_cuenta_pero_los),
                doNod = false
            )
        }

        binding.chipAskFeatures.setOnClickListener {
            onTrustChipClicked(
                chip = binding.chipAskFeatures,
                mood = NexiAvatarView.Mood.MONEY_HAPPY,
                label = tr(R.string.c_nexi_que_incluye),
                message = tr(R.string.c_hoteles_tiendas_prestamos_y_tu_propia),
                doNod = false
            )
        }
    }

    private fun onTrustChipClicked(
        chip: TextView,
        mood: NexiAvatarView.Mood,
        label: String,
        message: String,
        doNod: Boolean
    ) {
        if (isAuthenticating) return
        resetIdleTimer()
        highlightSelectedChip(chip)
        NexiSoundManager.playPop(this)
        if (doNod) binding.nexiLoginAvatar.triggerNod() else binding.nexiLoginAvatar.triggerHop(4.8f)

        nexiSpeak(
            message = message,
            moodWhileSpeaking = mood,
            restingMood = NexiAvatarView.Mood.IDLE,
            label = label
        )
    }

    private fun highlightSelectedChip(active: TextView?) {
        selectedChipView = active
        val chips = listOf(
            binding.chipAskSecurity,
            binding.chipAskGuest,
            binding.chipAskFeatures
        )
        val white = ContextCompat.getColor(this, R.color.white)
        val purple = ContextCompat.getColor(this, R.color.purple_700)

        chips.forEach { chip ->
            val isSelected = chip === active
            chip.setBackgroundResource(if (isSelected) R.drawable.bg_login_chip_active else R.drawable.bg_login_chip_idle)
            chip.setTextColor(if (isSelected) purple else white)
        }
    }

    private fun setNexiSleepingBubble() {
        speechJob?.cancel()
        binding.nexiLoginAvatar.setVoiceLevel(0f)
        binding.nexiLoginAvatar.setMood(NexiAvatarView.Mood.SLEEPING)
        binding.viewNexiStatusDot.setBackgroundResource(R.drawable.bg_nexi_sleep_dot)
        binding.tvNexiBubbleLabel.text = "NEXI"
        binding.tvNexiBubbleLabel.setTextColor(ContextCompat.getColor(this, R.color.slate_400))
        binding.tvNexiSpeech.setTextColor(ContextCompat.getColor(this, R.color.slate_400))
        binding.tvNexiSpeech.text = "..."
        binding.layoutNexiBubble.animate().alpha(0.78f).setDuration(300).start()
    }

    private fun restoreAwakeBubbleStyle(label: String) {
        binding.layoutNexiBubble.animate().alpha(1f).setDuration(180).start()
        binding.viewNexiStatusDot.setBackgroundResource(R.drawable.bg_nexi_online_dot)
        binding.tvNexiBubbleLabel.text = label
        binding.tvNexiBubbleLabel.setTextColor(ContextCompat.getColor(this, R.color.purple_700))
        binding.tvNexiSpeech.setTextColor(ContextCompat.getColor(this, R.color.slate_800))
    }

    private fun resetTapPlayState() {
        tapCooldownJob?.cancel()
        tapStreakCount = 0
        isGiggleActive = false
        isDizzyActive = false
    }

    private fun scheduleReturnToIdleAfterPlay(delayMs: Long) {
        tapCooldownJob?.cancel()
        tapCooldownJob = lifecycleScope.launch {
            delay(delayMs)
            if (!isAuthenticating && !isFinishing && !isDestroyed) {
                val mood = binding.nexiLoginAvatar.currentMood
                if (mood == NexiAvatarView.Mood.GIGGLE || mood == NexiAvatarView.Mood.DIZZY) {
                    binding.nexiLoginAvatar.setMood(NexiAvatarView.Mood.IDLE)
                    binding.tvNexiBubbleLabel.text = "NEXI"
                }
                isGiggleActive = false
                isDizzyActive = false
                tapStreakCount = 0
            }
        }
    }

    private fun nexiSpeak(
        message: String,
        moodWhileSpeaking: NexiAvatarView.Mood = NexiAvatarView.Mood.SPEAKING,
        restingMood: NexiAvatarView.Mood = NexiAvatarView.Mood.IDLE,
        label: String = "NEXI",
        keepSpeakingMood: Boolean = false
    ) {
        speechJob?.cancel()
        if (moodWhileSpeaking != NexiAvatarView.Mood.GIGGLE && moodWhileSpeaking != NexiAvatarView.Mood.DIZZY) {
            tapCooldownJob?.cancel()
            isGiggleActive = false
            isDizzyActive = false
        }
        restoreAwakeBubbleStyle(label)
        binding.nexiLoginAvatar.setMood(moodWhileSpeaking)

        // Pulso sutil de la burbuja
        binding.layoutNexiBubble.animate().cancel()
        binding.layoutNexiBubble.scaleX = 0.97f
        binding.layoutNexiBubble.scaleY = 0.97f
        binding.layoutNexiBubble.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180)
            .start()

        speechJob = lifecycleScope.launch {
            val sb = StringBuilder()
            val animateMouth = moodWhileSpeaking == NexiAvatarView.Mood.SPEAKING
            for (i in message.indices) {
                sb.append(message[i])
                binding.tvNexiSpeech.text = sb.toString()
                if (animateMouth) {
                    val voice = if (i % 3 == 0) 0.72f else if (i % 3 == 1) 0.35f else 0.58f
                    binding.nexiLoginAvatar.setVoiceLevel(voice)
                }
                delay(14L)
            }
            binding.nexiLoginAvatar.setVoiceLevel(0f)

            if (!keepSpeakingMood && !isAuthenticating) {
                delay(1100L)
                if (binding.nexiLoginAvatar.currentMood == moodWhileSpeaking) {
                    binding.nexiLoginAvatar.setMood(restingMood)
                    if (restingMood == NexiAvatarView.Mood.IDLE) {
                        binding.tvNexiBubbleLabel.text = "NEXI"
                    }
                }
            }
        }
    }

    private fun resetIdleTimer() {
        idleSleepJob?.cancel()
        if (isAuthenticating) return
        idleSleepJob = lifecycleScope.launch {
            delay(26_000L)
            if (!isAuthenticating && !isFinishing && !isDestroyed) {
                if (binding.nexiLoginAvatar.currentMood != NexiAvatarView.Mood.SLEEPING) {
                    highlightSelectedChip(null)
                    setNexiSleepingBubble()
                }
            }
        }
    }

    private fun setupValidationAndFormReactions() {
        // Reacción coherente al enfocar Correo
        binding.etLoginEmail.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus || isAuthenticating) return@setOnFocusChangeListener
            resetIdleTimer()
            highlightSelectedChip(null)
            val currentText = binding.etLoginEmail.text?.toString()?.trim().orEmpty()
            binding.nexiLoginAvatar.setMood(NexiAvatarView.Mood.TYPING_WATCH)
            updateNexiEmailGaze(currentText.length)

            val prompt = if (Patterns.EMAIL_ADDRESS.matcher(currentText).matches()) {
                tr(R.string.c_perfecto_ahora_tu_clave)
            } else {
                "Te leo 👀"
            }
            nexiSpeak(
                message = prompt,
                moodWhileSpeaking = NexiAvatarView.Mood.TYPING_WATCH,
                restingMood = NexiAvatarView.Mood.TYPING_WATCH,
                label = "NEXI",
                keepSpeakingMood = true
            )
        }

        // Reacción coherente al enfocar Contraseña (¡se tapa los ojitos!)
        binding.etLoginPassword.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus || isAuthenticating) return@setOnFocusChangeListener
            resetIdleTimer()
            highlightSelectedChip(null)
            if (isPasswordVisible) {
                binding.nexiLoginAvatar.setLookTarget(0f, 0.55f)
                nexiSpeak(
                    message = tr(R.string.c_ojo_que_nadie_mire_tu_pantalla),
                    moodWhileSpeaking = NexiAvatarView.Mood.WINK,
                    restingMood = NexiAvatarView.Mood.WINK,
                    label = "NEXI · PRIVACIDAD",
                    keepSpeakingMood = true
                )
            } else {
                nexiSpeak(
                    message = "No veo nada 🙈",
                    moodWhileSpeaking = NexiAvatarView.Mood.SHY_HIDE,
                    restingMood = NexiAvatarView.Mood.SHY_HIDE,
                    label = "NEXI · PRIVACIDAD",
                    keepSpeakingMood = true
                )
            }
        }

        // Ícono del ojito de contraseña -> Nexi espía o se vuelve a tapar
        binding.tilLoginPassword.setEndIconOnClickListener {
            if (isAuthenticating) return@setEndIconOnClickListener
            resetIdleTimer()
            isPasswordVisible = !isPasswordVisible

            val sel = binding.etLoginPassword.selectionEnd.coerceAtLeast(0)
            binding.etLoginPassword.transformationMethod =
                if (isPasswordVisible) null else PasswordTransformationMethod.getInstance()
            val newLen = binding.etLoginPassword.text?.length ?: 0
            binding.etLoginPassword.setSelection(sel.coerceAtMost(newLen))

            val endIconBtn = binding.tilLoginPassword.findViewById<View>(
                com.google.android.material.R.id.text_input_end_icon
            )
            if (endIconBtn is Checkable) {
                endIconBtn.isChecked = isPasswordVisible
            }

            NexiSoundManager.playPop(this)
            if (isPasswordVisible) {
                binding.nexiLoginAvatar.setLookTarget(0f, 0.55f)
                nexiSpeak(
                    message = tr(R.string.c_ojo_que_nadie_mire_tu_pantalla),
                    moodWhileSpeaking = NexiAvatarView.Mood.WINK,
                    restingMood = NexiAvatarView.Mood.WINK,
                    label = "NEXI · PRIVACIDAD",
                    keepSpeakingMood = true
                )
            } else {
                nexiSpeak(
                    message = tr(R.string.c_listo_ojos_cerrados),
                    moodWhileSpeaking = NexiAvatarView.Mood.SHY_HIDE,
                    restingMood = NexiAvatarView.Mood.SHY_HIDE,
                    label = "NEXI · PRIVACIDAD",
                    keepSpeakingMood = true
                )
            }
        }

        // Seguimiento de mirada en tiempo real al escribir Correo
        binding.etLoginEmail.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                resetIdleTimer()
                updateButtonState()
                if (isAuthenticating) return

                val email = s?.toString()?.trim().orEmpty()
                if (binding.etLoginEmail.hasFocus()) {
                    if (binding.nexiLoginAvatar.currentMood != NexiAvatarView.Mood.TYPING_WATCH) {
                        binding.nexiLoginAvatar.setMood(NexiAvatarView.Mood.TYPING_WATCH)
                        restoreAwakeBubbleStyle("NEXI")
                        binding.tvNexiSpeech.text = tr(R.string.c_te_leo)
                    }
                    updateNexiEmailGaze(email.length)
                }

                val isEmailValid = Patterns.EMAIL_ADDRESS.matcher(email).matches()
                if (isEmailValid && !hasNotifiedValidEmail) {
                    hasNotifiedValidEmail = true
                    binding.nexiLoginAvatar.triggerNod()
                    nexiSpeak(
                        message = tr(R.string.c_perfecto_ahora_tu_clave),
                        moodWhileSpeaking = NexiAvatarView.Mood.TYPING_WATCH,
                        restingMood = NexiAvatarView.Mood.TYPING_WATCH,
                        label = "NEXI",
                        keepSpeakingMood = true
                    )
                } else if (!isEmailValid) {
                    hasNotifiedValidEmail = false
                }
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        // Reacción al escribir Contraseña
        binding.etLoginPassword.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                resetIdleTimer()
                val readyNow = updateButtonState()
                if (isAuthenticating) return

                if (binding.etLoginPassword.hasFocus()) {
                    val expectedMood = if (isPasswordVisible) {
                        NexiAvatarView.Mood.WINK
                    } else {
                        NexiAvatarView.Mood.SHY_HIDE
                    }
                    if (binding.nexiLoginAvatar.currentMood != expectedMood) {
                        binding.nexiLoginAvatar.setMood(expectedMood)
                    }
                }

                if (readyNow && !hasNotifiedReadyToSubmit) {
                    hasNotifiedReadyToSubmit = true
                    binding.nexiLoginAvatar.triggerNod()
                    val readyMood = if (isPasswordVisible) NexiAvatarView.Mood.WINK else NexiAvatarView.Mood.SHY_HIDE
                    nexiSpeak(
                        message = tr(R.string.c_todo_listo_para_entrar),
                        moodWhileSpeaking = readyMood,
                        restingMood = readyMood,
                        label = "NEXI",
                        keepSpeakingMood = true
                    )
                } else if (!readyNow) {
                    hasNotifiedReadyToSubmit = false
                }
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        updateButtonState()
    }

    private fun updateNexiEmailGaze(charCount: Int) {
        val ratio = (charCount.coerceAtMost(28) / 28f)
        val lookX = -0.75f + (ratio * 1.50f)
        binding.nexiLoginAvatar.setLookTarget(lookX, 0.72f)
    }

    private fun updateButtonState(): Boolean {
        val email = binding.etLoginEmail.text.toString().trim()
        val password = binding.etLoginPassword.text.toString().trim()

        val isEmailValid = Patterns.EMAIL_ADDRESS.matcher(email).matches()
        val isPasswordValid = password.length >= 6
        val isValid = isEmailValid && isPasswordValid

        binding.btnLoginAction.isEnabled = isValid && !isAuthenticating

        val bgColor = if (isValid) {
            ContextCompat.getColor(this, R.color.purple_600)
        } else {
            ContextCompat.getColor(this, R.color.purple_100)
        }
        val textColor = if (isValid) {
            ContextCompat.getColor(this, R.color.white)
        } else {
            ContextCompat.getColor(this, R.color.purple_700)
        }
        binding.btnLoginAction.backgroundTintList = ColorStateList.valueOf(bgColor)
        binding.btnLoginAction.setTextColor(textColor)
        binding.btnLoginAction.alpha = if (isValid || isAuthenticating) 1f else 0.65f
        return isValid
    }

    private fun setAuthLoading(loading: Boolean, message: String? = null) {
        isAuthenticating = loading
        binding.progressLoginAction.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnLoginAction.text = if (loading) "" else tr(R.string.c_iniciar_sesion_2)
        binding.etLoginEmail.isEnabled = !loading
        binding.etLoginPassword.isEnabled = !loading
        binding.btnGoogleSignIn.isEnabled = !loading
        binding.btnContinueGuest.isEnabled = !loading
        binding.btnToggleLoginMode.isEnabled = !loading
        binding.btnForgotPassword.isEnabled = !loading
        updateButtonState()

        if (loading) {
            idleSleepJob?.cancel()
            highlightSelectedChip(null)
            NexiSoundManager.playThinking(this)
            nexiSpeak(
                message = message ?: "Un momento, verificando...",
                moodWhileSpeaking = NexiAvatarView.Mood.THINKING,
                restingMood = NexiAvatarView.Mood.THINKING,
                label = "NEXI",
                keepSpeakingMood = true
            )
        } else {
            resetIdleTimer()
        }
    }

    private fun nexiReactOffline() {
        NexiSoundManager.playAlert(this)
        binding.nexiLoginAvatar.triggerShake()
        highlightSelectedChip(null)
        nexiSpeak(
            message = tr(R.string.c_sin_conexion_pero_puedes_entrar_como),
            moodWhileSpeaking = NexiAvatarView.Mood.OFFLINE_CONFUSED,
            restingMood = NexiAvatarView.Mood.IDLE,
            label = "NEXI · SIN RED"
        )
    }

    private fun nexiReactError(friendlyMessage: String) {
        NexiSoundManager.playAlert(this)
        binding.nexiLoginAvatar.triggerShake()
        highlightSelectedChip(null)
        nexiSpeak(
            message = friendlyMessage,
            moodWhileSpeaking = NexiAvatarView.Mood.ALERT,
            restingMood = NexiAvatarView.Mood.IDLE,
            label = "NEXI"
        )
    }

    private fun animateEntry() {
        binding.frameNexiHost.alpha = 0f
        binding.frameNexiHost.scaleX = 0.68f
        binding.frameNexiHost.scaleY = 0.68f

        binding.layoutNexiBubble.alpha = 0f
        binding.layoutNexiBubble.translationX = 30f

        binding.scrollNexiChips.alpha = 0f
        binding.scrollNexiChips.translationY = 14f

        binding.layoutForm.alpha = 0f
        binding.layoutForm.translationY = 36f

        binding.frameNexiHost.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(560)
            .setInterpolator(OvershootInterpolator(1.25f))
            .start()

        binding.layoutNexiBubble.animate()
            .alpha(1f).translationX(0f)
            .setDuration(420)
            .setStartDelay(130)
            .start()

        binding.scrollNexiChips.animate()
            .alpha(1f).translationY(0f)
            .setDuration(380)
            .setStartDelay(200)
            .start()

        binding.layoutForm.animate()
            .alpha(1f).translationY(0f)
            .setDuration(460)
            .setStartDelay(160)
            .start()
    }

    private fun setupListeners() {
        binding.btnToggleLoginMode.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            startActivity(Intent(this, RegisterActivity::class.java))
        }

        binding.btnLoginAction.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            resetIdleTimer()

            if (!isNetworkAvailable()) {
                nexiReactOffline()
                return@setOnClickListener
            }

            val email = binding.etLoginEmail.text.toString().trim()
            val password = binding.etLoginPassword.text.toString().trim()

            if (email.isEmpty() || password.isEmpty()) {
                nexiReactError(tr(R.string.c_falta_completar_tu_correo_o_contrasena))
                return@setOnClickListener
            }

            login(email, password)
        }

        binding.btnGoogleSignIn.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            resetIdleTimer()

            if (!isNetworkAvailable()) {
                nexiReactOffline()
                return@setOnClickListener
            }
            signInWithGoogle()
        }

        binding.btnForgotPassword.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            resetIdleTimer()
            NexiSoundManager.playPop(this)
            nexiSpeak(
                message = tr(R.string.c_vamos_a_recuperar_tu_acceso),
                moodWhileSpeaking = NexiAvatarView.Mood.WINK,
                restingMood = NexiAvatarView.Mood.IDLE,
                label = "NEXI"
            )
            showForgotPasswordDialog()
        }

        binding.btnContinueGuest.setOnClickListener {
            if (isAuthenticating) return@setOnClickListener
            NexiSoundManager.playSuccess(this)
            binding.nexiLoginAvatar.triggerHop(5.5f)

            SessionManager.setLoginInProgress(this, false)
            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                .putString("user_role", "BUYER")
                .putBoolean("is_guest", true)
                .apply()
            com.gomezmart.app.util.NexiGuestTourController.markPendingForNewGuestSession(this)

            try {
                auth.signInAnonymously()
            } catch (_: Exception) {}

            val intent = Intent(this@LoginActivity, BuyerHomeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                putExtra(com.gomezmart.app.util.NexiGuestTourController.EXTRA_START_GUEST_TOUR, true)
            }
            startActivity(intent)
            finish()
        }

        binding.btnPrivacyPolicyLink.setOnClickListener {
            resetIdleTimer()
            NexiSoundManager.playPop(this)
            val policyUrl = "https://sites.google.com/view/polticadeprivacidad-gomezmart/p%C3%A1gina-principal"
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(policyUrl)))
            } catch (_: Exception) {
                Toast.makeText(this, tr(R.string.c_no_se_encontro_un_navegador_para), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun signInWithGoogle() {
        setAuthLoading(true, "Abriendo Google... ⚡")
        lifecycleScope.launch {
            val outcome = GoogleAuthHelper.requestGoogleSignIn(this@LoginActivity)
            handleGoogleSignInOutcome(outcome)
        }
    }

    private fun firebaseAuthWithGoogle(idToken: String) {
        setAuthLoading(true, tr(R.string.c_sincronizando_con_google))
        SessionManager.setLoginInProgress(this@LoginActivity, true)

        val credential = GoogleAuthProvider.getCredential(idToken, null)
        auth.signInWithCredential(credential).addOnCompleteListener(this@LoginActivity) { task ->
            if (task.isSuccessful) {
                val user = auth.currentUser
                if (user == null) {
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                    setAuthLoading(false)
                    nexiReactError(tr(R.string.c_no_pude_cargar_tu_cuenta_de))
                    return@addOnCompleteListener
                }

                syncUserProfileAndProceed(user, isGoogleSignIn = true)
            } else {
                SessionManager.setLoginInProgress(this@LoginActivity, false)
                setAuthLoading(false)
                val (message, _) = GoogleAuthHelper.formatFirebaseGoogleAuthError(
                    exception = task.exception,
                    isLinking = false
                )
                nexiReactError(message)
            }
        }
    }

    private fun login(e: String, p: String) {
        setAuthLoading(true, "Un momento, verificando...")
        SessionManager.setLoginInProgress(this@LoginActivity, true)

        auth.signInWithEmailAndPassword(e, p).addOnCompleteListener { task ->
            if (task.isSuccessful) {
                val user = auth.currentUser
                if (user != null) {
                    syncUserProfileAndProceed(user, isGoogleSignIn = false)
                } else {
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                    setAuthLoading(false)
                    nexiReactError(tr(R.string.c_no_pude_completar_el_acceso_intenta))
                }
            } else {
                SessionManager.setLoginInProgress(this@LoginActivity, false)
                setAuthLoading(false)
                val ex = task.exception
                val friendly = when (ex) {
                    is FirebaseNetworkException -> {
                        nexiReactOffline()
                        return@addOnCompleteListener
                    }
                    is FirebaseAuthInvalidUserException ->
                        tr(R.string.c_ese_correo_no_me_suena_creamos)
                    is FirebaseAuthInvalidCredentialsException ->
                        tr(R.string.c_mmm_esa_clave_no_me_coincide)
                    else ->
                        tr(R.string.c_no_pude_validar_esos_datos_revisa)
                }
                nexiReactError(friendly)
            }
        }
    }

    private fun syncUserProfileAndProceed(
        user: FirebaseUser,
        isGoogleSignIn: Boolean
    ) {
        lifecycleScope.launch {
            val uid = user.uid
            val email = user.email ?: ""
            val defaultName = user.displayName ?: ""
            val defaultPhoto = user.photoUrl?.toString() ?: ""

            try {
                // Solo limpiar datos locales si cambió de cuenta o hay datos sucios de otro usuario (0ms si es mismo UID)
                val wipedPrevious = SessionManager.clearSessionDataIfNeeded(this@LoginActivity, uid)
                if (wipedPrevious) {
                    SessionManager.setLoginInProgress(this@LoginActivity, true)
                }
                SessionManager.markAuthenticatedUid(this@LoginActivity, uid)

                // Lectura paralela en 1 solo RTT (users/{uid}, profile/info, settings y access_keys)
                var bootstrap = AuthBootstrapRepository.fetchSessionBootstrap(db, user)
                if (!bootstrap.identityVerified) {
                    // La red falló o tardó: reintentar una vez con más margen antes de decidir nada.
                    setAuthLoading(true, tr(R.string.c_la_conexion_esta_lenta_verificando_tu))
                    bootstrap = AuthBootstrapRepository.fetchSessionBootstrap(db, user, timeoutMs = 12_000L)
                }
                if (!bootstrap.identityVerified) {
                    // Sin poder leer la cuenta NO se asume que es nueva (eso mandaba a "Registrar").
                    showAccountCheckFailed(user, isGoogleSignIn)
                    return@launch
                }
                val profileDoc = bootstrap.profileDoc
                val rootDoc = bootstrap.rootDoc

                // Bloquear acceso si la cuenta fue suspendida por el Admin Web (`is_banned: true`)
                val isAccountBanned = (rootDoc != null && com.gomezmart.app.util.ModerationReportHelper.isDocBanned(rootDoc)) ||
                    (profileDoc != null && com.gomezmart.app.util.ModerationReportHelper.isDocBanned(profileDoc))
                if (isAccountBanned) {
                    val banReason = (rootDoc?.let { com.gomezmart.app.util.ModerationReportHelper.getBanReason(it) }.orEmpty())
                        .ifBlank { profileDoc?.let { com.gomezmart.app.util.ModerationReportHelper.getBanReason(it) }.orEmpty() }
                    try { auth.signOut() } catch (_: Exception) {}
                    AuthBootstrapRepository.clearCache()
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                    setAuthLoading(false)
                    nexiReactError(tr(R.string.c_esta_cuenta_se_encuentra_suspendida))
                    val detail = if (banReason.isNotBlank()) {
                        tr(R.string.c_tu_cuenta_de_gomezmart_esta_suspendida, banReason)
                    } else {
                        tr(R.string.c_tu_cuenta_de_gomezmart_se_encuentra)
                    }
                    AlertDialog.Builder(this@LoginActivity)
                        .setTitle(tr(R.string.c_cuenta_suspendida))
                        .setMessage(detail)
                        .setPositiveButton(tr(R.string.c_entendido), null)
                        .setNeutralButton(tr(R.string.c_contactar_soporte)) { _, _ ->
                            showReportErrorDialog(this@LoginActivity)
                        }
                        .show()
                    return@launch
                }

                // Bloquear acceso si la cuenta duplicada fue consolidada (MERGED) o eliminada (DELETED) por el Admin Web
                val rootAccountStatus = rootDoc?.getString("accountStatus")?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
                if (rootAccountStatus == "MERGED" || rootAccountStatus == "DELETED") {
                    try { auth.signOut() } catch (_: Exception) {}
                    AuthBootstrapRepository.clearCache()
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                    setAuthLoading(false)
                    val title = if (rootAccountStatus == "MERGED") "🔄 Cuenta consolidada" else "ℹ️ Cuenta inactiva"
                    val msg = if (rootAccountStatus == "MERGED") {
                        tr(R.string.c_esta_cuenta_duplicada_fue_fusionada_con)
                    } else {
                        tr(R.string.c_esta_cuenta_fue_eliminada_y_ya)
                    }
                    nexiReactError(msg)
                    AlertDialog.Builder(this@LoginActivity)
                        .setTitle(title)
                        .setMessage(msg)
                        .setPositiveButton(tr(R.string.c_entendido), null)
                        .show()
                    return@launch
                }

                val cloudName = profileDoc?.getString("name")
                    ?: profileDoc?.getString("user_full_name")
                    ?: rootDoc?.getString("name")
                    ?: rootDoc?.getString("user_full_name")
                    ?: ""

                // Datos personales: primero users/{uid}/private/contact; profile/info y raíz como respaldo.
                val sync = com.gomezmart.app.util.UserProfileSyncHelper
                val contact = sync.fetchPrivateContact(db, user.uid)
                val profileData = profileDoc?.data
                val rootData = rootDoc?.data
                val cloudEmail = sync.contactValue(listOf("email", "user_email"), contact, profileData, rootData)
                    ?: email

                // Cuenta existente = perfil completo en la nube, o rastros claros de una cuenta ya usada
                // (username, negocios, perfil) aunque le falte el nombre; en ese caso se usa el de Google.
                val hasExistingAccountInCloud = SessionManager.isProfileComplete(cloudName, cloudEmail) ||
                    bootstrap.hasAccountFootprint
                val name = cloudName.ifBlank { defaultName }

                val googlePhoto = user.providerData.firstOrNull { it.providerId == "google.com" }?.photoUrl?.toString()
                    ?: defaultPhoto.takeIf { it.isNotBlank() }
                    ?: getSharedPreferences("AppPrefs", MODE_PRIVATE).getString("google_photo_url", null)

                val rawCloudPhoto = profileDoc?.getString("photoUrl")
                    ?: profileDoc?.getString("user_photo_url")
                    ?: rootDoc?.getString("photoUrl")
                    ?: rootDoc?.getString("user_photo_url")

                val photo = if (isGoogleSignIn && !googlePhoto.isNullOrEmpty()) {
                    googlePhoto
                } else {
                    rawCloudPhoto ?: defaultPhoto
                }
                val phone = sync.contactValue(listOf("phone", "user_phone", "phoneE164"), contact, profileData, rootData) ?: ""
                val dni = sync.contactValue(listOf("dni", "user_dni"), contact, profileData, rootData) ?: ""
                val address = sync.contactValue(listOf("address", "user_address"), contact, profileData, rootData) ?: ""
                val allowDirectorySearch = profileDoc?.getBoolean("allowDirectorySearch")
                    ?: rootDoc?.getBoolean("allowDirectorySearch")
                    ?: true
                val shareContactWithFriends = profileDoc?.getBoolean("shareContactWithFriends")
                    ?: rootDoc?.getBoolean("shareContactWithFriends")
                    ?: false
                val messagePrivacy = profileDoc?.getString("messagePrivacy")
                    ?: rootDoc?.getString("messagePrivacy")
                val bizTitle = profileDoc?.getString("businessTitle")
                    ?: rootDoc?.getString("businessTitle")
                    ?: "Comprador"

                val cloudCurrencyCode = profileDoc?.getString("currency_code")
                    ?: rootDoc?.getString("currency_code")
                if (!cloudCurrencyCode.isNullOrEmpty()) {
                    val cloudCountryCode = profileDoc?.getString("country_code")
                        ?: rootDoc?.getString("country_code")
                    com.gomezmart.app.util.CurrencyManager.setCurrency(
                        this@LoginActivity,
                        com.gomezmart.app.util.CurrencyManager.findByCodeAndCountry(cloudCurrencyCode, cloudCountryCode),
                        syncToCloud = false
                    )
                }
                com.gomezmart.app.util.AppLanguage.applyFromCloud(
                    this@LoginActivity,
                    profileDoc?.getString("language") ?: rootDoc?.getString("language")
                )

                // CASO ESPECIAL: Usuario nuevo que entra por primera vez con Google
                if (isGoogleSignIn && !hasExistingAccountInCloud) {
                    celebrateAndNavigate(
                        welcomeText = "¡Genial! Completemos tu perfil ✨",
                        intent = Intent(this@LoginActivity, RegisterActivity::class.java).apply {
                            putExtra("EXTRA_GOOGLE_PREFILL", true)
                        }
                    )
                    return@launch
                }

                val profileComplete = SessionManager.isProfileComplete(name, email)
                val existingUsername = rootDoc?.getString("username")?.trim().orEmpty()
                if (existingUsername.isNotBlank()) {
                    getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                        .putString("user_username", existingUsername)
                        .apply()
                } else if (profileComplete) {
                    // Backfill silencioso de @username + identity_claims en background para cuentas legacy
                    val appCtx = applicationContext
                    lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val outcome = com.gomezmart.app.util.IdentityGovernanceClient.claimUserIdentity(
                            displayName = name,
                            email = email,
                            phone = phone,
                            allowDirectorySearch = allowDirectorySearch,
                            shareContactWithFriends = shareContactWithFriends,
                            businessTitle = bizTitle,
                            photoUrl = photo
                        )
                        if (outcome is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.Success && outcome.username.isNotBlank()) {
                            appCtx.getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                                .putString("user_username", outcome.username)
                                .apply()
                        }
                    }
                }

                // Hidratar caché local del rol canónico y recalcular en segundo plano desde negocios reales en Firestore
                com.gomezmart.app.util.AccountRoleResolver.cacheFromFirestoreDoc(this@LoginActivity, rootDoc ?: profileDoc)
                val appCtxForRole = applicationContext
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                            context = appCtxForRole,
                            db = db,
                            uid = uid,
                            userEmail = email,
                            force = true
                        )
                    } catch (_: Exception) {}
                }

                // Publicar perfil atómicamente en segundo plano (users + profile/info + user_directory) sin bloquear login
                UserProfileSyncHelper.publishProfileAtomic(
                    db = db,
                    uid = uid,
                    fullName = name,
                    email = email,
                    phone = phone,
                    dni = dni,
                    address = address,
                    photoUrl = photo,
                    businessTitle = bizTitle,
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    messagePrivacy = messagePrivacy,
                    awaitCompletion = false
                )

                SessionManager.saveProfileLocally(
                    context = this@LoginActivity,
                    fullName = name,
                    email = email,
                    phone = phone,
                    dni = dni,
                    address = address,
                    photoUrl = photo,
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    messagePrivacy = messagePrivacy,
                    verified = profileComplete
                )

                if (profileComplete) {
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                }

                // Aplicar settings ya descargados en paralelo (0 lecturas adicionales)
                var detectedBusinessType: String? = null
                val onlineByType = mutableMapOf<String, Boolean>()
                if (bootstrap.settingsDocs.isNotEmpty()) {
                    val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                    bootstrap.settingsDocs.forEach { doc ->
                        val docId = doc.id.uppercase()
                        val typeFromDoc = (doc.getString("business_type") ?: doc.getString("businessType") ?: docId).uppercase()
                        val bizName = doc.getString("business_name") ?: doc.getString("name") ?: ""
                        val logo = doc.getString("business_logo_url")

                        val targetType = when {
                            typeFromDoc.contains("LOAN") || docId.contains("LOAN") -> "LOANS"
                            typeFromDoc.contains("HOTEL") || docId.contains("HOTEL") -> "HOTEL"
                            typeFromDoc.contains("PRODUCT") || docId.contains("PRODUCT") || docId.contains("STORE") -> "PRODUCTS"
                            else -> "PRODUCTS"
                        }
                        // Documentos generales ("business", "business_info") no son un sistema: si se
                        // tomaban como Tienda, una tienda borrada volvía a aparecer al iniciar sesión.
                        val isGenericDoc = docId == "BUSINESS" || docId == "BUSINESS_INFO" ||
                            typeFromDoc == "BUSINESS_INFO" || typeFromDoc.isBlank()
                        if (!isGenericDoc) {
                            if (detectedBusinessType == null) {
                                detectedBusinessType = targetType
                            }
                            if (bizName.isNotEmpty()) bizPrefs.putString("${targetType}_name", bizName)
                            if (!logo.isNullOrEmpty()) bizPrefs.putString("${targetType}_logo_url", logo)
                        }
                        // Respetar el tipo ya guardado (como BusinessRealtimeSyncEngine): cambiarlo hace que
                        // un lector con getLong/getInt cierre la app con ClassCastException.
                        val existingAll = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).all
                        doc.data?.forEach { (k, v) ->
                            if (k != "business_type") {
                                val existing = existingAll[k]
                                when (v) {
                                    is String -> if (existing == null || existing is String) bizPrefs.putString(k, v)
                                    is Boolean -> if (existing == null || existing is Boolean) bizPrefs.putBoolean(k, v)
                                    is Number -> when (existing) {
                                        is Float -> bizPrefs.putFloat(k, v.toFloat())
                                        is Int -> bizPrefs.putInt(k, v.toInt())
                                        is Long -> bizPrefs.putLong(k, v.toLong())
                                        null -> if (v is Double || v is Float) bizPrefs.putFloat(k, v.toFloat())
                                            else bizPrefs.putLong(k, v.toLong())
                                        else -> Unit
                                    }
                                }
                            }
                        }
                        // En la nube se llama "is_online", pero Inicio, el menú y el perfil leen
                        // "<TIPO>_is_online" / "is_online_store": sin esto, tras reinstalar, una tienda
                        // publicada aparecía como "Modo privado · Sin publicar".
                        val onlineRaw = doc.get("is_online") ?: doc.get("is_online_store")
                        val isOnline = when (onlineRaw) {
                            is Boolean -> onlineRaw
                            is String -> onlineRaw.equals("true", ignoreCase = true)
                            else -> null
                        }
                        if (isOnline != null && !isGenericDoc) {
                            bizPrefs.putBoolean("${targetType}_is_online", isOnline)
                            onlineByType[targetType] = isOnline
                        }
                    }
                    if (detectedBusinessType != null) {
                        bizPrefs.putString("business_type", detectedBusinessType)
                        detectedBusinessType?.let { type ->
                            onlineByType[type]?.let { bizPrefs.putBoolean("is_online_store", it) }
                        }
                    }
                    bizPrefs.apply()
                }

                if (detectedBusinessType == null && rootDoc != null) {
                    val bType = (rootDoc.getString("business_type") ?: rootDoc.getString("businessType") ?: "").uppercase()
                    if (bType.contains("LOAN")) detectedBusinessType = "LOANS"
                    else if (bType.contains("HOTEL")) detectedBusinessType = "HOTEL"
                    else if (bType.contains("PRODUCT") || bType.contains("STORE")) detectedBusinessType = "PRODUCTS"
                }

                // Tareas secundarias en background sin frenar la transición
                FavoritesManager.loadFromFirebase(this@LoginActivity)
                FcmHelper.initUserFcm(this@LoginActivity, force = true)
                com.gomezmart.app.accountswitch.AccountSwitcher.onLoginCompleted(
                    this@LoginActivity, name, cloudEmail.ifBlank { email }, photo
                )

                val targetActivity = if (profileComplete) {
                    WelcomeRoleActivity::class.java
                } else {
                    ProfileSetupActivity::class.java
                }

                val firstName = name.trim().split(" ").firstOrNull().orEmpty()
                val welcomeMsg = if (firstName.isNotBlank()) {
                    tr(R.string.c_bienvenido, firstName)
                } else {
                    tr(R.string.c_bienvenido_2)
                }

                celebrateAndNavigate(
                    welcomeText = welcomeMsg,
                    intent = Intent(this@LoginActivity, targetActivity).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("LoginActivity", "Error syncing user profile: ${e.message}")
                // Con el nombre de Google/Firebase vacío esto mandaba a completar el perfil como si
                // la cuenta fuera nueva: mejor pedir reintentar.
                if (SessionManager.isPlaceholderName(defaultName)) {
                    showAccountCheckFailed(user, isGoogleSignIn)
                    return@launch
                }
                val profileComplete = SessionManager.isProfileComplete(defaultName, email)
                SessionManager.saveProfileLocally(
                    context = this@LoginActivity,
                    fullName = defaultName,
                    email = email,
                    photoUrl = defaultPhoto,
                    verified = profileComplete
                )
                if (profileComplete) {
                    SessionManager.setLoginInProgress(this@LoginActivity, false)
                }

                val targetActivity = if (profileComplete) {
                    WelcomeRoleActivity::class.java
                } else {
                    ProfileSetupActivity::class.java
                }
                celebrateAndNavigate(
                    welcomeText = "¡Listo, vamos adentro! 🚀",
                    intent = Intent(this@LoginActivity, targetActivity).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                )
            }
        }
    }

    /**
     * No se pudo leer la cuenta en la nube (red caída o lenta). Antes esto se tomaba como "cuenta nueva"
     * y llevaba a Registrar; ahora se ofrece reintentar sin tocar nada.
     */
    private fun showAccountCheckFailed(user: FirebaseUser, isGoogleSignIn: Boolean) {
        if (isFinishing || isDestroyed) return
        setAuthLoading(false)
        nexiReactOffline()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_no_pude_verificar_tu_cuenta))
            .setMessage(tr(R.string.c_tu_sesion_es_correcta_pero_la))
            .setCancelable(false)
            .setPositiveButton(tr(R.string.c_reintentar)) { _, _ ->
                setAuthLoading(true, "Un momento, verificando...")
                syncUserProfileAndProceed(user, isGoogleSignIn)
            }
            .setNegativeButton(tr(R.string.c_cancelar)) { _, _ ->
                try { auth.signOut() } catch (_: Exception) {}
                AuthBootstrapRepository.clearCache()
                SessionManager.setLoginInProgress(this, false)
            }
            .show()
    }

    private suspend fun celebrateAndNavigate(welcomeText: String, intent: Intent) {
        NexiSoundManager.playSuccess(this@LoginActivity)
        restoreAwakeBubbleStyle("NEXI")
        binding.nexiLoginAvatar.setMood(NexiAvatarView.Mood.HAPPY)
        binding.nexiLoginAvatar.triggerHop(6.5f, 0.42f)
        binding.tvNexiSpeech.text = welcomeText
        delay(180L)
        startActivity(intent)
        finish()
    }

    private fun showForgotPasswordDialog() {
        val prefillEmail = binding.etLoginEmail.text?.toString()?.trim().orEmpty()
        val input = EditText(this).apply {
            hint = tr(R.string.c_correo_ejemplo_com)
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            if (prefillEmail.isNotEmpty()) setText(prefillEmail)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 10)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_restablecer_contrasena))
            .setMessage(tr(R.string.c_ingresa_tu_correo_electronico_y_te))
            .setView(container)
            .setPositiveButton(tr(R.string.c_enviar_enlace)) { _, _ ->
                val email = input.text.toString().trim()
                if (email.isNotEmpty() && Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    auth.sendPasswordResetEmail(email)
                        .addOnSuccessListener {
                            NexiSoundManager.playSuccess(this)
                            binding.nexiLoginAvatar.triggerHop(5.5f)
                            nexiSpeak(
                                message = tr(R.string.c_enviado_revisa_tu_bandeja_en, email),
                                moodWhileSpeaking = NexiAvatarView.Mood.HAPPY,
                                restingMood = NexiAvatarView.Mood.IDLE,
                                label = "NEXI"
                            )
                            Toast.makeText(this, tr(R.string.c_enlace_enviado_a, email), Toast.LENGTH_LONG).show()
                        }
                        .addOnFailureListener { err ->
                            nexiReactError(tr(R.string.c_no_pude_enviar_el_enlace, err.localizedMessage ?: "verifica el correo"))
                        }
                } else {
                    nexiReactError(tr(R.string.c_necesito_un_correo_valido_para_enviarte))
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }
}
