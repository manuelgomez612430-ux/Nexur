package com.gomezmart.app.team

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.NexiBusinessOperations
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Centro de equipo (interfaz mínima; el diseño final lo hace otra IA):
 *  - Mis tareas: las que me tocan (tomar / completar).
 *  - Equipo: todas las tareas (dueño y `team.tasks`): crear, delegar, programar, cancelar, reabrir.
 *  - Actividad: lo que pasa en el negocio (dueño y `team.activity`).
 *  - Pagos: sueldos programados y pagos al personal (dueño y `team.payroll`; cada miembro ve lo suyo).
 *
 * Solo con plan PRO / Empresarial y colaboradores. Todo cambio pasa por el servidor (TeamWork).
 */
class TeamWorkActivity : BaseActivity() {

    companion object {
        const val EXTRA_TAB = "TAB"
        const val TAB_MINE = "MINE"
        const val TAB_TEAM = "TEAM"
        const val TAB_ACTIVITY = "ACTIVITY"
        const val TAB_PAY = "PAY"

        const val EXTRA_BUSINESS_TYPE = "BUSINESS_TYPE"

        /** Abrir directo el diálogo de pago de una persona (desde Equipo). */
        const val EXTRA_MEMBER_UID = "MEMBER_UID"
        const val EXTRA_MEMBER_NAME = "MEMBER_NAME"
        const val EXTRA_MEMBER_ROLE = "MEMBER_ROLE"
        const val EXTRA_PAY_ACTION = "PAY_ACTION"
        const val PAY_SCHEDULE = "SCHEDULE"
        const val PAY_REGISTER = "REGISTER"

        fun intent(context: Context, tab: String? = null, businessType: String? = null): Intent =
            Intent(context, TeamWorkActivity::class.java).apply {
                if (tab != null) putExtra(EXTRA_TAB, tab)
                if (!businessType.isNullOrBlank()) putExtra(EXTRA_BUSINESS_TYPE, businessType.uppercase())
            }

        fun payIntent(context: Context, businessType: String, memberUid: String, memberName: String, memberRole: String, action: String): Intent =
            intent(context, TAB_PAY, businessType)
                .putExtra(EXTRA_MEMBER_UID, memberUid)
                .putExtra(EXTRA_MEMBER_NAME, memberName)
                .putExtra(EXTRA_MEMBER_ROLE, memberRole)
                .putExtra(EXTRA_PAY_ACTION, action)
    }

    private var pendingPayAction: String? = null
    private var pendingMember: TeamWorkPerson? = null
    private var statusLoaded = false
    private var teamWorkEnabled = false
    private var payrollsLoaded = false

    private val db = FirebaseFirestore.getInstance()
    private val registrations = mutableListOf<ListenerRegistration>()
    private val dateFmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
    private val dayFmt = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

    private lateinit var ownerUid: String
    private lateinit var myUid: String
    private lateinit var businessType: String
    private var people: List<TeamWorkPerson> = emptyList()
    private var tab = TAB_MINE
    private var showClosed = false

    private lateinit var content: LinearLayout
    private lateinit var tabsRow: LinearLayout
    private lateinit var actionButton: Button
    private lateinit var infoPanel: LinearLayout
    private lateinit var infoPill: TextView

    private val dp by lazy { resources.displayMetrics.density }
    private fun Int.px() = (this * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        val owner = TeamWork.currentOwnerUid(this)
        if (uid == null || owner == null || isGuestUser()) {
            Toast.makeText(this, tr(com.gomezmart.app.R.string.c_inicia_sesion_para_usar_el_equipo), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        myUid = uid
        ownerUid = owner
        businessType = intent.getStringExtra(EXTRA_BUSINESS_TYPE)?.takeIf { it in setOf("HOTEL", "PRODUCTS", "LOANS") }
            ?: TeamWork.currentBusinessType(this)
        tab = intent.getStringExtra(EXTRA_TAB) ?: if (TeamWork.isOwner(this)) TAB_TEAM else TAB_MINE
        val memberUid = intent.getStringExtra(EXTRA_MEMBER_UID).orEmpty()
        val payAction = intent.getStringExtra(EXTRA_PAY_ACTION)?.takeIf { it == PAY_SCHEDULE || it == PAY_REGISTER }
        if (payAction != null && memberUid.isNotBlank() && savedInstanceState == null) {
            tab = TAB_PAY
            pendingPayAction = payAction
            pendingMember = TeamWorkPerson(
                memberUid,
                intent.getStringExtra(EXTRA_MEMBER_NAME).orEmpty().ifBlank { "Colaborador" },
                intent.getStringExtra(EXTRA_MEMBER_ROLE).orEmpty()
            )
        }
        if (!tabAllowed(tab)) tab = TAB_MINE
        buildLayout()
        renderTabs()
        lifecycleScope.launch {
            val status = TeamWork.refreshStatus(this@TeamWorkActivity, ownerUid, businessType)
            people = status.people
            statusLoaded = true
            teamWorkEnabled = status.enabled
            if (!status.enabled) showDisabled(status.message)
            else runPendingPayAction()
        }
    }

    /** Abre "Programar pago" o "Registrar pago" pedido desde Equipo, cuando ya hay personas y sueldos. */
    private fun runPendingPayAction() {
        val action = pendingPayAction ?: return
        val base = pendingMember ?: return
        if (!statusLoaded || !payrollsLoaded || isFinishing || isDestroyed) return
        pendingPayAction = null
        pendingMember = null
        if (!teamWorkEnabled || !TeamWork.canManagePayroll(this)) return
        val person = people.firstOrNull { it.uid == base.uid } ?: base
        if (action == PAY_SCHEDULE) payrollDialog(person, payrolls[person.uid])
        else registerPaymentDialog(person, payrolls[person.uid])
    }

    override fun onStart() {
        super.onStart()
        if (::content.isInitialized) listen()
    }

    override fun onStop() {
        super.onStop()
        clearListeners()
    }

    private fun clearListeners() {
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    private fun tabAllowed(t: String) = when (t) {
        TAB_MINE -> !TeamWork.isOwner(this)
        TAB_TEAM -> TeamWork.canCoordinate(this)
        TAB_ACTIVITY -> TeamWork.canSeeActivity(this)
        TAB_PAY -> true
        else -> false
    }

    // ------------------------------------------------------------------ armado

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F8FAFC"))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.px(), 12.px(), 12.px(), 8.px())
        }
        header.addView(Button(this).apply {
            text = "←"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(48.px(), 48.px()))
        header.addView(TextView(this).apply {
            text = tr(com.gomezmart.app.R.string.c_equipo, TeamPermissions.businessLabel(businessType))
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(8.px(), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        applyWindowInsets(header, applyTop = true, applyBottom = false)

        // Panel informativo con botón de ocultar y pastilla para volver a mostrarlo.
        val prefs = getSharedPreferences("TeamWork", MODE_PRIVATE)
        infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12.px(), 10.px(), 8.px(), 10.px())
            background = GradientDrawable().apply { setColor(Color.parseColor("#EEF2FF")); cornerRadius = 12 * dp }
        }
        infoPanel.addView(TextView(this).apply {
            text = tr(com.gomezmart.app.R.string.c_aqui_se_reparten_las_tareas_del) +
                tr(com.gomezmart.app.R.string.c_nexi_pide_la_limpieza_sola_cuando)
            textSize = 13f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        infoPanel.addView(Button(this).apply {
            text = tr(com.gomezmart.app.R.string.c_ocultar)
            setOnClickListener {
                prefs.edit().putBoolean("info_hidden", true).apply()
                infoPanel.visibility = View.GONE
                infoPill.visibility = View.VISIBLE
            }
        })
        infoPill = TextView(this).apply {
            text = tr(com.gomezmart.app.R.string.c_como_funciona)
            textSize = 12f
            setPadding(12.px(), 4.px(), 12.px(), 4.px())
            background = GradientDrawable().apply { setColor(Color.parseColor("#80E0E7FF")); cornerRadius = 50 * dp }
            setOnClickListener {
                prefs.edit().putBoolean("info_hidden", false).apply()
                infoPanel.visibility = View.VISIBLE
                visibility = View.GONE
            }
        }
        val hidden = prefs.getBoolean("info_hidden", false)
        infoPanel.visibility = if (hidden) View.GONE else View.VISIBLE
        infoPill.visibility = if (hidden) View.VISIBLE else View.GONE
        root.addView(infoPanel, marginParams(12, 0, 12, 8))
        root.addView(infoPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(12.px(), 0, 0, 8.px())
        })

        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8.px(), 0, 8.px(), 0) }
        root.addView(HorizontalScrollView(this).apply { addView(tabsRow) })

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12.px(), 8.px(), 12.px(), 80.px()) }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        actionButton = Button(this).apply { setOnClickListener { onMainAction() } }
        root.addView(actionButton, marginParams(12, 4, 12, 12))
        applyWindowInsets(actionButton, applyTop = false, applyBottom = true)
        setContentView(root)
    }

    private fun marginParams(l: Int, t: Int, r: Int, b: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(l.px(), t.px(), r.px(), b.px())
        }

    private fun renderTabs() {
        tabsRow.removeAllViews()
        val tabs = listOf(TAB_MINE to "Mis tareas", TAB_TEAM to "Tareas del equipo", TAB_ACTIVITY to "Actividad", TAB_PAY to "Pagos")
        for ((key, label) in tabs) {
            if (!tabAllowed(key)) continue
            tabsRow.addView(Button(this).apply {
                text = label
                isAllCaps = false
                alpha = if (key == tab) 1f else 0.55f
                setOnClickListener {
                    tab = key
                    renderTabs()
                    clearListeners()
                    listen()
                }
            })
        }
        actionButton.visibility = View.VISIBLE
        actionButton.text = when (tab) {
            TAB_TEAM -> "＋ Nueva tarea"
            TAB_MINE -> "⚠️ Reportar algo"
            TAB_PAY -> if (TeamWork.canManagePayroll(this)) "＋ Registrar pago" else ""
            else -> ""
        }
        if (actionButton.text.isNullOrBlank()) actionButton.visibility = View.GONE
    }

    private fun showDisabled(message: String) {
        content.removeAllViews()
        actionButton.visibility = View.GONE
        content.addView(TextView(this).apply {
            text = message.ifBlank {
                tr(com.gomezmart.app.R.string.c_las_tareas_y_pagos_del_equipo)
            }
            textSize = 15f
            setPadding(8.px(), 24.px(), 8.px(), 8.px())
        })
    }

    private fun emptyText(msg: String) {
        content.addView(TextView(this).apply {
            text = msg
            setPadding(8.px(), 24.px(), 8.px(), 8.px())
            setTextColor(Color.parseColor("#64748B"))
        })
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(12.px(), 10.px(), 12.px(), 10.px())
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = 12 * dp
            setStroke(1.px(), Color.parseColor("#E2E8F0"))
        }
    }

    private fun line(text: String, size: Float = 13f, bold: Boolean = false, color: String = "#334155") = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.parseColor(color))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    // ------------------------------------------------------------------ datos

    private fun owner() = db.collection("users").document(ownerUid)

    private fun listen() {
        content.removeAllViews()
        when (tab) {
            TAB_MINE -> registrations += owner().collection("team_tasks")
                .whereArrayContains("audience", myUid)
                .addSnapshotListener { snap, err ->
                    if (isFinishing) return@addSnapshotListener
                    if (err != null || snap == null) { showError(); return@addSnapshotListener }
                    val list = snap.documents.map { TeamWork.parseTask(it) }
                        .filter { it.businessType == businessType && it.status != "SUGGESTED" && it.status != "SCHEDULED" }
                    renderTasks(list, coordinator = false)
                }
            TAB_TEAM -> registrations += owner().collection("team_tasks")
                .orderBy("createdAt", Query.Direction.DESCENDING).limit(150)
                .addSnapshotListener { snap, err ->
                    if (isFinishing) return@addSnapshotListener
                    if (err != null || snap == null) { showError(); return@addSnapshotListener }
                    renderTasks(snap.documents.map { TeamWork.parseTask(it) }.filter { it.businessType == businessType }, coordinator = true)
                }
            TAB_ACTIVITY -> registrations += owner().collection("team_activity")
                .orderBy("at", Query.Direction.DESCENDING).limit(150)
                .addSnapshotListener { snap, err ->
                    if (isFinishing) return@addSnapshotListener
                    if (err != null || snap == null) { showError(); return@addSnapshotListener }
                    renderActivity(snap.documents.map { TeamWork.parseActivity(it) })
                }
            TAB_PAY -> listenPayments()
        }
    }

    private fun showError() {
        content.removeAllViews()
        emptyText(tr(com.gomezmart.app.R.string.c_no_se_pudo_cargar_revisa_tu))
    }

    // ------------------------------------------------------------------ tareas

    private fun renderTasks(all: List<TeamTask>, coordinator: Boolean) {
        content.removeAllViews()
        if (coordinator) {
            content.addView(CheckBox(this).apply {
                text = tr(com.gomezmart.app.R.string.c_mostrar_hechas_y_canceladas)
                isChecked = showClosed
                setOnCheckedChangeListener { _, c -> showClosed = c; renderTasks(all, true) }
            })
        }
        val order = listOf("SUGGESTED", "PENDING", "IN_PROGRESS", "SCHEDULED", "DONE", "CANCELLED")
        val list = all.filter { showClosed || it.isOpen || (!coordinator && it.completedAt > System.currentTimeMillis() - 86_400_000L) }
            .sortedWith(compareBy<TeamTask>({ order.indexOf(it.status) }, { if (it.priority == "URGENT") 0 else 1 }, { -it.createdAt }))
        if (list.isEmpty()) {
            emptyText(if (coordinator) tr(com.gomezmart.app.R.string.c_no_hay_tareas_abiertas_crea_una) else tr(com.gomezmart.app.R.string.c_no_tienes_tareas_pendientes))
            return
        }
        list.forEach { content.addView(taskCard(it, coordinator), marginParams(0, 0, 0, 8)) }
    }

    private fun taskCard(t: TeamTask, coordinator: Boolean): View {
        val c = card()
        val urgent = if (t.priority == "URGENT") "🔴 " else ""
        c.addView(line("$urgent${t.title}", 15f, bold = true, color = "#0F172A"))
        val parts = mutableListOf(t.statusLabel, t.assigneeLabel())
        if (t.targetLabel.isNotBlank() && !t.title.contains(t.targetLabel)) parts += t.targetLabel
        c.addView(line(parts.joinToString(" · ")))
        val extra = mutableListOf<String>()
        if (t.status == "SCHEDULED" && t.scheduledFor > 0) extra += "Empieza ${dateFmt.format(Date(t.scheduledFor))}"
        if (t.dueAt > 0 && t.isOpen) extra += "Vence ${dateFmt.format(Date(t.dueAt))}"
        if (t.repeat == "DAILY") extra += tr(com.gomezmart.app.R.string.c_se_repite_cada_dia)
        if (t.repeat == "WEEKLY") extra += tr(com.gomezmart.app.R.string.c_se_repite_cada_semana)
        if (t.createdByName.isNotBlank()) extra += tr(com.gomezmart.app.R.string.c_pedida_por, if (t.source == "NEXI") "Nexi" else t.createdByName)
        if (t.status == "DONE") extra += "Hecha por ${t.completedByName} ${if (t.completedAt > 0) dateFmt.format(Date(t.completedAt)) else ""}"
        if (extra.isNotEmpty()) c.addView(line(extra.joinToString(" · "), 12f, color = "#64748B"))
        if (t.notes.isNotBlank()) c.addView(line(t.notes, 12f))
        if (t.note.isNotBlank()) c.addView(line("Nota: ${t.note}", 12f, color = "#475569"))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        fun btn(label: String, onClick: () -> Unit) = buttons.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        })
        val mineOrRole = t.assigneeUid == myUid || t.assigneeUid.isBlank()
        if (t.status == "PENDING" && mineOrRole && t.assigneeUid != myUid && !TeamWork.isOwner(this)) btn("Tomar") { act(t, "TAKE") }
        if ((t.status == "PENDING" || t.status == "IN_PROGRESS") && (mineOrRole || coordinator)) btn("✅ Hecha") { askNoteThen("¿Algo que comentar?") { note -> act(t, "DONE", note) } }
        if (coordinator) {
            if (t.status == "SUGGESTED") btn("Aprobar") { act(t, "APPROVE") }
            if (t.isOpen) btn("Delegar") { pickAssignee { uid, role -> act(t, "REASSIGN", assigneeUid = uid, assigneeRole = role) } }
            if (t.isOpen) btn("Cancelar") { askNoteThen("Motivo (opcional)") { note -> act(t, "CANCEL", note) } }
            if (t.status == "DONE") btn("Reabrir") { askNoteThen("¿Qué faltó?") { note -> act(t, "REOPEN", note) } }
        }
        if (buttons.childCount > 0) c.addView(buttons)
        return c
    }

    private fun act(t: TeamTask, action: String, note: String = "", assigneeUid: String? = null, assigneeRole: String? = null) {
        lifecycleScope.launch {
            val r = TeamWork.updateTask(ownerUid, t.id, action, note, assigneeUid, assigneeRole)
            if (!r.ok) {
                Toast.makeText(this@TeamWorkActivity, r.message.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_completar) }, Toast.LENGTH_LONG).show()
                return@launch
            }
            // Limpieza hecha: la habitación queda disponible también en este teléfono.
            if (action == "DONE" && t.kind == "CLEANING" && t.targetType == "room" && t.targetId.isNotBlank()) {
                runCatching { NexiBusinessOperations.markHotelRoomClean(this@TeamWorkActivity, roomId = t.targetId) }
            }
            Toast.makeText(this@TeamWorkActivity, tr(com.gomezmart.app.R.string.c_listo), Toast.LENGTH_SHORT).show()
        }
    }

    private fun askNoteThen(hint: String, then: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint }
        AlertDialog.Builder(this)
            .setView(input)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_aceptar)) { _, _ -> then(input.text.toString().trim()) }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_volver), null)
            .show()
    }

    /** Elegir a una persona o a todo un rol. */
    private fun pickAssignee(then: (String?, String?) -> Unit) {
        val roles = roleOptions()
        val labels = people.map { "${it.name} (${TeamPermissions.roleLabel(businessType, it.role)})" } + roles.map { tr(com.gomezmart.app.R.string.c_todo_el_rol, it.second) }
        if (labels.isEmpty()) {
            Toast.makeText(this, tr(com.gomezmart.app.R.string.c_aun_no_hay_personas_en_el), Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_a_quien))
            .setItems(labels.toTypedArray()) { _, i ->
                if (i < people.size) then(people[i].uid, null) else then(null, roles[i - people.size].first)
            }
            .show()
    }

    private fun roleOptions(): List<Pair<String, String>> = when (businessType) {
        "HOTEL" -> listOf("frontdesk", "housekeeping", "maintenance", "admin", "finance")
        "PRODUCTS" -> listOf("seller", "stock", "admin", "finance")
        else -> listOf("collector", "advisor", "admin", "finance")
    }.map { it to TeamPermissions.roleLabel(businessType, it) }

    private fun kindOptions(): List<Pair<String, String>> = buildList {
        add("GENERAL" to "Tarea general")
        when (businessType) {
            "HOTEL" -> { add("CLEANING" to "Limpieza"); add("MAINTENANCE" to "Mantenimiento") }
            "PRODUCTS" -> { add("RESTOCK" to "Reponer stock"); add("ORDER" to "Atender pedido") }
            "LOANS" -> add("COLLECTION" to "Cobrar")
        }
    }

    private fun onMainAction() {
        when (tab) {
            TAB_TEAM -> newTaskDialog()
            TAB_MINE -> reportDialog()
            TAB_PAY -> pickPersonThen { registerPaymentDialog(it, null) }
        }
    }

    private fun reportDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.px(), 8.px(), 20.px(), 0) }
        val title = EditText(this).apply { hint = tr(com.gomezmart.app.R.string.c_que_pasa_ej_falta_jabon_en) }
        val notes = EditText(this).apply { hint = "Detalle (opcional)" }
        box.addView(title); box.addView(notes)
        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_reportar_al_dueno_y_administracion))
            .setView(box)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_enviar)) { _, _ ->
                val text = title.text.toString().trim()
                if (text.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    val r = TeamWork.createTask(ownerUid, businessType, "REPORT", text, notes.text.toString().trim())
                    Toast.makeText(this@TeamWorkActivity, if (r.ok) "Reporte enviado" else r.message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    private fun newTaskDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.px(), 8.px(), 20.px(), 0) }
        val title = EditText(this).apply { hint = tr(com.gomezmart.app.R.string.c_que_hay_que_hacer) }
        val notes = EditText(this).apply { hint = "Detalle (opcional)" }
        val kinds = kindOptions()
        val kindSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@TeamWorkActivity, android.R.layout.simple_spinner_dropdown_item, kinds.map { it.second }) }
        val assigneeLabel = TextView(this).apply { text = tr(com.gomezmart.app.R.string.c_a_quien_el_rol_que_corresponde); setPadding(0, 8.px(), 0, 0) }
        var assigneeUid: String? = null
        var assigneeRole: String? = null
        val chooseBtn = Button(this).apply {
            text = tr(com.gomezmart.app.R.string.c_elegir_a_quien); isAllCaps = false
            setOnClickListener {
                pickAssignee { uid, role ->
                    assigneeUid = uid; assigneeRole = role
                    assigneeLabel.text = tr(com.gomezmart.app.R.string.c_a_quien_2) + (people.firstOrNull { it.uid == uid }?.name ?: TeamPermissions.roleLabel(businessType, role.orEmpty()))
                }
            }
        }
        var scheduledFor = 0L
        var dueAt = 0L
        val whenLabel = TextView(this).apply { text = "Empieza: ahora" }
        val scheduleBtn = Button(this).apply {
            text = tr(com.gomezmart.app.R.string.c_programar_inicio); isAllCaps = false
            setOnClickListener { pickDateTime { ms -> scheduledFor = ms; whenLabel.text = tr(com.gomezmart.app.R.string.c_empieza, dateFmt.format(Date(ms))) } }
        }
        val dueLabel = TextView(this).apply { text = tr(com.gomezmart.app.R.string.c_sin_fecha_limite) }
        val dueBtn = Button(this).apply {
            text = tr(com.gomezmart.app.R.string.c_fecha_limite); isAllCaps = false
            setOnClickListener { pickDateTime { ms -> dueAt = ms; dueLabel.text = tr(com.gomezmart.app.R.string.c_vence_2, dateFmt.format(Date(ms))) } }
        }
        val repeats = listOf("NONE" to "No se repite", "DAILY" to "Cada día", "WEEKLY" to "Cada semana")
        val repeatSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@TeamWorkActivity, android.R.layout.simple_spinner_dropdown_item, repeats.map { it.second }) }
        val urgent = CheckBox(this).apply { text = "Urgente" }
        listOf(title, notes, kindSpinner, assigneeLabel, chooseBtn, whenLabel, scheduleBtn, dueLabel, dueBtn, repeatSpinner, urgent).forEach { box.addView(it) }

        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_nueva_tarea))
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_crear)) { _, _ ->
                val kind = kinds[kindSpinner.selectedItemPosition].first
                val text = title.text.toString().trim().ifBlank { kinds[kindSpinner.selectedItemPosition].second }
                lifecycleScope.launch {
                    val r = TeamWork.createTask(
                        ownerUid, businessType, kind, text, notes.text.toString().trim(),
                        assigneeUid = assigneeUid, assigneeRole = assigneeRole,
                        scheduledFor = scheduledFor, dueAt = dueAt,
                        repeat = repeats[repeatSpinner.selectedItemPosition].first, urgent = urgent.isChecked,
                    )
                    Toast.makeText(this@TeamWorkActivity, if (r.ok) "Tarea creada" else r.message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    private fun pickDateTime(then: (Long) -> Unit) {
        val cal = Calendar.getInstance()
        DatePickerDialog(this, { _, y, m, d ->
            TimePickerDialog(this, { _, h, min ->
                cal.set(y, m, d, h, min, 0)
                then(cal.timeInMillis)
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun pickDate(then: (Long) -> Unit) {
        val cal = Calendar.getInstance()
        DatePickerDialog(this, { _, y, m, d ->
            cal.set(y, m, d, 9, 0, 0)
            then(cal.timeInMillis)
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    // ------------------------------------------------------------------ actividad

    private fun renderActivity(list: List<TeamActivityEntry>) {
        content.removeAllViews()
        if (list.isEmpty()) { emptyText(tr(com.gomezmart.app.R.string.c_todavia_no_hay_actividad_del_equipo)); return }
        list.forEach { e ->
            val c = card()
            c.addView(line(e.text, 14f, color = "#0F172A"))
            c.addView(line(dateFmt.format(Date(e.at)), 11f, color = "#64748B"))
            content.addView(c, marginParams(0, 0, 0, 6))
        }
    }

    // ------------------------------------------------------------------ pagos al personal

    private var payrolls: Map<String, TeamPayroll> = emptyMap()
    private var payments: List<TeamPayment> = emptyList()

    private fun listenPayments() {
        val manager = TeamWork.canManagePayroll(this)
        if (manager) {
            registrations += owner().collection("team_payroll").addSnapshotListener { snap, err ->
                if (isFinishing || err != null || snap == null) return@addSnapshotListener
                payrolls = snap.documents.map { TeamWork.parsePayroll(it) }.associateBy { it.memberUid }
                renderPayments(manager)
                payrollsLoaded = true
                runPendingPayAction()
            }
            registrations += owner().collection("team_payments").orderBy("paidAt", Query.Direction.DESCENDING).limit(150)
                .addSnapshotListener { snap, err ->
                    if (isFinishing) return@addSnapshotListener
                    if (err != null || snap == null) { showError(); return@addSnapshotListener }
                    payments = snap.documents.map { TeamWork.parsePayment(it) }
                    renderPayments(manager)
                }
        } else {
            registrations += owner().collection("team_payroll").document(myUid).addSnapshotListener { snap, _ ->
                if (isFinishing) return@addSnapshotListener
                payrolls = if (snap != null && snap.exists()) mapOf(myUid to TeamWork.parsePayroll(snap)) else emptyMap()
                renderPayments(manager)
            }
            registrations += owner().collection("team_payments").whereEqualTo("memberUid", myUid)
                .addSnapshotListener { snap, err ->
                    if (isFinishing) return@addSnapshotListener
                    if (err != null || snap == null) { showError(); return@addSnapshotListener }
                    payments = snap.documents.map { TeamWork.parsePayment(it) }.sortedByDescending { it.paidAt }
                    renderPayments(manager)
                }
        }
    }

    private fun money(v: Double) = CurrencyManager.format(v, this)

    private fun renderPayments(manager: Boolean) {
        content.removeAllViews()
        if (manager) {
            content.addView(line("Sueldos programados", 15f, bold = true, color = "#0F172A"))
            val persons = people.ifEmpty { payrolls.values.map { TeamWorkPerson(it.memberUid, it.memberName, "") } }
            if (persons.isEmpty()) emptyText(tr(com.gomezmart.app.R.string.c_aun_no_hay_personas_en_el))
            persons.forEach { p ->
                val c = card()
                val pr = payrolls[p.uid]
                c.addView(line(p.name, 14f, bold = true, color = "#0F172A"))
                c.addView(line(if (pr != null && pr.active) {
                    "${pr.concept}: ${money(pr.amount)} · ${TeamWork.frequencyLabel(pr.frequency)} · próximo ${dayFmt.format(Date(pr.nextPayDate))}"
                } else "Sin sueldo programado"))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
                row.addView(Button(this).apply { text = "Programar"; isAllCaps = false; setOnClickListener { payrollDialog(p, pr) } })
                row.addView(Button(this).apply { text = "Registrar pago"; isAllCaps = false; setOnClickListener { registerPaymentDialog(p, pr) } })
                c.addView(row)
                content.addView(c, marginParams(0, 4, 0, 6))
            }
        } else {
            val pr = payrolls[myUid]
            content.addView(line(if (pr != null && pr.active) {
                tr(com.gomezmart.app.R.string.c_tu_proximo_pago, pr.concept.lowercase(), money(pr.amount), TeamWork.frequencyLabel(pr.frequency), dayFmt.format(Date(pr.nextPayDate)))
            } else tr(com.gomezmart.app.R.string.c_el_dueno_aun_no_programo_tu), 14f, color = "#0F172A"))
        }
        content.addView(line("Pagos registrados", 15f, bold = true, color = "#0F172A").apply { setPadding(0, 12.px(), 0, 4.px()) })
        if (payments.isEmpty()) emptyText(tr(com.gomezmart.app.R.string.c_todavia_no_hay_pagos_registrados))
        payments.forEach { p ->
            val c = card()
            val void = p.status == "VOID"
            c.addView(line("${if (manager) "${p.memberName} · " else ""}${money(p.amount)}${if (void) " (ANULADO)" else ""}", 14f, bold = true, color = if (void) "#94A3B8" else "#0F172A"))
            val parts = listOf(p.concept, p.periodLabel, p.method, dayFmt.format(Date(p.paidAt)), "registró ${p.registeredByName}").filter { it.isNotBlank() }
            c.addView(line(parts.joinToString(" · "), 12f, color = "#64748B"))
            if (p.note.isNotBlank()) c.addView(line(p.note, 12f))
            if (TeamWork.isOwner(this) && !void) {
                c.setOnLongClickListener {
                    askNoteThen(tr(com.gomezmart.app.R.string.c_motivo_para_anular_este_pago)) { reason ->
                        lifecycleScope.launch {
                            val r = TeamWork.voidPayment(ownerUid, p.id, reason)
                            Toast.makeText(this@TeamWorkActivity, if (r.ok) "Pago anulado" else r.message, Toast.LENGTH_LONG).show()
                        }
                    }
                    true
                }
            }
            content.addView(c, marginParams(0, 0, 0, 6))
        }
        if (TeamWork.isOwner(this) && payments.any { it.status != "VOID" }) {
            content.addView(line(tr(com.gomezmart.app.R.string.c_manten_presionado_un_pago_para_anularlo), 11f, color = "#94A3B8"))
        }
    }

    private fun pickPersonThen(then: (TeamWorkPerson) -> Unit) {
        if (people.isEmpty()) {
            Toast.makeText(this, tr(com.gomezmart.app.R.string.c_aun_no_hay_personas_en_el), Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_a_quien_le_pagas))
            .setItems(people.map { it.name }.toTypedArray()) { _, i -> then(people[i]) }
            .show()
    }

    private fun numberInput(hint: String, value: Double?) = EditText(this).apply {
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        if (value != null && value > 0) setText(String.format(Locale.US, "%.2f", value))
    }

    private fun payrollDialog(p: TeamWorkPerson, current: TeamPayroll?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.px(), 8.px(), 20.px(), 0) }
        val amount = numberInput("Monto", current?.amount)
        val concept = EditText(this).apply { hint = "Concepto"; setText(current?.concept ?: "Sueldo") }
        val freqs = listOf("MONTHLY", "BIWEEKLY", "WEEKLY")
        val freqSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@TeamWorkActivity, android.R.layout.simple_spinner_dropdown_item, freqs.map { TeamWork.frequencyLabel(it) })
            setSelection(freqs.indexOf(current?.frequency ?: "MONTHLY").coerceAtLeast(0))
        }
        var next = current?.nextPayDate ?: 0L
        val nextLabel = TextView(this).apply { text = if (next > 0) tr(com.gomezmart.app.R.string.c_proximo_pago, dayFmt.format(Date(next))) else tr(com.gomezmart.app.R.string.c_elige_la_fecha_del_proximo_pago) }
        val nextBtn = Button(this).apply {
            text = tr(com.gomezmart.app.R.string.c_fecha_del_proximo_pago); isAllCaps = false
            setOnClickListener { pickDate { ms -> next = ms; nextLabel.text = tr(com.gomezmart.app.R.string.c_proximo_pago, dayFmt.format(Date(ms))) } }
        }
        val active = CheckBox(this).apply { text = tr(com.gomezmart.app.R.string.c_activo_avisar_el_dia_de_pago); isChecked = current?.active ?: true }
        listOf(amount, concept, freqSpinner, nextLabel, nextBtn, active).forEach { box.addView(it) }
        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_pago_programado_de, p.name))
            .setView(box)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_guardar)) { _, _ ->
                val v = amount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
                lifecycleScope.launch {
                    val r = TeamWork.setPayroll(ownerUid, businessType, p.uid, v, freqs[freqSpinner.selectedItemPosition], next, concept.text.toString().trim(), active.isChecked)
                    Toast.makeText(this@TeamWorkActivity, if (r.ok) "Guardado" else r.message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    private fun registerPaymentDialog(p: TeamWorkPerson, profile: TeamPayroll?) {
        val pr = profile ?: payrolls[p.uid]
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20.px(), 8.px(), 20.px(), 0) }
        val amount = numberInput("Monto pagado", pr?.amount)
        val concept = EditText(this).apply { hint = "Concepto"; setText(pr?.concept ?: "Sueldo") }
        val period = EditText(this).apply { hint = "Periodo (ej. Diciembre, 1ra quincena)" }
        val methods = listOf("EFECTIVO", "TRANSFERENCIA", "YAPE", "PLIN", "OTRO")
        val methodSpinner = Spinner(this).apply { adapter = ArrayAdapter(this@TeamWorkActivity, android.R.layout.simple_spinner_dropdown_item, methods) }
        val note = EditText(this).apply { hint = "Nota (opcional)" }
        val canExpense = TeamAccess.can(this, TeamPermissions.EXPENSES)
        val asExpense = CheckBox(this).apply { text = tr(com.gomezmart.app.R.string.c_anotar_tambien_en_gastos_sueldos); isChecked = canExpense; visibility = if (canExpense) View.VISIBLE else View.GONE }
        listOf(amount, concept, period, methodSpinner, note, asExpense).forEach { box.addView(it) }
        AlertDialog.Builder(this)
            .setTitle(tr(com.gomezmart.app.R.string.c_pago_a, p.name))
            .setView(box)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_registrar)) { _, _ ->
                val v = amount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
                val conceptText = concept.text.toString().trim().ifBlank { "Sueldo" }
                lifecycleScope.launch {
                    val r = TeamWork.registerPayment(
                        ownerUid, businessType, p.uid, v, methods[methodSpinner.selectedItemPosition],
                        conceptText, period.text.toString().trim(), note.text.toString().trim()
                    )
                    if (r.ok && asExpense.isChecked && r.data?.optBoolean("duplicate") != true) {
                        recordAsExpense(p.name, conceptText, v)
                    }
                    Toast.makeText(this@TeamWorkActivity, if (r.ok) "Pago registrado" else r.message, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    /** El pago también queda en Gastos del negocio (categoría Sueldos) para que caja y métricas cuadren. */
    private suspend fun recordAsExpense(name: String, concept: String, amount: Double) = withContext(Dispatchers.IO) {
        runCatching {
            val expense = ExpenseEntity(
                concepto = "$concept · $name",
                monto = amount,
                categoria = "Sueldos",
                fecha = System.currentTimeMillis(),
                businessSystem = businessType,
                isPaid = true,
            )
            AppDatabase.getDatabase(this@TeamWorkActivity).expenseDao().insert(expense)
            SyncManager(this@TeamWorkActivity).syncExpenseToCloud(expense)
        }
    }
}
