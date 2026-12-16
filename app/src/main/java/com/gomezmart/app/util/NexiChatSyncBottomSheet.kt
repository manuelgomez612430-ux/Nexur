package com.gomezmart.app.util

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Bottom Sheet interactivo y animado guiado por Nexi para recuperar y sincronizar
 * todo el historial de chats desde la nube hacia la base de datos local dedicada.
 */
object NexiChatSyncBottomSheet {

    fun show(
        activity: FragmentActivity,
        autoStart: Boolean = true,
        onSyncCompleted: ((ChatCloudRecoveryManager.SyncResult) -> Unit)? = null
    ) {
        if ((activity as? BaseActivity)?.requireLoginForGuest(tr(R.string.c_sincronizar_tus_chats_con_la_nube)) == true) {
            return
        }
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = BottomSheetDialog(activity)
        val view = activity.layoutInflater.inflate(R.layout.dialog_nexi_chat_sync, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val nexiView = view.findViewById<NexiAvatarView>(R.id.nexiSyncAvatar)
        val tvTitle = view.findViewById<TextView>(R.id.tvNexiSyncTitle)
        val tvBubble = view.findViewById<TextView>(R.id.tvNexiSyncBubble)
        val tvDetail = view.findViewById<TextView>(R.id.tvSyncStageDetail)
        val tvPercent = view.findViewById<TextView>(R.id.tvSyncPercent)
        val pbProgress = view.findViewById<LinearProgressIndicator>(R.id.pbNexiSyncProgress)
        val tvStatChats = view.findViewById<TextView>(R.id.tvSyncStatChats)
        val tvStatMsgs = view.findViewById<TextView>(R.id.tvSyncStatMessages)
        val tvStatPhotos = view.findViewById<TextView>(R.id.tvSyncStatPhotos)
        val btnPrimary = view.findViewById<MaterialButton>(R.id.btnNexiSyncPrimary)
        val btnClose = view.findViewById<MaterialButton>(R.id.btnNexiSyncClose)

        var currentShownPercent = 0
        var progressAnimator: ValueAnimator? = null
        var isRunning = false
        var finishedSuccess = false

        fun animatePercentTo(target: Int) {
            val clamped = target.coerceIn(0, 100)
            if (clamped == currentShownPercent) return
            progressAnimator?.cancel()
            progressAnimator = ValueAnimator.ofInt(currentShownPercent, clamped).apply {
                duration = 320L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    val v = anim.animatedValue as Int
                    currentShownPercent = v
                    pbProgress.progress = v
                    tvPercent.text = "$v%"
                }
                start()
            }
        }

        fun applyProgress(p: ChatCloudRecoveryManager.SyncProgress) {
            if (!dialog.isShowing) return
            animatePercentTo(p.percent)
            tvBubble.text = p.nexiMessage
            tvDetail.text = p.detailLabel
            tvStatChats.text = p.chatsFound.toString()
            tvStatMsgs.text = p.messagesRecovered.toString()
            tvStatPhotos.text = p.photosRestored.toString()

            val mood = when (p.stage) {
                ChatCloudRecoveryManager.SyncStage.CHECKING_CONNECTION -> NexiAvatarView.Mood.SPEAKING
                ChatCloudRecoveryManager.SyncStage.SYNCING_READ_STATES,
                ChatCloudRecoveryManager.SyncStage.READING_CLOUD_BACKUP,
                ChatCloudRecoveryManager.SyncStage.RECOVERING_CLOUD_CHATS,
                ChatCloudRecoveryManager.SyncStage.DRAINING_PENDING_INBOX -> NexiAvatarView.Mood.THINKING
                ChatCloudRecoveryManager.SyncStage.CONSOLIDATING_AND_ORDERING -> NexiAvatarView.Mood.SPARKLE_CLEAN
                ChatCloudRecoveryManager.SyncStage.DONE ->
                    if (p.messagesRecovered > 0) NexiAvatarView.Mood.CROWN_CELEBRATION else NexiAvatarView.Mood.HAPPY
                ChatCloudRecoveryManager.SyncStage.OFFLINE_OR_ERROR -> NexiAvatarView.Mood.OFFLINE_CONFUSED
            }
            nexiView.setMood(mood)
        }

        fun runSync() {
            if (isRunning) return
            isRunning = true
            finishedSuccess = false
            dialog.setCancelable(false)
            btnPrimary.isEnabled = false
            btnPrimary.text = tr(R.string.c_sincronizando)
            btnClose.visibility = View.INVISIBLE
            tvTitle.text = tr(R.string.c_sincronizando_tus_chats)
            nexiView.setMood(NexiAvatarView.Mood.SPEAKING)
            animatePercentTo(3)

            activity.lifecycleScope.launch {
                val result = ChatCloudRecoveryManager.syncFromCloud(
                    context = activity,
                    forceFullRecovery = true
                ) { progress ->
                    activity.runOnUiThread { applyProgress(progress) }
                }

                withContext(Dispatchers.Main) {
                    isRunning = false
                    if (!dialog.isShowing) return@withContext
                    dialog.setCancelable(true)
                    btnPrimary.isEnabled = true
                    btnClose.visibility = View.VISIBLE

                    if (result.success) {
                        finishedSuccess = true
                        animatePercentTo(100)
                        tvTitle.text = tr(R.string.c_sincronizacion_completa)
                        tvStatChats.text = result.chatsTotal.toString()
                        tvStatMsgs.text = result.messagesTotal.toString()
                        tvStatPhotos.text = result.photosRestored.toString()
                        btnPrimary.text = tr(R.string.c_ver_mis_chats)
                        btnClose.visibility = View.GONE
                        nexiView.setMood(
                            if (result.messagesTotal > 0) NexiAvatarView.Mood.CROWN_CELEBRATION
                            else NexiAvatarView.Mood.HAPPY
                        )
                        onSyncCompleted?.invoke(result)
                    } else {
                        tvTitle.text = tr(R.string.c_no_se_pudo_sincronizar)
                        btnPrimary.text = tr(R.string.c_reintentar)
                        btnClose.text = tr(R.string.c_cerrar)
                        nexiView.setMood(NexiAvatarView.Mood.OFFLINE_CONFUSED)
                    }
                }
            }
        }

        btnPrimary.setOnClickListener {
            if (finishedSuccess) {
                dialog.dismiss()
            } else {
                runSync()
            }
        }

        btnClose.setOnClickListener {
            if (!isRunning) dialog.dismiss()
        }

        dialog.setOnDismissListener {
            progressAnimator?.cancel()
            nexiView.stopAnimationLoop()
        }

        nexiView.setMood(NexiAvatarView.Mood.SPEAKING)
        // Nexi se anima según la etapa: habla al empezar, piensa mientras busca, brilla al ordenar,
        // salta al terminar y se sacude si falla.
        nexiView.startAnimationLoop()
        dialog.show()

        if (autoStart) {
            view.post { runSync() }
        }
    }
}
