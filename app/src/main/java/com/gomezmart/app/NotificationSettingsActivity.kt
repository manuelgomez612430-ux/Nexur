package com.gomezmart.app

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import com.gomezmart.app.databinding.ActivityNotificationSettingsBinding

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
    }

    private fun setupSwitchListeners() {
        binding.switchNotifyAll.setOnCheckedChangeListener { _, isChecked ->
            savePreference("notify_all", isChecked)
            updateCategorySwitchesEnabledState(isChecked)
            val msg = if (isChecked) "Todas las notificaciones activadas 🔔" else "Todas las notificaciones desactivadas 🔕"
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
    }

    private fun updateCategorySwitchesEnabledState(enabled: Boolean) {
        binding.cardCategorySettings.alpha = if (enabled) 1.0f else 0.5f
        binding.switchNotifyOrders.isEnabled = enabled
        binding.switchNotifyChats.isEnabled = enabled
        binding.switchNotifyPromos.isEnabled = enabled
        binding.switchNotifySystem.isEnabled = enabled
    }

    private fun savePreference(key: String, value: Boolean) {
        getSharedPreferences("NotificationPrefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(key, value)
            .apply()
    }
}
