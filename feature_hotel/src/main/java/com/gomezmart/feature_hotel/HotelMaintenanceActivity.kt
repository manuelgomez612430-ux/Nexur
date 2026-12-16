package com.gomezmart.feature_hotel

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelMaintenanceEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.ActivityHotelMaintenanceBinding
import com.gomezmart.app.databinding.DialogAddHotelMaintenanceBinding
import com.gomezmart.app.databinding.ItemHotelMaintenanceBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class HotelMaintenanceActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelMaintenanceBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private lateinit var adapter: MaintenanceAdapter
    private var allRooms: List<HotelRoomEntity> = emptyList()

    private val requestCameraPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCamera()
        else Toast.makeText(this, tr(R.string.c_permiso_de_camara_necesario_para_tomar), Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHotelMaintenanceBinding.inflate(layoutInflater)
            setContentView(binding.root)

            applyWindowInsets(binding.appBarMaintenance, applyTop = true, applyBottom = false)
            applyWindowInsets(binding.rvMaintenance, applyTop = false, applyBottom = true)
            applyWindowInsetsMargins(binding.fabAddReport, applyTop = false, applyBottom = true)

            binding.toolbarMaintenance.setNavigationOnClickListener { finish() }
            setupToolbarMenu()

            setupRecyclerView()
            loadData()

            binding.fabAddReport.setOnClickListener { showAddReportDialog() }
            binding.btnEmptyAddReport.setOnClickListener { showAddReportDialog() }

            val autoRoomId = intent.getStringExtra("REPORT_ROOM_ID")
            if (autoRoomId != null) {
                lifecycleScope.launch {
                    val rooms = database.hotelDao().getAllRoomsOnce()
                    allRooms = rooms
                    adapter.updateRooms(rooms)
                    val targetRoom = rooms.find { it.id == autoRoomId }
                    if (targetRoom != null && !isFinishing && !isDestroyed) {
                        showAddReportDialog(targetRoom)
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("HotelMaintenance", "Error al iniciar HotelMaintenanceActivity", e)
            Toast.makeText(this, tr(R.string.c_error_al_abrir_mantenimiento, e.message), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onDestroy() {
        ivPreview = null
        super.onDestroy()
    }

    private fun setupToolbarMenu() {
        binding.toolbarMaintenance.inflateMenu(R.menu.menu_hotel_maintenance)
        binding.toolbarMaintenance.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_delete_all -> {
                    showDeleteAllConfirmation()
                    true
                }
                else -> false
            }
        }
    }

    private fun showDeleteAllConfirmation() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_borrar_todo_el_historial))
            .setMessage(tr(R.string.c_esta_accion_eliminara_todos_los_reportes))
            .setPositiveButton(tr(R.string.c_borrar_todo)) { _, _ ->
                lifecycleScope.launch {
                    val existing = database.hotelDao().getAllMaintenanceReports().first()
                    database.hotelDao().deleteAllMaintenanceReports()
                    val syncManager = SyncManager(applicationContext)
                    existing.forEach { report ->
                        syncManager.syncHotelMaintenanceToCloud(report.copy(isDeleted = true, isSynced = false))
                    }
                    syncManager.scheduleOfflineSync()
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@HotelMaintenanceActivity, tr(R.string.c_historial_eliminado), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun setupRecyclerView() {
        adapter = MaintenanceAdapter(
            onFixed = { report -> markAsFixed(report) }
        )
        binding.rvMaintenance.layoutManager = LinearLayoutManager(this)
        binding.rvMaintenance.adapter = adapter
    }

    private fun loadData() {
        lifecycleScope.launch {
            combine(
                database.hotelDao().getAllRooms(),
                database.hotelDao().getAllMaintenanceReports()
            ) { rooms, reports ->
                Pair(rooms, reports)
            }.collectLatest { (rooms, reports) ->
                allRooms = rooms
                adapter.updateRooms(rooms)
                val sorted = reports.sortedByDescending { it.timestamp }
                val isEmpty = sorted.isEmpty()
                binding.rvMaintenance.visibility = if (isEmpty) View.GONE else View.VISIBLE
                binding.layoutEmptyMaintenance.visibility = if (isEmpty) View.VISIBLE else View.GONE
                adapter.submitList(sorted)
            }
        }
    }

    private fun markAsFixed(report: HotelMaintenanceEntity) {
        lifecycleScope.launch {
            val updatedReport = report.copy(status = "FIXED")
            database.hotelDao().updateMaintenanceReport(updatedReport)
            SyncManager(applicationContext).syncHotelMaintenanceToCloud(updatedReport)
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@HotelMaintenanceActivity, tr(R.string.c_falla_marcada_como_solucionada), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private var currentPhotoPath: String? = null
    private var ivPreview: ImageView? = null
    private var onPhotoCapturedCallback: ((String) -> Unit)? = null

    private val takePhotoLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            currentPhotoPath?.let { path ->
                ivPreview?.let { view ->
                    view.visibility = View.VISIBLE
                    Glide.with(this).load(File(path)).into(view)
                }
                onPhotoCapturedCallback?.invoke(path)
            }
        }
    }

    private fun showAddReportDialog(preSelectedRoom: HotelRoomEntity? = null) {
        if (allRooms.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_primero_debes_registrar_habitaciones_en_2), Toast.LENGTH_SHORT).show()
            return
        }

        val db = DialogAddHotelMaintenanceBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog).setView(db.root).create()

        // Configurar selector de habitaciones
        val roomLabels = allRooms.map { "Habitación ${it.number}" }
        val adapterRooms = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, roomLabels)
        db.actvSelectRoom.setAdapter(adapterRooms)

        var selectedRoom: HotelRoomEntity = preSelectedRoom ?: allRooms.first()
        db.actvSelectRoom.setText(tr(R.string.c_habitacion, selectedRoom.number), false)

        db.actvSelectRoom.setOnItemClickListener { _, _, position, _ ->
            if (position in allRooms.indices) {
                selectedRoom = allRooms[position]
            }
        }

        // Plantillas rápidas (1 toque)
        fun appendOrSetTemplate(templateText: String) {
            val current = db.etMaintDesc.text?.toString()?.trim() ?: ""
            if (current.isEmpty()) {
                db.etMaintDesc.setText(templateText)
            } else if (!current.contains(templateText)) {
                db.etMaintDesc.setText("$current. $templateText")
            }
            db.etMaintDesc.setSelection(db.etMaintDesc.text?.length ?: 0)
            db.layoutMaintDesc.error = null
        }

        db.chipMaintDucha.setOnClickListener { appendOrSetTemplate(tr(R.string.c_fuga_o_goteo_de_agua_en)) }
        db.chipMaintFoco.setOnClickListener { appendOrSetTemplate(tr(R.string.c_foco_quemado_o_no_enciende_la)) }
        db.chipMaintTv.setOnClickListener { appendOrSetTemplate(tr(R.string.c_tv_no_sintoniza_o_control_remoto)) }
        db.chipMaintAire.setOnClickListener { appendOrSetTemplate(tr(R.string.c_aire_acondicionado_no_enfria_o_gotea)) }
        db.chipMaintPuerta.setOnClickListener { appendOrSetTemplate(tr(R.string.c_chapa_trabada_o_puerta_no_cierra)) }
        db.chipMaintInodoro.setOnClickListener { appendOrSetTemplate(tr(R.string.c_inodoro_atorado_o_perdida_de_agua)) }
        db.chipMaintEnchufe.setOnClickListener { appendOrSetTemplate(tr(R.string.c_tomacorriente_enchufe_sin_corriente_elec)) }

        // Manejo de fotos y vista previa
        ivPreview = db.ivMaintPhotoPreview
        onPhotoCapturedCallback = { path ->
            db.cardPhotoPreviewContainer.visibility = View.VISIBLE
            Glide.with(this).load(File(path)).into(db.ivMaintPhotoPreview)
        }

        db.cardTakePhotoAction.setOnClickListener {
            launchCamera()
        }

        db.btnRemoveMaintPhoto.setOnClickListener {
            currentPhotoPath = null
            db.cardPhotoPreviewContainer.visibility = View.GONE
        }

        db.btnCloseDialog.setOnClickListener { dialog.dismiss() }
        db.btnCancelMaint.setOnClickListener { dialog.dismiss() }

        db.btnSubmitMaint.setOnClickListener {
            val rawDesc = db.etMaintDesc.text?.toString()?.trim() ?: ""
            if (rawDesc.isEmpty()) {
                db.layoutMaintDesc.error = tr(R.string.c_por_favor_describe_brevemente_la_falla)
                return@setOnClickListener
            }

            val isUrgent = db.chipPriorityUrgent.isChecked
            val finalDescription = if (isUrgent) {
                if (rawDesc.startsWith("[URGENTE]")) rawDesc else "[URGENTE] $rawDesc"
            } else {
                rawDesc
            }

            saveReport(selectedRoom.id, finalDescription)
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            ivPreview = null
            onPhotoCapturedCallback = null
        }

        dialog.show()

        val width = (resources.displayMetrics.widthPixels * 0.95).toInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun launchCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestCameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
            return
        }
        try {
            val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)?.apply { mkdirs() }
                ?: File(filesDir, "camera_captures").apply { mkdirs() }
            val photoFile = File(dir, "maint_${System.currentTimeMillis()}.jpg")
            currentPhotoPath = photoFile.absolutePath
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", photoFile)
            intent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            takePhotoLauncher.launch(intent)
        } catch (_: Exception) {
            currentPhotoPath = null
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_camara_3), Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveReport(roomId: String, description: String) {
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val ownerId = bizPrefs.getString("collaborator_owner_id", null) ?: auth.currentUser?.uid
        val photoToSave = currentPhotoPath
        currentPhotoPath = null

        lifecycleScope.launch {
            val report = HotelMaintenanceEntity(
                roomId = roomId,
                description = description,
                photoPath = photoToSave,
                status = "PENDING"
            )
            database.hotelDao().insertMaintenanceReport(report)
            SyncManager(applicationContext).syncHotelMaintenanceToCloud(report)

            if (isCollab && !isGuestUser() && ownerId != null) {
                val collabName = getSharedPreferences("CollabPermissions", MODE_PRIVATE).getString("collab_name", "Un colaborador")
                val roomNum = allRooms.find { it.id == roomId }?.number ?: "?"

                val notificationMsg = mapOf(
                    "title" to "Reporte de Avería 🛠️",
                    "content" to "$collabName ha reportado una falla en la Habitación $roomNum: $description",
                    "timestamp" to FieldValue.serverTimestamp(),
                    "senderName" to collabName,
                    "roomId" to roomId
                )

                db.collection("users").document(ownerId).collection("messages").add(notificationMsg)
            }

            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@HotelMaintenanceActivity, tr(R.string.c_reporte_enviado_con_exito), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private class MaintenanceDiffCallback : DiffUtil.ItemCallback<HotelMaintenanceEntity>() {
        override fun areItemsTheSame(oldItem: HotelMaintenanceEntity, newItem: HotelMaintenanceEntity): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: HotelMaintenanceEntity, newItem: HotelMaintenanceEntity): Boolean = oldItem == newItem
    }

    inner class MaintenanceAdapter(
        private val onFixed: (HotelMaintenanceEntity) -> Unit
    ) : ListAdapter<HotelMaintenanceEntity, MaintenanceAdapter.ViewHolder>(MaintenanceDiffCallback()) {

        private var roomsMap: Map<String, HotelRoomEntity> = emptyMap()
        private val dateFormat = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        fun updateRooms(rooms: List<HotelRoomEntity>) {
            roomsMap = rooms.associateBy { it.id }
            notifyDataSetChanged()
        }

        inner class ViewHolder(val binding: ItemHotelMaintenanceBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemHotelMaintenanceBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val room = roomsMap[item.roomId]

            with(holder.binding) {
                tvRoomLabel.text = tr(R.string.c_habitacion, room?.number ?: "?")
                tvDescription.text = item.description
                tvTimestamp.text = tr(R.string.c_reportado, dateFormat.format(Date(item.timestamp)))

                val photoPath = item.photoPath
                if (!photoPath.isNullOrEmpty()) {
                    cardPhoto.visibility = View.VISIBLE
                    Glide.with(root.context).load(File(photoPath)).into(ivReportPhoto)
                } else {
                    cardPhoto.visibility = View.GONE
                }

                if (item.status == "FIXED") {
                    chipStatus.text = tr(R.string.c_solucionado)
                    chipStatus.setChipBackgroundColorResource(R.color.green_600)
                    btnMarkFixed.visibility = View.GONE
                    btnMarkFixed.setOnClickListener(null)
                } else {
                    chipStatus.text = tr(R.string.c_pendiente)
                    chipStatus.setChipBackgroundColorResource(R.color.orange_600)
                    btnMarkFixed.visibility = View.VISIBLE
                    btnMarkFixed.setOnClickListener { onFixed(item) }
                }
            }
        }
    }
}
