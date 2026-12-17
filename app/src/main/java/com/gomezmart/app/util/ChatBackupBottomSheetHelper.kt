package com.gomezmart.app.util

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ChatBackupBottomSheetHelper {

    fun show(activity: FragmentActivity, onChatsChanged: (() -> Unit)? = null) {
        if ((activity as? BaseActivity)?.requireLoginForGuest(tr(R.string.c_gestionar_la_copia_de_seguridad_de_2)) == true) {
            return
        }
        val uid = ChatRelayManager.getCurrentUid() ?: return

        val dialog = BottomSheetDialog(activity)
        val view = activity.layoutInflater.inflate(R.layout.dialog_chat_backup, null)
        dialog.setContentView(view)

        val tvPlanTitle = view.findViewById<TextView>(R.id.tvBackupPlanTitle)
        val tvQuotaBadge = view.findViewById<TextView>(R.id.tvBackupQuotaBadge)
        val pbQuota = view.findViewById<ProgressBar>(R.id.pbBackupQuota)
        val tvQuotaNote = view.findViewById<TextView>(R.id.tvBackupQuotaNote)
        val btnUpgrade = view.findViewById<MaterialButton>(R.id.btnUpgradePlanForBackup)

        val tvLastBackup = view.findViewById<TextView>(R.id.tvLastBackupStatus)
        val tvDetails = view.findViewById<TextView>(R.id.tvLocalVsBackupDetails)

        val btnRunBackup = view.findViewById<MaterialButton>(R.id.btnRunBackupNow)
        val pbProgress = view.findViewById<ProgressBar>(R.id.pbBackupProgress)
        val tvProgressLabel = view.findViewById<TextView>(R.id.tvBackupProgressLabel)

        val swAuto = view.findViewById<MaterialSwitch>(R.id.swBackupAutoEnabled)
        val cgFreq = view.findViewById<ChipGroup>(R.id.cgBackupFrequency)
        val chipManual = view.findViewById<Chip>(R.id.chipFreqManual)
        val chipDaily = view.findViewById<Chip>(R.id.chipFreqDaily)
        val chipWeekly = view.findViewById<Chip>(R.id.chipFreqWeekly)
        val swWifi = view.findViewById<MaterialSwitch>(R.id.swBackupWifiOnly)
        val swMedia = view.findViewById<MaterialSwitch>(R.id.swBackupIncludeMedia)

        val btnRestore = view.findViewById<MaterialButton>(R.id.btnRestoreFromCloudNow)
        val btnDelete = view.findViewById<MaterialButton>(R.id.btnDeleteCloudBackup)

        // Cargar preferencias actuales
        swAuto.isChecked = ChatBackupManager.isBackupEnabled(activity, uid)
        when (ChatBackupManager.getFrequency(activity, uid)) {
            ChatBackupManager.FREQ_DAILY -> chipDaily.isChecked = true
            ChatBackupManager.FREQ_WEEKLY -> chipWeekly.isChecked = true
            else -> chipManual.isChecked = true
        }
        swWifi.isChecked = ChatBackupManager.isWifiOnly(activity, uid)
        swMedia.isChecked = ChatBackupManager.isIncludeMedia(activity, uid)

        fun persistControls() {
            val freq = when (cgFreq.checkedChipId) {
                R.id.chipFreqDaily -> ChatBackupManager.FREQ_DAILY
                R.id.chipFreqWeekly -> ChatBackupManager.FREQ_WEEKLY
                else -> ChatBackupManager.FREQ_MANUAL
            }
            ChatBackupManager.saveSettings(
                context = activity,
                uid = uid,
                enabled = swAuto.isChecked,
                frequency = freq,
                wifiOnly = swWifi.isChecked,
                includeMedia = swMedia.isChecked
            )
        }

        fun refreshEstimate() {
            activity.lifecycleScope.launch {
                val est = ChatBackupManager.estimateBackup(activity, swMedia.isChecked)
                if (!dialog.isShowing) return@launch

                val planLabel = when (BillingManager.normalizeTier(est.tier)) {
                    BillingManager.TIER_VIP, BillingManager.TIER_BUSINESS -> "Nube • Plan Empresarial VIP"
                    BillingManager.TIER_PRO -> "Nube • Plan Profesional"
                    BillingManager.TIER_BASIC -> "Nube • Plan Básico"
                    else -> "Nube • Plan Gratis"
                }
                tvPlanTitle.text = planLabel

                val limitLabel = if (est.limitCloudBytes >= 1000L * 1024L * 1024L) {
                    "1.5 GB"
                } else {
                    "${BillingManager.getCloudLimitMb(est.tier)} MB"
                }
                val usedLabel = ChatMediaStorageHelper.formatSize(est.usedCloudBytes)
                tvQuotaBadge.text = "$usedLabel / $limitLabel"

                val pct = ((est.usedCloudBytes.toDouble() / est.limitCloudBytes.toDouble()) * 100.0)
                    .toInt().coerceIn(3, 100)
                pbQuota.progress = pct
                val tintColor = if (!est.fitsInQuota || pct >= 85) R.color.amber_600 else R.color.purple_600
                pbQuota.progressTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, tintColor))

                btnUpgrade.visibility = if (BillingManager.normalizeTier(est.tier) == BillingManager.TIER_VIP) View.GONE else View.VISIBLE

                val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                val lastAt = appPrefs.getLong("chat_backup_updated_at", 0L)
                val lastCloudBytes = appPrefs.getLong("chat_backup_bytes", 0L)
                if (lastAt > 0L) {
                    val sdf = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault())
                    tvLastBackup.text = tr(R.string.c_ultima_copia, sdf.format(Date(lastAt)), ChatMediaStorageHelper.formatSize(lastCloudBytes))
                } else {
                    tvLastBackup.text = tr(R.string.c_ultima_copia_sin_respaldo_en_la)
                }

                val textSizeStr = ChatMediaStorageHelper.formatSize(est.compressedTextBytes)
                val mediaSizeStr = ChatMediaStorageHelper.formatSize(est.localMediaBytes)
                val targetSizeStr = ChatMediaStorageHelper.formatSize(est.backedUpTotalBytes)
                tvDetails.text = tr(R.string.c_chats_mensajes_comprimido_fotos_locales, est.chatsCount, est.messagesCount, textSizeStr, est.mediaFilesCount, mediaSizeStr, targetSizeStr)

                tvQuotaNote.text = if (!est.fitsInQuota) {
                    tr(R.string.c_el_respaldo_con_multimedia_supera_tu, textSizeStr)
                } else {
                    tr(R.string.c_se_descuenta_de_tu_espacio_compartido)
                }
            }
        }

        swAuto.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && cgFreq.checkedChipId == R.id.chipFreqManual) {
                chipDaily.isChecked = true
            }
            persistControls()
        }
        cgFreq.setOnCheckedStateChangeListener { _, _ -> persistControls() }
        swWifi.setOnCheckedChangeListener { _, _ -> persistControls() }
        swMedia.setOnCheckedChangeListener { _, _ ->
            persistControls()
            refreshEstimate()
        }

        btnUpgrade.setOnClickListener {
            val bm = BillingManager(activity)
            BillingManager.showSubscriptionBottomSheet(activity, bm)
        }

        fun setBusy(busy: Boolean, label: String = "") {
            btnRunBackup.isEnabled = !busy
            btnRestore.isEnabled = !busy
            btnDelete.isEnabled = !busy
            pbProgress.visibility = if (busy) View.VISIBLE else View.GONE
            tvProgressLabel.visibility = if (busy && label.isNotBlank()) View.VISIBLE else View.GONE
            tvProgressLabel.text = label
        }

        fun executeBackup(forceTextOnly: Boolean) {
            setBusy(true, "Preparando respaldo...")
            activity.lifecycleScope.launch {
                val res = ChatBackupManager.performBackup(
                    context = activity,
                    forceTextOnly = forceTextOnly
                ) { step ->
                    activity.runOnUiThread { tvProgressLabel.text = step }
                }
                setBusy(false)
                when (res) {
                    is ChatBackupManager.BackupOutcome.Success -> {
                        Toast.makeText(
                            activity,
                            tr(R.string.c_copia_guardada, ChatMediaStorageHelper.formatSize(res.totalBackupBytes)),
                            Toast.LENGTH_LONG
                        ).show()
                        refreshEstimate()
                    }
                    is ChatBackupManager.BackupOutcome.NothingToBackup -> {
                        Toast.makeText(activity, tr(R.string.c_no_tienes_mensajes_locales_para_respalda), Toast.LENGTH_SHORT).show()
                    }
                    is ChatBackupManager.BackupOutcome.QuotaExceeded -> {
                        val builder = AlertDialog.Builder(activity)
                            .setTitle(tr(R.string.c_espacio_en_nube_insuficiente))
                            .setMessage(
                                tr(R.string.c_necesitas_adicionales_y_te_quedan, ChatMediaStorageHelper.formatSize(res.neededDeltaBytes)) +
                                tr(R.string.c_disponibles_en_tu_plan_actual, ChatMediaStorageHelper.formatSize(res.remainingBytes))
                            )
                            .setNegativeButton(tr(R.string.c_cerrar), null)
                            .setNeutralButton(tr(R.string.c_ampliar_plan)) { _, _ ->
                                BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity))
                            }
                        if (res.textOnlyFits) {
                            builder.setPositiveButton(tr(R.string.c_respaldar_solo_texto, ChatMediaStorageHelper.formatSize(res.textBundleBytes))) { _, _ ->
                                swMedia.isChecked = false
                                executeBackup(forceTextOnly = true)
                            }
                        }
                        builder.show()
                    }
                    is ChatBackupManager.BackupOutcome.Error -> {
                        Toast.makeText(activity, tr(R.string.c_error, res.message), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        btnRunBackup.setOnClickListener { executeBackup(forceTextOnly = false) }

        btnRestore.setOnClickListener {
            dialog.dismiss()
            NexiChatSyncBottomSheet.show(activity, autoStart = true) {
                onChatsChanged?.invoke()
            }
        }

        btnDelete.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle(tr(R.string.c_eliminar_copia_de_la_nube))
                .setMessage(tr(R.string.c_se_liberara_todo_el_espacio_que))
                .setPositiveButton(tr(R.string.c_eliminar_copia)) { _, _ ->
                    setBusy(true, "Eliminando respaldo...")
                    activity.lifecycleScope.launch {
                        val ok = ChatBackupManager.deleteCloudBackup(activity)
                        setBusy(false)
                        Toast.makeText(
                            activity,
                            if (ok) tr(R.string.c_copia_eliminada_y_espacio_liberado) else tr(R.string.c_no_se_pudo_eliminar_la_copia),
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshEstimate()
                    }
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
        }

        refreshEstimate()
        dialog.show()
    }
}
