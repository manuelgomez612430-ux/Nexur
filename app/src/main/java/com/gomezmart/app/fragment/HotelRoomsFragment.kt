package com.gomezmart.app.fragment

import android.content.Context
import com.gomezmart.app.data.HotelRoomLayoutEntity
import com.gomezmart.app.util.HotelMapView
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.MainActivity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Toast
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.android.material.button.MaterialButton
import com.google.android.material.shape.CornerSize
import android.content.res.ColorStateList
import android.net.Uri
import android.text.Html
import android.text.InputType
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import com.google.android.material.chip.Chip
import com.google.android.material.shape.CornerFamily
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import com.gomezmart.app.data.HotelRoomTypeRepository
import com.gomezmart.app.util.HotelRoomAmenities
import com.gomezmart.app.util.HotelRoomMarketplaceReadiness
import com.gomezmart.app.util.PaymentGuard
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelMaintenanceEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.adapter.HotelRoomAdapter
import com.gomezmart.app.adapter.RoomListItem
import com.gomezmart.app.adapter.RoomListType
import com.gomezmart.app.databinding.DialogAddRoomBinding
import com.gomezmart.app.databinding.DialogQuickHotelSetupBinding
import com.gomezmart.app.databinding.FragmentHotelRoomsBinding
import com.gomezmart.app.databinding.ItemFloorSetupRowBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import com.gomezmart.app.util.tr

class HotelRoomsFragment : Fragment() {

    companion object {
        private const val PREF_PHOTO_BANNER_DISMISSED = "photo_readiness_banner_dismissed"
    }

    private var _binding: FragmentHotelRoomsBinding? = null
    private val binding get() = _binding!!
    private val database by lazy { AppDatabase.getDatabase(requireActivity().applicationContext) }
    private lateinit var adapter: HotelRoomAdapter
    private var allRooms: List<HotelRoomEntity> = emptyList()
    private var roomTypes: List<HotelRoomTypeEntity> = emptyList()

    private var allLayouts: List<HotelRoomLayoutEntity> = emptyList()
    private var currentFloor = 1
    
    private var tempRoomPhotoPath: String? = null
    private var pendingPhotoPickerCallback: ((String) -> Unit)? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            val savedPath = saveImageToInternalStorage(it) ?: return@let
            pendingPhotoPickerCallback?.invoke(savedPath)
            pendingPhotoPickerCallback = null
        }
    }

    private fun saveImageToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = requireContext().contentResolver.openInputStream(uri)
            val file = File(requireContext().getExternalFilesDir(null), "room_${System.currentTimeMillis()}.jpg")
            val outputStream = FileOutputStream(file)
            inputStream?.copyTo(outputStream)
            inputStream?.close()
            outputStream.close()
            file.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    private fun hasRoomPhoto(room: HotelRoomEntity): Boolean {
        val hasLocal = !room.photoPath.isNullOrBlank() && File(room.photoPath).exists()
        val hasRemote = !room.photoUrl.isNullOrBlank()
        return hasLocal || hasRemote
    }

    private fun updatePhotoBannerVisibility() {
        val b = _binding ?: return
        val ctx = context ?: return
        val isCollab = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getBoolean("is_collaborator_mode", false)
        val isDismissed = ctx.getSharedPreferences("HotelPrefs", Context.MODE_PRIVATE)
            .getBoolean(PREF_PHOTO_BANNER_DISMISSED, false)
        val isListView = b.toggleViewMode.checkedButtonId != R.id.btnGraphView
        val missingCount = allRooms.count { !HotelRoomMarketplaceReadiness.isReady(it) }

        if (!isCollab && !isDismissed && isListView && allRooms.isNotEmpty() && missingCount > 0) {
            b.cardPhotoReadinessBanner.visibility = View.VISIBLE
            b.tvPhotoBannerTitle.text = if (missingCount == 1) {
                tr(R.string.c_1_habitacion_aun_no_sale_en)
            } else {
                tr(R.string.c_habitaciones_aun_no_salen_en_el, missingCount)
            }
            b.tvPhotoBannerSubtitle.text =
                tr(R.string.c_cada_una_necesita_fotos_y_sus, HotelRoomMarketplaceReadiness.MIN_PHOTOS)
        } else {
            b.cardPhotoReadinessBanner.visibility = View.GONE
        }
    }

    private fun dismissPhotoReadinessBanner() {
        val ctx = context ?: return
        ctx.getSharedPreferences("HotelPrefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_PHOTO_BANNER_DISMISSED, true)
            .apply()
        _binding?.cardPhotoReadinessBanner?.visibility = View.GONE
    }

    private fun launchBatchPhotoFill() {
        context ?: return
        val missingRooms = allRooms.filter { !hasRoomPhoto(it) }
        if (missingRooms.isEmpty()) {
            // Todas tienen foto principal: abrir la primera que aún no cumple (fotos extra o características)
            allRooms.firstOrNull { !HotelRoomMarketplaceReadiness.isReady(it) }?.let { showRoomDialog(it) }
            return
        }

        pendingPhotoPickerCallback = picker@{ savedPath ->
            val safeCtx = context ?: return@picker
            val latestMissing = allRooms.filter { !hasRoomPhoto(it) }
            if (latestMissing.isEmpty()) return@picker

            val applyPhotoToRooms: (List<HotelRoomEntity>) -> Unit = { targets ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val updatedList = targets.map {
                        it.copy(photoPath = savedPath, photoUrl = null, isSynced = false)
                    }
                    withContext(Dispatchers.IO) {
                        database.hotelDao().updateRooms(updatedList)
                    }
                    SyncManager(safeCtx.applicationContext).syncHotelRoomsBatchToCloud(updatedList)
                    context?.let { c ->
                        val msg = if (updatedList.size == 1) {
                            tr(R.string.c_foto_guardada_para_habitacion, updatedList.first().number)
                        } else {
                            "✓ Foto aplicada a ${updatedList.size} habitaciones"
                        }
                        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }

            if (latestMissing.size == 1) {
                applyPhotoToRooms(latestMissing)
            } else {
                val first = latestMissing.first()
                val sameType = latestMissing.filter { it.type.equals(first.type, ignoreCase = true) }
                val options = mutableListOf<Pair<String, List<HotelRoomEntity>>>()
                options.add(tr(R.string.c_solo_en_habitacion, first.number) to listOf(first))
                if (sameType.size > 1 && sameType.size < latestMissing.size) {
                    options.add(tr(R.string.c_en_todas_las_sin_foto, first.type, sameType.size) to sameType)
                }
                options.add(tr(R.string.c_en_todas_las_sin_foto_2, latestMissing.size) to latestMissing)

                AlertDialog.Builder(safeCtx)
                    .setTitle(tr(R.string.c_donde_aplicar_esta_foto))
                    .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                        applyPhotoToRooms(options[which].second)
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }
        }
        pickImageLauncher.launch("image/*")
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHotelRoomsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        // Soporte Edge-to-edge (Fondo extendido hasta arriba)
        ViewCompat.setOnApplyWindowInsetsListener(binding.roomsContentRoot) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            v.setPadding(systemBars.left, 0, systemBars.right, 0)
            binding.layoutRoomsToolbar.setPadding(0, systemBars.top, 0, 0)

            insets
        }
        ViewCompat.requestApplyInsets(binding.roomsContentRoot)

        setupToolbar()
        setupRecyclerView()
        setupViewToggle()
        setupListeners()
        setupNexiCompanion()
        observeRooms()
        observeLayouts()
        checkInitialViewMode()
    }

    fun refreshNexiVisibility() {
        if (_binding == null || !isAdded) return
        binding.nexiHotelCompanionRooms.visibility = View.GONE
        (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()
    }

    private fun setupNexiCompanion() {
        binding.nexiHotelCompanionRooms.visibility = View.GONE
    }

    private fun checkInitialViewMode() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("HotelPrefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("FORCE_MAP_VIEW", false)) {
            binding.toggleViewMode.check(R.id.btnGraphView)
            binding.rvRooms.visibility = View.GONE
            binding.layoutEmptyRooms.visibility = View.GONE
            binding.cardPhotoReadinessBanner.visibility = View.GONE
            binding.layoutGraphView.visibility = View.VISIBLE
            binding.fabAddRoom.hide()
            // Nexi permanece disponible en la vista de mapa (solo se esconde al entrar a Editar Pisos)
            (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()

            prefs.edit().remove("FORCE_MAP_VIEW").apply()
        }
    }

    private fun setupViewToggle() {
        binding.toggleViewMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.btnGraphView) {
                    binding.rvRooms.visibility = View.GONE
                    binding.layoutEmptyRooms.visibility = View.GONE
                    binding.cardPhotoReadinessBanner.visibility = View.GONE
                    binding.layoutGraphView.visibility = View.VISIBLE
                    binding.fabAddRoom.hide()
                    // Nexi sigue disponible en el mapa de habitaciones
                    (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()
                } else {
                    val isEmpty = adapter.currentList.isEmpty()
                    binding.rvRooms.visibility = if (isEmpty) View.GONE else View.VISIBLE
                    binding.layoutEmptyRooms.visibility = if (isEmpty) View.VISIBLE else View.GONE
                    binding.layoutGraphView.visibility = View.GONE
                    if (isEmpty) binding.fabAddRoom.hide() else binding.fabAddRoom.show()
                    updatePhotoBannerVisibility()
                    (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()
                }
            }
        }
    }

    /** Trae/crea los tipos de habitación (planes) y los mantiene al día en [roomTypes]. */
    private fun initRoomTypes() {
        val appCtx = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val (_, changedRooms) = HotelRoomTypeRepository.ensureTypes(appCtx)
            if (changedRooms.isNotEmpty()) SyncManager(appCtx).syncHotelRoomsBatchToCloud(changedRooms)
        }
        viewLifecycleOwner.lifecycleScope.launch {
            database.hotelDao().getAllRoomTypes().collectLatest { roomTypes = it }
        }
    }

    private fun setupListeners() {
        initRoomTypes()
        binding.fabAddRoom.setOnClickListener { showRoomDialog() }
        binding.btnCreateFirstRoom.setOnClickListener { showRoomDialog() }
        binding.btnQuickSetupHotel.setOnClickListener { showQuickFloorsSetupDialog() }
        binding.btnCompleteMissingPhotos.setOnClickListener { launchBatchPhotoFill() }
        binding.btnDismissPhotoBanner.setOnClickListener { dismissPhotoReadinessBanner() }
        
        val bizPrefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val collabPrefs = requireContext().getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)
        val canEditMap = !isCollab || collabPrefs.getBoolean("can_edit_map", false)

        if (isCollab) {
            binding.btnQuickSetupHotel.visibility = View.GONE
        }

        binding.btnOpenEditor.visibility = if (canEditMap) View.VISIBLE else View.GONE
        binding.btnCreateMapEmpty.visibility = if (canEditMap) View.VISIBLE else View.GONE

        binding.btnOpenEditor.setOnClickListener { showFloorSelectionDialog() }
        binding.btnCreateMapEmpty.setOnClickListener { showFloorSelectionDialog() }
        
        binding.mapView.isEditMode = false 
        binding.mapView.onRoomClicked = { roomId ->
            val dbInstance = database
            if (dbInstance != null) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val room = dbInstance.hotelDao().getRoomById(roomId)
                    val reports = dbInstance.hotelDao().getPendingMaintenanceForRoom(roomId).first()
                    val bookings = dbInstance.hotelDao().getAllBookings().first()
                    val hasRes = bookings.any { it.roomId == roomId && it.status == "CONFIRMED" }
                    room?.let { showRoomActionDialog(it, reports.isNotEmpty(), hasRes) }
                }
            }
        }
    }

    private fun showFloorSelectionDialog() {
        // Combinar pisos de habitaciones y de layouts existentes
        val floorsFromRooms = allRooms.map { it.floor }
        val floorsFromLayouts = allLayouts.map { it.floorId }
        val availableFloors = (floorsFromRooms + floorsFromLayouts).distinct().sorted()

        val nexiCompanion = (activity as? com.gomezmart.app.MainActivity)?.getGlobalNexiCompanion()

        if (availableFloors.isEmpty()) {
            nexiCompanion?.animateHideForPrivateSection()
            val intent = Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelMapEditorActivity")
            intent.putExtra("FLOOR_ID", 1)
            view?.postDelayed({
                if (isAdded) startHotelTool(intent)
            }, 240L) ?: startHotelTool(intent)
            return
        }

        // Al pulsar "Editar Pisos", Nexi se esconde suavemente para no estorbar
        nexiCompanion?.animateHideForPrivateSection()

        val floorNames = availableFloors.map { "Piso $it" }.toTypedArray()
        var floorPicked = false

        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_seleccionar_piso_para_editar))
            .setItems(floorNames) { _, which ->
                floorPicked = true
                val selectedFloor = availableFloors[which]
                val intent = Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelMapEditorActivity")
                intent.putExtra("FLOOR_ID", selectedFloor)
                startHotelTool(intent)
            }
            .setOnDismissListener {
                if (!floorPicked && isAdded) {
                    (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()
                }
            }
            .show()
    }

    private fun showBulkDeleteDialog() {
        val options = arrayOf("🗑️ Por Piso", tr(R.string.c_por_rango_de_numeros))
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_eliminacion_masiva))
            .setItems(options) { _, which ->
                if (which == 0) showDeleteByFloorDialog()
                else showDeleteByRangeDialog()
            }
            .show()
    }

    private fun showDeleteByFloorDialog() {
        val ctx = context ?: return
        val floors = allRooms.map { it.floor }.distinct().sorted()
        if (floors.isEmpty()) {
            Toast.makeText(ctx, tr(R.string.c_no_hay_habitaciones_para_eliminar), Toast.LENGTH_SHORT).show()
            return
        }

        val floorNames = floors.map { "Piso $it" }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle(tr(R.string.c_seleccionar_piso_a_vaciar))
            .setItems(floorNames) { _, which ->
                val floor = floors[which]
                confirmBulkDelete(tr(R.string.c_eliminar_todas_las_habitaciones_del_piso, floor)) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        val safeCtx = context ?: return@launch
                        val roomsToDelete = allRooms.filter { it.floor == floor }
                        if (roomsToDelete.isNotEmpty()) {
                            val updatedRooms = roomsToDelete.map { it.copy(isDeleted = true) }
                            database.hotelDao().updateRooms(updatedRooms)

                            val sm = SyncManager(safeCtx.applicationContext)
                            updatedRooms.forEach { sm.syncHotelRoomToCloud(it) }
                            Toast.makeText(safeCtx, tr(R.string.c_piso_vaciado, floor), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.show()
    }

    private fun showDeleteByRangeDialog() {
        val ctx = context ?: return
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 40)
        }

        val etStart = EditText(ctx).apply { hint = "Desde N° (Ej: 101)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val etEnd = EditText(ctx).apply { hint = "Hasta N° (Ej: 110)"; inputType = InputType.TYPE_CLASS_NUMBER }

        layout.addView(etStart)
        layout.addView(etEnd)

        AlertDialog.Builder(ctx)
            .setTitle(tr(R.string.c_eliminar_por_rango))
            .setView(layout)
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                val start = etStart.text.toString().toIntOrNull()
                val end = etEnd.text.toString().toIntOrNull()

                if (start != null && end != null && start <= end) {
                    confirmBulkDelete(tr(R.string.c_eliminar_habitaciones_desde_la_hasta_la, start, end)) {
                        viewLifecycleOwner.lifecycleScope.launch {
                            val safeCtx = context ?: return@launch
                            val roomsToDelete = allRooms.filter {
                                val num = it.number.toIntOrNull()
                                num != null && num in start..end
                            }
                            if (roomsToDelete.isNotEmpty()) {
                                val updatedRooms = roomsToDelete.map { it.copy(isDeleted = true) }
                                database.hotelDao().updateRooms(updatedRooms)

                                val sm = SyncManager(safeCtx.applicationContext)
                                updatedRooms.forEach { sm.syncHotelRoomToCloud(it) }
                                Toast.makeText(safeCtx, tr(R.string.c_rango_eliminado_correctamente), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    Toast.makeText(ctx, tr(R.string.c_rango_invalido), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun confirmBulkDelete(msg: String, onConfirm: () -> Unit) {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(tr(R.string.c_confirmar_eliminacion))
            .setMessage(msg)
            .setPositiveButton(tr(R.string.c_si_eliminar)) { _, _ -> onConfirm() }
            .setNegativeButton(tr(R.string.c_no), null)
            .show()
    }

    private fun observeLayouts() {
        viewLifecycleOwner.lifecycleScope.launch {
            database.hotelDao().getAllLayouts().collectLatest { layouts ->
                allLayouts = layouts
                updateMapForCurrentFloor()
                val floors = layouts.map { it.floorId }.distinct().sorted()
                updateFloorSelector(if (floors.isEmpty()) listOf(1) else floors)
            }
        }
    }

    private fun updateMapForCurrentFloor() {
        _binding?.let { b ->
            val floorLayouts = allLayouts.filter { it.floorId == currentFloor }
            b.mapView.layoutElements = floorLayouts.toMutableList()
            b.mapView.invalidate()

            if (floorLayouts.isEmpty() && allLayouts.isEmpty()) {
                b.layoutEmptyMap.visibility = View.VISIBLE
                b.mapView.visibility = View.GONE
                b.scrollFloors.visibility = View.GONE
            } else {
                b.layoutEmptyMap.visibility = View.GONE
                b.mapView.visibility = View.VISIBLE
                b.scrollFloors.visibility = View.VISIBLE
            }
        }
    }

    private fun updateFloorSelector(floors: List<Int>) {
        val ctx = context ?: return
        val b = _binding ?: return
        b.layoutFloors.removeAllViews()
        val sortedFloors = floors.sorted()
        val density = resources.displayMetrics.density

        for (floor in sortedFloors) {
            val btn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                val heightSize = (36 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightSize).apply {
                    setMargins((4 * density).toInt(), 0, (4 * density).toInt(), 0)
                }
                text = tr(R.string.c_piso, floor)
                textSize = 11f
                insetTop = 0; insetBottom = 0
                setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
                minWidth = 0; minHeight = 0
                shapeAppearanceModel = shapeAppearanceModel.toBuilder()
                    .setAllCorners(CornerFamily.ROUNDED, heightSize / 2f)
                    .build()

                if (floor == currentFloor) {
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.sky_600))
                    setTextColor(Color.WHITE)
                    strokeWidth = 0
                } else {
                    setBackgroundColor(Color.WHITE)
                    setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
                    strokeColor = ContextCompat.getColorStateList(ctx, R.color.slate_200)
                }

                setOnClickListener {
                    currentFloor = floor
                    updateMapForCurrentFloor()
                    updateFloorSelector(floors)
                }
            }
            b.layoutFloors.addView(btn)
        }
    }

    private fun observeRooms() {
        val appContext = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            // Pagos y consumos también se observan: así el chip "DEBE" se actualiza
            // apenas se registra un pago o un consumo en la ficha del huésped.
            combine(
                database.hotelDao().getAllRooms(),
                database.hotelDao().getAllMaintenanceReports(),
                database.hotelDao().getAllBookings(),
                database.hotelDao().getAllPaymentsFlow(),
                database.hotelDao().getAllChargesFlow()
            ) { rooms, maintenance, bookings, payments, charges ->
                HotelRoomsSnapshot(rooms, maintenance, bookings, payments, charges)
            }.collectLatest { (rooms, maintenance, bookings, payments, charges) ->

                // Procesamiento de datos para UI
                val processedData = withContext(Dispatchers.Default) {
                    val pendingMaintMap = maintenance.filter { it.status == "PENDING" }.groupBy { it.roomId }
                    val reservationsMap = bookings.filter { it.status == "CONFIRMED" }.groupBy { it.roomId }
                    val activeBookingsMap = bookings.filter { it.status == "CHECKED_IN" }.associateBy { it.roomId }
                    val paymentsByBooking = payments.groupBy { it.bookingId }
                    val chargesByBooking = charges.groupBy { it.bookingId }

                    val groupedList = mutableListOf<RoomListType>()
                    rooms.groupBy { it.floor }.toSortedMap().forEach { (floor, roomsInFloor) ->
                        groupedList.add(RoomListType.Header(floor))
                        roomsInFloor.forEach { room ->
                            val hasFailure = pendingMaintMap.containsKey(room.id)
                            val hasRes = reservationsMap.containsKey(room.id)
                            val activeBooking = activeBookingsMap[room.id]
                            val pendingDebt = if (activeBooking != null) {
                                PaymentGuard.hotelPendingBalance(
                                    activeBooking,
                                    chargesByBooking[activeBooking.id].orEmpty(),
                                    paymentsByBooking[activeBooking.id].orEmpty()
                                )
                            } else 0.0
                            groupedList.add(
                                RoomListType.Room(
                                    RoomListItem(room, hasFailure, hasRes, pendingDebt = pendingDebt)
                                )
                            )
                        }
                    }

                    val statusMap = rooms.associate { it.id to it.status }
                    val nameMap = rooms.associate { it.id to it.number }

                    Quadruple(groupedList, statusMap, nameMap, Pair(pendingMaintMap.keys, reservationsMap.keys))
                }

                _binding?.let { b ->
                    allRooms = rooms
                    adapter.submitList(processedData.first) {
                        if (_binding != null) {
                            b.rvRooms.post {
                                if (_binding != null && b.rvRooms.childCount == 0 && adapter.itemCount > 0) {
                                    b.rvRooms.scrollBy(0, 1)
                                    b.rvRooms.scrollBy(0, -1)
                                }
                            }
                        }
                    }

                    b.rvRooms.post {
                        if (_binding != null && b.rvRooms.childCount == 0 && adapter.itemCount > 0) {
                            b.rvRooms.scrollBy(0, 1)
                            b.rvRooms.scrollBy(0, -1)
                        }
                    }

                    val isEmpty = processedData.first.isEmpty()
                    val isListView = b.toggleViewMode.checkedButtonId != R.id.btnGraphView
                    b.layoutEmptyRooms.visibility = if (isEmpty && isListView) View.VISIBLE else View.GONE
                    b.rvRooms.visibility = if (isEmpty || !isListView) View.GONE else View.VISIBLE
                    if (isListView) {
                        if (isEmpty) b.fabAddRoom.hide() else b.fabAddRoom.show()
                    }
                    updatePhotoBannerVisibility()

                    b.mapView.roomStatuses = processedData.second
                    b.mapView.roomNames = processedData.third
                    b.mapView.roomsWithFailures = processedData.fourth.first
                    b.mapView.roomsReserved = processedData.fourth.second

                    b.mapView.invalidate()
                }

                // No se marcan habitaciones libres como "DIRTY" automáticamente cada día.
                // Además normalizamos cualquier estado inconsistente (p. ej. "AVAILABLE" o "RESERVED" sin reserva activa)
                // al estado canónico "FREE" para que el sistema reconozca de inmediato la habitación como libre.
                withContext(Dispatchers.IO) {
                    val reservedIds = bookings.filter { it.status == "CONFIRMED" }.map { it.roomId }.toSet()
                    val restoredList = rooms.mapNotNull { room ->
                        val normalized = HotelRoomMarketplaceReadiness.normalizeRoomStatus(room.status)
                        val targetStatus = when {
                            normalized == "DIRTY" && !reservedIds.contains(room.id) && room.lastCleaned > 0L -> "FREE"
                            normalized == "RESERVED" && !reservedIds.contains(room.id) -> "FREE"
                            else -> normalized
                        }
                        if (targetStatus != room.status) room.copy(status = targetStatus, isSynced = false) else null
                    }
                    if (restoredList.isNotEmpty()) {
                        database.hotelDao().updateRooms(restoredList)
                        val sm = SyncManager(appContext)
                        restoredList.forEach { sm.syncHotelRoomToCloud(it) }
                    }
                }
            }
        }
    }

    private fun formatRateText(rate: Double): String {
        return if (rate % 1.0 == 0.0) rate.toInt().toString() else rate.toString()
    }

    private fun suggestNextRoomNumber(floor: Int, extraTaken: Set<String> = emptySet()): String {
        val taken = (allRooms.map { it.number } + extraTaken).toSet()
        val floorNumericMax = allRooms
            .filter { it.floor == floor }
            .mapNotNull { it.number.toIntOrNull() }
            .maxOrNull()

        var candidate = if (floorNumericMax != null) floorNumericMax + 1 else floor * 100 + 1
        while (taken.contains(candidate.toString())) {
            candidate++
        }
        return candidate.toString()
    }

    private fun suggestRateForType(type: String): Double? {
        return allRooms
            .lastOrNull { it.type.equals(type, ignoreCase = true) && it.baseRate > 0.0 }
            ?.baseRate
    }

    /**
     * Crear, editar o duplicar habitaciones.
     * - [roomToEdit]: edita esa habitación.
     * - [duplicateFrom]: crea una nueva copiando tipo, precio y características (sin fotos).
     */
    private fun showRoomDialog(roomToEdit: HotelRoomEntity? = null, duplicateFrom: HotelRoomEntity? = null) {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val source = roomToEdit ?: duplicateFrom
        val density = resources.displayMetrics.density

        val dialogBinding = DialogAddRoomBinding.inflate(layoutInflater)
        dialogBinding.layoutRoomPrice.prefixText = com.gomezmart.app.util.CurrencyManager.getPrefix(ctx)
        tempRoomPhotoPath = roomToEdit?.photoPath
        var photoCleared = false

        // Fotos 2 y 3 (alineadas ruta ↔ URL)
        val extraPaths = MutableList(2) { "" }
        val extraUrls = MutableList(2) { "" }
        if (roomToEdit != null) {
            ProductMarketplacePolicy.decodeSlotList(roomToEdit.extraPhotoPaths).take(2).forEachIndexed { i, p -> extraPaths[i] = p }
            ProductMarketplacePolicy.decodeSlotList(roomToEdit.extraPhotoUrls).take(2).forEachIndexed { i, u -> extraUrls[i] = u }
        }

        val sessionAddedNumbers = mutableSetOf<String>()
        var selectedFloor = (source?.floor ?: currentFloor).coerceAtLeast(1)
        var userEditedNumber = roomToEdit != null
        var userEditedPrice = roomToEdit != null || duplicateFrom?.hasCustomRate == true
        var isProgrammaticNumberChange = false
        var isProgrammaticPriceChange = false

        // Tipo (plan) elegido: id de un tipo guardado, o "new:Nombre" para una sugerencia aún no creada
        var selectedTypeKey: String? = source?.roomTypeId?.takeIf { id -> roomTypes.any { it.id == id } }
            ?: source?.let { s -> roomTypes.firstOrNull { it.name.equals(HotelRoomMarketplaceReadiness.normalizeTypeName(s.type), true) }?.id }

        val setRoomNumberProgrammatic = { text: String ->
            isProgrammaticNumberChange = true
            dialogBinding.etRoomNumber.setText(text)
            dialogBinding.etRoomNumber.setSelection(text.length)
            isProgrammaticNumberChange = false
        }

        val setPriceProgrammatic = { text: String, helper: String? ->
            isProgrammaticPriceChange = true
            dialogBinding.etRoomPrice.setText(text)
            dialogBinding.layoutRoomPrice.helperText = helper
            isProgrammaticPriceChange = false
        }

        val selectedType: () -> HotelRoomTypeEntity? = { roomTypes.firstOrNull { it.id == selectedTypeKey } }
        val selectedTypeName: () -> String = {
            selectedType()?.name ?: selectedTypeKey?.removePrefix("new:") ?: "Simple"
        }
        val currencySymbol = com.gomezmart.app.util.CurrencyManager.getSymbol(ctx)

        val updatePriceHelper = {
            val t = selectedType()
            val price = dialogBinding.etRoomPrice.text.toString().toDoubleOrNull() ?: 0.0
            dialogBinding.layoutRoomPrice.helperText = when {
                t == null || t.baseRate <= 0.0 -> if (price > 0.0) tr(R.string.c_sera_el_precio_base_del_tipo, selectedTypeName()) else null
                price == t.baseRate -> tr(R.string.c_precio_del_tipo, t.name)
                else -> tr(R.string.c_precio_propio_de_esta_habitacion_el, t.name, currencySymbol, formatRateText(t.baseRate))
            }
        }

        val applyTypePrice = {
            val t = selectedType()
            if (!userEditedPrice && t != null && t.baseRate > 0.0) {
                setPriceProgrammatic(formatRateText(t.baseRate), null)
            }
            updatePriceHelper()
        }

        val styleChoiceChip: (Chip) -> Unit = { chip ->
            chip.isCheckable = true
            chip.isCheckedIconVisible = false
            chip.chipBackgroundColor = ContextCompat.getColorStateList(ctx, R.color.chip_room_bg)
            chip.chipStrokeColor = ContextCompat.getColorStateList(ctx, R.color.chip_room_stroke)
            chip.chipStrokeWidth = density
            chip.setTextColor(ContextCompat.getColorStateList(ctx, R.color.chip_room_text))
        }

        lateinit var renderTypeChips: () -> Unit
        lateinit var updateReadiness: () -> Unit

        renderTypeChips = {
            val group = dialogBinding.chipGroupRoomType
            group.setOnCheckedStateChangeListener(null)
            group.removeAllViews()
            val options: List<Pair<String, String>> = if (roomTypes.isNotEmpty()) {
                roomTypes.map { t ->
                    val label = if (t.baseRate > 0.0) "${t.name} · $currencySymbol ${formatRateText(t.baseRate)}" else t.name
                    t.id to label
                }
            } else {
                listOf("Simple", "Doble", "Matrimonial", "Suite").map { "new:$it" to it }
            }
            if (selectedTypeKey == null || options.none { it.first == selectedTypeKey }) {
                selectedTypeKey = options.firstOrNull()?.first
            }
            options.forEach { (key, label) ->
                val chip = Chip(ctx).apply {
                    id = View.generateViewId()
                    tag = key
                    text = label
                    styleChoiceChip(this)
                    if (!isCollab && !key.startsWith("new:")) {
                        setOnLongClickListener {
                            roomTypes.firstOrNull { it.id == key }?.let { t ->
                                showRoomTypeEditor(t) { renderTypeChips(); applyTypePrice(); updateReadiness() }
                            }
                            true
                        }
                    }
                }
                group.addView(chip)
                if (key == selectedTypeKey) chip.isChecked = true
            }
            if (!isCollab) {
                group.addView(Chip(ctx).apply {
                    text = tr(R.string.c_nuevo_tipo)
                    isCheckable = false
                    setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
                    setOnClickListener {
                        showRoomTypeEditor(null) { created ->
                            selectedTypeKey = created.id
                            userEditedPrice = false
                            renderTypeChips(); applyTypePrice(); updateReadiness()
                        }
                    }
                })
                if (roomTypes.isNotEmpty()) {
                    group.addView(Chip(ctx).apply {
                        text = tr(R.string.c_tipos)
                        isCheckable = false
                        setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
                        setOnClickListener {
                            showRoomTypesManager { renderTypeChips(); applyTypePrice(); updateReadiness() }
                        }
                    })
                }
            }
            group.setOnCheckedStateChangeListener { g, checkedIds ->
                val chosen = checkedIds.firstOrNull()?.let { g.findViewById<Chip>(it)?.tag as? String }
                if (chosen != null && chosen != selectedTypeKey) {
                    selectedTypeKey = chosen
                    if (roomToEdit == null && duplicateFrom == null) userEditedPrice = false
                    applyTypePrice()
                }
            }
        }

        val updateDialogPhotoUi = {
            val localFile = tempRoomPhotoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            val remoteUrl = if (!photoCleared) roomToEdit?.photoUrl?.takeIf { it.isNotBlank() } else null
            val photoSource: Any? = localFile ?: remoteUrl

            if (photoSource != null) {
                dialogBinding.ivRoomPhoto.scaleType = ImageView.ScaleType.CENTER_CROP
                dialogBinding.ivRoomPhoto.setPadding(0, 0, 0, 0)
                dialogBinding.ivRoomPhoto.imageTintList = null
                Glide.with(this).load(photoSource).centerCrop().into(dialogBinding.ivRoomPhoto)
                dialogBinding.tvPhotoTitle.text = tr(R.string.c_foto_principal_lista)
                dialogBinding.tvPhotoHint.text = tr(R.string.c_es_la_portada_de_la_habitacion)
                dialogBinding.tvPhotoActionBtn.text = tr(R.string.c_cambiar)
                dialogBinding.btnClearRoomPhoto.visibility = View.VISIBLE
                dialogBinding.cardRoomPhoto.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_200)
            } else {
                Glide.with(this).clear(dialogBinding.ivRoomPhoto)
                dialogBinding.ivRoomPhoto.setImageResource(android.R.drawable.ic_menu_camera)
                dialogBinding.ivRoomPhoto.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = (13 * density).toInt()
                dialogBinding.ivRoomPhoto.setPadding(pad, pad, pad, pad)
                dialogBinding.ivRoomPhoto.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_600))
                val isRangeMode = dialogBinding.toggleAddMode.checkedButtonId == R.id.btnModeRange && roomToEdit == null
                dialogBinding.tvPhotoTitle.text = if (isRangeMode) tr(R.string.c_foto_principal_para_este_lote) else "Foto principal"
                dialogBinding.tvPhotoHint.text = tr(R.string.c_necesaria_para_mostrarla_en_el_mercado)
                dialogBinding.tvPhotoActionBtn.text = tr(R.string.c_subir_2)
                dialogBinding.btnClearRoomPhoto.visibility = View.GONE
                dialogBinding.cardRoomPhoto.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
            }
        }

        val extraSlots = listOf(
            Triple(dialogBinding.cardExtraPhoto1, dialogBinding.ivExtraPhoto1, dialogBinding.btnClearExtraPhoto1),
            Triple(dialogBinding.cardExtraPhoto2, dialogBinding.ivExtraPhoto2, dialogBinding.btnClearExtraPhoto2)
        )
        val updateExtraPhotosUi = {
            extraSlots.forEachIndexed { i, (card, iv, clear) ->
                val local = extraPaths[i].takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val remote = extraUrls[i].takeIf { ProductMarketplacePolicy.isHttpUrl(it) }
                val src: Any? = local ?: remote
                if (src != null) {
                    iv.setPadding(0, 0, 0, 0)
                    iv.imageTintList = null
                    iv.scaleType = ImageView.ScaleType.CENTER_CROP
                    Glide.with(this).load(src).centerCrop().into(iv)
                    clear.visibility = View.VISIBLE
                    card.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_200)
                } else {
                    Glide.with(this).clear(iv)
                    iv.setImageResource(android.R.drawable.ic_input_add)
                    val pad = (18 * density).toInt()
                    iv.setPadding(pad, pad, pad, pad)
                    iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    iv.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_600))
                    clear.visibility = View.GONE
                    card.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                }
            }
        }

        // Características: plantilla fija del XML + las que faltan de la plantilla compartida
        val staticAmenityChips = listOf(
            dialogBinding.chipAmenityWifi,
            dialogBinding.chipAmenityTv,
            dialogBinding.chipAmenityBath,
            dialogBinding.chipAmenityHotWater,
            dialogBinding.chipAmenityAc,
            dialogBinding.chipAmenityBalcony
        )
        val staticLabels = staticAmenityChips.map { it.text.toString() }
        val extraAmenityChips = HotelRoomAmenities.TEMPLATE
            .filter { label -> staticLabels.none { it.equals(label, ignoreCase = true) } }
            .map { label ->
                Chip(ctx).apply {
                    text = label
                    styleChoiceChip(this)
                }.also { dialogBinding.chipGroupAmenities.addView(it) }
            }
        val amenityChips = staticAmenityChips + extraAmenityChips
        val checkedAmenities: () -> List<String> = {
            amenityChips.filter { it.isChecked }.map { it.text.toString() }
        }

        // Estado de la habitación tal como quedaría al guardar (para "qué le falta")
        val draftRoom: () -> HotelRoomEntity = {
            val mainPath = tempRoomPhotoPath?.takeIf { it.isNotBlank() }
            val mainUrl = if (!photoCleared) roomToEdit?.photoUrl?.takeIf { it.isNotBlank() } else null
            val slots = extraPaths.indices.filter { extraPaths[it].isNotBlank() || extraUrls[it].isNotBlank() }
            HotelRoomEntity(
                baseRate = dialogBinding.etRoomPrice.text.toString().toDoubleOrNull() ?: 0.0,
                description = dialogBinding.etGlobalDescription.text.toString().trim(),
                specificDescription = dialogBinding.etSpecificDescription.text.toString().trim(),
                photoPath = mainPath,
                photoUrl = mainUrl,
                amenities = HotelRoomAmenities.encode(checkedAmenities()),
                extraPhotoPaths = ProductMarketplacePolicy.encodeSlotList(slots.map { extraPaths[it] }),
                extraPhotoUrls = ProductMarketplacePolicy.encodeSlotList(slots.map { extraUrls[it] })
            )
        }

        updateReadiness = {
            if (!isCollab) {
                val draft = draftRoom()
                val ready = HotelRoomMarketplaceReadiness.isReady(draft)
                dialogBinding.tvMarketReadiness.visibility = View.VISIBLE
                dialogBinding.tvMarketReadiness.text = HotelRoomMarketplaceReadiness.summary(draft)
                dialogBinding.tvMarketReadiness.setBackgroundResource(
                    if (ready) R.drawable.bg_pill_emerald_light else R.drawable.bg_pill_amber_light
                )
                dialogBinding.tvMarketReadiness.setTextColor(
                    ContextCompat.getColor(ctx, if (ready) R.color.emerald_700 else R.color.amber_700)
                )
            }
        }

        val dialog = AlertDialog.Builder(ctx, R.style.Theme_Gomezmart_Dialog)
            .setView(dialogBinding.root)
            .create()

        // Configurar estado inicial (Crear vs Editar vs Duplicar vs Colaborador)
        when {
            roomToEdit != null -> {
                dialogBinding.tvTitleDialog.text = tr(R.string.c_editar_habitacion)
                dialogBinding.tvSubtitleDialog.text = tr(R.string.c_actualiza_los_detalles_y_fotos_de)
                dialogBinding.cardToggleAddMode.visibility = View.GONE
                dialogBinding.btnSaveAndNext.visibility = View.GONE
                dialogBinding.btnSaveRoom.text = tr(R.string.c_actualizar)
                setRoomNumberProgrammatic(roomToEdit.number)
                setPriceProgrammatic(formatRateText(roomToEdit.baseRate), null)
                dialogBinding.etGlobalDescription.setText(roomToEdit.description ?: "")
                dialogBinding.etSpecificDescription.setText(roomToEdit.specificDescription ?: "")
                if (!isCollab) dialogBinding.btnDuplicateRoom.visibility = View.VISIBLE
            }
            duplicateFrom != null -> {
                dialogBinding.tvTitleDialog.text = tr(R.string.c_duplicar_habitacion, duplicateFrom.number)
                dialogBinding.tvSubtitleDialog.text = tr(R.string.c_mismo_tipo_precio_y_caracteristicas_solo)
                dialogBinding.cardToggleAddMode.visibility = View.GONE
                dialogBinding.btnSaveRoom.text = tr(R.string.c_guardar)
                setRoomNumberProgrammatic(suggestNextRoomNumber(selectedFloor))
                setPriceProgrammatic(formatRateText(duplicateFrom.baseRate), null)
                dialogBinding.etGlobalDescription.setText(duplicateFrom.description ?: "")
                dialogBinding.etSpecificDescription.setText("")

                // Consejo de fotos distintas: se muestra completo la primera vez; luego queda la píldora para volver a verlo
                val tipPrefs = ctx.getSharedPreferences("hotel_room_tips", Context.MODE_PRIVATE)
                val seen = tipPrefs.getBoolean("duplicate_photo_tip_seen", false)
                dialogBinding.cardDuplicatePhotoTip.visibility = if (seen) View.GONE else View.VISIBLE
                dialogBinding.tvShowDuplicatePhotoTip.visibility = if (seen) View.VISIBLE else View.GONE
                tipPrefs.edit().putBoolean("duplicate_photo_tip_seen", true).apply()
                dialogBinding.btnHideDuplicatePhotoTip.setOnClickListener {
                    dialogBinding.cardDuplicatePhotoTip.visibility = View.GONE
                    dialogBinding.tvShowDuplicatePhotoTip.visibility = View.VISIBLE
                }
                dialogBinding.tvShowDuplicatePhotoTip.setOnClickListener {
                    dialogBinding.cardDuplicatePhotoTip.visibility = View.VISIBLE
                    dialogBinding.tvShowDuplicatePhotoTip.visibility = View.GONE
                }
            }
            else -> {
                dialogBinding.btnSaveRoom.text = tr(R.string.c_guardar)
                setRoomNumberProgrammatic(suggestNextRoomNumber(selectedFloor))
            }
        }
        renderTypeChips()
        if (roomToEdit == null) applyTypePrice() else updatePriceHelper()
        updateDialogPhotoUi()
        updateExtraPhotosUi()

        // Características marcadas: las guardadas, o (habitaciones antiguas) las que aparecen en la descripción
        val savedAmenities = HotelRoomAmenities.decode(source?.amenities)
        val legacyText = source?.description.orEmpty()
        amenityChips.forEach { chip ->
            val label = chip.text.toString()
            chip.isChecked = if (savedAmenities.isNotEmpty()) {
                savedAmenities.any { it.equals(label, ignoreCase = true) }
            } else {
                legacyText.contains(label, ignoreCase = true)
            }
        }

        if (isCollab) {
            dialogBinding.etRoomNumber.isEnabled = false
            dialogBinding.btnFloorMinus.isEnabled = false
            dialogBinding.btnFloorPlus.isEnabled = false
            dialogBinding.etRoomPrice.isEnabled = false
            dialogBinding.scrollQuickPrices.visibility = View.GONE
            dialogBinding.cardToggleAddMode.visibility = View.GONE
            dialogBinding.btnSaveAndNext.visibility = View.GONE
            dialogBinding.cardRoomPhoto.visibility = View.GONE
        } else {
            dialogBinding.layoutExtraPhotos.visibility = View.VISIBLE
        }

        // Stepper de Piso
        val updateFloorUi = {
            dialogBinding.tvFloorValue.text = selectedFloor.toString()
            dialogBinding.tvFloorRangeExample.text = tr(R.string.c_ej_01_al_09, selectedFloor, selectedFloor)
            if (roomToEdit == null) {
                val isRangeMode = dialogBinding.toggleAddMode.checkedButtonId == R.id.btnModeRange
                if (isRangeMode) {
                    val nextStart = suggestNextRoomNumber(selectedFloor, sessionAddedNumbers)
                    dialogBinding.etRoomStart.setText(nextStart)
                    val endDefault = (nextStart.toIntOrNull()?.plus(4))?.toString() ?: ""
                    if (dialogBinding.etRoomEnd.text.isNullOrBlank()) {
                        dialogBinding.etRoomEnd.setText(endDefault)
                    }
                } else if (!userEditedNumber) {
                    setRoomNumberProgrammatic(suggestNextRoomNumber(selectedFloor, sessionAddedNumbers))
                }
            }
        }
        dialogBinding.tvFloorValue.text = selectedFloor.toString()
        dialogBinding.tvFloorRangeExample.text = tr(R.string.c_ej_01_al_09, selectedFloor, selectedFloor)

        dialogBinding.btnFloorMinus.setOnClickListener {
            if (selectedFloor > 1) {
                selectedFloor--
                updateFloorUi()
            }
        }
        dialogBinding.btnFloorPlus.setOnClickListener {
            if (selectedFloor < 50) {
                selectedFloor++
                updateFloorUi()
            }
        }

        // Preview en tiempo real para Modo Rango
        val updateRangePreview = {
            val startNum = dialogBinding.etRoomStart.text.toString().toIntOrNull()
            val endNum = dialogBinding.etRoomEnd.text.toString().toIntOrNull()
            if (startNum == null || endNum == null) {
                dialogBinding.tvRangePreview.text = tr(R.string.c_ingresa_el_rango_inicial_y_final)
                dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.purple_50))
                dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
            } else if (startNum > endNum) {
                dialogBinding.tvRangePreview.text = tr(R.string.c_el_numero_inicial_debe_ser_menor)
                dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.red_50))
                dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.red_600))
            } else {
                val total = endNum - startNum + 1
                if (total > 60) {
                    dialogBinding.tvRangePreview.text = tr(R.string.c_maximo_60_habitaciones_por_lote_o)
                    dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.red_50))
                    dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.red_600))
                } else {
                    val existingSet = (allRooms.map { it.number } + sessionAddedNumbers).toSet()
                    val existingCount = (startNum..endNum).count { existingSet.contains(it.toString()) }
                    val newCount = total - existingCount
                    if (newCount == 0) {
                        dialogBinding.tvRangePreview.text = tr(R.string.c_todas_las_habitaciones_del_al_ya, startNum, endNum)
                        dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.amber_50))
                        dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                    } else if (existingCount > 0) {
                        dialogBinding.tvRangePreview.text = tr(R.string.c_se_crearan_nuevas_en_piso_ya, newCount, selectedFloor, existingCount)
                        dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.amber_50))
                        dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                    } else {
                        dialogBinding.tvRangePreview.text = tr(R.string.c_se_crearan_habitaciones_en_piso, newCount, startNum, endNum, selectedFloor)
                        dialogBinding.tvRangePreview.setBackgroundColor(ContextCompat.getColor(ctx, R.color.emerald_50))
                        dialogBinding.tvRangePreview.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_700))
                    }
                }
            }
        }

        // Toggle 1 Habitación vs Varias (Rango)
        dialogBinding.toggleAddMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val isRange = checkedId == R.id.btnModeRange
            dialogBinding.layoutRoomNumber.visibility = if (isRange) View.GONE else View.VISIBLE
            dialogBinding.layoutFloorRangeHint.visibility = if (isRange) View.VISIBLE else View.GONE
            dialogBinding.layoutRoomBulk.visibility = if (isRange) View.VISIBLE else View.GONE
            dialogBinding.btnSaveAndNext.visibility = if (isRange || roomToEdit != null || isCollab) View.GONE else View.VISIBLE
            dialogBinding.btnSaveRoom.text = if (isRange) "Crear Lote" else if (roomToEdit != null) "Actualizar" else "Guardar"

            if (isRange) {
                if (dialogBinding.etRoomStart.text.isNullOrBlank()) {
                    val startSuggestion = suggestNextRoomNumber(selectedFloor, sessionAddedNumbers)
                    dialogBinding.etRoomStart.setText(startSuggestion)
                    if (dialogBinding.etRoomEnd.text.isNullOrBlank()) {
                        startSuggestion.toIntOrNull()?.let { s ->
                            dialogBinding.etRoomEnd.setText((s + 4).toString())
                        }
                    }
                }
                updateRangePreview()
            }
            updateDialogPhotoUi()
        }

        dialogBinding.btnOpenFloorWizardFromDialog.setOnClickListener {
            dialog.dismiss()
            showQuickFloorsSetupDialog()
        }

        // Chips de precios rápidos
        if (!isCollab) {
            val existingRates = allRooms.map { it.baseRate }.filter { it > 0.0 }.distinct().sorted()
            val defaultRates = listOf(40.0, 50.0, 70.0, 100.0, 120.0)
            val quickRates = (existingRates + defaultRates).distinct().take(5)
            val bgColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.slate_100))
            val strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.slate_200))
            val textColor = ContextCompat.getColor(ctx, R.color.slate_700)
            quickRates.forEach { rate ->
                val chip = Chip(ctx).apply {
                    text = "$currencySymbol ${formatRateText(rate)}"
                    isCheckable = false
                    chipBackgroundColor = bgColor
                    chipStrokeColor = strokeColor
                    chipStrokeWidth = density
                    setTextColor(textColor)
                    textSize = 12f
                    setOnClickListener {
                        userEditedPrice = true
                        setPriceProgrammatic(formatRateText(rate), null)
                        updatePriceHelper()
                        updateReadiness()
                    }
                }
                dialogBinding.chipGroupQuickPrices.addView(chip)
            }
        }

        // Características (necesarias para el Mercado): abiertas por defecto para el dueño
        dialogBinding.tvOptionalHeaderTitle.text = tr(R.string.c_caracteristicas_necesarias_para_el_merca)
        val startExpanded = !isCollab
        dialogBinding.layoutOptionalContent.visibility = if (startExpanded) View.VISIBLE else View.GONE
        dialogBinding.tvOptionalToggleAction.text = if (startExpanded) "Ocultar" else "Agregar +"
        dialogBinding.cardOptionalHeader.setOnClickListener {
            val showing = dialogBinding.layoutOptionalContent.visibility == View.VISIBLE
            dialogBinding.layoutOptionalContent.visibility = if (showing) View.GONE else View.VISIBLE
            dialogBinding.tvOptionalToggleAction.text = if (showing) "Agregar +" else "Ocultar"
        }

        dialogBinding.cardRoomPhoto.setOnClickListener {
            pendingPhotoPickerCallback = { savedPath ->
                tempRoomPhotoPath = savedPath
                photoCleared = false
                updateDialogPhotoUi()
                updateReadiness()
            }
            pickImageLauncher.launch("image/*")
        }
        dialogBinding.btnClearRoomPhoto.setOnClickListener {
            tempRoomPhotoPath = null
            photoCleared = true
            updateDialogPhotoUi()
            updateReadiness()
        }
        extraSlots.forEachIndexed { i, (card, _, clear) ->
            card.setOnClickListener {
                pendingPhotoPickerCallback = { savedPath ->
                    extraPaths[i] = savedPath
                    extraUrls[i] = ""
                    updateExtraPhotosUi()
                    updateReadiness()
                }
                pickImageLauncher.launch("image/*")
            }
            clear.setOnClickListener {
                extraPaths[i] = ""
                extraUrls[i] = ""
                updateExtraPhotosUi()
                updateReadiness()
            }
        }

        // Características sincronizadas con la descripción general (texto que ya leen otras pantallas)
        amenityChips.forEach { chip ->
            val label = chip.text.toString()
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
                updateReadiness()
            }
        }

        val globalDescs = allRooms.mapNotNull { it.description }.filter { it.isNotEmpty() }.distinct()
        val adapterDescs = ArrayAdapter(ctx, android.R.layout.simple_dropdown_item_1line, globalDescs)
        dialogBinding.etGlobalDescription.setAdapter(adapterDescs)
        dialogBinding.etGlobalDescription.addTextChangedListener { updateReadiness() }
        dialogBinding.etSpecificDescription.addTextChangedListener { updateReadiness() }

        // Validación en tiempo real para N° Habitación
        val validateRoom = { input: String, layout: TextInputLayout ->
            val safeCtx = context
            if (safeCtx != null) {
                val trimmed = input.trim()
                if (trimmed.isEmpty()) {
                    layout.error = null
                    layout.helperText = null
                    layout.setBoxStrokeColorStateList(ColorStateList.valueOf(ContextCompat.getColor(safeCtx, R.color.slate_200)))
                } else if (sessionAddedNumbers.contains(trimmed)) {
                    layout.error = tr(R.string.c_ya_registrada_en_esta_sesion)
                    layout.helperText = null
                    layout.setBoxStrokeColorStateList(ColorStateList.valueOf(ContextCompat.getColor(safeCtx, R.color.red_600)))
                } else {
                    viewLifecycleOwner.lifecycleScope.launch {
                        val exists = withContext(Dispatchers.IO) {
                            val r = database.hotelDao().getRoomByNumber(trimmed)
                            r != null && r.id != roomToEdit?.id
                        }
                        val c = context ?: return@launch
                        if (exists) {
                            layout.error = tr(R.string.c_esta_habitacion_ya_existe)
                            layout.helperText = null
                            layout.setBoxStrokeColorStateList(ColorStateList.valueOf(ContextCompat.getColor(c, R.color.red_600)))
                        } else {
                            layout.error = null
                            layout.helperText = "Disponible ✓"
                            layout.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(c, R.color.emerald_600)))
                            layout.setBoxStrokeColorStateList(ColorStateList.valueOf(ContextCompat.getColor(c, R.color.emerald_600)))
                        }
                    }
                }
            }
        }

        dialogBinding.etRoomNumber.addTextChangedListener {
            if (!isProgrammaticNumberChange) userEditedNumber = true
            validateRoom(it.toString(), dialogBinding.layoutRoomNumber)
        }
        dialogBinding.etRoomPrice.addTextChangedListener {
            if (!isProgrammaticPriceChange) {
                userEditedPrice = true
                updatePriceHelper()
            }
            updateReadiness()
        }
        dialogBinding.etRoomStart.addTextChangedListener { updateRangePreview() }
        dialogBinding.etRoomEnd.addTextChangedListener { updateRangePreview() }

        // Validación inicial del número sugerido
        validateRoom(dialogBinding.etRoomNumber.text.toString(), dialogBinding.layoutRoomNumber)
        updateReadiness()

        dialogBinding.btnCancelRoom.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnDuplicateRoom.setOnClickListener {
            val original = roomToEdit ?: return@setOnClickListener
            dialog.dismiss()
            showRoomDialog(duplicateFrom = original)
        }

        /** Resuelve el tipo elegido (creándolo si era una sugerencia) y si el precio es propio. */
        suspend fun resolveTypeFor(price: Double): Pair<HotelRoomTypeEntity, Boolean> {
            val appCtx = ctx.applicationContext
            var type = selectedType()
                ?: HotelRoomTypeRepository.findOrCreateByName(appCtx, selectedTypeName(), price)
            if (type.baseRate <= 0.0 && price > 0.0 && !isCollab) {
                val updated = type.copy(baseRate = price)
                val changed = HotelRoomTypeRepository.saveType(appCtx, updated)
                if (changed.isNotEmpty()) SyncManager(appCtx).syncHotelRoomsBatchToCloud(changed)
                type = updated
            }
            val custom = type.baseRate > 0.0 && price > 0.0 && price != type.baseRate
            return type to custom
        }

        val buildExtraFields = {
            val slots = extraPaths.indices.filter { extraPaths[it].isNotBlank() || extraUrls[it].isNotBlank() }
            ProductMarketplacePolicy.encodeSlotList(slots.map { extraPaths[it] }) to
                ProductMarketplacePolicy.encodeSlotList(slots.map { extraUrls[it] })
        }

        val saveSingleRoom = { keepOpenForNext: Boolean ->
            val safeCtx = context
            if (safeCtx != null) {
                val numberStr = dialogBinding.etRoomNumber.text.toString().trim()
                val price = dialogBinding.etRoomPrice.text.toString().toDoubleOrNull() ?: 0.0
                val globalDesc = dialogBinding.etGlobalDescription.text.toString().trim()
                val specificDesc = dialogBinding.etSpecificDescription.text.toString().trim()
                val amenities = HotelRoomAmenities.encode(checkedAmenities())
                val (extraPathsRaw, extraUrlsRaw) = buildExtraFields()

                if (numberStr.isEmpty()) {
                    dialogBinding.layoutRoomNumber.error = tr(R.string.c_ingresa_el_numero_de_habitacion)
                } else {
                    viewLifecycleOwner.lifecycleScope.launch {
                        val exists = sessionAddedNumbers.contains(numberStr) || withContext(Dispatchers.IO) {
                            val r = database.hotelDao().getRoomByNumber(numberStr)
                            r != null && r.id != roomToEdit?.id
                        }
                        if (exists) {
                            dialogBinding.layoutRoomNumber.error = tr(R.string.c_esta_habitacion_ya_existe)
                            return@launch
                        }

                        val (type, customRate) = resolveTypeFor(price)
                        val sm = SyncManager(safeCtx.applicationContext)
                        if (roomToEdit != null) {
                            val updatedRoom = roomToEdit.copy(
                                number = numberStr,
                                floor = selectedFloor,
                                type = type.name,
                                roomTypeId = type.id,
                                hasCustomRate = customRate,
                                baseRate = price,
                                description = globalDesc,
                                specificDescription = specificDesc,
                                amenities = amenities,
                                photoPath = if (photoCleared) null else tempRoomPhotoPath,
                                photoUrl = if (photoCleared || tempRoomPhotoPath != roomToEdit.photoPath) null else roomToEdit.photoUrl,
                                extraPhotoPaths = extraPathsRaw,
                                extraPhotoUrls = extraUrlsRaw,
                                isSynced = false
                            )
                            database.hotelDao().updateRoom(updatedRoom)
                            sm.syncHotelRoomToCloud(updatedRoom)
                            context?.let { c -> Toast.makeText(c, tr(R.string.c_habitacion_actualizada), Toast.LENGTH_SHORT).show() }
                            dialog.dismiss()
                        } else {
                            val room = HotelRoomEntity(
                                number = numberStr,
                                floor = selectedFloor,
                                type = type.name,
                                roomTypeId = type.id,
                                hasCustomRate = customRate,
                                baseRate = price,
                                description = globalDesc,
                                specificDescription = specificDesc,
                                amenities = amenities,
                                photoPath = tempRoomPhotoPath,
                                extraPhotoPaths = extraPathsRaw,
                                extraPhotoUrls = extraUrlsRaw
                            )
                            database.hotelDao().insertRoom(room)
                            sm.syncHotelRoomToCloud(room)
                            sessionAddedNumbers.add(numberStr)

                            if (keepOpenForNext) {
                                val nextNum = suggestNextRoomNumber(selectedFloor, sessionAddedNumbers)
                                userEditedNumber = false
                                setRoomNumberProgrammatic(nextNum)
                                dialogBinding.etSpecificDescription.setText("")
                                if (duplicateFrom != null) {
                                    // Al duplicar, cada habitación lleva sus propias fotos
                                    tempRoomPhotoPath = null
                                    extraPaths.indices.forEach { extraPaths[it] = ""; extraUrls[it] = "" }
                                    updateExtraPhotosUi()
                                }
                                updateDialogPhotoUi()
                                updateReadiness()
                                if (tempRoomPhotoPath != null) {
                                    dialogBinding.tvPhotoHint.text = tr(R.string.c_misma_foto_lista_toca_para_cambiar)
                                }
                                dialogBinding.tvSaveFeedbackBanner.text = tr(R.string.c_habitacion_guardada_siguiente, numberStr, nextNum)
                                dialogBinding.tvSaveFeedbackBanner.visibility = View.VISIBLE
                                validateRoom(nextNum, dialogBinding.layoutRoomNumber)
                            } else {
                                context?.let { c -> Toast.makeText(c, tr(R.string.c_habitacion_guardada, numberStr), Toast.LENGTH_SHORT).show() }
                                dialog.dismiss()
                            }
                        }
                    }
                }
            }
        }

        dialogBinding.btnSaveAndNext.setOnClickListener { saveSingleRoom(true) }

        dialogBinding.btnSaveRoom.setOnClickListener {
            val safeCtx = context ?: return@setOnClickListener
            val isRange = dialogBinding.toggleAddMode.checkedButtonId == R.id.btnModeRange && roomToEdit == null && duplicateFrom == null

            if (!isRange) {
                saveSingleRoom(false)
            } else {
                val startNum = dialogBinding.etRoomStart.text.toString().toIntOrNull()
                val endNum = dialogBinding.etRoomEnd.text.toString().toIntOrNull()
                val price = dialogBinding.etRoomPrice.text.toString().toDoubleOrNull() ?: 0.0
                val globalDesc = dialogBinding.etGlobalDescription.text.toString().trim()
                val specificDesc = dialogBinding.etSpecificDescription.text.toString().trim()
                val amenities = HotelRoomAmenities.encode(checkedAmenities())
                val (extraPathsRaw, extraUrlsRaw) = buildExtraFields()

                if (startNum == null || endNum == null || startNum > endNum) {
                    Toast.makeText(safeCtx, tr(R.string.c_ingresa_un_rango_valido_inicio_final), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val total = endNum - startNum + 1
                if (total > 60) {
                    Toast.makeText(safeCtx, tr(R.string.c_maximo_60_habitaciones_por_lote), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                viewLifecycleOwner.lifecycleScope.launch {
                    val numbersToCreate = withContext(Dispatchers.IO) {
                        (startNum..endNum)
                            .map { it.toString() }
                            .filter { numStr ->
                                !sessionAddedNumbers.contains(numStr) &&
                                database.hotelDao().getRoomByNumber(numStr) == null
                            }
                    }

                    if (numbersToCreate.isEmpty()) {
                        context?.let { c -> Toast.makeText(c, tr(R.string.c_todas_las_habitaciones_del_rango_ya), Toast.LENGTH_SHORT).show() }
                        return@launch
                    }

                    val (type, customRate) = resolveTypeFor(price)
                    val createdBatch = withContext(Dispatchers.IO) {
                        val list = mutableListOf<HotelRoomEntity>()
                        numbersToCreate.forEach { numStr ->
                            val room = HotelRoomEntity(
                                number = numStr,
                                floor = selectedFloor,
                                type = type.name,
                                roomTypeId = type.id,
                                hasCustomRate = customRate,
                                baseRate = price,
                                description = globalDesc,
                                specificDescription = specificDesc,
                                amenities = amenities,
                                photoPath = tempRoomPhotoPath,
                                extraPhotoPaths = extraPathsRaw,
                                extraPhotoUrls = extraUrlsRaw
                            )
                            database.hotelDao().insertRoom(room)
                            list.add(room)
                        }
                        list
                    }
                    SyncManager(safeCtx.applicationContext).syncHotelRoomsBatchToCloud(createdBatch)
                    context?.let { c ->
                        Toast.makeText(c, tr(R.string.c_creadas_habitaciones_en_piso, createdBatch.size, selectedFloor), Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
            }
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** Crear o editar un tipo de habitación (nombre + precio base). Al editar permite borrarlo si no tiene habitaciones. */
    private fun showRoomTypeEditor(existing: HotelRoomTypeEntity?, onSaved: (HotelRoomTypeEntity) -> Unit) {
        val ctx = context ?: return
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val nameLayout = TextInputLayout(ctx).apply { hint = tr(R.string.c_nombre_del_tipo_ej_matrimonial) }
        val etName = com.google.android.material.textfield.TextInputEditText(nameLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(existing?.name.orEmpty())
        }
        nameLayout.addView(etName)
        val priceLayout = TextInputLayout(ctx).apply {
            hint = tr(R.string.c_precio_base_por_noche)
            prefixText = com.gomezmart.app.util.CurrencyManager.getPrefix(ctx)
            helperText = tr(R.string.c_las_habitaciones_de_este_tipo_usan)
        }
        val etPrice = com.google.android.material.textfield.TextInputEditText(priceLayout.context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(existing?.baseRate?.takeIf { it > 0.0 }?.let { formatRateText(it) }.orEmpty())
        }
        priceLayout.addView(etPrice)
        container.addView(nameLayout)
        container.addView(priceLayout)

        val builder = AlertDialog.Builder(ctx, R.style.Theme_Gomezmart_Dialog)
            .setTitle(if (existing == null) tr(R.string.c_nuevo_tipo_de_habitacion) else tr(R.string.c_editar_tipo_de_habitacion))
            .setView(container)
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .setPositiveButton(tr(R.string.c_guardar), null)
        if (existing != null) builder.setNeutralButton(tr(R.string.c_borrar), null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = HotelRoomMarketplaceReadiness.normalizeTypeName(etName.text?.toString())
                val price = etPrice.text?.toString()?.toDoubleOrNull() ?: 0.0
                if (etName.text.isNullOrBlank()) {
                    nameLayout.error = tr(R.string.c_escribe_un_nombre)
                    return@setOnClickListener
                }
                if (roomTypes.any { it.id != existing?.id && it.name.equals(name, ignoreCase = true) }) {
                    nameLayout.error = tr(R.string.c_ya_tienes_un_tipo_con_ese)
                    return@setOnClickListener
                }
                if (price <= 0.0) {
                    priceLayout.error = tr(R.string.c_ingresa_el_precio_por_noche)
                    return@setOnClickListener
                }
                val appCtx = ctx.applicationContext
                val toSave = (existing ?: HotelRoomTypeEntity()).copy(name = name, baseRate = price)
                viewLifecycleOwner.lifecycleScope.launch {
                    val changed = HotelRoomTypeRepository.saveType(appCtx, toSave)
                    if (changed.isNotEmpty()) SyncManager(appCtx).syncHotelRoomsBatchToCloud(changed)
                    roomTypes = withContext(Dispatchers.IO) { database.hotelDao().getAllRoomTypesOnce() }
                    dialog.dismiss()
                    if (changed.isNotEmpty()) {
                        context?.let { c -> Toast.makeText(c, tr(R.string.c_tipo_actualizado_en_habitaciones, changed.size), Toast.LENGTH_SHORT).show() }
                    }
                    onSaved(roomTypes.firstOrNull { it.id == toSave.id } ?: toSave)
                }
            }
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    val appCtx = ctx.applicationContext
                    viewLifecycleOwner.lifecycleScope.launch {
                        val deleted = HotelRoomTypeRepository.deleteType(appCtx, existing)
                        if (!deleted) {
                            context?.let { c ->
                                Toast.makeText(c, tr(R.string.c_este_tipo_tiene_habitaciones_cambialas_d), Toast.LENGTH_LONG).show()
                            }
                            return@launch
                        }
                        roomTypes = withContext(Dispatchers.IO) { database.hotelDao().getAllRoomTypesOnce() }
                        dialog.dismiss()
                        onSaved(existing)
                    }
                }
            }
        }
        dialog.show()
    }

    /** Lista de tipos con cuántas habitaciones tiene cada uno y cuántas ya cumplen para el Mercado. */
    private fun showRoomTypesManager(onChanged: () -> Unit) {
        val ctx = context ?: return
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val currency = com.gomezmart.app.util.CurrencyManager.getSymbol(ctx)
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val dialog = AlertDialog.Builder(ctx, R.style.Theme_Gomezmart_Dialog)
            .setTitle(tr(R.string.c_tipos_de_habitacion))
            .setView(android.widget.ScrollView(ctx).apply { addView(list) })
            .setPositiveButton(tr(R.string.c_listo), null)
            .setNeutralButton(tr(R.string.c_nuevo_tipo), null)
            .create()

        lateinit var render: () -> Unit
        render = {
            list.removeAllViews()
            list.addView(android.widget.TextView(ctx).apply {
                text = tr(R.string.c_cada_tipo_sale_en_el_mercado) +
                    tr(R.string.c_fotos_y_sus_caracteristicas_toca_un, HotelRoomMarketplaceReadiness.MIN_PHOTOS)
                textSize = 12f
                setTextColor(ContextCompat.getColor(ctx, R.color.slate_500))
                setPadding(0, 0, 0, (10 * density).toInt())
            })
            HotelRoomMarketplaceReadiness.summarizeTypes(roomTypes, allRooms).forEach { s ->
                list.addView(android.widget.TextView(ctx).apply {
                    val status = if (s.isPublishable) "✓ Sale en el Mercado" else "✗ Aún no sale en el Mercado"
                    text = tr(R.string.c_noche, s.type.name, currency, formatRateText(s.type.baseRate)) +
                        "${s.roomCount} habitaciones · ${s.readyCount} listas · $status"
                    textSize = 13.5f
                    setTextColor(ContextCompat.getColor(ctx, R.color.slate_800))
                    setBackgroundResource(if (s.isPublishable) R.drawable.bg_pill_emerald_light else R.drawable.bg_pill_amber_light)
                    val p = (12 * density).toInt()
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * density).toInt() }
                    setOnClickListener { showRoomTypeEditor(s.type) { render(); onChanged() } }
                })
            }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                showRoomTypeEditor(null) { render(); onChanged() }
            }
        }
        render()
        dialog.show()
    }

    private data class FloorSetupSpec(
        var floor: Int,
        var count: Int,
        var startNumber: Int,
        var type: String,
        var price: String,
        var customStartEdited: Boolean = false,
        var customPriceEdited: Boolean = false,
        var photoPath: String? = null
    )

    private fun showQuickFloorsSetupDialog() {
        val ctx = context ?: return
        val wizardBinding = DialogQuickHotelSetupBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(ctx, R.style.Theme_Gomezmart_Dialog)
            .setView(wizardBinding.root)
            .create()

        val defaultPrice = allRooms.lastOrNull { it.baseRate > 0.0 }?.baseRate?.let { formatRateText(it) } ?: "50"
        val specs = mutableListOf<FloorSetupSpec>()
        if (allRooms.isEmpty()) {
            specs.add(FloorSetupSpec(floor = 1, count = 5, startNumber = 101, type = "Simple", price = defaultPrice))
            specs.add(FloorSetupSpec(floor = 2, count = 9, startNumber = 201, type = "Simple", price = defaultPrice))
        } else {
            val nextFloor = (allRooms.maxOfOrNull { it.floor } ?: 0) + 1
            specs.add(FloorSetupSpec(floor = nextFloor, count = 5, startNumber = nextFloor * 100 + 1, type = "Simple", price = defaultPrice))
        }

        val existingNumbers = allRooms.map { it.number }.toSet()

        val refreshWizardSummary = {
            val plannedNumbers = mutableSetOf<String>()
            var newRoomsTotal = 0
            var skippedExisting = 0
            val parts = mutableListOf<String>()

            specs.forEach { spec ->
                val count = spec.count.coerceIn(0, 60)
                var createdInFloor = 0
                for (i in 0 until count) {
                    val numStr = (spec.startNumber + i).toString()
                    if (existingNumbers.contains(numStr) || plannedNumbers.contains(numStr)) {
                        skippedExisting++
                    } else {
                        plannedNumbers.add(numStr)
                        newRoomsTotal++
                        createdInFloor++
                    }
                }
                if (count > 0) {
                    parts.add("P${spec.floor}: $createdInFloor")
                }
            }

            if (newRoomsTotal == 0) {
                wizardBinding.tvWizardSummary.text = if (skippedExisting > 0) {
                    tr(R.string.c_todas_las_habitaciones_indicadas_ya_exis)
                } else {
                    tr(R.string.c_define_al_menos_1_habitacion_en)
                }
                wizardBinding.tvWizardSummary.setBackgroundColor(ContextCompat.getColor(ctx, R.color.amber_50))
                wizardBinding.tvWizardSummary.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                wizardBinding.btnCreateAllFloors.isEnabled = false
                wizardBinding.btnCreateAllFloors.text = tr(R.string.c_crear)
            } else {
                val skipNote = if (skippedExisting > 0) " · $skippedExisting omitidas" else ""
                wizardBinding.tvWizardSummary.text = tr(R.string.c_total_habitaciones, newRoomsTotal, parts.joinToString(" · "), skipNote)
                wizardBinding.tvWizardSummary.setBackgroundColor(ContextCompat.getColor(ctx, R.color.purple_50))
                wizardBinding.tvWizardSummary.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
                wizardBinding.btnCreateAllFloors.isEnabled = true
                wizardBinding.btnCreateAllFloors.text = tr(R.string.c_crear_habitaciones, newRoomsTotal)
            }
        }

        lateinit var renderFloorRows: () -> Unit
        renderFloorRows = {
            wizardBinding.layoutFloorRows.removeAllViews()
            specs.forEachIndexed { index, spec ->
                val rowBinding = ItemFloorSetupRowBinding.inflate(layoutInflater, wizardBinding.layoutFloorRows, false)
                var updatingRow = false

                val updateRowBadge = {
                    val endNum = if (spec.count > 0) spec.startNumber + spec.count - 1 else spec.startNumber
                    rowBinding.tvRowRangeBadge.text = if (spec.count > 0) "${spec.startNumber} – $endNum" else "0 hab."
                }

                val updateRowPhotoUi = {
                    val localFile = spec.photoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                    if (localFile != null) {
                        rowBinding.ivRowFloorPhoto.scaleType = ImageView.ScaleType.CENTER_CROP
                        rowBinding.ivRowFloorPhoto.setPadding(0, 0, 0, 0)
                        rowBinding.ivRowFloorPhoto.imageTintList = null
                        Glide.with(this).load(localFile).centerCrop().into(rowBinding.ivRowFloorPhoto)
                        rowBinding.tvRowPhotoTitle.text = tr(R.string.c_foto_asignada_al_piso, spec.floor)
                        rowBinding.tvRowPhotoHint.text = tr(R.string.c_se_aplicara_a_estas_habitaciones, spec.count)
                        rowBinding.tvRowPhotoAction.text = tr(R.string.c_cambiar)
                        rowBinding.btnRowClearPhoto.visibility = View.VISIBLE
                        rowBinding.cardRowPhoto.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_200)
                    } else {
                        Glide.with(this).clear(rowBinding.ivRowFloorPhoto)
                        rowBinding.ivRowFloorPhoto.setImageResource(android.R.drawable.ic_menu_camera)
                        rowBinding.ivRowFloorPhoto.scaleType = ImageView.ScaleType.CENTER_INSIDE
                        val pad = (8 * resources.displayMetrics.density).toInt()
                        rowBinding.ivRowFloorPhoto.setPadding(pad, pad, pad, pad)
                        rowBinding.ivRowFloorPhoto.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_600))
                        rowBinding.tvRowPhotoTitle.text = tr(R.string.c_foto_del_piso_para_el_mercado, spec.floor)
                        rowBinding.tvRowPhotoHint.text = tr(R.string.c_recomendada_se_aplicara_a_estas_hab, spec.count)
                        rowBinding.tvRowPhotoAction.text = tr(R.string.c_subir_2)
                        rowBinding.btnRowClearPhoto.visibility = View.GONE
                        rowBinding.cardRowPhoto.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                    }
                }

                updatingRow = true
                rowBinding.tvRowFloorNumber.text = spec.floor.toString()
                rowBinding.etRowRoomCount.setText(spec.count.toString())
                rowBinding.etRowStartNumber.setText(spec.startNumber.toString())
                rowBinding.etRowPrice.setText(spec.price)
                val typeChipId = when (spec.type) {
                    "Doble" -> R.id.chipRowDouble
                    "Matrimonial" -> R.id.chipRowMatrimonial
                    "Suite" -> R.id.chipRowSuite
                    else -> R.id.chipRowSimple
                }
                rowBinding.chipGroupRowType.check(typeChipId)
                updateRowBadge()
                updateRowPhotoUi()
                updatingRow = false

                rowBinding.cardRowPhoto.setOnClickListener {
                    pendingPhotoPickerCallback = { savedPath ->
                        spec.photoPath = savedPath
                        updateRowPhotoUi()
                    }
                    pickImageLauncher.launch("image/*")
                }

                rowBinding.btnRowClearPhoto.setOnClickListener {
                    spec.photoPath = null
                    updateRowPhotoUi()
                }

                rowBinding.btnRemoveFloorRow.visibility = if (specs.size > 1) View.VISIBLE else View.GONE
                rowBinding.btnRemoveFloorRow.setOnClickListener {
                    if (specs.size > 1 && index in specs.indices) {
                        specs.removeAt(index)
                        renderFloorRows()
                    }
                }

                rowBinding.btnRowFloorMinus.setOnClickListener {
                    if (spec.floor > 1) {
                        spec.floor--
                        updatingRow = true
                        rowBinding.tvRowFloorNumber.text = spec.floor.toString()
                        if (!spec.customStartEdited) {
                            spec.startNumber = spec.floor * 100 + 1
                            rowBinding.etRowStartNumber.setText(spec.startNumber.toString())
                        }
                        updatingRow = false
                        updateRowBadge()
                        updateRowPhotoUi()
                        refreshWizardSummary()
                    }
                }

                rowBinding.btnRowFloorPlus.setOnClickListener {
                    if (spec.floor < 50) {
                        spec.floor++
                        updatingRow = true
                        rowBinding.tvRowFloorNumber.text = spec.floor.toString()
                        if (!spec.customStartEdited) {
                            spec.startNumber = spec.floor * 100 + 1
                            rowBinding.etRowStartNumber.setText(spec.startNumber.toString())
                        }
                        updatingRow = false
                        updateRowBadge()
                        updateRowPhotoUi()
                        refreshWizardSummary()
                    }
                }

                rowBinding.btnRowCountMinus.setOnClickListener {
                    if (spec.count > 1) {
                        spec.count--
                        updatingRow = true
                        rowBinding.etRowRoomCount.setText(spec.count.toString())
                        updatingRow = false
                        updateRowBadge()
                        updateRowPhotoUi()
                        refreshWizardSummary()
                    }
                }

                rowBinding.btnRowCountPlus.setOnClickListener {
                    if (spec.count < 60) {
                        spec.count++
                        updatingRow = true
                        rowBinding.etRowRoomCount.setText(spec.count.toString())
                        updatingRow = false
                        updateRowBadge()
                        updateRowPhotoUi()
                        refreshWizardSummary()
                    }
                }

                rowBinding.etRowRoomCount.addTextChangedListener {
                    if (updatingRow) return@addTextChangedListener
                    spec.count = (it.toString().toIntOrNull() ?: 0).coerceIn(0, 60)
                    updateRowBadge()
                    updateRowPhotoUi()
                    refreshWizardSummary()
                }

                rowBinding.etRowStartNumber.addTextChangedListener {
                    if (updatingRow) return@addTextChangedListener
                    spec.customStartEdited = true
                    spec.startNumber = it.toString().toIntOrNull() ?: (spec.floor * 100 + 1)
                    updateRowBadge()
                    refreshWizardSummary()
                }

                rowBinding.etRowPrice.addTextChangedListener {
                    if (updatingRow) return@addTextChangedListener
                    spec.customPriceEdited = true
                    spec.price = it.toString()
                }

                rowBinding.chipGroupRowType.setOnCheckedStateChangeListener { _, checkedIds ->
                    if (updatingRow) return@setOnCheckedStateChangeListener
                    spec.type = when (checkedIds.firstOrNull()) {
                        R.id.chipRowDouble -> "Doble"
                        R.id.chipRowMatrimonial -> "Matrimonial"
                        R.id.chipRowSuite -> "Suite"
                        else -> "Simple"
                    }
                    if (!spec.customPriceEdited) {
                        val suggested = suggestRateForType(spec.type)
                            ?: when (spec.type) {
                                "Doble" -> 80.0
                                "Matrimonial" -> 100.0
                                "Suite" -> 150.0
                                else -> 50.0
                            }
                        spec.price = formatRateText(suggested)
                        updatingRow = true
                        rowBinding.etRowPrice.setText(spec.price)
                        updatingRow = false
                    }
                }

                wizardBinding.layoutFloorRows.addView(rowBinding.root)
            }
            refreshWizardSummary()
        }

        renderFloorRows()

        wizardBinding.btnAddFloorRow.setOnClickListener {
            val lastSpec = specs.lastOrNull()
            val nextFloor = ((specs.maxOfOrNull { it.floor } ?: 0) + 1).coerceAtMost(50)
            specs.add(
                FloorSetupSpec(
                    floor = nextFloor,
                    count = lastSpec?.count ?: 5,
                    startNumber = nextFloor * 100 + 1,
                    type = lastSpec?.type ?: "Simple",
                    price = lastSpec?.price ?: defaultPrice
                )
            )
            renderFloorRows()
        }

        wizardBinding.btnCancelWizard.setOnClickListener { dialog.dismiss() }

        wizardBinding.btnCreateAllFloors.setOnClickListener {
            val safeCtx = context ?: return@setOnClickListener
            wizardBinding.btnCreateAllFloors.isEnabled = false

            viewLifecycleOwner.lifecycleScope.launch {
                val appCtx = safeCtx.applicationContext
                val createdRooms = withContext(Dispatchers.IO) {
                    val toInsert = mutableListOf<HotelRoomEntity>()
                    val seenNumbers = mutableSetOf<String>()

                    specs.forEach { spec ->
                        val count = spec.count.coerceIn(0, 60)
                        val price = spec.price.toDoubleOrNull() ?: 0.0
                        // Cada piso usa un tipo (plan) por nombre; se crea con este precio si aún no existe
                        val roomType = HotelRoomTypeRepository.findOrCreateByName(appCtx, spec.type, price)
                        val customRate = roomType.baseRate > 0.0 && price > 0.0 && price != roomType.baseRate
                        for (i in 0 until count) {
                            val numStr = (spec.startNumber + i).toString()
                            if (!seenNumbers.contains(numStr) && database.hotelDao().getRoomByNumber(numStr) == null) {
                                seenNumbers.add(numStr)
                                val room = HotelRoomEntity(
                                    number = numStr,
                                    floor = spec.floor,
                                    type = roomType.name,
                                    roomTypeId = roomType.id,
                                    hasCustomRate = customRate,
                                    baseRate = price,
                                    photoPath = spec.photoPath
                                )
                                database.hotelDao().insertRoom(room)
                                toInsert.add(room)
                            }
                        }
                    }
                    toInsert
                }

                SyncManager(safeCtx.applicationContext).syncHotelRoomsBatchToCloud(createdRooms)

                context?.let { c ->
                    Toast.makeText(
                        c,
                        tr(R.string.c_creadas_habitaciones_en_pisos, createdRooms.size, createdRooms.map { it.floor }.distinct().size),
                        Toast.LENGTH_LONG
                    ).show()
                }
                dialog.dismiss()
            }
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.94).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun setupToolbar() {
        binding.btnMenuRooms.setOnClickListener { (activity as? MainActivity)?.openSideMenu() }
        val bizPrefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        binding.btnQuickFloorSetupToolbar.visibility = if (isCollab) View.GONE else View.VISIBLE
        binding.btnQuickFloorSetupToolbar.setOnClickListener { showQuickFloorsSetupDialog() }
        binding.btnBulkDelete.visibility = if (isCollab) View.GONE else View.VISIBLE
        binding.btnBulkDelete.setOnClickListener { showBulkDeleteDialog() }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun setupRecyclerView() {
        val ctx = context ?: return
        val isCollab = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getBoolean("is_collaborator_mode", false)
        adapter = HotelRoomAdapter(
            onAction = { room ->
                val safeCtx = context ?: return@HotelRoomAdapter
                when (room.status) {
                    "OCCUPIED" -> {
                        val intent = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity")
                        intent.putExtra("ROOM_ID", room.id); intent.putExtra("ROOM_NUMBER", room.number)
                        startHotelTool(intent)
                    }
                    "FREE", "DIRTY", "MAINTENANCE", "RESERVED" -> {
                        val i = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                        i.putExtra("ROOM_ID", room.id); i.putExtra("ROOM_NUMBER", room.number); i.putExtra("BASE_RATE", room.baseRate)
                        startHotelTool(i)
                    }
                }
            },
            onSecondAction = { room ->
                val safeCtx = context ?: return@HotelRoomAdapter
                viewLifecycleOwner.lifecycleScope.launch {
                    val newStatus = if (room.status == "OCCUPIED") "OCCUPIED" else "FREE"
                    val updatedRoom = room.copy(status = newStatus, lastCleaned = System.currentTimeMillis())
                    database.hotelDao().updateRoom(updatedRoom)
                    SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updatedRoom)
                    context?.let { c -> Toast.makeText(c, tr(R.string.c_aseo_registrado_correctamente), Toast.LENGTH_SHORT).show() }
                }
            },
            onThirdAction = { room ->
                val safeCtx = context ?: return@HotelRoomAdapter
                viewLifecycleOwner.lifecycleScope.launch {
                    val reports = database.hotelDao().getPendingMaintenanceForRoom(room.id).first()
                    val sm = SyncManager(safeCtx.applicationContext)
                    reports.forEach { report ->
                        val fixed = report.copy(status = "FIXED")
                        database.hotelDao().updateMaintenanceReport(fixed)
                        sm.syncHotelMaintenanceToCloud(fixed)
                    }
                    context?.let { c -> Toast.makeText(c, tr(R.string.c_reparacion_completada), Toast.LENGTH_SHORT).show() }
                }
            },
            onPhotoClick = { room ->
                pendingPhotoPickerCallback = picker@{ savedPath ->
                    val safeCtx = context ?: return@picker
                    viewLifecycleOwner.lifecycleScope.launch {
                        val updatedRoom = room.copy(
                            photoPath = savedPath,
                            photoUrl = null,
                            isSynced = false
                        )
                        database.hotelDao().updateRoom(updatedRoom)
                        SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updatedRoom)
                        context?.let { c ->
                            Toast.makeText(c, tr(R.string.c_foto_guardada_para_habitacion, room.number), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                pickImageLauncher.launch("image/*")
            },
            isCollaborator = isCollab,
            onCardClick = { room, hasFailure, hasRes -> showRoomActionDialog(room, hasFailure, hasRes) }
        )
        binding.rvRooms.layoutManager = LinearLayoutManager(ctx)
        binding.rvRooms.adapter = adapter
    }

    private fun showRoomActionDialog(room: HotelRoomEntity, hasPendingFailure: Boolean, hasReservation: Boolean = false) {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val collabPrefs = ctx.getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)

        val options = mutableListOf<String>()

        if (room.status == "FREE" && !hasReservation) {
            options.add("Hospedar Huésped")
        }

        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(
            Calendar.MILLISECOND, 0)
        val needsCleaning = room.lastCleaned < cal.timeInMillis

        if (needsCleaning || room.status == "DIRTY" || room.status == "MAINTENANCE") {
            options.add("Limpieza Realizada")
        } else {
            options.add("Solicitar Aseo (Manual)")
        }

        if (hasPendingFailure) {
            options.add("Marcar como Reparada ✅")
        } else {
            options.add("Reportar Falla 🛠️")
        }

        if (isCollab) {
            if (collabPrefs.getBoolean("can_edit_room_info", false)) options.add("Editar Información")
        } else {
            options.add("Editar Información")
            options.add("Eliminar Habitación")
        }

        val descriptionText = StringBuilder()
        if (!room.description.isNullOrEmpty()) descriptionText.append("<br><small>📝 ${room.description}</small>")
        if (!room.specificDescription.isNullOrEmpty()) descriptionText.append("<br><small>✨ ${room.specificDescription}</small>")

        val titleHtml = "<b>Opciones: Habitación ${room.number}</b>$descriptionText"

        AlertDialog.Builder(ctx)
            .setTitle(Html.fromHtml(titleHtml, Html.FROM_HTML_MODE_LEGACY))
            .setItems(options.toTypedArray()) { _, w ->
                val safeCtx = context ?: return@setItems
                viewLifecycleOwner.lifecycleScope.launch {
                    when (options[w]) {
                        "Hospedar Huésped" -> {
                            val i = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                            i.putExtra("ROOM_ID", room.id); i.putExtra("ROOM_NUMBER", room.number); i.putExtra("BASE_RATE", room.baseRate)
                            startHotelTool(i)
                        }
                        "Limpieza Realizada" -> {
                            val preservedStatus = when (room.status) {
                                "OCCUPIED" -> "OCCUPIED"
                                "RESERVED" -> "RESERVED"
                                else -> "FREE"
                            }
                            val updatedRoom = room.copy(status = preservedStatus, lastCleaned = System.currentTimeMillis())
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updatedRoom)
                            (activity as? com.gomezmart.app.MainActivity)?.getGlobalNexiCompanion()?.playCleanSparkleAnimation()
                        }
                        "Solicitar Aseo (Manual)" -> {
                            val updatedRoom = room.copy(lastCleaned = 0L)
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updatedRoom)
                        }
                        "Marcar como Reparada ✅" -> {
                            val reports = database.hotelDao().getPendingMaintenanceForRoom(room.id).first()
                            val sm = SyncManager(safeCtx.applicationContext)
                            reports.forEach { report ->
                                val fixed = report.copy(status = "FIXED")
                                database.hotelDao().updateMaintenanceReport(fixed)
                                sm.syncHotelMaintenanceToCloud(fixed)
                            }
                            context?.let { c -> Toast.makeText(c, tr(R.string.c_falla_reparada), Toast.LENGTH_SHORT).show() }
                        }
                        "Reportar Falla 🛠️" -> {
                            val intent = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity")
                            intent.putExtra("REPORT_ROOM_ID", room.id)
                            startHotelTool(intent)
                        }
                        "Editar Información" -> {
                            showRoomDialog(room)
                        }
                        "Eliminar Habitación" -> {
                            AlertDialog.Builder(safeCtx).setTitle(tr(R.string.c_eliminar_4)).setPositiveButton(tr(R.string.c_si)) { _, _ ->
                                viewLifecycleOwner.lifecycleScope.launch {
                                    val updatedRoom = room.copy(isDeleted = true)
                                    database.hotelDao().updateRoom(updatedRoom)
                                    SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updatedRoom)
                                }
                            }.setNegativeButton(tr(R.string.c_no), null).show()
                        }
                    }
                }
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun startHotelTool(intent: Intent) {
        val baseAct = activity as? BaseActivity
        if (baseAct != null) {
            baseAct.safeStartToolActivity(intent, "HOTEL")
        } else {
            try {
                startActivity(intent)
            } catch (e: Exception) {
                context?.let { Toast.makeText(it, tr(R.string.c_error_al_abrir_la_opcion, e.message), Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        pendingPhotoPickerCallback = null
        _binding = null
    }
}

private data class HotelRoomsSnapshot(
    val rooms: List<HotelRoomEntity>,
    val maintenance: List<HotelMaintenanceEntity>,
    val bookings: List<HotelBookingEntity>,
    val payments: List<HotelPaymentEntity>,
    val charges: List<HotelChargeEntity>
)
