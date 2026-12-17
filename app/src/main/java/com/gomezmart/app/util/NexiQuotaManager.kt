package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gestor centralizado de cuotas diarias de Nexi según el plan de suscripción del negocio:
 * Cuota diaria de tareas con IA (las respuestas sin IA no cuentan). Los límites vienen de
 * `app_config/global` (nexi_limit_free, nexi_limit_pro_15, nexi_limit_vip_30); si nexi_limit_free es 0,
 * el plan gratis tiene solo 3 pruebas en total. Pasada la cuota se pagan créditos (spendNexiCredit).
 *
 * El contador diario se reinicia automáticamente cada día a la medianoche local (yyyy-MM-dd).
 * Se respalda localmente en SharedPreferences y se sincroniza en Firebase Firestore.
 */
object NexiQuotaManager {

    /** Consultas gratis al día en el plan gratis (todas cuentan). Se puede cambiar con app_config/global.nexi_free_daily. */
    const val FREE_DAILY_LIMIT = 10
    const val LIMIT_FREE = 0
    const val FREE_TRIAL_TOTAL_LIMIT = 3
    const val LIMIT_BASIC = 5
    const val LIMIT_PRO_15 = 10
    const val LIMIT_VIP_30 = 50
    const val LIMIT_VIP = 100

    private const val PREFS_NAME = "NexiQuotaPrefs"
    private const val KEY_DATE = "quota_date"
    private const val KEY_USED_TODAY = "quota_used_today"
    private const val KEY_FREE_TRIAL_USED = "quota_free_trial_used"
    private const val KEY_TOTAL_LIFETIME = "quota_total_lifetime"

    data class QuotaStatus(
        val tier: String,
        val limit: Int,
        val usedToday: Int,
        val remaining: Int,
        val canMakeQuery: Boolean,
        val isFreeUser: Boolean,
        val isFreeTrial: Boolean = false
    )

    private fun getTodayDateString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
    }

    /**
     * Cálculo puro del estado de cuota (fácil de probar en JVM sin Android).
     */
    fun resolveQuotaStatus(
        tier: String,
        remoteDailyLimit: Int,
        usedToday: Int,
        freeTrialUsed: Int,
        freeDailyLimit: Int = FREE_DAILY_LIMIT
    ): QuotaStatus {
        val safeUsedToday = usedToday.coerceAtLeast(0)
        // Plan gratis: N consultas al día de cualquier cosa (con IA o respondidas por la app).
        if (freeDailyLimit > 0 && BillingManager.normalizeTier(tier) == BillingManager.TIER_FREE) {
            return QuotaStatus(
                tier = tier,
                limit = freeDailyLimit,
                usedToday = safeUsedToday,
                remaining = (freeDailyLimit - safeUsedToday).coerceAtLeast(0),
                canMakeQuery = safeUsedToday < freeDailyLimit,
                isFreeUser = true,
                isFreeTrial = false
            )
        }
        if (remoteDailyLimit > 0) {
            val remaining = (remoteDailyLimit - safeUsedToday).coerceAtLeast(0)
            return QuotaStatus(
                tier = tier,
                limit = remoteDailyLimit,
                usedToday = safeUsedToday,
                remaining = remaining,
                canMakeQuery = safeUsedToday < remoteDailyLimit,
                isFreeUser = false,
                isFreeTrial = false
            )
        }
        if (BillingManager.normalizeTier(tier) == BillingManager.TIER_FREE) {
            val safeTrialUsed = freeTrialUsed.coerceAtLeast(0)
            val remaining = (FREE_TRIAL_TOTAL_LIMIT - safeTrialUsed).coerceAtLeast(0)
            return QuotaStatus(
                tier = tier,
                limit = FREE_TRIAL_TOTAL_LIMIT,
                usedToday = safeTrialUsed,
                remaining = remaining,
                canMakeQuery = remaining > 0,
                isFreeUser = true,
                isFreeTrial = true
            )
        }
        return QuotaStatus(
            tier = tier,
            limit = 0,
            usedToday = safeUsedToday,
            remaining = 0,
            canMakeQuery = false,
            isFreeUser = false,
            isFreeTrial = false
        )
    }

    private fun resolveDailyLimitForTier(context: Context, rawTier: String): Int {
        return when (BillingManager.normalizeTier(rawTier)) {
            BillingManager.TIER_VIP -> maxOf(
                AppRemoteConfigGuard.getNexiDailyLimit(context, BillingManager.TIER_VIP_30),
                LIMIT_VIP
            )
            BillingManager.TIER_BUSINESS -> AppRemoteConfigGuard.getNexiDailyLimit(context, BillingManager.TIER_VIP_30)
            BillingManager.TIER_PRO -> AppRemoteConfigGuard.getNexiDailyLimit(context, BillingManager.TIER_PRO_15)
            BillingManager.TIER_BASIC -> LIMIT_BASIC
            else -> AppRemoteConfigGuard.getNexiDailyLimit(context, BillingManager.TIER_FREE)
        }
    }

    /**
     * Devuelve el límite diario configurado según el plan de suscripción activo
     * (lee cuotas remotas desde `app_config/global` con respaldo seguro por defecto).
     */
    fun getDailyLimit(context: Context): Int {
        val tier = BillingManager.getActiveTier(context)
        return resolveDailyLimitForTier(context, tier)
    }

    /**
     * Consulta el estado actual de la cuota (pruebas gratis para FREE o cuota diaria para planes de pago).
     */
    fun getQuotaStatus(context: Context): QuotaStatus {
        val tier = BillingManager.getActiveTier(context)
        val limit = resolveDailyLimitForTier(context, tier)

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayStr = getTodayDateString()
        val savedDate = prefs.getString(KEY_DATE, "")

        val used = if (savedDate == todayStr) {
            prefs.getInt(KEY_USED_TODAY, 0)
        } else {
            // Nuevo día: reiniciar contador diario
            prefs.edit()
                .putString(KEY_DATE, todayStr)
                .putInt(KEY_USED_TODAY, 0)
                .apply()
            0
        }
        val trialUsed = prefs.getInt(KEY_FREE_TRIAL_USED, 0)

        return resolveQuotaStatus(
            tier = tier,
            remoteDailyLimit = limit,
            usedToday = used,
            freeTrialUsed = trialUsed,
            freeDailyLimit = AppRemoteConfigGuard.getNexiFreeDailyLimit(context)
        )
    }

    /**
     * Registra el consumo de una petición si aún tiene cuota o pruebas gratis disponibles.
     * Retorna `true` si se pudo consumir y `false` si ya no tiene cuota.
     */
    @Synchronized
    fun consumeQuery(context: Context): Boolean {
        val status = getQuotaStatus(context)
        if (!status.canMakeQuery) return false

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayStr = getTodayDateString()
        val newUsed = status.usedToday + 1
        val newLifetime = prefs.getInt(KEY_TOTAL_LIFETIME, 0) + 1

        val editor = prefs.edit()
            .putString(KEY_DATE, todayStr)
            .putInt(KEY_TOTAL_LIFETIME, newLifetime)
        if (status.isFreeTrial) {
            editor.putInt(KEY_FREE_TRIAL_USED, newUsed)
        } else {
            editor.putInt(KEY_USED_TODAY, newUsed)
        }
        editor.apply()

        // Respaldo asíncrono no bloqueante en Firestore (enriquecido para el Panel Web SuperAdmin)
        val currentUser = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        val uid = currentUser?.uid
        if (!uid.isNullOrEmpty()) {
            try {
                val bType = when (
                    context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                        .getString("business_type", "PRODUCTS")
                ) {
                    "HOTEL" -> "HOTEL"
                    "LOANS" -> "LOANS"
                    else -> "PRODUCTS"
                }
                val userName = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                    .getString("user_name", null)
                    ?.takeIf { it.isNotBlank() }
                    ?: currentUser.displayName
                    ?: ""
                val userEmail = currentUser.email.orEmpty()

                FirebaseFirestore.getInstance().collection("users").document(uid)
                    .collection("nexi_usage").document(todayStr)
                    .set(
                        mapOf(
                            "uid" to uid,
                            "date" to todayStr,
                            "usedToday" to newUsed,
                            "limit" to status.limit,
                            "tier" to status.tier,
                            "isFreeTrial" to status.isFreeTrial,
                            "lastBusinessType" to bType,
                            "bySystem" to mapOf(bType to FieldValue.increment(1)),
                            "userName" to userName,
                            "userEmail" to userEmail,
                            "updatedAt" to System.currentTimeMillis()
                        ),
                        SetOptions.merge()
                    )
            } catch (_: Exception) {}
        }

        return true
    }

    /** Créditos IA que cuesta una tarea de Nexi con IA cuando el plan ya no tiene cuota diaria. */
    const val NEXI_CREDIT_COST = 1

    /**
     * Cobra 1 crédito IA de la billetera por una tarea de Nexi (después de que respondió bien).
     * Devuelve true si se cobró.
     */
    suspend fun chargeCreditForTask(context: Context): Boolean {
        val requestId = "nx" + java.util.UUID.randomUUID().toString().replace("-", "")
        val r = AiCreditsApi.call("spendNexiCredit", org.json.JSONObject().put("requestId", requestId))
        val ok = r.ok && r.result?.optBoolean("ok", false) == true
        if (!ok) android.util.Log.w("NexiQuota", "No se pudo cobrar el crédito de Nexi: ${r.code} ${r.result?.optString("code")}")
        return ok
    }

    fun getTotalLifetimeQueries(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lifetime = prefs.getInt(KEY_TOTAL_LIFETIME, 0)
        val today = getQuotaStatus(context).usedToday
        return maxOf(lifetime, today)
    }

    fun hasUsedNexiAtLeastOnce(context: Context): Boolean = getTotalLifetimeQueries(context) > 0

    /**
     * Muestra el diálogo explicativo de venta / actualización cuando un usuario
     * agotó sus pruebas gratis o sus peticiones diarias del plan.
     */
    fun showUpgradeOrLimitDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val status = getQuotaStatus(activity)
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_nexi_upgrade_required, null)
        val dialog = AlertDialog.Builder(activity)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val tvTitle = dialogView.findViewById<TextView>(R.id.tvNexiUpgradeTitle)
        val tvDesc = dialogView.findViewById<TextView>(R.id.tvNexiUpgradeDesc)
        val tvQuotaBadge = dialogView.findViewById<TextView>(R.id.tvNexiQuotaBadge)
        val btnUpgradePlan = dialogView.findViewById<MaterialButton>(R.id.btnNexiUpgradeAction)
        val btnClose = dialogView.findViewById<MaterialButton>(R.id.btnNexiUpgradeCancel)

        val proLimit = resolveDailyLimitForTier(activity, BillingManager.TIER_PRO)
        val businessLimit = resolveDailyLimitForTier(activity, BillingManager.TIER_BUSINESS)
        val vipLimit = resolveDailyLimitForTier(activity, BillingManager.TIER_VIP)
        val normalizedTier = BillingManager.normalizeTier(status.tier)

        if (status.isFreeUser) {
            val bType = activity.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                .getString("business_type", "PRODUCTS")
            val roleDesc = when (bType) {
                "HOTEL" -> tr(R.string.c_sigue_usando_a_nexi_para_responder)
                "LOANS" -> tr(R.string.c_sigue_usando_a_nexi_para_revisar)
                else -> tr(R.string.c_sigue_usando_a_nexi_para_redactar)
            }
            tvTitle.text = if (!status.canMakeQuery) {
                tr(R.string.c_usaste_tus_pruebas_gratis_de_nexi, status.limit)
            } else {
                tr(R.string.c_desbloquea_a_nexi_con_un_plan)
            }
            tvDesc.text = "$roleDesc\n\n" +
                    "• Plan Básico (${BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BASIC]}): ${BillingManager.getMonthlyAiCredits(BillingManager.TIER_BASIC)} créditos IA/mes\n" +
                    "• Plan Profesional (${BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_PRO]}): $proLimit consultas/día + ${BillingManager.getMonthlyAiCredits(BillingManager.TIER_PRO)} créditos IA/mes\n" +
                    tr(R.string.c_plan_empresarial_consultas_dia_creditos, BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BUSINESS], businessLimit, BillingManager.getMonthlyAiCredits(BillingManager.TIER_BUSINESS))
            tvQuotaBadge.text = if (!status.canMakeQuery) {
                "🎁 ${status.limit}/${status.limit} consultas gratis de hoy usadas"
            } else {
                tr(R.string.c_exclusivo_de_planes_de_pago)
            }
            tvQuotaBadge.setTextColor(Color.parseColor("#B45309"))
            btnUpgradePlan.text = tr(R.string.c_ver_planes_y_regalos)
        } else {
            val planName = BillingManager.getDisplayName(normalizedTier)
            tvTitle.text = tr(R.string.c_cuota_diaria_de_nexi_completada)
            val nextPlanHint = when (normalizedTier) {
                BillingManager.TIER_VIP -> tr(R.string.c_tu_cuota_se_reiniciara_automaticamente_a)
                BillingManager.TIER_BUSINESS -> tr(R.string.c_tu_cuota_se_reiniciara_automaticamente_a_2, vipLimit)
                else -> tr(R.string.c_tu_cuota_se_reiniciara_automaticamente_a_3, businessLimit)
            }
            tvDesc.text = tr(R.string.c_has_alcanzado_tu_limite_de_hoy, planName, status.usedToday, status.limit, nextPlanHint)
            tvQuotaBadge.text = tr(R.string.c_de_peticiones_hoy, status.usedToday, status.limit)
            tvQuotaBadge.setTextColor(Color.parseColor("#7C3AED"))
            btnUpgradePlan.text = when (normalizedTier) {
                BillingManager.TIER_VIP -> tr(R.string.c_ver_detalles_del_plan)
                BillingManager.TIER_BUSINESS -> tr(R.string.c_subir_a_plan_vip_dia, vipLimit)
                else -> tr(R.string.c_subir_a_plan_empresarial_dia, businessLimit)
            }
        }

        btnUpgradePlan.setOnClickListener {
            dialog.dismiss()
            val targetTier = if (normalizedTier == BillingManager.TIER_BUSINESS) BillingManager.TIER_VIP else BillingManager.TIER_BUSINESS
            BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity), targetTier)
        }

        btnClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}

/** ¿Esta respuesta gasta una consulta? En el plan gratis cuentan todas; en los de pago solo las que usan IA. */
fun NexiQuotaManager.QuotaStatus.countsResponse(usedAi: Boolean): Boolean = usedAi || isFreeUser
