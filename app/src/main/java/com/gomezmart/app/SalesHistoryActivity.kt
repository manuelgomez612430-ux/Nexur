package com.gomezmart.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.util.Pair
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.datepicker.MaterialDatePicker
import com.gomezmart.app.adapter.SaleAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ActivitySalesHistoryBinding
import com.gomezmart.app.network.RetrofitClient
import com.gomezmart.app.util.ComprobantePdfGenerator
import android.util.Log
import com.gomezmart.app.data.MovementLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import com.gomezmart.app.util.tr

class SalesHistoryActivity : BaseActivity() {

    private lateinit var binding: ActivitySalesHistoryBinding
    private lateinit var adapter: SaleAdapter
    private val database by lazy { AppDatabase.getDatabase(this) }
    
    private var startDate: Long? = null
    private var endDate: Long? = null
    private var currentQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySalesHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para evitar que la cabecera sea tapada por la barra de estado
        applyWindowInsets(binding.btnBackSalesHistory.parent as View, applyTop = true, applyBottom = false)

        setupRecyclerView()
        setupListeners()
        loadData()
    }

    private fun setupRecyclerView() {
        adapter = SaleAdapter(
            items = emptyList(),
            onShare = { items -> shareTicket(items) },
            onEmit = { items -> showComprobanteDialog(items) },
            onLongClick = { items -> showDeleteConfirmation(items) }
        )
        binding.rvSalesHistory.layoutManager = LinearLayoutManager(this)
        binding.rvSalesHistory.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBackSalesHistory.setOnClickListener { finish() }
        binding.btnOpenMenuSalesHistory.setOnClickListener {
            binding.drawerLayoutSalesHistory.openDrawer(androidx.core.view.GravityCompat.START)
        }

        binding.navigationViewSalesHistory.setNavigationItemSelectedListener { menuItem ->
            binding.drawerLayoutSalesHistory.closeDrawer(androidx.core.view.GravityCompat.START)
            when (menuItem.itemId) {
                R.id.menu_clear_history -> {
                    showDeleteAllConfirmation()
                    true
                }
                else -> false
            }
        }

        binding.etSearchSalesHistory.addTextChangedListener { text ->
            currentQuery = text.toString()
            loadData()
        }

        binding.btnFilterDateRange.setOnClickListener {
            showDateRangePicker()
        }
    }

    private fun showDateRangePicker() {
        val calendar = Calendar.getInstance()
        val year = calendar.get(Calendar.YEAR)
        val month = calendar.get(Calendar.MONTH)
        val day = calendar.get(Calendar.DAY_OF_MONTH)

        val startPicker = android.app.DatePickerDialog(this, { _, y1, m1, d1 ->
            val startCal = Calendar.getInstance()
            startCal.set(y1, m1, d1, 0, 0, 0)
            val tempStart = startCal.timeInMillis

            val endPicker = android.app.DatePickerDialog(this, { _, y2, m2, d2 ->
                val endCal = Calendar.getInstance()
                endCal.set(y2, m2, d2, 23, 59, 59)
                
                startDate = tempStart
                endDate = endCal.timeInMillis
                updateFilterLabel()
                loadData()
            }, y1, m1, d1)
            endPicker.setTitle(tr(R.string.c_seleccionar_fecha_final))
            endPicker.show()
        }, year, month, day)
        startPicker.setTitle(tr(R.string.c_seleccionar_fecha_inicial))
        startPicker.show()
    }

    private fun updateFilterLabel() {
        if (startDate != null && endDate != null) {
            val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            val startStr = sdf.format(Date(startDate!!))
            val endStr = sdf.format(Date(endDate!!))
            binding.tvCurrentDateRange.text = tr(R.string.c_mostrando_del_al, startStr, endStr)
            binding.tvCurrentDateRange.setTextColor(Color.parseColor("#7C3AED"))
            binding.tvCurrentDateRange.visibility = View.VISIBLE
        } else {
            binding.tvCurrentDateRange.text = tr(R.string.c_mostrando_historial_completo)
            binding.tvCurrentDateRange.setTextColor(Color.parseColor("#64748B"))
        }
    }

    private fun loadData() {
        lifecycleScope.launch(Dispatchers.IO) {
            val allSales = database.saleDao().allSales
            
            val filteredByQuery = if (currentQuery.isEmpty()) {
                allSales
            } else {
                allSales.filter { 
                    it.nombreProducto.contains(currentQuery, ignoreCase = true) || 
                    it.transactionId.contains(currentQuery, ignoreCase = true)
                }
            }

            val filteredByDate = if (startDate != null && endDate != null) {
                filteredByQuery.filter { sale ->
                    val saleDate = sale.timestamp
                    saleDate >= startDate!! && saleDate <= (endDate!! + 86399999)
                }
            } else {
                filteredByQuery
            }

            val groupedByDay = filteredByDate.groupBy { 
                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(it.timestamp))
            }

            val finalItems = mutableListOf<SaleAdapter.SaleListItem>()
            val daySdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
            val displayDateSdf = SimpleDateFormat("d 'de' MMMM", Locale.getDefault())
            val todayStr = daySdf.format(Date())
            
            val calendar = Calendar.getInstance()
            calendar.add(Calendar.DAY_OF_YEAR, -1)
            val yesterdayStr = daySdf.format(calendar.time)

            groupedByDay.keys.sortedDescending().forEach { dayKey ->
                val headerLabel = when (dayKey) {
                    todayStr -> "Hoy"
                    yesterdayStr -> "Ayer"
                    else -> {
                        val date = daySdf.parse(dayKey)
                        if (date != null) displayDateSdf.format(date) else dayKey
                    }
                }
                
                finalItems.add(SaleAdapter.SaleListItem.Header(headerLabel))
                
                val transactionsInDay = groupedByDay[dayKey]!!.groupBy { it.transactionId }
                    .values.toList()
                    .sortedByDescending { it[0].timestamp }
                
                transactionsInDay.forEach { trans ->
                    finalItems.add(SaleAdapter.SaleListItem.Transaction(trans))
                }
            }

            withContext(Dispatchers.Main) {
                adapter.updateList(finalItems)
                binding.layoutEmptySalesHistory.visibility = if (finalItems.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showComprobanteDialog(items: List<SaleEntity>) {
        val options = arrayOf(
            tr(R.string.c_nota_de_venta_activa),
            tr(R.string.c_boleta_electronica_proximamente),
            tr(R.string.c_factura_electronica_proximamente)
        )
        val dialog = AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_emitir_comprobante))
            .setSingleChoiceItems(options, 0) { d, which ->
                if (which != 0) {
                    Toast.makeText(
                        this,
                        tr(R.string.c_boleta_y_factura_electronica_estaran_dis),
                        Toast.LENGTH_SHORT
                    ).show()
                    (d as? AlertDialog)?.listView?.setItemChecked(0, true)
                }
            }
            .setPositiveButton(tr(R.string.c_emitir_nota_de_venta)) { _, _ ->
                finalizeEmissionWithDetails(items, "NOTA_VENTA", "", "", "")
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .create()
        dialog.show()
    }

    private fun showCustomerDataDialog(items: List<SaleEntity>, docType: String, isMandatory: Boolean) {
        val view = layoutInflater.inflate(R.layout.dialog_customer_data, null)
        val etDoc = view.findViewById<android.widget.EditText>(R.id.etCustomerDoc)
        val etName = view.findViewById<android.widget.EditText>(R.id.etCustomerName)
        val etAddress = view.findViewById<android.widget.EditText>(R.id.etCustomerAddress)
        val progress = view.findViewById<android.view.View>(R.id.progressDocSearch)
        
        etDoc.hint = if (docType == "FACTURA") tr(R.string.c_ruc_del_cliente) else tr(R.string.c_dni_del_cliente_opcional)
        etName.hint = if (docType == "FACTURA") tr(R.string.c_razon_social) else tr(R.string.c_nombre_del_cliente_opcional)

        val apiToken = com.gomezmart.app.util.ApiTokenStore.get(this)

        val inputLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layoutCustomerDoc)

        val consultaAction = {
            val code = etDoc.text.toString().trim()
            if (code.length == 8 || code.length == 11) {
                if (apiToken.isEmpty()) {
                    Toast.makeText(this, tr(R.string.c_configura_el_token_de_api_en), Toast.LENGTH_SHORT).show()
                } else {
                    ejecutarConsultaDocumento(code, apiToken, etName, etAddress, progress)
                }
            }
        }

        etDoc.addTextChangedListener { text ->
            if (text?.length == 8 || text?.length == 11) consultaAction()
        }

        inputLayout.setEndIconOnClickListener { consultaAction() }

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_datos_del_cliente))
            .setView(view)
            .setPositiveButton(tr(R.string.c_emitir)) { _, _ ->
                val doc = etDoc.text.toString().trim()
                val name = etName.text.toString().trim()
                val address = etAddress.text.toString().trim()

                if (isMandatory && doc.isEmpty()) {
                    Toast.makeText(this, tr(R.string.c_el_documento_es_obligatorio), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                
                finalizeEmissionWithDetails(items, docType, doc, name, address)
            }
            .setNegativeButton(tr(R.string.c_atras), null)
            .show()
    }

    private fun ejecutarConsultaDocumento(code: String, token: String, etName: android.widget.EditText, etAddress: android.widget.EditText, progress: View) {
        lifecycleScope.launch {
            try {
                progress.visibility = View.VISIBLE
                if (code.length == 8) {
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarDni(code, token) }
                    if (res.success && res.data != null) {
                        val fullName = res.data.nombreCompleto ?: res.data.nombre_completo ?: 
                                     "${res.data.nombres ?: res.data.nombre ?: ""} ${res.data.apellidoPaterno ?: ""} ${res.data.apellidoMaterno ?: ""}"
                        etName.setText(fullName.trim().uppercase())
                    } else {
                        Toast.makeText(this@SalesHistoryActivity, tr(R.string.c_dni_no_encontrado), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarRuc(code, token) }
                    if (res.success && res.data != null) {
                        val bizName = res.data.razonSocial ?: res.data.razon_social ?: res.data.nombre_o_razon_social
                        val bizAddr = res.data.direccion ?: res.data.direccion_completa
                        etName.setText(bizName?.uppercase())
                        etAddress.setText(bizAddr?.uppercase())
                    } else {
                        Toast.makeText(this@SalesHistoryActivity, tr(R.string.c_ruc_no_encontrado_o_invalido), Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("SalesHistory", "Error en consulta: ${e.message}")
                Toast.makeText(this@SalesHistoryActivity, tr(R.string.c_error_de_conexion_con_sunat_reniec), Toast.LENGTH_SHORT).show()
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun finalizeEmissionWithDetails(items: List<SaleEntity>, docType: String, cDoc: String, cName: String, cAddress: String) {
        if (docType != "NOTA_VENTA") {
            Toast.makeText(
                this,
                tr(R.string.c_boleta_y_factura_electronica_estaran_dis_2),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val docPrefs = getSharedPreferences("DocumentPrefs", MODE_PRIVATE)
        val series = when(docType) {
            "BOLETA" -> "B001"
            "FACTURA" -> "F001"
            else -> "NV01"
        }
        val nextCorrelative = docPrefs.getInt("last_${docType.lowercase()}", 0) + 1

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                items.forEach { sale ->
                    sale.documentType = docType
                    sale.series = series
                    sale.correlative = nextCorrelative
                    sale.customerDoc = cDoc
                    sale.customerName = cName
                    sale.customerAddress = cAddress
                    sale.isSynced = false
                    database.saleDao().update(sale)
                }
                
                docPrefs.edit().putInt("last_${docType.lowercase()}", nextCorrelative).apply()
                SyncManager(this@SalesHistoryActivity).scheduleOfflineSync()

                withContext(Dispatchers.Main) {
                    shareTicket(items) // Reutiliza la función que genera el PDF
                    loadData()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun shareTicket(items: List<SaleEntity>) {
        val pdfFile = ComprobantePdfGenerator(this).generateComprobantePdf(items)
        if (pdfFile != null && pdfFile.exists()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", pdfFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, tr(R.string.c_enviar_comprobante_pdf)))
        } else {
            Toast.makeText(this, tr(R.string.c_error_al_generar_comprobante), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(items: List<SaleEntity>) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_venta))
            .setMessage(tr(R.string.c_deseas_anular_esta_venta_el_stock))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                deleteTransaction(items)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun deleteTransaction(items: List<SaleEntity>) {
        lifecycleScope.launch(Dispatchers.IO) {
            items.forEach { sale ->
                // Anular la línea y devolver su stock van juntos. Solo se devuelve el stock: precioCosto
                // es el costo UNITARIO y no cambia al anular (antes se le sumaba costo × cantidad).
                database.runInTransaction {
                    sale.isDeleted = true
                    sale.isSynced = false
                    database.saleDao().update(sale)
                    if (sale.productId.isNotBlank()) {
                        database.productDao().adjustStock(sale.productId, sale.cantidad)
                    }
                }

                val log = MovementLogEntity(
                    type = "SALE_DELETED",
                    title = "Venta Eliminada",
                    description = "${sale.cantidad} x ${sale.nombreProducto}",
                    value = "ANULADO",
                    colorHex = "#95A5A6",
                    iconRes = android.R.drawable.ic_menu_close_clear_cancel
                )
                database.movementLogDao().insert(log)
                SyncManager(this@SalesHistoryActivity).syncLogToCloud(log)
            }
            SyncManager(this@SalesHistoryActivity).scheduleOfflineSync()
            withContext(Dispatchers.Main) { loadData() }
        }
    }

    private fun showDeleteAllConfirmation() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_vaciar_historial))
            .setMessage(tr(R.string.c_estas_seguro_de_que_deseas_borrar_2))
            .setPositiveButton(tr(R.string.c_vaciar_todo)) { _, _ ->
                deleteAllSales()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun deleteAllSales() {
        lifecycleScope.launch(Dispatchers.IO) {
            database.saleDao().deleteAllSales()
            SyncManager(this@SalesHistoryActivity).scheduleOfflineSync()
            loadData()
        }
    }
}
