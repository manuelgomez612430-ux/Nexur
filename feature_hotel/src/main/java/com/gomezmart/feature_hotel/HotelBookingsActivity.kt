package com.gomezmart.feature_hotel

import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelBookingRequest
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.ActivityHotelBookingsBinding
import com.gomezmart.app.databinding.DialogAddHotelBookingBinding
import com.gomezmart.app.databinding.ItemBookingRequestBinding
import com.gomezmart.app.databinding.ItemHotelGuestHistoryBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class HotelBookingsActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelBookingsBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val db = FirebaseFirestore.getInstance()
    private lateinit var adapter: BookingsAdapter
    private var allRooms: List<HotelRoomEntity> = emptyList()
    private var confirmedBookingsJob: Job? = null
    private var requestsRegistration: ListenerRegistration? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHotelBookingsBinding.inflate(layoutInflater)
            setContentView(binding.root)

            applyWindowInsets(binding.appBarBookings, applyTop = true, applyBottom = false)
            applyWindowInsets(binding.rvBookings, applyTop = false, applyBottom = true)
            applyWindowInsetsMargins(binding.fabAddBooking, applyTop = false, applyBottom = true)

            binding.toolbarBookings.setNavigationOnClickListener { finish() }

            setupRecyclerView()
            setupListeners()
            loadData()

            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit().putBoolean("has_new_booking_request", false).apply()
        } catch (e: Exception) {
            android.util.Log.e("HotelBookings", "Error al iniciar HotelBookingsActivity", e)
            Toast.makeText(this, "Error al abrir Reservas: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onDestroy() {
        confirmedBookingsJob?.cancel()
        requestsRegistration?.remove()
        requestsRegistration = null
        super.onDestroy()
    }

    private fun setupRecyclerView() {
        adapter = BookingsAdapter(
            onCheckIn = { booking -> performCheckInFromBooking(booking) },
            onCancel = { booking -> cancelBooking(booking) },
            onAcceptRequest = { request -> acceptBookingRequest(request) },
            onRejectRequest = { request -> rejectBookingRequest(request) }
        )
        binding.rvBookings.layoutManager = LinearLayoutManager(this)
        binding.rvBookings.adapter = adapter
    }

    private fun setupListeners() {
        binding.fabAddBooking.setOnClickListener { showAddBookingDialog() }
        binding.btnEmptyCreateBooking.setOnClickListener { showAddBookingDialog() }

        binding.toggleBookingTabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.btnShowRequests) {
                    loadBookingRequests()
                } else {
                    loadConfirmedBookings()
                }
            }
        }
    }

    private fun loadData() {
        lifecycleScope.launch {
            database.hotelDao().getAllRooms().collectLatest { rooms ->
                allRooms = rooms
                adapter.updateRooms(rooms)
                if (confirmedBookingsJob == null) {
                    loadConfirmedBookings()
                }
            }
        }
    }

    private fun loadConfirmedBookings() {
        requestsRegistration?.remove()
        requestsRegistration = null
        confirmedBookingsJob?.cancel()
        confirmedBookingsJob = lifecycleScope.launch {
            database.hotelDao().getAllBookings().collectLatest { bookings ->
                val confirmed = bookings.filter { it.status == "CONFIRMED" }.sortedBy { it.checkInDate }
                if (binding.toggleBookingTabs.checkedButtonId == R.id.btnShowBookings) {
                    val isEmpty = confirmed.isEmpty()
                    binding.rvBookings.visibility = if (isEmpty) View.GONE else View.VISIBLE
                    binding.layoutEmptyBookings.visibility = if (isEmpty) View.VISIBLE else View.GONE
                    if (isEmpty) {
                        binding.tvEmptyBookingsIcon.text = "🛎️"
                        binding.tvEmptyBookingsTitle.text = "No hay reservas confirmadas"
                        binding.tvEmptyBookingsDesc.text = "Presiona 'Nueva Reserva' para agendar una habitación o revisa la pestaña de Solicitudes."
                        binding.btnEmptyCreateBooking.visibility = View.VISIBLE
                    }
                    adapter.submitList(confirmed.map { BookableItem.Booking(it) })
                }
            }
        }
    }

    private fun loadBookingRequests() {
        confirmedBookingsJob?.cancel()
        confirmedBookingsJob = null
        requestsRegistration?.remove()
        requestsRegistration = null

        if (isGuestUser()) {
            binding.rvBookings.visibility = View.GONE
            binding.layoutEmptyBookings.visibility = View.VISIBLE
            binding.tvEmptyBookingsIcon.text = "📬"
            binding.tvEmptyBookingsTitle.text = "Sin solicitudes pendientes"
            binding.tvEmptyBookingsDesc.text = "Inicia sesión para recibir solicitudes directas de clientes desde el mercado."
            binding.btnEmptyCreateBooking.visibility = View.GONE
            return
        }
        val userId = FirebaseAuth.getInstance().currentUser?.uid ?: return
        requestsRegistration = db.collection("users").document(userId)
            .collection("booking_requests")
            .whereEqualTo("status", "PENDING")
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || isFinishing || isDestroyed) return@addSnapshotListener

                val requests = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(HotelBookingRequest::class.java)?.copy(id = doc.id)
                }

                if (binding.toggleBookingTabs.checkedButtonId == R.id.btnShowRequests) {
                    val isEmpty = requests.isEmpty()
                    binding.rvBookings.visibility = if (isEmpty) View.GONE else View.VISIBLE
                    binding.layoutEmptyBookings.visibility = if (isEmpty) View.VISIBLE else View.GONE
                    if (isEmpty) {
                        binding.tvEmptyBookingsIcon.text = "📬"
                        binding.tvEmptyBookingsTitle.text = "Sin solicitudes pendientes"
                        binding.tvEmptyBookingsDesc.text = "Los huéspedes que reserven desde el mercado o tu enlace público aparecerán aquí para ser confirmados."
                        binding.btnEmptyCreateBooking.visibility = View.GONE
                    }
                    adapter.submitList(requests.map { BookableItem.Request(it) })
                }
            }
    }

    /** Habitaciones libres (y su texto para el chat), primero las del tipo pedido. */
    private suspend fun freeRoomsFor(typeId: String): List<com.gomezmart.app.data.HotelRoomEntity> =
        database.hotelDao().getAllRoomsOnce()
            .filter { !it.isDeleted && (it.status == "FREE" || it.status == "DIRTY") }
            .sortedWith(compareBy({ it.roomTypeId != typeId }, { it.floor }, { it.number.toIntOrNull() ?: Int.MAX_VALUE }))

    private fun describeRoom(room: com.gomezmart.app.data.HotelRoomEntity): String {
        val points = com.gomezmart.app.util.HotelRoomAmenities.decode(room.amenities)
        val price = com.gomezmart.app.util.CurrencyManager.format(room.baseRate, this)
        val extra = if (points.isNotEmpty()) " · ${points.joinToString(", ")}" else ""
        return "• Habitación ${room.number} (${room.type}) · $price / noche$extra"
    }

    /** Reserva pedida por tipo: el dueño elige qué habitación libre asignar. */
    private fun pickRoomForRequest(request: HotelBookingRequest, onPicked: (com.gomezmart.app.data.HotelRoomEntity) -> Unit) {
        lifecycleScope.launch {
            val rooms = freeRoomsFor(request.roomTypeId)
            if (isFinishing || isDestroyed) return@launch
            if (rooms.isEmpty()) {
                Toast.makeText(this@HotelBookingsActivity, "No tienes habitaciones libres para asignar", Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = rooms.map { r ->
                val mark = if (r.roomTypeId == request.roomTypeId) "★ " else ""
                "$mark${r.number} · ${r.type} · ${com.gomezmart.app.util.CurrencyManager.format(r.baseRate, this@HotelBookingsActivity)}"
            }.toTypedArray()
            androidx.appcompat.app.AlertDialog.Builder(this@HotelBookingsActivity)
                .setTitle("Asignar habitación (${request.roomTypeName.ifBlank { "cualquier tipo" }})")
                .setItems(labels) { _, which -> onPicked(rooms[which]) }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    /**
     * Tras aceptar: coordinar con el huésped por chat. Puede escribirle con el resumen de la reserva
     * o enviarle la lista de habitaciones libres para que elija.
     */
    private fun offerChatWithGuest(request: HotelBookingRequest, assignedRoomName: String) {
        val buyerId = request.buyerId
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (buyerId.isBlank() || buyerId == "anonymous" || buyerId == myUid || isFinishing || isDestroyed) return
        val openChat = { message: String ->
            val chatId = if (myUid < buyerId) "${myUid}_$buyerId" else "${buyerId}_$myUid"
            startActivity(Intent(this, com.gomezmart.app.ChatActivity::class.java).apply {
                putExtra("ORDER_ID", chatId)
                putExtra("OTHER_USER_ID", buyerId)
                putExtra("OTHER_USER_NAME", request.guestName.ifBlank { "Huésped" })
                putExtra("IS_DIRECT", true)
                putExtra("PREFILL_MESSAGE", message)
            })
        }
        val date = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date(request.bookingDate))
        val summary = "¡Hola ${request.guestName}! Tu reserva está confirmada ✅\n" +
            "$assignedRoomName · llegada $date · ${request.stayNights} noche(s).\n" +
            "Cualquier consulta, escríbeme por aquí."
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Reserva aceptada ✅")
            .setMessage("Coordina con ${request.guestName.ifBlank { "el huésped" }} por chat.")
            .setPositiveButton("💬 Escribir al huésped") { _, _ -> openChat(summary) }
            .setNeutralButton("🛏️ Enviar habitaciones libres") { _, _ ->
                lifecycleScope.launch {
                    val rooms = freeRoomsFor(request.roomTypeId)
                    val text = if (rooms.isEmpty()) summary else
                        "¡Hola ${request.guestName}! Estas son mis habitaciones libres:\n" +
                            rooms.take(15).joinToString("\n") { describeRoom(it) } +
                            "\n¿Cuál prefieres?"
                    openChat(text)
                }
            }
            .setNegativeButton("Ahora no", null)
            .show()
    }

    private fun acceptBookingRequest(request: HotelBookingRequest) {
        if (isGuestUser()) return
        if (request.roomId.isBlank()) {
            pickRoomForRequest(request) { room ->
                acceptBookingRequest(request.copy(roomId = room.id, roomName = "Habitación ${room.number}"))
            }
            return
        }
        lifecycleScope.launch {
            try {
                val userId = FirebaseAuth.getInstance().currentUser?.uid ?: return@launch
                val room = database.hotelDao().getRoomById(request.roomId)
                val nights = request.stayNights.coerceAtLeast(1)
                val calculatedTotal = (room?.baseRate ?: 0.0) * nights

                val booking = HotelBookingEntity(
                    id = request.id,
                    roomId = request.roomId,
                    guestName = request.guestName,
                    guestDoc = request.guestDoc,
                    guestPhone = request.guestPhone,
                    guestOrigin = request.guestOrigin,
                    guestNationality = request.guestNationality,
                    checkInDate = request.bookingDate,
                    checkOutDate = request.bookingDate + (nights * 24L * 60L * 60L * 1000L),
                    totalAmount = calculatedTotal,
                    status = "CONFIRMED"
                )

                database.hotelDao().insertBooking(booking)
                if (room != null && (room.status == "FREE" || room.status == "DIRTY")) {
                    database.hotelDao().updateRoomStatus(request.roomId, "RESERVED")
                }

                val syncManager = SyncManager(applicationContext)
                syncManager.syncHotelBookingToCloud(booking)
                database.hotelDao().getRoomById(request.roomId)?.let { syncManager.syncHotelRoomToCloud(it) }

                db.collection("users").document(userId).collection("booking_requests").document(request.id)
                    .update(mapOf("status" to "ACCEPTED", "roomId" to request.roomId, "roomName" to request.roomName))

                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@HotelBookingsActivity, "Reserva Aceptada ✅", Toast.LENGTH_SHORT).show()
                    offerChatWithGuest(request, request.roomName.ifBlank { "Tu habitación" })
                }
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@HotelBookingsActivity, "Error al aceptar reserva: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun rejectBookingRequest(request: HotelBookingRequest) {
        if (isGuestUser()) return
        lifecycleScope.launch {
            try {
                val userId = FirebaseAuth.getInstance().currentUser?.uid ?: return@launch

                db.collection("users").document(userId).collection("booking_requests").document(request.id)
                    .update("status", "REJECTED")

                if (request.buyerId.isNotEmpty() && request.buyerId != "anonymous") {
                    val msg = mapOf(
                        "title" to "Reserva Rechazada",
                        "content" to "Lo sentimos, tu reserva para la habitación ${request.roomName} ha sido rechazada.",
                        "timestamp" to FieldValue.serverTimestamp()
                    )
                    db.collection("users").document(request.buyerId).collection("messages").add(msg)
                }

                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@HotelBookingsActivity, "Reserva Rechazada ❌", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@HotelBookingsActivity, "Error al rechazar reserva: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun cancelBooking(booking: HotelBookingEntity) {
        lifecycleScope.launch {
            val cancelled = booking.copy(status = "CANCELLED", isDeleted = true)
            database.hotelDao().updateBooking(cancelled)
            val syncManager = SyncManager(applicationContext)
            syncManager.syncHotelBookingToCloud(cancelled)

            val room = database.hotelDao().getRoomById(booking.roomId)
            if (room != null && room.status == "RESERVED") {
                val remaining = database.hotelDao().getAllBookings().first()
                val hasOtherConfirmed = remaining.any {
                    it.id != booking.id && it.roomId == booking.roomId && it.status == "CONFIRMED"
                }
                if (!hasOtherConfirmed) {
                    val freedRoom = room.copy(status = "FREE")
                    database.hotelDao().updateRoom(freedRoom)
                    syncManager.syncHotelRoomToCloud(freedRoom)
                }
            }
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@HotelBookingsActivity, "Reserva cancelada", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun performCheckInFromBooking(booking: HotelBookingEntity) {
        val room = allRooms.find { it.id == booking.roomId }
        val intent = Intent(this, HotelCheckInActivity::class.java).apply {
            putExtra("BOOKING_ID", booking.id)
            putExtra("ROOM_ID", booking.roomId)
            putExtra("ROOM_NUMBER", room?.number ?: "")
            putExtra("BASE_RATE", room?.baseRate ?: 0.0)
            putExtra("GUEST_NAME", booking.guestName)
            putExtra("GUEST_DOC", booking.guestDoc)
            putExtra("GUEST_PHONE", booking.guestPhone)
            putExtra("GUEST_ORIGIN", booking.guestOrigin)
        }
        startActivity(intent)
        finish()
    }

    private fun showAddBookingDialog() {
        if (allRooms.isEmpty()) {
            Toast.makeText(this, "Primero debes registrar habitaciones en la pestaña Hotel", Toast.LENGTH_SHORT).show()
            return
        }

        val dialogBinding = DialogAddHotelBookingBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog)
            .setView(dialogBinding.root)
            .create()

        var selectedRoom: HotelRoomEntity = allRooms[0]
        var checkInCalendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var stayNights = 1
        val dateFormat = SimpleDateFormat("EEE, d MMM yyyy", Locale("es", "PE"))
        val checkOutFormat = SimpleDateFormat("EEE, d MMM yyyy", Locale("es", "PE"))

        fun updateDateChipsHighlight(mode: Int) { // 0: Hoy, 1: Mañana, 2: Calendario
            val purple100 = ContextCompat.getColor(this, R.color.purple_100)
            val purple700 = ContextCompat.getColor(this, R.color.purple_700)
            val slate100 = ContextCompat.getColor(this, R.color.slate_100)
            val slate700 = ContextCompat.getColor(this, R.color.slate_700)

            dialogBinding.btnDateToday.setBackgroundColor(if (mode == 0) purple100 else slate100)
            dialogBinding.btnDateToday.setTextColor(if (mode == 0) purple700 else slate700)

            dialogBinding.btnDateTomorrow.setBackgroundColor(if (mode == 1) purple100 else slate100)
            dialogBinding.btnDateTomorrow.setTextColor(if (mode == 1) purple700 else slate700)

            dialogBinding.btnDateCalendar.setBackgroundColor(if (mode == 2) purple100 else slate100)
            dialogBinding.btnDateCalendar.setTextColor(if (mode == 2) purple700 else slate700)
        }

        fun updateNightsChipsHighlight(nights: Int) {
            val purple700 = ContextCompat.getColor(this, R.color.purple_700)
            val slate700 = ContextCompat.getColor(this, R.color.slate_700)

            fun styleChip(chip: Chip, selected: Boolean) {
                chip.setChipBackgroundColorResource(if (selected) R.color.purple_100 else R.color.white)
                chip.setTextColor(if (selected) purple700 else slate700)
                chip.chipStrokeWidth = if (selected) 0f else resources.displayMetrics.density
            }

            styleChip(dialogBinding.chip1Night, nights == 1)
            styleChip(dialogBinding.chip2Nights, nights == 2)
            styleChip(dialogBinding.chip3Nights, nights == 3)
            styleChip(dialogBinding.chipMoreNights, nights > 3)
            if (nights > 3) {
                dialogBinding.chipMoreNights.text = "$nights Noches"
            } else {
                dialogBinding.chipMoreNights.text = "+ Más"
            }
        }

        fun updateBookingCalculations() {
            val formattedDate = dateFormat.format(checkInCalendar.time).replaceFirstChar { it.uppercase() }
            dialogBinding.tvFormattedCheckIn.text = formattedDate
            dialogBinding.tvNightsBadge.text = if (stayNights == 1) "1 Noche" else "$stayNights Noches"

            val checkOutCal = checkInCalendar.clone() as Calendar
            checkOutCal.add(Calendar.DAY_OF_YEAR, stayNights)
            val formattedCheckOut = checkOutFormat.format(checkOutCal.time).replaceFirstChar { it.uppercase() }
            dialogBinding.tvCheckOutNotice.text = "🚪 Salida estimada: $formattedCheckOut (12:00 PM)"

            val total = selectedRoom.baseRate * stayNights
            dialogBinding.tvBookingTotalDisplay.text = "S/ ${String.format(Locale.US, "%.2f", total)}"

            val deposit = dialogBinding.etDepositAmount.text.toString().toDoubleOrNull() ?: 0.0
            val pending = (total - deposit).coerceAtLeast(0.0)
            dialogBinding.tvPendingBalanceDisplay.text = "S/ ${String.format(Locale.US, "%.2f", pending)}"
        }

        // 1. Selector de Habitación
        val roomDisplayList = allRooms.map {
            "Hab. ${it.number} (${it.type}) - S/ ${String.format(Locale.US, "%.2f", it.baseRate)}/noche"
        }
        val roomAdapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, roomDisplayList)
        dialogBinding.actvSelectRoom.setAdapter(roomAdapter)

        dialogBinding.actvSelectRoom.setText(roomDisplayList[0], false)
        dialogBinding.actvSelectRoom.setOnItemClickListener { _, _, position: Int, _ ->
            if (position in allRooms.indices) {
                selectedRoom = allRooms[position]
                updateBookingCalculations()
            }
        }

        // Click listeners fecha
        dialogBinding.btnDateToday.setOnClickListener {
            checkInCalendar = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 12)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            updateDateChipsHighlight(0)
            updateBookingCalculations()
        }

        dialogBinding.btnDateTomorrow.setOnClickListener {
            checkInCalendar = Calendar.getInstance().apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 12)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            updateDateChipsHighlight(1)
            updateBookingCalculations()
        }

        val pickDateAction = {
            val cal = checkInCalendar
            DatePickerDialog(this, { _, y, m, d ->
                checkInCalendar = Calendar.getInstance().apply {
                    set(y, m, d, 12, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                updateDateChipsHighlight(2)
                updateBookingCalculations()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        dialogBinding.btnDateCalendar.setOnClickListener { pickDateAction() }
        dialogBinding.layoutPickDateDirect.setOnClickListener { pickDateAction() }

        // Click listeners noches
        dialogBinding.chip1Night.setOnClickListener {
            stayNights = 1
            updateNightsChipsHighlight(1)
            updateBookingCalculations()
        }
        dialogBinding.chip2Nights.setOnClickListener {
            stayNights = 2
            updateNightsChipsHighlight(2)
            updateBookingCalculations()
        }
        dialogBinding.chip3Nights.setOnClickListener {
            stayNights = 3
            updateNightsChipsHighlight(3)
            updateBookingCalculations()
        }
        dialogBinding.chipMoreNights.setOnClickListener {
            stayNights = if (stayNights in 1..3) 4 else if (stayNights < 7) stayNights + 1 else 1
            updateNightsChipsHighlight(stayNights)
            updateBookingCalculations()
        }

        // Listener dinámico para adelanto / seña
        dialogBinding.etDepositAmount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val total = selectedRoom.baseRate * stayNights
                val deposit = s?.toString()?.toDoubleOrNull() ?: 0.0
                val pending = (total - deposit).coerceAtLeast(0.0)
                dialogBinding.tvPendingBalanceDisplay.text = "S/ ${String.format(Locale.US, "%.2f", pending)}"
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Inicializar cálculos
        updateDateChipsHighlight(0)
        updateNightsChipsHighlight(1)
        updateBookingCalculations()

        dialogBinding.btnCloseDialog.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancelBooking.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnSubmitBooking.setOnClickListener {
            val guestName = dialogBinding.etGuestName.text.toString().trim()
            if (guestName.isEmpty()) {
                dialogBinding.layoutGuestName.error = "Ingresa el nombre del huésped"
                dialogBinding.etGuestName.requestFocus()
                return@setOnClickListener
            }
            dialogBinding.layoutGuestName.error = null

            val doc = dialogBinding.etGuestDoc.text.toString().trim()
            val phone = dialogBinding.etGuestPhone.text.toString().trim()
            val origin = dialogBinding.etGuestOrigin.text.toString().trim()
            val deposit = dialogBinding.etDepositAmount.text.toString().toDoubleOrNull() ?: 0.0
            val notes = dialogBinding.etBookingNotes.text.toString().trim()

            val checkInTimestamp = checkInCalendar.timeInMillis
            val checkOutTimestamp = checkInCalendar.timeInMillis + (stayNights * 24L * 60L * 60L * 1000L)
            val totalAmount = selectedRoom.baseRate * stayNights

            createBooking(
                roomId = selectedRoom.id,
                name = guestName,
                doc = doc,
                phone = phone,
                origin = origin,
                checkInDate = checkInTimestamp,
                checkOutDate = checkOutTimestamp,
                stayNights = stayNights,
                deposit = deposit,
                totalAmount = totalAmount,
                notes = if (notes.isNotEmpty()) notes else null
            )
            dialog.dismiss()
        }

        dialog.show()
        val width = (resources.displayMetrics.widthPixels * 0.95).toInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun createBooking(
        roomId: String,
        name: String,
        doc: String,
        phone: String,
        origin: String,
        checkInDate: Long,
        checkOutDate: Long,
        stayNights: Int,
        deposit: Double,
        totalAmount: Double,
        notes: String?
    ) {
        lifecycleScope.launch {
            val booking = HotelBookingEntity(
                roomId = roomId,
                guestName = name,
                guestDoc = doc,
                guestPhone = phone,
                guestOrigin = if (origin.isNotEmpty()) origin else null,
                guestNationality = "NACIONAL",
                checkInDate = checkInDate,
                checkOutDate = checkOutDate,
                initialNightsPaid = stayNights,
                deposit = deposit,
                totalAmount = totalAmount,
                status = "CONFIRMED",
                notes = notes
            )
            database.hotelDao().insertBooking(booking)
            val room = database.hotelDao().getRoomById(roomId)
            if (room != null && (room.status == "FREE" || room.status == "DIRTY")) {
                val updatedRoom = room.copy(status = "RESERVED")
                database.hotelDao().updateRoom(updatedRoom)
                SyncManager(applicationContext).syncHotelRoomToCloud(updatedRoom)
            }
            SyncManager(applicationContext).syncHotelBookingToCloud(booking)
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@HotelBookingsActivity, "Reserva registrada con éxito ✅", Toast.LENGTH_SHORT).show()
            }
        }
    }

    sealed class BookableItem {
        data class Booking(val booking: HotelBookingEntity) : BookableItem()
        data class Request(val request: HotelBookingRequest) : BookableItem()
    }

    private class BookableDiffCallback : DiffUtil.ItemCallback<BookableItem>() {
        override fun areItemsTheSame(oldItem: BookableItem, newItem: BookableItem): Boolean = when {
            oldItem is BookableItem.Booking && newItem is BookableItem.Booking -> oldItem.booking.id == newItem.booking.id
            oldItem is BookableItem.Request && newItem is BookableItem.Request -> oldItem.request.id == newItem.request.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: BookableItem, newItem: BookableItem): Boolean = oldItem == newItem
    }

    inner class BookingsAdapter(
        private val onCheckIn: (HotelBookingEntity) -> Unit,
        private val onCancel: (HotelBookingEntity) -> Unit,
        private val onAcceptRequest: (HotelBookingRequest) -> Unit,
        private val onRejectRequest: (HotelBookingRequest) -> Unit
    ) : ListAdapter<BookableItem, RecyclerView.ViewHolder>(BookableDiffCallback()) {

        private var roomsMap: Map<String, HotelRoomEntity> = emptyMap()
        private val dateFormat = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

        fun updateRooms(rooms: List<HotelRoomEntity>) {
            roomsMap = rooms.associateBy { it.id }
            notifyDataSetChanged()
        }

        override fun getItemViewType(position: Int): Int = if (getItem(position) is BookableItem.Booking) 1 else 2

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return if (viewType == 1) {
                BookingViewHolder(ItemHotelGuestHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))
            } else {
                RequestViewHolder(ItemBookingRequestBinding.inflate(LayoutInflater.from(parent.context), parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = getItem(position)
            if (holder is BookingViewHolder && item is BookableItem.Booking) {
                val b = item.booking
                val room = roomsMap[b.roomId]
                with(holder.binding) {
                    tvGuestName.text = b.guestName
                    tvGuestDoc.text = "Doc: ${b.guestDoc}"
                    tvRoomNumber.text = "Hab. ${room?.number ?: "?"}"
                    tvStayDuration.text = "Reserva: ${dateFormat.format(Date(b.checkInDate))}"
                    chipNationality.text = "CONFIRMADA"
                    chipNationality.setChipBackgroundColorResource(R.color.sky_600)
                    tvTotalAmount.text = "Realizar Check-in >"
                    tvTotalAmount.setOnClickListener { onCheckIn(b) }
                    root.setOnLongClickListener {
                        AlertDialog.Builder(root.context)
                            .setTitle("¿Cancelar reserva?")
                            .setPositiveButton("Sí") { _, _ -> onCancel(b) }
                            .setNegativeButton("No", null)
                            .show()
                        true
                    }
                }
            } else if (holder is RequestViewHolder && item is BookableItem.Request) {
                val r = item.request
                with(holder.binding) {
                    tvReqGuestName.text = r.guestName
                    tvReqDetails.text = "Hab. ${r.roomName} | ${r.stayNights} noches"
                    tvReqPhone.text = r.guestPhone
                    tvReqDate.text = "Fecha: ${dateFormat.format(Date(r.bookingDate))}"
                    btnAcceptRequest.setOnClickListener { onAcceptRequest(r) }
                    btnRejectRequest.setOnClickListener { onRejectRequest(r) }
                    btnCallGuest.setOnClickListener {
                        if (r.guestPhone.isNotBlank()) {
                            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${r.guestPhone}"))
                            root.context.startActivity(intent)
                        } else {
                            Toast.makeText(root.context, "El huésped no registró teléfono", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        inner class BookingViewHolder(val binding: ItemHotelGuestHistoryBinding) : RecyclerView.ViewHolder(binding.root)
        inner class RequestViewHolder(val binding: ItemBookingRequestBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
