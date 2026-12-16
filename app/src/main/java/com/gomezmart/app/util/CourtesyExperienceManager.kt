package com.gomezmart.app.util

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.MainActivity
import com.gomezmart.app.R
import com.gomezmart.app.dialog.AiCreditsStoreSheet
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Orquestador del panel "Mi Plan y Uso de Beneficios" (para Cortesías y Suscripciones Pagadas)
 * y de la celebración emocional de primera vez con Nexi:
 * - Separa claramente la duración fija otorgada (p. ej. 30 días, nunca baja) de los días restantes.
 * - Muestra uso real en vivo: Almacenamiento en la Nube, Copiloto Nexi IA hoy y Créditos IA.
 * - Unifica nombres oficiales: Plan Profesional y Plan Empresarial.
 */
object CourtesyExperienceManager {

    const val ACTION_COURTESY_GRANTED = "com.gomezmart.app.COURTESY_GRANTED"
    private const val KEY_LAST_CELEBRATED = "last_celebrated_courtesy_key"
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val HOURS_48_MS = 48L * 60L * 60L * 1000L

    private var activeDialogRef: WeakReference<Dialog>? = null
    private var lastSyncedKey: String? = null

    data class CourtesyTimeInfo(
        val isActive: Boolean,
        val remainingMs: Long,
        val daysLeft: Int,
        val hoursLeft: Int,
        val isExpiringSoon: Boolean,
        val formattedExpiryDate: String,
        val progressPercent: Int,
        /** Duración original otorgada en días (fija, nunca baja mientras avanza el tiempo). */
        val totalGrantedDays: Int = 0,
        /** Días transcurridos desde el otorgamiento. */
        val elapsedDays: Int = 0
    )

    data class ChecklistState(
        val hasBackup: Boolean,
        val hasNexiQuery: Boolean,
        val hasStoreOrCatalog: Boolean
    ) {
        val completedCount: Int
            get() = listOf(hasBackup, hasNexiQuery, hasStoreOrCatalog).count { it }
        val total: Int get() = 3
        val allCompleted: Boolean get() = completedCount == total
    }

    fun buildCourtesyKey(tier: String?, expiresAt: Long, grantedAt: Long): String {
        val cleanTier = tier?.trim()?.uppercase().orEmpty()
        if ((cleanTier != BillingManager.TIER_PRO_15 && cleanTier != BillingManager.TIER_VIP_30) || expiresAt <= 0L) {
            return ""
        }
        return "${cleanTier}_${expiresAt}_${grantedAt}"
    }

    fun getCurrentCourtesyKey(context: Context): String {
        val tier = BillingManager.getActiveCourtesyTier(context) ?: return ""
        val exp = BillingManager.getCourtesyExpiresAt(context)
        val grantedAt = BillingManager.getCourtesyGrantedAt(context)
        return buildCourtesyKey(tier, exp, grantedAt)
    }

    fun shouldAutoCelebrate(
        tier: String?,
        expiresAt: Long,
        grantedAt: Long,
        lastCelebratedKey: String?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanTier = tier?.trim()?.uppercase().orEmpty()
        if ((cleanTier != BillingManager.TIER_PRO_15 && cleanTier != BillingManager.TIER_VIP_30) || expiresAt <= nowMs) {
            return false
        }
        val key = buildCourtesyKey(cleanTier, expiresAt, grantedAt)
        if (key.isBlank()) return false
        return lastCelebratedKey.orEmpty() != key
    }

    fun shouldAutoCelebrate(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val tier = BillingManager.getActiveCourtesyTier(context)
        val exp = BillingManager.getCourtesyExpiresAt(context)
        val grantedAt = BillingManager.getCourtesyGrantedAt(context)
        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        return shouldAutoCelebrate(
            tier = tier,
            expiresAt = exp,
            grantedAt = grantedAt,
            lastCelebratedKey = prefs.getString(KEY_LAST_CELEBRATED, ""),
            nowMs = nowMs
        )
    }

    fun markCurrentCourtesyCelebrated(context: Context) {
        val key = getCurrentCourtesyKey(context)
        if (key.isBlank()) return
        context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_CELEBRATED, key)
            .apply()
    }

    fun computeTimeRemaining(
        expiresAt: Long,
        grantedAt: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): CourtesyTimeInfo {
        if (expiresAt <= nowMs) {
            return CourtesyTimeInfo(
                isActive = false,
                remainingMs = 0L,
                daysLeft = 0,
                hoursLeft = 0,
                isExpiringSoon = false,
                formattedExpiryDate = "",
                progressPercent = 0,
                totalGrantedDays = 0,
                elapsedDays = 0
            )
        }
        val remaining = expiresAt - nowMs
        val days = ceil(remaining.toDouble() / DAY_MS.toDouble()).toInt().coerceAtLeast(1)
        val hours = ceil(remaining.toDouble() / (60.0 * 60.0 * 1000.0)).toInt().coerceAtLeast(1)
        val isExpiringSoon = remaining <= HOURS_48_MS
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale("es", "PE"))
        val formatted = sdf.format(Date(expiresAt))

        val hasGrantedAt = grantedAt in 1L until expiresAt
        val totalGrantedDays = if (hasGrantedAt) {
            ((expiresAt - grantedAt).toDouble() / DAY_MS.toDouble()).roundToInt().coerceAtLeast(days)
        } else {
            0
        }
        val elapsedDays = if (totalGrantedDays > 0) {
            (totalGrantedDays - days).coerceIn(0, totalGrantedDays)
        } else {
            0
        }

        val totalSpan = if (hasGrantedAt) {
            (expiresAt - grantedAt).coerceAtLeast(DAY_MS)
        } else {
            maxOf(remaining, 7L * DAY_MS)
        }
        val pct = ((remaining.toDouble() / totalSpan.toDouble()) * 100.0).toInt().coerceIn(5, 100)

        return CourtesyTimeInfo(
            isActive = true,
            remainingMs = remaining,
            daysLeft = days,
            hoursLeft = hours,
            isExpiringSoon = isExpiringSoon,
            formattedExpiryDate = formatted,
            progressPercent = pct,
            totalGrantedDays = totalGrantedDays,
            elapsedDays = elapsedDays
        )
    }

    fun resolveDedicationMessage(
        tier: String,
        reason: String,
        customMessage: String
    ): String {
        val trimmed = customMessage.trim()
        if (trimmed.isNotEmpty()) return trimmed

        val isVip = tier == BillingManager.TIER_VIP_30
        val planName = if (isVip) "Plan Empresarial VIP" else "Plan Profesional"
        return when (reason.trim().uppercase()) {
            "WELCOME" -> tr(R.string.c_bienvenido_a_la_familia_gomezmart_te, planName)
            "LOYAL_CLIENT" -> tr(R.string.c_gracias_por_tu_confianza_y_constancia, planName)
            "SUPPORT" -> tr(R.string.c_queremos_que_sigas_operando_sin_limites, planName)
            "VIP_LAUNCH" -> tr(R.string.c_fuiste_seleccionado_para_probar_nuestra, planName)
            else -> tr(R.string.c_preparamos_este_regalo_especial_del_para, planName)
        }
    }

    fun formatCompactCountdownBadge(context: Context): String {
        val tier = BillingManager.getActiveCourtesyTier(context) ?: return ""
        val time = computeTimeRemaining(
            BillingManager.getCourtesyExpiresAt(context),
            BillingManager.getCourtesyGrantedAt(context)
        )
        if (!time.isActive) return ""
        val daysSuffix = if (time.remainingMs < DAY_MS) "${time.hoursLeft}h" else "${time.daysLeft}d"
        return if (tier == BillingManager.TIER_VIP_30) {
            tr(R.string.c_cortesia_2, daysSuffix)
        } else {
            tr(R.string.c_pro_cortesia, daysSuffix)
        }
    }

    /**
     * Se invoca tras sincronizar `users/{uid}` desde BaseActivity.
     * Emite un broadcast local para refrescar tarjetas y botones, y si detecta una cortesía nueva
     * en una actividad principal, dispara la celebración con Nexi.
     */
    fun onCourtesySynced(activity: FragmentActivity) {
        val currentKey = getCurrentCourtesyKey(activity)
        if (currentKey != lastSyncedKey) {
            lastSyncedKey = currentKey
            try {
                activity.sendBroadcast(Intent(ACTION_COURTESY_GRANTED).setPackage(activity.packageName))
            } catch (_: Exception) {}
        }
        maybeShowPendingCelebration(activity, forceOpen = false)
    }

    fun maybeShowPendingCelebration(activity: FragmentActivity, forceOpen: Boolean = false) {
        if (activity.isFinishing || activity.isDestroyed) return
        if ((activity as? BaseActivity)?.isGuestUser() == true) return
        if (!BillingManager.hasActiveCourtesyPlan(activity)) {
            if (forceOpen) {
                val activeTier = BillingManager.getActiveTier(activity)
                if (activeTier != BillingManager.TIER_FREE) {
                    showActivePlanDashboardSheet(activity, billingManager = null, isFirstCelebration = false)
                } else {
                    BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity))
                }
            }
            return
        }
        val shouldCelebrate = forceOpen || shouldAutoCelebrate(activity)
        if (!shouldCelebrate) return

        val existing = activeDialogRef?.get()
        if (existing?.isShowing == true) return

        showActivePlanDashboardSheet(
            activity = activity,
            billingManager = null,
            isFirstCelebration = shouldAutoCelebrate(activity)
        )
    }

    /**
     * Compatibilidad con todos los llamadores existentes: delega al nuevo BottomSheet unificado.
     */
    fun showCourtesyExperienceDialog(
        activity: FragmentActivity,
        isFirstCelebration: Boolean = false
    ) {
        showActivePlanDashboardSheet(
            activity = activity,
            billingManager = null,
            isFirstCelebration = isFirstCelebration
        )
    }

    /**
     * BottomSheet moderno "Mi Plan y Uso de Beneficios" para Cortesías y Suscripciones Pagadas.
     * Si el usuario está en Plan Gratuito, abre directamente el selector de planes.
     */
    fun showActivePlanDashboardSheet(
        activity: FragmentActivity,
        billingManager: BillingManager? = null,
        isFirstCelebration: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val hasCourtesy = BillingManager.hasActiveCourtesyPlan(activity)
        val tier = if (hasCourtesy) {
            BillingManager.getActiveCourtesyTier(activity) ?: BillingManager.getActiveTier(activity)
        } else {
            BillingManager.getActiveTier(activity)
        }

        if (tier == BillingManager.TIER_FREE) {
            BillingManager.showSubscriptionBottomSheet(activity, billingManager ?: BillingManager(activity))
            return
        }

        val timeInfo = if (hasCourtesy) {
            computeTimeRemaining(
                expiresAt = BillingManager.getCourtesyExpiresAt(activity),
                grantedAt = BillingManager.getCourtesyGrantedAt(activity)
            )
        } else {
            null
        }
        if (hasCourtesy && (timeInfo == null || !timeInfo.isActive)) {
            BillingManager.showSubscriptionBottomSheet(activity, billingManager ?: BillingManager(activity))
            return
        }

        activeDialogRef?.get()?.let { if (it.isShowing) it.dismiss() }

        val sheetView = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_active_plan, null)
        val dialog = BottomSheetDialog(activity).apply {
            setContentView(sheetView)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
        }
        activeDialogRef = WeakReference(dialog)

        val isVip = tier == BillingManager.TIER_VIP_30
        val planName = if (isVip) "Plan Empresarial" else "Plan Profesional"
        val showCelebration = hasCourtesy && isFirstCelebration

        val accentColor = if (isVip) Color.parseColor("#D97706") else Color.parseColor("#2563EB")
        val accentDarkColor = if (isVip) Color.parseColor("#B45309") else Color.parseColor("#1D4ED8")
        val softTintBg = if (isVip) Color.parseColor("#FFFBEB") else Color.parseColor("#EFF6FF")
        val pillBg = if (isVip) Color.parseColor("#FEF3C7") else Color.parseColor("#DBEAFE")
        val emeraldBg = Color.parseColor("#ECFDF5")
        val emeraldDark = Color.parseColor("#047857")

        val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val rawName = appPrefs.getString("user_full_name", "")?.trim().orEmpty()
        val firstName = rawName.substringBefore(" ").takeIf { it.isNotBlank() && !SessionManager.isPlaceholderName(it) }
        val grantedBy = BillingManager.getCourtesyGrantedBy(activity)

        // Referencias de vistas
        val headerCelebration = sheetView.findViewById<View>(R.id.layoutPlanHeaderCelebration)
        val headerDashboard = sheetView.findViewById<View>(R.id.layoutPlanHeaderDashboard)
        val btnCloseCelebration = sheetView.findViewById<ImageButton>(R.id.btnClosePlanCelebration)
        val btnCloseDashboard = sheetView.findViewById<ImageButton>(R.id.btnClosePlanDashboard)
        val confetti = sheetView.findViewById<ConfettiBurstView>(R.id.confettiActivePlanView)

        val cardCelebrationPill = sheetView.findViewById<MaterialCardView>(R.id.cardPlanCelebrationPill)
        val tvCelebrationPill = sheetView.findViewById<TextView>(R.id.tvPlanCelebrationPill)
        val stageCelebration = sheetView.findViewById<View>(R.id.layoutNexiCelebrationStage)
        val nexiCelebrationAvatar = sheetView.findViewById<NexiAvatarView>(R.id.nexiCelebrationAvatar)
        val tvCelebrationTitle = sheetView.findViewById<TextView>(R.id.tvPlanCelebrationTitle)
        val tvCelebrationSub = sheetView.findViewById<TextView>(R.id.tvPlanCelebrationSubtitle)

        val stageCompact = sheetView.findViewById<View>(R.id.layoutNexiCompactStage)
        val nexiCompactAvatar = sheetView.findViewById<NexiAvatarView>(R.id.nexiCompactAvatar)
        val tvDashboardBadge = sheetView.findViewById<TextView>(R.id.tvPlanDashboardBadge)
        val tvDashboardTitle = sheetView.findViewById<TextView>(R.id.tvPlanDashboardTitle)
        val tvDashboardSub = sheetView.findViewById<TextView>(R.id.tvPlanDashboardSub)

        val tvValidityLabel = sheetView.findViewById<TextView>(R.id.tvPlanValidityLabel)
        val tvValidityRatio = sheetView.findViewById<TextView>(R.id.tvPlanValidityRatio)
        val tvValidityHero = sheetView.findViewById<TextView>(R.id.tvPlanValidityHero)
        val pbValidity = sheetView.findViewById<LinearProgressIndicator>(R.id.pbPlanValidity)
        val tvValidityFooter = sheetView.findViewById<TextView>(R.id.tvPlanValidityFooter)

        val cardExpiringSoon = sheetView.findViewById<MaterialCardView>(R.id.cardPlanExpiringSoon)
        val tvExpiringTitle = sheetView.findViewById<TextView>(R.id.tvPlanExpiringTitle)
        val tvExpiringStats = sheetView.findViewById<TextView>(R.id.tvPlanExpiringStats)

        val cardUsageCloud = sheetView.findViewById<MaterialCardView>(R.id.cardUsageCloud)
        val tvUsageCloudValue = sheetView.findViewById<TextView>(R.id.tvUsageCloudValue)
        val pbUsageCloud = sheetView.findViewById<LinearProgressIndicator>(R.id.pbUsageCloud)
        val tvUsageCloudSub = sheetView.findViewById<TextView>(R.id.tvUsageCloudSub)

        val cardUsageNexi = sheetView.findViewById<MaterialCardView>(R.id.cardUsageNexi)
        val tvUsageNexiValue = sheetView.findViewById<TextView>(R.id.tvUsageNexiValue)
        val pbUsageNexi = sheetView.findViewById<LinearProgressIndicator>(R.id.pbUsageNexi)
        val tvUsageNexiSub = sheetView.findViewById<TextView>(R.id.tvUsageNexiSub)

        val cardUsageCredits = sheetView.findViewById<MaterialCardView>(R.id.cardUsageAiCredits)
        val tvUsageCreditsValue = sheetView.findViewById<TextView>(R.id.tvUsageCreditsValue)
        val tvUsageCreditsSub = sheetView.findViewById<TextView>(R.id.tvUsageCreditsSub)

        val chipGroupPerks = sheetView.findViewById<ChipGroup>(R.id.chipGroupActivePlanPerks)
        val cardDedication = sheetView.findViewById<MaterialCardView>(R.id.cardPlanDedication)
        val viewDedicationAccent = sheetView.findViewById<View>(R.id.viewPlanDedicationAccent)
        val tvDedication = sheetView.findViewById<TextView>(R.id.tvPlanDedication)

        val btnPrimary = sheetView.findViewById<MaterialButton>(R.id.btnActivePlanPrimary)
        val tvSecondary = sheetView.findViewById<TextView>(R.id.tvActivePlanSecondary)

        val activeNexiAvatar: NexiAvatarView

        // 1. Cabecera según modo (Celebración 1ª vez vs Panel de Control)
        val grantedDays = timeInfo?.totalGrantedDays ?: 0
        val grantedDaysText = if (grantedDays > 0) {
            "$grantedDays día${if (grantedDays == 1) "" else "s"}"
        } else {
            ""
        }

        if (showCelebration) {
            headerCelebration.visibility = View.VISIBLE
            headerDashboard.visibility = View.GONE
            activeNexiAvatar = nexiCelebrationAvatar

            stageCelebration.setBackgroundResource(if (isVip) R.drawable.bg_nexi_stage_glow_vip else R.drawable.bg_nexi_stage_glow)
            cardCelebrationPill.setCardBackgroundColor(pillBg)
            tvCelebrationPill.setTextColor(accentDarkColor)
            tvCelebrationPill.text = buildString {
                append(if (isVip) tr(R.string.c_cortesia_empresarial) else tr(R.string.c_cortesia_profesional))
                if (grantedDaysText.isNotEmpty()) append(" · $grantedDaysText")
            }
            tvCelebrationTitle.text = if (firstName != null) tr(R.string.c_felicidades, firstName) else tr(R.string.c_tienes_un_regalo)
            tvCelebrationSub.text = if (grantedDaysText.isNotEmpty()) {
                tr(R.string.c_te_regalo_de, grantedBy, grantedDaysText, planName)
            } else {
                tr(R.string.c_te_regalo, grantedBy, planName)
            }
        } else {
            headerCelebration.visibility = View.GONE
            headerDashboard.visibility = View.VISIBLE
            activeNexiAvatar = nexiCompactAvatar

            stageCompact.setBackgroundResource(if (isVip) R.drawable.bg_nexi_stage_glow_vip else R.drawable.bg_nexi_stage_glow)
            tvDashboardTitle.text = planName
            tvDashboardBadge.backgroundTintList = ColorStateList.valueOf(if (hasCourtesy) pillBg else emeraldBg)
            tvDashboardBadge.setTextColor(if (hasCourtesy) accentDarkColor else emeraldDark)
            tvDashboardBadge.text = when {
                hasCourtesy && isVip -> tr(R.string.c_cortesia_activa)
                hasCourtesy -> tr(R.string.c_cortesia_activa_2)
                isVip -> tr(R.string.c_suscripcion_activa)
                else -> tr(R.string.c_suscripcion_activa_2)
            }
            tvDashboardSub.text = when {
                hasCourtesy && grantedDaysText.isNotEmpty() ->
                    tr(R.string.c_regalo_de_otorgados, grantedBy, grantedDaysText)
                hasCourtesy ->
                    tr(R.string.c_regalo_especial_de, grantedBy)
                else ->
                    tr(R.string.c_suscripcion_mensual_activa_google_play)
            }
        }

        // 2. Vigencia / Estado del plan
        if (hasCourtesy && timeInfo != null) {
            tvValidityLabel.text = tr(R.string.c_vigencia_de_tu_regalo)
            val remainingHero = if (timeInfo.remainingMs < DAY_MS) {
                "${timeInfo.hoursLeft} hora${if (timeInfo.hoursLeft == 1) "" else "s"} restante${if (timeInfo.hoursLeft == 1) "" else "s"}"
            } else {
                tr(R.string.c_dia_restante, timeInfo.daysLeft, if (timeInfo.daysLeft == 1) "" else "s", if (timeInfo.daysLeft == 1) "" else "s")
            }
            tvValidityHero.text = remainingHero
            tvValidityHero.setTextColor(if (timeInfo.isExpiringSoon) ContextCompat.getColor(activity, R.color.amber_700) else accentDarkColor)

            if (grantedDays > 0) {
                tvValidityRatio.visibility = View.VISIBLE
                tvValidityRatio.text = tr(R.string.c_de_dias, timeInfo.daysLeft, grantedDays)
                tvValidityRatio.backgroundTintList = ColorStateList.valueOf(pillBg)
                tvValidityRatio.setTextColor(accentDarkColor)
            } else {
                tvValidityRatio.visibility = View.GONE
            }

            pbValidity.visibility = View.VISIBLE
            pbValidity.progress = timeInfo.progressPercent
            pbValidity.setIndicatorColor(if (timeInfo.isExpiringSoon) ContextCompat.getColor(activity, R.color.amber_600) else accentColor)
            pbValidity.trackColor = pillBg
            tvValidityFooter.text = tr(R.string.c_activo_hasta_el, timeInfo.formattedExpiryDate)
        } else {
            tvValidityLabel.text = tr(R.string.c_estado_de_tu_suscripcion)
            tvValidityRatio.visibility = View.VISIBLE
            tvValidityRatio.text = tr(R.string.c_activo_3)
            tvValidityRatio.backgroundTintList = ColorStateList.valueOf(emeraldBg)
            tvValidityRatio.setTextColor(emeraldDark)
            tvValidityHero.text = tr(R.string.c_vigente, planName)
            tvValidityHero.setTextColor(accentDarkColor)
            pbValidity.visibility = View.GONE
            tvValidityFooter.text = tr(R.string.c_facturacion_mensual_gestionada_de_forma)
        }

        // 3. Uso en vivo: Almacenamiento en la Nube
        val limitMb = BillingManager.getCloudLimitMb(tier)
        val limitLabel = if (limitMb >= 1000) "1.5 GB" else "$limitMb MB"
        val limitBytes = BillingManager.getCloudLimitBytes(tier).coerceAtLeast(1L)

        fun renderCloudUsage(commercialBytes: Long) {
            val backupBytes = appPrefs.getLong("chat_backup_bytes", 0L).coerceAtLeast(0L)
            val totalUsed = (commercialBytes.coerceAtLeast(0L) + backupBytes)
            val usedStr = ChatMediaStorageHelper.formatSize(totalUsed)
            val pct = ((totalUsed.toDouble() / limitBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            val displayPct = if (totalUsed > 0L) pct.coerceAtLeast(2) else 0

            tvUsageCloudValue.text = "$usedStr / $limitLabel"
            pbUsageCloud.progress = displayPct
            val barColor = if (pct >= 80) ContextCompat.getColor(activity, R.color.amber_600) else accentColor
            pbUsageCloud.setIndicatorColor(barColor)
            pbUsageCloud.trackColor = Color.parseColor("#E2E8F0")

            val pctText = if (totalUsed > 0L && pct == 0) "<1%" else "$pct%"
            tvUsageCloudSub.text = if (pct >= 80) {
                tr(R.string.c_usado_considera_ampliar_tu_nube_o, pctText)
            } else {
                tr(R.string.c_usado_fotos_de_catalogo_y_respaldo, pctText)
            }
        }

        val cachedCloudBytes = BillingManager.getUsedCloudBytes(activity)
        renderCloudUsage(cachedCloudBytes)

        // Actualizar bytes reales desde Firestore sin bloquear
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (!uid.isNullOrEmpty()) {
            FirebaseFirestore.getInstance().collection("users").document(uid).get()
                .addOnSuccessListener { snap ->
                    if (!dialog.isShowing || snap == null || !snap.exists()) return@addOnSuccessListener
                    val freshBytes = snap.getLong("cloud_storage_commercial_bytes") ?: cachedCloudBytes
                    appPrefs.edit().putLong("cloud_storage_commercial_bytes", freshBytes).apply()
                    renderCloudUsage(freshBytes)
                }
        }

        cardUsageCloud.setOnClickListener {
            dialog.dismiss()
            ChatBackupBottomSheetHelper.show(activity)
        }

        // 4. Uso en vivo: Copiloto Nexi IA hoy
        val nexiStatus = NexiQuotaManager.getQuotaStatus(activity)
        val nexiLimit = nexiStatus.limit.coerceAtLeast(1)
        val nexiUsed = nexiStatus.usedToday.coerceAtLeast(0)
        val nexiPct = ((nexiUsed.toDouble() / nexiLimit.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        tvUsageNexiValue.text = tr(R.string.c_usadas, nexiUsed, nexiLimit)
        pbUsageNexi.progress = nexiPct
        pbUsageNexi.setIndicatorColor(if (nexiStatus.remaining == 0) ContextCompat.getColor(activity, R.color.amber_600) else accentColor)
        pbUsageNexi.trackColor = Color.parseColor("#E2E8F0")
        tvUsageNexiSub.text = if (nexiStatus.remaining > 0) {
            tr(R.string.c_consultas_disponibles_hoy_toca_para_habl, nexiStatus.remaining)
        } else {
            tr(R.string.c_cuota_de_hoy_completada_se_renueva)
        }
        cardUsageNexi.setOnClickListener {
            dialog.dismiss()
            if (activity is MainActivity) {
                NexiHotelBottomSheetDialog().show(activity.supportFragmentManager, "NexiActivePlanShortcut")
            } else {
                val dm = com.gomezmart.app.utils.DynamicModuleManager(activity)
                if (dm.hasAnyModuleInstalled()) {
                    activity.startActivity(Intent(activity, MainActivity::class.java))
                } else {
                    activity.startActivity(Intent(activity, com.gomezmart.app.DownloadedModulesActivity::class.java))
                }
            }
        }

        // 5. Uso en vivo: Créditos IA (billetera en tiempo real)
        fun renderCreditsWallet(w: AiCreditsManager.Wallet) {
            tvUsageCreditsValue.text = tr(R.string.c_credito_2, w.total, if (w.total == 1) "" else "s")
            val products = w.productsEquivalent
            // La cortesía no incluye créditos IA mensuales (solo prueba gratis o recargas).
            tvUsageCreditsSub.text = if (hasCourtesy) {
                tr(R.string.c_comprados_prod_la_cortesia_no_incluye, w.purchasedCredits, products)
            } else {
                tr(R.string.c_del_plan_mes_comprados_prod, w.planCredits, BillingManager.getMonthlyAiCredits(tier), w.purchasedCredits, products)
            }
        }
        renderCreditsWallet(AiCreditsManager.cachedWallet(activity) ?: AiCreditsManager.Wallet(0, 0))
        val walletReg = AiCreditsManager.listenWallet(activity) { w ->
            if (dialog.isShowing) renderCreditsWallet(w)
        }
        cardUsageCredits.setOnClickListener {
            dialog.dismiss()
            AiCreditsStoreSheet.show(activity, billingManager)
        }

        // 6. Chips limpios de beneficios incluidos
        chipGroupPerks.removeAllViews()
        val perks = if (isVip) {
            listOf(
                "👑 Aro dorado",
                tr(R.string.c_etiquetas_de_urgencia),
                tr(R.string.c_elegible_verificacion),
                tr(R.string.c_panel_conversion),
                tr(R.string.c_comprobantes_con_logo)
            )
        } else {
            listOf(
                "🛡️ Aro azul Profesional",
                tr(R.string.c_elegible_verificacion),
                "🎨 Tienda personalizada",
                tr(R.string.c_comprobantes_con_logo),
                tr(R.string.c_metricas_de_visitas)
            )
        }
        perks.forEach { label ->
            val chip = Chip(activity).apply {
                text = label
                isClickable = false
                isCheckable = false
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(activity, R.color.slate_700))
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.slate_50))
                chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.slate_200))
                chipStrokeWidth = 1f * activity.resources.displayMetrics.density
                chipMinHeight = 30f * activity.resources.displayMetrics.density
                setEnsureMinTouchTargetSize(false)
            }
            chipGroupPerks.addView(chip)
        }

        // 7. Dedicatoria (solo cortesías)
        if (hasCourtesy) {
            cardDedication.visibility = View.VISIBLE
            cardDedication.setCardBackgroundColor(softTintBg)
            viewDedicationAccent.setBackgroundColor(accentColor)
            val dedication = resolveDedicationMessage(
                tier = tier,
                reason = BillingManager.getCourtesyReason(activity),
                customMessage = BillingManager.getCourtesyMessage(activity)
            )
            tvDedication.text = "“$dedication” — $grantedBy"
        } else {
            cardDedication.visibility = View.GONE
        }

        // 8. Aviso amigable si vence en <= 48 horas
        if (hasCourtesy && timeInfo != null && timeInfo.isExpiringSoon) {
            cardExpiringSoon.visibility = View.VISIBLE
            val backupBytes = appPrefs.getLong("chat_backup_bytes", 0L)
            val cloudStr = ChatMediaStorageHelper.formatSize(cachedCloudBytes.coerceAtLeast(backupBytes))
            val nexiQueries = NexiQuotaManager.getTotalLifetimeQueries(activity)
            tvExpiringTitle.text = tr(R.string.c_tu_regalo_vence_en_horas, timeInfo.hoursLeft)
            tvExpiringStats.text = tr(R.string.c_llevas_en_la_nube_y_consultas, cloudStr, nexiQueries)
        } else {
            cardExpiringSoon.visibility = View.GONE
        }

        // 9. Botones de acción del pie
        val dismissAndMark = {
            if (hasCourtesy) {
                markCurrentCourtesyCelebrated(activity)
                try {
                    activity.sendBroadcast(Intent(ACTION_COURTESY_GRANTED).setPackage(activity.packageName))
                } catch (_: Exception) {}
                if (showCelebration) {
                    (activity as? MainActivity)?.getGlobalNexiCompanion()?.playCelebrationAnimation()
                    NexiFloatingCompanionHelper.getCompanion(activity)?.playCelebrationAnimation()
                }
            }
            dialog.dismiss()
        }

        btnPrimary.backgroundTintList = ColorStateList.valueOf(accentColor)
        tvSecondary.setTextColor(accentDarkColor)

        when {
            showCelebration -> {
                btnPrimary.text = tr(R.string.c_gracias_nexi_empezar_a_usarlo)
                btnPrimary.setOnClickListener { dismissAndMark() }
                tvSecondary.visibility = View.GONE
            }
            hasCourtesy && timeInfo?.isExpiringSoon == true -> {
                btnPrimary.text = tr(R.string.c_renovar_o_mantener_mi_plan)
                btnPrimary.setOnClickListener {
                    dismissAndMark()
                    BillingManager.showSubscriptionBottomSheet(activity, billingManager ?: BillingManager(activity), tier)
                }
                tvSecondary.visibility = View.VISIBLE
                tvSecondary.text = tr(R.string.c_ahora_no)
                tvSecondary.setOnClickListener { dismissAndMark() }
            }
            !isVip -> {
                btnPrimary.text = tr(R.string.c_subir_a_plan_empresarial_1_5)
                btnPrimary.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D97706"))
                btnPrimary.setOnClickListener {
                    dismissAndMark()
                    BillingManager.showSubscriptionBottomSheet(activity, billingManager ?: BillingManager(activity), BillingManager.TIER_VIP_30)
                }
                tvSecondary.visibility = View.VISIBLE
                tvSecondary.text = tr(R.string.c_cerrar)
                tvSecondary.setOnClickListener { dismissAndMark() }
            }
            else -> {
                btnPrimary.text = tr(R.string.c_listo)
                btnPrimary.setOnClickListener { dismissAndMark() }
                tvSecondary.visibility = View.VISIBLE
                tvSecondary.text = if (hasCourtesy) tr(R.string.c_ver_planes_para_renovar) else "Comparar planes"
                tvSecondary.setOnClickListener {
                    dismissAndMark()
                    BillingManager.showSubscriptionBottomSheet(activity, billingManager ?: BillingManager(activity), tier)
                }
            }
        }

        btnCloseCelebration.setOnClickListener { dismissAndMark() }
        btnCloseDashboard.setOnClickListener { dismissAndMark() }

        // 10. Animación viva e interactividad de Nexi
        activeNexiAvatar.setMood(
            if (isVip || hasCourtesy) NexiAvatarView.Mood.CROWN_CELEBRATION else NexiAvatarView.Mood.MONEY_HAPPY
        )
        activeNexiAvatar.startAnimationLoop()

        val celebrationJob = activity.lifecycleScope.launch {
            var toggle = false
            while (true) {
                kotlinx.coroutines.delay(4200L)
                if (!dialog.isShowing) break
                toggle = !toggle
                activeNexiAvatar.setMood(
                    if (toggle) NexiAvatarView.Mood.MONEY_HAPPY else NexiAvatarView.Mood.CROWN_CELEBRATION
                )
            }
        }

        activeNexiAvatar.setOnClickListener {
            activeNexiAvatar.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            activeNexiAvatar.setMood(NexiAvatarView.Mood.GIGGLE)
            activeNexiAvatar.animate()
                .scaleX(1.10f)
                .scaleY(1.10f)
                .setDuration(140L)
                .withEndAction {
                    activeNexiAvatar.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.8f))
                        .start()
                }
                .start()
            confetti.startBurst()
            activeNexiAvatar.postDelayed({
                if (dialog.isShowing) {
                    activeNexiAvatar.setMood(NexiAvatarView.Mood.CROWN_CELEBRATION)
                }
            }, 1200L)
        }

        dialog.setOnDismissListener {
            celebrationJob.cancel()
            confetti.stop()
            activeNexiAvatar.stopAnimationLoop()
            walletReg?.remove()
            if (hasCourtesy) markCurrentCourtesyCelebrated(activity)
            if (activeDialogRef?.get() === dialog) {
                activeDialogRef = null
            }
        }

        dialog.show()

        if (showCelebration) {
            sheetView.post {
                activeNexiAvatar.scaleX = 0.72f
                activeNexiAvatar.scaleY = 0.72f
                activeNexiAvatar.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(420L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                    .start()

                confetti.startBurst()
                val hapticFlag = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
                sheetView.performHapticFeedback(hapticFlag)
                // Momento especial: regalo Pro/VIP. Sonido de celebración de la marca.
                AppSounds.play(activity, AppSounds.Sound.CELEBRACION)
            }
        }
    }
}
