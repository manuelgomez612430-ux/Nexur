package com.gomezmart.app.util

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.gomezmart.app.R

object SystemLoadingDialog {

    fun show(activity: Activity, systemType: String, onFinished: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) {
            onFinished()
            return
        }

        val dialog = Dialog(activity, R.style.Theme_Gomezmart_SystemLoadingDialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_system_loading, null)
        dialog.setContentView(view)

        dialog.window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this, false)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.WHITE))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            navigationBarColor = Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attributes = attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
            WindowInsetsControllerCompat(this, decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
            setWindowAnimations(0)
        }

        val ivLogo = view.findViewById<ImageView>(R.id.ivSystemLoadingLogo)
        val tvTitle = view.findViewById<TextView>(R.id.tvSystemLoadingTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvSystemLoadingSubtitle)
        val cardLogo = view.findViewById<View>(R.id.cardSystemLoadingLogo)

        when (systemType.uppercase()) {
            "HOTEL" -> {
                ivLogo.setImageResource(R.drawable.logo_sistema_hoteles)
                tvTitle.text = tr(R.string.c_iniciando_gestion_de_hotel)
                tvSubtitle.text = tr(R.string.c_preparando_habitaciones_y_reservaciones)
            }
            "LOANS" -> {
                ivLogo.setImageResource(R.drawable.logo_sistema_prestamos)
                tvTitle.text = tr(R.string.c_iniciando_gestion_de_prestamos)
                tvSubtitle.text = tr(R.string.c_sincronizando_cobros_y_cronogramas)
            }
            "PRODUCTS" -> {
                ivLogo.setImageResource(R.drawable.logo_sistema_productos)
                tvTitle.text = tr(R.string.c_iniciando_venta_de_productos)
                tvSubtitle.text = tr(R.string.c_cargando_catalogo_almacen_y_ventas)
            }
            "MARKET", "MERCADO", "BUYER" -> {
                ivLogo.setImageResource(R.drawable.logo_mercado_en_linea)
                tvTitle.text = tr(R.string.c_iniciando_mercado_en_linea)
                tvSubtitle.text = tr(R.string.c_descubriendo_productos_y_comercios)
            }
            else -> {
                ivLogo.setImageResource(R.drawable.gomezmart_logo)
                tvTitle.text = tr(R.string.c_iniciando_sistema_de_gestion)
                tvSubtitle.text = tr(R.string.c_configurando_tu_espacio_de_trabajo)
            }
        }

        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.08f, 1.0f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.08f, 1.0f)
        val animator = ObjectAnimator.ofPropertyValuesHolder(cardLogo, scaleX, scaleY).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            start()
        }

        dialog.setOnDismissListener {
            animator.cancel()
        }

        try {
            dialog.show()
        } catch (_: Exception) {
            onFinished()
            return
        }

        Handler(Looper.getMainLooper()).postDelayed({
            onFinished()
            Handler(Looper.getMainLooper()).postDelayed({
                if (!activity.isFinishing && !activity.isDestroyed) {
                    try {
                        dialog.dismiss()
                    } catch (_: Exception) {}
                }
            }, 350L)
        }, 3000L)
    }
}
