package com.gomezmart.app

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.databinding.ActivityCollabAccountBinding
import com.gomezmart.app.team.TeamAccess
import com.gomezmart.app.team.TeamMembership
import com.gomezmart.app.team.TeamPermissions
import com.gomezmart.app.team.TeamRepository
import kotlinx.coroutines.launch
import com.gomezmart.app.util.tr

/**
 * "Mi cuenta de colaborador": qué puedo hacer en el negocio donde trabajo y la opción de salir
 * del equipo. Los permisos los decide el dueño; aquí solo se muestran.
 */
class CollabAccountActivity : BaseActivity() {

    private lateinit var binding: ActivityCollabAccountBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private var registration: ListenerRegistration? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCollabAccountBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        (binding.toolbarCollabAccount.parent as? android.view.View)?.let { applyWindowInsets(it, applyTop = true, applyBottom = false) }
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        binding.toolbarCollabAccount.setNavigationOnClickListener { finish() }

        loadCollabData()
    }

    override fun onDestroy() {
        registration?.remove()
        super.onDestroy()
    }

    private fun loadCollabData() {
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val ownerId = bizPrefs.getString("collaborator_owner_id", null) ?: return
        val uid = auth.currentUser?.uid ?: return
        val user = auth.currentUser
        val name = user?.displayName?.takeIf { it.isNotBlank() } ?: "Colaborador"
        binding.tvCollabName.text = name
        binding.tvCollabEmail.text = user?.email.orEmpty()
        binding.tvCollabInitial.text = name.first().uppercaseChar().toString()

        registration = db.collection("users").document(uid)
            .collection("memberships").document(ownerId)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                TeamAccess.applyMembership(this, snapshot)
                val currentType = bizPrefs.getString("business_type", null).orEmpty()
                val list = TeamRepository.parseMemberships(snapshot)
                val current = list.firstOrNull { it.businessType == currentType } ?: list.firstOrNull() ?: return@addSnapshotListener
                updateUI(current)
            }
    }

    private fun updateUI(m: TeamMembership) {
        binding.tvCollabRoles.text = "${m.roleLabel} · ${m.businessName}"
        binding.layoutPermissionsList.removeAllViews()

        lifecycleScope.launch {
            // Nombres de los permisos desde el catálogo del servidor (si no hay conexión, la clave).
            val catalog = TeamRepository.catalog().value
            val entries = catalog?.permissionsFor(m.businessType)?.map { it.key to it.label }
                ?: m.permissions.sorted().map { it to it }
            binding.layoutPermissionsList.removeAllViews()
            entries.forEach { (key, label) ->
                val has = key in m.permissions
                val tv = TextView(this@CollabAccountActivity).apply {
                    text = if (has) "✅ $label" else "❌ $label"
                    setTextColor(if (has) getColor(R.color.emerald_600) else getColor(R.color.slate_400))
                    textSize = 14f
                    setPadding(0, 8, 0, 8)
                    alpha = if (has) 1.0f else 0.6f
                }
                binding.layoutPermissionsList.addView(tv)
            }
        }

        binding.btnEditProfile.text = tr(R.string.c_salir_del_equipo)
        binding.btnEditProfile.setOnClickListener { confirmLeave(m) }
    }

    private fun confirmLeave(m: TeamMembership) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_salir_del_equipo))
            .setMessage(tr(R.string.c_dejaras_de_ver_los_datos_de, m.businessName, TeamPermissions.businessLabel(m.businessType)))
            .setPositiveButton(tr(R.string.c_salir)) { _, _ -> leave(m) }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun leave(m: TeamMembership) {
        lifecycleScope.launch {
            val out = TeamRepository.leaveTeam(m.ownerUid, m.businessType)
            if (!out.ok) {
                Toast.makeText(this@CollabAccountActivity, out.message.ifBlank { tr(R.string.c_no_se_pudo_salir_del_equipo) }, Toast.LENGTH_LONG).show()
                return@launch
            }
            getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                .putBoolean("is_collaborator_mode", false)
                .remove("collaborator_owner_id")
                .apply()
            TeamAccess.clear(this@CollabAccountActivity)
            getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit().clear().apply()
            Toast.makeText(this@CollabAccountActivity, tr(R.string.c_saliste_del_equipo), Toast.LENGTH_SHORT).show()
            startActivity(Intent(this@CollabAccountActivity, WelcomeRoleActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        }
    }
}
