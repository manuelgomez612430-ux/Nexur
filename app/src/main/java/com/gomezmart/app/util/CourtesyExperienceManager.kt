package com.gomezmart.app.util

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.MainActivity
import com.gomezmart.app.R
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

/**
 * Orquestador de la experiencia emocional y visual de Cortesías Pro/VIP con Nexi:
 * - Celebra automáticamente 1 vez cada nuevo otorgamiento o extensión de cortesía.
 * - Anima a Nexi con coronita, confeti, frases personalizadas y reacción táctil.
 * - Evalúa el checklist interactivo ("Aprovecha tu cortesía") y avisa con calidez en las últimas 48 horas.
 */
object CourtesyExperienceManager {

    const val ACTION_COURTESY_GRANTED = "com.gomezmart.app.COURTESY_GRANTED"
    private const val KEY_LAST_CELEBRATED = "last_celebrated_courtesy_key"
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
        val progressPercent: Int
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
                progressPercent = 0
            )
        }
        val remaining = expiresAt - nowMs
        val days = ceil(remaining.toDouble() / (24.0 * 60.0 * 60.0 * 1000.0)).toInt().coerceAtLeast(1)
        val hours = ceil(remaining.toDouble() / (60.0 * 60.0 * 1000.0)).toInt().coerceAtLeast(1)
        val isExpiringSoon = remaining <= HOURS_48_MS
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale("es", "PE"))
        val formatted = sdf.format(Date(expiresAt))

        val totalSpan = if (grantedAt in 1L until expiresAt) {
            (expiresAt - grantedAt).coerceAtLeast(24L * 60L * 60L * 1000L)
        } else {
            maxOf(remaining, 7L * 24L * 60L * 60L * 1000L)
        }
        val pct = ((remaining.toDouble() / totalSpan.toDouble()) * 100.0).toInt().coerceIn(8, 100)

        return CourtesyTimeInfo(
            isActive = true,
            remainingMs = remaining,
            daysLeft = days,
            hoursLeft = hours,
            isExpiringSoon = isExpiringSoon,
            formattedExpiryDate = formatted,
            progressPercent = pct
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
            "WELCOME" -> "¡Bienvenido a la familia GoMezMart! Te regalamos el $planName para impulsar tu negocio desde hoy."
            "LOYAL_CLIENT" -> "Gracias por tu confianza y constancia. Disfruta estos días de $planName como premio especial."
            "SUPPORT" -> "Queremos que sigas operando sin límites: activamos el $planName de cortesía en tu cuenta."
            "VIP_LAUNCH" -> "Fuiste seleccionado para probar nuestra experiencia $planName completa con Nexi IA."
            else -> "Preparamos este regalo especial del $planName para que explores todas las herramientas pro sin costo."
        }
    }

    fun formatCompactCountdownBadge(context: Context): String {
        val tier = BillingManager.getActiveCourtesyTier(context) ?: return ""
        val time = computeTimeRemaining(
            BillingManager.getCourtesyExpiresAt(context),
            BillingManager.getCourtesyGrantedAt(context)
        )
        if (!time.isActive) return ""
        val daysSuffix = if (time.remainingMs < 24L * 60L * 60L * 1000L) "${time.hoursLeft}h" else "${time.daysLeft}d"
        return if (tier == BillingManager.TIER_VIP_30) {
            "👑 VIP Cortesía · $daysSuffix"
        } else {
            "🎁 Pro Cortesía · $daysSuffix"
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
                BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity))
            }
            return
        }
        val shouldCelebrate = forceOpen || shouldAutoCelebrate(activity)
        if (!shouldCelebrate) return

        val existing = activeDialogRef?.get()
        if (existing?.isShowing == true) return

        showCourtesyExperienceDialog(
            activity = activity,
            isFirstCelebration = shouldAutoCelebrate(activity)
        )
    }

    fun showCourtesyExperienceDialog(
        activity: FragmentActivity,
        isFirstCelebration: Boolean = false
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val tier = BillingManager.getActiveCourtesyTier(activity) ?: return
        val expiresAt = BillingManager.getCourtesyExpiresAt(activity)
        val grantedAt = BillingManager.getCourtesyGrantedAt(activity)
        val timeInfo = computeTimeRemaining(expiresAt, grantedAt)
        if (!timeInfo.isActive) return

        activeDialogRef?.get()?.let { if (it.isShowing) it.dismiss() }

        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_courtesy_celebration, null)
        val dialog = Dialog(activity).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(dialogView)
            setCancelable(true)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        activeDialogRef = WeakReference(dialog)

        val isVip = tier == BillingManager.TIER_VIP_30
        val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val rawName = appPrefs.getString("user_full_name", "")?.trim().orEmpty()
        val firstName = rawName.substringBefore(" ").takeIf { it.isNotBlank() && !SessionManager.isPlaceholderName(it) }

        val layoutHeader = dialogView.findViewById<View>(R.id.layoutCourtesyHeader)
        val btnClose = dialogView.findViewById<TextView>(R.id.btnCloseCourtesy)
        val cardPill = dialogView.findViewById<MaterialCardView>(R.id.cardCourtesyHeaderPill)
        val tvPill = dialogView.findViewById<TextView>(R.id.tvCourtesyHeaderPill)
        val layoutNexiStage = dialogView.findViewById<View>(R.id.layoutCourtesyNexiStage)
        val nexiAvatar = dialogView.findViewById<NexiAvatarView>(R.id.nexiCourtesyAvatar)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvCourtesyTitle)
        val tvSubtitle = dialogView.findViewById<TextView>(R.id.tvCourtesySubtitle)
        val confetti = dialogView.findViewById<ConfettiBurstView>(R.id.confettiCourtesyView)

        val cardDedication = dialogView.findViewById<MaterialCardView>(R.id.cardCourtesyDedication)
        val viewDedicationAccent = dialogView.findViewById<View>(R.id.viewDedicationAccent)
        val tvDedication = dialogView.findViewById<TextView>(R.id.tvCourtesyDedication)

        val tvBenefitCloudValue = dialogView.findViewById<TextView>(R.id.tvBenefitCloudValue)
        val tvBenefitNexiValue = dialogView.findViewById<TextView>(R.id.tvBenefitNexiValue)
        val tvBenefitBadgeEmoji = dialogView.findViewById<TextView>(R.id.tvBenefitBadgeEmoji)
        val tvBenefitBadgeValue = dialogView.findViewById<TextView>(R.id.tvBenefitBadgeValue)
        val tvBenefitBadgeLabel = dialogView.findViewById<TextView>(R.id.tvBenefitBadgeLabel)

        val tvCountdown = dialogView.findViewById<TextView>(R.id.tvCourtesyCountdown)
        val tvDaysChip = dialogView.findViewById<TextView>(R.id.tvCourtesyDaysChip)
        val pbTimeRemaining = dialogView.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.pbCourtesyTimeRemaining)

        val cardExpiring = dialogView.findViewById<MaterialCardView>(R.id.cardCourtesyExpiringSoon)
        val tvExpiringTitle = dialogView.findViewById<TextView>(R.id.tvCourtesyExpiringTitle)
        val tvExpiringStats = dialogView.findViewById<TextView>(R.id.tvCourtesyExpiringStats)

        val cardNextStep = dialogView.findViewById<MaterialCardView>(R.id.cardCourtesyNextStep)
        val tvNextStepIcon = dialogView.findViewById<TextView>(R.id.tvNextStepIcon)
        val tvNextStepTitle = dialogView.findViewById<TextView>(R.id.tvNextStepTitle)
        val tvNextStepSub = dialogView.findViewById<TextView>(R.id.tvNextStepSub)
        val tvNextStepArrow = dialogView.findViewById<TextView>(R.id.tvNextStepArrow)

        val btnClaim = dialogView.findViewById<MaterialButton>(R.id.btnCourtesyClaimOrClose)
        val tvSecondaryLink = dialogView.findViewById<TextView>(R.id.tvCourtesySecondaryLink)

        // Paleta oficial: Azul nítido (Pro) o Dorado elegante (Premium)
        val accentColor = if (isVip) Color.parseColor("#D97706") else Color.parseColor("#2563EB")
        val accentDarkColor = if (isVip) Color.parseColor("#B45309") else Color.parseColor("#1D4ED8")
        val softTintBg = if (isVip) Color.parseColor("#FFFBEB") else Color.parseColor("#EFF6FF")
        val pillBg = if (isVip) Color.parseColor("#FEF3C7") else Color.parseColor("#DBEAFE")

        layoutHeader.setBackgroundResource(if (isVip) R.drawable.bg_courtesy_header_vip else R.drawable.bg_courtesy_header_pro)
        layoutNexiStage.setBackgroundResource(if (isVip) R.drawable.bg_nexi_stage_glow_vip else R.drawable.bg_nexi_stage_glow)
        cardPill.setCardBackgroundColor(pillBg)
        tvPill.setTextColor(accentDarkColor)
        cardDedication.setCardBackgroundColor(softTintBg)
        viewDedicationAccent.setBackgroundColor(accentColor)
        btnClaim.backgroundTintList = ColorStateList.valueOf(accentColor)
        tvSecondaryLink.setTextColor(accentDarkColor)
        cardNextStep.setCardBackgroundColor(softTintBg)
        tvNextStepArrow.setTextColor(accentDarkColor)

        val grantedBy = BillingManager.getCourtesyGrantedBy(activity)
        val planShort = if (isVip) "Plan Premium" else "Plan Pro"
        val timeLabel = if (timeInfo.remainingMs < 24L * 60L * 60L * 1000L) {
            "${timeInfo.hoursLeft} h"
        } else {
            "${timeInfo.daysLeft} días"
        }

        tvPill.text = if (isVip) "👑 Cortesía Premium · $timeLabel" else "🎁 Cortesía Pro · $timeLabel"
        tvTitle.text = when {
            isFirstCelebration && firstName != null -> "¡Felicidades, $firstName!"
            isFirstCelebration -> "¡Tienes un regalo!"
            isVip -> "Tu Plan Premium está activo"
            else -> "Tu Plan Pro está activo"
        }

        val defaultSubtitle = "$grantedBy te regaló $timeLabel de $planShort"
        tvSubtitle.text = defaultSubtitle

        val dedication = resolveDedicationMessage(
            tier = tier,
            reason = BillingManager.getCourtesyReason(activity),
            customMessage = BillingManager.getCourtesyMessage(activity)
        )
        tvDedication.text = "“$dedication” — $grantedBy"

        // 3 mini-tarjetas de beneficios
        val storageText = if (isVip) "1.5 GB" else "250 MB"
        val nexiQuota = AppRemoteConfigGuard.getNexiDailyLimit(activity, tier)
        tvBenefitCloudValue.text = storageText
        tvBenefitNexiValue.text = "$nexiQuota / día"
        tvBenefitBadgeEmoji.text = if (isVip) "👑" else "⭐"
        tvBenefitBadgeValue.text = if (isVip) "Premium" else "PRO"
        tvBenefitBadgeLabel.text = if (isVip) "Aro dorado" else "Aro azul"

        // Vigencia compacta
        tvCountdown.text = "Activo hasta el ${timeInfo.formattedExpiryDate}"
        tvDaysChip.text = if (timeInfo.remainingMs < 24L * 60L * 60L * 1000L) {
            "${timeInfo.hoursLeft}h restantes"
        } else {
            "${timeInfo.daysLeft}d restantes"
        }
        val progressTint = if (timeInfo.isExpiringSoon) {
            ContextCompat.getColor(activity, R.color.amber_600)
        } else {
            accentColor
        }
        tvDaysChip.setTextColor(if (timeInfo.isExpiringSoon) ContextCompat.getColor(activity, R.color.amber_700) else accentDarkColor)
        pbTimeRemaining.progress = timeInfo.progressPercent
        pbTimeRemaining.setIndicatorColor(progressTint)
        pbTimeRemaining.trackColor = if (timeInfo.isExpiringSoon) Color.parseColor("#FEF3C7") else pillBg

        // Aviso amigable <= 48h
        if (timeInfo.isExpiringSoon) {
            cardExpiring.visibility = View.VISIBLE
            val backupBytes = appPrefs.getLong("chat_backup_bytes", 0L)
            val usedCloud = BillingManager.getUsedCloudBytes(activity).coerceAtLeast(backupBytes)
            val cloudStr = ChatMediaStorageHelper.formatSize(usedCloud)
            val nexiQueries = NexiQuotaManager.getTotalLifetimeQueries(activity)
            tvExpiringTitle.text = "⏳ Tu regalo vence en ${timeInfo.hoursLeft} horas"
            tvExpiringStats.text = "Tienes $cloudStr en la nube y $nexiQueries consultas con Nexi. Renueva cuando quieras para mantener tus beneficios."
            tvSecondaryLink.visibility = View.VISIBLE
            tvSecondaryLink.text = "💎 Renovar o ampliar mi plan"
            tvSecondaryLink.setOnClickListener {
                dialog.dismiss()
                BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity), tier)
            }
        } else {
            cardExpiring.visibility = View.GONE
            tvSecondaryLink.visibility = View.GONE
        }

        btnClaim.text = if (isFirstCelebration) "¡Gracias, Nexi! Disfrutar regalo" else "¡Seguir disfrutando!"

        // Nexi celebrando activamente (corona dorada + chispas sostenidas, sin volver a IDLE)
        nexiAvatar.setMood(NexiAvatarView.Mood.CROWN_CELEBRATION)
        nexiAvatar.startAnimationLoop()

        val celebrationJob = activity.lifecycleScope.launch {
            var toggle = false
            while (true) {
                kotlinx.coroutines.delay(4200L)
                if (!dialog.isShowing) break
                toggle = !toggle
                nexiAvatar.setMood(
                    if (toggle) NexiAvatarView.Mood.MONEY_HAPPY else NexiAvatarView.Mood.CROWN_CELEBRATION
                )
            }
        }

        val playfulPhrases = listOf(
            "¡Jaja, qué cosquillas! ¡Disfruta tu $planShort! 🎉",
            "¡Tienes $nexiQuota consultas al día conmigo! Pregúntame lo que quieras ✨",
            "Tu nube de $storageText e insignia ya están listas para ti ☁️",
            defaultSubtitle
        )
        var phraseIndex = 0
        nexiAvatar.setOnClickListener {
            nexiAvatar.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            nexiAvatar.setMood(NexiAvatarView.Mood.GIGGLE)
            nexiAvatar.animate()
                .scaleX(1.10f)
                .scaleY(1.10f)
                .setDuration(140L)
                .withEndAction {
                    nexiAvatar.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.8f))
                        .start()
                }
                .start()
            confetti.startBurst()
            tvSubtitle.text = playfulPhrases[phraseIndex % playfulPhrases.size]
            phraseIndex++
            nexiAvatar.postDelayed({
                if (dialog.isShowing) {
                    nexiAvatar.setMood(NexiAvatarView.Mood.CROWN_CELEBRATION)
                }
            }, 1250L)
        }

        // En consulta posterior (NO en la 1ra celebración), mostrar como máximo 1 sugerencia inteligente
        if (!isFirstCelebration && !timeInfo.isExpiringSoon) {
            activity.lifecycleScope.launch {
                val checklist = evaluateChecklistFromDevice(activity)
                if (!dialog.isShowing) return@launch

                when {
                    !checklist.hasNexiQuery -> {
                        cardNextStep.visibility = View.VISIBLE
                        tvNextStepIcon.text = "🤖"
                        tvNextStepTitle.text = "Haz tu primera consulta a Nexi IA"
                        tvNextStepSub.text = "Siguiente paso · ${checklist.completedCount}/${checklist.total} completado"
                        cardNextStep.setOnClickListener {
                            dialog.dismiss()
                            if (activity is MainActivity) {
                                NexiHotelBottomSheetDialog().show(activity.supportFragmentManager, "NexiCourtesyPrompt")
                            } else {
                                val dm = com.gomezmart.app.utils.DynamicModuleManager(activity)
                                if (dm.hasAnyModuleInstalled()) {
                                    activity.startActivity(Intent(activity, MainActivity::class.java))
                                } else {
                                    BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity), tier)
                                }
                            }
                        }
                    }
                    !checklist.hasBackup -> {
                        cardNextStep.visibility = View.VISIBLE
                        tvNextStepIcon.text = "☁️"
                        tvNextStepTitle.text = "Respalda tus chats en la nube"
                        tvNextStepSub.text = "Siguiente paso · ${checklist.completedCount}/${checklist.total} completado"
                        cardNextStep.setOnClickListener {
                            dialog.dismiss()
                            ChatBackupBottomSheetHelper.show(activity)
                        }
                    }
                    !checklist.hasStoreOrCatalog -> {
                        cardNextStep.visibility = View.VISIBLE
                        tvNextStepIcon.text = "🏪"
                        tvNextStepTitle.text = "Activa tu catálogo o sistema"
                        tvNextStepSub.text = "Siguiente paso · ${checklist.completedCount}/${checklist.total} completado"
                        cardNextStep.setOnClickListener {
                            dialog.dismiss()
                            if (activity is MainActivity) {
                                val bType = activity.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                                    .getString("business_type", "PRODUCTS")
                                when (bType) {
                                    "LOANS" -> activity.startActivity(Intent(activity, com.gomezmart.app.LoanStoreEditorActivity::class.java))
                                    "PRODUCTS" -> activity.startActivity(Intent(activity, com.gomezmart.app.StoreEditorActivity::class.java))
                                    else -> activity.startActivity(Intent(activity, com.gomezmart.app.AccountSettingsActivity::class.java))
                                }
                            } else {
                                activity.startActivity(Intent(activity, com.gomezmart.app.DownloadedModulesActivity::class.java))
                            }
                        }
                    }
                    else -> {
                        cardNextStep.visibility = View.GONE
                    }
                }
            }
        }

        val claimAndDismiss = {
            markCurrentCourtesyCelebrated(activity)
            try {
                activity.sendBroadcast(Intent(ACTION_COURTESY_GRANTED).setPackage(activity.packageName))
            } catch (_: Exception) {}
            (activity as? MainActivity)?.getGlobalNexiCompanion()?.playCelebrationAnimation()
            NexiFloatingCompanionHelper.getCompanion(activity)?.playCelebrationAnimation()
            dialog.dismiss()
        }

        btnClaim.setOnClickListener { claimAndDismiss() }
        btnClose.setOnClickListener { claimAndDismiss() }

        dialog.setOnDismissListener {
            celebrationJob.cancel()
            confetti.stop()
            nexiAvatar.stopAnimationLoop()
            markCurrentCourtesyCelebrated(activity)
            if (activeDialogRef?.get() === dialog) {
                activeDialogRef = null
            }
        }

        dialog.show()
        dialogView.post {
            // Salto alegre de entrada para Nexi
            nexiAvatar.scaleX = 0.72f
            nexiAvatar.scaleY = 0.72f
            nexiAvatar.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(420L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                .start()

            confetti.startBurst()
            if (isFirstCelebration) {
                val hapticFlag = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
                dialogView.performHapticFeedback(hapticFlag)
                NexiSoundManager.playSuccess(activity)
            }
        }
    }

    private suspend fun evaluateChecklistFromDevice(context: Context): ChecklistState =
        withContext(Dispatchers.IO) {
            val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)

            val hasBackup = appPrefs.getLong("chat_backup_updated_at", 0L) > 0L
            val hasNexi = NexiQuotaManager.hasUsedNexiAtLeastOnce(context)

            val hasStorePref = bizPrefs.getBoolean("is_online_store", false) ||
                !bizPrefs.getString("business_name", "")?.trim().isNullOrEmpty()

            val hasLocalData = try {
                val db = AppDatabase.getDatabase(context)
                db.productDao().allProducts.isNotEmpty() ||
                    db.hotelDao().getAllRoomsOnce().isNotEmpty() ||
                    db.loanDao().getAllClientsOnce().isNotEmpty()
            } catch (_: Exception) {
                false
            }

            ChecklistState(
                hasBackup = hasBackup,
                hasNexiQuery = hasNexi,
                hasStoreOrCatalog = hasStorePref || hasLocalData
            )
        }
}
