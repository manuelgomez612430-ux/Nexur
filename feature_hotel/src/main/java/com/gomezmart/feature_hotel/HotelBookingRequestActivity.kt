package com.gomezmart.feature_hotel

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.ChatActivity
import com.gomezmart.app.R
import com.gomezmart.app.data.HotelBookingRequest
import com.gomezmart.app.databinding.ActivityHotelBookingRequestBinding
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.gomezmart.app.util.tr

class HotelBookingRequestActivity : BaseActivity() {

    private lateinit var binding: ActivityHotelBookingRequestBinding
    private val db = FirebaseFirestore.getInstance()
    private var selectedDate: Long = System.currentTimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (requireLoginForGuest(tr(R.string.c_realizar_reservas))) {
            finish()
            return
        }
        if (com.gomezmart.app.util.OwnBusinessGuard.isOwnBusiness(intent.getStringExtra("STORE_ID"))) {
            com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "reservar en tu propio hospedaje")
            finish()
            return
        }
        binding =ActivityHotelBookingRequestBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.appBarBookingRequest, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.scrollBookingRequest, applyTop = false, applyBottom = true)

        val roomId = intent.getStringExtra("ROOM_ID") ?: ""
        val roomName = intent.getStringExtra("ROOM_NAME") ?: "Habitación"
        val roomPrice = intent.getDoubleExtra("ROOM_PRICE", 0.0)
        val storeId = intent.getStringExtra("STORE_ID") ?: ""

        roomTypeId = intent.getStringExtra("ROOM_TYPE_ID").orEmpty()
        roomTypeName = intent.getStringExtra("ROOM_TYPE_NAME").orEmpty()
        storeName = intent.getStringExtra("STORE_NAME")?.takeIf { it.isNotBlank() } ?: "Hospedaje"

        setupUI(roomName, roomPrice)
        if (roomId.isBlank() && roomTypeName.isNotBlank()) {
            // Reserva por tipo: el hospedaje elige la habitación libre al aceptar
            binding.tvBookingRoomName.text = tr(R.string.c_habitacion_el_hospedaje_te_asigna_una, roomTypeName)
        }
        setupListeners(roomId, roomName, storeId)
    }

    private var roomTypeId: String = ""
    private var roomTypeName: String = ""
    private var storeName: String = "Hospedaje"

    private fun setupUI(name: String, price: Double) {
        binding.toolbarBookingRequest.setNavigationOnClickListener { finish() }
        binding.tvBookingRoomName.text = name
        binding.tvBookingRoomPrice.text = tr(R.string.c_la_noche, com.gomezmart.app.util.CurrencyManager.format(price, this))
        
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        binding.etBookingDate.setText(sdf.format(Date(selectedDate)))
    }

    private fun setupListeners(roomId: String, roomName: String, storeId: String) {
        binding.etBookingDate.setOnClickListener {
            val cal = Calendar.getInstance()
            DatePickerDialog(this, { _, y, m, d ->
                val selCal = Calendar.getInstance()
                selCal.set(y, m, d)
                selectedDate = selCal.timeInMillis
                val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
                binding.etBookingDate.setText(sdf.format(Date(selectedDate)))
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply {
                datePicker.minDate = System.currentTimeMillis() - 1000L
            }.show()
        }

        binding.btnSubmitBooking.setOnClickListener {
            submitRequest(roomId, roomName, storeId)
        }

        binding.btnChatHotelOwner.setOnClickListener {
            openChatWithStoreOwner(storeId, storeName)
        }
    }

    private fun openChatWithStoreOwner(sId: String, sName: String) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, tr(R.string.c_inicia_sesion_para_chatear_con_el), Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = user.uid
        if (sId.isEmpty() || sId == myUid) {
            Toast.makeText(this, tr(R.string.c_este_es_tu_propio_hospedaje), Toast.LENGTH_SHORT).show()
            return
        }

        val chatId = if (myUid < sId) "${myUid}_${sId}" else "${sId}_${myUid}"
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_ID", sId)
            putExtra("OTHER_USER_NAME", sName)
            putExtra("OTHER_USER_TITLE", "Dueño de $sName")
            putExtra("IS_DIRECT", true)
        }
        startActivityWithFade(intent)
    }

    private fun submitRequest(rId: String, rName: String, sId: String) {
        val name = binding.etBookingName.text.toString().trim()
        val doc = binding.etBookingDoc.text.toString().trim()
        val phone = binding.etBookingPhone.text.toString().trim()
        val origin = binding.etBookingOrigin.text.toString().trim()
        val stay = binding.etBookingStay.text.toString().toIntOrNull() ?: 0
        val nationality = if (binding.toggleBookingNationality.checkedButtonId == R.id.btnBookingForeigner) "FOREIGNER" else "NATIONAL"

        if (name.isEmpty() || doc.isEmpty() || phone.isEmpty() || origin.isEmpty() || stay <= 0) {
            Toast.makeText(this, tr(R.string.c_por_favor_completa_todos_los_campos_2), Toast.LENGTH_LONG).show()
            return
        }

        val buyerId = FirebaseAuth.getInstance().currentUser?.uid ?: "anonymous"
        val requestId = UUID.randomUUID().toString()

        val request = HotelBookingRequest(
            id = requestId,
            roomId = rId,
            roomName = if (rId.isBlank() && roomTypeName.isNotBlank()) tr(R.string.c_tipo_por_asignar, roomTypeName) else rName,
            roomTypeId = roomTypeId,
            roomTypeName = roomTypeName,
            guestName = name,
            guestDoc = doc,
            guestPhone = phone,
            guestOrigin = origin,
            guestNationality = nationality,
            stayNights = stay,
            bookingDate = selectedDate,
            status = "PENDING",
            buyerId = buyerId,
            timestamp = FieldValue.serverTimestamp()
        )

        binding.btnSubmitBooking.isEnabled = false
        binding.btnSubmitBooking.text = tr(R.string.c_enviando)

        db.collection("users").document(sId)
            .collection("booking_requests").document(requestId)
            .set(request)
            .addOnSuccessListener {
                Toast.makeText(this, tr(R.string.c_solicitud_enviada_con_exito), Toast.LENGTH_LONG).show()
                finish()
            }
            .addOnFailureListener {
                binding.btnSubmitBooking.isEnabled = true
                binding.btnSubmitBooking.text = tr(R.string.c_enviar_solicitud_de_reserva)
                Toast.makeText(this, tr(R.string.c_error_al_enviar_solicitud, it.message), Toast.LENGTH_SHORT).show()
            }
    }
}
