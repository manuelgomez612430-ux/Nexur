package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import java.lang.ref.WeakReference

/**
 * Gestor del copiloto flotante persistente de Nexi a través de las actividades del sistema hotelero.
 * Mantiene la presencia continua de Nexi en herramientas como Hospedar (HotelCheckInActivity),
 * Gestión/Salida (HotelManageRoomActivity), Gastos, etc., con posición exactamente compartida y sin parpadeos.
 */
object NexiFloatingCompanionHelper {

    private const val TAG_COMPANION = "NEXI_HOTEL_COMPANION_TAG"
    private var lastActiveActivityRef: WeakReference<Activity>? = null

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) {
            return
        }

        val baseAct = activity as? com.gomezmart.app.BaseActivity
        if (baseAct != null) {
            if (!baseAct.shouldShowNexiHotelCompanion()) {
                hide(activity)
                return
            }
        } else {
            val name = activity::class.java.simpleName
            if (name == "MainActivity" || name == "ChatActivity" || name.contains("MapEditor") || name.contains("Graph") || name.contains("Buyer") || name.contains("SearchUsers")) {
                return
            }
            val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            if (appPrefs.getString("last_active_interface", "BUSINESS").equals("BUYER", ignoreCase = true)) {
                hide(activity)
                return
            }
            val bType = activity.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                .getString("business_type", "PRODUCTS") ?: "PRODUCTS"
            val isBusinessSupported = bType == "HOTEL" || bType == "LOANS" || bType == "PRODUCTS" || bType == "SERVICES"
            val isEnabled = appPrefs.getBoolean("hotel_nexi_companion_enabled", true)
            if (!isBusinessSupported || !isEnabled) {
                hide(activity)
                return
            }
        }

        try {
            val window = activity.window ?: return
            val decorView = window.decorView
            val rootLayout = decorView.findViewById<ViewGroup>(android.R.id.content) ?: return

            lastActiveActivityRef = WeakReference(activity)

            val existing = rootLayout.findViewWithTag<NexiHotelCompanionView>(TAG_COMPANION)
            if (existing != null) {
                if (existing.visibility != View.VISIBLE) {
                    existing.animateAppearFromHidden()
                } else {
                    existing.restorePosition()
                    existing.startIdleFloatingAnimation()
                }
                existing.syncPersistentAlerts(NexiAlertCenter.currentAlerts)
                return
            }

            val (initialX, initialY) = NexiPositionManager.getPosition(activity)

            val companion = NexiHotelCompanionView(activity).apply {
                tag = TAG_COMPANION
                onCompanionClicked = {
                    val fragmentActivity = activity as? FragmentActivity
                    if (fragmentActivity != null && !fragmentActivity.isFinishing && !fragmentActivity.isDestroyed) {
                        val dialog = NexiHotelBottomSheetDialog().apply {
                            onHideCompanionRequested = {
                                hide(activity)
                            }
                            onActionCompleted = {
                                playCelebrationAnimation()
                            }
                        }
                        dialog.show(fragmentActivity.supportFragmentManager, "NexiHotelBottomSheetTool")
                    }
                }
            }

            val params = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = initialX.toInt()
                topMargin = initialY.toInt()
            }

            rootLayout.addView(companion, params)
            companion.startIdleFloatingAnimation()
            companion.post { companion.syncPersistentAlerts(NexiAlertCenter.currentAlerts) }
        } catch (_: Exception) {}
    }

    fun hide(activity: Activity) {
        try {
            val window = activity.window ?: return
            val decorView = window.decorView
            val rootLayout = decorView.findViewById<ViewGroup>(android.R.id.content)
            val existing = rootLayout?.findViewWithTag<NexiHotelCompanionView>(TAG_COMPANION)
            if (existing != null) {
                existing.stopIdleAnimation()
                rootLayout.removeView(existing)
            }
        } catch (_: Exception) {}
    }

    fun hide() {
        val act = lastActiveActivityRef?.get()
        if (act != null) {
            hide(act)
        }
    }

    fun getCompanion(activity: Activity? = null): NexiHotelCompanionView? {
        val target = activity ?: lastActiveActivityRef?.get() ?: return null
        val rootLayout = target.window?.decorView?.findViewById<ViewGroup>(android.R.id.content)
        return rootLayout?.findViewWithTag(TAG_COMPANION)
    }
}
