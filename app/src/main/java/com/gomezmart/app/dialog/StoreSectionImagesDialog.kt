package com.gomezmart.app.dialog

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.StoreSection
import java.util.Collections
import com.gomezmart.app.util.tr

object StoreSectionImagesDialog {

    fun show(
        activity: Activity,
        section: StoreSection,
        onUpdateSectionImages: (newUrls: List<String>) -> Unit,
        onCropImage: (url: String, sectionId: String, index: Int) -> Unit,
        onAddAnotherPhoto: (sectionId: String) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val urls = section.imageUrls.toMutableList()

        val scrollView = ScrollView(activity).apply {
            isFillViewport = true
        }
        val mainLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 24)
        }

        val tvInfo = TextView(activity).apply {
            text = tr(R.string.c_reordena_las_fotos_con_las_flechas)
            setTextColor(ContextCompat.getColor(activity, R.color.slate_600))
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        mainLayout.addView(tvInfo)

        val photosContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        mainLayout.addView(photosContainer)

        var dialogRef: AlertDialog? = null

        fun renderPhotosInDialog() {
            photosContainer.removeAllViews()
            if (urls.isEmpty()) {
                val tvEmpty = TextView(activity).apply {
                    text = tr(R.string.c_no_hay_fotos_en_esta_seccion)
                    setTextColor(ContextCompat.getColor(activity, R.color.slate_500))
                    textSize = 14f
                    setPadding(0, 16, 0, 16)
                }
                photosContainer.addView(tvEmpty)
            } else {
                val density = activity.resources.displayMetrics.density
                urls.forEachIndexed { i, url ->
                    val card = com.google.android.material.card.MaterialCardView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 0, 0, 16) }
                        radius = (16 * density)
                        cardElevation = (2 * density)
                        setCardBackgroundColor(Color.WHITE)
                        strokeWidth = (1 * density).toInt()
                        strokeColor = ContextCompat.getColor(activity, R.color.slate_200)
                    }

                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(16, 16, 16, 16)
                    }

                    val iv = ImageView(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            (80 * density).toInt(),
                            (80 * density).toInt()
                        )
                        scaleType = ImageView.ScaleType.CENTER_CROP
                    }
                    Glide.with(activity)
                        .load(url)
                        .override(200, 200)
                        .into(iv)

                    val infoCol = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply { marginStart = 14 }
                    }

                    val tvBadge = TextView(activity).apply {
                        text = if (i == 0) "⭐ Foto 1 (Portada)" else "Foto ${i + 1}"
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(
                            if (i == 0) ContextCompat.getColor(activity, R.color.purple_700)
                            else ContextCompat.getColor(activity, R.color.slate_800)
                        )
                    }
                    infoCol.addView(tvBadge)

                    // FILA 1 DE BOTONES: REORDENAR (Subir / Bajar)
                    val btnRow1 = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 6, 0, 0)
                    }

                    val btnUp = com.google.android.material.button.MaterialButton(activity).apply {
                        text = tr(R.string.c_subir)
                        textSize = 10.5f
                        isEnabled = i > 0
                        setPadding(12, 0, 12, 0)
                        setTextColor(ContextCompat.getColor(activity, R.color.slate_800))
                        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.slate_100))
                        setOnClickListener {
                            if (i > 0) {
                                Collections.swap(urls, i, i - 1)
                                onUpdateSectionImages(urls)
                                renderPhotosInDialog()
                            }
                        }
                    }

                    val btnDown = com.google.android.material.button.MaterialButton(activity).apply {
                        text = tr(R.string.c_bajar)
                        textSize = 10.5f
                        isEnabled = i < urls.size - 1
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = 6 }
                        setPadding(12, 0, 12, 0)
                        setTextColor(ContextCompat.getColor(activity, R.color.slate_800))
                        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.slate_100))
                        setOnClickListener {
                            if (i < urls.size - 1) {
                                Collections.swap(urls, i, i + 1)
                                onUpdateSectionImages(urls)
                                renderPhotosInDialog()
                            }
                        }
                    }

                    btnRow1.addView(btnUp)
                    btnRow1.addView(btnDown)
                    infoCol.addView(btnRow1)

                    // FILA 2 DE BOTONES: EDICIÓN (Recortar / Eliminar)
                    val btnRow2 = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 4, 0, 0)
                    }

                    val btnCrop = com.google.android.material.button.MaterialButton(activity).apply {
                        text = tr(R.string.c_recortar)
                        textSize = 10.5f
                        setPadding(12, 0, 12, 0)
                        setTextColor(ContextCompat.getColor(activity, R.color.purple_700))
                        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_50))
                        setOnClickListener {
                            dialogRef?.dismiss()
                            onCropImage(url, section.id, i)
                        }
                    }

                    val btnDelete = com.google.android.material.button.MaterialButton(activity).apply {
                        text = tr(R.string.c_eliminar_3)
                        textSize = 10.5f
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = 6 }
                        setPadding(12, 0, 12, 0)
                        setTextColor(Color.RED)
                        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.red_50))
                        setOnClickListener {
                            AlertDialog.Builder(activity)
                                .setTitle(tr(R.string.c_eliminar_foto))
                                .setMessage(tr(R.string.c_se_quitara_esta_imagen_de_la))
                                .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                                    urls.removeAt(i)
                                    onUpdateSectionImages(urls)
                                    renderPhotosInDialog()
                                }
                                .setNegativeButton(tr(R.string.c_cancelar), null)
                                .show()
                        }
                    }

                    btnRow2.addView(btnCrop)
                    btnRow2.addView(btnDelete)
                    infoCol.addView(btnRow2)

                    row.addView(iv)
                    row.addView(infoCol)
                    card.addView(row)
                    photosContainer.addView(card)
                }
            }
        }

        renderPhotosInDialog()

        val btnAdd = com.google.android.material.button.MaterialButton(activity).apply {
            text = tr(R.string.c_agregar_otra_foto)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(activity, R.color.purple_700))
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_50))
            setOnClickListener {
                dialogRef?.dismiss()
                onAddAnotherPhoto(section.id)
            }
        }
        mainLayout.addView(btnAdd)
        scrollView.addView(mainLayout)

        dialogRef = AlertDialog.Builder(activity)
            .setTitle(tr(R.string.c_gestionar_fotos_de_la_seccion))
            .setView(scrollView)
            .setPositiveButton(tr(R.string.c_listo), null)
            .show()
    }
}
