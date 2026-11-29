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
 * - Plan Gratuito (FREE): 0 peticiones diarias (requiere plan para usar a Nexi).
 * - Plan Profesional (PRO_15): 10 peticiones diarias.
 * - Plan Empresarial VIP (VIP_30): 50 peticiones diarias.
 *
 * El contador se reinicia automáticamente cada día a la medianoche local (yyyy-MM-dd).
 * Se respalda localmente en SharedPreferences y se sincroniza en Firebase Firestore.
 */
object NexiQuotaManager {

    const val LIMIT_FREE = 0
    const val LIMIT_PRO_15 = 10
    const val LIMIT_VIP_30 = 50

    private const val PREFS_NAME = "NexiQuotaPrefs"
    private const val KEY_DATE = "quota_date"
    private const val KEY_USED_TODAY = "quota_used_today"
    private const val KEY_TOTAL_LIFETIME = "quota_total_lifetime"

    data class QuotaStatus(
        val tier: String,
        val limit: Int,
        val usedToday: Int,
        val remaining: Int,
        val canMakeQuery: Boolean,
        val isFreeUser: Boolean
    )

    private fun getTodayDateString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
    }

    /**
     * Devuelve el límite diario configurado según el plan de suscripción activo
     * (lee cuotas remotas desde `app_config/global` con respaldo seguro por defecto).
     */
    fun getDailyLimit(context: Context): Int {
        val tier = BillingManager.getActiveTier(context)
        return AppRemoteConfigGuard.getNexiDailyLimit(context, tier)
    }

    /**
     * Consulta el estado actual de la cuota diaria (usadas, restantes, límite y si puede consultar).
     */
    fun getQuotaStatus(context: Context): QuotaStatus {
        val tier = BillingManager.getActiveTier(context)
        val limit = AppRemoteConfigGuard.getNexiDailyLimit(context, tier)

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayStr = getTodayDateString()
        val savedDate = prefs.getString(KEY_DATE, "")

        val used = if (savedDate == todayStr) {
            prefs.getInt(KEY_USED_TODAY, 0)
        } else {
            // Nuevo día: reiniciar contador
            prefs.edit()
                .putString(KEY_DATE, todayStr)
                .putInt(KEY_USED_TODAY, 0)
                .apply()
            0
        }

        val remaining = (limit - used).coerceAtLeast(0)
        val canMakeQuery = limit > 0 && used < limit
        val isFreeUser = (limit == 0)

        return QuotaStatus(
            tier = tier,
            limit = limit,
            usedToday = used,
            remaining = remaining,
            canMakeQuery = canMakeQuery,
            isFreeUser = isFreeUser
        )
    }

    /**
     * Registra el consumo de una petición si aún tiene cuota disponible.
     * Retorna `true` si se pudo consumir y `false` si ya no tiene cuota o es usuario gratuito.
     */
    @Synchronized
    fun consumeQuery(context: Context): Boolean {
        val status = getQuotaStatus(context)
        if (!status.canMakeQuery) return false

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayStr = getTodayDateString()
        val newUsed = status.usedToday + 1
        val newLifetime = prefs.getInt(KEY_TOTAL_LIFETIME, 0) + 1

        prefs.edit()
            .putString(KEY_DATE, todayStr)
            .putInt(KEY_USED_TODAY, newUsed)
            .putInt(KEY_TOTAL_LIFETIME, newLifetime)
            .apply()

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

    fun getTotalLifetimeQueries(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lifetime = prefs.getInt(KEY_TOTAL_LIFETIME, 0)
        val today = getQuotaStatus(context).usedToday
        return maxOf(lifetime, today)
    }

    fun hasUsedNexiAtLeastOnce(context: Context): Boolean = getTotalLifetimeQueries(context) > 0

    /**
     * Muestra el diálogo explicativo de venta / actualización cuando un usuario
     * intenta usar a Nexi sin plan activo (Plan Gratuito) o cuando ya agotó sus peticiones del día.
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

        val proLimit = AppRemoteConfigGuard.getNexiDailyLimit(activity, BillingManager.TIER_PRO_15)
        val vipLimit = AppRemoteConfigGuard.getNexiDailyLimit(activity, BillingManager.TIER_VIP_30)

        if (status.isFreeUser) {
            val bType = activity.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                .getString("business_type", "PRODUCTS")
            val roleDesc = when (bType) {
                "HOTEL" -> "Nexi es tu copiloto inteligente para el hotel. Te ayuda a responder consultas, registrar gastos, hacer check-in por voz y gestionar habitaciones."
                "LOANS" -> "Nexi es tu copiloto inteligente para tu sistema de préstamos. Te ayuda a revisar cobranzas del día, clientes atrasados, registrar gastos y analizar tu cartera por voz."
                else -> "Nexi es tu copiloto inteligente para tu negocio. Te ayuda a consultar ventas, revisar stock bajo, controlar deudores y registrar gastos por voz."
            }
            tvTitle.text = "Desbloquea a Nexi con un Plan"
            tvDesc.text = "$roleDesc\n\n" +
                    "• Plan Profesional (S/ 15): $proLimit peticiones diarias\n" +
                    "• Plan Empresarial (S/ 30): $vipLimit peticiones diarias"
            tvQuotaBadge.text = "🔒 Exclusivo de Planes de Pago"
            tvQuotaBadge.setTextColor(Color.parseColor("#B45309"))
            btnUpgradePlan.text = "Ver Planes Profesionales ⭐"
        } else {
            val planName = if (status.tier == BillingManager.TIER_VIP_30) "Empresarial" else "Profesional"
            tvTitle.text = "Cuota Diaria de Nexi Completada"
            tvDesc.text = "Has alcanzado tu límite de hoy en el Plan $planName (${status.usedToday}/${status.limit} peticiones).\n\n" +
                    "Tu cuota se reiniciará automáticamente a la medianoche. Si necesitas más capacidad diaria, puedes cambiar al Plan Empresarial ($vipLimit peticiones/día)."
            tvQuotaBadge.text = "⏱️ ${status.usedToday} de ${status.limit} peticiones hoy"
            tvQuotaBadge.setTextColor(Color.parseColor("#7C3AED"))
            btnUpgradePlan.text = if (status.tier == BillingManager.TIER_VIP_30) "Ver Detalles del Plan" else "Subir a Plan Empresarial ($vipLimit/día) 👑"
        }

        btnUpgradePlan.setOnClickListener {
            dialog.dismiss()
            val targetTier = if (status.tier == BillingManager.TIER_PRO_15) {
                BillingManager.TIER_VIP_30
            } else {
                BillingManager.TIER_PRO_15
            }
            BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity), targetTier)
        }

        btnClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}
