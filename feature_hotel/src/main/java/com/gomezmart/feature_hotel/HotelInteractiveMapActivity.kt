package com.gomezmart.feature_hotel

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Html
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.android.material.button.MaterialButton
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelMaintenanceEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomLayoutEntity
import com.gomezmart.app.databinding.ActivityHotelInteractiveMapBinding
import com.gomezmart.app.databinding.DialogAddRoomBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import com.gomezmart.app.util.tr

class HotelInteractiveMapActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelInteractiveMapBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    
    private var allRooms: List<HotelRoomEntity> = emptyList()
    private var allLayouts: List<HotelRoomLayoutEntity> = emptyList()
    private var latestBookings: List<HotelBookingEntity> = emptyList()
    private var latestMaintenance: List<HotelMaintenanceEntity> = emptyList()
    private var currentFloor = 1
    private var pendingPhotoCallback: ((String) -> Unit)? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            val savedPath = try {
                val inputStream = contentResolver.openInputStream(it)
                val file = File(getExternalFilesDir(null), "room_${System.currentTimeMillis()}.jpg")
                FileOutputStream(file).use { out -> inputStream?.copyTo(out) }
                inputStream?.close()
                file.absolutePath
            } catch (e: Exception) {
                null
            }
            if (savedPath != null) {
                pendingPhotoCallback?.invoke(savedPath)
                pendingPhotoCallback = null
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHotelInteractiveMapBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.appBarMap, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.btnEditThisFloor, applyTop = false, applyBottom = true)

        setupToolbar()
        setupListeners()
        observeData()
    }

    private fun setupToolbar() {
        binding.toolbarMap.setNavigationOnClickListener { finish() }
    }

    private fun setupListeners() {
        binding.btnEditThisFloor.setOnClickListener {
            com.gomezmart.app.util.NexiFloatingCompanionHelper.getCompanion(this)?.animateHideForPrivateSection()
            val intent = Intent(this, HotelMapEditorActivity::class.java)
            intent.putExtra("FLOOR_ID", currentFloor)
            binding.root.postDelayed({
                if (!isFinishing && !isDestroyed) startActivity(intent)
            }, 240L)
        }

        binding.mapViewInteractive.isEditMode = false
        binding.mapViewInteractive.onRoomClicked = { roomId ->
            lifecycleScope.launch {
                val room = database.hotelDao().getRoomById(roomId)
                val reports = database.hotelDao().getPendingMaintenanceForRoom(roomId).first()
                val bookings = database.hotelDao().getAllBookings().first()
                val hasRes = bookings.any { it.roomId == roomId && it.status == "CONFIRMED" }
                room?.let { showRoomActionDialog(it, reports.isNotEmpty(), hasRes) }
            }
        }
    }

    private fun observeData() {
        lifecycleScope.launch {
            combine(
                database.hotelDao().getAllRooms(),
                database.hotelDao().getAllLayouts(),
                database.hotelDao().getAllBookings(),
                database.hotelDao().getAllMaintenanceReports()
            ) { rooms, layouts, bookings, maintenance ->
                MapDataContainer(rooms, layouts, bookings, maintenance)
            }.collectLatest { data ->
                allRooms = data.rooms
                allLayouts = data.layouts
                latestBookings = data.bookings
                latestMaintenance = data.maintenance

                val floorsFromRooms = allRooms.map { it.floor }
                val floorsFromLayouts = allLayouts.map { it.floorId }
                val floors = (floorsFromRooms + floorsFromLayouts).distinct().sorted()
                
                updateFloorSelector(if (floors.isEmpty()) listOf(1) else floors)
                updateMap(latestBookings, latestMaintenance)
            }
        }
    }

    private data class MapDataContainer(
        val rooms: List<HotelRoomEntity>,
        val layouts: List<HotelRoomLayoutEntity>,
        val bookings: List<HotelBookingEntity>,
        val maintenance: List<HotelMaintenanceEntity>
    )

    private fun updateFloorSelector(floors: List<Int>) {
        binding.layoutFloorsMap.removeAllViews()
        val density = resources.displayMetrics.density
        
        for (floor in floors) {
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                val heightSize = (40 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightSize).apply { 
                    setMargins((6 * density).toInt(), 0, (6 * density).toInt(), 0) 
                }
                text = tr(R.string.c_piso, floor)
                textSize = 12f
                insetTop = 0; insetBottom = 0
                setPadding((16 * density).toInt(), 0, (16 * density).toInt(), 0)
                
                if (floor == currentFloor) {
                    setBackgroundColor(ContextCompat.getColor(context, R.color.purple_600))
                    setTextColor(Color.WHITE)
                    strokeWidth = 0
                } else {
                    setBackgroundColor(Color.WHITE)
                    setTextColor(ContextCompat.getColor(context, R.color.slate_600))
                    strokeColor = ContextCompat.getColorStateList(context, R.color.slate_200)
                }
                
                setOnClickListener {
                    currentFloor = floor
                    updateFloorSelector(floors)
                    updateMap(latestBookings, latestMaintenance)
                }
            }
            binding.layoutFloorsMap.addView(btn)
        }
    }

    private fun updateMap(bookings: List<HotelBookingEntity>, maintenance: List<HotelMaintenanceEntity>) {
        val floorLayouts = allLayouts.filter { it.floorId == currentFloor }
        binding.mapViewInteractive.layoutElements = floorLayouts.toMutableList()
        
        binding.mapViewInteractive.roomStatuses = allRooms.associate { it.id to it.status }
        binding.mapViewInteractive.roomNames = allRooms.associate { it.id to it.number }
        binding.mapViewInteractive.roomsWithFailures = maintenance.filter { it.status == "PENDING" }.map { it.roomId }.toSet()
        binding.mapViewInteractive.roomsReserved = bookings.filter { it.status == "CONFIRMED" }.map { it.roomId }.toSet()
        
        binding.mapViewInteractive.invalidate()
        
        if (floorLayouts.isEmpty()) {
            binding.layoutEmptyMap.visibility = View.VISIBLE
            binding.mapViewInteractive.visibility = View.GONE
        } else {
            binding.layoutEmptyMap.visibility = View.GONE
            binding.mapViewInteractive.visibility = View.VISIBLE
        }
    }

    private fun showRoomActionDialog(room: HotelRoomEntity, hasFailure: Boolean, hasRes: Boolean) {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val startOfToday = cal.timeInMillis
        val needsCleaning = room.status == "DIRTY" || room.lastCleaned < startOfToday

        val options = mutableListOf<String>()
        if ((room.status == "FREE" || room.status == "DIRTY") && !hasRes) options.add("Check-in Rápido")
        options.add(if (needsCleaning) "Limpieza Realizada" else "Solicitar Aseo (Manual)")
        options.add(if (hasFailure) "Marcar como Reparada ✅" else "Reportar Falla 🛠️")
        options.add("Editar Información")
        if (room.status == "OCCUPIED") options.add("Gestionar Habitación")

        val descriptionText = StringBuilder()
        if (!room.description.isNullOrEmpty()) descriptionText.append("<br><small>📝 ${room.description}</small>")
        if (!room.specificDescription.isNullOrEmpty()) descriptionText.append("<br><small>✨ ${room.specificDescription}</small>")

        val titleHtml = "<b>Habitación ${room.number}</b>$descriptionText"

        AlertDialog.Builder(this)
            .setTitle(Html.fromHtml(titleHtml, Html.FROM_HTML_MODE_LEGACY))
            .setItems(options.toTypedArray()) { _, w ->
                when (options[w]) {
                    "Check-in Rápido" -> {
                        val i = Intent(this, HotelCheckInActivity::class.java)
                        i.putExtra("ROOM_ID", room.id); i.putExtra("ROOM_NUMBER", room.number); i.putExtra("BASE_RATE", room.baseRate)
                        startActivity(i)
                    }
                    "Gestionar Habitación" -> {
                        val intent = Intent(this, HotelManageRoomActivity::class.java)
                        intent.putExtra("ROOM_ID", room.id); intent.putExtra("ROOM_NUMBER", room.number)
                        startActivity(intent)
                    }
                    "Limpieza Realizada" -> {
                        lifecycleScope.launch {
                            val nextStatus = if (room.status == "OCCUPIED" || room.status == "RESERVED") room.status else "FREE"
                            val updatedRoom = room.copy(status = nextStatus, lastCleaned = System.currentTimeMillis())
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(applicationContext).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelInteractiveMapActivity, tr(R.string.c_habitacion_marcada_como_limpia), Toast.LENGTH_SHORT).show()
                        }
                    }
                    "Solicitar Aseo (Manual)" -> {
                        lifecycleScope.launch {
                            val nextStatus = if (room.status == "FREE") "DIRTY" else room.status
                            val updatedRoom = room.copy(status = nextStatus, lastCleaned = 0L)
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(applicationContext).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelInteractiveMapActivity, tr(R.string.c_solicitud_de_aseo_registrada), Toast.LENGTH_SHORT).show()
                        }
                    }
                    "Marcar como Reparada ✅" -> {
                        lifecycleScope.launch {
                            val reports = database.hotelDao().getPendingMaintenanceForRoom(room.id).first()
                            val sm = SyncManager(applicationContext)
                            reports.forEach { report ->
                                val fixed = report.copy(status = "FIXED")
                                database.hotelDao().updateMaintenanceReport(fixed)
                                sm.syncHotelMaintenanceToCloud(fixed)
                            }
                            Toast.makeText(this@HotelInteractiveMapActivity, tr(R.string.c_falla_marcada_como_reparada), Toast.LENGTH_SHORT).show()
                        }
                    }
                    "Reportar Falla 🛠️" -> {
                        val intent = Intent(this, HotelMaintenanceActivity::class.java)
                        intent.putExtra("REPORT_ROOM_ID", room.id)
                        startActivity(intent)
                    }
                    "Editar Información" -> {
                        showEditRoomDialog(room)
                    }
                }
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun showEditRoomDialog(room: HotelRoomEntity) {
        val dialogBinding = DialogAddRoomBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog)
            .setView(dialogBinding.root)
            .create()

        var selectedFloor = room.floor.coerceAtLeast(1)
        var tempPhotoPath: String? = room.photoPath
        var photoCleared = false

        dialogBinding.tvTitleDialog.text = tr(R.string.c_editar_habitacion)
        dialogBinding.tvSubtitleDialog.text = tr(R.string.c_actualiza_los_datos_y_foto_de)
        dialogBinding.cardToggleAddMode.visibility = View.GONE
        dialogBinding.layoutRoomBulk.visibility = View.GONE
        dialogBinding.btnSaveAndNext.visibility = View.GONE
        dialogBinding.scrollQuickPrices.visibility = View.GONE

        val updatePhotoUi = {
            val localFile = tempPhotoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            val remoteUrl = if (!photoCleared) room.photoUrl?.takeIf { it.isNotBlank() } else null
            val source: Any? = localFile ?: remoteUrl
            if (source != null) {
                dialogBinding.ivRoomPhoto.scaleType = ImageView.ScaleType.CENTER_CROP
                dialogBinding.ivRoomPhoto.setPadding(0, 0, 0, 0)
                dialogBinding.ivRoomPhoto.imageTintList = null
                Glide.with(this).load(source).centerCrop().into(dialogBinding.ivRoomPhoto)
                dialogBinding.tvPhotoTitle.text = tr(R.string.c_foto_lista)
                dialogBinding.tvPhotoHint.text = tr(R.string.c_visible_para_tus_clientes_en_el)
                dialogBinding.tvPhotoActionBtn.text = tr(R.string.c_cambiar)
                dialogBinding.btnClearRoomPhoto.visibility = View.VISIBLE
                dialogBinding.cardRoomPhoto.strokeColor = ContextCompat.getColor(this, R.color.emerald_200)
            } else {
                Glide.with(this).clear(dialogBinding.ivRoomPhoto)
                dialogBinding.ivRoomPhoto.setImageResource(android.R.drawable.ic_menu_camera)
                dialogBinding.ivRoomPhoto.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = (13 * resources.displayMetrics.density).toInt()
                dialogBinding.ivRoomPhoto.setPadding(pad, pad, pad, pad)
                dialogBinding.ivRoomPhoto.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
                dialogBinding.tvPhotoTitle.text = tr(R.string.c_foto_de_la_habitacion)
                dialogBinding.tvPhotoHint.text = tr(R.string.c_recomendada_para_mostrarla_en_el_mercado)
                dialogBinding.tvPhotoActionBtn.text = tr(R.string.c_subir_2)
                dialogBinding.btnClearRoomPhoto.visibility = View.GONE
                dialogBinding.cardRoomPhoto.strokeColor = ContextCompat.getColor(this, R.color.slate_200)
            }
        }
        updatePhotoUi()

        dialogBinding.cardRoomPhoto.setOnClickListener {
            pendingPhotoCallback = { savedPath ->
                tempPhotoPath = savedPath
                photoCleared = false
                updatePhotoUi()
            }
            pickImageLauncher.launch("image/*")
        }
        dialogBinding.btnClearRoomPhoto.setOnClickListener {
            tempPhotoPath = null
            photoCleared = true
            updatePhotoUi()
        }

        dialogBinding.tvFloorValue.text = selectedFloor.toString()
        dialogBinding.btnFloorMinus.setOnClickListener {
            if (selectedFloor > 1) {
                selectedFloor--
                dialogBinding.tvFloorValue.text = selectedFloor.toString()
            }
        }
        dialogBinding.btnFloorPlus.setOnClickListener {
            if (selectedFloor < 50) {
                selectedFloor++
                dialogBinding.tvFloorValue.text = selectedFloor.toString()
            }
        }

        dialogBinding.etRoomNumber.setText(room.number)
        dialogBinding.etRoomPrice.setText(room.baseRate.toString())
        dialogBinding.etGlobalDescription.setText(room.description)
        dialogBinding.etSpecificDescription.setText(room.specificDescription)
        dialogBinding.btnSaveRoom.text = tr(R.string.c_actualizar)

        val typeChipId = when {
            room.type.equals("Doble", ignoreCase = true) || room.type.equals("DOUBLE", ignoreCase = true) -> R.id.chipTypeDouble
            room.type.equals("Matrimonial", ignoreCase = true) -> R.id.chipTypeMatrimonial
            room.type.equals("Suite", ignoreCase = true) -> R.id.chipTypeSuite
            else -> R.id.chipTypeSimple
        }
        dialogBinding.chipGroupRoomType.check(typeChipId)

        val hasOptional = !room.description.isNullOrBlank() || !room.specificDescription.isNullOrBlank()
        dialogBinding.layoutOptionalContent.visibility = if (hasOptional) View.VISIBLE else View.GONE
        dialogBinding.tvOptionalToggleAction.text = if (hasOptional) "Ocultar" else "Agregar +"
        dialogBinding.cardOptionalHeader.setOnClickListener {
            val showing = dialogBinding.layoutOptionalContent.visibility == View.VISIBLE
            dialogBinding.layoutOptionalContent.visibility = if (showing) View.GONE else View.VISIBLE
            dialogBinding.tvOptionalToggleAction.text = if (showing) "Agregar +" else "Ocultar"
        }

        val amenityChips = listOf(
            dialogBinding.chipAmenityWifi,
            dialogBinding.chipAmenityTv,
            dialogBinding.chipAmenityBath,
            dialogBinding.chipAmenityHotWater,
            dialogBinding.chipAmenityAc,
            dialogBinding.chipAmenityBalcony
        )
        val initialGlobal = room.description ?: ""
        val savedAmenities = com.gomezmart.app.util.HotelRoomAmenities.decode(room.amenities)
        amenityChips.forEach { chip ->
            val label = chip.text.toString()
            chip.isChecked = if (savedAmenities.isNotEmpty()) {
                savedAmenities.any { it.equals(label, ignoreCase = true) }
            } else {
                initialGlobal.contains(label, ignoreCase = true)
            }
            chip.setOnCheckedChangeListener { _, isChecked ->
                val currentItems = dialogBinding.etGlobalDescription.text.toString()
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toMutableList()
                if (isChecked) {
                    if (currentItems.none { it.equals(label, ignoreCase = true) }) {
                        currentItems.add(label)
                    }
                } else {
                    currentItems.removeAll { it.equals(label, ignoreCase = true) }
                }
                dialogBinding.etGlobalDescription.setText(currentItems.joinToString(", "), false)
            }
        }

        val globalDescs = allRooms.mapNotNull { it.description }.filter { it.isNotEmpty() }.distinct()
        val adapterDescs = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, globalDescs)
        dialogBinding.etGlobalDescription.setAdapter(adapterDescs)

        dialogBinding.btnCancelRoom.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSaveRoom.setOnClickListener {
            val num = dialogBinding.etRoomNumber.text.toString().trim()
            val price = dialogBinding.etRoomPrice.text.toString().toDoubleOrNull() ?: 0.0
            val type = when (dialogBinding.chipGroupRoomType.checkedChipId) {
                R.id.chipTypeDouble -> "Doble"
                R.id.chipTypeMatrimonial -> "Matrimonial"
                R.id.chipTypeSuite -> "Suite"
                else -> "Simple"
            }
            val globalDesc = dialogBinding.etGlobalDescription.text.toString().trim()
            val specificDesc = dialogBinding.etSpecificDescription.text.toString().trim()

            if (num.isEmpty()) {
                dialogBinding.layoutRoomNumber.error = tr(R.string.c_ingresa_el_numero_de_habitacion)
                return@setOnClickListener
            }

            lifecycleScope.launch {
                val duplicate = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val existing = database.hotelDao().getRoomByNumber(num)
                    existing != null && existing.id != room.id
                }
                if (duplicate) {
                    dialogBinding.layoutRoomNumber.error = tr(R.string.c_esta_habitacion_ya_existe)
                    return@launch
                }

                // Mantiene la habitación ligada a su tipo (plan); el precio distinto queda como precio propio
                val roomType = com.gomezmart.app.data.HotelRoomTypeRepository.findOrCreateByName(applicationContext, type, price)
                val checkedAmenities = amenityChips.filter { it.isChecked }.map { it.text.toString() }
                val keptAmenities = com.gomezmart.app.util.HotelRoomAmenities.decode(room.amenities)
                    .filter { saved -> amenityChips.none { it.text.toString().equals(saved, ignoreCase = true) } }
                val updated = room.copy(
                    number = num,
                    floor = selectedFloor,
                    baseRate = price,
                    type = roomType.name,
                    roomTypeId = roomType.id,
                    hasCustomRate = roomType.baseRate > 0.0 && price > 0.0 && price != roomType.baseRate,
                    amenities = com.gomezmart.app.util.HotelRoomAmenities.encode(keptAmenities + checkedAmenities),
                    description = globalDesc,
                    specificDescription = specificDesc,
                    photoPath = if (photoCleared) null else tempPhotoPath,
                    photoUrl = if (photoCleared || tempPhotoPath != room.photoPath) null else room.photoUrl,
                    isSynced = false
                )
                database.hotelDao().updateRoom(updated)
                SyncManager(applicationContext).syncHotelRoomToCloud(updated)
                dialog.dismiss()
                Toast.makeText(this@HotelInteractiveMapActivity, tr(R.string.c_habitacion_actualizada), Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
