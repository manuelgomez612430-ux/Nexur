package com.gomezmart.feature_hotel

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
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
import com.gomezmart.app.util.PaymentGuard
import com.gomezmart.app.databinding.ActivityHotelManageRoomBinding
import com.gomezmart.app.databinding.DialogRegisterHotelPaymentBinding
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class HotelManageRoomActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelManageRoomBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: HotelMovementAdapter
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    
    private var roomId: String? = null
    private var activeBooking: HotelBookingEntity? = null
    private var currentPendingBalance: Double = 0.0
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
            binding.toolbarManage.title = tr(R.string.c_habitacion, roomNumber)
            binding.toolbarManage.setNavigationOnClickListener { finish() }

            setupRecyclerView()
            loadData()
            setupListeners()
            setupPhoneInteractivity()

            roomId?.let { updateCleaningButtonUI(it) }
        } catch (e: Exception) {
            android.util.Log.e("HotelManageRoom", "Error al iniciar HotelManageRoomActivity", e)
            Toast.makeText(this, tr(R.string.c_error_al_abrir_la_gestion, e.message), Toast.LENGTH_LONG).show()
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
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_marcador), Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, tr(R.string.c_no_se_especifico_la_habitacion), Toast.LENGTH_SHORT).show()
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
                    .setTitle(tr(R.string.c_habitacion_sin_huesped_activo))
                    .setMessage(tr(R.string.c_la_habitacion_figura_como_ocupada_pero, roomNumber))
                    .setPositiveButton(tr(R.string.c_liberar_habitacion)) { _, _ ->
                        lifecycleScope.launch {
                            database.hotelDao().updateRoomStatus(currentRoomId, "FREE")
                            val room = database.hotelDao().getRoomById(currentRoomId)
                            if (room != null) {
                                val updated = room.copy(status = "FREE")
                                database.hotelDao().updateRoom(updated)
                                SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updated)
                            }
                            Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_habitacion_liberada_correctamente), Toast.LENGTH_SHORT).show()
                            finish()
                        }
                    }
                    .setNeutralButton(tr(R.string.c_registrar_huesped)) { _, _ ->
                        val i = Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                        i.putExtra("ROOM_ID", currentRoomId)
                        i.putExtra("ROOM_NUMBER", roomNumber)
                        startActivity(i)
                        finish()
                    }
                    .setNegativeButton(tr(R.string.c_volver)) { _, _ ->
                        finish()
                    }
                    .setCancelable(false)
                    .show()
                return@launch
            }
            activeBooking = booking
            bindGuestInfo(booking)
            bindStayDates(booking)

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

    private fun bindGuestInfo(booking: HotelBookingEntity) {
        binding.tvAvatarInitial.text = booking.guestName.trim().firstOrNull()?.uppercase() ?: "H"
        binding.tvGuestName.text = booking.guestName
        binding.tvGuestDoc.text = if (booking.guestDoc.isNotBlank()) "Doc: ${booking.guestDoc}" else "Sin documento"

        val nationality = if (booking.guestNationality == "FOREIGNER") "Extranjero" else "Nacional"
        binding.tvGuestNationality.text = nationality

        val origin = booking.guestOrigin?.trim().orEmpty()
        binding.tvGuestOrigin.isVisible = origin.isNotEmpty()
        binding.tvGuestOrigin.text = if (origin.isNotEmpty()) "📍 $origin" else ""

        val phone = booking.guestPhone.trim()
        binding.tvGuestPhone.text = if (phone.isNotEmpty() && phone != "-") phone else "Sin celular registrado"
    }

    private fun bindStayDates(booking: HotelBookingEntity) {
        val localePe = Locale("es", "PE")
        val dateSdf = SimpleDateFormat("d MMM", localePe)
        val timeSdf = SimpleDateFormat("hh:mm a", localePe)
        val fullSdf = SimpleDateFormat("d 'de' MMMM, hh:mm a", localePe)

        val checkInDate = Date(booking.checkInDate)
        binding.tvCheckInDate.text = dateSdf.format(checkInDate).replace(".", "").replaceFirstChar { it.uppercase() }
        binding.tvCheckInTime.text = timeSdf.format(checkInDate)

        if (booking.checkOutDate > 0) {
            val checkOutDate = Date(booking.checkOutDate)
            binding.tvCheckOutDate.text = dateSdf.format(checkOutDate).replace(".", "").replaceFirstChar { it.uppercase() }
            binding.tvCheckOutTime.text = timeSdf.format(checkOutDate)
            val diff = booking.checkOutDate - booking.checkInDate
            val totalNights = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(diff).toInt().coerceAtLeast(1)
            binding.tvStayNightsBadge.text = "$totalNights ${if (totalNights == 1) "noche" else "noches"}"
        } else {
            binding.tvCheckOutDate.text = tr(R.string.c_por_definir)
            binding.tvCheckOutTime.text = ""
            binding.tvStayNightsBadge.text = tr(R.string.c_activa)
        }

        val inStr = fullSdf.format(checkInDate).replaceFirstChar { it.uppercase() }
        val outStr = if (booking.checkOutDate > 0) fullSdf.format(Date(booking.checkOutDate)).replaceFirstChar { it.uppercase() } else "Por definir"
        binding.tvStayDates.text = tr(R.string.c_entrada_entrega, inStr, outStr)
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
        currentPendingBalance = pendingBalance

        binding.tvTotalAccount.text = CurrencyManager.format(totalAccount, this)

        if (pendingBalance <= 0.01) {
            binding.cardBalanceStatus.setCardBackgroundColor(Color.parseColor("#ECFDF5"))
            binding.cardBalanceStatus.strokeColor = Color.parseColor("#A7F3D0")
            binding.tvPendingBalanceLabel.text = tr(R.string.c_estado_de_pago)
            binding.tvPendingBalanceLabel.setTextColor(Color.parseColor("#059669"))
            binding.tvPendingBalance.text = CurrencyManager.format(0.0, this)
            binding.tvPendingBalance.setTextColor(Color.parseColor("#047857"))
            binding.tvBalanceBadge.text = tr(R.string.c_total_al_dia)
            binding.tvBalanceBadge.setTextColor(Color.parseColor("#059669"))
            binding.tvBalanceBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))

            // Footer adaptativo para huésped al día
            binding.btnPrimaryAction.text = tr(R.string.c_dar_salida_y_liberar_habitacion)
            binding.btnPrimaryAction.setIconResource(com.gomezmart.app.R.drawable.ic_door_exit_24)
            binding.btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            binding.btnPrimaryAction.setOnClickListener { performCheckOut() }

            binding.btnSecondaryAction.text = tr(R.string.c_registrar_pago_o_adelanto_adicional)
            binding.btnSecondaryAction.setTextColor(Color.parseColor("#334155"))
            binding.btnSecondaryAction.setOnClickListener { showAddPaymentDialog() }
        } else {
            binding.cardBalanceStatus.setCardBackgroundColor(Color.parseColor("#FEF2F2"))
            binding.cardBalanceStatus.strokeColor = Color.parseColor("#FECACA")
            binding.tvPendingBalanceLabel.text = tr(R.string.c_saldo_pendiente_2)
            binding.tvPendingBalanceLabel.setTextColor(Color.parseColor("#DC2626"))
            binding.tvPendingBalance.text = CurrencyManager.format(pendingBalance, this)
            binding.tvPendingBalance.setTextColor(Color.parseColor("#DC2626"))
            binding.tvBalanceBadge.text = tr(R.string.c_por_cobrar)
            binding.tvBalanceBadge.setTextColor(Color.parseColor("#DC2626"))
            binding.tvBalanceBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF2F2"))

            // Footer adaptativo para huésped con saldo pendiente
            binding.btnPrimaryAction.text = tr(R.string.c_registrar_pago_2)
            binding.btnPrimaryAction.setIconResource(android.R.drawable.ic_menu_send)
            binding.btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
            binding.btnPrimaryAction.setOnClickListener { showAddPaymentDialog() }

            binding.btnSecondaryAction.text = tr(R.string.c_registrar_salida_con_saldo_pendiente)
            binding.btnSecondaryAction.setTextColor(Color.parseColor("#DC2626"))
            binding.btnSecondaryAction.setOnClickListener { performCheckOut() }
        }

        binding.tvPaidNights.text = if (totalPayments > 0.01) {
            "Pagado: ${CurrencyManager.format(totalPayments, this)}"
        } else {
            "Sin abonos aún"
        }

        val items = mutableListOf<HotelMovementItem>()
        if (effectiveDeposit > 0.0 || effectiveInitialNights > 0) {
            val initialConcept = if (effectiveInitialNights > 0) "Pago Inicial ($effectiveInitialNights noches)" else "Anticipo Hospedaje"
            items.add(HotelMovementItem("initial", "PAYMENT", initialConcept, effectiveDeposit, booking.timestamp))
        }
        
        charges.forEach {
            items.add(
                HotelMovementItem(
                    id = it.id,
                    type = "CHARGE",
                    concept = it.concept,
                    amount = it.amount,
                    timestamp = it.timestamp,
                    photoUrl = it.photoUrl,
                    photoPath = it.photoPath
                )
            )
        }
        payments.forEach { 
            val pConcept = if (it.nightsPaid > 0) "Pago (${it.nightsPaid} noches)" else "Abono / Pago"
            items.add(HotelMovementItem(it.id, "PAYMENT", pConcept, it.amount, it.timestamp)) 
        }
        
        val sortedItems = items.sortedByDescending { it.timestamp }
        adapter.submitList(sortedItems)
        binding.rvMovements.isVisible = sortedItems.isNotEmpty()
        binding.tvEmptyMovements.isVisible = sortedItems.isEmpty()
        binding.tvMovementsCount.text = when (sortedItems.size) {
            0 -> ""
            1 -> "1 registro"
            else -> "${sortedItems.size} registros"
        }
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
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_marcador), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, tr(R.string.c_el_huesped_no_tiene_numero_registrado), Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_whatsapp), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, tr(R.string.c_el_huesped_no_tiene_numero_registrado), Toast.LENGTH_SHORT).show()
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
                .setPositiveButton(tr(R.string.c_confirmar)) { _, _ ->
                    lifecycleScope.launch {
                        if (currentlyNeedsCleaning) {
                            val updatedRoom = room.copy(lastCleaned = System.currentTimeMillis())
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_habitacion_marcada_como_limpia_2), Toast.LENGTH_SHORT).show()
                        } else {
                            val updatedRoom = room.copy(lastCleaned = 0L)
                            database.hotelDao().updateRoom(updatedRoom)
                            SyncManager(this@HotelManageRoomActivity).syncHotelRoomToCloud(updatedRoom)
                            Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_solicitud_de_aseo_registrada_2), Toast.LENGTH_SHORT).show()
                        }
                        updateCleaningButtonUI(room.id)
                    }
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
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
                binding.btnRequestCleaning.text = tr(R.string.c_pedir_aseo)
                binding.btnRequestCleaning.setIconResource(com.gomezmart.app.R.drawable.ic_cleaning_sparkle_24)
                binding.btnRequestCleaning.setTextColor(Color.parseColor("#D97706"))
                binding.btnRequestCleaning.iconTint = ColorStateList.valueOf(Color.parseColor("#D97706"))
                binding.btnRequestCleaning.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FFFBEB"))

                // Bento Card Limpieza
                binding.cardRequestCleaning.setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                binding.cardRequestCleaning.strokeColor = Color.parseColor("#FDE68A")
                binding.flCleaningIcon.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                binding.ivCleaningIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#D97706"))
                binding.tvCleaningTitle.text = tr(R.string.c_pedir_aseo)
                binding.tvCleaningTitle.setTextColor(Color.parseColor("#D97706"))
                binding.tvCleaningSub.text = tr(R.string.c_pendiente_2)
                binding.tvCleaningSub.setTextColor(Color.parseColor("#B45309"))
            } else {
                // Botón legacy
                binding.btnRequestCleaning.text = tr(R.string.c_limpia)
                binding.btnRequestCleaning.setIconResource(com.gomezmart.app.R.drawable.ic_cleaning_sparkle_24)
                binding.btnRequestCleaning.setTextColor(Color.parseColor("#059669"))
                binding.btnRequestCleaning.iconTint = ColorStateList.valueOf(Color.parseColor("#059669"))
                binding.btnRequestCleaning.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))

                // Bento Card Limpieza
                binding.cardRequestCleaning.setCardBackgroundColor(Color.parseColor("#ECFDF5"))
                binding.cardRequestCleaning.strokeColor = Color.parseColor("#A7F3D0")
                binding.flCleaningIcon.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#D1FAE5"))
                binding.ivCleaningIcon.imageTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                binding.tvCleaningTitle.text = tr(R.string.c_limpia)
                binding.tvCleaningTitle.setTextColor(Color.parseColor("#059669"))
                binding.tvCleaningSub.text = tr(R.string.c_tocar_para_aseo)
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
            hint = tr(R.string.c_nombre_completo)
            setText(booking.guestName)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val etDoc = EditText(this).apply {
            hint = tr(R.string.c_dni_pasaporte)
            setText(booking.guestDoc)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val etPhone = EditText(this).apply {
            hint = tr(R.string.c_telefono)
            setText(booking.guestPhone)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        val etOrigin = EditText(this).apply {
            hint = tr(R.string.c_procedencia)
            setText(booking.guestOrigin)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val checkForeigner = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
            text = tr(R.string.c_extranjero)
            isChecked = booking.guestNationality == "FOREIGNER"
        }

        layout.addView(etName); layout.addView(etDoc); layout.addView(etPhone); layout.addView(etOrigin); layout.addView(checkForeigner)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_editar_datos))
            .setView(layout)
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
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
                        bindGuestInfo(updatedBooking)
                        val natLabel = if (newNat == "FOREIGNER") "Extranjero" else "Nacional"
                        binding.tvGuestDetails.text = tr(R.string.c_cel_orig, if(newPhone.isEmpty()) "-" else newPhone, if(newOrigin.isEmpty()) "-" else newOrigin, natLabel)
                        Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_datos_actualizados), Toast.LENGTH_SHORT).show()
                    }
                }
            }.setNegativeButton(tr(R.string.c_cancelar), null).show()
    }

    private fun showExtendStayDialog() {
        val booking = activeBooking ?: return
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 20, 60, 20)
        }
        val etDays = EditText(this).apply { 
            hint = tr(R.string.c_cantidad_de_noches_extra)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(etDays)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_extender_estancia))
            .setMessage(tr(R.string.c_se_sumara_el_costo_proporcional_segun))
            .setView(layout)
            .setPositiveButton(tr(R.string.c_extender)) { _, _ ->
                val extraDays = etDays.text.toString().toIntOrNull() ?: 0
                if (extraDays > 0) { extendStay(booking, extraDays) }
            }.setNegativeButton(tr(R.string.c_cancelar), null).show()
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
            
            // La extensión ya queda como cargo; la cuenta es estancia + cargos, así que totalAmount no
            // se toca (antes se sumaba también aquí y la extensión se cobraba dos veces).
            val updatedBooking = booking.copy(checkOutDate = cal.timeInMillis)
            database.hotelDao().updateBooking(updatedBooking)
            SyncManager(this@HotelManageRoomActivity).syncHotelBookingToCloud(updatedBooking)
            
            activeBooking = updatedBooking
            bindStayDates(updatedBooking)
            Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_estancia_extendida_correctamente), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddChargeDialog() {
        val booking = activeBooking ?: return
        lifecycleScope.launch {
            val room = database.hotelDao().getRoomById(booking.roomId)
            com.gomezmart.app.dialog.HotelExtraSaleSheet.showChargeSheet(
                context = this@HotelManageRoomActivity,
                lifecycleScope = lifecycleScope,
                fixedBooking = booking,
                fixedRoom = room,
                allowManualCharge = true,
                onOpenCatalog = {
                    startActivity(Intent(this@HotelManageRoomActivity, HotelExtraProductsActivity::class.java))
                },
                onOpenAddProductWithCode = { code ->
                    startActivity(
                        Intent(this@HotelManageRoomActivity, HotelExtraProductsActivity::class.java)
                            .putExtra(HotelExtraProductsActivity.EXTRA_PREFILL_BARCODE, code)
                    )
                }
            )
        }
    }

    private fun showAddPaymentDialog() {
        val booking = activeBooking ?: return
        if (PaymentGuard.isSettled(currentPendingBalance)) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_cuenta_al_dia))
                .setMessage(tr(R.string.c_este_huesped_no_tiene_saldo_pendiente))
                .setPositiveButton(tr(R.string.c_entendido), null)
                .show()
            return
        }
        val dialog = BottomSheetDialog(this)
        val sheetBinding = DialogRegisterHotelPaymentBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        )

        val density = resources.displayMetrics.density
        val symbol = CurrencyManager.getSymbol(this)
        sheetBinding.tvCurrencySymbol.text = symbol

        fun makePillBackground(fillColor: Int, strokeColor: Int, radiusDp: Float = 12f): GradientDrawable {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusDp * density
                setColor(fillColor)
                setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
            }
        }

        val quickPillBg = makePillBackground(
            ContextCompat.getColor(this, R.color.slate_50),
            ContextCompat.getColor(this, R.color.slate_200),
            12f
        )
        sheetBinding.btnQuickAmount20.apply {
            text = "+ $symbol 20"
            background = quickPillBg.constantState?.newDrawable()?.mutate()
        }
        sheetBinding.btnQuickAmount50.apply {
            text = "+ $symbol 50"
            background = quickPillBg.constantState?.newDrawable()?.mutate()
        }
        sheetBinding.btnQuickAmount100.apply {
            text = "+ $symbol 100"
            background = quickPillBg.constantState?.newDrawable()?.mutate()
        }

        sheetBinding.btnPayFullBalance.background = makePillBackground(
            ContextCompat.getColor(this, R.color.emerald_50),
            ContextCompat.getColor(this, R.color.emerald_200),
            999f
        )

        sheetBinding.btnClearAmount.background = makePillBackground(
            ContextCompat.getColor(this, R.color.slate_200),
            Color.TRANSPARENT,
            999f
        )

        if (currentPendingBalance > 0.01) {
            sheetBinding.cardPendingBalanceBar.isVisible = true
            sheetBinding.tvPendingBalanceHint.text = CurrencyManager.format(currentPendingBalance, this)
            sheetBinding.btnPayFullBalance.setOnClickListener {
                val formatted = CurrencyManager.formatNumber(currentPendingBalance)
                sheetBinding.etPaymentAmount.setText(formatted)
                sheetBinding.etPaymentAmount.setSelection(formatted.length)
            }
        } else {
            sheetBinding.cardPendingBalanceBar.isVisible = false
        }

        fun parseAmount(): Double {
            return sheetBinding.etPaymentAmount.text.toString()
                .replace(",", ".")
                .trim()
                .toDoubleOrNull() ?: 0.0
        }

        fun addQuickAmount(delta: Double) {
            val next = parseAmount() + delta
            val formatted = CurrencyManager.formatNumber(next)
            sheetBinding.etPaymentAmount.setText(formatted)
            sheetBinding.etPaymentAmount.setSelection(formatted.length)
        }

        sheetBinding.btnQuickAmount20.setOnClickListener { addQuickAmount(20.0) }
        sheetBinding.btnQuickAmount50.setOnClickListener { addQuickAmount(50.0) }
        sheetBinding.btnQuickAmount100.setOnClickListener { addQuickAmount(100.0) }

        sheetBinding.btnClearAmount.setOnClickListener {
            sheetBinding.etPaymentAmount.text?.clear()
            sheetBinding.etPaymentAmount.requestFocus()
        }

        sheetBinding.etPaymentAmount.doAfterTextChanged { editable ->
            val raw = editable?.toString().orEmpty()
            sheetBinding.btnClearAmount.isVisible = raw.isNotEmpty()
            sheetBinding.tvPaymentError.isVisible = false
            sheetBinding.cardAmountInput.strokeColor = ContextCompat.getColor(this, R.color.emerald_500)

            val amount = parseAmount()
            sheetBinding.btnConfirmPayment.text = if (amount > 0.0) {
                "Registrar pago · ${CurrencyManager.format(amount, this)}"
            } else {
                "Registrar pago"
            }
        }

        fun submitPayment() {
            val amount = parseAmount()
            if (amount <= 0.0) {
                sheetBinding.tvPaymentError.text = tr(R.string.c_ingresa_un_monto_mayor_a_0)
                sheetBinding.tvPaymentError.isVisible = true
                sheetBinding.cardAmountInput.strokeColor = ContextCompat.getColor(this, R.color.red_500)
                sheetBinding.etPaymentAmount.requestFocus()
                return
            }
            sheetBinding.btnConfirmPayment.isEnabled = false
            lifecycleScope.launch {
                // Se recalcula el saldo con los datos guardados para no aceptar un pago mayor a la deuda.
                val freshCharges = database.hotelDao().getChargesForBooking(booking.id).first()
                val freshPayments = database.hotelDao().getPaymentsForBooking(booking.id).first()
                val pending = PaymentGuard.hotelPendingBalance(booking, freshCharges, freshPayments)
                if (PaymentGuard.exceedsPending(amount, pending)) {
                    if (!isFinishing && !isDestroyed && dialog.isShowing) {
                        sheetBinding.tvPaymentError.text = PaymentGuard.overpaymentMessage(this@HotelManageRoomActivity, pending)
                        sheetBinding.tvPaymentError.isVisible = true
                        sheetBinding.cardAmountInput.strokeColor = ContextCompat.getColor(this@HotelManageRoomActivity, R.color.red_500)
                        sheetBinding.btnConfirmPayment.isEnabled = true
                        sheetBinding.etPaymentAmount.requestFocus()
                    }
                    return@launch
                }
                val payment = HotelPaymentEntity(bookingId = booking.id, amount = amount, nightsPaid = 0)
                database.hotelDao().insertPayment(payment)
                SyncManager(this@HotelManageRoomActivity).syncHotelPaymentToCloud(payment)
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@HotelManageRoomActivity,
                        tr(R.string.c_pago_de_registrado, CurrencyManager.format(amount, this@HotelManageRoomActivity)),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                dialog.dismiss()
            }
        }

        sheetBinding.btnConfirmPayment.setOnClickListener { submitPayment() }
        sheetBinding.btnCancelPayment.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnClosePaymentSheet.setOnClickListener { dialog.dismiss() }
        sheetBinding.etPaymentAmount.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitPayment()
                true
            } else {
                false
            }
        }

        dialog.setOnShowListener {
            dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            dialog.behavior.skipCollapsed = true

            sheetBinding.etPaymentAmount.requestFocus()
            sheetBinding.etPaymentAmount.post {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(sheetBinding.etPaymentAmount, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        dialog.show()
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
                AlertDialog.Builder(this@HotelManageRoomActivity).setTitle(tr(R.string.c_saldo_pendiente_3)).setMessage(tr(R.string.c_aun_falta_pagar_que_desea_hacer, CurrencyManager.format(balance, this@HotelManageRoomActivity)))
                    .setPositiveButton(tr(R.string.c_confirmar_salida_2)) { _, _ -> showReceiptOptions(booking, charges, payments) }
                    .setNeutralButton(tr(R.string.c_llamar_huesped)) { _, _ -> val phone = booking.guestPhone.trim(); if (phone.isNotEmpty() && phone != "-") { startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$phone"))) } else { Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_sin_numero_de_telefono), Toast.LENGTH_SHORT).show() } }
                    .setNegativeButton(tr(R.string.c_cancelar), null).show()
            } else { showReceiptOptions(booking, charges, payments) }
        }
    }

    private fun showReceiptOptions(booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val options = arrayOf(
            "🧾 Emitir Nota de Venta",
            "🔒 Boleta Electrónica · Próximamente",
            "🔒 Factura Electrónica · Próximamente",
            "Solo Salida (Sin comprobante)"
        )
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_comprobante_de_pago))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startReceiptFlow("NOTA DE VENTA", booking, charges, payments)
                    1, 2 -> {
                        Toast.makeText(
                            this,
                            tr(R.string.c_boleta_y_factura_electronica_estaran_dis_3),
                            Toast.LENGTH_SHORT
                        ).show()
                        showReceiptOptions(booking, charges, payments)
                    }
                    3 -> finishCheckOut(booking)
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun startReceiptFlow(type: String, booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        // Boleta y Factura electrónica bloqueadas hasta completar integración SUNAT; solo Nota de Venta activa.
        val safeType = "NOTA DE VENTA"
        val loading = AlertDialog.Builder(this)
            .setView(android.widget.ProgressBar(this).apply { setPadding(50, 50, 50, 50) })
            .setMessage(tr(R.string.c_generando_2, safeType))
            .setCancelable(false)
            .show()
        pendingReceiptRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingReceiptRunnable = null
            if (!isFinishing && !isDestroyed) {
                if (loading.isShowing) loading.dismiss()
                showReceiptPreview(safeType, booking, charges, payments)
            }
        }
        pendingReceiptRunnable = runnable
        handler.postDelayed(runnable, 1500)
    }

    private fun showReceiptPreview(type: String, booking: HotelBookingEntity, charges: List<HotelChargeEntity>, payments: List<HotelPaymentEntity>) {
        val receiptText = generateReceiptText(type, booking, charges, payments)
        AlertDialog.Builder(this).setTitle(tr(R.string.c_vista_previa_de, type)).setMessage(receiptText).setPositiveButton(tr(R.string.c_enviar_por_whatsapp)) { _, _ -> sendToWhatsApp(booking.guestPhone, receiptText); finishCheckOut(booking) }.setNegativeButton(tr(R.string.c_cerrar)) { _, _ -> finishCheckOut(booking) }.show()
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
                startActivity(android.content.Intent.createChooser(shareIntent, tr(R.string.c_enviar_comprobante_2)))
            } catch (_: Exception) {
                Toast.makeText(this, tr(R.string.c_sin_numero_de_telefono_registrado), Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, tr(R.string.c_error_al_abrir_whatsapp), Toast.LENGTH_SHORT).show()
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
            
            Toast.makeText(this@HotelManageRoomActivity, tr(R.string.c_check_out_completado), Toast.LENGTH_SHORT).show()
            finish() 
        }
    }
}
