package com.gomezmart.app.team

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.databinding.ActivityHotelManageTeamBinding
import com.gomezmart.app.databinding.ItemCollaboratorBinding
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    private lateinit var binding: ActivityHotelManageTeamBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private val registrations = mutableListOf<ListenerRegistration>()
    private val adapter = MemberAdapter { showMemberOptions(it) }

    private lateinit var businessType: String
    private var catalog: TeamCatalog? = null
    private var openInvites: List<TeamInvite> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        businessType = intent.getStringExtra(EXTRA_BUSINESS_TYPE)?.uppercase()
            ?.takeIf { it in setOf("HOTEL", "PRODUCTS", "LOANS") }
            ?: getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("business_type", "HOTEL").orEmpty().uppercase()

        // Solo el dueño gestiona el equipo: un colaborador nunca entra aquí.
        if (TeamAccess.isCollaboratorMode(this)) {
            Toast.makeText(this, "Solo el dueño del negocio puede gestionar el equipo.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        binding = ActivityHotelManageTeamBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.appBarTeam, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.scrollTeam, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(binding.fabAddCollaborator, applyTop = false, applyBottom = true)

        binding.toolbarTeam.title = "Equipo · ${TeamPermissions.businessLabel(businessType)}"
        binding.toolbarTeam.setNavigationOnClickListener { finish() }
        binding.btnViewRequests.visibility = View.GONE
        binding.tvPendingRequestsTitle.text = "Códigos de invitación abiertos"
        binding.btnManageRequests.text = "Ver"
        binding.tvEmptyTeamDescription.text = "Crea un código de invitación y compártelo. Tu colaborador lo escribe en \"Unirme a un equipo\" y entra con los permisos que elijas."
        binding.layoutRolesInfo.visibility = View.GONE
        binding.fabAddCollaborator.text = "Invitar"
        binding.btnEmptyAddCollaborator.text = "Crear código de invitación"

        binding.rvCollaborators.layoutManager = LinearLayoutManager(this)
        binding.rvCollaborators.adapter = adapter
        binding.fabAddCollaborator.setOnClickListener { showInviteDialog() }
        binding.btnEmptyAddCollaborator.setOnClickListener { showInviteDialog() }
        binding.btnManageRequests.setOnClickListener { showOpenInvites() }

        lifecycleScope.launch { catalog = TeamRepository.catalog().value }
    }

    override fun onStart() {
        super.onStart()
        if (!::binding.isInitialized) return
        val uid = auth.currentUser?.uid
        if (uid == null || isGuestUser()) {
            binding.layoutEmptyTeam.visibility = View.VISIBLE
            return
        }
        registrations += db.collection("users").document(uid).collection("team")
            .addSnapshotListener { snap, err ->
                if (isFinishing) return@addSnapshotListener
                if (err != null || snap == null) {
                    // Sin conexión o sin permiso: se muestra la explicación en lugar de una pantalla vacía.
                    binding.layoutEmptyTeam.visibility = View.VISIBLE
                    return@addSnapshotListener
                }
                val members = snap.documents.map { TeamRepository.parseMember(it) }
                    .filter { businessType in it.businessTypes }
                    .sortedWith(compareBy<TeamMember>({ !it.isActive }, { it.name.lowercase() }))
                adapter.submit(members)
                binding.layoutEmptyTeam.visibility = if (members.isEmpty()) View.VISIBLE else View.GONE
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
                binding.cardPendingRequests.visibility = if (openInvites.isEmpty()) View.GONE else View.VISIBLE
                binding.tvPendingRequestsCount.text =
                    if (openInvites.size == 1) "1 código sin usar" else "${openInvites.size} códigos sin usar"
            }
    }

    override fun onStop() {
        super.onStop()
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    // ------------------------------------------------------------------ invitar

    private fun withCatalog(block: (TeamCatalog) -> Unit) {
        catalog?.let { block(it); return }
        lifecycleScope.launch {
            val out = TeamRepository.catalog()
            val c = out.value
            if (c == null) {
                toast(out.message.ifBlank { "Sin conexión. Inténtalo de nuevo." })
            } else {
                catalog = c
                block(c)
            }
        }
    }

    private fun showInviteDialog() {
        if (requireLoginForGuest("invitar colaboradores a tu equipo")) return
        withCatalog { cat ->
            val roles = cat.rolesFor(businessType)
            if (roles.isEmpty()) return@withCatalog
            var selected = roles.indexOfFirst { it.key == cat.defaultRole[businessType] }.coerceAtLeast(0)
            val labels = roles.map { r -> "${r.label}\n${describe(cat, r.permissions)}" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("¿Qué hará esta persona?")
                .setSingleChoiceItems(labels, selected) { _, which -> selected = which }
                .setPositiveButton("Siguiente") { _, _ -> askEmailAndCreate(roles[selected]) }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun describe(cat: TeamCatalog, keys: List<String>): String {
        val labels = cat.permissions.associate { it.key to it.label }
        return keys.mapNotNull { labels[it] }.joinToString(" · ")
    }

    private fun askEmailAndCreate(role: TeamCatalogRole) {
        val dp = resources.displayMetrics.density
        val input = TextInputEditText(this).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_CLASS_TEXT
            hint = "Correo (opcional)"
        }
        val til = TextInputLayout(this).apply { addView(input) }
        val box = LinearLayout(this).apply {
            val pad = (20 * dp).toInt()
            setPadding(pad, (8 * dp).toInt(), pad, 0)
            addView(til, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Código para ${role.label}")
            .setMessage("Si escribes su correo, solo esa cuenta (con el correo verificado) podrá usar el código. Si lo dejas vacío, lo usa quien lo reciba primero.")
            .setView(box)
            .setPositiveButton("Crear código", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            val btn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            btn.setOnClickListener {
                val email = input.text?.toString()?.trim().orEmpty()
                if (email.isNotEmpty() && !Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    til.error = "Ese correo no es válido."
                    return@setOnClickListener
                }
                btn.isEnabled = false
                lifecycleScope.launch {
                    val out = TeamRepository.createInvite(businessType, role.key, null, email.ifBlank { null })
                    btn.isEnabled = true
                    val created = out.value
                    if (created == null) {
                        til.error = out.message.ifBlank { "No se pudo crear el código." }
                    } else {
                        dialog.dismiss()
                        showCreatedCode(created, role.label, email)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showCreatedCode(created: TeamRepository.CreatedInvite, roleLabel: String, email: String) {
        val dp = resources.displayMetrics.density
        val bizName = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("${businessType}_name", null)
            ?.takeIf { it.isNotBlank() } ?: "mi negocio"
        val expires = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(created.expiresAt))
        val codeView = TextView(this).apply {
            text = created.code
            textSize = 30f
            letterSpacing = 0.12f
            setTextIsSelectable(true)
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.BLACK)
        }
        val qr = ImageView(this).apply {
            qrBitmap(TeamJoinFlow.QR_PREFIX + created.code.replace("-", ""))?.let { setImageBitmap(it) }
            adjustViewBounds = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * dp).toInt()
            setPadding(pad, (8 * dp).toInt(), pad, 0)
            addView(codeView)
            addView(qr, LinearLayout.LayoutParams((220 * dp).toInt(), (220 * dp).toInt()).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = (8 * dp).toInt()
            })
        }
        val shareText = "Únete al equipo de $bizName en GoMezMart como $roleLabel.\n" +
            "Abre la app, toca \"Unirme a un equipo con código\" y escribe: ${created.code}\n" +
            "El código vence el $expires y sirve una sola vez."
        AlertDialog.Builder(this)
            .setTitle("Código de invitación")
            .setMessage(
                (if (email.isNotBlank()) "Solo para $email. " else "") +
                    "Vence el $expires y sirve una sola vez. Compártelo solo con esa persona."
            )
            .setView(box)
            .setPositiveButton("Compartir") { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText), "Compartir código"))
            }
            .setNeutralButton("Copiar") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Código", created.code))
                toast("Código copiado")
            }
            .setNegativeButton("Cerrar", null)
            .show()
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
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val items = openInvites.map { inv ->
            val who = if (inv.boundEmail.isNotBlank()) inv.boundEmail else "cualquier persona"
            "${TeamPermissions.roleLabel(inv.businessType, inv.role)} · termina en …${inv.codeHint}\nPara $who · vence ${fmt.format(Date(inv.expiresAt))}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Toca un código para anularlo")
            .setItems(items) { _, which ->
                val inv = openInvites[which]
                AlertDialog.Builder(this)
                    .setTitle("¿Anular este código?")
                    .setMessage("Nadie podrá usarlo para unirse.")
                    .setPositiveButton("Anular") { _, _ ->
                        lifecycleScope.launch {
                            val out = TeamRepository.revokeInvite(inv.id)
                            toast(if (out.ok) "Código anulado" else out.message)
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ------------------------------------------------------------------ miembros

    private fun showMemberOptions(member: TeamMember) {
        val role = member.roles[businessType].orEmpty()
        val options = mutableListOf("Cambiar rol", "Ajustar permisos")
        options += if (member.isActive) "Suspender (sin quitarlo)" else "Reactivar"
        options += "Quitar del equipo"
        AlertDialog.Builder(this)
            .setTitle("${member.name} · ${TeamPermissions.roleLabel(businessType, role)}")
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Cambiar rol" -> changeRole(member)
                    "Ajustar permisos" -> editPermissions(member)
                    "Reactivar" -> run(member, "Reactivado") { TeamRepository.updateMember(member.uid, status = "ACTIVE") }
                    "Quitar del equipo" -> confirmRemove(member)
                    else -> confirmSuspend(member)
                }
            }
            .show()
    }

    private fun changeRole(member: TeamMember) = withCatalog { cat ->
        val roles = cat.rolesFor(businessType)
        val current = roles.indexOfFirst { it.key == member.roles[businessType] }
        AlertDialog.Builder(this)
            .setTitle("Rol de ${member.name}")
            .setSingleChoiceItems(roles.map { it.label }.toTypedArray(), current) { d, which ->
                d.dismiss()
                run(member, "Rol cambiado a ${roles[which].label}") {
                    TeamRepository.updateMember(member.uid, businessType = businessType, role = roles[which].key)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun editPermissions(member: TeamMember) = withCatalog { cat ->
        // Se editan los permisos de este negocio; los de sus otros negocios con este dueño se conservan.
        val perms = cat.permissionsFor(businessType)
        val checked = perms.map { it.key in member.permissions }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle("Permisos de ${member.name}")
            .setMultiChoiceItems(perms.map { it.label }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Guardar") { _, _ ->
                val keysHere = perms.map { it.key }.toSet()
                val result = member.permissions.filter { it !in keysHere }.associateWith { true }.toMutableMap()
                perms.forEachIndexed { i, p -> if (checked[i]) result[p.key] = true }
                run(member, "Permisos guardados") { TeamRepository.updateMember(member.uid, permissions = result) }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmSuspend(member: TeamMember) {
        AlertDialog.Builder(this)
            .setTitle("¿Suspender a ${member.name}?")
            .setMessage("Pierde el acceso al instante, pero conservas su rol y permisos para reactivarlo después.")
            .setPositiveButton("Suspender") { _, _ ->
                run(member, "Suspendido") { TeamRepository.updateMember(member.uid, status = "SUSPENDED") }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmRemove(member: TeamMember) {
        val onlyHere = member.businessTypes.size > 1
        AlertDialog.Builder(this)
            .setTitle("¿Quitar a ${member.name}?")
            .setMessage(
                if (onlyHere) "Deja de tener acceso a tu ${TeamPermissions.businessLabel(businessType)} al instante. Sigue en tus otros negocios."
                else "Deja de tener acceso al instante. Para volver necesitará un código nuevo."
            )
            .setPositiveButton("Quitar") { _, _ ->
                run(member, "Quitado del equipo") {
                    TeamRepository.removeMember(member.uid, if (onlyHere) businessType else null)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun run(member: TeamMember, okMessage: String, action: suspend () -> TeamRepository.Outcome<Boolean>) {
        lifecycleScope.launch {
            val out = action()
            toast(if (out.ok) okMessage else out.message.ifBlank { "No se pudo guardar. Inténtalo de nuevo." })
        }
    }

    private fun toast(msg: String) {
        if (!isFinishing) Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ lista

    private inner class MemberAdapter(private val onClick: (TeamMember) -> Unit) : RecyclerView.Adapter<MemberAdapter.Holder>() {
        private var items: List<TeamMember> = emptyList()

        inner class Holder(val b: ItemCollaboratorBinding) : RecyclerView.ViewHolder(b.root)

        fun submit(list: List<TeamMember>) {
            items = list
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemCollaboratorBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val m = items[position]
            with(holder.b) {
                tvCollabName.text = m.name
                tvCollabEmail.text = if (m.isActive) m.email.ifBlank { "Miembro activo" } else "Suspendido"
                tvCollabInitial.text = m.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                chipRole.text = TeamPermissions.roleLabel(businessType, m.roles[businessType].orEmpty())
                root.alpha = if (m.isActive) 1f else 0.55f
                root.setOnClickListener { onClick(m) }
            }
        }
    }
}
