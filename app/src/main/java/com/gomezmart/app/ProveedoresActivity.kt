package com.gomezmart.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ProviderEntity
import com.gomezmart.app.databinding.ActivityProveedoresBinding
import com.gomezmart.app.databinding.ItemProveedorBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import com.gomezmart.app.util.tr

class ProveedoresActivity : BaseActivity() {

    private lateinit var binding: ActivityProveedoresBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: ProveedoresAdapter

    // Sync state
    private var isNetworkAvailable = false
    private var lastUnsyncedCount = 0
    private var currentIsSyncing = false
    private var syncStatusText = "Conectado"
    private var syncEventsJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProveedoresBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        applyWindowInsets(binding.headerProveedores, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        setupRecyclerView()
        setupListeners()
        setupNetworkMonitoring()
        setupSyncIndicator()
        loadProviders()
    }

    override fun onStart() {
        super.onStart()
        syncEventsJob?.cancel()
        syncEventsJob = lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.PROVIDERS ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    loadProviders()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        syncEventsJob?.cancel()
        syncEventsJob = null
    }

    private fun setupNetworkMonitoring() {
        val connectivityManager = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val networkRequest = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        connectivityManager.registerNetworkCallback(networkRequest, object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                runOnUiThread {
                    isNetworkAvailable = true
                    updateSyncIconState()
                }
            }

            override fun onLost(network: android.net.Network) {
                runOnUiThread {
                    isNetworkAvailable = false
                    updateSyncIconState()
                }
            }
        })
        
        val activeInfo = connectivityManager.activeNetworkInfo
        isNetworkAvailable = activeInfo != null && activeInfo.isConnected
    }

    private fun setupSyncIndicator() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        database.providerDao().getUnsyncedCount().observe(this) { count ->
            lastUnsyncedCount = count ?: 0
            updateSyncIconState()
        }

        androidx.work.WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("offline_sync")
            .observe(this) { infoList ->
                val isSyncing = infoList != null && infoList.any { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                updateSyncIconState(isSyncing)
            }

        binding.btnSyncIndicator.setOnClickListener {
            val networkStatus = if (isNetworkAvailable) "📡 Conectado" else "📵 Sin Internet"
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sincronizacion))
                .setMessage(tr(R.string.c_estado_red_deseas_forzar_la_subida, syncStatusText, networkStatus))
                .setPositiveButton(tr(R.string.c_sincronizar_todo)) { _, _ -> forceFullUpload() }
                .setNegativeButton(tr(R.string.c_cerrar), null).show()
        }
    }

    private fun updateSyncIconState(isSyncing: Boolean = currentIsSyncing) {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        currentIsSyncing = isSyncing
        val color: Int
        val animation: android.view.animation.Animation?
        val iconRes: Int
        
        when {
            isSyncing && isNetworkAvailable -> {
                syncStatusText = "Sincronizando..."
                color = androidx.core.content.ContextCompat.getColor(this, R.color.white)
                iconRes = android.R.drawable.stat_notify_sync
                animation = android.view.animation.RotateAnimation(0f, 360f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f).apply {
                    duration = 1000
                    repeatCount = android.view.animation.Animation.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                }
            }
            !isNetworkAvailable -> {
                syncStatusText = if (lastUnsyncedCount > 0) "Sin internet ($lastUnsyncedCount pendientes)" else "Sin conexión (modo local)"
                color = android.graphics.Color.parseColor("#FFCDD2")
                iconRes = android.R.drawable.ic_menu_upload
                animation = null
            }
            lastUnsyncedCount > 0 -> {
                syncStatusText = "Hay $lastUnsyncedCount cambios pendientes"
                color = android.graphics.Color.parseColor("#FFF9C4")
                iconRes = android.R.drawable.stat_notify_sync
                animation = null
            }
            else -> {
                syncStatusText = "Todo sincronizado"
                color = android.graphics.Color.WHITE
                iconRes = android.R.drawable.stat_sys_download_done
                animation = null
            }
        }

        binding.btnSyncIndicator.apply {
            setImageResource(iconRes)
            setColorFilter(color)
            clearAnimation()
            if (animation != null) startAnimation(animation)
        }
    }

    private fun forceFullUpload() {
        Toast.makeText(this, tr(R.string.c_iniciando_subida_forzada), Toast.LENGTH_SHORT).show()
        SyncManager(this).uploadAllLocalToCloud {
            Toast.makeText(this, tr(R.string.c_sincronizacion_finalizada), Toast.LENGTH_SHORT).show()
            updateSyncIconState()
        }
    }

    private fun setupRecyclerView() {
        adapter = ProveedoresAdapter(
            onDelete = { provider -> showDeleteConfirmation(provider) },
            onWhatsApp = { provider -> contactProvider(provider) }
        )
        binding.rvProveedores.layoutManager = LinearLayoutManager(this)
        binding.rvProveedores.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBackProveedores.setOnClickListener { finish() }
        binding.btnHelpProveedores.setOnClickListener { showHelpDialog() }
        binding.fabAddProveedor.setOnClickListener { showAddProviderDialog() }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_guia_de_proveedores))
            .setMessage(tr(R.string.c_registro_guarda_aqui_los_contactos_de) +
                    "• PEDIDOS: Toca el icono de WhatsApp para enviarles un mensaje rápido de consulta.\n" +
                    "• ORGANIZACIÓN: Clasifícalos por categoría para encontrarlos más rápido.")
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun loadProviders() {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                database.providerDao().getAllProviders()
            }
            adapter.submitList(list)
            binding.layoutEmptyProveedores.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun showAddProviderDialog() {
        val builder = AlertDialog.Builder(this)
        builder.setTitle(tr(R.string.c_nuevo_proveedor))
        
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(60, 40, 60, 10)
        }
        
        val etNombre = EditText(this).apply { hint = "Empresa / Nombre" }
        val etContacto = EditText(this).apply { hint = "Persona de contacto" }
        val etTelefono = EditText(this).apply { hint = "Teléfono"; inputType = android.text.InputType.TYPE_CLASS_PHONE }
        
        val spinner = Spinner(this)
        val categories = resources.getStringArray(R.array.categorias_array)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, categories)
        
        layout.addView(etNombre)
        layout.addView(etContacto)
        layout.addView(etTelefono)
        layout.addView(spinner)
        builder.setView(layout)

        builder.setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
            val nombre = etNombre.text.toString()
            val contacto = etContacto.text.toString()
            val telf = etTelefono.text.toString()
            val cat = spinner.selectedItem.toString()
            
            if (nombre.isNotBlank() && telf.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val provider = ProviderEntity(nombre = nombre, contacto = contacto, telefono = telf, categoria = cat, isSynced = false)
                    database.providerDao().insert(provider)
                    SyncManager(this@ProveedoresActivity).syncProviderToCloud(provider)
                    SyncManager(this@ProveedoresActivity).scheduleOfflineSync()
                    withContext(Dispatchers.Main) { loadProviders() }
                }
            }
        }
        builder.setNegativeButton(tr(R.string.c_cancelar), null)
        builder.show()
    }

    private fun contactProvider(provider: ProviderEntity) {
        val mensaje = "Hola ${provider.contacto}, te saludo de *GoMezMart*. Quisiera hacer una consulta sobre sus productos. 📦"
        try {
            val finalNumber = com.gomezmart.app.util.CurrencyManager.formatWhatsAppNumber(provider.telefono, this)
            val url = "https://api.whatsapp.com/send?phone=$finalNumber&text=" + URLEncoder.encode(mensaje, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW)
            intent.data = Uri.parse(url)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_whatsapp), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showDeleteConfirmation(provider: ProviderEntity) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_proveedor))
            .setMessage(tr(R.string.c_deseas_eliminar_a, provider.nombre))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    provider.isDeleted = true
                    provider.isSynced = false
                    database.providerDao().update(provider)
                    SyncManager(this@ProveedoresActivity).scheduleOfflineSync()
                    withContext(Dispatchers.Main) { loadProviders() }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    inner class ProveedoresAdapter(
        private val onDelete: (ProviderEntity) -> Unit,
        private val onWhatsApp: (ProviderEntity) -> Unit
    ) : RecyclerView.Adapter<ProveedoresAdapter.ViewHolder>() {
        
        private var list: List<ProviderEntity> = emptyList()
        
        fun submitList(newList: List<ProviderEntity>) {
            list = newList
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemProveedorBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemProveedorBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val p = list[position]
            holder.b.tvProvNombre.text = p.nombre
            holder.b.tvProvCategoria.text = tr(R.string.c_categoria_2, p.categoria)
            holder.b.tvProvContacto.text = tr(R.string.c_contacto, p.contacto)
            
            holder.b.btnProvWhatsApp.setOnClickListener { onWhatsApp(p) }
            holder.b.btnProvDelete.setOnClickListener { onDelete(p) }
        }

        override fun getItemCount() = list.size
    }
}
