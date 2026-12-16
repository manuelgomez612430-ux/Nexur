package com.gomezmart.app.view

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.gomezmart.app.R
import com.gomezmart.app.util.tr

/**
 * Renderizador visual moderno y reutilizable para la tarjeta de
 * "Requisitos para publicar" en páginas de Préstamos y Tiendas de Productos.
 */
object PublishChecklistUiHelper {

    data class ChecklistRow(
        val id: String,
        val title: String,
        val subtitle: String,
        val actionLabel: String,
        val completed: Boolean
    )

    data class ThemeStyle(
        @param:ColorRes val accentColor: Int,
        @param:ColorRes val accentSoftBg: Int,
        @param:ColorRes val accentStroke: Int,
        @param:ColorRes val accentText: Int
    )

    val LOANS_STYLE = ThemeStyle(
        accentColor = R.color.emerald_600,
        accentSoftBg = R.color.emerald_50,
        accentStroke = R.color.emerald_200,
        accentText = R.color.emerald_700
    )

    val PRODUCTS_STYLE = ThemeStyle(
        accentColor = R.color.purple_600,
        accentSoftBg = R.color.purple_50,
        accentStroke = R.color.purple_200,
        accentText = R.color.purple_700
    )

    fun render(
        context: Context,
        cardRoot: MaterialCardView,
        cardIconBadge: MaterialCardView?,
        tvSubtitle: TextView?,
        cardCounterBadge: MaterialCardView?,
        tvCounterBadge: TextView,
        progressIndicator: LinearProgressIndicator,
        itemsContainer: LinearLayout,
        rows: List<ChecklistRow>,
        style: ThemeStyle,
        onItemClick: (String) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * d).toInt()

        val completedCount = rows.count { it.completed }
        val totalCount = rows.size
        val remaining = (totalCount - completedCount).coerceAtLeast(0)
        val allDone = totalCount > 0 && remaining == 0

        // Tarjeta contenedora: blanca limpia con borde sutil mientras faltan pasos;
        // cambia a tono esmeralda suave cuando está 100% lista para publicar.
        if (allDone) {
            cardRoot.setCardBackgroundColor(ContextCompat.getColor(context, R.color.emerald_50))
            cardRoot.strokeColor = ContextCompat.getColor(context, R.color.emerald_200)
        } else {
            cardRoot.setCardBackgroundColor(ContextCompat.getColor(context, R.color.white))
            cardRoot.strokeColor = ContextCompat.getColor(context, R.color.marketplace_card_stroke)
        }

        cardIconBadge?.apply {
            setCardBackgroundColor(
                ContextCompat.getColor(context, if (allDone) R.color.white else style.accentSoftBg)
            )
            strokeColor = ContextCompat.getColor(
                context,
                if (allDone) R.color.emerald_200 else style.accentStroke
            )
        }

        tvSubtitle?.apply {
            text = when {
                allDone -> tr(R.string.c_todo_listo_ya_puedes_publicar_en)
                remaining == 1 -> tr(R.string.c_te_falta_1_paso_para_publicar)
                else -> tr(R.string.c_te_faltan_pasos_para_publicar_en, remaining)
            }
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (allDone) R.color.emerald_700 else R.color.slate_500
                )
            )
            setTypeface(null, if (allDone) Typeface.BOLD else Typeface.NORMAL)
        }

        tvCounterBadge.text = "$completedCount / $totalCount"
        tvCounterBadge.setTextColor(
            ContextCompat.getColor(
                context,
                if (allDone) R.color.emerald_700 else style.accentText
            )
        )
        cardCounterBadge?.apply {
            setCardBackgroundColor(
                ContextCompat.getColor(
                    context,
                    if (allDone) R.color.white else style.accentSoftBg
                )
            )
            strokeColor = ContextCompat.getColor(
                context,
                if (allDone) R.color.emerald_200 else style.accentStroke
            )
        }

        progressIndicator.max = totalCount.coerceAtLeast(1)
        progressIndicator.setProgress(completedCount, true)
        progressIndicator.setIndicatorColor(
            ContextCompat.getColor(
                context,
                if (allDone) R.color.emerald_500 else style.accentColor
            )
        )
        progressIndicator.trackColor = ContextCompat.getColor(
            context,
            if (allDone) R.color.emerald_200 else R.color.slate_100
        )

        itemsContainer.removeAllViews()

        val rippleAttr = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleAttr, true)

        rows.forEachIndexed { index, row ->
            val stepNumber = index + 1
            if (row.completed) {
                // Fila completada: limpia, compacta y serena
                val completedRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(
                            ContextCompat.getColor(
                                context,
                                if (allDone) R.color.white else R.color.slate_50
                            )
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (index > 0) topMargin = dp(6)
                    }
                }

                val checkBadge = TextView(context).apply {
                    text = "✓"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.white))
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ContextCompat.getColor(context, R.color.emerald_500))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                }
                completedRow.addView(checkBadge)

                val tvTitle = TextView(context).apply {
                    text = row.title
                    textSize = 12.5f
                    setTextColor(ContextCompat.getColor(context, R.color.slate_700))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(10)
                        marginEnd = dp(8)
                    }
                }
                completedRow.addView(tvTitle)

                val tvDone = TextView(context).apply {
                    text = tr(R.string.c_listo)
                    textSize = 11f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.emerald_700))
                }
                completedRow.addView(tvDone)

                itemsContainer.addView(completedRow)
            } else {
                // Fila pendiente: tarjeta interactiva con paso numerado, subtítulo y píldora de acción
                val pendingCard = MaterialCardView(context).apply {
                    radius = dp(14).toFloat()
                    cardElevation = 0f
                    setCardBackgroundColor(ContextCompat.getColor(context, R.color.white))
                    strokeColor = ContextCompat.getColor(context, style.accentStroke)
                    strokeWidth = dp(1)
                    isClickable = true
                    isFocusable = true
                    if (rippleAttr.resourceId != 0) {
                        foreground = ContextCompat.getDrawable(context, rippleAttr.resourceId)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (index > 0) topMargin = dp(7)
                    }
                    setOnClickListener { onItemClick(row.id) }
                }

                val contentRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11), dp(10), dp(10), dp(10))
                }

                val numberBadge = TextView(context).apply {
                    text = stepNumber.toString()
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, style.accentText))
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(ContextCompat.getColor(context, style.accentSoftBg))
                        setStroke(dp(1), ContextCompat.getColor(context, style.accentStroke))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                }
                contentRow.addView(numberBadge)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(10)
                        marginEnd = dp(8)
                    }
                }
                textCol.addView(TextView(context).apply {
                    text = row.title
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.slate_900))
                })
                if (row.subtitle.isNotBlank()) {
                    textCol.addView(TextView(context).apply {
                        text = row.subtitle
                        textSize = 11f
                        setTextColor(ContextCompat.getColor(context, R.color.slate_500))
                        setPadding(0, dp(1), 0, 0)
                    })
                }
                contentRow.addView(textCol)

                val actionPill = TextView(context).apply {
                    text = "${row.actionLabel} ›"
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, style.accentText))
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(999).toFloat()
                        setColor(ContextCompat.getColor(context, style.accentSoftBg))
                    }
                }
                contentRow.addView(actionPill)

                pendingCard.addView(contentRow)
                itemsContainer.addView(pendingCard)
            }
        }
    }
}
