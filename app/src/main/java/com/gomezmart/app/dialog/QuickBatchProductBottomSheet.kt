package com.gomezmart.app.dialog

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductMarketplacePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.gomezmart.app.util.tr

/**
 * Modal de Carga Rápida Múltiple para inventario interno.
 * Permite registrar muchos productos en fila en segundos (`publishToMarketplace = false`),
 * manteniendo la categoría activa y sin saturar el Mercado GoMezMart.
 */
object QuickBatchProductBottomSheet {

    fun show(
        context: Context,
        lifecycleScope: LifecycleCoroutineScope,
        onProductsAdded: () -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_quick_batch_products, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val database = AppDatabase.getDatabase(context)
        val tvCount = view.findViewById<TextView>(R.id.tvQuickBatchCount)
        val tilPrice = view.findViewById<TextInputLayout>(R.id.tilBatchPrice)
        val autoCategory = view.findViewById<MaterialAutoCompleteTextView>(R.id.autoBatchCategory)
        val etName = view.findViewById<TextInputEditText>(R.id.etBatchName)
        val etPrice = view.findViewById<TextInputEditText>(R.id.etBatchPrice)
        val etStock = view.findViewById<TextInputEditText>(R.id.etBatchStock)
        val tvRecent = view.findViewById<TextView>(R.id.tvBatchRecentAdded)
        val btnDone = view.findViewById<MaterialButton>(R.id.btnBatchDone)
        val btnAddNext = view.findViewById<MaterialButton>(R.id.btnBatchAddNext)

        tilPrice.prefixText = CurrencyManager.getPrefix(context)

        lifecycleScope.launch {
            val cats = withContext(Dispatchers.IO) {
                database.productDao().uniqueCategories.ifEmpty { listOf("General") }
            }
            autoCategory.setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, cats))
        }

        val addedNames = mutableListOf<String>()

        fun saveCurrentAndContinue() {
            val name = etName.text?.toString()?.trim().orEmpty()
            val cat = autoCategory.text?.toString()?.trim().orEmpty().ifBlank { "General" }
            val price = etPrice.text?.toString()?.toDoubleOrNull() ?: 0.0
            val stock = etStock.text?.toString()?.toIntOrNull() ?: 1

            if (name.length < 2) {
                etName.error = tr(R.string.c_escribe_el_nombre_del_producto)
                etName.requestFocus()
                return
            }
            if (price <= 0.0) {
                etPrice.error = tr(R.string.c_ingresa_un_precio_valido)
                etPrice.requestFocus()
                return
            }

            btnAddNext.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                val product = ProductEntity(
                    codigo = "",
                    nombre = name,
                    categoria = cat,
                    stock = stock.coerceAtLeast(0),
                    precioCosto = 0.0,
                    precioVenta = price
                ).apply {
                    publishToMarketplace = false
                    marketplaceEligible = false
                    cardAspectRatio = ProductMarketplacePolicy.CardFormat.SQUARE_1_1.code
                    isSynced = false
                }
                database.productDao().insert(product)
                val log = MovementLogEntity(
                    type = "PRODUCT_CREATED",
                    title = tr(R.string.c_alta_rapida_interna),
                    description = "$cat: $name",
                    value = "Stock: ${product.stock}",
                    colorHex = "#64748B",
                    iconRes = android.R.drawable.ic_input_add
                )
                database.movementLogDao().insert(log)
                val sm = SyncManager(context)
                sm.syncLogToCloud(log)
                sm.syncProductToCloud(product, notifyFollowers = false)
                sm.scheduleOfflineSync()

                withContext(Dispatchers.Main) {
                    btnAddNext.isEnabled = true
                    addedNames.add(0, name)
                    tvCount.text = if (addedNames.size == 1) "1 agregado" else "${addedNames.size} agregados"
                    tvRecent.visibility = View.VISIBLE
                    tvRecent.text = tr(R.string.c_ultimos_2, addedNames.take(3).joinToString(" · "))

                    etName.setText("")
                    etPrice.setText("")
                    etStock.setText("1")
                    etName.requestFocus()
                    onProductsAdded()
                }
            }
        }

        btnAddNext.setOnClickListener { saveCurrentAndContinue() }
        btnDone.setOnClickListener {
            // Si el usuario escribió algo y pulsó Listo, guardar antes de cerrar
            val pendingName = etName.text?.toString()?.trim().orEmpty()
            val pendingPrice = etPrice.text?.toString()?.toDoubleOrNull() ?: 0.0
            if (pendingName.length >= 2 && pendingPrice > 0.0) {
                saveCurrentAndContinue()
            } else if (addedNames.isEmpty()) {
                Toast.makeText(context, tr(R.string.c_no_se_agregaron_productos), Toast.LENGTH_SHORT).show()
            }
            dialog.dismiss()
        }

        dialog.show()
        etName.requestFocus()
    }
}
