package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import com.gomezmart.app.databinding.ActivityNotificationSettingsBinding
import com.gomezmart.app.util.AppSounds
import com.gomezmart.app.util.NotificationHelper
import com.gomezmart.app.util.tr

class NotificationSettingsActivity : BaseActivity() {

    private lateinit var binding: ActivityNotificationSettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNotificationSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.toolbarNotificationSettings, applyTop = true, applyBottom = false)
        binding.toolbarNotificationSettings.setNavigationOnClickListener { finish() }

        loadSavedPreferences()
        setupSwitchListeners()
    }

    private fun loadSavedPreferences() {
        val prefs = getSharedPreferences("NotificationPrefs", Context.MODE_PRIVATE)
        val notifyAll = prefs.getBoolean("notify_all", true)
        val notifyOrders = prefs.getBoolean("notify_orders", true)
        val notifyChats = prefs.getBoolean("notify_chats", true)
        val notifyPromos = prefs.getBoolean("notify_promos", true)
        val notifySystem = prefs.getBoolean("notify_system", true)

        binding.switchNotifyAll.isChecked = notifyAll
        binding.switchNotifyOrders.isChecked = notifyOrders
        binding.switchNotifyChats.isChecked = notifyChats
        binding.switchNotifyPromos.isChecked = notifyPromos
        binding.switchNotifySystem.isChecked = notifySystem

        updateCategorySwitchesEnabledState(notifyAll)

        binding.switchAppSounds.isChecked = AppSounds.isEnabled(this)
    }

    private fun setupSwitchListeners() {
        binding.switchNotifyAll.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_all", isChecked)
            updateCategorySwitchesEnabledState(isChecked)
            val msg = if (isChecked) tr(R.string.c_todas_las_notificaciones_activadas) else tr(R.string.c_todas_las_notificaciones_desactivadas)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        binding.switchNotifyOrders.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_orders", isChecked)
        }

        binding.switchNotifyChats.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_chats", isChecked)
        }

        binding.switchNotifyPromos.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_promos", isChecked)
        }

        binding.switchNotifySystem.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_system", isChecked)
        }

        binding.switchAppSounds.setOnCheckedChangeListener { _, isChecked ->
            AppSounds.setEnabled(this, isChecked)
            // Muestra cómo suenan al activarlos.
            if (isChecked) AppSounds.play(this, AppSounds.Sound.EXITO)
        }

        binding.rowNotificationTones.setOnClickListener { openSystemNotificationSettings() }
    }

    private fun updateCategorySwitchesEnabledState(enabled: Boolean) {
        binding.cardCategorySettings.alpha = if (enabled) 1.0f else 0.5f
        binding.switchNotifyOrders.isEnabled = enabled
        binding.switchNotifyChats.isEnabled = enabled
        binding.switchNotifyPromos.isEnabled = enabled
        binding.switchNotifySystem.isEnabled = enabled
    }

    /** Ajustes de notificaciones de Android para esta app: ahí se cambia o silencia el tono de cada canal. */
    private fun openSystemNotificationSettings() {
        NotificationHelper.ensureChannels(this)
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudieron_abrir_los_ajustes), Toast.LENGTH_SHORT).show()
        }
    }

    private fun savePreference(key: String, value: Boolean) {
        getSharedPreferences("NotificationPrefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(key, value)
            .apply()
    }
}
