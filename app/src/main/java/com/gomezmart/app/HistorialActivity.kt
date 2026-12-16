package com.gomezmart.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.GravityCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gomezmart.app.adapter.HistorialAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CalculationEntity
import com.gomezmart.app.databinding.ActivityHistorialBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class HistorialActivity : BaseActivity() {

    private lateinit var binding: ActivityHistorialBinding
    private lateinit var adapter: HistorialAdapter
    private val database by lazy { AppDatabase.getDatabase(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHistorialBinding.inflate(layoutInflater)
            setContentView(binding.root)
            // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
            // y los botones de abajo bajo la barra de navegación.
            binding.drawerLayoutHistorial.getChildAt(0)?.let {
                (it as? android.view.ViewGroup)?.clipToPadding = false
                applyWindowInsets(it, applyTop = true, applyBottom = true)
            }

            setupRecyclerView()
            setupListeners()
            loadData()
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, tr(R.string.c_error_al_iniciar_historial, e.message), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun setupRecyclerView() {
        adapter = HistorialAdapter(
            items = emptyList(),
            onShare = { calculation -> shareTicket(calculation) },
            onLongClick = { calculation -> showDeleteConfirmation(calculation) }
        )
        binding.rvHistorial.layoutManager = LinearLayoutManager(this)
        binding.rvHistorial.adapter = adapter
    }

    private fun shareTicket(item: CalculationEntity) {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessName = prefs.getString("business_name", "Mi Negocio")
        val currency = prefs.getString("currency_symbol", "S/")

        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val fechaStr = sdf.format(Date(item.timestamp))

        val ticketBody = StringBuilder()
        ticketBody.append("📄 *TICKET DE VENTA* 📄\n")
        ticketBody.append("----------------------------\n")
        ticketBody.append("🏪 *$businessName*\n")
        ticketBody.append("📅 Fecha: $fechaStr\n\n")
        ticketBody.append("🛍️ *Producto:* ${item.nombre}\n")
        ticketBody.append(tr(R.string.c_categoria_3, item.categoria))
        ticketBody.append("🔢 Cantidad: ${item.unidades} uds\n")
        ticketBody.append("----------------------------\n")
        ticketBody.append("💰 *TOTAL: ${com.gomezmart.app.util.CurrencyManager.format(item.precioSugerido, currency ?: "S/")}*\n")
        ticketBody.append("----------------------------\n")
        ticketBody.append(tr(R.string.c_gracias_por_su_compra))

        val intent = Intent(Intent.ACTION_SEND)
        intent.type = "text/plain"
        intent.putExtra(Intent.EXTRA_TEXT, ticketBody.toString())
        
        // Abrir selector de aplicaciones (WhatsApp, Telegram, etc.)
        startActivity(Intent.createChooser(intent, tr(R.string.c_enviar_ticket_por)))
    }

    private fun setupListeners() {
        binding.btnBackHistorial.setOnClickListener { finish() }

        // Abrir barra lateral
        binding.btnOpenMenuHistorial.setOnClickListener {
            binding.drawerLayoutHistorial.openDrawer(GravityCompat.START)
        }

        // Manejar clics en el menú de la barra lateral
        binding.navigationViewHistorial.setNavigationItemSelectedListener { menuItem ->
            when (menuItem.itemId) {
                R.id.menu_clear_history -> {
                    showDeleteAllConfirmation()
                    binding.drawerLayoutHistorial.closeDrawer(GravityCompat.START)
                    true
                }
                else -> false
            }
        }

        binding.etSearchHistorial.addTextChangedListener { text ->
            searchData(text.toString())
        }

        binding.chipGroupCategorias.setOnCheckedStateChangeListener { _, checkedIds ->
            if (checkedIds.isEmpty() || checkedIds.contains(R.id.chipTodos)) {
                loadData()
            } else {
                val chipId = checkedIds.first()
                val categoria = when (chipId) {
                    R.id.chipAbarrotes -> "Abarrotes"
                    R.id.chipAlimentos -> "Alimentos"
                    R.id.chipBelleza -> "Belleza y Cosméticos"
                    R.id.chipCalzado -> "Calzado"
                    R.id.chipElectronica -> "Electrónica"
                    R.id.chipFarmacia -> "Farmacia y Salud"
                    R.id.chipFerreteria -> "Ferretería"
                    R.id.chipHogar -> "Hogar"
                    R.id.chipJugueteria -> "Juguetería"
                    R.id.chipLibreria -> tr(R.string.c_libreria_y_utiles)
                    R.id.chipMascotas -> "Mascotas"
                    R.id.chipRegalos -> "Regalos y Novedades"
                    R.id.chipRepuestos -> "Repuestos Automotriz"
                    R.id.chipRopa -> "Ropa"
                    else -> ""
                }
                filterByCategory(categoria)
            }
        }
    }

    private fun loadData() {
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    database.calculationDao().allCalculations
                }
                updateUI(list)
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@HistorialActivity, tr(R.string.c_error_al_cargar_datos), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun searchData(query: String) {
        if (query.isBlank()) {
            loadData()
            return
        }
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    database.calculationDao().searchCalculations("%$query%")
                }
                updateUI(list)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun filterByCategory(categoria: String) {
        lifecycleScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    database.calculationDao().getCalculationsByCategory(categoria)
                }
                updateUI(list)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun updateUI(list: List<CalculationEntity>) {
        adapter.updateList(list)
        binding.layoutEmptyHistorial.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showDeleteConfirmation(calculation: CalculationEntity) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_registro))
            .setMessage(tr(R.string.c_estas_seguro_de_que_deseas_eliminar_2, calculation.nombre))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ -> deleteItem(calculation) }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun deleteItem(calculation: CalculationEntity) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                database.calculationDao().delete(calculation)
                withContext(Dispatchers.Main) {
                    loadData()
                    Toast.makeText(this@HistorialActivity, tr(R.string.c_analisis_eliminado), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    private fun showDeleteAllConfirmation() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_limpiar_historial))
            .setMessage(tr(R.string.c_estas_seguro_de_que_deseas_borrar))
            .setPositiveButton(tr(R.string.c_limpiar_todo)) { _, _ -> deleteAllItems() }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun deleteAllItems() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                database.calculationDao().deleteAllCalculations()
                withContext(Dispatchers.Main) {
                    loadData()
                    Toast.makeText(this@HistorialActivity, tr(R.string.c_historial_vaciado), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }
}
