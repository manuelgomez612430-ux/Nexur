package com.gomezmart.app.team

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Patterns
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ActivityTeamManageBinding
import com.gomezmart.app.databinding.BottomSheetTeamCodeCreatedBinding
import com.gomezmart.app.databinding.BottomSheetTeamInviteEmailBinding
import com.gomezmart.app.databinding.BottomSheetTeamRolePickerBinding
import com.gomezmart.app.databinding.ItemTeamMemberBinding
import com.gomezmart.app.databinding.ItemTeamRoleOptionBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Equipo del negocio (Hotel, Productos o Préstamos), solo para el dueño:
 * invitar con código/QR, ver códigos abiertos, cambiar rol o permisos, suspender y quitar.
 * Todo cambio pasa por las Cloud Functions de equipo; aquí solo se lee.
 *
 * Extra: [EXTRA_BUSINESS_TYPE] = HOTEL | PRODUCTS | LOANS.
 */
class TeamManageActivity : BaseActivity() {

    companion object {
        const val EXTRA_BUSINESS_TYPE = "BUSINESS_TYPE"

        fun intent(context: Context, businessType: String): Intent =
            Intent(context, TeamManageActivity::class.java).putExtra(EXTRA_BUSINESS_TYPE, businessType)
    }

    private lateinit var binding: ActivityTeamManageBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private val registrations = mutableListOf<ListenerRegistration>()
    private val adapter = MemberAdapter { showMemberOptions(it) }

    private lateinit var businessType: String
    private var catalog: TeamCatalog? = null
    private var currentMembers: List<TeamMember> = emptyList()
    private var openInvites: List<TeamInvite> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        businessType = intent.getStringExtra(EXTRA_BUSINESS_TYPE)?.uppercase()
            ?.takeIf { it in setOf("HOTEL", "PRODUCTS", "LOANS") }
            ?: getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("business_type", "HOTEL").orEmpty().uppercase()

        // Solo el dueño gestiona el equipo: un colaborador nunca entra aquí.
        if (TeamAccess.isCollaboratorMode(this)) {
            Toast.makeText(this, tr(R.string.c_solo_el_dueno_del_negocio_puede), Toast.LENGTH_LONG).show()
            finish()
            return
        }

        binding = ActivityTeamManageBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.appBarTeam, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.scrollTeam, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(binding.fabAddCollaborator, applyTop = false, applyBottom = true)

        binding.btnBackTeam.setOnClickListener { finish() }
        binding.tvBusinessSystemBadge.text = TeamPermissions.businessLabel(businessType)
        binding.tvRolesSummaryHint.text = when (businessType) {
            "HOTEL" -> tr(R.string.c_recepcion_limpieza_mantenimiento_o_admin)
            "PRODUCTS" -> tr(R.string.c_ventas_almacen_finanzas_o_administracion)
            "LOANS" -> tr(R.string.c_cobranza_asesor_finanzas_o_administracio)
            else -> tr(R.string.c_define_que_secciones_puede_ver_y)
        }

        binding.rvCollaborators.layoutManager = LinearLayoutManager(this)
        binding.rvCollaborators.adapter = adapter

        binding.fabAddCollaborator.setOnClickListener { showInviteDialog() }
        binding.btnEmptyAddCollaborator.setOnClickListener { showInviteDialog() }
        binding.cardOpenInvites.setOnClickListener { showOpenInvites() }
        binding.cardTeamWork.setOnClickListener {
            startActivity(TeamWorkActivity.intent(this, TeamWorkActivity.TAB_TEAM, businessType))
        }
        binding.cardStatInvites.setOnClickListener {
            if (openInvites.isNotEmpty()) showOpenInvites() else showInviteDialog()
        }

        lifecycleScope.launch { catalog = TeamRepository.catalog().value }
    }

    override fun onStart() {
        super.onStart()
        if (!::binding.isInitialized) return
        val uid = auth.currentUser?.uid
        if (uid == null || isGuestUser()) {
            currentMembers = emptyList()
            openInvites = emptyList()
            updateSummaryAndVisibility()
            return
        }
        registrations += db.collection("users").document(uid).collection("team")
            .addSnapshotListener { snap, err ->
                if (isFinishing) return@addSnapshotListener
                if (err != null || snap == null) {
                    currentMembers = emptyList()
                    adapter.submit(emptyList())
                    updateSummaryAndVisibility()
                    return@addSnapshotListener
                }
                currentMembers = snap.documents.map { TeamRepository.parseMember(it) }
                    .filter { businessType in it.businessTypes }
                    .sortedWith(compareBy<TeamMember>({ !it.isActive }, { it.name.lowercase() }))
                adapter.submit(currentMembers)
                updateSummaryAndVisibility()
            }
        registrations += db.collection("team_invites")
            .whereEqualTo("ownerUid", uid)
            .whereEqualTo("status", "OPEN")
            .addSnapshotListener { snap, err ->
                if (err != null || snap == null || isFinishing) return@addSnapshotListener
                val now = System.currentTimeMillis()
                openInvites = snap.documents.map { TeamRepository.parseInvite(it) }
                    .filter { it.businessType == businessType && it.expiresAt > now }
                    .sortedBy { it.expiresAt }
                updateSummaryAndVisibility()
            }
    }

    override fun onStop() {
        super.onStop()
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    private fun updateSummaryAndVisibility() {
        val hasMembers = currentMembers.isNotEmpty()
        val hasInvites = openInvites.isNotEmpty()
        val activeCount = currentMembers.count { it.isActive }

        binding.layoutTeamStats.visibility = if (hasMembers || hasInvites) View.VISIBLE else View.GONE
        binding.tvStatActiveCount.text = activeCount.toString()
        binding.tvStatInvitesCount.text = openInvites.size.toString()

        binding.cardOpenInvites.visibility = if (hasInvites) View.VISIBLE else View.GONE
        if (hasInvites) {
            binding.tvOpenInvitesTitle.text =
                if (openInvites.size == 1) tr(R.string.c_1_codigo_de_invitacion_activo)
                else tr(R.string.c_codigos_de_invitacion_activos_2, openInvites.size)
            val nextExpire = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
                .format(Date(openInvites.first().expiresAt))
            binding.tvOpenInvitesSub.text = tr(R.string.c_proximo_vencimiento_toca_para_revisar_o, nextExpire)
        }

        binding.cardTeamWork.visibility = if (hasMembers) View.VISIBLE else View.GONE
        binding.layoutMembersHeader.visibility = if (hasMembers) View.VISIBLE else View.GONE
        binding.rvCollaborators.visibility = if (hasMembers) View.VISIBLE else View.GONE
        binding.layoutEmptyTeam.visibility = if (hasMembers) View.GONE else View.VISIBLE
        // Evita duplicar el botón de invitar cuando el hero vacío ya muestra el CTA principal
        binding.fabAddCollaborator.visibility = if (hasMembers) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ helper bottom sheets

    private fun createStyledBottomSheet(contentView: View, bottomInsetTarget: View? = null): BottomSheetDialog {
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(contentView)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            if (sheet != null) {
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        val target = bottomInsetTarget ?: contentView
        val baseBottom = target.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(target) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + navBottom)
            insets
        }
        return dialog
    }

    // ------------------------------------------------------------------ invitar

    private fun withCatalog(block: (TeamCatalog) -> Unit) {
        catalog?.let { block(it); return }
        lifecycleScope.launch {
            val out = TeamRepository.catalog()
            val c = out.value
            if (c == null) {
                toast(out.message.ifBlank { tr(R.string.c_sin_conexion_intentalo_de_nuevo) })
            } else {
                catalog = c
                block(c)
            }
        }
    }

    private fun showInviteDialog(preselectedRoleKey: String? = null) {
        if (requireLoginForGuest(tr(R.string.c_invitar_colaboradores_a_tu_equipo))) return
        withCatalog { cat ->
            val roles = cat.rolesFor(businessType)
            if (roles.isEmpty()) return@withCatalog
            val initialKey = preselectedRoleKey ?: cat.defaultRole[businessType]
            showRolePickerSheet(
                cat = cat,
                roles = roles,
                stepLabel = "PASO 1 DE 2 · ${TeamPermissions.businessLabel(businessType).uppercase(Locale.ROOT)}",
                title = tr(R.string.c_que_hara_esta_persona),
                initialRoleKey = initialKey,
                confirmLabelFor = { r -> tr(R.string.c_continuar_con, r.label) },
                onConfirm = { chosen -> askEmailAndCreate(chosen) }
            )
        }
    }

    private fun showRolePickerSheet(
        cat: TeamCatalog,
        roles: List<TeamCatalogRole>,
        stepLabel: String,
        title: String,
        initialRoleKey: String?,
        confirmLabelFor: (TeamCatalogRole) -> String,
        onConfirm: (TeamCatalogRole) -> Unit
    ) {
        val sheetBinding = BottomSheetTeamRolePickerBinding.inflate(layoutInflater)
        sheetBinding.tvRoleSheetStep.text = stepLabel
        sheetBinding.tvRoleSheetTitle.text = title

        val dialog = createStyledBottomSheet(sheetBinding.root, sheetBinding.footerRoleSheet)
        sheetBinding.btnCloseRoleSheet.setOnClickListener { dialog.dismiss() }

        // Limitar altura máxima del scroll para que el header y botón queden siempre visibles
        val maxScrollPx = (resources.displayMetrics.heightPixels * 0.56f).toInt()
        sheetBinding.scrollRoleCards.viewTreeObserver.addOnGlobalLayoutListener {
            if (sheetBinding.scrollRoleCards.height > maxScrollPx) {
                sheetBinding.scrollRoleCards.layoutParams = sheetBinding.scrollRoleCards.layoutParams.apply {
                    height = maxScrollPx
                }
            }
        }

        val permLabels = cat.permissions.associate { it.key to it.label }
        var selectedIndex = roles.indexOfFirst { it.key == initialRoleKey }.coerceAtLeast(0)
        val roleViews = mutableListOf<ItemTeamRoleOptionBinding>()
        val dp = resources.displayMetrics.density

        fun updateSelectionUI() {
            roleViews.forEachIndexed { idx, item ->
                val isSelected = idx == selectedIndex
                item.cardRoleOption.setCardBackgroundColor(
                    ContextCompat.getColor(this, if (isSelected) R.color.purple_50 else R.color.white)
                )
                item.cardRoleOption.strokeColor = ContextCompat.getColor(
                    this,
                    if (isSelected) R.color.purple_600 else R.color.slate_200
                )
                item.cardRoleOption.strokeWidth = ((if (isSelected) 2f else 1f) * dp).toInt()

                item.badgePermCount.setCardBackgroundColor(
                    ContextCompat.getColor(this, if (isSelected) R.color.purple_100 else R.color.slate_100)
                )
                item.tvRolePermCount.setTextColor(
                    ContextCompat.getColor(this, if (isSelected) R.color.purple_700 else R.color.slate_600)
                )
                item.circleUnselected.visibility = if (isSelected) View.GONE else View.VISIBLE
                item.ivRoleChecked.visibility = if (isSelected) View.VISIBLE else View.GONE
            }
            sheetBinding.btnConfirmRole.text = confirmLabelFor(roles[selectedIndex])
        }

        roles.forEachIndexed { index, role ->
            val itemBinding = ItemTeamRoleOptionBinding.inflate(layoutInflater, sheetBinding.containerRoleCards, false)
            itemBinding.tvRoleTitle.text = role.label
            val count = role.permissions.size
            itemBinding.tvRolePermCount.text = if (count == 1) "1 permiso" else "$count permisos"

            role.permissions.mapNotNull { permLabels[it] }.forEach { label ->
                val pillBg = GradientDrawable().apply {
                    cornerRadius = 8 * dp
                    setColor(ContextCompat.getColor(this@TeamManageActivity, R.color.white))
                    setStroke((1 * dp).toInt(), ContextCompat.getColor(this@TeamManageActivity, R.color.slate_200))
                }
                val pill = TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_700))
                    background = pillBg
                    setPadding((9 * dp).toInt(), (4 * dp).toInt(), (9 * dp).toInt(), (4 * dp).toInt())
                }
                itemBinding.chipGroupRolePerms.addView(pill)
            }

            itemBinding.cardRoleOption.setOnClickListener {
                selectedIndex = index
                updateSelectionUI()
            }
            roleViews += itemBinding
            sheetBinding.containerRoleCards.addView(itemBinding.root)
        }

        updateSelectionUI()

        sheetBinding.btnConfirmRole.setOnClickListener {
            val chosen = roles[selectedIndex]
            dialog.dismiss()
            onConfirm(chosen)
        }
        dialog.show()
    }

    private fun askEmailAndCreate(role: TeamCatalogRole) {
        val sheetBinding = BottomSheetTeamInviteEmailBinding.inflate(layoutInflater)
        val permText = if (role.permissions.size == 1) "1 permiso" else "${role.permissions.size} permisos"
        sheetBinding.tvInviteEmailStep.text = tr(R.string.c_paso_2_de_2, TeamPermissions.businessLabel(businessType).uppercase(Locale.ROOT))
        sheetBinding.tvSelectedRoleSummary.text = tr(R.string.c_rol_2, role.label, permText)

        val dialog = createStyledBottomSheet(sheetBinding.root, sheetBinding.contentInviteEmail)

        val goBackToRoles = {
            dialog.dismiss()
            showInviteDialog(preselectedRoleKey = role.key)
        }
        sheetBinding.btnBackInviteEmail.setOnClickListener { goBackToRoles() }
        sheetBinding.tvChangeSelectedRole.setOnClickListener { goBackToRoles() }
        sheetBinding.btnCloseInviteEmail.setOnClickListener { dialog.dismiss() }

        sheetBinding.btnGenerateInviteCode.setOnClickListener {
            val email = sheetBinding.etInviteEmail.text?.toString()?.trim().orEmpty()
            if (email.isNotEmpty() && !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                sheetBinding.tilInviteEmail.error = tr(R.string.c_ese_correo_no_es_valido)
                return@setOnClickListener
            }
            sheetBinding.tilInviteEmail.error = null
            sheetBinding.btnGenerateInviteCode.isEnabled = false
            sheetBinding.btnGenerateInviteCode.text = tr(R.string.c_generando_codigo)
            lifecycleScope.launch {
                val out = TeamRepository.createInvite(businessType, role.key, null, email.ifBlank { null })
                sheetBinding.btnGenerateInviteCode.isEnabled = true
                sheetBinding.btnGenerateInviteCode.text = tr(R.string.c_generar_codigo_y_qr)
                val created = out.value
                if (created == null) {
                    sheetBinding.tilInviteEmail.error = out.message.ifBlank { tr(R.string.c_no_se_pudo_crear_el_codigo) }
                } else {
                    dialog.dismiss()
                    showCreatedCode(created, role.label, email)
                }
            }
        }
        dialog.show()
    }

    private fun showCreatedCode(created: TeamRepository.CreatedInvite, roleLabel: String, email: String) {
        val sheetBinding = BottomSheetTeamCodeCreatedBinding.inflate(layoutInflater)
        val bizName = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("${businessType}_name", null)
            ?.takeIf { it.isNotBlank() } ?: "mi negocio"
        val expires = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(created.expiresAt))

        sheetBinding.tvCreatedCodeValue.text = created.code
        sheetBinding.tvCreatedCodeMeta.text = buildString {
            if (email.isNotBlank()) append(tr(R.string.c_solo_para, email))
            append("Un solo uso · vence $expires")
        }
        qrBitmap(TeamJoinFlow.QR_PREFIX + created.code.replace("-", ""))?.let {
            sheetBinding.ivCreatedQr.setImageBitmap(it)
        }

        val shareText = "Únete al equipo de $bizName en GoMezMart como $roleLabel.\n" +
            tr(R.string.c_abre_la_app_toca_unirme_a, created.code) +
            tr(R.string.c_el_codigo_vence_el_y_sirve, expires)

        val dialog = createStyledBottomSheet(sheetBinding.root, sheetBinding.contentCodeCreated)
        sheetBinding.btnCloseCodeCreated.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnCopyCreatedCode.setOnClickListener {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Código", created.code))
            toast(tr(R.string.c_codigo_copiado))
        }
        sheetBinding.btnShareCreatedCode.setOnClickListener {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText),
                    tr(R.string.c_compartir_codigo)
                )
            )
        }
        dialog.show()
    }

    private fun qrBitmap(content: String): Bitmap? = try {
        val size = 512
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
        Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bmp ->
            for (x in 0 until size) for (y in 0 until size) bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
    } catch (_: Exception) {
        null
    }

    private fun showOpenInvites() {
        if (openInvites.isEmpty()) return
        val dp = resources.displayMetrics.density
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_rounded)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (22 * dp).toInt())
        }
        root.addView(View(this).apply {
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_handle)
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
        })
        root.addView(TextView(this).apply {
            text = tr(R.string.c_codigos_de_invitacion_activos)
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_900))
        })
        root.addView(TextView(this).apply {
            text = tr(R.string.c_los_codigos_vencen_automaticamente_o_pue)
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_500))
            setPadding(0, (3 * dp).toInt(), 0, (14 * dp).toInt())
        })

        val dialog = createStyledBottomSheet(root)
        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        openInvites.forEach { inv ->
            val card = MaterialCardView(this).apply {
                radius = 16 * dp
                cardElevation = 0f
                setCardBackgroundColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_50))
                strokeColor = ContextCompat.getColor(this@TeamManageActivity, R.color.slate_200)
                strokeWidth = (1 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val who = if (inv.boundEmail.isNotBlank()) inv.boundEmail else "Cualquier persona"
            info.addView(TextView(this).apply {
                text = "${TeamPermissions.roleLabel(inv.businessType, inv.role)} · …${inv.codeHint}"
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_900))
            })
            info.addView(TextView(this).apply {
                text = tr(R.string.c_vence, who, fmt.format(Date(inv.expiresAt)))
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_500))
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
            val btnRevoke = MaterialButton(this).apply {
                text = tr(R.string.c_anular)
                textSize = 12f
                elevation = 0f
                stateListAnimator = null
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.red_600))
                backgroundTintList = android.content.res.ColorStateList.valueOf(
                    ContextCompat.getColor(this@TeamManageActivity, R.color.red_50)
                )
                cornerRadius = (12 * dp).toInt()
                minWidth = 0
                minimumWidth = 0
                insetTop = 0
                insetBottom = 0
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                setOnClickListener {
                    AlertDialog.Builder(this@TeamManageActivity)
                        .setTitle(tr(R.string.c_anular_este_codigo))
                        .setMessage(tr(R.string.c_nadie_podra_usarlo_para_unirse_a))
                        .setPositiveButton(tr(R.string.c_anular)) { _, _ ->
                            lifecycleScope.launch {
                                val out = TeamRepository.revokeInvite(inv.id)
                                toast(if (out.ok) tr(R.string.c_codigo_anulado) else out.message)
                                if (out.ok) dialog.dismiss()
                            }
                        }
                        .setNegativeButton(tr(R.string.c_cancelar), null)
                        .show()
                }
            }
            row.addView(info)
            row.addView(btnRevoke)
            card.addView(row)
            listContainer.addView(card)
        }
        val scroll = NestedScrollView(this).apply { addView(listContainer) }
        root.addView(scroll)
        dialog.show()
    }

    // ------------------------------------------------------------------ miembros

    private fun showMemberOptions(member: TeamMember) {
        val role = member.roles[businessType].orEmpty()
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_rounded)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt())
        }
        root.addView(View(this).apply {
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_handle)
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * dp).toInt()
            }
        })
        root.addView(TextView(this).apply {
            text = member.name
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_900))
        })
        root.addView(TextView(this).apply {
            text = "${TeamPermissions.roleLabel(businessType, role)} · ${if (member.isActive) member.email.ifBlank { "Activo" } else "Suspendido"}"
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_500))
            setPadding(0, (2 * dp).toInt(), 0, (14 * dp).toInt())
        })

        val dialog = createStyledBottomSheet(root)

        fun addActionCard(title: String, subtitle: String, danger: Boolean = false, onClick: () -> Unit) {
            val card = MaterialCardView(this).apply {
                radius = 14 * dp
                cardElevation = 0f
                isClickable = true
                isFocusable = true
                setCardBackgroundColor(ContextCompat.getColor(this@TeamManageActivity, if (danger) R.color.red_50 else R.color.slate_50))
                strokeColor = ContextCompat.getColor(this@TeamManageActivity, if (danger) R.color.red_200 else R.color.slate_200)
                strokeWidth = (1 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            }
            col.addView(TextView(this).apply {
                text = title
                textSize = 14.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, if (danger) R.color.red_600 else R.color.slate_900))
            })
            col.addView(TextView(this).apply {
                text = subtitle
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, if (danger) R.color.red_700 else R.color.slate_500))
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
            card.addView(col)
            root.addView(card)
        }

        if (member.isActive) {
            addActionCard("Programar pago", tr(R.string.c_sueldo_frecuencia_y_aviso_el_dia)) {
                startActivity(TeamWorkActivity.payIntent(this, businessType, member.uid, member.name, role, TeamWorkActivity.PAY_SCHEDULE))
            }
            addActionCard("Registrar pago", tr(R.string.c_anota_un_pago_hecho_queda_en)) {
                startActivity(TeamWorkActivity.payIntent(this, businessType, member.uid, member.name, role, TeamWorkActivity.PAY_REGISTER))
            }
        }
        addActionCard("Cambiar rol", tr(R.string.c_aplica_los_permisos_predefinidos_de_otro)) { changeRole(member) }
        addActionCard("Ajustar permisos", tr(R.string.c_activa_o_desactiva_cada_seccion_de)) { editPermissions(member) }
        if (member.isActive) {
            addActionCard("Suspender temporalmente", tr(R.string.c_pausa_su_acceso_al_instante_sin)) { confirmSuspend(member) }
        } else {
            addActionCard("Reactivar acceso", tr(R.string.c_devuelve_el_acceso_con_su_rol)) {
                run(member, "Reactivado") { TeamRepository.updateMember(member.uid, status = "ACTIVE") }
            }
        }
        addActionCard(tr(R.string.c_quitar_del_equipo), tr(R.string.c_retira_el_acceso_de_forma_definitiva), danger = true) { confirmRemove(member) }
        dialog.show()
    }

    private fun changeRole(member: TeamMember) = withCatalog { cat ->
        val roles = cat.rolesFor(businessType)
        if (roles.isEmpty()) return@withCatalog
        showRolePickerSheet(
            cat = cat,
            roles = roles,
            stepLabel = "CAMBIAR ROL · ${TeamPermissions.businessLabel(businessType).uppercase(Locale.ROOT)}",
            title = tr(R.string.c_rol_de, member.name),
            initialRoleKey = member.roles[businessType],
            confirmLabelFor = { r -> "Aplicar rol ${r.label}" },
            onConfirm = { chosen ->
                run(member, "Rol cambiado a ${chosen.label}") {
                    TeamRepository.updateMember(member.uid, businessType = businessType, role = chosen.key)
                }
            }
        )
    }

    private fun editPermissions(member: TeamMember) = withCatalog { cat ->
        // Se editan los permisos de este negocio; los de sus otros negocios con este dueño se conservan.
        val perms = cat.permissionsFor(businessType)
        val checked = perms.map { it.key in member.permissions }.toBooleanArray()
        val dp = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_rounded)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt())
        }
        root.addView(View(this).apply {
            background = ContextCompat.getDrawable(this@TeamManageActivity, R.drawable.bg_bottom_sheet_handle)
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (4 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * dp).toInt()
            }
        })
        root.addView(TextView(this).apply {
            text = tr(R.string.c_permisos_de, member.name)
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_900))
        })
        root.addView(TextView(this).apply {
            text = tr(R.string.c_activa_solo_las_acciones_que_puede, TeamPermissions.businessLabel(businessType))
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_500))
            setPadding(0, (3 * dp).toInt(), 0, (12 * dp).toInt())
        })

        val switchesList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        perms.forEachIndexed { idx, perm ->
            val sw = MaterialSwitch(this).apply {
                text = perm.label
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@TeamManageActivity, R.color.slate_800))
                isChecked = checked[idx]
                setPadding((4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                setOnCheckedChangeListener { _, isChecked -> checked[idx] = isChecked }
            }
            switchesList.addView(sw)
        }

        val maxScrollPx = (resources.displayMetrics.heightPixels * 0.48f).toInt()
        val scroll = NestedScrollView(this).apply {
            addView(switchesList)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            viewTreeObserver.addOnGlobalLayoutListener {
                if (height > maxScrollPx) {
                    layoutParams = layoutParams.apply { height = maxScrollPx }
                }
            }
        }
        root.addView(scroll)

        val dialog = createStyledBottomSheet(root)
        val btnSave = MaterialButton(this).apply {
            text = tr(R.string.c_guardar_permisos)
            textSize = 14.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundColor(ContextCompat.getColor(this@TeamManageActivity, R.color.purple_600))
            cornerRadius = (16 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (52 * dp).toInt()
            ).apply { topMargin = (14 * dp).toInt() }
            setOnClickListener {
                dialog.dismiss()
                val keysHere = perms.map { it.key }.toSet()
                val result = member.permissions.filter { it !in keysHere }.associateWith { true }.toMutableMap()
                perms.forEachIndexed { i, p -> if (checked[i]) result[p.key] = true }
                run(member, "Permisos guardados") { TeamRepository.updateMember(member.uid, permissions = result) }
            }
        }
        root.addView(btnSave)
        dialog.show()
    }

    private fun confirmSuspend(member: TeamMember) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_suspender_a, member.name))
            .setMessage(tr(R.string.c_pierde_el_acceso_al_instante_pero))
            .setPositiveButton(tr(R.string.c_suspender)) { _, _ ->
                run(member, "Suspendido") { TeamRepository.updateMember(member.uid, status = "SUSPENDED") }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun confirmRemove(member: TeamMember) {
        val onlyHere = member.businessTypes.size > 1
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_quitar_a, member.name))
            .setMessage(
                if (onlyHere) tr(R.string.c_deja_de_tener_acceso_a_tu, TeamPermissions.businessLabel(businessType))
                else tr(R.string.c_deja_de_tener_acceso_al_instante)
            )
            .setPositiveButton(tr(R.string.c_quitar_2)) { _, _ ->
                run(member, tr(R.string.c_quitado_del_equipo)) {
                    TeamRepository.removeMember(member.uid, if (onlyHere) businessType else null)
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun run(member: TeamMember, okMessage: String, action: suspend () -> TeamRepository.Outcome<Boolean>) {
        lifecycleScope.launch {
            val out = action()
            toast(if (out.ok) okMessage else out.message.ifBlank { tr(R.string.c_no_se_pudo_guardar_intentalo_de) })
        }
    }

    private fun toast(msg: String) {
        if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ lista

    private inner class MemberAdapter(private val onClick: (TeamMember) -> Unit) : RecyclerView.Adapter<MemberAdapter.Holder>() {
        private var items: List<TeamMember> = emptyList()

        inner class Holder(val b: ItemTeamMemberBinding) : RecyclerView.ViewHolder(b.root)

        fun submit(list: List<TeamMember>) {
            items = list
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTeamMemberBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val m = items[position]
            val ctx = holder.itemView.context
            with(holder.b) {
                tvMemberName.text = m.name
                tvMemberEmail.text = m.email.ifBlank { if (m.isActive) "Miembro activo" else "Acceso pausado" }
                tvMemberInitial.text = m.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                tvMemberRole.text = TeamPermissions.roleLabel(businessType, m.roles[businessType].orEmpty())

                if (m.isActive) {
                    cardAvatarBg.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.purple_50))
                    cardAvatarBg.strokeColor = ContextCompat.getColor(ctx, R.color.purple_100)
                    tvMemberInitial.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
                    dotMemberStatus.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.emerald_500))

                    badgeMemberRole.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.purple_50))
                    badgeMemberRole.strokeColor = ContextCompat.getColor(ctx, R.color.purple_100)
                    tvMemberRole.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))

                    val permsCount = m.permissions.size
                    badgeMemberMeta.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.slate_100))
                    tvMemberMeta.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
                    tvMemberMeta.text = if (permsCount == 1) "1 permiso" else "$permsCount permisos"
                    root.alpha = 1f
                } else {
                    cardAvatarBg.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.slate_100))
                    cardAvatarBg.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                    tvMemberInitial.setTextColor(ContextCompat.getColor(ctx, R.color.slate_500))
                    dotMemberStatus.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.slate_400))

                    badgeMemberRole.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.slate_100))
                    badgeMemberRole.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                    tvMemberRole.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))

                    badgeMemberMeta.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.red_50))
                    tvMemberMeta.setTextColor(ContextCompat.getColor(ctx, R.color.red_600))
                    tvMemberMeta.text = tr(R.string.c_suspendido)
                    root.alpha = 0.78f
                }

                root.setOnClickListener { onClick(m) }
            }
        }
    }
}
