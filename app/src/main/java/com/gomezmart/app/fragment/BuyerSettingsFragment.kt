package com.gomezmart.app.fragment

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.gomezmart.app.AccountSettingsActivity
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.BuildConfig
import com.gomezmart.app.ManageLocationsActivity
import com.gomezmart.app.R
import com.gomezmart.app.databinding.FragmentBuyerSettingsBinding
import com.gomezmart.app.util.tr

class BuyerSettingsFragment : Fragment() {

    private var _binding: FragmentBuyerSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBuyerSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        // Manejar insets para que la cabecera no sea tapada por la barra de estado
        (activity as? BaseActivity)?.applyWindowInsets(binding.root.findViewById(R.id.toolbarSettings), applyTop = true, applyBottom = false)

        setupVersionText()
        setupListeners()
    }

    private fun setupVersionText() {
        binding.tvAppVersion.text = tr(R.string.c_gomezmart_acceso_anticipado)
    }

    private fun setupListeners() {
        binding.btnAccountSettings.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(R.string.c_ver_tu_perfil_y_ajustes_de)) == true) return@setOnClickListener
            startActivity(Intent(requireContext(), AccountSettingsActivity::class.java))
        }

        binding.btnManageLocations.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(R.string.c_gestionar_tus_direcciones_de_entrega)) == true) return@setOnClickListener
            startActivity(Intent(requireContext(), ManageLocationsActivity::class.java))
        }

        binding.btnNotificationSettings.setOnClickListener {
            openNotificationSettings()
        }

        binding.btnChatBackupSettings.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(R.string.c_gestionar_la_copia_de_seguridad_de)) == true) return@setOnClickListener
            com.gomezmart.app.util.ChatBackupBottomSheetHelper.show(requireActivity())
        }

        binding.btnPrivacyPolicy.setOnClickListener {
            openPrivacyPolicyDialog()
        }

        binding.btnDownloadedModules.setOnClickListener {
            startActivity(Intent(requireContext(), com.gomezmart.app.DownloadedModulesActivity::class.java))
        }

        binding.btnShareWithFriends.setOnClickListener {
            shareWithFriends()
        }
    }

    private fun openNotificationSettings() {
        startActivity(Intent(requireContext(), com.gomezmart.app.NotificationSettingsActivity::class.java))
    }

    private fun openPrivacyPolicyDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_politica_de_privacidad_y_datos))
            .setMessage(
                tr(R.string.c_gomezmart_protege_tu_privacidad_conforme) +
                tr(R.string.c_datos_que_usamos_tu_cuenta_y) +
                tr(R.string.c_no_vendemos_tus_datos_personales) +
                tr(R.string.c_eliminacion_de_cuenta_puedes_eliminar_tu) +
                tr(R.string.c_deseas_abrir_la_politica_de_privacidad)
            )
            .setPositiveButton(tr(R.string.c_ver_en_la_web)) { _, _ ->
                try {
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://sites.google.com/view/polticadeprivacidad-gomezmart/p%C3%A1gina-principal"))
                    startActivity(browserIntent)
                } catch (e: Exception) {}
            }
            .setNegativeButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun shareWithFriends() {
        Toast.makeText(requireContext(), tr(R.string.c_muy_pronto_estara_disponible_el_enlace), Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
