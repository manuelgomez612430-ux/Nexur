package com.gomezmart.app.dialog

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.bumptech.glide.Glide
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gomezmart.app.ChatActivity
import com.gomezmart.app.R
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.GlobalAnnouncementHelper
import com.gomezmart.app.util.NexiAvatarView

/**
 * Diálogo emergente rediseñado con Nexi animada para los comunicados globales y segmentados
 * enviados desde el Panel Web Admin (`app_config/global`).
 */
object NexiGlobalAnnouncementDialog {

    fun show(
        activity: Activity,
        spec: GlobalAnnouncementHelper.GlobalAnnouncementSpec,
        onDismissed: () -> Unit
    ): AlertDialog {
        val view = activity.layoutInflater.inflate(R.layout.dialog_nexi_global_announcement, null)

        val cardRoot = view.findViewById<MaterialCardView>(R.id.cardAnnouncementRoot)
        val layoutHero = view.findViewById<FrameLayout>(R.id.layoutAnnouncementHero)
        val btnClose = view.findViewById<ImageButton>(R.id.btnAnnouncementClose)
        val tvBadge = view.findViewById<TextView>(R.id.tvAnnouncementBadge)
        val nexiAvatar = view.findViewById<NexiAvatarView>(R.id.nexiAnnouncementAvatar)
        val tvTitle = view.findViewById<TextView>(R.id.tvAnnouncementTitle)
        val cardImage = view.findViewById<MaterialCardView>(R.id.cardAnnouncementImage)
        val ivImage = view.findViewById<ImageView>(R.id.ivAnnouncementImage)
        val cardBodyBox = view.findViewById<MaterialCardView>(R.id.cardAnnouncementBodyBox)
        val tvMessage = view.findViewById<TextView>(R.id.tvAnnouncementMessage)
        val layoutHighlights = view.findViewById<LinearLayout>(R.id.layoutAnnouncementHighlights)
        val btnAction = view.findViewById<MaterialButton>(R.id.btnAnnouncementAction)
        val btnDismiss = view.findViewById<MaterialButton>(R.id.btnAnnouncementDismiss)

        val theme = spec.theme
        val startColor = Color.parseColor(theme.headerStartHex)
        val endColor = Color.parseColor(theme.headerEndHex)
        val accentColor = Color.parseColor(theme.accentHex)
        val softSurface = Color.parseColor(theme.softSurfaceHex)
        val softBorder = Color.parseColor(theme.softBorderHex)
        val softText = Color.parseColor(theme.softTextHex)

        // Gradiente vibrante del encabezado acorde al tipo de aviso
        layoutHero.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(startColor, endColor)
        )
        cardRoot.strokeColor = softBorder
        cardBodyBox.setCardBackgroundColor(softSurface)
        cardBodyBox.strokeColor = softBorder

        // Contenido
        tvBadge.text = spec.badgeText
        tvTitle.text = spec.title
        tvMessage.text = spec.message
        if (spec.message.contains("\n") || spec.message.length > 170) {
            tvMessage.gravity = Gravity.START
        } else {
            tvMessage.gravity = Gravity.CENTER
        }

        // Nexi viva con expresión del comunicado + interacción táctil divertida
        nexiAvatar.setMood(spec.nexiMood)
        nexiAvatar.postDelayed({
            if (nexiAvatar.isAttachedToWindow) {
                nexiAvatar.triggerHop(amplitude = 6.5f, duration = 0.48f)
                nexiAvatar.triggerWave(1.5f)
            }
        }, 160L)
        nexiAvatar.setOnClickListener {
            nexiAvatar.setMood(NexiAvatarView.Mood.GIGGLE)
            nexiAvatar.triggerHop(amplitude = 7.5f, duration = 0.42f)
            nexiAvatar.postDelayed({
                if (nexiAvatar.isAttachedToWindow) {
                    nexiAvatar.setMood(spec.nexiMood)
                }
            }, 950L)
        }

        // Imagen promocional opcional
        if (spec.imageUrl.isNotEmpty()) {
            cardImage.visibility = View.VISIBLE
            try {
                Glide.with(ivImage)
                    .load(spec.imageUrl)
                    .centerCrop()
                    .into(ivImage)
            } catch (_: Exception) {
                cardImage.visibility = View.GONE
            }
        } else {
            cardImage.visibility = View.GONE
        }

        // Puntos clave opcionales
        if (spec.highlights.isNotEmpty()) {
            layoutHighlights.visibility = View.VISIBLE
            layoutHighlights.removeAllViews()
            val d = activity.resources.displayMetrics.density
            spec.highlights.forEachIndexed { idx, bullet ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) topMargin = (7 * d).toInt()
                    }
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        setStroke((1 * d).toInt(), softBorder)
                        cornerRadius = 12 * d
                    }
                    setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
                }
                val dot = TextView(activity).apply {
                    text = "✦"
                    textSize = 13f
                    setTextColor(accentColor)
                    setPadding(0, 0, (8 * d).toInt(), 0)
                }
                val label = TextView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = bullet
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#334155"))
                    setLineSpacing(2 * d, 1f)
                }
                row.addView(dot)
                row.addView(label)
                layoutHighlights.addView(row)
            }
        } else {
            layoutHighlights.visibility = View.GONE
        }

        val hasAction = spec.actionDestination != GlobalAnnouncementHelper.ActionDestination.None &&
            spec.actionLabel.isNotBlank()

        if (hasAction) {
            btnAction.visibility = View.VISIBLE
            btnAction.text = spec.actionLabel
            btnAction.backgroundTintList = ColorStateList.valueOf(accentColor)

            // Botón de cierre pasa a estilo suave cuando hay botón de acción principal
            btnDismiss.text = spec.ctaText
            btnDismiss.backgroundTintList = ColorStateList.valueOf(softSurface)
            btnDismiss.setTextColor(softText)
        } else {
            btnAction.visibility = View.GONE
            btnDismiss.text = spec.ctaText
            btnDismiss.backgroundTintList = ColorStateList.valueOf(accentColor)
            btnDismiss.setTextColor(Color.WHITE)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(view)
            .setCancelable(true)
            .create()

        var dismissalReported = false
        fun finishOnce() {
            if (!dismissalReported) {
                dismissalReported = true
                onDismissed()
            }
        }

        dialog.setOnCancelListener { finishOnce() }

        btnClose.setOnClickListener {
            finishOnce()
            dialog.dismiss()
        }
        btnDismiss.setOnClickListener {
            finishOnce()
            dialog.dismiss()
        }
        btnAction.setOnClickListener {
            finishOnce()
            dialog.dismiss()
            openActionDestination(activity, spec.actionDestination)
        }

        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        // Entrada con rebote suave para que destaque sin molestar
        cardRoot.alpha = 0f
        cardRoot.scaleX = 0.92f
        cardRoot.scaleY = 0.92f
        cardRoot.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(260L)
            .setInterpolator(OvershootInterpolator(0.85f))
            .start()

        return dialog
    }

    private fun openActionDestination(
        activity: Activity,
        destination: GlobalAnnouncementHelper.ActionDestination
    ) {
        try {
            when (destination) {
                GlobalAnnouncementHelper.ActionDestination.None -> Unit
                GlobalAnnouncementHelper.ActionDestination.AiCredits -> {
                    val fragAct = activity as? FragmentActivity
                    if (fragAct != null && !fragAct.isFinishing && !fragAct.isDestroyed) {
                        AiCreditsStoreSheet.show(fragAct)
                    }
                }
                is GlobalAnnouncementHelper.ActionDestination.Plans -> {
                    val tier = if (destination.preselectVip) BillingManager.TIER_VIP_30 else BillingManager.TIER_PRO_15
                    BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity), tier)
                }
                GlobalAnnouncementHelper.ActionDestination.AnnouncementsChat -> {
                    val intent = Intent(activity, ChatActivity::class.java).apply {
                        putExtra("ORDER_ID", "SYSTEM_ANNOUNCEMENTS_CHAT")
                        putExtra("OTHER_USER_ID", "SYSTEM_NOTIFICATIONS")
                        putExtra("OTHER_USER_NAME", "Comunicados Oficiales")
                        putExtra("IS_DIRECT", true)
                    }
                    activity.startActivity(intent)
                }
                is GlobalAnnouncementHelper.ActionDestination.ExternalUrl -> {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(destination.url)))
                }
            }
        } catch (_: Exception) {}
    }
}
