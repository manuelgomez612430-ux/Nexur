package com.gomezmart.feature_hotel

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.adapter.HotelToolAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelToolEntity
import com.gomezmart.app.databinding.ActivityHotelToolsBinding
import com.gomezmart.app.databinding.DialogAddHotelToolBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import com.gomezmart.app.util.tr

class HotelToolsActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelToolsBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: HotelToolAdapter
    private var deleteMenuItem: MenuItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHotelToolsBinding.inflate(layoutInflater)
            setContentView(binding.root)

            applyWindowInsets(binding.appBarTools, applyTop = true, applyBottom = false)
            applyWindowInsets(binding.rvTools, applyTop = false, applyBottom = true)
            applyWindowInsetsMargins(binding.fabAddTool, applyTop = false, applyBottom = true)

            setupToolbar()
            setupRecyclerView()
            loadData()
            
            binding.fabAddTool.setOnClickListener { showAddToolDialog() }
            binding.btnEmptyAddTool.setOnClickListener { showAddToolDialog() }

            checkIntroTutorial()
        } catch (e: Exception) {
            android.util.Log.e("HotelTools", "Error al iniciar HotelToolsActivity", e)
            Toast.makeText(this, tr(R.string.c_error_al_abrir_activos, e.message), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbarTools)
        binding.toolbarTools.setNavigationOnClickListener { 
            if (deleteMenuItem?.isVisible == true) {
                adapter.setSelectionMode(false)
                deleteMenuItem?.isVisible = false
            } else {
                finish() 
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_hotel_tools, menu)
        deleteMenuItem = menu?.findItem(R.id.action_delete_tools)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_delete_tools) {
            showBulkDeleteConfirmation()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showBulkDeleteConfirmation() {
        val selected = adapter.getSelectedTools()
        if (selected.isEmpty()) return

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_seleccionados))
            .setMessage(tr(R.string.c_estas_seguro_de_que_deseas_eliminar_3, selected.size))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch {
                    selected.forEach { tool ->
                        val updated = tool.copy(isDeleted = true)
                        database.hotelToolDao().updateTool(updated)
                        SyncManager(this@HotelToolsActivity).syncHotelToolToCloud(updated)
                    }
                    adapter.setSelectionMode(false)
                    deleteMenuItem?.isVisible = false
                    Toast.makeText(this@HotelToolsActivity, tr(R.string.c_activos_eliminados), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun checkIntroTutorial() {
        val prefs = getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE)
        if (!prefs.getBoolean("intro_shown", false)) {
            showIntroTutorial()
        }
    }

    private fun showIntroTutorial() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_guia_de_inventario))
            .setMessage(tr(R.string.c_bienvenido_al_control_de_activos) +
                    "IMPORTANCIA:\nEsta herramienta te permite asegurar que tus sábanas, toallas y herramientas estén siempre en óptimo estado.\n\n" +
                    "¿CÓMO EMPEZAR?\n1. Presiona el botón '+' abajo a la derecha.\n" +
                    "2. Asigna un código físico (ej: 'S-101') y su vida útil.\n" +
                    "GoMezMart te avisará 7, 5, 2 y 1 día antes de que venzan.")
            .setPositiveButton(tr(R.string.c_entendido)) { _, _ ->
                getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE).edit { putBoolean("intro_shown", true) }
            }
            .setCancelable(false)
            .show()
    }

    private fun checkCardTutorial() {
        val prefs = getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE)
        if (!prefs.getBoolean("card_tutorial_shown", false)) {
            showCardTutorial()
        }
    }

    private fun showCardTutorial() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_gestion_de_activos))
            .setMessage(tr(R.string.c_tiempo_de_uso_tiempo_transcurrido) +
                    "⏳ VIDA ÚTIL: Tiempo restante exacto.\n\n" +
                    "🔄 RENOVAR: Reinicia el contador al comprar uno nuevo.")
            .setPositiveButton(tr(R.string.c_excelente_2)) { _, _ ->
                getSharedPreferences("HotelToolsPrefs", MODE_PRIVATE).edit { putBoolean("card_tutorial_shown", true) }
            }
            .show()
    }

    private fun setupRecyclerView() {
        adapter = HotelToolAdapter(
            onRetire = { tool -> showRetireConfirmation(tool) },
            onRenew = { tool -> showRenewConfirmation(tool) },
            onSelectionChanged = { count ->
                deleteMenuItem?.isVisible = count > 0
            }
        )
        binding.rvTools.layoutManager = LinearLayoutManager(this)
        binding.rvTools.adapter = adapter
    }

    private fun showRenewConfirmation(tool: HotelToolEntity) {
        val title = if (tool.status == "RETIRED") "Reactivar" else "Renovar"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(tr(R.string.c_confirmas_la_renovacion_del_activo_el, tool.code))
            .setPositiveButton(tr(R.string.c_confirmar)) { _, _ ->
                lifecycleScope.launch {
                    val cal = Calendar.getInstance()
                    val now = cal.timeInMillis
                    
                    if (tool.maxUsageDays > 0) {
                        cal.add(Calendar.DAY_OF_YEAR, tool.maxUsageDays)
                    }
                    
                    val updatedTool = tool.copy(
                        registrationDate = now,
                        expiryDate = if (tool.maxUsageDays > 0) cal.timeInMillis else 0L,
                        status = "ACTIVE"
                    )
                    database.hotelToolDao().updateTool(updatedTool)
                    SyncManager(this@HotelToolsActivity).syncHotelToolToCloud(updatedTool)
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun loadData() {
        lifecycleScope.launch {
            database.hotelToolDao().getAllTools().collectLatest { tools ->
                val isEmpty = tools.isEmpty()
                binding.rvTools.visibility = if (isEmpty) View.GONE else View.VISIBLE
                binding.layoutEmptyTools.visibility = if (isEmpty) View.VISIBLE else View.GONE
                adapter.submitList(tools)
            }
        }
    }

    private fun showAddToolDialog() {
        val db = DialogAddHotelToolBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog).setView(db.root).create()

        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        var totalDays = 0
        var currentCategory = "General"
        var currentLocation = ""

        fun updateExpiryText() {
            if (totalDays <= 0) {
                db.tvExpiryCalc.text = tr(R.string.c_vida_util_ilimitada_sin_vencimiento)
                db.tvExpiryCalc.setTextColor(getColor(R.color.purple_700))
            } else {
                val cal = Calendar.getInstance()
                cal.add(Calendar.DAY_OF_YEAR, totalDays)
                val durationStr = when {
                    totalDays % 365 == 0 -> "${totalDays / 365} año(s)"
                    totalDays % 30 == 0 -> "${totalDays / 30} mes(es)"
                    else -> "$totalDays días"
                }
                db.tvExpiryCalc.text = tr(R.string.c_vence_el_en, sdf.format(cal.time), durationStr)
                db.tvExpiryCalc.setTextColor(getColor(R.color.purple_700))
            }
        }

        fun autoGenerateCode(prefix: String) {
            val cleanPrefix = prefix.trim().uppercase()
                .filter { it.isLetter() }
                .take(3)
                .ifEmpty { "ACT" }

            lifecycleScope.launch {
                val allTools = database.hotelToolDao().getAllActiveToolsOnce()
                val regex = Regex("^$cleanPrefix-(\\d+)$")
                var maxNum = 0
                allTools.forEach { t ->
                    val match = regex.find(t.code.uppercase())
                    if (match != null) {
                        val num = match.groupValues[1].toIntOrNull() ?: 0
                        if (num > maxNum) maxNum = num
                    }
                }
                val nextCode = String.format(Locale.US, "%s-%03d", cleanPrefix, maxNum + 1)
                db.etToolCode.setText(nextCode)
                db.layoutToolCode.error = null
            }
        }

        // --- PLANTILLAS RÁPIDAS (1 TOQUE) ---
        db.chipTplSabanas.setOnClickListener {
            db.etToolName.setText(tr(R.string.c_juego_de_sabanas))
            currentCategory = "Lencería"
            autoGenerateCode("SAB")
            db.chipLifespan1y.isChecked = true
            totalDays = 365
            db.layoutCustomDuration.visibility = View.GONE
            updateExpiryText()
        }

        db.chipTplToallas.setOnClickListener {
            db.etToolName.setText(tr(R.string.c_toallas_de_bano))
            currentCategory = "Lencería"
            autoGenerateCode("TOA")
            db.chipLifespan6m.isChecked = true
            totalDays = 180
            db.layoutCustomDuration.visibility = View.GONE
            updateExpiryText()
        }

        db.chipTplAspiradora.setOnClickListener {
            db.etToolName.setText(tr(R.string.c_aspiradora))
            currentCategory = "Limpieza"
            autoGenerateCode("ASP")
            db.chipLifespan2y.isChecked = true
            totalDays = 730
            db.layoutCustomDuration.visibility = View.GONE
            updateExpiryText()
        }

        db.chipTplTv.setOnClickListener {
            db.etToolName.setText(tr(R.string.c_control_remoto_tv))
            currentCategory = "Equipamiento"
            autoGenerateCode("CTR")
            db.chipLifespan1y.isChecked = true
            totalDays = 365
            db.layoutCustomDuration.visibility = View.GONE
            updateExpiryText()
        }

        db.chipTplHerramienta.setOnClickListener {
            db.etToolName.setText(tr(R.string.c_taladro_herramienta))
            currentCategory = "Mantenimiento"
            autoGenerateCode("HER")
            db.chipLifespan2y.isChecked = true
            totalDays = 730
            db.layoutCustomDuration.visibility = View.GONE
            updateExpiryText()
        }

        // --- BOTÓN GENERAR CÓDIGO ---
        db.btnGenerateCode.setOnClickListener {
            val name = db.etToolName.text?.toString()?.trim() ?: ""
            autoGenerateCode(name.ifEmpty { "ACT" })
        }

        // --- CHIPS DE VIDA ÚTIL ---
        db.chipGroupLifespan.setOnCheckedStateChangeListener { _, checkedIds ->
            when (checkedIds.firstOrNull()) {
                R.id.chipLifespanUnlimited -> {
                    totalDays = 0
                    db.layoutCustomDuration.visibility = View.GONE
                    updateExpiryText()
                }
                R.id.chipLifespan6m -> {
                    totalDays = 180
                    db.layoutCustomDuration.visibility = View.GONE
                    updateExpiryText()
                }
                R.id.chipLifespan1y -> {
                    totalDays = 365
                    db.layoutCustomDuration.visibility = View.GONE
                    updateExpiryText()
                }
                R.id.chipLifespan2y -> {
                    totalDays = 730
                    db.layoutCustomDuration.visibility = View.GONE
                    updateExpiryText()
                }
                R.id.chipLifespanCustom -> {
                    db.layoutCustomDuration.visibility = View.VISIBLE
                    val months = db.etToolMonths.text.toString().toIntOrNull() ?: 0
                    val days = db.etToolDays.text.toString().toIntOrNull() ?: 0
                    totalDays = (months * 30) + days
                    updateExpiryText()
                }
            }
        }

        // Escucha en inputs personalizados
        var isUpdatingCustom = false
        val customWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingCustom) return
                isUpdatingCustom = true
                val months = db.etToolMonths.text.toString().toIntOrNull() ?: 0
                val days = db.etToolDays.text.toString().toIntOrNull() ?: 0
                totalDays = (months * 30) + days
                updateExpiryText()
                isUpdatingCustom = false
            }
        }
        db.etToolMonths.addTextChangedListener(customWatcher)
        db.etToolDays.addTextChangedListener(customWatcher)

        // --- CHIPS DE UBICACIÓN ---
        db.chipGroupLocation.setOnCheckedStateChangeListener { _, checkedIds ->
            currentLocation = when (checkedIds.firstOrNull()) {
                R.id.chipLocAlmacen -> "Almacén Central"
                R.id.chipLocPiso1 -> "Piso 1"
                R.id.chipLocPiso2 -> "Piso 2"
                R.id.chipLocRecepcion -> "Recepción"
                R.id.chipLocGeneral -> "Uso General"
                else -> ""
            }
        }

        // --- AUTO SUGERIR CÓDIGO SI EL USUARIO ESCRIBE EL NOMBRE ---
        db.etToolName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val currentCode = db.etToolCode.text?.toString()?.trim() ?: ""
                val name = db.etToolName.text?.toString()?.trim() ?: ""
                if (currentCode.isEmpty() && name.isNotEmpty()) {
                    autoGenerateCode(name)
                }
            }
        }

        db.btnCloseDialog.setOnClickListener { dialog.dismiss() }
        db.btnCancelTool.setOnClickListener { dialog.dismiss() }

        // --- GUARDAR ---
        db.btnSaveTool.setOnClickListener {
            val code = db.etToolCode.text.toString().trim()
            val name = db.etToolName.text.toString().trim()

            if (name.isEmpty()) {
                db.layoutToolName.error = tr(R.string.c_ingresa_el_nombre_del_activo)
                return@setOnClickListener
            } else {
                db.layoutToolName.error = null
            }

            if (code.isEmpty()) {
                db.layoutToolCode.error = tr(R.string.c_ingresa_o_genera_un_codigo)
                return@setOnClickListener
            } else {
                db.layoutToolCode.error = null
            }

            lifecycleScope.launch {
                val existing = database.hotelToolDao().getToolByCode(code)
                if (existing != null) {
                    db.layoutToolCode.error = tr(R.string.c_codigo_en_uso_cambialo_o_pulsa)
                    return@launch
                }

                val cal = Calendar.getInstance()
                if (totalDays > 0) cal.add(Calendar.DAY_OF_YEAR, totalDays)

                val fullCategory = when {
                    currentCategory.isNotEmpty() && currentLocation.isNotEmpty() -> "$currentCategory · $currentLocation"
                    currentLocation.isNotEmpty() -> currentLocation
                    currentCategory.isNotEmpty() -> currentCategory
                    else -> null
                }

                val tool = HotelToolEntity(
                    code = code,
                    name = name,
                    maxUsageDays = totalDays,
                    expiryDate = if (totalDays > 0) cal.timeInMillis else 0L,
                    category = fullCategory
                )
                database.hotelToolDao().insertTool(tool)
                SyncManager(this@HotelToolsActivity).syncHotelToolToCloud(tool)
                dialog.dismiss()
                Toast.makeText(this@HotelToolsActivity, tr(R.string.c_activo_registrado_exitosamente, name, code), Toast.LENGTH_SHORT).show()
                checkCardTutorial()
            }
        }

        dialog.show()

        // --- HACER LA VENTANA MÁS ANCHA ---
        val width = (resources.displayMetrics.widthPixels * 0.95).toInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun showRetireConfirmation(tool: HotelToolEntity) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_dar_de_baja))
            .setMessage(tr(R.string.c_confirmas_que_el_activo_sera_retirado, tool.code))
            .setPositiveButton(tr(R.string.c_si_retirar)) { _, _ ->
                lifecycleScope.launch {
                    val updatedTool = tool.copy(status = "RETIRED")
                    database.hotelToolDao().updateTool(updatedTool)
                    SyncManager(this@HotelToolsActivity).syncHotelToolToCloud(updatedTool)
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }
}
