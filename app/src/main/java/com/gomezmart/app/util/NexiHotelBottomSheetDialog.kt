package com.gomezmart.app.util

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.LayoutDialogNexiHotelBottomSheetBinding
import kotlinx.coroutines.launch

/**
 * Diálogo BottomSheet para interactuar de forma rápida con Nexi en el sistema hotelero.
 */
class NexiHotelBottomSheetDialog : BottomSheetDialogFragment() {

    private var _binding: LayoutDialogNexiHotelBottomSheetBinding? = null
    private val binding get() = _binding!!

    var onHideCompanionRequested: (() -> Unit)? = null
    var onActionCompleted: (() -> Unit)? = null
    /** Pregunta que se envía sola al abrir (aviso de la mañana, cierre de caja). */
    var initialQuery: String? = null
    /** Manos libres: después de hablar, Nexi vuelve a escuchar solo. Se activa con pulsación larga en el micrófono. */
    private var handsFree = false

    private var speechRecognizer: android.speech.SpeechRecognizer? = null
    private var isListeningVoice = false
    private var characterAnimator: NexiCharacterAnimator? = null
    private var micPulseAnimator: AnimatorSet? = null
    private var textToSpeech: android.speech.tts.TextToSpeech? = null
    private var isTtsReady = false
    private var isTtsSpeaking = false
    private var isTextAnimating = false
    private var pendingCelebrateAfterReply = false
    private var pendingReactionAfterReply = NexiHotelBrain.ReactionType.NONE
    private var completedActionInSession = false
    private var hiddenByUser = false
    private var isClosingAnimated = false
    private var wasDraggedToDismiss = false
    private var bottomSheetBehavior: com.google.android.material.bottomsheet.BottomSheetBehavior<View>? = null
    private var bottomSheetContainer: View? = null
    private var typingJob: kotlinx.coroutines.Job? = null
    private var inlineFormController: NexiInlineFormController? = null
    /** Acciones encadenadas que esperan su turno de confirmación (etapa 2 del agente). */
    private val pendingFormQueue = ArrayDeque<NexiInlineAction>()
    private var currentActionableAlerts: List<NexiAlert> = emptyList()
    private var currentAlertIndex: Int = 0
    private var activeUndoToken: NexiUndoToken? = null
    private val sessionFeedEntries = mutableListOf<NexiChatEntry>()

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val dialog = super.onCreateDialog(savedInstanceState) as com.google.android.material.bottomsheet.BottomSheetDialog
        dialog.dismissWithAnimation = true
        dialog.window?.let { win ->
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(win, false)
            @Suppress("DEPRECATION")
            win.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                bottomSheetContainer = sheet
                sheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = com.google.android.material.bottomsheet.BottomSheetBehavior.from(sheet)
                bottomSheetBehavior = behavior
                behavior.isHideable = true
                behavior.skipCollapsed = true
                behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED

                // Reacción divertida en vivo mientras el usuario desliza el panel con el dedo
                behavior.addBottomSheetCallback(object : com.google.android.material.bottomsheet.BottomSheetBehavior.BottomSheetCallback() {
                    override fun onStateChanged(bottomSheet: View, newState: Int) {
                        when (newState) {
                            com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_DRAGGING -> {
                                wasDraggedToDismiss = true
                            }
                            com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED -> {
                                if (wasDraggedToDismiss && !isClosingAnimated) {
                                    wasDraggedToDismiss = false
                                    // Si el usuario soltó y decidió quedarse, Nexi celebra contento
                                    characterAnimator?.onSheetSlideCancelled()
                                    _binding?.cardNexiHeaderAvatar?.animate()
                                        ?.scaleX(1f)?.scaleY(1f)?.rotation(0f)
                                        ?.setDuration(220L)
                                        ?.setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                                        ?.start()
                                }
                            }
                            com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_HIDDEN -> {
                                if (isAdded) {
                                    dismissAllowingStateLoss()
                                }
                            }
                            else -> {}
                        }
                    }

                    override fun onSlide(bottomSheet: View, slideOffset: Float) {
                        if (isClosingAnimated) return
                        // En BottomSheet con skipCollapsed=true, slideOffset va de 0f (expandido) a -1f (oculto)
                        val pullProgress = (-slideOffset).coerceIn(0f, 1f)
                        characterAnimator?.onSheetSlide(pullProgress)
                        _binding?.cardNexiHeaderAvatar?.let { card ->
                            val scale = 1f - pullProgress * 0.14f
                            card.scaleX = scale
                            card.scaleY = scale
                            card.rotation = kotlin.math.sin(pullProgress * 9f) * 6f
                        }
                    }
                })
            }
        }
        return dialog
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = LayoutDialogNexiHotelBottomSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    private fun resolveBusinessType(ctx: Context): String {
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return when (prefs.getString("business_type", "PRODUCTS")) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }
    }

    private fun getDefaultPromptForSystem(bType: String, ctx: Context? = context): String {
        return when (bType) {
            "HOTEL" -> tr(R.string.c_que_deseas_hacer_en_el_hotel)
            "LOANS" -> tr(R.string.c_que_revisamos_hoy_de_tus_prestamos)
            else -> tr(R.string.c_que_revisamos_hoy_de_tus_ventas)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.let { act -> view.post { NexiLanguageNotice.showOnce(act) } }
        setupKeyboardInsets()
        setupTextToSpeech()
        setupAudioToggle()
        setupListeners()
        // Pausa y despega suavemente la burbuja flotante detrás para evitar animaciones duplicadas
        // y evitar que Nexi se quede dormido detrás mientras chateas.
        resolveHostCompanion()?.animateLaunchIntoDialog()

        characterAnimator = NexiCharacterAnimator(binding.ivNexiAvatarCenter, binding.viewNexiShadowCenter)
        characterAnimator?.startLivingLoop()
        playOpenTransition()
        updateQuotaUi()

        val ctx = requireContext()
        val bType = resolveBusinessType(ctx)

        setupInlineFormController()
        setupQuickShortcuts(bType)
        val startQuery = initialQuery?.takeIf { it.isNotBlank() }
                initialQuery?.takeIf { it.isNotBlank() }?.let { q ->
            initialQuery = null
            view.postDelayed({ if (_binding != null && isAdded) executeQuery(q) }, 700L)
        }
        if (startQuery == null) view.postDelayed({ if (_binding != null && isAdded) resumePendingWork() }, 500L)
        observePersistentAlerts()

        val quotaStatus = NexiQuotaManager.getQuotaStatus(ctx)
        if (quotaStatus.isFreeUser && !quotaStatus.canMakeQuery) {
            applyNormalResponseCard()
            binding.cardNexiAlertAction.visibility = View.GONE
            val featuresText = when (bType) {
                "HOTEL" -> "gestión hotelera, registro de huéspedes por voz y estadísticas"
                "LOANS" -> "gestión de préstamos, cobranzas por voz, gastos y análisis de cartera"
                else -> "control de ventas, inventario, deudores, gastos por voz y estadísticas"
            }
            val proLimit = AppRemoteConfigGuard.getNexiDailyLimit(ctx, BillingManager.TIER_PRO_15)
            val vipLimit = AppRemoteConfigGuard.getNexiDailyLimit(ctx, BillingManager.TIER_VIP_30)
            setFormattedResponse(tr(R.string.c_ya_usaste_tus_pruebas_gratis_de, quotaStatus.limit, proLimit, vipLimit, featuresText))
            characterAnimator?.playGreetingWave()
        } else if (quotaStatus.isFreeUser && quotaStatus.canMakeQuery) {
            applyNormalResponseCard()
            binding.cardNexiAlertAction.visibility = View.GONE
            setFormattedResponse(tr(R.string.c_hola_soy_nexi_tienes_de_pruebas, quotaStatus.remaining, quotaStatus.limit, getDefaultPromptForSystem(bType, ctx)))
            characterAnimator?.playGreetingWave()
        } else if (!quotaStatus.canMakeQuery) {
            applyNormalResponseCard()
            binding.cardNexiAlertAction.visibility = View.GONE
            setFormattedResponse(tr(R.string.c_has_completado_tus_consultas_ia_de, quotaStatus.limit))
            characterAnimator?.playShiftGreeting(ctx)
        } else if (bType == "HOTEL" && activity is NexiCheckInFormFiller) {
            applyNormalResponseCard()
            setFormattedResponse(tr(R.string.c_estoy_contigo_en_la_ficha_de))
            binding.cardNexiAlertAction.visibility = View.GONE
            characterAnimator?.playShiftGreeting(ctx)
        } else {
            applyNormalResponseCard()
            binding.cardNexiAlertAction.visibility = View.GONE
            setFormattedResponse(getDefaultPromptForSystem(bType, ctx))
            characterAnimator?.playShiftGreeting(ctx)
        }
    }

    private fun setupInlineFormController() {
        val ctx = context ?: return
        inlineFormController = NexiInlineFormController(
            context = ctx,
            binding = binding,
            scope = viewLifecycleOwner.lifecycleScope,
            onSubmitAction = { action -> runInlineAction(action) },
            onQuickCheckInSubmit = { roomId, guestName, guestDoc, guestPhone, nights, deposit ->
                runQuickCheckIn(roomId, guestName, guestDoc, guestPhone, nights, deposit)
            },
            onFormClosed = {
                characterAnimator?.playWink()
                showNextQueuedForm(skipped = true)
            }
        )
    }

    private fun observePersistentAlerts() {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            // Refrescar alertas reales desde Room sin borrar emergencias pendientes
            val fresh = NexiAlertCenter.refreshAlerts(ctx)
            syncHostCompanionAlerts(fresh)
            NexiAlertCenter.alertsFlow.collect { alerts ->
                if (_binding == null || !isAdded) return@collect
                val actionable = alerts.filter {
                    it.severity == NexiAlertSeverity.EMERGENCY || it.severity == NexiAlertSeverity.WARNING
                }
                currentActionableAlerts = actionable
                if (currentAlertIndex >= actionable.size) {
                    currentAlertIndex = 0
                }
                renderPinnedEmergencyBanner()
                syncHostCompanionAlerts(alerts)
            }
        }
    }

    private fun syncHostCompanionAlerts(alerts: List<NexiAlert>) {
        val act = activity ?: return
        (act as? com.gomezmart.app.MainActivity)?.getGlobalNexiCompanion()?.syncPersistentAlerts(alerts)
        NexiFloatingCompanionHelper.getCompanion(act)?.syncPersistentAlerts(alerts)
    }

    private fun renderPinnedEmergencyBanner() {
        val b = _binding ?: return
        val ctx = context ?: return
        if (currentActionableAlerts.isEmpty()) {
            b.cardNexiPinnedEmergency.visibility = View.GONE
            b.cardNexiResponseContainer.visibility = View.VISIBLE
            return
        }

        val alert = currentActionableAlerts[currentAlertIndex.coerceIn(0, currentActionableAlerts.lastIndex)]
        val isEmergency = alert.severity == NexiAlertSeverity.EMERGENCY

        b.cardNexiPinnedEmergency.visibility = View.VISIBLE
        b.cardNexiPinnedEmergency.setCardBackgroundColor(Color.parseColor(if (isEmergency) "#FEF2F2" else "#F5F3FF"))
        b.cardNexiPinnedEmergency.strokeColor = Color.parseColor(if (isEmergency) "#FECACA" else "#DDD6FE")

        b.tvPinnedAlertBadge.text = alert.badgeLabel
        b.tvPinnedAlertBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isEmergency) "#FEE2E2" else "#EDE9FE"))
        b.tvPinnedAlertBadge.setTextColor(Color.parseColor(if (isEmergency) "#B91C1C" else "#6D28D9"))

        b.tvPinnedAlertTitle.text = alert.title
        if (!alert.metadataLine.isNullOrBlank()) {
            b.tvPinnedAlertMeta.visibility = View.VISIBLE
            b.tvPinnedAlertMeta.text = alert.metadataLine
            b.tvPinnedAlertMeta.setTextColor(Color.parseColor(if (isEmergency) "#7F1D1D" else "#5B21B6"))
        } else {
            b.tvPinnedAlertMeta.visibility = View.GONE
        }

        if (currentActionableAlerts.size > 1) {
            b.layoutPinnedAlertPager.visibility = View.VISIBLE
            b.tvPinnedAlertCounter.text = "${currentAlertIndex + 1} / ${currentActionableAlerts.size}"
            val pagerColor = Color.parseColor(if (isEmergency) "#991B1B" else "#5B21B6")
            b.tvPinnedAlertCounter.setTextColor(pagerColor)
            b.btnPinnedAlertPrev.setTextColor(pagerColor)
            b.btnPinnedAlertNext.setTextColor(pagerColor)
            b.btnPinnedAlertPrev.setOnClickListener {
                currentAlertIndex = if (currentAlertIndex <= 0) currentActionableAlerts.lastIndex else currentAlertIndex - 1
                renderPinnedEmergencyBanner()
            }
            b.btnPinnedAlertNext.setOnClickListener {
                currentAlertIndex = if (currentAlertIndex >= currentActionableAlerts.lastIndex) 0 else currentAlertIndex + 1
                renderPinnedEmergencyBanner()
            }
        } else {
            b.layoutPinnedAlertPager.visibility = View.GONE
        }

        populateActionButtons(b.layoutPinnedAlertActions, alert.actions)

        // Cuando hay una alerta fija y aún no hay conversación activa, ocultamos el saludo genérico
        // para mantener el panel limpio y enfocado en resolver la alerta.
        val quotaStatus = NexiQuotaManager.getQuotaStatus(ctx)
        val shouldHideIdleGreeting = sessionFeedEntries.isEmpty() &&
            quotaStatus.canMakeQuery &&
            !isListeningVoice &&
            activity !is NexiCheckInFormFiller
        if (shouldHideIdleGreeting) {
            b.cardNexiResponseContainer.visibility = View.GONE
        }

        if (isEmergency && sessionFeedEntries.isEmpty()) {
            characterAnimator?.playWorriedUrgent()
        }
    }

    private fun setupQuickShortcuts(bType: String) {
        val b = _binding ?: return
        val ctx = context ?: return
        b.layoutQuickShortcuts.removeAllViews()

        val shortcuts: List<NexiInlineAction> = when (bType) {
            "HOTEL" -> listOf(
                NexiInlineAction(
                    label = "🔑 Hospedar",
                    type = NexiInlineActionType.HOTEL_QUICK_CHECK_IN,
                    style = NexiActionStyle.PRIMARY,
                    requiresInlineForm = true
                ),
                NexiInlineAction(
                    label = "📊 Resumen",
                    type = NexiInlineActionType.HOTEL_OVERVIEW,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = "📅 Reservas",
                    type = NexiInlineActionType.HOTEL_OPEN_BOOKINGS,
                    style = NexiActionStyle.LINK
                )
            )
            "LOANS" -> listOf(
                NexiInlineAction(
                    label = "💵 Resumen cartera",
                    type = NexiInlineActionType.LOANS_TODAY_SUMMARY,
                    style = NexiActionStyle.PRIMARY
                ),
                NexiInlineAction(
                    label = tr(R.string.c_cobros_hoy),
                    type = NexiInlineActionType.LOANS_OPEN_COLLECTIONS,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = tr(R.string.c_nuevo_prestamo_2),
                    type = NexiInlineActionType.LOANS_OPEN_NEW_LOAN,
                    style = NexiActionStyle.LINK
                )
            )
            else -> listOf(
                NexiInlineAction(
                    label = tr(R.string.c_venta_rapida_2),
                    type = NexiInlineActionType.PRODUCTS_QUICK_SALE,
                    style = NexiActionStyle.PRIMARY,
                    requiresInlineForm = true
                ),
                NexiInlineAction(
                    label = tr(R.string.c_caja_hoy),
                    type = NexiInlineActionType.PRODUCTS_CASH_SUMMARY,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = "📦 Por agotarse",
                    type = NexiInlineActionType.PRODUCTS_LOW_STOCK_LIST,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = "🧾 Foto de factura",
                    type = NexiInlineActionType.PRODUCTS_SCAN_INVOICE,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = "📷 Buscar con foto",
                    type = NexiInlineActionType.PRODUCTS_PHOTO_SEARCH,
                    style = NexiActionStyle.SECONDARY
                ),
                NexiInlineAction(
                    label = "📋 Foto de lista",
                    type = NexiInlineActionType.PRODUCTS_PHOTO_LIST,
                    style = NexiActionStyle.SECONDARY
                )
            )
        }
        val chatChip = NexiInlineAction(
            label = "💬 Chat",
            type = NexiInlineActionType.GENERAL_OPEN_CHAT,
            style = NexiActionStyle.PRIMARY
        )

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        (listOf(chatChip) + shortcuts).forEach { shortcut ->
            val chip = com.google.android.material.card.MaterialCardView(ctx).apply {
                radius = dp(16).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                setCardBackgroundColor(Color.parseColor("#FFFFFF"))
                strokeColor = Color.parseColor("#DDD6FE")
                isClickable = true
                isFocusable = true
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(34)
                ).apply {
                    marginEnd = dp(6)
                }
            }
            val tv = android.widget.TextView(ctx).apply {
                text = shortcut.label
                textSize = 12f
                setTextColor(Color.parseColor("#4C1D95"))
                setTypeface(null, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
            }
            chip.addView(tv)
            chip.setOnClickListener { handleInlineActionClick(shortcut) }
            b.layoutQuickShortcuts.addView(chip)
        }
    }

    private fun populateActionButtons(container: android.widget.LinearLayout, actions: List<NexiInlineAction>) {
        val ctx = context ?: return
        container.removeAllViews()
        if (actions.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        // Separamos acciones principales (botones sólidos de resolución) de utilidades (contacto / ver ficha)
        // para lograr una tarjeta limpia y fácil de escanear en máximo 2 filas.
        val primaryActions = actions.filter {
            it.style == NexiActionStyle.DANGER ||
                it.style == NexiActionStyle.PRIMARY ||
                it.style == NexiActionStyle.SUCCESS
        }
        val utilityActions = actions.filter {
            it.style == NexiActionStyle.WHATSAPP ||
                it.style == NexiActionStyle.SECONDARY ||
                it.style == NexiActionStyle.LINK
        }

        primaryActions.chunked(2).forEachIndexed { rowIndex, rowItems ->
            val row = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIndex > 0) topMargin = dp(6)
                }
            }
            rowItems.forEachIndexed { itemIdx, actItem ->
                val (bgHex, strokeHex, textHex) = when (actItem.style) {
                    NexiActionStyle.DANGER -> Triple("#DC2626", "#DC2626", "#FFFFFF")
                    NexiActionStyle.PRIMARY -> Triple("#7C3AED", "#7C3AED", "#FFFFFF")
                    NexiActionStyle.SUCCESS -> Triple("#059669", "#059669", "#FFFFFF")
                    else -> Triple("#FFFFFF", "#CBD5E1", "#334155")
                }

                val card = com.google.android.material.card.MaterialCardView(ctx).apply {
                    radius = dp(11).toFloat()
                    cardElevation = 0f
                    strokeWidth = dp(1)
                    setCardBackgroundColor(Color.parseColor(bgHex))
                    strokeColor = Color.parseColor(strokeHex)
                    isClickable = true
                    isFocusable = true
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        dp(38),
                        1f
                    ).apply {
                        if (itemIdx < rowItems.lastIndex) marginEnd = dp(8)
                    }
                }
                val tv = android.widget.TextView(ctx).apply {
                    text = actItem.label
                    textSize = 12.5f
                    setTextColor(Color.parseColor(textHex))
                    setTypeface(null, Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(8), 0, dp(8), 0)
                }
                card.addView(tv)
                card.setOnClickListener { handleInlineActionClick(actItem) }
                row.addView(card)
            }
            container.addView(row)
        }

        if (utilityActions.isNotEmpty()) {
            val utilRow = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (primaryActions.isNotEmpty()) topMargin = dp(8)
                }
            }
            utilityActions.forEachIndexed { idx, utilItem ->
                val isLinkOnly = utilItem.style == NexiActionStyle.LINK
                val isWhatsApp = utilItem.style == NexiActionStyle.WHATSAPP
                if (isLinkOnly && utilActionsHasSpacerNeeded(utilityActions, idx)) {
                    val spacer = View(ctx).apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, 1, 1f)
                    }
                    utilRow.addView(spacer)
                }
                if (isLinkOnly) {
                    val tv = android.widget.TextView(ctx).apply {
                        text = utilItem.label
                        textSize = 12f
                        setTextColor(Color.parseColor("#64748B"))
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(6), dp(5), dp(2), dp(5))
                        isClickable = true
                        isFocusable = true
                    }
                    tv.setOnClickListener { handleInlineActionClick(utilItem) }
                    utilRow.addView(tv)
                } else {
                    val pill = com.google.android.material.card.MaterialCardView(ctx).apply {
                        radius = dp(10).toFloat()
                        cardElevation = 0f
                        strokeWidth = dp(1)
                        setCardBackgroundColor(Color.parseColor(if (isWhatsApp) "#ECFDF5" else "#FFFFFF"))
                        strokeColor = Color.parseColor(if (isWhatsApp) "#A7F3D0" else "#E2E8F0")
                        isClickable = true
                        isFocusable = true
                        layoutParams = android.widget.LinearLayout.LayoutParams(
                            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                            dp(32)
                        ).apply {
                            marginEnd = dp(6)
                        }
                    }
                    val tv = android.widget.TextView(ctx).apply {
                        text = utilItem.label
                        textSize = 11.5f
                        setTextColor(Color.parseColor(if (isWhatsApp) "#047857" else "#475569"))
                        setTypeface(null, Typeface.BOLD)
                        gravity = android.view.Gravity.CENTER
                        maxLines = 1
                        setPadding(dp(10), 0, dp(10), 0)
                    }
                    pill.addView(tv)
                    pill.setOnClickListener { handleInlineActionClick(utilItem) }
                    utilRow.addView(pill)
                }
            }
            container.addView(utilRow)
        }
    }

    private fun utilActionsHasSpacerNeeded(list: List<NexiInlineAction>, idx: Int): Boolean {
        return idx == 0 || list[idx - 1].style != NexiActionStyle.LINK
    }

    // ------------------------------------------------------------------ FOTO DE FACTURA

    private var pendingInvoiceFile: java.io.File? = null
    /** true: la foto es de un producto para buscarlo; false: es una factura del proveedor. */
    private var photoSearchMode = false
    /** true: la foto es una lista de productos para registrarlos. */
    private var photoListMode = false

    private val invoiceGalleryLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        val ctx = context ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { BitmapSampling.decodeByteArray(it, 1600) }
                } catch (_: Exception) { null }
            }
            if (bmp != null) processInvoiceBitmap(bmp)
            else Toast.makeText(ctx, "No pude abrir esa imagen.", Toast.LENGTH_SHORT).show()
        }
    }

    private val invoiceCameraLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { ok ->
        val file = pendingInvoiceFile
        pendingInvoiceFile = null
        if (!ok || file == null || !file.exists()) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                BitmapSampling.decodeFile(file.absolutePath, 1600).also { file.delete() }
            }
            if (bmp != null) processInvoiceBitmap(bmp)
        }
    }

    private val invoiceCameraPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchInvoiceCamera()
        else context?.let { Toast.makeText(it, tr(R.string.c_permiso_de_camara_requerido_para_tomar), Toast.LENGTH_SHORT).show() }
    }

    private fun askInvoiceSource() {
        val ctx = context ?: return
        if (!photoSearchMode && !com.gomezmart.app.team.TeamAccess.can(ctx, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
            Toast.makeText(ctx, "No tienes permiso para reponer productos.", Toast.LENGTH_SHORT).show()
            return
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle(if (photoListMode) "📋 Foto de tu lista de productos" else if (photoSearchMode) "📷 Buscar un producto con foto" else "🧾 Foto de la factura del proveedor")
            .setMessage(if (photoListMode) "Toma la foto de tu cuaderno, pizarra o lista con nombres y precios. Nexi te deja cada producto listo para registrar. Usa 1 tarea de IA." else if (photoSearchMode) "Toma la foto del producto donde se vea la marca. Nexi lo busca en tu inventario o te deja listo el registro. Usa 1 tarea de IA." else "Nexi lee los productos y el total, y te prepara la reposición y el gasto para que los confirmes. Usa 1 tarea de IA.")
            .setPositiveButton("📷 Cámara") { _, _ -> launchInvoiceCamera() }
            .setNeutralButton("🖼️ Galería") { _, _ ->
                try { invoiceGalleryLauncher.launch("image/*") } catch (_: Exception) {}
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun launchInvoiceCamera() {
        val ctx = context ?: return
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            invoiceCameraPermission.launch(android.Manifest.permission.CAMERA)
            return
        }
        try {
            val dir = java.io.File(ctx.filesDir, "camera_captures").apply { mkdirs() }
            val file = java.io.File(dir, "factura_${System.currentTimeMillis()}.jpg")
            pendingInvoiceFile = file
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", file)
            invoiceCameraLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(ctx, "No se pudo abrir la cámara.", Toast.LENGTH_SHORT).show()
        }
    }

    /** Lee la factura con IA (cuenta como 1 tarea con IA, igual que una pregunta). */
    private fun processInvoiceBitmap(bitmap: android.graphics.Bitmap) {
        val ctx = context ?: return
        if (_binding == null) return
        val bType = resolveBusinessType(ctx)
        val status = NexiQuotaManager.getQuotaStatus(ctx)
        var payWithCredit = false
        if (!status.canMakeQuery) {
            val credits = AiCreditsManager.cachedWallet(ctx)?.let { it.planCredits + it.rewardCredits + it.purchasedCredits }
            if (credits != null && credits < NexiQuotaManager.NEXI_CREDIT_COST) {
                showQuotaExhausted(ctx, bType, status)
                return
            }
            payWithCredit = true
        }
        binding.cardNexiResponseContainer.visibility = View.VISIBLE
        applyNormalResponseCard()
        binding.cardNexiAlertAction.visibility = View.GONE
        bindUndoButton(null)
        inlineFormController?.hide()
        pendingFormQueue.clear()
        val searching = photoSearchMode
        val listing = photoListMode
        appendSessionEntry(NexiChatEntry(isUser = true, text = if (listing) "📋 Foto de lista" else if (searching) "📷 Buscar con foto" else "🧾 Foto de factura"))
        characterAnimator?.setThinkingMode(true)
        binding.progressNexiThinking.visibility = View.VISIBLE
        setFormattedResponse(if (listing) "Leyendo tu lista..." else if (searching) "Reconociendo el producto..." else "Leyendo la factura...")
        viewLifecycleOwner.lifecycleScope.launch {
            if (listing) {
                val items = NexiProductList.read(ctx, bitmap)
                val r = if (items.isEmpty()) NexiHotelBrain.NexiResponse(
                    message = "No pude leer la lista. Prueba con una foto más cerca, derecha y con buena luz.",
                    soundType = NexiHotelBrain.SoundType.ALERT
                ) else NexiProductList.toResponse(ctx, items)
                if (!isAdded || _binding == null) return@launch
                handleAgentResponse(ctx, bType, r, payWithCredit)
                return@launch
            }
            if (searching) {
                val guess = NexiProductPhoto.identify(ctx, bitmap)
                val r = guess?.let { NexiProductPhoto.toResponse(ctx, it) } ?: NexiHotelBrain.NexiResponse(
                    message = "No reconocí el producto. Prueba con una foto más cerca donde se vea la marca.",
                    soundType = NexiHotelBrain.SoundType.ALERT
                )
                if (!isAdded || _binding == null) return@launch
                handleAgentResponse(ctx, bType, r, payWithCredit)
                return@launch
            }
            val invoice = NexiInvoiceReader.read(ctx, bitmap)
            val response = if (invoice == null) {
                NexiHotelBrain.NexiResponse(
                    message = "No pude leer la factura. Prueba con una foto más cerca, derecha y con buena luz.",
                    soundType = NexiHotelBrain.SoundType.ALERT
                )
            } else NexiInvoiceReader.toResponse(ctx, invoice)
            if (!isAdded || _binding == null) return@launch
            handleAgentResponse(ctx, bType, response, payWithCredit)
        }
    }

    private fun handleInlineActionClick(action: NexiInlineAction) {
        if (action.type == NexiInlineActionType.GENERAL_OPEN_CHAT) {
            context?.let { NexiChatActivity.open(it) }
            dismissAllowingStateLoss()
            return
        }
        if (action.type == NexiInlineActionType.PRODUCTS_SCAN_INVOICE || action.type == NexiInlineActionType.PRODUCTS_PHOTO_SEARCH || action.type == NexiInlineActionType.PRODUCTS_PHOTO_LIST) {
            photoSearchMode = action.type == NexiInlineActionType.PRODUCTS_PHOTO_SEARCH
            photoListMode = action.type == NexiInlineActionType.PRODUCTS_PHOTO_LIST
            askInvoiceSource()
            return
        }
        stopSpeaking()
        context?.let { NexiSoundManager.playPop(it) }
        if (action.requiresInlineForm) {
            inlineFormController?.show(action)
        } else {
            runInlineAction(action)
        }
    }

    private fun runInlineAction(action: NexiInlineAction) {
        val ctx = context ?: return
        binding.cardNexiResponseContainer.visibility = View.VISIBLE
        binding.progressNexiThinking.visibility = View.VISIBLE
        characterAnimator?.setThinkingMode(true)
        appendSessionEntry(NexiChatEntry(isUser = true, text = action.label))

        viewLifecycleOwner.lifecycleScope.launch {
            val outcome = NexiActionExecutor.execute(ctx, action)
            if (outcome.success) NexiUsageTracker.record(ctx, NexiUsageTracker.Event.ACTION_DONE, action.type.name)
            if (!isAdded || _binding == null) return@launch

            characterAnimator?.setThinkingMode(false)
            binding.progressNexiThinking.visibility = View.GONE
            applyOutcomeToUi(ctx, outcome)
            showNextQueuedForm(skipped = false)
        }
    }

    /** Muestra la siguiente acción encadenada, si queda alguna. */
    private fun showNextQueuedForm(skipped: Boolean) {
        val next = pendingFormQueue.removeFirstOrNull() ?: return
        if (_binding == null) return
        val left = pendingFormQueue.size
        val head = if (skipped) "Saltada. " else ""
        val tail = if (left > 0) " (quedan $left después de esta)" else ""
        appendSessionEntry(NexiChatEntry(isUser = false, text = "${head}Siguiente: **${next.label}**$tail"))
        inlineFormController?.show(next)
    }

    private fun runQuickCheckIn(
        roomId: String,
        guestName: String,
        guestDoc: String,
        guestPhone: String,
        nights: Int,
        deposit: Double
    ) {
        val ctx = context ?: return
        binding.cardNexiResponseContainer.visibility = View.VISIBLE
        binding.progressNexiThinking.visibility = View.VISIBLE
        characterAnimator?.setThinkingMode(true)
        appendSessionEntry(NexiChatEntry(isUser = true, text = "🔑 Ingreso: $guestName ($nights noches)"))

        viewLifecycleOwner.lifecycleScope.launch {
            val res = NexiBusinessOperations.performQuickCheckIn(ctx, roomId, guestName, guestDoc, guestPhone, nights, deposit)
            NexiAlertCenter.refreshAlerts(ctx)
            if (!isAdded || _binding == null) return@launch

            characterAnimator?.setThinkingMode(false)
            binding.progressNexiThinking.visibility = View.GONE
            val outcome = NexiActionOutcome(
                success = res.success,
                message = res.message,
                reactionType = if (res.success) NexiHotelBrain.ReactionType.MONEY else NexiHotelBrain.ReactionType.NONE,
                soundType = if (res.success) NexiHotelBrain.SoundType.SUCCESS else NexiHotelBrain.SoundType.ALERT,
                dataChanged = res.success
            )
            applyOutcomeToUi(ctx, outcome)
        }
    }

    private fun applyOutcomeToUi(ctx: Context, outcome: NexiActionOutcome) {
        val b = _binding ?: return
        b.cardNexiResponseContainer.visibility = View.VISIBLE
        applyNormalResponseCard()
        setFormattedResponse(outcome.message, animateWordByWord = false)
        appendSessionEntry(NexiChatEntry(isUser = false, text = outcome.message, isError = !outcome.success))

        populateActionButtons(b.layoutResponseFollowUpActions, outcome.followUpActions)
        bindUndoButton(outcome.undoToken)

        when (outcome.soundType) {
            NexiHotelBrain.SoundType.POP -> NexiSoundManager.playPop(ctx)
            NexiHotelBrain.SoundType.SUCCESS -> NexiSoundManager.playSuccess(ctx)
            NexiHotelBrain.SoundType.ALERT -> NexiSoundManager.playAlert(ctx)
            NexiHotelBrain.SoundType.THINKING -> NexiSoundManager.playThinking(ctx)
            NexiHotelBrain.SoundType.NONE -> {}
        }

        when (outcome.reactionType) {
            NexiHotelBrain.ReactionType.MONEY -> characterAnimator?.playMoneyCelebration()
            NexiHotelBrain.ReactionType.CLEAN -> characterAnimator?.playCleanSparkle()
            NexiHotelBrain.ReactionType.FULL_HOTEL -> characterAnimator?.playFullHotelCrown()
            NexiHotelBrain.ReactionType.URGENT -> characterAnimator?.playWorriedUrgent()
            NexiHotelBrain.ReactionType.OFFLINE -> characterAnimator?.playOfflineConfused()
            NexiHotelBrain.ReactionType.NONE -> if (outcome.success) characterAnimator?.playJoyfulHop() else characterAnimator?.playAlertReaction()
        }

        if (outcome.dataChanged) {
            completedActionInSession = true
            onActionCompleted?.invoke()
        }

        if (outcome.openIntent != null) {
            val act = activity
            val bType = resolveBusinessType(ctx)
            try {
                if (outcome.shouldDismissSheet && act is BaseActivity) {
                    act.safeStartToolActivity(outcome.openIntent, bType)
                } else {
                    (act ?: ctx).startActivity(outcome.openIntent)
                }
            } catch (e: Exception) {
                Toast.makeText(ctx, tr(R.string.c_no_se_pudo_abrir_la_aplicacion), Toast.LENGTH_SHORT).show()
            }
            if (outcome.shouldDismissSheet) {
                dismissAllowingStateLoss()
            }
        }
    }

    private fun bindUndoButton(token: NexiUndoToken?) {
        val b = _binding ?: return
        activeUndoToken = token
        if (token == null) {
            b.cardNexiUndoAction.visibility = View.GONE
            return
        }
        b.tvNexiUndoLabel.text = "↩️ ${token.label}"
        b.cardNexiUndoAction.visibility = View.VISIBLE
        b.cardNexiUndoAction.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val currentToken = activeUndoToken ?: return@setOnClickListener
            activeUndoToken = null
            b.cardNexiUndoAction.visibility = View.GONE
            viewLifecycleOwner.lifecycleScope.launch {
                val res = NexiActionExecutor.executeUndo(ctx, currentToken.id)
                if (res.success) NexiUsageTracker.record(ctx, NexiUsageTracker.Event.ACTION_UNDONE)
                if (!isAdded || _binding == null) return@launch
                applyOutcomeToUi(ctx, res)
            }
        }
    }

    private fun appendSessionEntry(entry: NexiChatEntry) {
        sessionFeedEntries.add(entry)
        while (sessionFeedEntries.size > 4) {
            sessionFeedEntries.removeAt(0)
        }
        renderSessionFeed()
    }

    private fun renderSessionFeed() {
        val b = _binding ?: return
        val ctx = context ?: return
        // Mostramos los turnos anteriores al mensaje activo para mantener contexto continuo
        val previous = if (sessionFeedEntries.size > 1) sessionFeedEntries.dropLast(1) else emptyList()
        b.layoutNexiHistoryFeed.removeAllViews()
        if (previous.isEmpty()) {
            b.layoutNexiHistoryFeed.visibility = View.GONE
            return
        }
        b.layoutNexiHistoryFeed.visibility = View.VISIBLE
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        previous.forEach { item ->
            val tv = android.widget.TextView(ctx).apply {
                val prefix = if (item.isUser) "Tú: " else "Nexi: "
                text = formatMarkdownBold(prefix + item.text.replace("\n", " ").take(110))
                textSize = 11.5f
                setTextColor(Color.parseColor(if (item.isUser) "#6D28D9" else "#64748B"))
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setBackgroundColor(Color.parseColor(if (item.isUser) "#F5F3FF" else "#F1F5F9"))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
            }
            b.layoutNexiHistoryFeed.addView(tv)
        }
    }

    private fun updateQuotaUi() {
        val ctx = context ?: return
        val b = _binding ?: return
        val status = NexiQuotaManager.getQuotaStatus(ctx)

        val isCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
        // El plan guardado puede venir como PRO, PRO_15, BUSINESS, VIP_30, etc.: se normaliza para no
        // mostrar "Plan Gratuito" a quien sí paga.
        val planName = when (BillingManager.normalizeTier(status.tier)) {
            BillingManager.TIER_VIP -> if (isCourtesy) "👑 Cortesía VIP" else "Plan VIP"
            BillingManager.TIER_BUSINESS -> if (isCourtesy) "👑 Cortesía VIP" else "Plan Empresarial"
            BillingManager.TIER_PRO -> if (isCourtesy) "🎁 Cortesía Pro" else "Plan Profesional"
            BillingManager.TIER_BASIC -> "Plan Básico"
            else -> "Plan Gratuito"
        }

        b.tvNexiPlanSubtitle.text = when {
            status.isFreeUser && status.remaining > 0 ->
                "$planName · ${status.remaining}/${status.limit} gratis hoy ✨"
            status.isFreeUser -> "$planName · Gratis de hoy agotadas"
            status.remaining > 0 -> tr(R.string.c_hoy, planName, status.remaining, status.limit)
            else -> "$planName · Cuota agotada (0/${status.limit})"
        }

        val voiceEnabled = AppRemoteConfigGuard.isFeatureEnabled(ctx, "nexi_voice_enabled", true)
        b.cardVoiceButton.alpha = if (voiceEnabled) 1.0f else 0.45f

        if (!status.canMakeQuery) {
            b.cardNexiResponseContainer.visibility = View.VISIBLE
            b.cardNexiQuotaUpgrade.visibility = View.VISIBLE
            b.tvVoiceStateHint.visibility = View.VISIBLE
            if (status.isFreeUser) {
                b.tvNexiQuotaUpgradeLabel.text = tr(R.string.c_pruebas_agotadas_activar_plan_para_segui)
                b.tvVoiceStateHint.text = tr(R.string.c_requiere_plan_profesional_o_empresarial)
            } else {
                b.tvNexiQuotaUpgradeLabel.text = tr(R.string.c_cuota_diaria_agotada_subir_a_empresarial)
                b.tvVoiceStateHint.text = tr(R.string.c_cuota_diaria_agotada_0, status.limit)
            }
            b.cardNexiQuotaUpgrade.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                dismissAllowingStateLoss()
                BillingManager.showSubscriptionBottomSheet(act, BillingManager(act), BillingManager.TIER_VIP_30)
            }
        } else {
            b.cardNexiQuotaUpgrade.visibility = View.GONE
            if (!voiceEnabled) {
                b.tvVoiceStateHint.visibility = View.VISIBLE
                b.tvVoiceStateHint.text = tr(R.string.c_voz_pausada_usa_el_cuadro_de)
            } else if (!isListeningVoice) {
                b.tvVoiceStateHint.visibility = View.GONE
            }
        }
    }

    private fun setupKeyboardInsets() {
        val baseBottomPx = (16 * resources.displayMetrics.density).toInt()
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.scrollNexiBottomSheet) { v, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())

            // BottomSheetDialog ya desplaza el contenedor justo encima del teclado (IME).
            // Por eso NO sumamos ime.bottom (evita el espacio blanco gigante):
            // - Con teclado abierto: solo un margen compacto de 16dp.
            // - Con teclado cerrado: 16dp + barra de navegación del sistema.
            val extraBottom = if (ime.bottom > 0) 0 else nav.bottom
            binding.layoutNexiSheetRoot.setPadding(
                binding.layoutNexiSheetRoot.paddingLeft,
                binding.layoutNexiSheetRoot.paddingTop,
                binding.layoutNexiSheetRoot.paddingRight,
                baseBottomPx + extraBottom
            )
            if (ime.bottom > 0) {
                v.post {
                    _binding?.scrollNexiBottomSheet?.fullScroll(View.FOCUS_DOWN)
                }
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(binding.scrollNexiBottomSheet)
    }

    private fun setFormattedResponse(
        rawText: String,
        animateWordByWord: Boolean = false,
        onTypingFinished: (() -> Unit)? = null
    ) {
        typingJob?.cancel()
        typingJob = null
        isTextAnimating = false
        val formatted = formatMarkdownBold(rawText)
        if (!animateWordByWord || formatted.length < 4) {
            _binding?.tvNexiDialogResponse?.text = formatted
            onTypingFinished?.invoke()
            return
        }
        val wordEnds = mutableListOf<Int>()
        var i = 0
        while (i < formatted.length) {
            while (i < formatted.length && formatted[i].isWhitespace()) i++
            while (i < formatted.length && !formatted[i].isWhitespace()) i++
            if (i > 0) wordEnds.add(i)
        }
        if (wordEnds.size <= 1) {
            _binding?.tvNexiDialogResponse?.text = formatted
            onTypingFinished?.invoke()
            return
        }

        isTextAnimating = true
        typingJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val tv = _binding?.tvNexiDialogResponse ?: return@launch
                val delayPerWord = if (wordEnds.size > 45) 24L else 38L
                for (end in wordEnds) {
                    if (_binding == null) break
                    tv.text = formatted.subSequence(0, end)
                    kotlinx.coroutines.delay(delayPerWord)
                }
                _binding?.tvNexiDialogResponse?.text = formatted
            } finally {
                isTextAnimating = false
                onTypingFinished?.invoke()
            }
        }
    }

    private fun updateSpeakingVisualState() {
        val anim = characterAnimator ?: return
        if (isTextAnimating || isTtsSpeaking) {
            anim.setSpeakingMode(true)
        } else {
            anim.setSpeakingMode(false)
            val reaction = pendingReactionAfterReply
            val shouldCelebrate = pendingCelebrateAfterReply
            pendingReactionAfterReply = NexiHotelBrain.ReactionType.NONE
            pendingCelebrateAfterReply = false

            when (reaction) {
                NexiHotelBrain.ReactionType.MONEY -> anim.playMoneyCelebration()
                NexiHotelBrain.ReactionType.CLEAN -> anim.playCleanSparkle()
                NexiHotelBrain.ReactionType.FULL_HOTEL -> anim.playFullHotelCrown()
                NexiHotelBrain.ReactionType.URGENT -> anim.playWorriedUrgent()
                NexiHotelBrain.ReactionType.OFFLINE -> anim.playOfflineConfused()
                NexiHotelBrain.ReactionType.NONE -> {
                    if (shouldCelebrate) {
                        anim.playJoyfulHop()
                    } else if (kotlin.random.Random.nextFloat() < 0.45f) {
                        anim.playWink()
                    }
                }
            }
        }
    }

    private fun formatMarkdownBold(input: String): CharSequence {
        val builder = SpannableStringBuilder()
        var index = 0
        val regex = Regex("\\*\\*(.+?)\\*\\*|\\*(.+?)\\*")
        for (match in regex.findAll(input)) {
            if (match.range.first > index) {
                builder.append(input.substring(index, match.range.first))
            }
            val boldContent = match.groupValues[1]
            val italicContent = match.groupValues[2]
            val start = builder.length
            if (boldContent.isNotEmpty()) {
                builder.append(boldContent)
                builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                builder.append(italicContent)
                builder.setSpan(StyleSpan(Typeface.ITALIC), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            index = match.range.last + 1
        }
        if (index < input.length) {
            builder.append(input.substring(index))
        }
        return builder
    }

    private fun cleanActionText(raw: String): String {
        return raw.replace(Regex("^[👉⚡✨🔧📅🧹\\s]+"), "").trim()
    }

    private fun resolveActionIcon(actionType: String?): Int {
        return when (actionType) {
            "CLEAN_ROOM" -> R.drawable.ic_cleaning_sparkle_24
            "OPEN_BOOKINGS" -> R.drawable.ic_calendar_nights_24
            "OPEN_MAINTENANCE" -> R.drawable.ic_flag_report
            else -> R.drawable.ic_door_exit_24
        }
    }

    private fun applyNormalResponseCard() {
        _binding?.let { b ->
            b.tvNexiAlertBadge.visibility = View.GONE
            b.cardNexiResponseContainer.setCardBackgroundColor(Color.parseColor("#F8FAFC"))
            b.cardNexiResponseContainer.strokeColor = Color.parseColor("#E2E8F0")
        }
    }

    private fun applyAlertCardStyle(alert: NexiHotelBrain.ProactiveAlert) {
        val b = _binding ?: return
        val (cardBg, cardStroke, badgeBg, badgeTextColor, badgeLabel) = when (alert.severity) {
            NexiHotelBrain.AlertSeverity.URGENT -> AlertStyle(
                cardBg = "#FEF2F2",
                cardStroke = "#FECACA",
                badgeBg = "#FEE2E2",
                badgeTextColor = "#B91C1C",
                badgeLabel = when (alert.actionType) {
                    "OPEN_ROOM" -> "SALIDA VENCIDA"
                    "OPEN_MAINTENANCE" -> tr(R.string.c_averia_pendiente)
                    else -> tr(R.string.c_atencion_urgente)
                }
            )
            NexiHotelBrain.AlertSeverity.NOTICE -> AlertStyle(
                cardBg = "#F5F3FF",
                cardStroke = "#DDD6FE",
                badgeBg = "#EDE9FE",
                badgeTextColor = "#6D28D9",
                badgeLabel = when (alert.actionType) {
                    "CLEAN_ROOM" -> "LIMPIEZA PENDIENTE"
                    "OPEN_ROOM" -> tr(R.string.c_proxima_salida)
                    "OPEN_BOOKINGS" -> "SALIDAS DE HOY"
                    else -> "AVISO IMPORTANTE"
                }
            )
            else -> AlertStyle(
                cardBg = "#F8FAFC",
                cardStroke = "#E2E8F0",
                badgeBg = "#EDE9FE",
                badgeTextColor = "#6D28D9",
                badgeLabel = "RECORDATORIO"
            )
        }

        b.cardNexiResponseContainer.setCardBackgroundColor(Color.parseColor(cardBg))
        b.cardNexiResponseContainer.strokeColor = Color.parseColor(cardStroke)
        b.tvNexiAlertBadge.visibility = View.VISIBLE
        b.tvNexiAlertBadge.text = badgeLabel
        b.tvNexiAlertBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor(badgeBg))
        b.tvNexiAlertBadge.setTextColor(Color.parseColor(badgeTextColor))
    }

    private data class AlertStyle(
        val cardBg: String,
        val cardStroke: String,
        val badgeBg: String,
        val badgeTextColor: String,
        val badgeLabel: String
    )

    private fun handleAlertAction(alert: NexiHotelBrain.ProactiveAlert) {
        val act = activity ?: return
        dismiss()
        when (alert.actionType) {
            "OPEN_ROOM" -> {
                val intent = Intent().setClassName(act.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity").apply {
                    putExtra("ROOM_ID", alert.targetRoomId)
                    putExtra("ROOM_NUMBER", alert.targetRoomNumber)
                }
                (act as? BaseActivity)?.safeStartToolActivity(intent, "HOTEL") ?: act.startActivity(intent)
            }
            "CLEAN_ROOM" -> {
                val companion = resolveHostCompanion()
                lifecycleScope.launch {
                    val roomNum = alert.targetRoomNumber ?: return@launch
                    val resp = NexiHotelBrain.updateRoomStatusByNumber(act, roomNum, "FREE")
                    Toast.makeText(act, resp.message, Toast.LENGTH_SHORT).show()
                    companion?.playCleanSparkleAnimation()
                    onActionCompleted?.invoke()
                }
            }
            "OPEN_BOOKINGS" -> {
                val intent = Intent().setClassName(act.packageName, "com.gomezmart.feature_hotel.HotelBookingsActivity")
                (act as? BaseActivity)?.safeStartToolActivity(intent, "HOTEL") ?: act.startActivity(intent)
            }
            "OPEN_MAINTENANCE" -> {
                val intent = Intent().setClassName(act.packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity")
                (act as? BaseActivity)?.safeStartToolActivity(intent, "HOTEL") ?: act.startActivity(intent)
            }
        }
    }

    private fun resolveHostCompanion(): NexiHotelCompanionView? {
        val act = activity ?: return null
        return (act as? com.gomezmart.app.MainActivity)?.getGlobalNexiCompanion()
            ?: NexiFloatingCompanionHelper.getCompanion(act)
    }

    /**
     * Entrada orgánica y fluida del panel y aterrizaje del avatar de Nexi.
     */
    private fun playOpenTransition() {
        val b = _binding ?: return
        val density = resources.displayMetrics.density

        b.layoutNexiSheetRoot.apply {
            alpha = 0f
            translationY = 28f * density
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(230L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                .start()
        }

        b.cardNexiHeaderAvatar.apply {
            alpha = 0f
            scaleX = 0.52f
            scaleY = 0.52f
            translationY = -18f * density
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setStartDelay(45L)
                .setDuration(340L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.65f))
                .start()
        }

        b.cardNexiResponseContainer.apply {
            alpha = 0f
            translationY = 14f * density
            animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(85L)
                .setDuration(240L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                .start()
        }
    }

    /**
     * Salida fluida y divertida al tocar la X:
     * 1. Nexi saluda despidiéndose con la manita y un pequeño giro del botón X.
     * 2. Todo el BottomSheet se desliza suavemente hacia abajo con su fondo real hasta ocultarse.
     */
    private fun dismissWithAnimation() {
        if (isClosingAnimated) return
        val b = _binding
        if (b == null || !isAdded) {
            dismissAllowingStateLoss()
            return
        }
        isClosingAnimated = true
        stopSpeaking()
        stopVoiceListening()
        context?.let { NexiSoundManager.playPop(it) }

        // 1. Micro-animación divertida en el botón X + despedida de Nexi con la manita
        b.btnCloseNexiSheet.animate()
            .rotation(90f)
            .scaleX(0.84f)
            .scaleY(0.84f)
            .setDuration(180L)
            .start()

        characterAnimator?.playFarewellWave()

        b.cardNexiHeaderAvatar.animate()
            .scaleX(1.12f)
            .scaleY(1.12f)
            .setDuration(230L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.7f))
            .withEndAction {
                val bindingNow = _binding ?: return@withEndAction
                bindingNow.cardNexiHeaderAvatar.animate()
                    .scaleX(0.75f)
                    .scaleY(0.75f)
                    .setDuration(240L)
                    .start()

                // 2. Desliza suavemente el BottomSheet completo hacia abajo (incluye fondo y dim)
                val behavior = bottomSheetBehavior
                if (behavior != null && behavior.isHideable) {
                    behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_HIDDEN
                } else {
                    val sheet = bottomSheetContainer ?: bindingNow.scrollNexiBottomSheet
                    val targetY = (sheet.height.takeIf { it > 0 } ?: 900).toFloat()
                    sheet.animate()
                        .translationY(targetY)
                        .alpha(0.2f)
                        .setDuration(260L)
                        .setInterpolator(android.view.animation.AccelerateInterpolator(1.35f))
                        .withEndAction {
                            if (isAdded) dismissAllowingStateLoss()
                        }
                        .start()
                }
            }
            .start()
    }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        super.onDismiss(dialog)
        characterAnimator?.stop()
        if (!hiddenByUser) {
            val companion = resolveHostCompanion()
            companion?.animateReturnFromDialog(celebrate = completedActionInSession)
            // Mantener las emergencias activas visibles al regresar a la pantalla
            companion?.syncPersistentAlerts(NexiAlertCenter.currentAlerts)
        }
    }

    /** Retoma las tarjetas que quedaron sin confirmar al cerrar Nexi. */
    private fun resumePendingWork() {
        val ctx = context ?: return
        val pending = NexiMemory.takePending(ctx)
        if (pending.isEmpty()) return
        binding.cardNexiResponseContainer.visibility = View.VISIBLE
        applyNormalResponseCard()
        val msg = "Seguimos donde quedamos: te faltaba confirmar **${pending.first().label}**" +
            (if (pending.size > 1) " y ${pending.size - 1} paso(s) más." else ".")
        setFormattedResponse(msg)
        appendSessionEntry(NexiChatEntry(isUser = false, text = msg))
        pendingFormQueue.clear()
        pendingFormQueue.addAll(pending.drop(1))
        inlineFormController?.show(pending.first())
    }

    override fun onDestroyView() {
        // Si quedó una tarjeta sin confirmar, se guarda para retomarla la próxima vez.
        context?.let { ctx ->
            NexiMemory.savePending(ctx, listOfNotNull(inlineFormController?.currentAction) + pendingFormQueue.toList())
        }
        super.onDestroyView()
        typingJob?.cancel()
        typingJob = null
        isTextAnimating = false
        isTtsSpeaking = false
        pendingCelebrateAfterReply = false
        pendingReactionAfterReply = NexiHotelBrain.ReactionType.NONE
        stopMicPulseAnimation()
        characterAnimator?.stop()
        characterAnimator = null
        stopVoiceListening()
        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
        textToSpeech = null
        isTtsReady = false
        _binding = null
    }

    private fun setupTextToSpeech() {
        val appCtx = context?.applicationContext ?: return
        textToSpeech = android.speech.tts.TextToSpeech(appCtx) { status ->
            if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                val res = textToSpeech?.setLanguage(java.util.Locale("es", "PE"))
                if (res == android.speech.tts.TextToSpeech.LANG_MISSING_DATA ||
                    res == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    textToSpeech?.setLanguage(java.util.Locale("es", "ES"))
                }
                textToSpeech?.setSpeechRate(1.05f)
                textToSpeech?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        activity?.runOnUiThread {
                            if (_binding != null) {
                                isTtsSpeaking = true
                                updateSpeakingVisualState()
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        activity?.runOnUiThread {
                            if (_binding != null) {
                                isTtsSpeaking = false
                                updateSpeakingVisualState()
                                if (handsFree && utteranceId == "nexi_reply") resumeHandsFreeListening()
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        activity?.runOnUiThread {
                            if (_binding != null) {
                                isTtsSpeaking = false
                                updateSpeakingVisualState()
                            }
                        }
                    }
                })
                isTtsReady = true
            }
        }
    }

    private fun speakIfEnabled(rawText: String) {
        val ctx = context ?: return
        if (!isTtsReady || !NexiSoundManager.isSoundEnabled(ctx)) return
        val clean = rawText
            .replace("**", "")
            .replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), "")
            .replace(Regex("[⚠️⏱️🧹📅🔧✨✍️✅❌🔴🟢📊💡👉]+"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isNotEmpty()) {
            isTtsSpeaking = true
            textToSpeech?.speak(clean, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "nexi_reply")
        }
    }

    private fun stopSpeaking() {
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        isTtsSpeaking = false
        updateSpeakingVisualState()
    }

    private fun setupAudioToggle() {
        val context = requireContext()
        val isSoundOn = NexiSoundManager.isSoundEnabled(context)
        updateAudioUi(isSoundOn)

        val toggleAction = View.OnClickListener {
            val current = NexiSoundManager.isSoundEnabled(context)
            val newStatus = !current
            NexiSoundManager.setSoundEnabled(context, newStatus)
            updateAudioUi(newStatus)
            if (newStatus) {
                NexiSoundManager.playPop(context)
                characterAnimator?.playWink()
                Toast.makeText(context, tr(R.string.c_voz_de_nexi_activada), Toast.LENGTH_SHORT).show()
            } else {
                stopSpeaking()
                characterAnimator?.playShushMute()
                Toast.makeText(context, tr(R.string.c_voz_de_nexi_silenciada), Toast.LENGTH_SHORT).show()
            }
        }

        binding.cardToggleNexiSound.setOnClickListener(toggleAction)
        binding.btnToggleNexiSound.setOnClickListener(toggleAction)
    }

    private fun updateAudioUi(isSoundOn: Boolean) {
        val b = _binding ?: return
        if (isSoundOn) {
            b.btnToggleNexiSound.setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            b.btnToggleNexiSound.imageTintList = ColorStateList.valueOf(Color.parseColor("#6D28D9"))
            b.tvToggleNexiSoundLabel.text = tr(R.string.c_voz)
            b.tvToggleNexiSoundLabel.setTextColor(Color.parseColor("#6D28D9"))
            b.cardToggleNexiSound.setCardBackgroundColor(Color.parseColor("#F3E8FF"))
            b.cardToggleNexiSound.strokeColor = Color.parseColor("#DDD6FE")
        } else {
            b.btnToggleNexiSound.setImageResource(android.R.drawable.ic_lock_silent_mode)
            b.btnToggleNexiSound.imageTintList = ColorStateList.valueOf(Color.parseColor("#64748B"))
            b.tvToggleNexiSoundLabel.text = tr(R.string.c_silencio)
            b.tvToggleNexiSoundLabel.setTextColor(Color.parseColor("#64748B"))
            b.cardToggleNexiSound.setCardBackgroundColor(Color.parseColor("#F1F5F9"))
            b.cardToggleNexiSound.strokeColor = Color.parseColor("#E2E8F0")
        }
    }

    private fun startMicPulseAnimation() {
        val ring = _binding?.viewMicPulseRing ?: return
        stopMicPulseAnimation()
        ring.alpha = 0.7f
        ring.scaleX = 0.85f
        ring.scaleY = 0.85f

        val scaleX = ObjectAnimator.ofFloat(ring, View.SCALE_X, 0.85f, 1.35f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val scaleY = ObjectAnimator.ofFloat(ring, View.SCALE_Y, 0.85f, 1.35f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val alpha = ObjectAnimator.ofFloat(ring, View.ALPHA, 0.7f, 0f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }

        micPulseAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            duration = 1100
            start()
        }
    }

    private fun stopMicPulseAnimation() {
        micPulseAnimator?.cancel()
        micPulseAnimator = null
        _binding?.viewMicPulseRing?.apply {
            alpha = 0f
            scaleX = 1f
            scaleY = 1f
        }
    }

    private val requestAudioPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            toggleVoiceListening()
        } else {
            Toast.makeText(requireContext(), tr(R.string.c_se_requiere_permiso_de_microfono_para), Toast.LENGTH_SHORT).show()
        }
    }


    /** Manos libres: vuelve a escuchar después de que Nexi terminó de hablar. */
    private fun resumeHandsFreeListening() {
        val b = _binding ?: return
        b.root.postDelayed({
            val ctx = context ?: return@postDelayed
            if (_binding == null || !handsFree || isListeningVoice || inlineFormIsOpen()) return@postDelayed
            if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return@postDelayed
            if (!NexiQuotaManager.getQuotaStatus(ctx).canMakeQuery) { setHandsFree(false); return@postDelayed }
            startVoiceListening()
        }, 450L)
    }

    private fun inlineFormIsOpen(): Boolean = _binding?.cardNexiInlineForm?.visibility == View.VISIBLE

    private fun setHandsFree(enabled: Boolean) {
        val ctx = context ?: return
        handsFree = enabled
        if (enabled && !NexiSoundManager.isSoundEnabled(ctx)) {
            NexiSoundManager.setSoundEnabled(ctx, true)
            updateAudioUi(true)
        }
        Toast.makeText(
            ctx,
            if (enabled) "🎙️ Manos libres activado: Nexi vuelve a escucharte después de responder. Di \"listo\" para terminar."
            else "Manos libres desactivado.",
            Toast.LENGTH_LONG
        ).show()
    }

    /** Palabras para salir de manos libres. */
    private fun isHandsFreeExit(text: String): Boolean =
        NexiNameMatcher.normalize(text).trim() in setOf("listo", "gracias", "salir", "terminar", "termina", "chau", "adios", "eso es todo", "nada mas", "ya esta")
    private fun handleMicClick() {
        val ctx = context ?: return
        if (!AppRemoteConfigGuard.isFeatureEnabled(ctx, "nexi_voice_enabled", true)) {
            Toast.makeText(ctx, tr(R.string.c_la_entrada_por_voz_esta_pausada), Toast.LENGTH_SHORT).show()
            return
        }
        val status = NexiQuotaManager.getQuotaStatus(ctx)
        if (!status.canMakeQuery) {
            updateQuotaUi()
            NexiSoundManager.playAlert(ctx)
            activity?.let { act ->
                dismissAllowingStateLoss()
                NexiQuotaManager.showUpgradeOrLimitDialog(act)
            }
            return
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toggleVoiceListening()
        } else {
            requestAudioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun toggleVoiceListening() {
        if (isListeningVoice) {
            stopVoiceListening()
        } else {
            startVoiceListening()
        }
    }

    private fun startVoiceListening() {
        stopSpeaking()
        val ctx = context ?: return
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(ctx)) {
            startVoiceRecognitionFallback()
            return
        }

        try {
            stopVoiceListening()
            val recognizer = android.speech.SpeechRecognizer.createSpeechRecognizer(ctx)
            speechRecognizer = recognizer

            val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "es")
                putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }

            recognizer.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) {
                    isListeningVoice = true
                    NexiSoundManager.playPop(ctx)
                    _binding?.let { b ->
                        b.cardNexiResponseContainer.visibility = View.VISIBLE
                        applyNormalResponseCard()
                        b.cardNexiAlertAction.visibility = View.GONE
                        b.cardVoiceButton.setCardBackgroundColor(Color.parseColor("#EF4444"))
                        b.cardVoiceButton.strokeColor = Color.parseColor("#DC2626")
                        b.viewMicAura.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                        b.viewMicAura.animate().scaleX(1.2f).scaleY(1.2f).alpha(0.95f).setDuration(200).start()
                        b.tvVoiceStateHint.visibility = View.VISIBLE
                        b.tvVoiceStateHint.text = tr(R.string.c_escuchando_toca_para_detener)
                        b.tvVoiceStateHint.setTextColor(Color.parseColor("#DC2626"))
                        setFormattedResponse(tr(R.string.c_te_estoy_escuchando_habla_con_confianza))
                    }
                    startMicPulseAnimation()
                    characterAnimator?.setListeningMode(true)
                }

                override fun onBeginningOfSpeech() {
                    _binding?.tvVoiceStateHint?.text = tr(R.string.c_escuchando_tu_voz)
                }

                override fun onRmsChanged(rmsdB: Float) {
                    val scale = 1.0f + (rmsdB / 14f).coerceIn(0f, 0.35f)
                    _binding?.viewMicAura?.let { aura ->
                        aura.scaleX = scale
                        aura.scaleY = scale
                    }
                    characterAnimator?.onVoiceLevel(rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    resetVoiceUiState()
                    _binding?.let { b ->
                        b.cardVoiceButton.setCardBackgroundColor(Color.parseColor("#6366F1"))
                        b.tvVoiceStateHint.visibility = View.VISIBLE
                        b.tvVoiceStateHint.text = tr(R.string.c_procesando_tu_orden)
                        b.tvVoiceStateHint.setTextColor(Color.parseColor("#6366F1"))
                    }
                    characterAnimator?.setThinkingMode(true)
                }

                override fun onError(error: Int) {
                    resetVoiceUiState()
                    characterAnimator?.setThinkingMode(false)
                    val errorMsg = when (error) {
                        android.speech.SpeechRecognizer.ERROR_NO_MATCH -> tr(R.string.c_no_alcance_a_captar_tu_orden)
                        android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> tr(R.string.c_no_detecte_voz_habla_cerca_del)
                        android.speech.SpeechRecognizer.ERROR_AUDIO -> tr(R.string.c_error_al_acceder_al_microfono)
                        android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> tr(R.string.c_permiso_de_microfono_denegado)
                        else -> null
                    }
                    if (errorMsg != null) {
                        setFormattedResponse(errorMsg)
                        characterAnimator?.playAlertReaction()
                        NexiSoundManager.playAlert(ctx)
                    } else {
                        startVoiceRecognitionFallback()
                    }
                }

                override fun onPartialResults(partialResults: android.os.Bundle?) {
                    val matches = partialResults?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                    val partial = matches?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        _binding?.let { b ->
                            b.etNexiHotelInput.setText(partial)
                            b.etNexiHotelInput.setSelection(partial.length)
                            setFormattedResponse("«$partial»")
                        }
                    }
                }

                override fun onResults(results: android.os.Bundle?) {
                    resetVoiceUiState()
                    characterAnimator?.setThinkingMode(false)
                    val matches = results?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                    val spokenText = matches?.firstOrNull()
                    if (!spokenText.isNullOrBlank()) {
                        _binding?.etNexiHotelInput?.setText(spokenText)

                        val currentAct = activity
                        if (currentAct is NexiCheckInFormFiller) {
                            val fillResult = tryFillCheckInForm(currentAct, spokenText)
                            if (fillResult != null) {
                                characterAnimator?.playJoyfulHop()
                                setFormattedResponse(fillResult)
                                NexiSoundManager.playSuccess(ctx)
                                onActionCompleted?.invoke()
                                return
                            }
                        }

                        executeQuery(spokenText)
                    } else {
                        setFormattedResponse(tr(R.string.c_no_alcance_a_captar_tu_orden_2))
                    }
                }

                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })

            recognizer.startListening(intent)
        } catch (e: Exception) {
            android.util.Log.e("NexiDialog", "Error starting speech recognizer", e)
            startVoiceRecognitionFallback()
        }
    }

    private fun stopVoiceListening() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        isListeningVoice = false
        resetVoiceUiState()
    }

    private fun resetVoiceUiState() {
        isListeningVoice = false
        stopMicPulseAnimation()
        characterAnimator?.setListeningMode(false)
        _binding?.let { b ->
            b.cardVoiceButton.setCardBackgroundColor(Color.parseColor("#7C3AED"))
            b.cardVoiceButton.strokeColor = Color.parseColor("#6D28D9")
            b.viewMicAura.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
            b.viewMicAura.animate().scaleX(1.0f).scaleY(1.0f).alpha(0.85f).setDuration(180).start()
            b.tvVoiceStateHint.visibility = View.GONE
            b.tvVoiceStateHint.setTextColor(Color.parseColor("#475569"))
        }
    }

    private val speechIntentLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            val spokenText = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spokenText.isNullOrBlank()) {
                binding.etNexiHotelInput.setText(spokenText)

                val currentAct = activity
                if (currentAct is NexiCheckInFormFiller) {
                    val fillResult = tryFillCheckInForm(currentAct, spokenText)
                    if (fillResult != null) {
                        characterAnimator?.playJoyfulHop()
                        setFormattedResponse(fillResult)
                        context?.let { NexiSoundManager.playSuccess(it) }
                        onActionCompleted?.invoke()
                        return@registerForActivityResult
                    }
                }

                executeQuery(spokenText)
            }
        }
    }

    private fun startVoiceRecognitionFallback() {
        val ctx = context ?: return
        NexiSoundManager.playPop(ctx)
        try {
            val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "es")
                putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Habla con Nexi...")
            }
            speechIntentLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(ctx, tr(R.string.c_el_servicio_de_reconocimiento_de_voz), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupListeners() {
        binding.btnCloseNexiSheet.setOnClickListener {
            dismissWithAnimation()
        }

        binding.btnHideNexiCompanion.setOnClickListener { anchor ->
            val popup = PopupMenu(requireContext(), anchor)
            popup.menu.add(0, 2, 0, tr(R.string.c_nueva_conversacion))
            popup.menu.add(0, 1, 1, tr(R.string.c_ocultar_burbuja_de_nexi))
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    2 -> {
                        stopSpeaking()
                        NexiAiAgent.clearHistory(context)
                        pendingFormQueue.clear()
                        sessionFeedEntries.clear()
                        renderSessionFeed()
                        inlineFormController?.hide()
                        bindUndoButton(null)
                        binding.layoutResponseFollowUpActions.visibility = View.GONE
                        applyNormalResponseCard()
                        binding.cardNexiAlertAction.visibility = View.GONE
                        val resetMsg = when (resolveBusinessType(requireContext())) {
                            "HOTEL" -> tr(R.string.c_conversacion_reiniciada_en_que_te_ayudo)
                            "LOANS" -> tr(R.string.c_conversacion_reiniciada_en_que_te_ayudo_2)
                            else -> tr(R.string.c_conversacion_reiniciada_en_que_te_ayudo_3)
                        }
                        setFormattedResponse(resetMsg)
                        characterAnimator?.playGreetingWave()
                        true
                    }
                    1 -> {
                        showHideConfirmationDialog()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        binding.ivNexiAvatarCenter.setOnClickListener {
            characterAnimator?.playTapReaction()
            val ctx = context ?: return@setOnClickListener
            NexiSoundManager.playPop(ctx)
        }

        binding.cardSendNexiHotel.setOnClickListener { submitInput() }
        binding.btnSendNexiHotel.setOnClickListener { submitInput() }

        binding.cardVoiceButton.setOnClickListener { handleMicClick() }
        val toggleHandsFree = View.OnLongClickListener {
            setHandsFree(!handsFree)
            if (handsFree && !isListeningVoice) handleMicClick()
            true
        }
        binding.cardVoiceButton.setOnLongClickListener(toggleHandsFree)
        binding.btnMicNexiHotel.setOnLongClickListener(toggleHandsFree)
        binding.btnMicNexiHotel.setOnClickListener { handleMicClick() }

        binding.etNexiHotelInput.setOnFocusChangeListener { _, hasFocus ->
            characterAnimator?.onInputFocused(hasFocus)
        }

        binding.etNexiHotelInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val hasText = !s.isNullOrBlank()
                _binding?.cardSendNexiHotel?.alpha = if (hasText) 1.0f else 0.45f
                characterAnimator?.onUserTyping(s?.length ?: 0)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etNexiHotelInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_NULL ||
                (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER)
            ) {
                submitInput()
                true
            } else {
                false
            }
        }
    }

    private fun submitInput() {
        val text = binding.etNexiHotelInput.text?.toString()?.trim() ?: ""
        if (text.isEmpty()) return
        val ctx = context ?: return
        val status = NexiQuotaManager.getQuotaStatus(ctx)
        if (!status.canMakeQuery) {
            updateQuotaUi()
            NexiSoundManager.playAlert(ctx)
            activity?.let { act ->
                dismissAllowingStateLoss()
                NexiQuotaManager.showUpgradeOrLimitDialog(act)
            }
            return
        }
        binding.etNexiHotelInput.setText("")
        executeQuery(text)
    }

    private fun tryFillCheckInForm(filler: NexiCheckInFormFiller, query: String): String? {
        val q = query.trim()
        var name: String? = null
        var doc: String? = null
        var phone: String? = null
        var origin: String? = null

        val docMatch = Regex("\\b(\\d{8}|\\d{9,12})\\b").find(q)
        if (docMatch != null) {
            doc = docMatch.value
        }

        val phoneMatch = Regex("\\b(9\\d{8}|\\d{7,9})\\b").find(q)
        if (phoneMatch != null && phoneMatch.value != doc) {
            phone = phoneMatch.value
        }

        val originMatch = Regex("(?:de|desde|procedencia|viene de)\\s+([a-zA-ZáéíóúÁÉÍÓÚñÑ ]+)").find(q)
        if (originMatch != null) {
            origin = originMatch.groupValues[1].trim().replaceFirstChar { it.uppercase() }
        }

        val nameMatch = Regex("(?:nombre|huésped|huesped|se llama|para|a nombre de)\\s+([a-zA-ZáéíóúÁÉÍÓÚñÑ ]+)").find(q)
        if (nameMatch != null) {
            name = nameMatch.groupValues[1].trim().replaceFirstChar { it.uppercase() }
        }

        val updated = filler.fillGuestData(name, doc, phone, origin)
        if (!updated) return null

        val summaryList = mutableListOf<String>()
        name?.let { summaryList.add("Huésped: **$it**") }
        doc?.let { summaryList.add("DNI: **$it**") }
        phone?.let { summaryList.add("Teléfono: **$it**") }
        origin?.let { summaryList.add("Procedencia: **$it**") }

        return "**Anotado en la ficha:**\n\n• " + summaryList.joinToString("\n• ") + tr(R.string.c_se_completaron_los_datos_en_la)
    }

    private fun executeQuery(query: String) {
        val context = context ?: return
        if (handsFree && isHandsFreeExit(query)) {
            setHandsFree(false)
            return
        }
        val bType = resolveBusinessType(context)

        val status = NexiQuotaManager.getQuotaStatus(context)
        if (!status.canMakeQuery) {
            // Sin cuota del plan: las consultas que la app responde sola siguen siendo gratis, y si
            // hay créditos IA en la billetera se usa 1 crédito por tarea con IA.
            viewLifecycleOwner.lifecycleScope.launch {
                val local = if (status.isFreeUser) null else NexiAiAgent.tryLocalAnswer(context, query)
                if (!isAdded || _binding == null) return@launch
                if (local != null) {
                    appendSessionEntry(NexiChatEntry(isUser = true, text = query))
                    showAgentResponse(context, bType, local, payWithCredit = false)
                    return@launch
                }
                val credits = AiCreditsManager.cachedWallet(context)?.let { it.planCredits + it.rewardCredits + it.purchasedCredits }
                if (credits == null || credits >= NexiQuotaManager.NEXI_CREDIT_COST) {
                    runAgentQuery(context, query, bType, payWithCredit = true)
                } else {
                    showQuotaExhausted(context, bType, status)
                }
            }
            return
        }

        val currentAct = activity
        if (bType == "HOTEL" && currentAct is NexiCheckInFormFiller) {
            val fillResult = tryFillCheckInForm(currentAct, query)
            if (fillResult != null) {
                // Relleno local de la ficha (sin IA): no gasta cuota.
                applyNormalResponseCard()
                binding.cardNexiAlertAction.visibility = View.GONE
                characterAnimator?.setThinkingMode(false)
                characterAnimator?.playJoyfulHop()
                binding.progressNexiThinking.visibility = View.GONE
                setFormattedResponse(fillResult)
                NexiSoundManager.playSuccess(context)
                onActionCompleted?.invoke()
                return
            }
        }

        runAgentQuery(context, query, bType, payWithCredit = false)
    }

    private fun showQuotaExhausted(context: Context, bType: String, status: NexiQuotaManager.QuotaStatus) {
        run {
            applyNormalResponseCard()
            binding.cardNexiAlertAction.visibility = View.GONE
            updateQuotaUi()
            val targetName = when (bType) {
                "HOTEL" -> "tu hotel"
                "LOANS" -> "tu cartera de préstamos"
                else -> "tu negocio"
            }
            val msg = if (status.isFreeUser) {
                tr(R.string.c_ya_usaste_tus_pruebas_gratis_de_2, status.limit, targetName)
            } else {
                tr(R.string.c_has_alcanzado_tu_limite_de_consultas, status.limit)
            }
            setFormattedResponse(msg)
            NexiSoundManager.playAlert(context)
            activity?.let { act ->
                dismissAllowingStateLoss()
                NexiQuotaManager.showUpgradeOrLimitDialog(act)
            }
        }
    }

    /** Muestra la respuesta del agente (local o con IA), su tarjeta de confirmación y la cola de acciones. */
    private fun showAgentResponse(context: Context, bType: String, response: NexiHotelBrain.NexiResponse, payWithCredit: Boolean) {
        handleAgentResponse(context, bType, response, payWithCredit)
    }

    private fun runAgentQuery(context: Context, query: String, bType: String, payWithCredit: Boolean) {
        binding.cardNexiResponseContainer.visibility = View.VISIBLE
        applyNormalResponseCard()
        binding.cardNexiAlertAction.visibility = View.GONE
        binding.layoutResponseFollowUpActions.visibility = View.GONE
        bindUndoButton(null)
        inlineFormController?.hide()
        pendingFormQueue.clear()
        appendSessionEntry(NexiChatEntry(isUser = true, text = query))
        characterAnimator?.setThinkingMode(true)
        binding.progressNexiThinking.visibility = View.VISIBLE
        binding.tvVoiceStateHint.visibility = View.VISIBLE
        binding.tvVoiceStateHint.text = tr(R.string.c_procesando_tu_orden)
        binding.tvVoiceStateHint.setTextColor(Color.parseColor("#6366F1"))
        setFormattedResponse("Pensando...")

        viewLifecycleOwner.lifecycleScope.launch {
            val response = if (bType == "HOTEL") {
                NexiHotelBrain.processQuery(context, query)
            } else {
                NexiAiAgent.processQueryWithAi(context, query)
            }
            android.util.Log.d("NexiDialog", "[$bType] Query: '$query' -> Response: '${response.message}', hasNavIntent: ${response.navigationIntent != null}")
            if (!isAdded || _binding == null) return@launch
            handleAgentResponse(context, bType, response, payWithCredit)
        }
    }

    private fun handleAgentResponse(context: Context, bType: String, response: NexiHotelBrain.NexiResponse, payWithCredit: Boolean) {
        run {
            characterAnimator?.setThinkingMode(false)
            binding.progressNexiThinking.visibility = View.GONE
            binding.tvVoiceStateHint.visibility = View.GONE
            binding.tvVoiceStateHint.setTextColor(Color.parseColor("#64748B"))

            if (response.isError) {
                pendingCelebrateAfterReply = false
                pendingReactionAfterReply = NexiHotelBrain.ReactionType.NONE
                binding.cardNexiResponseContainer.setCardBackgroundColor(Color.parseColor("#FEF2F2"))
                binding.cardNexiResponseContainer.strokeColor = Color.parseColor("#FECACA")
                binding.tvNexiAlertBadge.visibility = View.VISIBLE
                binding.tvNexiAlertBadge.text = if (response.reactionType == NexiHotelBrain.ReactionType.OFFLINE) {
                    tr(R.string.c_sin_conexion_a_internet_4)
                } else {
                    tr(R.string.c_error_de_conexion_ia)
                }
                binding.tvNexiAlertBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                binding.tvNexiAlertBadge.setTextColor(Color.parseColor("#B91C1C"))
                if (response.reactionType == NexiHotelBrain.ReactionType.OFFLINE) {
                    characterAnimator?.playOfflineConfused()
                } else {
                    characterAnimator?.playAlertReaction()
                }
                setFormattedResponse(response.message, animateWordByWord = false)
                speakIfEnabled(tr(R.string.c_error_de_conexion_con_la_inteligencia))
            } else {
                // Solo se cobra cuando Nexi respondió bien y usó la IA (las respuestas locales son gratis).
                // Una tarea cuenta 1 aunque haya pedido herramientas o encadene varias acciones.
                NexiUsageTracker.record(context, if (response.usedAi) NexiUsageTracker.Event.AI_QUERY else NexiUsageTracker.Event.LOCAL_ANSWER)
                if (NexiQuotaManager.getQuotaStatus(context).countsResponse(response.usedAi)) {
                    if (payWithCredit) {
                        val appCtx = context.applicationContext
                        viewLifecycleOwner.lifecycleScope.launch {
                            if (NexiQuotaManager.chargeCreditForTask(appCtx)) NexiUsageTracker.record(appCtx, NexiUsageTracker.Event.PAID_TASK)
                        }
                    } else {
                        NexiQuotaManager.consumeQuery(context)
                    }
                }
                updateQuotaUi()
                applyNormalResponseCard()
                pendingCelebrateAfterReply = response.actionCompleted
                pendingReactionAfterReply = response.reactionType
                characterAnimator?.setSpeakingMode(true)
                appendSessionEntry(NexiChatEntry(isUser = false, text = response.message))
                setFormattedResponse(response.message, animateWordByWord = true) {
                    updateSpeakingVisualState()
                }
                speakIfEnabled(response.message)
                updateSpeakingVisualState()

                if (response.inlineActions.isNotEmpty()) {
                    populateActionButtons(binding.layoutResponseFollowUpActions, response.inlineActions)
                }
                bindUndoButton(response.undoToken)
                // Acciones encadenadas: se muestra la primera y las demás esperan en cola; cada una
                // tiene su propia confirmación con datos reales.
                pendingFormQueue.clear()
                pendingFormQueue.addAll(response.queuedInlineForms)
                val first = response.pendingInlineForm ?: pendingFormQueue.removeFirstOrNull()
                first?.let { formAction -> inlineFormController?.show(formAction) }
            }

            when (response.soundType) {
                NexiHotelBrain.SoundType.POP -> NexiSoundManager.playPop(context)
                NexiHotelBrain.SoundType.SUCCESS -> NexiSoundManager.playSuccess(context)
                NexiHotelBrain.SoundType.ALERT -> NexiSoundManager.playAlert(context)
                NexiHotelBrain.SoundType.THINKING -> NexiSoundManager.playThinking(context)
                NexiHotelBrain.SoundType.NONE -> {}
            }

            if (response.actionCompleted) {
                completedActionInSession = true
                viewLifecycleOwner.lifecycleScope.launch { NexiAlertCenter.refreshAlerts(context) }
                onActionCompleted?.invoke()
            }

            if (response.navigationIntent != null) {
                val act = activity
                val baseAct = act as? BaseActivity
                try {
                    if (baseAct != null) {
                        baseAct.safeStartToolActivity(response.navigationIntent, bType)
                    } else {
                        val ctx = act ?: context
                        ctx.startActivity(response.navigationIntent)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("NexiDialog", "Error starting activity", e)
                }
                dismissAllowingStateLoss()
            }
        }
    }

    private fun showHideConfirmationDialog() {
        val context = context ?: return
        AlertDialog.Builder(context)
            .setTitle(tr(R.string.c_ocultar_a_nexi))
            .setMessage(tr(R.string.c_deseas_ocultar_a_nexi_de_la))
            .setPositiveButton(tr(R.string.c_ocultar)) { _, _ ->
                hiddenByUser = true
                val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                prefs.edit().putBoolean("hotel_nexi_companion_enabled", false).apply()
                NexiSoundManager.playDismiss(context)
                onHideCompanionRequested?.invoke()
                dismissWithAnimation()
                Toast.makeText(context, tr(R.string.c_nexi_ocultado_reactivalo_en_el_menu), Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }
}
