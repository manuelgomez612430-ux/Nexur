package com.gomezmart.feature_hotel

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.adapter.HotelMovementAdapter
import com.gomezmart.app.adapter.HotelMovementItem
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.databinding.ActivityHotelManageRoomBinding
import com.gomezmart.app.util.CurrencyManager
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HotelManageRoomActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelManageRoomBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: HotelMovementAdapter
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    
    private var roomId: String? = null
    private var activeBooking: HotelBookingEntity? = null
    private var pendingReceiptRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHotelManageRoomBinding.inflate(layoutInflater)
            setContentView(binding.root)

            applyWindowInsets(binding.appBarManage, applyTop = true, applyBottom = false)
            applyWindowInsets(binding.layoutManageFooter, applyTop = false, applyBottom = true)
            applyWindowInsetsMargins(binding.scrollManage, applyTop = false, applyBottom = true)

            roomId = intent.getStringExtra("ROOM_ID")
            val roomNumber = intent.getStringExtra("ROOM_NUMBER") ?: ""
            binding.toolbarManage.title = "Habitación $roomNumber"
            binding.toolbarManage.setNavigationOnClickListener { finish() }

            setupRecyclerView()
            loadData()
            setupListeners()
            setupPhoneInteractivity()

            roomId?.let { updateCleaningButtonUI(it) }
        } catch (e: Exception) {
            android.util.Log.e("HotelManageRoom", "Error al iniciar HotelManageRoomActivity", e)
            Toast.makeText(this, "Error al abrir la gestión: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onDestroy() {
        pendingReceiptRunnable?.let { handler.removeCallbacks(it) }
        pendingReceiptRunnable = null
        super.onDestroy()
    }

    private fun setupPhoneInteractivity() {
        binding.tvGuestPhone.setOnClickListener {
            val phone = activeBooking?.guestPhone?.trim() ?: ""
            if (phone.isNotEmpty() && phone != "-") {
                try {
                    val intent = Intent(Intent.ACTION_DIAL).apply {
                        data = Uri.parse("tel:$phone")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, "No se pudo abrir el marcador", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupRecyclerView() {
        adapter = HotelMovementAdapter()
        binding.rvMovements.layoutManager = LinearLayoutManager(this)
        binding.rvMovements.adapter = adapter
    }

    private fun loadData() {
        val currentRoomId = roomId
        if (currentRoomId.isNullOrBlank()) {
            Toast.makeText(this, "No se especificó la habitación", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        lifecycleScope.launch {
            var booking = database.hotelDao().getActiveBookingForRoom(currentRoomId)
            if (booking == null) {
                val latest = database.hotelDao().getLatestBookingForRoom(currentRoomId)
                if (latest != null && latest.status != "CHECKED_OUT") {
                    booking = latest
                }
            }

            if (booking == null) {
                val roomNumber = intent.getStringExtra("ROOM_NUMBER") ?: ""
                AlertDialog.Builder(this@HotelManageRoomActivity)
                    .setTitle("Habitación sin Huésped Activo")
                    .setMessage("La Habitación $roomNumber figura como ocupada, pero no tiene una estancia activa registrada en el sistema.\n\n¿Qué deseas hacer?")
                    .setPositiveButton("Liberar Habitación") { _, _ ->
                        lifecycleScope.launch {
                            database.hotelDao().updateRoomStatus(currentRoomId, "FREE")
                            val room = database.hotelDao().getRoomById(currentRoomId)
                            if (room != null) {
                                val updated = room.copy(status = "FREE")
                                database.hotelDao().updateRoom(updated)
                                SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updated)
                            }
                            Toast.makeText(this@HotelManageRoomActivity, "Habitación liberada correctamente ✅", Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    }
                    .setNeutralButton("Registrar Huésped") { _, _ ->
                        val i = Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                        i.putExtra("ROOM_ID", currentRoomId)
                        i.putExtra("ROOM_NUMBER", roomNumber)
                        startActivity(i)
                        finish()
                    }
                    .setNegativeButton("Volver") { _, _ ->
                        finish()
                    }
                    .setCancelable(false)
                    .show()
                return@launch
            }
            activeBooking = booking
            
            binding.tvAvatarInitial.text = booking.guestName.trim().firstOrNull()?.uppercase() ?: "H"
            binding.tvGuestName.text = booking.guestName
            binding.tvGuestDoc.text = "Doc: ${booking.guestDoc}"
            
            val phone = if (booking.guestPhone.isNotEmpty()) booking.guestPhone else "-"
            val origin = if (!booking.guestOrigin.isNullOrEmpty()) " • ${booking.guestOrigin}" else ""
            val nationality = if (booking.guestNationality == "FOREIGNER") " • Extranjero" else " • Nacional"
            
            binding.tvGuestNationality.text = nationality
            binding.tvGuestOrigin.text = origin
            binding.tvGuestPhone.text = if (phone != "-") phone else "Sin celular registrado"

            val inSdf = SimpleDateFormat("d 'de' MMMM, hh:mm a", Locale("es", "PE"))
            val outSdf = SimpleDateFormat("d 'de' MMMM, hh:mm a", Locale("es", "PE"))
            val inStr = inSdf.format(Date(booking.checkInDate)).replaceFirstChar { it.uppercase() }
            val outStr = if (booking.checkOutDate > 0) outSdf.format(Date(booking.checkOutDate)).replaceFirstChar { it.uppercase() } else "Por definir"
            binding.tvStayDates.text = "Entrada: $inStr • Entrega: $outStr"

            combine(
                database.hotelDao().getChargesForBooking(booking.id),
                database.hotelDao().getPaymentsForBooking(booking.id)
            ) { charges, payments ->
                Pair(charges, payments)
            }.collect { (charges, payments) ->
                updateUI(activeBooking ?: booking, charges, payments)
            }
        }
    }

    private fun updateUI(booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val totalStay = booking.totalAmount
        val totalExtraCharges = charges.sumOf { it.amount }

        // Si payments ya contiene registros, ese es el historial de pagos oficial.
        // Si payments está vacío pero booking.deposit > 0, tomamos booking.deposit como respaldo.
        val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
        val effectiveInitialNights = if (payments.isEmpty()) booking.initialNightsPaid else 0

        val totalPayments = payments.sumOf { it.amount } + effectiveDeposit
        val totalAccount = totalStay + totalExtraCharges
        val pendingBalance = (totalAccount - totalPayments).coerceAtLeast(0.0)

        binding.tvTotalAccount.text = CurrencyManager.format(totalAccount, this)

        if (pendingBalance <= 0.01) {
            binding.cardBalanceStatus.setCardBackgroundColor(Color.parseColor("#ECFDF5"))
            binding.cardBalanceStatus.strokeColor = Color.parseColor("#A7F3D0")
            binding.tvPendingBalanceLabel.text = "ESTADO DE PAGO"
            binding.tvPendingBalanceLabel.setTextColor(Color.parseColor("#059669"))
            binding.tvPendingBalance.text = CurrencyManager.format(0.0, this)
            binding.tvPendingBalance.setTextColor(Color.parseColor("#047857"))
            binding.tvBalanceBadge.text = "✓ TOTAL AL DÍA"
            binding.tvBalanceBadge.setTextColor(Color.parseColor("#059669"))
            binding.tvBalanceBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))

            // Footer adaptativo para huésped al día
            binding.btnPrimaryAction.text = "DAR SALIDA Y LIBERAR HABITACIÓN"
            binding.btnPrimaryAction.setIconResource(com.gomezmart.app.R.drawable.ic_door_exit_24)
            binding.btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            binding.btnPrimaryAction.setOnClickListener { performCheckOut() }

            binding.btnSecondaryAction.text = "+ Registrar Pago o Adelanto Adicional"
            binding.btnSecondaryAction.setTextColor(Color.parseColor("#334155"))
            binding.btnSecondaryAction.setOnClickListener { showAddPaymentDialog() }
        } else {
            binding.cardBalanceStatus.setCardBackgroundColor(Color.parseColor("#FEF2F2"))
            binding.cardBalanceStatus.strokeColor = Color.parseColor("#FECACA")
            binding.tvPendingBalanceLabel.text = "SALDO PENDIENTE"
            binding.tvPendingBalanceLabel.setTextColor(Color.parseColor("#DC2626"))
            binding.tvPendingBalance.text = CurrencyManager.format(pendingBalance, this)
            binding.tvPendingBalance.setTextColor(Color.parseColor("#DC2626"))
            binding.tvBalanceBadge.text = "⚠️ POR COBRAR"
            binding.tvBalanceBadge.setTextColor(Color.parseColor("#DC2626"))
            binding.tvBalanceBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF2F2"))

            // Footer adaptativo para huésped con saldo pendiente
            binding.btnPrimaryAction.text = "COBRAR SALDO (${CurrencyManager.format(pendingBalance, this)})"
            binding.btnPrimaryAction.setIconResource(android.R.drawable.ic_menu_send)
            binding.btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            binding.btnPrimaryAction.setOnClickListener { showAddPaymentDialog() }

            binding.btnSecondaryAction.text = "Registrar Salida con Saldo Pendiente"
            binding.btnSecondaryAction.setTextColor(Color.parseColor("#DC2626"))
            binding.btnSecondaryAction.setOnClickListener { performCheckOut() }
        }

        val diff = booking.checkOutDate - booking.checkInDate
        val totalNights = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(diff).toInt().coerceAtLeast(1)
        val nightsFromPayments = payments.sumOf { it.nightsPaid }
        val paidNights = nightsFromPayments + effectiveInitialNights
        
        binding.tvPaidNights.text = "$paidNights de $totalNights ${if (paidNights == 1) "noche" else "noches"}"

        val items = mutableListOf<HotelMovementItem>()
        if (effectiveDeposit > 0.0 || effectiveInitialNights > 0) {
            val initialConcept = if (effectiveInitialNights > 0) "Pago Inicial ($effectiveInitialNights noches)" else "Anticipo Hospedaje"
            items.add(HotelMovementItem("initial", "PAYMENT", initialConcept, effectiveDeposit, booking.timestamp))
        }
        
        charges.forEach { items.add(HotelMovementItem(it.id, "CHARGE", it.concept, it.amount, it.timestamp)) }
        payments.forEach { 
            val pConcept = if (it.nightsPaid > 0) "Pago (${it.nightsPaid} noches)" else "Abono / Pago"
            items.add(HotelMovementItem(it.id, "PAYMENT", pConcept, it.amount, it.timestamp)) 
        }
        
        val sortedItems = items.sortedByDescending { it.timestamp }
        adapter.submitList(sortedItems)
        binding.rvMovements.isVisible = sortedItems.isNotEmpty()
        binding.tvEmptyMovements.isVisible = sortedItems.isEmpty()
    }

    private fun setupListeners() {
        binding.btnEditGuest.setOnClickListener { showEditGuestDialog() }
        binding.btnAddCharge.setOnClickListener { showAddChargeDialog() }
        binding.btnExtendStay.setOnClickListener { showExtendStayDialog() }
        binding.btnRequestCleaning.setOnClickListener { toggleRoomCleaningStatus() }

        // Tarjetas Bento de Acciones Rápidas
        binding.cardAddCharge.setOnClickListener { showAddChargeDialog() }
        binding.cardRequestCleaning.setOnClickListener { toggleRoomCleaningStatus() }
        binding.cardExtendStay.setOnClickListener { showExtendStayDialog() }

        binding.btnCallGuest.setOnClickListener {
            val phone = activeBooking?.guestPhone?.trim() ?: ""
            if (phone.isNotEmpty() && phone != "-") {
                try {
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                } catch (_: Exception) {
                    Toast.makeText(this, "No se pudo abrir el marcador", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "El huésped no tiene número registrado", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnWhatsAppGuest.setOnClickListener {
            val phone = activeBooking?.guestPhone?.trim() ?: ""
            if (phone.isNotEmpty() && phone != "-") {
                val cleanPhone = CurrencyManager.formatWhatsAppNumber(phone, this)
                try {
                    val url = "https://api.whatsapp.com/send?phone=$cleanPhone"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(this, "No se pudo abrir WhatsApp", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "El huésped no tiene número registrado", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnCheckOut.setOnClickListener { performCheckOut() }
        binding.btnRegisterPayment.setOnClickListener { showAddPaymentDialog() }
    }

    private fun toggleRoomCleaningStatus() {
        val booking = activeBooking ?: return
        lifecycleScope.launch {
            val room = database.hotelDao().getRoomById(booking.roomId) ?: return@launch
            
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
            val startOfToday = cal.timeInMillis
            
            val currentlyNeedsCleaning = room.lastCleaned < startOfToday

            val title = if (currentlyNeedsCleaning) "Confirmar Limpieza" else "Solicitar Aseo"
            val message = if (currentlyNeedsCleaning) 
                "¿Confirmas que la habitación #${room.number} ha sido limpiada?" 
            else 
                "¿Confirmas que deseas registrar la solicitud de aseo para la habitación #${room.number}?"

            AlertDialog.Builder(this@HotelManageRoomActivity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Confirmar") { _, _ ->
                    lifecycleScope.launch {
                        if (currentlyNeedsCleaning) {
                            val updatedRoom = room.copy(lastCleaned = System.currentTimeMillis())
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelManageRoomActivity, "Habitación marcada como LIMPIA ✨", Toast.LENGTH_SHORT).show()
                        } else {
                            val updatedRoom = room.copy(lastCleaned = 0L)
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelManageRoomActivity, "Solicitud de ASEO registrada 🧹", Toast.LENGTH_SHORT).show()
                        }
                        updateCleaningButtonUI(room.id)
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun updateCleaningButtonUI(roomId: String) {
        lifecycleScope.launch {
            val room = database.hotelDao().getRoomById(roomId) ?: return@launch
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
            val startOfToday = cal.timeInMillis
            
            val needsCleaning = room.lastCleaned < startOfToday
            
            if (needsCleaning) {
                // Botón legacy
                binding.btnRequestCleaning.text = "Pedir Aseo"
                binding.btnRequestCleaning.setIconResource(com.gomezmart.app.R.drawable.ic_cleaning_sparkle_24)
                binding.btnRequestCleaning.setTextColor(Color.parseColor("#D97706"))
                binding.btnRequestCleaning.iconTint = ColorStateList.valueOf(Color.parseColor("#D97706"))
                binding.btnRequestCleaning.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FFFBEB"))

                // Bento Card Limpieza
                binding.cardRequestCleaning.setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                binding.cardRequestCleaning.strokeColor = Color.parseColor("#FDE68A")
                binding.flCleaningIcon.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                binding.ivCleaningIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#D97706"))
                binding.tvCleaningTitle.text = "Pedir Aseo"
                binding.tvCleaningTitle.setTextColor(Color.parseColor("#D97706"))
                binding.tvCleaningSub.text = "Pendiente"
                binding.tvCleaningSub.setTextColor(Color.parseColor("#B45309"))
            } else {
                // Botón legacy
                binding.btnRequestCleaning.text = "Limpia"
                binding.btnRequestCleaning.setIconResource(com.gomezmart.app.R.drawable.ic_cleaning_sparkle_24)
                binding.btnRequestCleaning.setTextColor(Color.parseColor("#059669"))
                binding.btnRequestCleaning.iconTint = ColorStateList.valueOf(Color.parseColor("#059669"))
                binding.btnRequestCleaning.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))

                // Bento Card Limpieza
                binding.cardRequestCleaning.setCardBackgroundColor(Color.parseColor("#ECFDF5"))
                binding.cardRequestCleaning.strokeColor = Color.parseColor("#A7F3D0")
                binding.flCleaningIcon.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D1FAE5"))
                binding.ivCleaningIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                binding.tvCleaningTitle.text = "Limpia"
                binding.tvCleaningTitle.setTextColor(Color.parseColor("#059669"))
                binding.tvCleaningSub.text = "Tocar para aseo"
                binding.tvCleaningSub.setTextColor(Color.parseColor("#10B981"))
            }
        }
    }

    private fun showEditGuestDialog() {
        val booking = activeBooking ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 30, 60, 30)
        }

        val etName = EditText(this).apply {
            hint = "Nombre Completo"
            setText(booking.guestName)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val etDoc = EditText(this).apply {
            hint = "DNI / Pasaporte"
            setText(booking.guestDoc)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val etPhone = EditText(this).apply {
            hint = "Teléfono"
            setText(booking.guestPhone)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        val etOrigin = EditText(this).apply {
            hint = "Procedencia"
            setText(booking.guestOrigin)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val checkForeigner = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
            text = "Extranjero"
            isChecked = booking.guestNationality == "FOREIGNER"
        }

        layout.addView(etName); layout.addView(etDoc); layout.addView(etPhone); layout.addView(etOrigin); layout.addView(checkForeigner)

        AlertDialog.Builder(this)
            .setTitle("Editar datos")
            .setView(layout)
            .setPositiveButton("Guardar") { _, _ ->
                val newName = etName.text.toString().trim()
                val newDoc = etDoc.text.toString().trim()
                val newPhone = etPhone.text.toString().trim()
                val newOrigin = etOrigin.text.toString().trim()
                val newNat = if (checkForeigner.isChecked) "FOREIGNER" else "NATIONAL"

                if (newName.isNotEmpty()) {
                    lifecycleScope.launch {
                        val updatedBooking = booking.copy(
                            guestName = newName,
                            guestDoc = newDoc,
                            guestPhone = newPhone,
                            guestOrigin = newOrigin,
                            guestNationality = newNat
                        )
                        database.hotelDao().updateBooking(updatedBooking)
                        SyncManager(this@HotelManageRoomActivity).syncHotelBookingToCloud(updatedBooking)
                        activeBooking = updatedBooking
                        binding.tvGuestName.text = newName
                        binding.tvGuestDoc.text = "Doc: $newDoc"
                        val natLabel = if (newNat == "FOREIGNER") "Extranjero" else "Nacional"
                        binding.tvGuestDetails.text = "Cel: ${if(newPhone.isEmpty()) "-" else newPhone} | Orig: ${if(newOrigin.isEmpty()) "-" else newOrigin} | $natLabel"
                        Toast.makeText(this@HotelManageRoomActivity, "Datos actualizados", Toast.LENGTH_SHORT).show()
                    }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun showExtendStayDialog() {
        val booking = activeBooking ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 20, 60, 20)
        }
        val etDays = EditText(this).apply { 
            hint = "Cantidad de noches extra"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(etDays)

        AlertDialog.Builder(this)
            .setTitle("Extender Estancia")
            .setMessage("Se sumará el costo proporcional según la tarifa de la habitación.")
            .setView(layout)
            .setPositiveButton("Extender") { _, _ ->
                val extraDays = etDays.text.toString().toIntOrNull() ?: 0
                if (extraDays > 0) { extendStay(booking, extraDays) }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun extendStay(booking: HotelBookingEntity, extraDays: Int) {
        lifecycleScope.launch {
            val room = database.hotelDao().getRoomById(booking.roomId) ?: return@launch
            val extraChargeAmount = room.baseRate * extraDays
            val cal = java.util.Calendar.getInstance()
            cal.timeInMillis = booking.checkOutDate
            cal.add(java.util.Calendar.DAY_OF_YEAR, extraDays)
            val extraCharge = HotelChargeEntity(bookingId = booking.id, concept = "Extensión de estancia ($extraDays noches)", amount = extraChargeAmount)
            database.hotelDao().insertCharge(extraCharge)
            SyncManager(this@HotelManageRoomActivity).syncHotelChargeToCloud(extraCharge)
            
            val updatedBooking = booking.copy(checkOutDate = cal.timeInMillis, totalAmount = booking.totalAmount + extraChargeAmount)
            database.hotelDao().updateBooking(updatedBooking)
            SyncManager(this@HotelManageRoomActivity).syncHotelBookingToCloud(updatedBooking)
            
            activeBooking = updatedBooking
            Toast.makeText(this@HotelManageRoomActivity, "Estancia extendida correctamente", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddChargeDialog() {
        val booking = activeBooking ?: return
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(60, 20, 60, 20) }
        val etConcept = EditText(this).apply { hint = "Concepto (Ej: Gaseosa, Desayuno)" }
        val etAmount = EditText(this).apply { hint = "Monto (${CurrencyManager.getSymbol(this@HotelManageRoomActivity)})"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        layout.addView(etConcept); layout.addView(etAmount)
        AlertDialog.Builder(this).setTitle("Añadir Consumo").setView(layout).setPositiveButton("Añadir") { _, _ ->
            val concept = etConcept.text.toString(); val amount = etAmount.text.toString().toDoubleOrNull() ?: 0.0
            if (concept.isNotEmpty() && amount > 0) { 
                lifecycleScope.launch { 
                    val charge = HotelChargeEntity(bookingId = booking.id, concept = concept, amount = amount)
                    database.hotelDao().insertCharge(charge)
                    SyncManager(this@HotelManageRoomActivity).syncHotelChargeToCloud(charge)
                } 
            }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun showAddPaymentDialog() {
        val booking = activeBooking ?: return
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(60, 20, 60, 20) }
        val etAmount = EditText(this).apply { hint = "Monto del Pago (${CurrencyManager.getSymbol(this@HotelManageRoomActivity)})"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val etNights = EditText(this).apply { hint = "Noches que cubre (Opcional)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        layout.addView(etAmount); layout.addView(etNights)
        AlertDialog.Builder(this).setTitle("Registrar Pago").setView(layout).setPositiveButton("Pagar") { _, _ ->
            val amount = etAmount.text.toString().toDoubleOrNull() ?: 0.0; val nights = etNights.text.toString().toIntOrNull() ?: 0
            if (amount > 0) { 
                lifecycleScope.launch { 
                    val payment = HotelPaymentEntity(bookingId = booking.id, amount = amount, nightsPaid = nights)
                    database.hotelDao().insertPayment(payment)
                    SyncManager(this@HotelManageRoomActivity).syncHotelPaymentToCloud(payment)
                } 
            }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun performCheckOut() {
        val booking = activeBooking ?: return
        lifecycleScope.launch {
            val charges = database.hotelDao().getChargesForBooking(booking.id).first()
            val payments = database.hotelDao().getPaymentsForBooking(booking.id).first()
            val totalAccount = booking.totalAmount + charges.sumOf { it.amount }
            val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
            val totalPaid = payments.sumOf { it.amount } + effectiveDeposit
            val balance = totalAccount - totalPaid
            if (balance > 0.01) {
                AlertDialog.Builder(this@HotelManageRoomActivity).setTitle("Saldo Pendiente").setMessage("Aún falta pagar ${CurrencyManager.format(balance, this@HotelManageRoomActivity)}.\n\n¿Qué desea hacer?")
                    .setPositiveButton("Confirmar Salida") { _, _ -> showReceiptOptions(booking, charges, payments) }
                    .setNeutralButton("Llamar Huésped") { _, _ -> val phone = booking.guestPhone.trim(); if (phone.isNotEmpty() && phone != "-") { startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$phone"))) } else { Toast.makeText(this@HotelManageRoomActivity, "Sin número de teléfono", Toast.LENGTH_SHORT).show() } }
                    .setNegativeButton("Cancelar", null).show()
            } else { showReceiptOptions(booking, charges, payments) }
        }
    }

    private fun showReceiptOptions(booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val options = arrayOf("Emitir Boleta", "Emitir Factura", "Solo Salida (Sin comprobante)")
        AlertDialog.Builder(this).setTitle("Comprobante de Pago").setItems(options) { _, which ->
            when (which) { 0 -> startReceiptFlow("BOLETA", booking, charges, payments); 1 -> startReceiptFlow("FACTURA", booking, charges, payments); 2 -> finishCheckOut(booking) }
        }.show()
    }

    private fun startReceiptFlow(type: String, booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val loading = AlertDialog.Builder(this)
            .setView(android.widget.ProgressBar(this).apply { setPadding(50, 50, 50, 50) })
            .setMessage("Generando $type...")
            .setCancelable(false)
            .show()
        pendingReceiptRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingReceiptRunnable = null
            if (!isFinishing && !isDestroyed) {
                if (loading.isShowing) loading.dismiss()
                showReceiptPreview(type, booking, charges, payments)
            }
        }
        pendingReceiptRunnable = runnable
        handler.postDelayed(runnable, 1500)
    }

    private fun showReceiptPreview(type: String, booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val receiptText = generateReceiptText(type, booking, charges, payments)
        AlertDialog.Builder(this).setTitle("Vista Previa de $type").setMessage(receiptText).setPositiveButton("Enviar por WhatsApp") { _, _ -> sendToWhatsApp(booking.guestPhone, receiptText); finishCheckOut(booking) }.setNegativeButton("Cerrar") { _, _ -> finishCheckOut(booking) }.show()
    }

    private fun generateReceiptText(type: String, booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>): String {
        val sb = StringBuilder(); sb.append("🏨 *GOMEZMART HOTEL - $type*\n----------------------------\n*Huésped:* ${booking.guestName}\n*Doc:* ${booking.guestDoc}\n----------------------------\n*Detalle:*\n- Estancia: ${CurrencyManager.format(booking.totalAmount, this)}\n")
        charges.forEach { sb.append("- ${it.concept}: ${CurrencyManager.format(it.amount, this)}\n") }
        sb.append("----------------------------\n")
        val total = booking.totalAmount + charges.sumOf { it.amount }; sb.append("*TOTAL:* ${CurrencyManager.format(total, this)}\n")
        val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
        val totalPaid = payments.sumOf { it.amount } + effectiveDeposit; sb.append("*PAGADO:* ${CurrencyManager.format(totalPaid, this)}\n")
        val balance = total - totalPaid
        if (balance > 0.01) sb.append("*PENDIENTE:* ${CurrencyManager.format(balance, this)}\n")
        sb.append("----------------------------\n¡Gracias por su estancia!"); return sb.toString()
    }

    private fun sendToWhatsApp(phone: String, message: String) {
        val cleanPhone = phone.replace(" ", "").replace("-", "").trim()
        if (cleanPhone.isEmpty() || cleanPhone == "-") {
            try {
                val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, message)
                }
                startActivity(android.content.Intent.createChooser(shareIntent, "Enviar comprobante"))
            } catch (_: Exception) {
                Toast.makeText(this, "Sin número de teléfono registrado", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val formattedPhone = CurrencyManager.formatWhatsAppNumber(cleanPhone, this)
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            val url = "https://api.whatsapp.com/send?phone=$formattedPhone&text=" + java.net.URLEncoder.encode(message, "UTF-8")
            intent.data = android.net.Uri.parse(url)
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Error al abrir WhatsApp", Toast.LENGTH_SHORT).show()
        }
    }

    private fun finishCheckOut(booking: HotelBookingEntity) {
        lifecycleScope.launch { 
            database.hotelDao().updateRoomStatus(booking.roomId, "DIRTY")
            val updatedBooking = booking.copy(status = "CHECKED_OUT")
            database.hotelDao().updateBooking(updatedBooking)
            
            val syncManager = SyncManager(this@HotelManageRoomActivity)
            syncManager.syncHotelBookingToCloud(updatedBooking)
            database.hotelDao().getRoomById(booking.roomId)?.let { syncManager.syncHotelRoomToCloud(it) }
            
            Toast.makeText(this@HotelManageRoomActivity, "Check-out completado", Toast.LENGTH_SHORT).show()
            finish() 
        }
    }
}
