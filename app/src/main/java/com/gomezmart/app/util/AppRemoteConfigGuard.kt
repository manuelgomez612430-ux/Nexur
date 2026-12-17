package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.BuildConfig
import com.gomezmart.app.MainActivity
import java.lang.ref.WeakReference

/**
 * Monitor en tiempo real de `app_config/global` controlado desde el Panel Web Admin:
 *  - Mantenimiento: `maintenance_mode`, `maintenance_bypass_uids`, `maintenance_title`, `maintenance_message`
 *  - Actualización obligatoria: `min_version_code`, `update_title`, `update_message`, `update_url`
 *  - Comunicados/Banners segmentados:
 *      `global_banner_enabled`, `global_banner_id`, `global_banner_title`, `global_banner_message`,
 *      `global_banner_theme` ("FEATURE"|"PROMO"|"IMPORTANT"|"URGENT"|"CELEBRATION"),
 *      `global_banner_badge`, `global_banner_nexi_mood`, `global_banner_cta_text`,
 *      `global_banner_action_label`, `global_banner_action_url`, `global_banner_image_url`,
 *      `global_banner_highlights`,
 *      `global_banner_target_systems` (List<String>: ["ALL"] o ["PRODUCTS","LOANS","HOTEL","BUYER"]),
 *      `global_banner_target_tiers` (List<String>: ["ALL"] o ["FREE","PRO_15","VIP_30"])
 *  - Control remoto de Nexi IA:
 *      `nexi_enabled_global`, `nexi_enabled_products`, `nexi_enabled_loans`, `nexi_enabled_hotel`,
 *      `nexi_limit_free`, `nexi_limit_pro_15`, `nexi_limit_vip_30`, `nexi_gemini_model`
 *  - Feature Flags por vertical (`feature_flags` Map<String, Boolean>):
 *      `products_delivery`, `loans_marketplace`, `hotel_online_bookings`, `nexi_voice_enabled`
 */
object AppRemoteConfigGuard {

    private const val COLLECTION_APP_CONFIG = "app_config"
    private const val DOC_GLOBAL = "global"
    private const val CACHE_PREFS = "RemoteConfigCache"
    private const val PREF_DISMISSED_BANNER_ID = "dismissed_global_banner_id"
    private const val DEFAULT_PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.naxor.app"

    private var listenerRegistration: ListenerRegistration? = null
    private var latestSnapshot: DocumentSnapshot? = null
    private var activeActivityRef: WeakReference<Activity>? = null
    private var activeBlockingDialog: androidx.appcompat.app.AlertDialog? = null
    private var activeBlockingKey: String? = null
    private var activeBannerDialog: androidx.appcompat.app.AlertDialog? = null

    data class CachedRecommendedUpdate(
        val recommendedVersionCode: Int = 0,
        val title: String = "",
        val message: String = "",
        val updateUrl: String = ""
    )

    fun isBlockingDialogShowing(): Boolean = activeBlockingDialog?.isShowing == true

    fun getCachedRecommendedUpdate(context: Context): CachedRecommendedUpdate {
        val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        return CachedRecommendedUpdate(
            recommendedVersionCode = cache.getInt("recommended_version_code", 0),
            title = cache.getString("recommended_update_title", "").orEmpty(),
            message = cache.getString("recommended_update_message", "").orEmpty(),
            updateUrl = cache.getString("recommended_update_url", "").orEmpty()
        )
    }

    fun attach(activity: Activity) {
        activeActivityRef = WeakReference(activity)
        ensureListener()
        latestSnapshot?.let { applyConfig(activity, it) }
    }

    fun detach(activity: Activity) {
        if (activeActivityRef?.get() === activity) {
            dismissDialogs()
            activeActivityRef = null
        }
    }

    // =========================================================================
    // API PÚBLICA DE LECTURA SEGURA (CON FALLBACK OFFLINE Y COMPATIBILIDAD)
    // =========================================================================

    fun isNexiEnabledForSystem(context: Context, businessType: String): Boolean {
        val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        if (!cache.getBoolean("nexi_enabled_global", true)) return false
        return when (businessType.trim().uppercase()) {
            "HOTEL" -> cache.getBoolean("nexi_enabled_hotel", true)
            "LOANS" -> cache.getBoolean("nexi_enabled_loans", true)
            else -> cache.getBoolean("nexi_enabled_products", true)
        }
    }

    fun getNexiDailyLimit(context: Context, tier: String): Int {
        val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        return when (tier.trim().uppercase()) {
            BillingManager.TIER_VIP_30 -> cache.getInt("nexi_limit_vip_30", NexiQuotaManager.LIMIT_VIP_30).coerceAtLeast(0)
            BillingManager.TIER_PRO_15 -> cache.getInt("nexi_limit_pro_15", NexiQuotaManager.LIMIT_PRO_15).coerceAtLeast(0)
            else -> cache.getInt("nexi_limit_free", NexiQuotaManager.LIMIT_FREE).coerceAtLeast(0)
        }
    }

    /** Consultas gratis al día del plan gratis (app_config/global.nexi_free_daily; 10 si no está). */
    fun getNexiFreeDailyLimit(context: Context): Int =
        context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE).getInt("nexi_free_daily", NexiQuotaManager.FREE_DAILY_LIMIT).coerceAtLeast(1)

    fun getNexiGeminiModel(context: Context): String {
        val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        return cache.getString("nexi_gemini_model", "")?.trim().orEmpty()
    }

    fun isFeatureEnabled(context: Context, featureKey: String, defaultValue: Boolean = true): Boolean {
        val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        return cache.getBoolean("ff_$featureKey", defaultValue)
    }

    /**
     * Estudio Fotográfico IA de productos (Vertex AI): abierto a todo gestor con cuenta. Se paga
     * con créditos IA (3 por producto, 1 por foto lograda) que el servidor cobra y valida.
     */
    fun canUseProductAiStudio(context: Context): Boolean {
        val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        return user != null && !user.isAnonymous
    }

    private fun ensureListener() {
        if (listenerRegistration != null) return
        try {
            listenerRegistration = FirebaseFirestore.getInstance()
                .collection(COLLECTION_APP_CONFIG)
                .document(DOC_GLOBAL)
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener
                    latestSnapshot = snapshot
                    val act = activeActivityRef?.get() ?: return@addSnapshotListener
                    cacheRemoteSettings(act, snapshot)
                    if (!act.isFinishing && !act.isDestroyed) {
                        act.runOnUiThread {
                            if (!act.isFinishing && !act.isDestroyed) {
                                applyConfig(act, snapshot)
                                refreshNexiVisibilityInActivity(act)
                            }
                        }
                    }
                }
        } catch (_: Exception) {}
    }

    private fun refreshNexiVisibilityInActivity(activity: Activity) {
        try {
            if (activity is MainActivity) {
                activity.refreshGlobalNexiVisibility()
            } else if (activity is com.gomezmart.app.BaseActivity) {
                if (activity.shouldShowNexiHotelCompanion()) {
                    NexiFloatingCompanionHelper.show(activity)
                } else {
                    NexiFloatingCompanionHelper.hide(activity)
                }
            }
        } catch (_: Exception) {}
    }

    private fun cacheRemoteSettings(context: Context, doc: DocumentSnapshot) {
        try {
            val editor = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE).edit()
            editor.putBoolean("nexi_enabled_global", readBoolDefault(doc, "nexi_enabled_global", true))
            editor.putBoolean("nexi_enabled_products", readBoolDefault(doc, "nexi_enabled_products", true))
            editor.putBoolean("nexi_enabled_loans", readBoolDefault(doc, "nexi_enabled_loans", true))
            editor.putBoolean("nexi_enabled_hotel", readBoolDefault(doc, "nexi_enabled_hotel", true))

            editor.putInt("nexi_limit_free", readIntDefault(doc, "nexi_limit_free", NexiQuotaManager.LIMIT_FREE))
            editor.putInt("nexi_free_daily", readIntDefault(doc, "nexi_free_daily", NexiQuotaManager.FREE_DAILY_LIMIT))
            editor.putInt("nexi_limit_pro_15", readIntDefault(doc, "nexi_limit_pro_15", NexiQuotaManager.LIMIT_PRO_15))
            editor.putInt("nexi_limit_vip_30", readIntDefault(doc, "nexi_limit_vip_30", NexiQuotaManager.LIMIT_VIP_30))
            editor.putString("nexi_gemini_model", doc.getString("nexi_gemini_model")?.trim().orEmpty())

            // Respaldo complementario para avisos opcionales de actualización
            editor.putInt("recommended_version_code", readIntDefault(doc, "recommended_version_code", 0))
            editor.putString(
                "recommended_update_title",
                doc.getString("recommended_update_title")?.trim()
                    ?: doc.getString("update_title")?.trim().orEmpty()
            )
            editor.putString(
                "recommended_update_message",
                doc.getString("recommended_update_message")?.trim()
                    ?: doc.getString("update_message")?.trim().orEmpty()
            )
            editor.putString("recommended_update_url", doc.getString("update_url")?.trim().orEmpty())

            val flagsRaw = doc.get("feature_flags") as? Map<*, *>
            val knownFlags = listOf(
                "products_delivery",
                "loans_marketplace",
                "hotel_online_bookings",
                "nexi_voice_enabled",
                "product_ai_studio_pro_only"
            )
            knownFlags.forEach { key ->
                val raw = flagsRaw?.get(key)
                val value = when (raw) {
                    is Boolean -> raw
                    is String -> !raw.equals("false", ignoreCase = true)
                    else -> true
                }
                editor.putBoolean("ff_$key", value)
            }
            flagsRaw?.forEach { (k, v) ->
                val keyStr = k?.toString()?.trim().orEmpty()
                if (keyStr.isNotEmpty()) {
                    val value = when (v) {
                        is Boolean -> v
                        is String -> !v.equals("false", ignoreCase = true)
                        else -> true
                    }
                    editor.putBoolean("ff_$keyStr", value)
                }
            }
            editor.apply()
        } catch (_: Exception) {}
    }

    private fun dismissDialogs() {
        try { activeBlockingDialog?.dismiss() } catch (_: Exception) {}
        activeBlockingDialog = null
        activeBlockingKey = null
        try { activeBannerDialog?.dismiss() } catch (_: Exception) {}
        activeBannerDialog = null
    }

    private fun readBool(doc: DocumentSnapshot, field: String): Boolean {
        return readBoolDefault(doc, field, false)
    }

    private fun readBoolDefault(doc: DocumentSnapshot, field: String, defaultValue: Boolean): Boolean {
        return when (val raw = doc.get(field)) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> defaultValue
        }
    }

    private fun readIntDefault(doc: DocumentSnapshot, field: String, defaultValue: Int): Int {
        return when (val raw = doc.get(field)) {
            is Number -> raw.toInt()
            is String -> raw.toIntOrNull() ?: defaultValue
            else -> defaultValue
        }
    }

    private fun readStringList(doc: DocumentSnapshot, field: String): List<String> {
        val raw = doc.get(field) as? List<*> ?: return emptyList()
        return raw.mapNotNull { it?.toString()?.trim()?.uppercase() }.filter { it.isNotEmpty() }
    }

    private fun matchesBannerSegmentation(activity: Activity, doc: DocumentSnapshot): Boolean {
        val targetSystems = readStringList(doc, "global_banner_target_systems")
        if (targetSystems.isNotEmpty() && "ALL" !in targetSystems) {
            val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val lastInterface = appPrefs.getString("last_active_interface", "BUSINESS") ?: "BUSINESS"
            val currentSystem = if (lastInterface.equals("BUYER", ignoreCase = true)) {
                "BUYER"
            } else {
                (activity.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                    .getString("business_type", "PRODUCTS") ?: "PRODUCTS").trim().uppercase()
            }
            if (currentSystem !in targetSystems) return false
        }

        val targetTiers = readStringList(doc, "global_banner_target_tiers")
        if (targetTiers.isNotEmpty() && "ALL" !in targetTiers) {
            val currentTier = BillingManager.getActiveTier(activity).trim().uppercase()
            if (currentTier !in targetTiers) return false
        }

        return true
    }

    private fun applyConfig(activity: Activity, doc: DocumentSnapshot) {
        cacheRemoteSettings(activity, doc)
        val currentUid = try { FirebaseAuth.getInstance().currentUser?.uid.orEmpty() } catch (_: Exception) { "" }

        // 1) Modo Mantenimiento
        val maintenanceEnabled = readBool(doc, "maintenance_mode")
        @Suppress("UNCHECKED_CAST")
        val bypassUids = (doc.get("maintenance_bypass_uids") as? List<*>)
            ?.mapNotNull { it?.toString()?.trim() }
            ?: emptyList()
        val isBypassed = currentUid.isNotEmpty() && bypassUids.contains(currentUid)

        if (maintenanceEnabled && !isBypassed) {
            val title = doc.getString("maintenance_title")?.takeIf { it.isNotBlank() }
                ?: "Estamos mejorando GoMezMart 🛠️"
            val message = doc.getString("maintenance_message")?.takeIf { it.isNotBlank() }
                ?: tr(com.gomezmart.app.R.string.c_la_aplicacion_se_encuentra_en_mantenimie)
            val key = "MAINT:$title:$message"
            if (activeBlockingDialog?.isShowing == true && activeBlockingKey == key) return
            dismissDialogs()
            activeBlockingKey = key
            activeBlockingDialog = MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_salir)) { _, _ ->
                    activity.finishAffinity()
                }
                .show()
            return
        }

        // 2) Actualización Obligatoria por versionCode
        val minVersionCode = when (val raw = doc.get("min_version_code")) {
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0L
            else -> 0L
        }
        if (minVersionCode > BuildConfig.VERSION_CODE.toLong()) {
            val title = doc.getString("update_title")?.takeIf { it.isNotBlank() }
                ?: tr(com.gomezmart.app.R.string.c_nueva_version_disponible)
            val message = doc.getString("update_message")?.takeIf { it.isNotBlank() }
                ?: tr(com.gomezmart.app.R.string.c_actualiza_gomezmart_para_disfrutar_las_u)
            val updateUrl = com.gomezmart.app.Updater.resolveSafePlayStoreUrl(
                activity,
                doc.getString("update_url")
            )
            val key = "UPDATE:$minVersionCode:$title:$message"
            if (activeBlockingDialog?.isShowing == true && activeBlockingKey == key) return
            dismissDialogs()
            activeBlockingKey = key
            activeBlockingDialog = MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_actualizar_ahora)) { _, _ ->
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateUrl)))
                    } catch (_: Exception) {}
                }
                .show()
            return
        }

        // Si ya no hay bloqueo activo (el Admin desactivó mantenimiento), cerrar diálogo bloqueante
        if (activeBlockingDialog?.isShowing == true) {
            try { activeBlockingDialog?.dismiss() } catch (_: Exception) {}
            activeBlockingDialog = null
            activeBlockingKey = null
        }

        // 3) Comunicado / Banner Global o Segmentado emergente presentado por Nexi (una sola vez por global_banner_id)
        val bannerEnabled = readBool(doc, "global_banner_enabled")
        val bannerId = doc.getString("global_banner_id")?.trim().orEmpty()
        val bannerTitle = doc.getString("global_banner_title")?.trim().orEmpty()
        val bannerMessage = doc.getString("global_banner_message")?.trim().orEmpty()

        if (bannerEnabled && bannerId.isNotBlank() && bannerMessage.isNotBlank() && matchesBannerSegmentation(activity, doc)) {
            val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val dismissedId = prefs.getString(PREF_DISMISSED_BANNER_ID, "") ?: ""
            if (dismissedId != bannerId && activeBannerDialog?.isShowing != true) {
                val spec = GlobalAnnouncementHelper.buildSpec(
                    id = bannerId,
                    rawTitle = bannerTitle,
                    rawMessage = bannerMessage,
                    rawTheme = doc.getString("global_banner_theme"),
                    rawBadge = doc.getString("global_banner_badge"),
                    rawNexiMood = doc.getString("global_banner_nexi_mood"),
                    rawCtaText = doc.getString("global_banner_cta_text"),
                    rawActionLabel = doc.getString("global_banner_action_label"),
                    rawActionUrl = doc.getString("global_banner_action_url"),
                    rawImageUrl = doc.getString("global_banner_image_url"),
                    rawHighlights = doc.get("global_banner_highlights")
                )
                activeBannerDialog = com.gomezmart.app.dialog.NexiGlobalAnnouncementDialog.show(
                    activity = activity,
                    spec = spec
                ) {
                    prefs.edit().putString(PREF_DISMISSED_BANNER_ID, bannerId).apply()
                    activeBannerDialog = null
                }
            }
        }
    }
}
