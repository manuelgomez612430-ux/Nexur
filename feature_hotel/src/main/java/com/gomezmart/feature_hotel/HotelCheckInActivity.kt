package com.gomezmart.feature_hotel

import android.Manifest
import android.app.Dialog
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelClientEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.databinding.ActivityHotelCheckinBinding
import com.gomezmart.app.databinding.DialogHotelSignatureFullscreenBinding
import com.gomezmart.app.network.RetrofitClient
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.HotelClientRegistryHelper
import com.gomezmart.feature_hotel.util.DniBarcodeParser
import com.gomezmart.feature_hotel.util.DniOcrParser
import com.gomezmart.feature_hotel.util.DniOcrResult
import com.gomezmart.feature_hotel.util.GuestOriginCatalog
import com.gomezmart.feature_hotel.util.OriginFilterAdapter
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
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
import com.gomezmart.app.util.tr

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

    // Fecha de nacimiento leída del DNI (yyyy-MM-dd). Se descarta si el recepcionista cambia la edad a mano.
    private var scannedBirthDate: String? = null
    private var isSettingAgeFromScan = false

    // Firma confirmada (no editable). Mientras exista, los datos del huésped quedan bloqueados.
    private var confirmedSignature: Bitmap? = null

    // Foto temporal del DNI: se borra apenas se lee el texto
    private var pendingDniPhoto: File? = null

    private val takeDniPhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val photo = pendingDniPhoto
        if (success && photo != null && photo.exists()) {
            readDniFromImage(Uri.fromFile(photo), photo)
        } else {
            photo?.delete()
            pendingDniPhoto = null
        }
    }

    private val pickDniPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) readDniFromImage(uri, null)
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchDniCamera()
        else Toast.makeText(this, tr(R.string.c_se_necesita_permiso_de_camara_para), Toast.LENGTH_LONG).show()
    }

    // Modos de Pago
    private enum class PaymentMode { FULL, PARTIAL, PENDING }
    private var currentPayMode = PaymentMode.FULL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.gomezmart.app.util.DniReaderModule.ensureDownloaded(this)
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
                if (!prePhone.isNullOrBlank()) setPhoneText(prePhone)
                if (!preOrigin.isNullOrBlank()) binding.etGuestOrigin.setText(preOrigin, false)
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

            binding.tvRoomInfo.text = tr(R.string.c_habitacion_2, roomNumber ?: "-")
            binding.tvRoomRateBadge.text = tr(R.string.c_noche_2, CurrencyManager.format(baseRate, this))
            binding.toolbarCheckIn.setNavigationOnClickListener { finish() }

            setupDocumentSearchAndScanner()
            setupNameClientDetection()
            setupGuestDetailsFields()
            setupSignaturePad()
            setupStayAndPayments()

            binding.btnConfirmCheckIn.setOnClickListener {
                performCheckIn()
            }
        } catch (e: Exception) {
            android.util.Log.e("HotelCheckIn", "Error al iniciar HotelCheckInActivity", e)
            Toast.makeText(this, tr(R.string.c_error_al_abrir_check_in, e.message), Toast.LENGTH_LONG).show()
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
        binding.btnScanDni.setOnClickListener { showScanOptions() }
        setupDocumentFieldSearch()
    }

    /** Opciones de escaneo: foto del DNI (lee todo en el teléfono) o el código de barras/QR de siempre. */
    private fun showScanOptions() {
        if (confirmedSignature != null) {
            Toast.makeText(this, tr(R.string.c_los_datos_ya_estan_firmados_borra), Toast.LENGTH_LONG).show()
            return
        }
        val options = arrayOf(
            "📷 Tomar foto del DNI (recomendado)",
            "🖼️ Elegir foto del DNI de la galería",
            "▦ Escanear código de barras / QR"
        )
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_escanear_dni))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startDniPhotoCapture()
                    1 -> try {
                        pickDniPhotoLauncher.launch("image/*")
                    } catch (e: Exception) {
                        Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_galeria), Toast.LENGTH_SHORT).show()
                    }
                    else -> startBarcodeScan()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun startDniPhotoCapture() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchDniCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchDniCamera() {
        try {
            val dir = File(cacheDir, "dni_scan").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val photo = File(dir, "dni_${System.currentTimeMillis()}.jpg")
            pendingDniPhoto = photo
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", photo)
            takeDniPhotoLauncher.launch(uri)
        } catch (e: Exception) {
            Log.e("HotelCheckIn", "No se pudo abrir la cámara: ${e.message}")
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_camara_3), Toast.LENGTH_SHORT).show()
        }
    }

    /** Lee el texto del DNI con ML Kit en el propio teléfono. La foto nunca sale del dispositivo. */
    private fun readDniFromImage(uri: Uri, tempFile: File?) {
        binding.layoutDocStatus.visibility = View.VISIBLE
        binding.progressDocSearch.visibility = View.VISIBLE
        binding.tvDocStatus.setOnClickListener(null)
        binding.tvDocStatus.text = tr(R.string.c_leyendo_el_dni)
        try {
            val image = InputImage.fromFilePath(this, uri)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { text ->
                    if (isFinishing || isDestroyed) return@addOnSuccessListener
                    binding.progressDocSearch.visibility = View.GONE
                    val result = DniOcrParser.parse(text.text)
                    if (result.hasAnyData) {
                        playLoudBeep()
                        vibrateFeedback()
                        applyDniOcrResult(result)
                    } else {
                        binding.tvDocStatus.text = tr(R.string.c_no_se_pudo_leer_el_dni)
                    }
                }
                .addOnFailureListener { e ->
                    Log.e("HotelCheckIn", "OCR DNI: ${e.message}")
                    if (isFinishing || isDestroyed) return@addOnFailureListener
                    binding.progressDocSearch.visibility = View.GONE
                    // El lector lo descarga Google Play services al usar el sistema hotelero (DniReaderModule).
                    val modelPending = (e as? com.google.mlkit.common.MlKitException)?.errorCode ==
                        com.google.mlkit.common.MlKitException.UNAVAILABLE
                    binding.tvDocStatus.text = if (modelPending) {
                        "El lector de DNI del sistema hotelero se está descargando. Conéctate a internet y vuelve a intentar en un minuto."
                    } else {
                        "No se pudo leer la foto. Intenta de nuevo."
                    }
                }
                .addOnCompleteListener {
                    recognizer.close()
                    tempFile?.delete()
                    if (tempFile != null && pendingDniPhoto == tempFile) pendingDniPhoto = null
                }
        } catch (e: Exception) {
            Log.e("HotelCheckIn", "OCR DNI: ${e.message}")
            tempFile?.delete()
            binding.progressDocSearch.visibility = View.GONE
            binding.tvDocStatus.text = tr(R.string.c_no_se_pudo_leer_la_foto)
        }
    }

    private fun applyDniOcrResult(result: DniOcrResult) {
        if (!result.dni.isNullOrBlank()) {
            if (binding.toggleNationality.checkedButtonId != R.id.btnNational) {
                binding.toggleNationality.check(R.id.btnNational)
            }
            // Escribir el DNI dispara la búsqueda en el Registro de Clientes, como al teclearlo
            binding.etGuestDoc.setText(result.dni)
        }
        isApplyingAutofill = true
        try {
            result.givenNames?.let { binding.etGuestName.setText(it) }
            result.surnames?.let { binding.etGuestSurname.setText(it) }
            when (result.sex) {
                "M" -> binding.toggleGuestSex.check(R.id.btnSexMale)
                "F" -> binding.toggleGuestSex.check(R.id.btnSexFemale)
            }
            if (result.age != null) {
                isSettingAgeFromScan = true
                binding.etGuestAge.setText(result.age.toString())
                isSettingAgeFromScan = false
                scannedBirthDate = result.birthDate
            }
        } finally {
            isApplyingAutofill = false
        }
        val missing = mutableListOf<String>()
        if (result.dni.isNullOrBlank()) missing.add("DNI")
        if (result.givenNames.isNullOrBlank()) missing.add("nombres")
        if (result.surnames.isNullOrBlank()) missing.add("apellidos")
        if (result.sex.isNullOrBlank()) missing.add("sexo")
        if (result.age == null) missing.add("edad")
        binding.layoutDocStatus.visibility = View.VISIBLE
        binding.tvDocStatus.text = if (missing.isEmpty()) {
            "✓ Datos leídos del DNI. Revísalos antes de guardar."
        } else {
            "✓ Datos leídos del DNI. Completa: ${missing.joinToString(", ")}."
        }
    }

    private fun startBarcodeScan() {
        // Escáner de DNI por Cámara con Google Code Scanner
        run {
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
                            parsed.fullName?.let { setFullNameSingleField(it) }
                            Toast.makeText(this, tr(R.string.c_dni_escaneado_correctamente), Toast.LENGTH_SHORT).show()
                            binding.layoutDocStatus.visibility = View.VISIBLE
                            binding.progressDocSearch.visibility = View.GONE
                            binding.tvDocStatus.text = tr(R.string.c_datos_leidos_desde_documento)
                        }
                    }
                    .addOnFailureListener {
                        Toast.makeText(this, tr(R.string.c_escaneo_cancelado), Toast.LENGTH_SHORT).show()
                    }
            } catch (e: Exception) {
                Log.e("HotelCheckIn", "Error scanner: ${e.message}")
                Toast.makeText(this, tr(R.string.c_escaner_no_disponible), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupDocumentFieldSearch() {
        // Búsqueda manual / lupa
        binding.layoutGuestDoc.setEndIconOnClickListener {
            val doc = binding.etGuestDoc.text.toString().trim()
            if (doc.isNotEmpty()) {
                searchGuestDocument(doc, force = true)
            } else {
                Toast.makeText(this, tr(R.string.c_ingresa_un_numero_de_dni_o), Toast.LENGTH_SHORT).show()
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
                    binding.layoutGuestDoc.hint = tr(R.string.c_pasaporte_carnet_extranjeria)
                    binding.etGuestDoc.inputType = android.text.InputType.TYPE_CLASS_TEXT
                } else {
                    binding.layoutGuestDoc.hint = tr(R.string.c_dni_o_ruc_del_huesped)
                    binding.etGuestDoc.inputType = android.text.InputType.TYPE_CLASS_NUMBER
                }
                applyPhoneModeForNationality(checkedId == R.id.btnForeigner)
                if (!isApplyingAutofill) refreshOriginSuggestions()
            }
        }
    }

    /**
     * Detecta clientes ya registrados cuando el usuario termina de escribir el nombre
     * (pausa al escribir o al cambiar de campo), preguntando siempre antes de autocompletar
     * y permitiendo elegir entre homónimos o cancelar.
     */
    private fun setupNameClientDetection() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isApplyingAutofill) return
                val raw = currentFullName()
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
        }
        binding.etGuestName.addTextChangedListener(watcher)
        binding.etGuestSurname.addTextChangedListener(watcher)

        val focusListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !isApplyingAutofill) {
                val raw = currentFullName()
                val norm = HotelClientRegistryHelper.normalizeText(raw)
                if (norm.length >= 3 && norm !in dismissedNamePrompts && norm != selectedRegisteredClientNameNorm) {
                    nameSearchJob?.cancel()
                    nameSearchJob = lifecycleScope.launch {
                        checkRegisteredClientsByName(raw)
                    }
                }
            }
        }
        // Se consulta al salir de Apellidos (al salir de Nombres el nombre aún está incompleto)
        binding.etGuestSurname.onFocusChangeListener = focusListener
    }

    private fun currentFullName(): String = listOf(
        binding.etGuestName.text?.toString()?.trim().orEmpty(),
        binding.etGuestSurname.text?.toString()?.trim().orEmpty()
    ).filter { it.isNotEmpty() }.joinToString(" ")

    /** Pone un nombre completo (sin separar) en Nombres y limpia Apellidos. */
    private fun setFullNameSingleField(fullName: String) {
        binding.etGuestName.setText(fullName.trim())
        binding.etGuestSurname.setText("")
    }

    private fun setPhoneText(phone: String) {
        val trimmed = phone.trim()
        val digits = trimmed.filter { it.isDigit() }
        val isPeruvian = trimmed.startsWith("+51") || (digits.length == 11 && digits.startsWith("51")) ||
            (!trimmed.startsWith("+") && digits.length <= 9)
        if (isPeruvian && !isForeignerSelected()) {
            val national = if (digits.length == 11 && digits.startsWith("51")) digits.substring(2) else digits
            binding.etGuestPhone.setText(national.take(9))
        } else {
            binding.etGuestPhone.setText(trimmed)
        }
    }

    /** Celular tal como se guarda: +51XXXXXXXXX para nacionales, el número con su código para extranjeros. */
    private fun normalizedPhoneForSave(): String {
        val raw = binding.etGuestPhone.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        if (isForeignerSelected()) {
            val digits = raw.filter { it.isDigit() }
            return if (raw.startsWith("+")) "+$digits" else digits
        }
        return "+51" + raw.filter { it.isDigit() }
    }

    /** Ajusta el campo de celular según la nacionalidad: +51 y 9 dígitos, o número internacional libre. */
    private fun applyPhoneModeForNationality(isForeigner: Boolean) {
        val current = binding.etGuestPhone.text?.toString().orEmpty()
        if (isForeigner) {
            binding.layoutGuestPhone.prefixText = null
            binding.layoutGuestPhone.hint = tr(R.string.c_celular_con_codigo_de_pais)
            binding.etGuestPhone.filters = arrayOf(android.text.InputFilter.LengthFilter(18))
            binding.etGuestPhone.inputType = android.text.InputType.TYPE_CLASS_PHONE
        } else {
            binding.layoutGuestPhone.prefixText = "+51 "
            binding.layoutGuestPhone.hint = tr(R.string.c_celular)
            binding.etGuestPhone.filters = arrayOf(android.text.InputFilter.LengthFilter(9))
            binding.etGuestPhone.inputType = android.text.InputType.TYPE_CLASS_NUMBER
            val digits = current.filter { it.isDigit() }
            val national = if (digits.length == 11 && digits.startsWith("51")) digits.substring(2) else digits
            if (national != current) binding.etGuestPhone.setText(national.take(9))
        }
    }

    private fun isForeignerSelected(): Boolean =
        binding.toggleNationality.checkedButtonId == R.id.btnForeigner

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
            .setMessage(tr(R.string.c_se_encontro_este_cliente_en_tu, details))
            .setPositiveButton(tr(R.string.c_autocompletar_datos)) { _, _ ->
                isClientMatchDialogShowing = false
                applyMatchedClient(client)
            }
            .setNegativeButton(tr(R.string.c_no_es_el_mismo_cancelar)) { _, _ ->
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
            .setTitle(tr(R.string.c_clientes_similares_detectados, matches.size))
            .setItems(labels) { _, which ->
                isClientMatchDialogShowing = false
                applyMatchedClient(matches[which])
            }
            .setNegativeButton(tr(R.string.c_es_un_cliente_nuevo_cancelar)) { _, _ ->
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
                binding.tvClientTagBannerTitle.text = tr(R.string.c_cliente_con_alerta)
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
                binding.tvClientTagBannerTitle.text = tr(R.string.c_cliente_vip)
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
                // Si ya se leyeron nombres y apellidos del DNI y coinciden, se respeta la separación
                val currentNorm = HotelClientRegistryHelper.normalizeText(currentFullName())
                if (currentNorm != selectedRegisteredClientNameNorm || binding.etGuestSurname.text.isNullOrBlank()) {
                    setFullNameSingleField(client.name)
                }
                binding.etGuestName.setSelection(binding.etGuestName.text?.length ?: 0)
            }
            if (client.phone.isNotBlank()) {
                setPhoneText(client.phone)
            }
            if (client.origin.isNotBlank()) {
                binding.etGuestOrigin.setText(client.origin, false)
            }

            updateClientTagBanner(client.clientTag, client.notes)

            binding.layoutDocStatus.visibility = View.VISIBLE
            binding.progressDocSearch.visibility = View.GONE
            binding.tvDocStatus.text = tr(R.string.c_datos_autocompletados_del_registro_de_cl)
            Toast.makeText(this, tr(R.string.c_datos_de_completados, client.name), Toast.LENGTH_SHORT).show()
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
            binding.tvDocStatus.text = tr(R.string.c_consultando_registro)
            binding.tvDocStatus.setOnClickListener(null)

            // 1. Memoria Local en Registro de Clientes (Offline en 0 ms) con confirmación
            val registeredClient = HotelClientRegistryHelper.findClientByDoc(this@HotelCheckInActivity, normDoc)

            if (registeredClient != null) {
                binding.progressDocSearch.visibility = View.GONE
                binding.tvDocStatus.text = tr(R.string.c_cliente_registrado_encontrado, registeredClient.name)
                if (force || normDoc !in dismissedDocPrompts) {
                    showSingleClientMatchDialog(
                        client = registeredClient,
                        onDismissed = { dismissedDocPrompts.add(normDoc) }
                    )
                }
                return@launch
            }

            // 2. Consulta en la Nube RENIEC / SUNAT
            val apiToken = com.gomezmart.app.util.ApiTokenStore.get(this@HotelCheckInActivity)

            if (apiToken.isEmpty()) {
                binding.progressDocSearch.visibility = View.GONE
                binding.tvDocStatus.text = tr(R.string.c_configurar_token_de_api_reniec_sunat)
                binding.tvDocStatus.setOnClickListener { showApiTokenDialog() }
                return@launch
            }

            try {
                if (doc.length == 8) {
                    binding.tvDocStatus.text = tr(R.string.c_consultando_en_reniec)
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarDni(doc, apiToken) }
                    val dniData = res.data
                    if (res.success && dniData != null) {
                        val given = (dniData.nombres ?: dniData.nombre ?: "").trim()
                        val surnames = "${dniData.apellidoPaterno ?: ""} ${dniData.apellidoMaterno ?: ""}".trim()
                        if (given.isNotEmpty() && surnames.isNotEmpty()) {
                            binding.etGuestName.setText(given.uppercase())
                            binding.etGuestSurname.setText(surnames.uppercase())
                        } else {
                            val fullName = dniData.nombreCompleto ?: dniData.nombre_completo ?: "$given $surnames"
                            setFullNameSingleField(fullName.trim().uppercase())
                        }
                        binding.tvDocStatus.text = tr(R.string.c_datos_obtenidos_de_reniec)
                    } else {
                        binding.tvDocStatus.text = tr(R.string.c_dni_no_encontrado_en_reniec)
                    }
                } else if (doc.length == 11) {
                    binding.tvDocStatus.text = tr(R.string.c_consultando_en_sunat)
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarRuc(doc, apiToken) }
                    val rucData = res.data
                    if (res.success && rucData != null) {
                        val bizName = rucData.razonSocial ?: rucData.razon_social ?: rucData.nombre_o_razon_social
                        val bizAddr = rucData.direccion ?: rucData.direccion_completa
                        bizName?.let { setFullNameSingleField(it.trim().uppercase()) }
                        bizAddr?.let { binding.etGuestOrigin.setText(it.trim().uppercase(), false) }
                        binding.tvDocStatus.text = tr(R.string.c_razon_social_obtenida_de_sunat)
                    } else {
                        binding.tvDocStatus.text = tr(R.string.c_ruc_no_encontrado_en_sunat)
                    }
                }
            } catch (e: Exception) {
                Log.e("HotelCheckIn", "Error en consulta de documento: ${e.message}")
                binding.tvDocStatus.text = tr(R.string.c_sin_conexion_a_reniec_sunat)
            } finally {
                binding.progressDocSearch.visibility = View.GONE
            }
        }
    }

    private fun showApiTokenDialog() {
        val input = EditText(this)
        input.hint = tr(R.string.c_pega_aqui_tu_token_de_apisperu)
        val currentToken = com.gomezmart.app.util.ApiTokenStore.get(this)
        input.setText(currentToken)
        input.setPadding(40, 30, 40, 30)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_token_de_consultas_reniec_sunat))
            .setMessage(tr(R.string.c_ingresa_tu_token_de_apisperu_com))
            .setView(input)
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                val token = input.text.toString().trim()
                if (!com.gomezmart.app.util.ApiTokenStore.save(this, token)) {
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_guardar_el_token), Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, tr(R.string.c_token_guardado), Toast.LENGTH_SHORT).show()
                val doc = binding.etGuestDoc.text.toString().trim()
                if (doc.isNotEmpty()) searchGuestDocument(doc, force = true)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    // ---------------- Sexo, edad, celular y procedencia ----------------

    private var originUsageCounts: Map<String, Int> = emptyMap()

    private fun setupGuestDetailsFields() {
        applyPhoneModeForNationality(isForeignerSelected())

        // Si el recepcionista corrige la edad a mano, la fecha de nacimiento leída ya no corresponde
        binding.etGuestAge.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isSettingAgeFromScan) scannedBirthDate = null
                binding.layoutGuestAge.error = null
            }
        })
        binding.etGuestPhone.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { binding.layoutGuestPhone.error = null }
        })

        // Procedencia: lista buscable, con las más usadas en este hospedaje primero
        binding.etGuestOrigin.setOnItemClickListener { _, _, _, _ -> binding.layoutGuestOrigin.error = null }
        binding.etGuestOrigin.setOnClickListener {
            if (binding.etGuestOrigin.isEnabled && binding.etGuestOrigin.text.isNullOrBlank()) {
                binding.etGuestOrigin.showDropDown()
            }
        }
        binding.etGuestOrigin.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { binding.layoutGuestOrigin.error = null }
        })
        refreshOriginSuggestions()
        lifecycleScope.launch {
            originUsageCounts = withContext(Dispatchers.IO) {
                try {
                    val origins = database.hotelDao().getAllBookingsOnce()
                        .mapNotNull { it.guestOrigin?.trim()?.takeIf { o -> o.isNotEmpty() } }
                    // Agrupa sin importar tildes/mayúsculas y conserva una forma legible de cada una
                    origins.groupBy { GuestOriginCatalog.key(it) }
                        .map { (_, group) -> group.first() to group.size }
                        .toMap()
                } catch (e: Exception) {
                    emptyMap()
                }
            }
            if (!isFinishing && !isDestroyed) refreshOriginSuggestions()
        }
    }

    private fun refreshOriginSuggestions() {
        val ordered = GuestOriginCatalog.buildOrderedList(originUsageCounts)
        // Para extranjeros, los países van primero (después de las más usadas)
        val list = if (isForeignerSelected()) {
            val top = ordered.take(originUsageCounts.size.coerceAtMost(8))
            val rest = ordered.drop(top.size)
            top + rest.filterNot { it.endsWith(", Perú") } + rest.filter { it.endsWith(", Perú") }
        } else ordered
        binding.etGuestOrigin.setAdapter(OriginFilterAdapter(this, list))
    }

    // ---------------- Firma en pantalla completa ----------------

    private fun setupSignaturePad() {
        binding.btnAddSignature.setOnClickListener { openFullScreenSignature() }
        binding.btnDeleteSignature.setOnClickListener { confirmDeleteSignature() }
        renderSignatureState()
    }

    private fun openFullScreenSignature() {
        val name = currentFullName()
        val doc = binding.etGuestDoc.text?.toString()?.trim().orEmpty()
        if (doc.isEmpty() || name.isEmpty()) {
            if (doc.isEmpty()) binding.layoutGuestDoc.error = tr(R.string.c_ingresa_el_documento_antes_de_firmar)
            if (name.isEmpty()) binding.layoutGuestName.error = tr(R.string.c_ingresa_el_nombre_antes_de_firmar)
            Toast.makeText(this, tr(R.string.c_primero_completa_el_documento_y_el), Toast.LENGTH_SHORT).show()
            return
        }
        binding.layoutGuestDoc.error = null
        binding.layoutGuestName.error = null
        // Celular y procedencia antes de firmar: después de la firma los datos quedan bloqueados
        if (!validateRequiredGuestFields()) return

        val dialogBinding = DialogHotelSignatureFullscreenBinding.inflate(layoutInflater)
        val dialog = Dialog(this, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
        dialog.setContentView(dialogBinding.root)
        dialog.setCancelable(true)

        val docLabel = if (isForeignerSelected()) "Documento" else if (doc.length == 11) "RUC" else "DNI"
        dialogBinding.tvSignatureGuestName.text = name.uppercase(Locale.ROOT)
        dialogBinding.tvSignatureGuestDoc.text = "$docLabel: $doc"

        dialogBinding.signaturePadFull.onSignatureChanged = { hasSignature ->
            dialogBinding.tvSignatureFullHint.visibility = if (hasSignature) View.GONE else View.VISIBLE
            val v = if (hasSignature) View.VISIBLE else View.INVISIBLE
            dialogBinding.btnConfirmSignature.visibility = v
            dialogBinding.btnRedoSignature.visibility = v
        }
        dialogBinding.btnRedoSignature.setOnClickListener { dialogBinding.signaturePadFull.clear() }
        dialogBinding.btnCancelSignature.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnConfirmSignature.setOnClickListener {
            if (dialogBinding.signaturePadFull.isEmpty()) return@setOnClickListener
            val bitmap = renderSignatureSheet(dialogBinding.signatureSheet)
            if (bitmap == null) {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_guardar_la_firma), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            confirmedSignature = bitmap
            renderSignatureState()
            dialog.dismiss()
            Toast.makeText(this, tr(R.string.c_firma_registrada), Toast.LENGTH_SHORT).show()
        }
        dialog.show()
    }

    /** Captura la hoja de firma (trazo + línea + DNI + nombre) como imagen, reducida para no pesar. */
    private fun renderSignatureSheet(sheet: View): Bitmap? {
        if (sheet.width <= 0 || sheet.height <= 0) return null
        return try {
            val maxWidth = 900
            val scale = (maxWidth.toFloat() / sheet.width).coerceAtMost(1f)
            val w = (sheet.width * scale).toInt().coerceAtLeast(1)
            val h = (sheet.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.scale(scale, scale)
            sheet.draw(canvas)
            bitmap
        } catch (e: Exception) {
            Log.e("HotelCheckIn", "Error al capturar firma: ${e.message}")
            null
        }
    }

    private fun confirmDeleteSignature() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_borrar_la_firma))
            .setMessage(
                tr(R.string.c_la_firma_no_se_puede_editar) +
                    "(documento, nombres, apellidos, sexo, edad, celular y procedencia) y tendrás que registrarlos de nuevo."
            )
            .setPositiveButton(tr(R.string.c_borrar_firma_y_datos)) { _, _ -> clearSignatureAndGuestData() }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun clearSignatureAndGuestData() {
        confirmedSignature = null
        isApplyingAutofill = true
        try {
            searchJob?.cancel()
            nameSearchJob?.cancel()
            binding.etGuestDoc.setText("")
            binding.etGuestName.setText("")
            binding.etGuestSurname.setText("")
            binding.toggleGuestSex.clearChecked()
            binding.etGuestAge.setText("")
            binding.etGuestPhone.setText("")
            binding.etGuestOrigin.setText("", false)
            scannedBirthDate = null
            lastSearchedDoc = ""
            selectedRegisteredClientId = null
            selectedRegisteredClientNameNorm = ""
            dismissedDocPrompts.clear()
            dismissedNamePrompts.clear()
            updateClientTagBanner("NORMAL", "")
            binding.layoutDocStatus.visibility = View.GONE
        } finally {
            isApplyingAutofill = false
        }
        renderSignatureState()
        Toast.makeText(this, tr(R.string.c_firma_y_datos_del_cliente_borrados), Toast.LENGTH_SHORT).show()
    }

    /** Muestra la firma confirmada (solo lectura) y bloquea los datos del huésped mientras exista. */
    private fun renderSignatureState() {
        val signed = confirmedSignature != null
        binding.ivSignaturePreview.setImageBitmap(confirmedSignature)
        binding.ivSignaturePreview.visibility = if (signed) View.VISIBLE else View.GONE
        binding.btnAddSignature.visibility = if (signed) View.GONE else View.VISIBLE
        binding.btnDeleteSignature.visibility = if (signed) View.VISIBLE else View.GONE
        binding.tvGuestLockedNote.visibility = if (signed) View.VISIBLE else View.GONE

        val editable = !signed
        listOf(
            binding.layoutGuestDoc, binding.layoutGuestName, binding.layoutGuestSurname,
            binding.layoutGuestAge, binding.layoutGuestPhone, binding.layoutGuestOrigin
        ).forEach { it.isEnabled = editable }
        binding.toggleGuestSex.isEnabled = editable
        binding.btnSexMale.isEnabled = editable
        binding.btnSexFemale.isEnabled = editable
        binding.btnNational.isEnabled = editable
        binding.btnForeigner.isEnabled = editable
        binding.btnScanDni.isEnabled = editable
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
                    binding.tvPaymentStatusNotice.text = tr(R.string.c_quedara_un_saldo_pendiente_de_por, CurrencyManager.format(debt, this@HotelCheckInActivity))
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
                binding.etDeposit.setText(CurrencyManager.formatNumber(total))
                binding.etDeposit.isEnabled = false
                binding.tvPaymentStatusNotice.text = tr(R.string.c_estancia_cancelada_en_su_totalidad)
                binding.tvPaymentStatusNotice.setTextColor(purpleColor)
            }
            PaymentMode.PARTIAL -> {
                binding.cardPayPartial.strokeWidth = 3
                binding.cardPayPartial.strokeColor = Color.parseColor("#D97706") // Amber
                binding.cardPayPartial.setCardBackgroundColor(Color.parseColor("#FFFBEB"))

                binding.layoutDeposit.visibility = View.VISIBLE
                binding.etDeposit.isEnabled = true
                val half = if (total > 0) total / 2 else 0.0
                binding.etDeposit.setText(CurrencyManager.formatNumber(half))
                val debt = total - half
                binding.tvPaymentStatusNotice.text = tr(R.string.c_quedara_un_saldo_pendiente_de_por, CurrencyManager.format(debt, this))
                binding.tvPaymentStatusNotice.setTextColor(Color.parseColor("#D97706"))
            }
            PaymentMode.PENDING -> {
                binding.cardPayPending.strokeWidth = 3
                binding.cardPayPending.strokeColor = Color.parseColor("#DC2626") // Red
                binding.cardPayPending.setCardBackgroundColor(Color.parseColor("#FEF2F2"))

                binding.layoutDeposit.visibility = View.GONE
                binding.etDeposit.setText("0.00")
                binding.tvPaymentStatusNotice.text = tr(R.string.c_pago_pendiente_se_cobrara_durante_la, CurrencyManager.format(total, this))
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
        binding.tvStayCheckoutEstimate.text = tr(R.string.c_12_00_pm, dateStr)

        selectPaymentMode(currentPayMode)
    }

    /** Obligatorios: nombre, celular y procedencia. Marca en rojo lo que falte y enfoca el primero. */
    private fun validateRequiredGuestFields(): Boolean {
        val nationality = if (isForeignerSelected()) "FOREIGNER" else "NATIONAL"
        val phoneDigits = binding.etGuestPhone.text.toString().filter { it.isDigit() }
        val origin = binding.etGuestOrigin.text.toString().trim()
        var firstError: com.google.android.material.textfield.TextInputLayout? = null
        if (binding.etGuestName.text.isNullOrBlank()) {
            binding.layoutGuestName.error = tr(R.string.c_ingresa_el_nombre)
            firstError = firstError ?: binding.layoutGuestName
        } else binding.layoutGuestName.error = null

        val phoneValid = if (nationality == "NATIONAL") {
            phoneDigits.length == 9 && phoneDigits.startsWith("9")
        } else phoneDigits.length in 6..15
        if (!phoneValid) {
            binding.layoutGuestPhone.error = if (phoneDigits.isEmpty()) "Ingresa el celular"
            else if (nationality == "NATIONAL") "Debe tener 9 dígitos y empezar con 9" else "Número no válido"
            firstError = firstError ?: binding.layoutGuestPhone
        } else binding.layoutGuestPhone.error = null

        if (origin.isEmpty()) {
            binding.layoutGuestOrigin.error = tr(R.string.c_elige_o_escribe_la_procedencia)
            firstError = firstError ?: binding.layoutGuestOrigin
        } else binding.layoutGuestOrigin.error = null

        if (firstError != null) {
            Toast.makeText(this, tr(R.string.c_completa_los_datos_marcados_en_rojo), Toast.LENGTH_SHORT).show()
            // Al enfocar el campo, el scroll lo trae a la vista
            if (confirmedSignature == null) firstError.editText?.requestFocus()
            return false
        }
        return true
    }

    private fun performCheckIn() {
        val targetRoomId = roomId
        val name = currentFullName().replace(Regex("\\s+"), " ")
        val doc = binding.etGuestDoc.text.toString().trim()
        val phone = normalizedPhoneForSave()
        val origin = binding.etGuestOrigin.text.toString().trim()
        val nationality = if (isForeignerSelected()) "FOREIGNER" else "NATIONAL"
        val sex = when (binding.toggleGuestSex.checkedButtonId) {
            R.id.btnSexMale -> "M"
            R.id.btnSexFemale -> "F"
            else -> null
        }
        val age = binding.etGuestAge.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 0..120 }

        if (targetRoomId.isNullOrBlank()) {
            Toast.makeText(this, tr(R.string.c_no_se_especifico_la_habitacion_para), Toast.LENGTH_SHORT).show()
            return
        }

        if (!validateRequiredGuestFields()) return

        val daysText = binding.etStayDays.text.toString().trim()
        val days = if (daysText.isEmpty()) 1 else (daysText.toIntOrNull() ?: 0)
        if (days <= 0) {
            Toast.makeText(this, tr(R.string.c_ingresa_una_cantidad_valida_de_noches), Toast.LENGTH_SHORT).show()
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

        // Guardar la firma confirmada (incluye línea, DNI y nombre del huésped)
        confirmedSignature?.let { sig ->
            try {
                val sigFile = File(filesDir, "signatures/sig_${newBookingId}.png")
                sigFile.parentFile?.mkdirs()
                java.io.FileOutputStream(sigFile).use { out -> sig.compress(Bitmap.CompressFormat.PNG, 100, out) }
            } catch (e: Exception) {
                Log.e("HotelCheckIn", "No se pudo guardar la firma: ${e.message}")
            }
        }

        val booking = HotelBookingEntity(
            id = newBookingId,
            roomId = targetRoomId,
            guestName = name,
            guestDoc = doc,
            guestPhone = phone,
            guestOrigin = if (origin.isNotEmpty()) origin else null,
            guestNationality = nationality,
            guestSex = sex,
            guestAge = age,
            guestBirthDate = scannedBirthDate,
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
                    Toast.makeText(this@HotelCheckInActivity, tr(R.string.c_esta_habitacion_ya_tiene_una_estancia), Toast.LENGTH_SHORT).show()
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
                com.gomezmart.app.util.AppSounds.play(this@HotelCheckInActivity, com.gomezmart.app.util.AppSounds.Sound.EXITO)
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
        // Con la firma confirmada los datos del huésped no se pueden cambiar
        if (confirmedSignature != null) return false
        var updated = false
        if (!name.isNullOrBlank()) {
            setFullNameSingleField(name.trim())
            updated = true
        }
        if (!doc.isNullOrBlank()) {
            binding.etGuestDoc.setText(doc.trim())
            updated = true
        }
        if (!phone.isNullOrBlank()) {
            setPhoneText(phone)
            updated = true
        }
        if (!origin.isNullOrBlank()) {
            binding.etGuestOrigin.setText(origin.trim(), false)
            updated = true
        }
        return updated
    }
}
