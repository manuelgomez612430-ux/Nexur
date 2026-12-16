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
            if (baseActivity?.requireLoginForGuest("ver tu perfil y ajustes de cuenta") == true) return@setOnClickListener
            startActivity(Intent(requireContext(), AccountSettingsActivity::class.java))
        }

        binding.btnManageLocations.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest("gestionar tus direcciones de entrega") == true) return@setOnClickListener
            startActivity(Intent(requireContext(), ManageLocationsActivity::class.java))
        }

        binding.btnNotificationSettings.setOnClickListener {
            openNotificationSettings()
        }

        binding.btnChatBackupSettings.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest("gestionar la copia de seguridad de chats") == true) return@setOnClickListener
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
                "• Datos que usamos: tu cuenta y perfil, pedidos y direcciones de entrega, mensajes, ubicación (con tu permiso), fotos y voz que eliges enviar, y datos técnicos y de anuncios.\n" +
                "• No vendemos tus datos personales.\n" +
                "• Eliminación de cuenta: puedes eliminar tus datos o tu cuenta en cualquier momento desde 'Perfil y Seguridad de Cuenta'.\n\n" +
                "¿Deseas abrir la Política de Privacidad completa en la web?"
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
