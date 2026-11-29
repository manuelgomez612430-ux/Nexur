package com.gomezmart.app.util

import android.content.Context
import android.view.ViewGroup
import com.gomezmart.app.databinding.DialogInterfaceOptionsBinding

object InterfaceMenuOrderHelper {

    private const val PREFS_NAME = "BusinessPrefs"
    private const val KEY_RECENT_SYSTEMS = "recent_systems_order"
    private val DEFAULT_SYSTEMS = listOf("PRODUCTS", "LOANS", "HOTEL")

    fun recordSystemSelected(context: Context, selectedType: String) {
        val normalized = selectedType.trim().uppercase()
        if (normalized !in DEFAULT_SYSTEMS) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updatedOrder = getOrderedSystems(context, prioritizeSystem = normalized)
        prefs.edit().putString(KEY_RECENT_SYSTEMS, updatedOrder.joinToString(",")).apply()
    }

    fun getOrderedSystems(context: Context, prioritizeSystem: String? = null): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val active = (prioritizeSystem ?: prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS")
            .trim()
            .uppercase()
        val saved = (prefs.getString(KEY_RECENT_SYSTEMS, null) ?: "")
            .split(",")
            .map { it.trim().uppercase() }
            .filter { it in DEFAULT_SYSTEMS }

        return buildList {
            if (active in DEFAULT_SYSTEMS) add(active)
            saved.forEach { if (it !in this) add(it) }
            DEFAULT_SYSTEMS.forEach { if (it !in this) add(it) }
        }
    }

    fun reorderMainInterfaceCards(
        optionsBinding: DialogInterfaceOptionsBinding,
        isBusinessActive: Boolean
    ) {
        val container = optionsBinding.layoutInterfaceMainMenu
        val firstCard = if (isBusinessActive) optionsBinding.cardOptionSwitchSystem else optionsBinding.cardOptionMarket
        val secondCard = if (isBusinessActive) optionsBinding.cardOptionMarket else optionsBinding.cardOptionSwitchSystem

        val density = container.resources.displayMetrics.density
        (firstCard.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = (14 * density).toInt()
        (secondCard.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = (8 * density).toInt()

        container.removeView(firstCard)
        container.removeView(secondCard)
        container.addView(firstCard, 1)
        container.addView(secondCard, 2)
    }

    fun reorderAvailableSystemCards(
        context: Context,
        optionsBinding: DialogInterfaceOptionsBinding,
        prioritizeSystem: String? = null
    ) {
        val ordered = getOrderedSystems(context, prioritizeSystem)
        val cardMap = mapOf(
            "PRODUCTS" to optionsBinding.cardSystemProducts,
            "LOANS" to optionsBinding.cardSystemLoans,
            "HOTEL" to optionsBinding.cardSystemHotel
        )
        val container = optionsBinding.containerInstalledSystemsList
        ordered.forEach { key ->
            cardMap[key]?.let { card ->
                container.removeView(card)
                container.addView(card)
            }
        }
    }
}
