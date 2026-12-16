package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.tr

/**
 * Selector visual para fijar hasta 5 productos destacados en la vitrina principal.
 */
object ProductFeaturedPickerDialog {

    fun show(
        context: Context,
        allProducts: List<MarketplaceProduct>,
        currentFeaturedIds: List<String>,
        onAddNewProduct: () -> Unit,
        onSaveFeatured: (List<String>) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val d = context.resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val maxFeatured = ProductStoreConfig.MAX_FEATURED_PRODUCTS

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (24 * d).toInt())
            setBackgroundColor(Color.WHITE)
        }

        root.addView(TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_productos_destacados_max, maxFeatured)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })
        root.addView(TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_elige_los_productos_estrella_que_aparece)
            textSize = 12.5f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        })

        if (allProducts.isEmpty()) {
            root.addView(TextView(context).apply {
                text = tr(com.gomezmart.app.R.string.c_aun_no_tienes_productos_registrados_en)
                textSize = 13.5f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, (12 * d).toInt(), 0, (14 * d).toInt())
            })
            val btnAdd = MaterialButton(context).apply {
                text = tr(com.gomezmart.app.R.string.c_agregar_mi_primer_producto)
                isAllCaps = false
                setBackgroundColor(Color.parseColor("#7C3AED"))
                setTextColor(Color.WHITE)
                cornerRadius = (14 * d).toInt()
            }
            btnAdd.setOnClickListener {
                dialog.dismiss()
                onAddNewProduct()
            }
            root.addView(btnAdd)
            dialog.setContentView(root)
            dialog.show()
            return
        }

        val selected = currentFeaturedIds.filter { id -> allProducts.any { it.id == id } }.toMutableList()
        val tvCounter = TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_seleccionados, selected.size, maxFeatured)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#6D28D9"))
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        root.addView(tvCounter)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * d).toInt()
            )
        }
        val listContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listContainer)

        allProducts.forEach { product ->
            val cb = CheckBox(context).apply {
                text = "${product.name}  ·  ${CurrencyManager.format(product.price, context)}"
                textSize = 13.5f
                setTextColor(Color.parseColor("#0F172A"))
                isChecked = selected.contains(product.id)
                setPadding((4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
            }
            cb.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    if (selected.size >= maxFeatured && !selected.contains(product.id)) {
                        cb.isChecked = false
                        Toast.makeText(context, tr(com.gomezmart.app.R.string.c_puedes_destacar_maximo_productos_en_port, maxFeatured), Toast.LENGTH_SHORT).show()
                    } else if (!selected.contains(product.id)) {
                        selected.add(product.id)
                    }
                } else {
                    selected.remove(product.id)
                }
                tvCounter.text = tr(com.gomezmart.app.R.string.c_seleccionados, selected.size, maxFeatured)
            }
            listContainer.addView(cb)
        }
        root.addView(scroll)

        val btnSave = MaterialButton(context).apply {
            text = tr(com.gomezmart.app.R.string.c_guardar_vitrina)
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            cornerRadius = (14 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (50 * d).toInt()
            ).apply { topMargin = (14 * d).toInt() }
        }
        btnSave.setOnClickListener {
            onSaveFeatured(selected.take(maxFeatured))
            dialog.dismiss()
        }
        root.addView(btnSave)

        dialog.setContentView(root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
