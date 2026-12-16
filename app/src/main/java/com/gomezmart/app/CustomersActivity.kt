package com.gomezmart.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CustomerEntity
import com.gomezmart.app.databinding.ActivityCustomersBinding
import com.gomezmart.app.databinding.ItemCustomerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import com.gomezmart.app.util.tr

class CustomersActivity : BaseActivity() {

    private lateinit var binding: ActivityCustomersBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: CustomersAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCustomersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        applyWindowInsets(binding.headerCustomers, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        setupRecyclerView()
        setupListeners()
        loadCustomers()
    }

    private fun setupRecyclerView() {
        adapter = CustomersAdapter(
            onDelete = { customer -> showDeleteConfirmation(customer) },
            onWhatsApp = { customer -> contactCustomer(customer) }
        )
        binding.rvCustomers.layoutManager = LinearLayoutManager(this)
        binding.rvCustomers.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBackCustomers.setOnClickListener { finish() }
        binding.btnHelpCustomers.setOnClickListener { showHelpDialog() }
        binding.fabAddCustomer.setOnClickListener { showAddCustomerDialog() }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_guia_de_clientes_vip))
            .setMessage(tr(R.string.c_registro_guarda_a_tus_clientes_frecuente) +
                    "• CONTACTO: Usa el botón de WhatsApp para saludarlos o enviarles promociones.\n" +
                    "• ELIMINAR: Mantén presionado el nombre del cliente para borrarlo de la lista.")
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun loadCustomers() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                database.customerDao().getAllCustomers()
            }
            adapter.submitList(list)
        }
    }

    private fun showAddCustomerDialog() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle(tr(R.string.c_nuevo_cliente))
        
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(60, 40, 60, 10)
        }
        
        val etNombre = EditText(this).apply { hint = "Nombre Completo" }
        val etTelefono = EditText(this).apply { hint = "Teléfono"; inputType = android.text.InputType.TYPE_CLASS_PHONE }
        val etDireccion = EditText(this).apply { hint = "Dirección (Opcional)" }
        
        layout.addView(etNombre)
        layout.addView(etTelefono)
        layout.addView(etDireccion)
        builder.setView(layout)

        builder.setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
            val nombre = etNombre.text.toString()
            val telf = etTelefono.text.toString()
            val dir = etDireccion.text.toString()
            
            if (nombre.isNotBlank() && telf.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    database.customerDao().insert(CustomerEntity(nombre = nombre, telefono = telf, direccion = dir, isSynced = false))
                    SyncManager(this@CustomersActivity).scheduleOfflineSync()
                    withContext(Dispatchers.Main) { loadCustomers() }
                }
            }
        }
        builder.setNegativeButton(tr(R.string.c_cancelar), null)
        builder.show()
    }

    private fun contactCustomer(customer: CustomerEntity) {
        val mensaje = "Hola ${customer.nombre}, un gusto saludarte. 👋"
        try {
            val finalNumber = com.gomezmart.app.util.CurrencyManager.formatWhatsAppNumber(customer.telefono, this)
            val url = "https://api.whatsapp.com/send?phone=$finalNumber&text=" + URLEncoder.encode(mensaje, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW)
            intent.data = Uri.parse(url)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_whatsapp), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(customer: CustomerEntity) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_cliente))
            .setMessage(tr(R.string.c_deseas_eliminar_a, customer.nombre))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    customer.isDeleted = true
                    customer.isSynced = false
                    database.customerDao().update(customer)
                    SyncManager(this@CustomersActivity).scheduleOfflineSync()
                    withContext(Dispatchers.Main) { loadCustomers() }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    inner class CustomersAdapter(
        private val onDelete: (CustomerEntity) -> Unit,
        private val onWhatsApp: (CustomerEntity) -> Unit
    ) : RecyclerView.Adapter<CustomersAdapter.ViewHolder>() {
        
        private var list: List<CustomerEntity> = emptyList()
        
        fun submitList(newList: List<CustomerEntity>) {
            list = newList
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemCustomerBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemCustomerBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val c = list[position]
            holder.b.tvCustomerName.text = c.nombre
            holder.b.tvCustomerPhone.text = c.telefono
            
            holder.b.btnCustomerWhatsApp.setOnClickListener { onWhatsApp(c) }
            holder.b.root.setOnLongClickListener {
                onDelete(c)
                true
            }
        }

        override fun getItemCount() = list.size
    }
}
