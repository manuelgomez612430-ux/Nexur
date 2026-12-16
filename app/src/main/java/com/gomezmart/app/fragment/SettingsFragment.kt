package com.gomezmart.app.fragment

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import com.bumptech.glide.Glide
import com.gomezmart.app.AccountSettingsActivity
import com.gomezmart.app.BaseActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.LoginActivity
import com.gomezmart.app.R
import com.gomezmart.app.Updater
import com.gomezmart.app.databinding.FragmentSettingsBinding
import com.gomezmart.app.util.tr

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return try {
            _binding = FragmentSettingsBinding.inflate(inflater, container, false)
            binding.root
        } catch (e: Exception) {
            e.printStackTrace()
            // Vista de fallback en caso de error de inflado
            View(requireContext())
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        // Manejar insets para que el contenido no sea tapado por la barra de estado
        (activity as? BaseActivity)?.applyWindowInsets(binding.layoutSettingsContent, applyTop = true, applyBottom = false)

        loadUserProfile()
        setupListeners()
    }

    private fun loadUserProfile() {
        val user = auth.currentUser
        val isGuest = (activity as? BaseActivity)?.isGuestUser() == true || user == null || user.isAnonymous
        if (isGuest) {
            binding.tvUserNameSettings.text = "Modo Invitado"
            binding.tvUserEmailSettings.text = tr(R.string.c_inicia_sesion_para_guardar_en_la)
            binding.tvUserAccountTypeSettings.text = tr(R.string.c_invitado)
            try {
                binding.tvUserAccountRoleIconSettings.text = "👤"
            } catch (e: Exception) {}
            binding.tvProfileInitialSettings.text = "?"
            binding.ivProfileImageSettings.visibility = View.GONE
            return
        }

        binding.tvUserEmailSettings.text = user.email
        
        // Cargar desde Firestore para mayor precisión si el usuario editó su perfil
        db.collection("users").document(user.uid).collection("profile").document("info")
            .addSnapshotListener { snapshot, _ ->
                if (_binding == null || snapshot == null) return@addSnapshotListener
                
                val name = snapshot.getString("name") ?: user.displayName ?: "Usuario GoMezMart"
                val photoUrl = snapshot.getString("photoUrl") ?: user.photoUrl?.toString()
                
                binding.tvUserNameSettings.text = name
                binding.tvProfileInitialSettings.text = if (name.isNotEmpty()) name[0].uppercaseChar().toString() else "U"
                
                if (!photoUrl.isNullOrEmpty()) {
                    binding.ivProfileImageSettings.visibility = View.VISIBLE
                    Glide.with(this).load(photoUrl).circleCrop().into(binding.ivProfileImageSettings)
                } else {
                    binding.ivProfileImageSettings.visibility = View.GONE
                }
            }

        // Mostrar siempre el rol canónico único de la cuenta (consistente con Mi Cuenta y Chats)
        val applyRoleUi: (com.gomezmart.app.util.AccountRoleResolver.CanonicalRoleSnapshot) -> Unit = { snap ->
            if (_binding != null) {
                binding.tvUserAccountTypeSettings.text = snap.roleLabel.uppercase(java.util.Locale.ROOT)
                try {
                    binding.tvUserAccountRoleIconSettings.text = snap.icon
                } catch (_: Exception) {}
            }
        }
        applyRoleUi(com.gomezmart.app.util.AccountRoleResolver.readCachedRole(requireContext()))

        db.collection("users").document(user.uid)
            .addSnapshotListener { snapshot, _ ->
                if (_binding == null || !isAdded || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                val ctx = context ?: return@addSnapshotListener
                val updated = com.gomezmart.app.util.AccountRoleResolver.cacheFromFirestoreDoc(ctx, snapshot)
                if (updated != null) {
                    applyRoleUi(updated)
                }
            }
    }

    private fun setupListeners() {
        binding.cardAccountSettings.setOnClickListener {
            startActivity(Intent(requireContext(), AccountSettingsActivity::class.java))
        }

        binding.cardChatBackupSettings.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(R.string.c_gestionar_la_copia_de_seguridad_de)) == true) return@setOnClickListener
            com.gomezmart.app.util.ChatBackupBottomSheetHelper.show(requireActivity())
        }

        binding.cardCheckUpdates.setOnClickListener {
            checkUpdates()
        }



        binding.cardRestartTutorial.setOnClickListener {
            val main = activity as? com.gomezmart.app.MainActivity
            if (main != null) {
                main.navigateToInicio()
                // Usamos el handler de la ventana para que sea seguro tras el cambio de fragmento
                main.window.decorView.postDelayed({
                    main.startInteractiveTutorial()
                }, 600)
            }
        }


    }

    private fun checkUpdates() {
        val act = activity ?: return
        val updater = Updater(act)
        updater.checkAndDownload(autoCheck = false)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
