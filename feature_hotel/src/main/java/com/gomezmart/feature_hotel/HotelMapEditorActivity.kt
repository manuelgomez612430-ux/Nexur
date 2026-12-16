package com.gomezmart.feature_hotel

import android.os.Bundle
import android.view.View
import android.widget.RelativeLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomLayoutEntity
import com.gomezmart.app.databinding.ActivityHotelMapEditorBinding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID
import com.gomezmart.app.util.tr

class HotelMapEditorActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelMapEditorBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private var allRooms: List<HotelRoomEntity> = emptyList()
    
    private val historyStack = mutableListOf<List<HotelRoomLayoutEntity>>()
    private val MAX_HISTORY = 30

    private var currentFloorId = 1
    private var allLayoutsSnapshot = mutableListOf<HotelRoomLayoutEntity>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHotelMapEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.appBarEditor, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.cardTools, applyTop = false, applyBottom = true)

        currentFloorId = intent.getIntExtra("FLOOR_ID", 1)
        binding.txtToolbarTitle.text = tr(com.gomezmart.app.R.string.c_editor_piso, currentFloorId)
        binding.toolbarEditor.setNavigationOnClickListener { finish() }
        
        setupCollapsiblePanel()
        loadInitialData()
        setupListeners()
        setupZoomButton()
        setupUndoButton()
        setupFloorNavigationButtons()
    }

    private fun setupFloorNavigationButtons() {
        binding.btnPrevFloor.setOnClickListener {
            if (currentFloorId > 1) {
                syncCurrentFloorToSnapshot()
                currentFloorId--
                binding.txtToolbarTitle.text = tr(com.gomezmart.app.R.string.c_editor_piso, currentFloorId)
                loadFloor(currentFloorId)
            } else {
                Toast.makeText(this, tr(com.gomezmart.app.R.string.c_ya_estas_en_el_primer_piso), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnNextFloor.setOnClickListener {
            syncCurrentFloorToSnapshot()
            
            val nextFloorId = currentFloorId + 1
            val nextFloorElements = allLayoutsSnapshot.filter { it.floorId == nextFloorId }
            
            if (nextFloorElements.isEmpty()) {
                val structuralElements = binding.editorMapView.layoutElements
                    .filter { it.type == "WALL" || it.type == "DOOR" }
                    .map { it.copy(
                        id = UUID.randomUUID().toString(),
                        floorId = nextFloorId
                    ) }
                
                allLayoutsSnapshot.addAll(structuralElements)
                Toast.makeText(this, tr(com.gomezmart.app.R.string.c_estructura_copiada_al_piso, nextFloorId), Toast.LENGTH_SHORT).show()
            }
            
            currentFloorId = nextFloorId
            binding.txtToolbarTitle.text = tr(com.gomezmart.app.R.string.c_editor_piso, currentFloorId)
            loadFloor(currentFloorId)
        }
    }

    private fun setupCollapsiblePanel() {
        binding.headerTools.setOnClickListener {
            val isExpanded = binding.expandableContent.visibility == View.VISIBLE
            binding.expandableContent.visibility = if (isExpanded) View.GONE else View.VISIBLE
            binding.imgExpandIcon.rotation = if (isExpanded) 0f else 180f
        }
    }

    private fun loadInitialData() {
        lifecycleScope.launch {
            allRooms = database.hotelDao().getAllRooms().first()
            val layouts = database.hotelDao().getAllLayouts().first()
            allLayoutsSnapshot = layouts.toMutableList()
            
            binding.editorMapView.roomNames = allRooms.associate { it.id to it.number }
            loadFloor(currentFloorId)
            binding.editorMapView.isEditMode = true
        }
    }

    private fun loadFloor(floorId: Int) {
        currentFloorId = floorId
        binding.editorMapView.layoutElements = allLayoutsSnapshot.filter { it.floorId == floorId }.toMutableList()
        binding.editorMapView.invalidate()
        historyStack.clear() 
    }

    private fun syncCurrentFloorToSnapshot() {
        allLayoutsSnapshot.removeAll { it.floorId == currentFloorId }
        val currentElements = binding.editorMapView.layoutElements.map { it.copy(floorId = currentFloorId) }
        allLayoutsSnapshot.addAll(currentElements)
    }

    private fun setupUndoButton() {
        binding.editorMapView.onHistorySaveRequested = { saveStateToHistory() }
        binding.btnUndo.setOnClickListener {
            if (historyStack.isNotEmpty()) {
                val lastState = historyStack.removeAt(historyStack.size - 1)
                binding.editorMapView.layoutElements = lastState.map { it.copy() }.toMutableList()
                binding.editorMapView.invalidate()
            }
        }
    }

    private fun saveStateToHistory() {
        val snapshot = binding.editorMapView.layoutElements.map { it.copy() }
        historyStack.add(snapshot)
        if (historyStack.size > MAX_HISTORY) historyStack.removeAt(0)
    }

    private fun setupZoomButton() {
        binding.btnResetZoom.setOnClickListener {
            val isExpanded = binding.layoutZoomActions.visibility == View.VISIBLE
            if (isExpanded) {
                binding.editorMapView.setZoom(1.0f)
                binding.layoutZoomActions.visibility = View.GONE
            } else {
                binding.layoutZoomActions.visibility = View.VISIBLE
            }
        }
        binding.btnZoomIn.setOnClickListener { binding.editorMapView.zoomIn() }
        binding.btnZoomOut.setOnClickListener { binding.editorMapView.zoomOut() }
    }

    private fun setupListeners() {
        binding.editorMapView.onElementModified = { modified ->
            modified.isSynced = false
            if (modified.type == "WALL" && modified.baseId != null) {
                val baseId = modified.baseId
                allLayoutsSnapshot.filter { it.baseId == baseId && it.id != modified.id }.forEach { other ->
                    other.x = modified.x
                    other.y = modified.y
                    other.width = modified.width
                    other.height = modified.height
                    other.rotation = modified.rotation
                    other.strokeWidth = modified.strokeWidth
                    other.isHollow = modified.isHollow
                    other.isSynced = false
                }
            }
        }

        binding.editorMapView.onDuplicateRequested = { element ->
            handleDuplicate(element)
        }

        binding.btnDuplicate.setOnClickListener {
            binding.editorMapView.selectedElement?.let { handleDuplicate(it) }
        }

        binding.btnDuplicateSelection.setOnClickListener {
            binding.editorMapView.selectedElement?.let { handleDuplicate(it) }
        }

        binding.btnToggleBaseWall.setOnClickListener {
            val element = binding.editorMapView.selectedElement ?: return@setOnClickListener
            if (element.type == "WALL") {
                saveStateToHistory()
                if (element.baseId == null) {
                    val newBaseId = UUID.randomUUID().toString()
                    element.baseId = newBaseId
                    binding.btnToggleBaseWall.text = tr(com.gomezmart.app.R.string.c_pared_base_activado)
                    Toast.makeText(this, tr(com.gomezmart.app.R.string.c_esta_pared_ahora_se_sincronizara_en), Toast.LENGTH_SHORT).show()
                } else {
                    element.baseId = null
                    binding.btnToggleBaseWall.text = tr(com.gomezmart.app.R.string.c_sincronizar_entre_pisos)
                    Toast.makeText(this, tr(com.gomezmart.app.R.string.c_esta_pared_ahora_es_independiente), Toast.LENGTH_SHORT).show()
                }
                binding.editorMapView.invalidate()
            }
        }

        binding.editorMapView.onElementSelected = { element ->
            val titleParams = binding.txtToolsTitle.layoutParams as RelativeLayout.LayoutParams
            
            if (element != null) {
                binding.gridMainTools.visibility = View.GONE
                binding.layoutElementControls.visibility = View.VISIBLE
                binding.btnHeaderDelete.visibility = View.VISIBLE
                
                titleParams.removeRule(RelativeLayout.CENTER_IN_PARENT)
                titleParams.addRule(RelativeLayout.ALIGN_PARENT_START)
                titleParams.addRule(RelativeLayout.CENTER_VERTICAL)
                binding.txtToolsTitle.layoutParams = titleParams

                val isWall = element.type == "WALL"; val isDoor = element.type == "DOOR"; val isRoom = element.type == "ROOM"
                
                binding.btnFlipSide.visibility = if (isDoor) View.VISIBLE else View.GONE
                binding.btnFlipOpening.visibility = if (isDoor) View.VISIBLE else View.GONE
                
                binding.layoutThickness.visibility = if (isWall) View.VISIBLE else View.GONE
                binding.btnToggleBaseWall.visibility = if (isWall) View.VISIBLE else View.GONE
                binding.btnDuplicateSelection.visibility = if (isRoom) View.VISIBLE else View.GONE
                
                if (isWall) {
                    binding.sliderThickness.value = element.strokeWidth.coerceIn(2f, 40f)
                    binding.btnToggleHollow.text = if (element.isHollow) "Sin Relleno" else "Con Relleno"
                    binding.btnToggleBaseWall.text = if (element.baseId != null) "Pared Base: ACTIVADO" else "Sincronizar entre pisos"
                }
                
                if (binding.expandableContent.visibility == View.GONE) {
                    binding.expandableContent.visibility = View.VISIBLE
                    binding.imgExpandIcon.rotation = 180f
                }
            } else {
                binding.gridMainTools.visibility = View.VISIBLE
                binding.layoutElementControls.visibility = View.GONE
                binding.btnHeaderDelete.visibility = View.GONE
                
                titleParams.removeRule(RelativeLayout.ALIGN_PARENT_START)
                titleParams.addRule(RelativeLayout.CENTER_IN_PARENT)
                binding.txtToolsTitle.layoutParams = titleParams

                binding.expandableContent.visibility = View.VISIBLE
                binding.imgExpandIcon.rotation = 180f
            }
        }

        binding.btnFlipSide.setOnClickListener {
            binding.editorMapView.selectedElement?.let { if (it.type == "DOOR") { saveStateToHistory(); it.isHollow = !it.isHollow; binding.editorMapView.invalidate() } }
        }
        binding.btnFlipOpening.setOnClickListener {
            binding.editorMapView.selectedElement?.let { if (it.type == "DOOR") { saveStateToHistory(); it.strokeWidth = if (it.strokeWidth > 5f) 2f else 8f; binding.editorMapView.invalidate() } }
        }
        binding.sliderThickness.addOnChangeListener { _, value, fromUser ->
            if (fromUser) binding.editorMapView.selectedElement?.let { it.strokeWidth = value; binding.editorMapView.invalidate() }
        }
        binding.btnToggleHollow.setOnClickListener {
            binding.editorMapView.selectedElement?.let { saveStateToHistory(); it.isHollow = !it.isHollow; binding.btnToggleHollow.text = if (it.isHollow) "Poner Relleno" else "Quitar Relleno"; binding.editorMapView.invalidate() }
        }
        binding.btnAddWall.setOnClickListener {
            saveStateToHistory()
            val newWall = HotelRoomLayoutEntity(type = "WALL", floorId = currentFloorId, x = 100f, y = 100f, width = 600f, height = 50f, isHollow = false, strokeWidth = 8f)
            binding.editorMapView.layoutElements.add(newWall); binding.editorMapView.constrainToCanvas(newWall); binding.editorMapView.invalidate()
        }
        binding.btnAddDoor.setOnClickListener {
            saveStateToHistory()
            val newDoor = HotelRoomLayoutEntity(type = "DOOR", floorId = currentFloorId, x = 150f, y = 150f, width = 100f, height = 12f, isHollow = false, strokeWidth = 2f)
            binding.editorMapView.layoutElements.add(newDoor); binding.editorMapView.constrainToCanvas(newDoor); binding.editorMapView.invalidate()
        }
        binding.btnAddRoom.setOnClickListener {
            if (allRooms.isEmpty()) {
                Toast.makeText(this, tr(com.gomezmart.app.R.string.c_primero_debes_registrar_habitaciones_en), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val usedRoomIds = allLayoutsSnapshot.filter { it.type == "ROOM" }.mapNotNull { it.roomId }
            val currentUsed = binding.editorMapView.layoutElements.filter { it.type == "ROOM" }.mapNotNull { it.roomId }
            val totalUsed = (usedRoomIds + currentUsed).distinct()
            val availableRooms = allRooms.filter { it.id !in totalUsed }

            if (availableRooms.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle(tr(com.gomezmart.app.R.string.c_sin_habitaciones_disponibles))
                    .setMessage(tr(com.gomezmart.app.R.string.c_todas_las_habitaciones_registradas_ya_es))
                    .setPositiveButton(tr(com.gomezmart.app.R.string.c_ok), null)
                    .show()
                return@setOnClickListener
            }
            val roomNames = availableRooms.map { it.number }.toTypedArray()
            AlertDialog.Builder(this).setTitle(tr(com.gomezmart.app.R.string.c_vincular_habitacion)).setItems(roomNames) { _, which ->
                saveStateToHistory()
                val selectedRoom = availableRooms[which]
                val currentSelected = binding.editorMapView.selectedElement
                val baseWidth = if (currentSelected?.type == "ROOM") currentSelected.width else 250f
                val baseHeight = if (currentSelected?.type == "ROOM") currentSelected.height else 250f
                val newElement = HotelRoomLayoutEntity(roomId = selectedRoom.id, type = "ROOM", floorId = currentFloorId, x = 200f, y = 200f, width = baseWidth, height = baseHeight)
                binding.editorMapView.layoutElements.add(newElement); binding.editorMapView.constrainToCanvas(newElement); binding.editorMapView.roomNames = allRooms.associate { it.id to it.number }; binding.editorMapView.selectElement(newElement); binding.editorMapView.invalidate()
            }.show()
        }
        binding.btnDelete.setOnClickListener { binding.editorMapView.deleteSelected() }
        binding.btnHeaderDelete.setOnClickListener { binding.editorMapView.deleteSelected() }
        binding.btnRotate.setOnClickListener {
            binding.editorMapView.selectedElement?.let { saveStateToHistory(); it.rotation = (it.rotation + 90f) % 360f; binding.editorMapView.constrainToCanvas(it); binding.editorMapView.invalidate() }
        }
        binding.btnSave.setOnClickListener {
            syncCurrentFloorToSnapshot()
            lifecycleScope.launch {
                try {
                    val currentLayouts = database.hotelDao().getAllLayouts().first()
                    val snapshotIds = allLayoutsSnapshot.map { it.id }.toSet()
                    val syncManager = SyncManager(applicationContext)

                    for (layout in currentLayouts) {
                        if (layout.id !in snapshotIds) {
                            val deletedLayout = layout.copy(isDeleted = true, isSynced = false)
                            database.hotelDao().updateLayout(deletedLayout)
                            syncManager.syncHotelLayoutToCloud(deletedLayout)
                        }
                    }

                    for (element in allLayoutsSnapshot) {
                        val toSave = element.copy(isDeleted = false, isSynced = false)
                        database.hotelDao().insertLayout(toSave)
                        syncManager.syncHotelLayoutToCloud(toSave)
                    }
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@HotelMapEditorActivity, tr(com.gomezmart.app.R.string.c_piso_guardado_con_exito), Toast.LENGTH_SHORT).show()
                        finish()
                    }
                } catch (e: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@HotelMapEditorActivity, tr(com.gomezmart.app.R.string.c_error, e.message), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun handleDuplicate(element: HotelRoomLayoutEntity) {
        if (element.type == "ROOM") {
            val usedRoomIds = allLayoutsSnapshot.filter { it.type == "ROOM" }.mapNotNull { it.roomId }
            val currentUsed = binding.editorMapView.layoutElements.filter { it.type == "ROOM" }.mapNotNull { it.roomId }
            val totalUsed = (usedRoomIds + currentUsed).distinct()
            val availableRooms = allRooms.filter { it.id !in totalUsed }

            if (availableRooms.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle(tr(com.gomezmart.app.R.string.c_sin_habitaciones_disponibles))
                    .setMessage(tr(com.gomezmart.app.R.string.c_todas_las_habitaciones_ya_estan_en))
                    .setPositiveButton(tr(com.gomezmart.app.R.string.c_ok), null)
                    .show()
            } else {
                val roomNames = availableRooms.map { it.number }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(tr(com.gomezmart.app.R.string.c_duplicar_como_habitacion))
                    .setItems(roomNames) { _, which ->
                        saveStateToHistory()
                        val selectedRoom = availableRooms[which]
                        val copy = element.copy(
                            id = UUID.randomUUID().toString(),
                            roomId = selectedRoom.id,
                            x = (element.x + 40f).coerceIn(0f, binding.editorMapView.CANVAS_WIDTH - element.width),
                            y = (element.y + 40f).coerceIn(0f, binding.editorMapView.CANVAS_HEIGHT - element.height)
                        )
                        binding.editorMapView.layoutElements.add(copy)
                        binding.editorMapView.selectElement(copy)
                        binding.editorMapView.invalidate()
                    }.show()
            }
        } else {
            saveStateToHistory()
            val copy = element.copy(
                id = UUID.randomUUID().toString(),
                x = (element.x + 30f).coerceIn(0f, binding.editorMapView.CANVAS_WIDTH - element.width),
                y = (element.y + 30f).coerceIn(0f, binding.editorMapView.CANVAS_HEIGHT - element.height)
            )
            binding.editorMapView.layoutElements.add(copy)
            binding.editorMapView.selectElement(copy)
            binding.editorMapView.invalidate()
        }
    }
}
