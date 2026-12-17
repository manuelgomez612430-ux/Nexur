package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ActivityNexiChatBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Chat con Nexi: una conversación como con una persona. Usa el mismo cerebro, las mismas
 * herramientas, la misma cuota y las mismas tarjetas de confirmación (con deshacer) que el panel.
 */
class NexiChatActivity : BaseActivity() {

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, NexiChatActivity::class.java))
        }
    }

    private data class Msg(
        val id: String = UUID.randomUUID().toString(),
        val fromUser: Boolean,
        val text: String,
        val ts: Long = System.currentTimeMillis(),
        val isError: Boolean = false,
        val actions: List<NexiInlineAction> = emptyList(),
        val undo: NexiUndoToken? = null,
        val typing: Boolean = false
    )

    private lateinit var binding: ActivityNexiChatBinding
    private lateinit var formController: NexiInlineFormController
    private val messages = mutableListOf<Msg>()
    private val usedActionIds = mutableSetOf<String>()
    private val formQueue = ArrayDeque<NexiInlineAction>()
    private val adapter = ChatAdapter()
    private var busy = false
    private lateinit var bType: String

    private val speechLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) send(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNexiChatBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.post { NexiLanguageNotice.showOnce(this) }
        applyWindowInsets(binding.headerNexiChat, applyTop = true, applyBottom = false, applyHorizontal = true)
        applyWindowInsets(binding.bottomNexiChat, applyTop = false, applyBottom = true, applyHorizontal = true)

        bType = when (getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("business_type", "PRODUCTS")) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }

        binding.rvNexiChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.rvNexiChat.adapter = adapter
        binding.rvNexiChat.itemAnimator = null

        formController = NexiInlineFormController(
            context = this,
            binding = NexiInlineFormController.FormViews(
                binding.cardNexiInlineForm, binding.tvInlineFormTitle, binding.tvInlineFormSummary,
                binding.layoutInlineFormBody, binding.btnCloseInlineForm, binding.btnInlineFormSecondary,
                binding.btnInlineFormConfirm
            ),
            scope = lifecycleScope,
            onSubmitAction = { runAction(it) },
            onQuickCheckInSubmit = { roomId, guestName, guestDoc, guestPhone, nights, deposit ->
                runQuickCheckIn(roomId, guestName, guestDoc, guestPhone, nights, deposit)
            },
            onFormClosed = {
                binding.scrollNexiChatSuggestions.visibility = View.VISIBLE
                showNextForm()
            },
            onFormShown = {
                (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                    ?.hideSoftInputFromWindow(binding.etNexiChatMessage.windowToken, 0)
                binding.scrollNexiChatSuggestions.visibility = View.GONE
                scrollToEnd()
            }
        )

        binding.btnNexiChatBack.setOnClickListener { finish() }
        binding.btnNexiChatMenu.setOnClickListener { showMenu() }
        binding.btnNexiChatSend.setOnClickListener { sendFromInput() }
        binding.etNexiChatMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendFromInput(); true } else false
        }
        binding.btnNexiChatMic.setOnClickListener { startVoice() }

        setupSuggestions()
        loadHistory()
        if (messages.isEmpty()) {
            addMessage(Msg(fromUser = false, text = greeting()), save = true)
        }
        setStatus(null)
        // Retoma lo que quedó sin confirmar la última vez (en el panel o en este chat).
        val pending = NexiMemory.takePending(this)
        if (pending.isNotEmpty()) {
            addMessage(
                Msg(fromUser = false, text = "Seguimos donde quedamos: te faltaba confirmar **${pending.first().label}**" +
                    (if (pending.size > 1) " y ${pending.size - 1} paso(s) más." else ".")),
                save = false
            )
            formQueue.addAll(pending.drop(1))
            formController.show(pending.first())
        }
    }

    override fun onResume() {
        super.onResume()
        binding.avatarNexiChat.startAnimationLoop()
        binding.avatarNexiChat.setMood(if (busy) NexiAvatarView.Mood.THINKING else NexiAvatarView.Mood.IDLE)
    }

    override fun onPause() {
        binding.avatarNexiChat.stopAnimationLoop()
        super.onPause()
    }

    // ------------------------------------------------------------------ ENVIAR

    private fun greeting(): String {
        val what = when (bType) {
            "HOTEL" -> "tu hotel: reservas, ingresos, salidas, limpieza y cobros"
            "LOANS" -> "tus préstamos: cobros, clientes, cuotas y tu cartera"
            else -> "tu tienda: ventas, stock, gastos, deudores, caja y pedidos"
        }
        return "¡Hola! Soy **Nexi** 👋\nEscríbeme como a una persona. Te ayudo con $what. " +
            "Las preguntas de números al día no gastan tareas de IA, y antes de cambiar algo siempre te pido confirmar."
    }

    private fun setupSuggestions() {
        val list = when (bType) {
            "HOTEL" -> listOf("¿Cómo voy hoy?", "¿Quién llega hoy?", "¿Qué habitaciones están libres?", "Dame un consejo", "¿Cómo voy con mi meta?")
            "LOANS" -> listOf("¿Cómo voy hoy?", "¿Quién me paga hoy?", "¿Quiénes están atrasados?", "¿A quién le presto más?", "¿Cómo voy con mi meta?")
            else -> listOf("¿Cómo voy hoy?", "¿Qué se está agotando?", "¿Tengo pedidos?", "¿Qué no se vende?", "¿Cómo voy con mi meta?")
        }
        val d = resources.displayMetrics.density
        list.forEach { text ->
            val chip = TextView(this).apply {
                this.text = text
                setTextColor(Color.parseColor("#5B21B6"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 18 * d
                    setColor(Color.WHITE)
                    setStroke((1 * d).toInt(), Color.parseColor("#DDD6FE"))
                }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = (6 * d).toInt() }
                setOnClickListener { send(text) }
            }
            binding.layoutNexiChatSuggestions.addView(chip)
        }
    }

    private fun sendFromInput() {
        val text = binding.etNexiChatMessage.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        binding.etNexiChatMessage.setText("")
        send(text)
    }

    private fun send(text: String) {
        if (busy) {
            Toast.makeText(this, "Espera a que Nexi termine de responder.", Toast.LENGTH_SHORT).show()
            return
        }
        formController.hide()
        formQueue.clear()
        binding.scrollNexiChatSuggestions.visibility = View.VISIBLE
        addMessage(Msg(fromUser = true, text = text), save = true)

        val status = NexiQuotaManager.getQuotaStatus(this)
        if (!status.canMakeQuery) {
            // Sin cuota del plan: lo que responde la app sola sigue gratis; si hay créditos, 1 crédito por tarea.
            setBusy(true)
            lifecycleScope.launch {
                val local = if (status.isFreeUser) null else NexiAiAgent.tryLocalAnswer(this@NexiChatActivity, text)
                if (local != null) {
                    setBusy(false)
                    showResponse(local, payWithCredit = false)
                    return@launch
                }
                val credits = AiCreditsManager.cachedWallet(this@NexiChatActivity)
                    ?.let { it.planCredits + it.rewardCredits + it.purchasedCredits }
                if (credits == null || credits >= NexiQuotaManager.NEXI_CREDIT_COST) {
                    ask(text, payWithCredit = true)
                } else {
                    setBusy(false)
                    val msg = if (status.isFreeUser) tr(R.string.c_ya_usaste_tus_pruebas_gratis_de_2, status.limit, "tu negocio")
                    else tr(R.string.c_has_alcanzado_tu_limite_de_consultas, status.limit)
                    addMessage(Msg(fromUser = false, text = msg, isError = true), save = false)
                    NexiSoundManager.playAlert(this@NexiChatActivity)
                    NexiQuotaManager.showUpgradeOrLimitDialog(this@NexiChatActivity)
                }
            }
            return
        }
        setBusy(true)
        lifecycleScope.launch { ask(text, payWithCredit = false) }
    }

    private suspend fun ask(text: String, payWithCredit: Boolean) {
        val response = if (bType == "HOTEL") NexiHotelBrain.processQuery(this, text)
        else NexiAiAgent.processQueryWithAi(this, text)
        if (isFinishing || isDestroyed) return
        setBusy(false)
        showResponse(response, payWithCredit)
    }

    private fun showResponse(response: NexiHotelBrain.NexiResponse, payWithCredit: Boolean) {
        if (response.isError) {
            addMessage(Msg(fromUser = false, text = response.message, isError = true), save = false)
            binding.avatarNexiChat.setMood(NexiAvatarView.Mood.ALERT)
            NexiSoundManager.playAlert(this)
            return
        }
        // Se cobra igual que en el panel: solo si respondió bien y usó IA.
        NexiUsageTracker.record(this, if (response.usedAi) NexiUsageTracker.Event.AI_QUERY else NexiUsageTracker.Event.LOCAL_ANSWER)
        if (NexiQuotaManager.getQuotaStatus(this).countsResponse(response.usedAi)) {
            if (payWithCredit) {
                val appCtx = applicationContext
                lifecycleScope.launch {
                    if (NexiQuotaManager.chargeCreditForTask(appCtx)) NexiUsageTracker.record(appCtx, NexiUsageTracker.Event.PAID_TASK)
                }
            } else {
                NexiQuotaManager.consumeQuery(this)
            }
        }
        setStatus(null)
        addMessage(Msg(fromUser = false, text = response.message, actions = response.inlineActions, undo = response.undoToken), save = true)
        binding.avatarNexiChat.setMood(NexiAvatarView.Mood.SPEAKING)
        binding.avatarNexiChat.postDelayed({ if (!busy) binding.avatarNexiChat.setMood(NexiAvatarView.Mood.IDLE) }, 2200L)
        playSound(response.soundType)

        formQueue.clear()
        formQueue.addAll(response.queuedInlineForms)
        val first = response.pendingInlineForm ?: formQueue.removeFirstOrNull()
        first?.let { formController.show(it) }

        response.navigationIntent?.let { intent ->
            try { safeStartToolActivity(intent, bType) } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ ACCIONES

    private fun onActionTapped(action: NexiInlineAction) {
        if (busy) return
        NexiSoundManager.playPop(this)
        if (action.type == NexiInlineActionType.PRODUCTS_SCAN_INVOICE || action.type == NexiInlineActionType.PRODUCTS_PHOTO_SEARCH || action.type == NexiInlineActionType.PRODUCTS_PHOTO_LIST || action.type == NexiInlineActionType.GENERAL_OPEN_CHAT) {
            Toast.makeText(this, "Eso se hace desde el panel de Nexi.", Toast.LENGTH_SHORT).show()
            return
        }
        if (action.requiresInlineForm) formController.show(action) else runAction(action)
    }

    private fun runAction(action: NexiInlineAction) {
        addMessage(Msg(fromUser = true, text = action.label), save = true)
        setBusy(true)
        lifecycleScope.launch {
            val outcome = NexiActionExecutor.execute(this@NexiChatActivity, action)
            if (outcome.success) NexiUsageTracker.record(this@NexiChatActivity, NexiUsageTracker.Event.ACTION_DONE, action.type.name)
            if (isFinishing || isDestroyed) return@launch
            setBusy(false)
            showOutcome(outcome)
            showNextForm()
        }
    }

    private fun runQuickCheckIn(roomId: String, guestName: String, guestDoc: String, guestPhone: String, nights: Int, deposit: Double) {
        addMessage(Msg(fromUser = true, text = "🔑 Ingreso: $guestName ($nights noches)"), save = true)
        setBusy(true)
        lifecycleScope.launch {
            val res = NexiBusinessOperations.performQuickCheckIn(this@NexiChatActivity, roomId, guestName, guestDoc, guestPhone, nights, deposit)
            NexiAlertCenter.refreshAlerts(this@NexiChatActivity)
            if (isFinishing || isDestroyed) return@launch
            setBusy(false)
            showOutcome(
                NexiActionOutcome(
                    success = res.success,
                    message = res.message,
                    soundType = if (res.success) NexiHotelBrain.SoundType.SUCCESS else NexiHotelBrain.SoundType.ALERT,
                    dataChanged = res.success
                )
            )
        }
    }

    private fun runUndo(token: NexiUndoToken) {
        setBusy(true)
        lifecycleScope.launch {
            val res = NexiActionExecutor.executeUndo(this@NexiChatActivity, token.id)
            if (res.success) NexiUsageTracker.record(this@NexiChatActivity, NexiUsageTracker.Event.ACTION_UNDONE)
            if (isFinishing || isDestroyed) return@launch
            setBusy(false)
            showOutcome(res)
        }
    }

    private fun showOutcome(outcome: NexiActionOutcome) {
        addMessage(
            Msg(fromUser = false, text = outcome.message, isError = !outcome.success, actions = outcome.followUpActions, undo = outcome.undoToken),
            save = true
        )
        playSound(outcome.soundType)
        if (outcome.success) {
            binding.avatarNexiChat.setMood(NexiAvatarView.Mood.HAPPY)
            binding.avatarNexiChat.postDelayed({ if (!busy) binding.avatarNexiChat.setMood(NexiAvatarView.Mood.IDLE) }, 1800L)
        }
        outcome.openIntent?.let { intent ->
            try {
                if (outcome.shouldDismissSheet) safeStartToolActivity(intent, bType) else startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_aplicacion), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showNextForm() {
        val next = formQueue.removeFirstOrNull() ?: return
        formController.show(next)
    }

    private fun playSound(type: NexiHotelBrain.SoundType) {
        when (type) {
            NexiHotelBrain.SoundType.POP -> NexiSoundManager.playPop(this)
            NexiHotelBrain.SoundType.SUCCESS -> NexiSoundManager.playSuccess(this)
            NexiHotelBrain.SoundType.ALERT -> NexiSoundManager.playAlert(this)
            NexiHotelBrain.SoundType.THINKING -> NexiSoundManager.playThinking(this)
            NexiHotelBrain.SoundType.NONE -> {}
        }
    }

    // ------------------------------------------------------------------ ESTADO, VOZ Y MENÚ

    private val typingHandler = Handler(Looper.getMainLooper())
    private var typingStep = 0
    private val typingTick = object : Runnable {
        override fun run() {
            typingStep = (typingStep + 1) % 4
            val idx = messages.indexOfFirst { it.typing }
            if (idx >= 0) adapter.notifyItemChanged(idx)
            typingHandler.postDelayed(this, 380L)
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        binding.btnNexiChatSend.alpha = if (value) 0.5f else 1f
        messages.removeAll { it.typing }
        if (value) {
            messages.add(Msg(fromUser = false, text = "", typing = true))
            typingHandler.removeCallbacks(typingTick)
            typingHandler.post(typingTick)
            binding.avatarNexiChat.setMood(NexiAvatarView.Mood.THINKING)
        } else {
            typingHandler.removeCallbacks(typingTick)
        }
        adapter.notifyDataSetChanged()
        scrollToEnd()
        setStatus(if (value) "escribiendo…" else null)
    }

    private fun setStatus(text: String?) {
        binding.tvNexiChatStatus.text = text ?: run {
            val q = NexiQuotaManager.getQuotaStatus(this)
            when {
                q.isFreeUser && q.canMakeQuery -> "en línea · te quedan ${q.remaining} consultas gratis hoy"
                q.isFreeUser -> "en línea · consultas gratis de hoy agotadas"
                q.canMakeQuery -> "en línea · te quedan ${q.remaining} tareas de IA hoy"
                else -> "en línea · respuestas sin IA gratis"
            }
        }
    }

    private fun startVoice() {
        try {
            speechLauncher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es") // Nexi por ahora solo entiende español
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Háblale a Nexi")
            })
        } catch (_: Exception) {
            Toast.makeText(this, "Este teléfono no tiene reconocimiento de voz.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showMenu() {
        val popup = android.widget.PopupMenu(this, binding.btnNexiChatMenu)
        popup.menu.add(0, 2, 0, "Lo que Nexi recuerda")
        popup.menu.add(0, 1, 1, "Borrar conversación")
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId == 2) { send("¿Qué recuerdas?"); return@setOnMenuItemClickListener true }
            AlertDialog.Builder(this)
                .setTitle("¿Borrar la conversación?")
                .setMessage("Se borran los mensajes de este chat. Las notas que le pediste recordar a Nexi y tus datos del negocio no cambian.")
                .setPositiveButton("Borrar") { _, _ ->
                    messages.clear()
                    usedActionIds.clear()
                    NexiAiAgent.clearHistory(this)
                    saveHistory()
                    addMessage(Msg(fromUser = false, text = greeting()), save = true)
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
            true
        }
        popup.show()
    }

    // ------------------------------------------------------------------ HISTORIAL (en el teléfono)

    private val historyKey get() = "history_$bType"

    private fun addMessage(msg: Msg, save: Boolean) {
        val typingIdx = messages.indexOfFirst { it.typing }
        if (typingIdx >= 0) messages.add(typingIdx, msg) else messages.add(msg)
        adapter.notifyDataSetChanged()
        scrollToEnd()
        if (save) saveHistory()
    }

    private fun scrollToEnd() {
        binding.rvNexiChat.post {
            if (adapter.itemCount > 0) binding.rvNexiChat.scrollToPosition(adapter.itemCount - 1)
        }
    }

    private fun saveHistory() {
        val arr = JSONArray()
        messages.filter { !it.typing }.takeLast(120).forEach {
            arr.put(JSONObject().put("u", it.fromUser).put("t", it.text).put("ts", it.ts).put("e", it.isError))
        }
        getSharedPreferences("NexiChat", MODE_PRIVATE).edit().putString(historyKey, arr.toString()).apply()
    }

    private fun loadHistory() {
        val raw = getSharedPreferences("NexiChat", MODE_PRIVATE).getString(historyKey, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                messages.add(Msg(fromUser = o.optBoolean("u"), text = o.optString("t"), ts = o.optLong("ts"), isError = o.optBoolean("e")))
            }
        } catch (_: Exception) {}
        adapter.notifyDataSetChanged()
        scrollToEnd()
    }

    override fun onDestroy() {
        NexiMemory.savePending(this, listOfNotNull(formController.currentAction) + formQueue.toList())
        typingHandler.removeCallbacks(typingTick)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ BURBUJAS

    private fun formatText(input: String): CharSequence {
        val builder = SpannableStringBuilder()
        var index = 0
        for (m in Regex("\\*\\*(.+?)\\*\\*").findAll(input)) {
            if (m.range.first > index) builder.append(input.substring(index, m.range.first))
            val start = builder.length
            builder.append(m.groupValues[1])
            builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            index = m.range.last + 1
        }
        if (index < input.length) builder.append(input.substring(index))
        return builder
    }

    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private inner class ChatAdapter : RecyclerView.Adapter<ChatAdapter.Holder>() {

        inner class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

        private val d get() = resources.displayMetrics.density
        private fun dp(v: Int) = (v * d).toInt()

        override fun getItemCount(): Int = messages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(dp(10), dp(3), dp(10), dp(3))
            }
            return Holder(row)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val m = messages[position]
            val row = holder.row
            row.removeAllViews()
            row.gravity = if (m.fromUser) Gravity.END else Gravity.START
            val maxW = (resources.displayMetrics.widthPixels * 0.80f).toInt()

            val bubble = LinearLayout(row.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(6))
                background = GradientDrawable().apply {
                    val r = dp(16).toFloat()
                    val s = dp(4).toFloat()
                    cornerRadii = if (m.fromUser) floatArrayOf(r, r, s, s, r, r, r, r) else floatArrayOf(s, s, r, r, r, r, r, r)
                    setColor(
                        when {
                            m.fromUser -> Color.parseColor("#7C3AED")
                            m.isError -> Color.parseColor("#FEF2F2")
                            else -> Color.WHITE
                        }
                    )
                    if (!m.fromUser) setStroke(dp(1), Color.parseColor(if (m.isError) "#FECACA" else "#ECE8F7"))
                }
                elevation = if (m.fromUser) 0f else d
            }
            val tv = TextView(row.context).apply {
                maxWidth = maxW - dp(24)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setTextColor(
                    when {
                        m.fromUser -> Color.WHITE
                        m.isError -> Color.parseColor("#991B1B")
                        else -> Color.parseColor("#1E1B4B")
                    }
                )
                text = if (m.typing) "Nexi está escribiendo" + ".".repeat(typingStep) else formatText(m.text)
                if (m.typing) setTypeface(typeface, Typeface.ITALIC)
                setTextIsSelectable(!m.typing)
            }
            bubble.addView(tv)
            if (!m.typing) {
                bubble.addView(TextView(row.context).apply {
                    text = timeFormat.format(Date(m.ts))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    setTextColor(Color.parseColor(if (m.fromUser) "#DDD6FE" else "#94A3B8"))
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                })
            }
            row.addView(bubble, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            // Botones de acción bajo la respuesta de Nexi (cada uno se usa una vez).
            val buttons = m.actions + listOfNotNull(m.undo?.let {
                NexiInlineAction(id = "undo_" + it.id, label = "↩️ ${it.label}", type = NexiInlineActionType.GENERAL_OPEN_CHAT)
            })
            buttons.forEach { action ->
                val used = action.id in usedActionIds
                val btn = MaterialButton(row.context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = action.label
                    isAllCaps = false
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    cornerRadius = dp(18)
                    minHeight = dp(38)
                    insetTop = 0
                    insetBottom = 0
                    strokeColor = android.content.res.ColorStateList.valueOf(Color.parseColor("#C4B5FD"))
                    setTextColor(Color.parseColor("#5B21B6"))
                    isEnabled = !used && !busy
                    alpha = if (used) 0.45f else 1f
                    setOnClickListener {
                        usedActionIds += action.id
                        notifyItemChanged(holder.adapterPosition)
                        val undo = m.undo
                        if (action.id.startsWith("undo_") && undo != null) runUndo(undo) else onActionTapped(action)
                    }
                }
                row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                })
            }
        }
    }
}
