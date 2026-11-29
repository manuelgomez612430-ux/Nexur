package com.gomezmart.feature_hotel

import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelClientEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.databinding.ActivityHotelCheckinBinding
import com.gomezmart.app.network.RetrofitClient
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.HotelClientRegistryHelper
import com.gomezmart.feature_hotel.util.DniBarcodeParser
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.NexiCheckInFormFiller
import java.util.UUID

class HotelCheckInActivity : BaseActivity(), NexiCheckInFormFiller {

    private lateinit var binding: ActivityHotelCheckinBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private var bookingId: String? = null
    private var roomId: String? = null
    private var roomNumber: String? = null
    private var baseRate: Double = 0.0
    private var searchJob: Job? = null
    private var nameSearchJob: Job? = null
    private var lastSearchedDoc: String = ""
    private var isApplyingAutofill: Boolean = false
    private var isClientMatchDialogShowing: Boolean = false
    private var selectedRegisteredClientId: String? = null
    private var selectedRegisteredClientNameNorm: String = ""
    private val dismissedDocPrompts = mutableSetOf<String>()
    private val dismissedNamePrompts = mutableSetOf<String>()

    // Modos de Pago
    private enum class PaymentMode { FULL, PARTIAL, PENDING }
    private var currentPayMode = PaymentMode.FULL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityHotelCheckinBinding.inflate(layoutInflater)
            setContentView(binding.root)

            applyWindowInsets(binding.appBarCheckIn, applyTop = true, applyBottom = false)
            applyWindowInsets(binding.scrollCheckIn, applyTop = false, applyBottom = true)

            bookingId = intent.getStringExtra("BOOKING_ID")
            roomId = intent.getStringExtra("ROOM_ID")
            roomNumber = intent.getStringExtra("ROOM_NUMBER")
            baseRate = intent.getDoubleExtra("BASE_RATE", 0.0)

            isApplyingAutofill = true
            try {
                val preName = intent.getStringExtra("GUEST_NAME")
                val preDoc = intent.getStringExtra("GUEST_DOC")
                val prePhone = intent.getStringExtra("GUEST_PHONE")
                val preOrigin = intent.getStringExtra("GUEST_ORIGIN")
                val preNationality = intent.getStringExtra("GUEST_NATIONALITY")
                val preClientId = intent.getStringExtra("CLIENT_ID")
                val preClientTag = intent.getStringExtra("CLIENT_TAG") ?: "NORMAL"
                val preClientNotes = intent.getStringExtra("CLIENT_NOTES") ?: ""

                if (!preName.isNullOrBlank()) {
                    binding.etGuestName.setText(preName)
                    selectedRegisteredClientNameNorm = HotelClientRegistryHelper.normalizeText(preName)
                }
                if (!preDoc.isNullOrBlank()) {
                    binding.etGuestDoc.setText(preDoc)
                    lastSearchedDoc = HotelClientRegistryHelper.normalizeDoc(preDoc)
                }
                if (!prePhone.isNullOrBlank()) binding.etGuestPhone.setText(prePhone)
                if (!preOrigin.isNullOrBlank()) binding.etGuestOrigin.setText(preOrigin)
                if (!prePhone.isNullOrBlank() || !preOrigin.isNullOrBlank()) {
                    binding.layoutOptionalFields.visibility = View.VISIBLE
                    binding.btnToggleOptionalData.text = "− Ocultar datos opcionales"
                }
                if (preNationality.equals("FOREIGNER", ignoreCase = true)) {
                    binding.toggleNationality.check(R.id.btnForeigner)
                }
                if (!preClientId.isNullOrBlank()) {
                    selectedRegisteredClientId = preClientId
                }
                updateClientTagBanner(preClientTag, preClientNotes)
            } finally {
                isApplyingAutofill = false
            }

            binding.tvRoomInfo.text = "Habitación: ${roomNumber ?: "-"}"
            binding.tvRoomRateBadge.text = "${CurrencyManager.format(baseRate, this)} / noche"
            binding.toolbarCheckIn.setNavigationOnClickListener { finish() }

            setupDocumentSearchAndScanner()
            setupNameClientDetection()
            setupOptionalDataToggle()
            setupSignaturePad()
            setupStayAndPayments()

            binding.btnConfirmCheckIn.setOnClickListener {
                performCheckIn()
            }
        } catch (e: Exception) {
            android.util.Log.e("HotelCheckIn", "Error al iniciar HotelCheckInActivity", e)
            Toast.makeText(this, "Error al abrir Check-in: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun playLoudBeep() {
        try {
            // Se usa STREAM_ALARM a volumen 100 para emitir un pitido de confirmación ("PIB") fuerte e instantáneo
            val toneGen = android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, 100)
            toneGen.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 220)
        } catch (_: Exception) {
            try {
                val toneGen = android.media.ToneGenerator(android.media.AudioManager.STREAM_RING, 100)
                toneGen.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 220)
            } catch (_: Exception) {}
        }
    }

    private fun vibrateFeedback() {
        try {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                vibrator?.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(120)
            }
        } catch (_: Exception) {}
    }

    private fun setupDocumentSearchAndScanner() {
        // Escáner de DNI por Cámara con Google Code Scanner
        binding.btnScanDni.setOnClickListener {
            try {
                val options = GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                    .enableAutoZoom()
                    .build()
                val scanner = GmsBarcodeScanning.getClient(this, options)
                scanner.startScan()
                    .addOnSuccessListener { barcode ->
                        val raw = barcode.rawValue ?: ""
                        if (raw.isNotEmpty()) {
                            playLoudBeep()
                            vibrateFeedback()
                            val parsed = DniBarcodeParser.parse(raw)
                            parsed.dni?.let { binding.etGuestDoc.setText(it) }
                            parsed.fullName?.let { binding.etGuestName.setText(it) }
                            Toast.makeText(this, "✓ DNI escaneado correctamente", Toast.LENGTH_SHORT).show()
                            binding.layoutDocStatus.visibility = View.VISIBLE
                            binding.progressDocSearch.visibility = View.GONE
                            binding.tvDocStatus.text = "✓ Datos leídos desde documento"
                        }
                    }
                    .addOnFailureListener {
                        Toast.makeText(this, "Escaneo cancelado", Toast.LENGTH_SHORT).show()
                    }
            } catch (e: Exception) {
                Log.e("HotelCheckIn", "Error scanner: ${e.message}")
                Toast.makeText(this, "Escáner no disponible", Toast.LENGTH_SHORT).show()
            }
        }

        // Búsqueda manual / lupa
        binding.layoutGuestDoc.setEndIconOnClickListener {
            val doc = binding.etGuestDoc.text.toString().trim()
            if (doc.isNotEmpty()) {
                searchGuestDocument(doc, force = true)
            } else {
                Toast.makeText(this, "Ingresa un número de DNI o RUC", Toast.LENGTH_SHORT).show()
            }
        }

        // Búsqueda reactiva al ingresar 8 u 11 dígitos (o >= 6 para extranjeros)
        binding.etGuestDoc.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isApplyingAutofill) return
                val doc = s?.toString()?.trim() ?: ""
                val isForeigner = binding.toggleNationality.checkedButtonId == R.id.btnForeigner
                val shouldSearch = if (isForeigner) doc.length >= 6 else (doc.length == 8 || doc.length == 11)
                if (shouldSearch) {
                    if (doc != lastSearchedDoc) {
                        searchJob?.cancel()
                        searchJob = lifecycleScope.launch {
                            delay(400)
                            searchGuestDocument(doc)
                        }
                    }
                } else if (doc.isEmpty()) {
                    binding.layoutDocStatus.visibility = View.GONE
                    lastSearchedDoc = ""
                }
            }
        })

        binding.toggleNationality.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.btnForeigner) {
                    binding.layoutGuestDoc.hint = "Pasaporte / Carnet Extranjería"
                    binding.etGuestDoc.inputType = android.text.InputType.TYPE_CLASS_TEXT
                } else {
                    binding.layoutGuestDoc.hint = "DNI o RUC del Huésped"
                    binding.etGuestDoc.inputType = android.text.InputType.TYPE_CLASS_NUMBER
                }
            }
        }
    }

    /**
     * Detecta clientes ya registrados cuando el usuario termina de escribir el nombre
     * (pausa al escribir o al cambiar de campo), preguntando siempre antes de autocompletar
     * y permitiendo elegir entre homónimos o cancelar.
     */
    private fun setupNameClientDetection() {
        binding.etGuestName.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isApplyingAutofill) return
                val raw = s?.toString()?.trim() ?: ""
                val norm = HotelClientRegistryHelper.normalizeText(raw)
                if (norm != selectedRegisteredClientNameNorm) {
                    selectedRegisteredClientId = null
                    updateClientTagBanner("NORMAL", "")
                }
                nameSearchJob?.cancel()
                if (norm.length >= 4 && norm !in dismissedNamePrompts) {
                    nameSearchJob = lifecycleScope.launch {
                        delay(750)
                        checkRegisteredClientsByName(raw)
                    }
                }
            }
        })

        binding.etGuestName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !isApplyingAutofill) {
                val raw = binding.etGuestName.text?.toString()?.trim() ?: ""
                val norm = HotelClientRegistryHelper.normalizeText(raw)
                if (norm.length >= 3 && norm !in dismissedNamePrompts && norm != selectedRegisteredClientNameNorm) {
                    nameSearchJob?.cancel()
                    nameSearchJob = lifecycleScope.launch {
                        checkRegisteredClientsByName(raw)
                    }
                }
            }
        }
    }

    private suspend fun checkRegisteredClientsByName(rawName: String) {
        if (isFinishing || isDestroyed || isClientMatchDialogShowing || isApplyingAutofill) return
        val normQuery = HotelClientRegistryHelper.normalizeText(rawName)
        if (normQuery.length < 3 || normQuery in dismissedNamePrompts) return

        // Si ya tenemos el mismo cliente confirmado o el DNI ya coincide exactamente, no preguntar de nuevo
        val currentDocNorm = HotelClientRegistryHelper.normalizeDoc(binding.etGuestDoc.text?.toString())
        val matches = HotelClientRegistryHelper.findClientsByName(this, rawName)
        if (matches.isEmpty()) return

        if (currentDocNorm.isNotEmpty() && matches.any { HotelClientRegistryHelper.normalizeDoc(it.doc) == currentDocNorm }) {
            return
        }

        if (matches.size == 1) {
            showSingleClientMatchDialog(
                client = matches.first(),
                onDismissed = { dismissedNamePrompts.add(normQuery) }
            )
        } else {
            showMultipleClientMatchesDialog(
                matches = matches,
                onDismissed = { dismissedNamePrompts.add(normQuery) }
            )
        }
    }

    private fun showSingleClientMatchDialog(
        client: HotelClientEntity,
        onDismissed: () -> Unit
    ) {
        if (isFinishing || isDestroyed || isClientMatchDialogShowing) return
        isClientMatchDialogShowing = true

        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val tagUpper = client.clientTag.uppercase(Locale.ROOT)
        val details = buildString {
            if (tagUpper == "ALERT") append("⚠️ ATENCIÓN: CLIENTE MARCADO CON ALERTA\n\n")
            if (tagUpper == "VIP") append("⭐ CLIENTE VIP DEL HOTEL\n\n")
            append("Nombre: ${client.name}\n")
            if (client.doc.isNotBlank()) append("Documento: ${client.doc}\n")
            append("Nacionalidad: ${if (client.nationality == "FOREIGNER") "Extranjero" else "Nacional"}\n")
            if (client.phone.isNotBlank()) append("Teléfono: ${client.phone}\n")
            if (client.origin.isNotBlank()) append("Procedencia: ${client.origin}\n")
            if (client.notes.isNotBlank()) append("Nota: ${client.notes}\n")
            if (client.totalVisits > 0) {
                val lastStr = if (client.lastVisitTimestamp > 0L) " (últ. ${sdf.format(Date(client.lastVisitTimestamp))})" else ""
                append("Visitas previas: ${client.totalVisits}$lastStr")
            }
        }.trim()

        val dialogTitle = when (tagUpper) {
            "ALERT" -> "⚠️ Cliente con Alerta detectado"
            "VIP" -> "⭐ Cliente VIP detectado"
            else -> "Cliente registrado detectado"
        }

        AlertDialog.Builder(this)
            .setTitle(dialogTitle)
            .setMessage("Se encontró este cliente en tu Registro de Clientes:\n\n$details\n\n¿Deseas autocompletar sus datos?")
            .setPositiveButton("Autocompletar datos") { _, _ ->
                isClientMatchDialogShowing = false
                applyMatchedClient(client)
            }
            .setNegativeButton("No es el mismo (Cancelar)") { _, _ ->
                isClientMatchDialogShowing = false
                onDismissed()
            }
            .setOnCancelListener {
                isClientMatchDialogShowing = false
                onDismissed()
            }
            .show()
    }

    private fun showMultipleClientMatchesDialog(
        matches: List<HotelClientEntity>,
        onDismissed: () -> Unit
    ) {
        if (isFinishing || isDestroyed || isClientMatchDialogShowing) return
        isClientMatchDialogShowing = true

        val labels = matches.map { c ->
            val parts = mutableListOf<String>()
            if (c.doc.isNotBlank()) parts.add("Doc: ${c.doc}")
            if (c.origin.isNotBlank()) parts.add(c.origin)
            if (c.phone.isNotBlank()) parts.add(c.phone)
            if (c.totalVisits > 0) parts.add("${c.totalVisits} visita(s)")
            val meta = if (parts.isNotEmpty()) parts.joinToString(" · ") else "Sin datos adicionales"
            val tagPrefix = when (c.clientTag.uppercase(Locale.ROOT)) {
                "ALERT" -> "⚠️ "
                "VIP" -> "⭐ "
                else -> ""
            }
            "$tagPrefix${c.name}\n$meta"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Clientes similares detectados (${matches.size})")
            .setItems(labels) { _, which ->
                isClientMatchDialogShowing = false
                applyMatchedClient(matches[which])
            }
            .setNegativeButton("Es un cliente nuevo (Cancelar)") { _, _ ->
                isClientMatchDialogShowing = false
                onDismissed()
            }
            .setOnCancelListener {
                isClientMatchDialogShowing = false
                onDismissed()
            }
            .show()
    }

    private fun updateClientTagBanner(tag: String, notes: String) {
        when (tag.uppercase(Locale.ROOT)) {
            "ALERT" -> {
                binding.cardClientTagBanner.visibility = View.VISIBLE
                binding.cardClientTagBanner.setCardBackgroundColor(Color.parseColor("#FEF2F2"))
                binding.cardClientTagBanner.strokeColor = Color.parseColor("#FECACA")
                binding.tvClientTagBannerTitle.setTextColor(Color.parseColor("#B91C1C"))
                binding.tvClientTagBannerBody.setTextColor(Color.parseColor("#7F1D1D"))
                binding.tvClientTagBannerTitle.text = "⚠️ CLIENTE CON ALERTA"
                binding.tvClientTagBannerBody.text = notes.ifBlank {
                    "Este cliente fue marcado con alerta en tu Registro de Clientes. Verifica sus antecedentes antes de hospedar."
                }
            }
            "VIP" -> {
                binding.cardClientTagBanner.visibility = View.VISIBLE
                binding.cardClientTagBanner.setCardBackgroundColor(Color.parseColor("#FFFBEB"))
                binding.cardClientTagBanner.strokeColor = Color.parseColor("#FDE68A")
                binding.tvClientTagBannerTitle.setTextColor(Color.parseColor("#B45309"))
                binding.tvClientTagBannerBody.setTextColor(Color.parseColor("#92400E"))
                binding.tvClientTagBannerTitle.text = "⭐ CLIENTE VIP"
                binding.tvClientTagBannerBody.text = notes.ifBlank {
                    "Cliente destacado del hotel. Brindar atención preferencial."
                }
            }
            else -> {
                binding.cardClientTagBanner.visibility = View.GONE
            }
        }
    }

    private fun applyMatchedClient(client: HotelClientEntity) {
        isApplyingAutofill = true
        try {
            selectedRegisteredClientId = client.id.takeIf { it.isNotBlank() }
            selectedRegisteredClientNameNorm = HotelClientRegistryHelper.normalizeText(client.name)

            if (client.nationality == "FOREIGNER") {
                binding.toggleNationality.check(R.id.btnForeigner)
            } else {
                binding.toggleNationality.check(R.id.btnNational)
            }
            if (client.doc.isNotBlank()) {
                lastSearchedDoc = client.doc
                binding.etGuestDoc.setText(client.doc)
            }
            if (client.name.isNotBlank()) {
                binding.etGuestName.setText(client.name)
                binding.etGuestName.setSelection(binding.etGuestName.text?.length ?: 0)
            }
            if (client.phone.isNotBlank()) {
                binding.etGuestPhone.setText(client.phone)
            }
            if (client.origin.isNotBlank()) {
                binding.etGuestOrigin.setText(client.origin)
            }
            if (client.phone.isNotBlank() || client.origin.isNotBlank()) {
                binding.layoutOptionalFields.visibility = View.VISIBLE
                binding.btnToggleOptionalData.text = "− Ocultar datos opcionales"
            }

            updateClientTagBanner(client.clientTag, client.notes)

            binding.layoutDocStatus.visibility = View.VISIBLE
            binding.progressDocSearch.visibility = View.GONE
            binding.tvDocStatus.text = "✓ Datos autocompletados del Registro de Clientes"
            Toast.makeText(this, "Datos de ${client.name} completados ✓", Toast.LENGTH_SHORT).show()
        } finally {
            isApplyingAutofill = false
        }
    }

    private fun searchGuestDocument(doc: String, force: Boolean = false) {
        val normDoc = HotelClientRegistryHelper.normalizeDoc(doc)
        if (!force && normDoc == lastSearchedDoc) return
        lastSearchedDoc = normDoc

        lifecycleScope.launch {
            binding.layoutDocStatus.visibility = View.VISIBLE
            binding.progressDocSearch.visibility = View.VISIBLE
            binding.tvDocStatus.text = "Consultando registro..."
            binding.tvDocStatus.setOnClickListener(null)

            // 1. Memoria Local en Registro de Clientes (Offline en 0 ms) con confirmación
            val registeredClient = HotelClientRegistryHelper.findClientByDoc(this@HotelCheckInActivity, normDoc)

            if (registeredClient != null) {
                binding.progressDocSearch.visibility = View.GONE
                binding.tvDocStatus.text = "✓ Cliente registrado encontrado (${registeredClient.name})"
                if (force || normDoc !in dismissedDocPrompts) {
                    showSingleClientMatchDialog(
                        client = registeredClient,
                        onDismissed = { dismissedDocPrompts.add(normDoc) }
                    )
                }
                return@launch
            }

            // 2. Consulta en la Nube RENIEC / SUNAT
            val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
            val apiToken = prefs.getString("api_token", "") ?: ""

            if (apiToken.isEmpty()) {
                binding.progressDocSearch.visibility = View.GONE
                binding.tvDocStatus.text = "ℹ️ Configurar Token de API RENIEC/SUNAT"
                binding.tvDocStatus.setOnClickListener { showApiTokenDialog() }
                return@launch
            }

            try {
                if (doc.length == 8) {
                    binding.tvDocStatus.text = "Consultando en RENIEC..."
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarDni(doc, apiToken) }
                    val dniData = res.data
                    if (res.success && dniData != null) {
                        val fullName = dniData.nombreCompleto ?: dniData.nombre_completo ?:
                                "${dniData.nombres ?: dniData.nombre ?: ""} ${dniData.apellidoPaterno ?: ""} ${dniData.apellidoMaterno ?: ""}"
                        binding.etGuestName.setText(fullName.trim().uppercase())
                        binding.tvDocStatus.text = "✓ Datos obtenidos de RENIEC"
                    } else {
                        binding.tvDocStatus.text = "DNI no encontrado en RENIEC"
                    }
                } else if (doc.length == 11) {
                    binding.tvDocStatus.text = "Consultando en SUNAT..."
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarRuc(doc, apiToken) }
                    val rucData = res.data
                    if (res.success && rucData != null) {
                        val bizName = rucData.razonSocial ?: rucData.razon_social ?: rucData.nombre_o_razon_social
                        val bizAddr = rucData.direccion ?: rucData.direccion_completa
                        bizName?.let { binding.etGuestName.setText(it.trim().uppercase()) }
                        bizAddr?.let { binding.etGuestOrigin.setText(it.trim().uppercase()) }
                        binding.tvDocStatus.text = "✓ Razón Social obtenida de SUNAT"
                    } else {
                        binding.tvDocStatus.text = "RUC no encontrado en SUNAT"
                    }
                }
            } catch (e: Exception) {
                Log.e("HotelCheckIn", "Error en consulta de documento: ${e.message}")
                binding.tvDocStatus.text = "Sin conexión a RENIEC/SUNAT"
            } finally {
                binding.progressDocSearch.visibility = View.GONE
            }
        }
    }

    private fun showApiTokenDialog() {
        val input = EditText(this)
        input.hint = "Pega aquí tu Token de apisperu.com"
        val currentToken = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("api_token", "") ?: ""
        input.setText(currentToken)
        input.setPadding(40, 30, 40, 30)

        AlertDialog.Builder(this)
            .setTitle("Token de Consultas RENIEC / SUNAT")
            .setMessage("Ingresa tu token de apisperu.com para autocompletar DNI y RUC al instante:")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val token = input.text.toString().trim()
                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().putString("api_token", token).apply()
                Toast.makeText(this, "Token guardado", Toast.LENGTH_SHORT).show()
                val doc = binding.etGuestDoc.text.toString().trim()
                if (doc.isNotEmpty()) searchGuestDocument(doc, force = true)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun setupOptionalDataToggle() {
        binding.btnToggleOptionalData.setOnClickListener {
            val isCurrentlyVisible = binding.layoutOptionalFields.visibility == View.VISIBLE
            if (isCurrentlyVisible) {
                binding.layoutOptionalFields.visibility = View.GONE
                binding.btnToggleOptionalData.text = "+ Añadir Celular y Procedencia (Opcional)"
            } else {
                binding.layoutOptionalFields.visibility = View.VISIBLE
                binding.btnToggleOptionalData.text = "− Ocultar datos opcionales"
            }
        }
    }

    private fun setupSignaturePad() {
        binding.signaturePad.onSignatureChanged = { hasSignature ->
            binding.tvSignatureHint.visibility = if (hasSignature) View.GONE else View.VISIBLE
        }
        binding.btnClearSignature.setOnClickListener {
            binding.signaturePad.clear()
            binding.tvSignatureHint.visibility = View.VISIBLE
        }
    }

    private fun setupStayAndPayments() {
        binding.layoutDeposit.prefixText = CurrencyManager.getPrefix(this)
        binding.btnMinusStay.setOnClickListener {
            val current = binding.etStayDays.text.toString().toIntOrNull() ?: 1
            if (current > 1) binding.etStayDays.setText((current - 1).toString())
        }

        binding.btnPlusStay.setOnClickListener {
            val current = binding.etStayDays.text.toString().toIntOrNull() ?: 1
            binding.etStayDays.setText((current + 1).toString())
        }

        binding.etStayDays.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateStayAndPaymentLogic()
            }
        })

        // Selección de Estados de Pago
        binding.cardPayFull.setOnClickListener { selectPaymentMode(PaymentMode.FULL) }
        binding.cardPayPartial.setOnClickListener { selectPaymentMode(PaymentMode.PARTIAL) }
        binding.cardPayPending.setOnClickListener { selectPaymentMode(PaymentMode.PENDING) }

        binding.etDeposit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (currentPayMode == PaymentMode.PARTIAL) {
                    val days = binding.etStayDays.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
                    val total = baseRate * days
                    val deposit = s?.toString()?.toDoubleOrNull() ?: 0.0
                    val debt = (total - deposit).coerceAtLeast(0.0)
                    binding.tvPaymentStatusNotice.text = "⚠️ Quedará un saldo pendiente de ${CurrencyManager.format(debt, this@HotelCheckInActivity)} por cobrar"
                    binding.tvPaymentStatusNotice.setTextColor(Color.parseColor("#D97706")) // Amber/Naranja
                }
            }
        })

        selectPaymentMode(PaymentMode.FULL)
    }

    private fun selectPaymentMode(mode: PaymentMode) {
        currentPayMode = mode
        val purpleColor = ContextCompat.getColor(this, R.color.purple_600)
        val defaultStroke = ContextCompat.getColor(this, R.color.slate_200)

        // Reset visual cards
        binding.cardPayFull.strokeWidth = 1
        binding.cardPayFull.strokeColor = defaultStroke
        binding.cardPayFull.setCardBackgroundColor(Color.WHITE)

        binding.cardPayPartial.strokeWidth = 1
        binding.cardPayPartial.strokeColor = defaultStroke
        binding.cardPayPartial.setCardBackgroundColor(Color.WHITE)

        binding.cardPayPending.strokeWidth = 1
        binding.cardPayPending.strokeColor = defaultStroke
        binding.cardPayPending.setCardBackgroundColor(Color.WHITE)

        val days = binding.etStayDays.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val total = baseRate * days

        when (mode) {
            PaymentMode.FULL -> {
                binding.cardPayFull.strokeWidth = 3
                binding.cardPayFull.strokeColor = purpleColor
                binding.cardPayFull.setCardBackgroundColor(Color.parseColor("#F5F3FF"))

                binding.layoutDeposit.visibility = View.VISIBLE
                binding.etDeposit.setText(String.format(Locale.US, "%.2f", total))
                binding.etDeposit.isEnabled = false
                binding.tvPaymentStatusNotice.text = "✓ Estancia cancelada en su totalidad"
                binding.tvPaymentStatusNotice.setTextColor(purpleColor)
            }
            PaymentMode.PARTIAL -> {
                binding.cardPayPartial.strokeWidth = 3
                binding.cardPayPartial.strokeColor = Color.parseColor("#D97706") // Amber
                binding.cardPayPartial.setCardBackgroundColor(Color.parseColor("#FFFBEB"))

                binding.layoutDeposit.visibility = View.VISIBLE
                binding.etDeposit.isEnabled = true
                val half = if (total > 0) total / 2 else 0.0
                binding.etDeposit.setText(String.format(Locale.US, "%.2f", half))
                val debt = total - half
                binding.tvPaymentStatusNotice.text = "⚠️ Quedará un saldo pendiente de ${CurrencyManager.format(debt, this)} por cobrar"
                binding.tvPaymentStatusNotice.setTextColor(Color.parseColor("#D97706"))
            }
            PaymentMode.PENDING -> {
                binding.cardPayPending.strokeWidth = 3
                binding.cardPayPending.strokeColor = Color.parseColor("#DC2626") // Red
                binding.cardPayPending.setCardBackgroundColor(Color.parseColor("#FEF2F2"))

                binding.layoutDeposit.visibility = View.GONE
                binding.etDeposit.setText("0.00")
                binding.tvPaymentStatusNotice.text = "🔴 Pago pendiente: Se cobrará ${CurrencyManager.format(total, this)} durante la estancia"
                binding.tvPaymentStatusNotice.setTextColor(Color.parseColor("#DC2626"))
            }
        }
    }

    private fun updateStayAndPaymentLogic() {
        val days = binding.etStayDays.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
        val total = baseRate * days
        binding.tvStayTotalAmount.text = CurrencyManager.format(total, this)

        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, days)
        val sdf = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "PE"))
        val dateStr = sdf.format(cal.time).replaceFirstChar { it.uppercase() }
        binding.tvStayCheckoutEstimate.text = "$dateStr, 12:00 PM"

        selectPaymentMode(currentPayMode)
    }

    private fun performCheckIn() {
        val targetRoomId = roomId
        val name = binding.etGuestName.text.toString().trim()
        val doc = binding.etGuestDoc.text.toString().trim()
        val phone = binding.etGuestPhone.text.toString().trim()
        val origin = binding.etGuestOrigin.text.toString().trim()
        val nationality = if (binding.toggleNationality.checkedButtonId == R.id.btnForeigner) "FOREIGNER" else "NATIONAL"

        if (targetRoomId.isNullOrBlank()) {
            Toast.makeText(this, "No se especificó la habitación para el registro", Toast.LENGTH_SHORT).show()
            return
        }

        // Único campo estrictamente obligatorio: Nombre
        if (name.isEmpty()) {
            Toast.makeText(this, "Por favor ingresa el nombre del huésped", Toast.LENGTH_SHORT).show()
            binding.layoutGuestName.error = "Ingresa el nombre"
            return
        }
        binding.layoutGuestName.error = null

        val daysText = binding.etStayDays.text.toString().trim()
        val days = if (daysText.isEmpty()) 1 else (daysText.toIntOrNull() ?: 0)
        if (days <= 0) {
            Toast.makeText(this, "Ingresa una cantidad válida de noches (mínimo 1)", Toast.LENGTH_SHORT).show()
            return
        }

        val totalStay = baseRate * days
        val deposit = when (currentPayMode) {
            PaymentMode.FULL -> totalStay
            PaymentMode.PARTIAL -> binding.etDeposit.text.toString().toDoubleOrNull()?.coerceIn(0.0, totalStay) ?: 0.0
            PaymentMode.PENDING -> 0.0
        }

        val initialNightsPaid = if (baseRate > 0) (deposit / baseRate).toInt().coerceAtMost(days) else 0

        val checkIn = System.currentTimeMillis()
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, days)
        val checkOut = cal.timeInMillis

        val newBookingId = bookingId ?: UUID.randomUUID().toString()

        // Guardar firma si fue trazada
        if (!binding.signaturePad.isEmpty()) {
            val sigFile = File(filesDir, "signatures/sig_${newBookingId}.png")
            binding.signaturePad.saveSignatureToFile(sigFile)
        }

        val booking = HotelBookingEntity(
            id = newBookingId,
            roomId = targetRoomId,
            guestName = name,
            guestDoc = doc,
            guestPhone = phone,
            guestOrigin = if (origin.isNotEmpty()) origin else null,
            guestNationality = nationality,
            checkInDate = checkIn,
            checkOutDate = checkOut,
            initialNightsPaid = initialNightsPaid,
            totalAmount = totalStay,
            deposit = deposit,
            status = "CHECKED_IN"
        )

        lifecycleScope.launch {
            val existingActive = database.hotelDao().getActiveBookingForRoom(targetRoomId)
            if (existingActive != null) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@HotelCheckInActivity, "Esta habitación ya tiene una estancia activa", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            database.hotelDao().insertBooking(booking)
            database.hotelDao().updateRoomStatus(targetRoomId, "OCCUPIED")

            // Si pagó algo al registrarse, registrar el pago para la cuenta corriente
            if (deposit > 0.0) {
                val payment = HotelPaymentEntity(
                    bookingId = newBookingId,
                    amount = deposit,
                    nightsPaid = initialNightsPaid
                )
                database.hotelDao().insertPayment(payment)
                SyncManager(applicationContext).syncHotelPaymentToCloud(payment)
            }

            val syncManager = SyncManager(applicationContext)
            syncManager.syncHotelBookingToCloud(booking)
            database.hotelDao().getRoomById(targetRoomId)?.let { syncManager.syncHotelRoomToCloud(it) }

            // Guardar/actualizar automáticamente el cliente en el Registro de Clientes + Firebase
            HotelClientRegistryHelper.upsertClientFromStay(
                context = applicationContext,
                name = name,
                doc = doc,
                nationality = nationality,
                phone = phone,
                origin = origin,
                visitTimestamp = checkIn,
                matchedClientId = selectedRegisteredClientId
            )

            if (!isFinishing && !isDestroyed) {
                val msg = when (currentPayMode) {
                    PaymentMode.FULL -> "Check-in exitoso • Pagado"
                    PaymentMode.PARTIAL -> "Check-in exitoso • Abono registrado"
                    PaymentMode.PENDING -> "Check-in exitoso • Pago pendiente"
                }
                Toast.makeText(this@HotelCheckInActivity, msg, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    override fun fillGuestData(
        name: String?,
        doc: String?,
        phone: String?,
        origin: String?
    ): Boolean {
        var updated = false
        if (!name.isNullOrBlank()) {
            binding.etGuestName.setText(name.trim())
            updated = true
        }
        if (!doc.isNullOrBlank()) {
            binding.etGuestDoc.setText(doc.trim())
            updated = true
        }
        if (!phone.isNullOrBlank()) {
            binding.etGuestPhone.setText(phone.trim())
            updated = true
        }
        if (!origin.isNullOrBlank()) {
            binding.etGuestOrigin.setText(origin.trim())
            updated = true
        }
        return updated
    }
}
