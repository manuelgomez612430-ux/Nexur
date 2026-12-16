package com.gomezmart.app

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.data.*
import com.gomezmart.app.databinding.ActivityLoanDetailsBinding
import com.gomezmart.app.databinding.ItemLoanInstallmentBinding
import com.gomezmart.app.databinding.ItemLoanPaymentBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.LoanPdfGenerator
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.gomezmart.app.util.tr

class LoanDetailsActivity : BaseActivity() {

    private lateinit var binding: ActivityLoanDetailsBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: InstallmentsAdapter
    private lateinit var paymentsAdapter: PaymentsAdapter
    private var currentLoan: LoanEntity? = null
    private var currentClient: LoanClientEntity? = null
    private var currentInstallments: List<LoanInstallmentEntity> = emptyList()
    // Origen de fondos leído de la tabla protegida (inmune a la sincronización)
    private var protectedFundingSource: Boolean? = null
    private var loadDataJob: Job? = null
    private var isNetworkAvailable = true
    private var lastUnsyncedCount = 0
    private var syncStatusText = "Sincronizado"

    private var selectedPaymentReceiptUri: Uri? = null
    private var paymentReceiptFile: File? = null
    private var currentPaymentReceiptCard: View? = null
    private var currentPaymentReceiptImage: ImageView? = null
    private var pendingPhoneEditText: EditText? = null

    private val pickPhoneContactLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val contactUri = result.data?.data ?: return@registerForActivityResult
            val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER)
            contentResolver.query(contactUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val number = cursor.getString(0)?.replace(" ", "")?.replace("-", "")?.trim() ?: ""
                    pendingPhoneEditText?.setText(number)
                    pendingPhoneEditText?.setSelection(number.length)
                }
            }
        }
    }

    // El selector del sistema da acceso solo al contacto elegido: no hace falta READ_CONTACTS.
    private fun launchPhoneContactPicker() {
        val intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
        try {
            pickPhoneContactLauncher.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, tr(R.string.c_no_hay_una_app_de_contactos), Toast.LENGTH_SHORT).show()
        }
    }

    private val pickPaymentReceiptLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedPaymentReceiptUri = uri
            currentPaymentReceiptCard?.visibility = View.VISIBLE
            currentPaymentReceiptImage?.let {
                Glide.with(this).load(uri).centerCrop().into(it)
            }
        }
    }

    private val takePaymentReceiptLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            paymentReceiptFile?.let { file ->
                selectedPaymentReceiptUri = Uri.fromFile(file)
                currentPaymentReceiptCard?.visibility = View.VISIBLE
                currentPaymentReceiptImage?.let {
                    Glide.with(this).load(file).centerCrop().into(it)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoanDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets de pantalla (Top para la barra de estado/cámara y Bottom para gestos/navegación)
        applyWindowInsets(binding.appBarLoanDetails, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.cardBottomMoneyActionsContainer, applyTop = false, applyBottom = true)

        val clientId = intent.getStringExtra("CLIENT_ID") ?: return finish()
        
        binding.toolbarLoanDetails.setNavigationOnClickListener { finish() }
        binding.btnDeleteClient.setOnClickListener { showDeleteClientConfirmation() }
        binding.btnShareLoanContract.setOnClickListener { showPdfOptionsDialog() }
        binding.btnLiquidateLoan.setOnClickListener { showSettlementDialog() }
        binding.btnEditClientInfo.setOnClickListener { showEditClientDialog() }
        binding.btnEditLoanTerms.setOnClickListener { showEditLoanTermsDialog() }
        binding.btnIncreaseDebt.setOnClickListener { showIncreaseDebtDialog() }
        binding.cardFundingSource.setOnClickListener { showFundingSourceDialog() }
        
        binding.btnQuickPaySingle.setOnClickListener { 
            currentInstallments.firstOrNull { it.status != "PAID" }?.let { showPaymentDialog(it) }
        }

        binding.btnCallClient.setOnClickListener {
            val client = currentClient ?: return@setOnClickListener
            if (client.phone.isBlank()) {
                showNoPhoneRegisteredDialog()
            } else {
                val intent = Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:${client.phone}"))
                startActivity(intent)
            }
        }

        binding.btnSendWhatsAppReminder.setOnClickListener {
            sendWhatsAppReminderFromDetails()
        }
        
        setupSyncIndicator()
        setupRecyclerView()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                database.loanDao().sanitizeAllLoans()
                if (database.loanDao().getDeletedInstallments().isNotEmpty()) {
                    SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                }
            } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
        }
        loadLoanData(clientId)
    }

    private fun showDeleteClientConfirmation() {
        val client = currentClient ?: return
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_cliente_3))
            .setMessage(tr(R.string.c_esta_accion_eliminara_a_y_todos, client.name))
            .setPositiveButton(tr(R.string.c_si_eliminar_todo)) { _, _ ->
                performClientDeletion(client.id)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun performClientDeletion(clientId: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // 1. Marcar como borrado localmente (Atómico)
                database.loanDao().deleteClientFully(clientId)

                // 2. Notificar a la nube (Eliminación real en Firestore)
                SyncManager(this@LoanDetailsActivity).deleteLoanClientFromCloud(clientId)
                SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()

                withContext(Dispatchers.Main) {
                    Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_cliente_eliminado_correctamente), Toast.LENGTH_SHORT).show()
                    finish() // Salir del detalle
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_error_al_eliminar_cliente), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupSyncIndicator() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                isNetworkAvailable = true
                runOnUiThread { updateSyncIconState() }
            }
            override fun onLost(network: android.net.Network) {
                isNetworkAvailable = false
                runOnUiThread { updateSyncIconState() }
            }
        }
        cm.registerDefaultNetworkCallback(networkCallback)

        lifecycleScope.launch {
            database.loanDao().getUnsyncedCount().collectLatest { count ->
                lastUnsyncedCount = count
                updateSyncIconState()
            }
        }

        binding.btnSyncIndicator.setOnClickListener {
            val networkStatus = if (isNetworkAvailable) "📡 Conectado" else "📵 Sin Internet"
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sincronizacion_de_cartera))
                .setMessage(tr(R.string.c_estado_red, syncStatusText, networkStatus))
                .setPositiveButton(tr(R.string.c_sincronizar_ahora)) { _, _ -> 
                    SyncManager(this).scheduleOfflineSync()
                }
                .setNegativeButton(tr(R.string.c_cerrar), null).show()
        }
    }

    private fun updateSyncIconState() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        val color: Int
        val iconRes: Int
        
        when {
            !isNetworkAvailable -> {
                syncStatusText = if (lastUnsyncedCount > 0) "Sin internet ($lastUnsyncedCount pendientes)" else tr(R.string.c_sin_conexion)
                color = android.graphics.Color.parseColor("#DC2626")
                iconRes = android.R.drawable.ic_menu_upload
            }
            lastUnsyncedCount > 0 -> {
                syncStatusText = "Hay $lastUnsyncedCount cambios pendientes"
                color = android.graphics.Color.parseColor("#3B82F6")
                iconRes = android.R.drawable.stat_notify_sync
            }
            else -> {
                syncStatusText = tr(R.string.c_datos_a_salvo_en_la_nube)
                color = android.graphics.Color.parseColor("#059669")
                iconRes = android.R.drawable.stat_sys_download_done
            }
        }

        binding.btnSyncIndicator.apply {
            setImageResource(iconRes)
            setColorFilter(color)
        }
    }

    private fun showIncreaseDebtDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_select_increase_type, null)
        val cardDirect = dialogView.findViewById<MaterialCardView>(R.id.cardOptionDirect)
        val cardStructured = dialogView.findViewById<MaterialCardView>(R.id.cardOptionStructured)
        val btnCancel = dialogView.findViewById<MaterialButton>(R.id.btnCancelIncreaseType)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        btnCancel.setOnClickListener { dialog.dismiss() }
        cardDirect.setOnClickListener {
            dialog.dismiss()
            showAumentoDirectoDialog()
        }
        cardStructured.setOnClickListener {
            dialog.dismiss()
            showNuevaDeudaEstructuradaDialog()
        }
        dialog.show()
    }

    private fun showAumentoDirectoDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_increase_debt, null)
        val etAmount = dialogView.findViewById<EditText>(R.id.etIncreaseAmount)
        (etAmount.parent.parent as? com.google.android.material.textfield.TextInputLayout)?.prefixText =
            com.gomezmart.app.util.CurrencyManager.getPrefix(this)
        val cardBusiness = dialogView.findViewById<MaterialCardView>(R.id.cardOptionBusinessInc)
        val rbBusiness = dialogView.findViewById<RadioButton>(R.id.rbOptionBusinessInc)
        val cardPersonal = dialogView.findViewById<MaterialCardView>(R.id.cardOptionPersonalInc)
        val rbPersonal = dialogView.findViewById<RadioButton>(R.id.rbOptionPersonalInc)

        var isPersonalSelected = protectedFundingSource ?: currentLoan?.isPersonal ?: false

        fun updateCardStyles() {
            if (isPersonalSelected) {
                cardPersonal.strokeWidth = 3
                cardPersonal.strokeColor = getColor(R.color.purple_600)
                cardPersonal.setCardBackgroundColor(getColor(R.color.purple_50))
                rbPersonal.isChecked = true

                cardBusiness.strokeWidth = 1
                cardBusiness.strokeColor = getColor(R.color.slate_200)
                cardBusiness.setCardBackgroundColor(getColor(R.color.white))
                rbBusiness.isChecked = false
            } else {
                cardBusiness.strokeWidth = 3
                cardBusiness.strokeColor = getColor(R.color.purple_600)
                cardBusiness.setCardBackgroundColor(getColor(R.color.purple_50))
                rbBusiness.isChecked = true

                cardPersonal.strokeWidth = 1
                cardPersonal.strokeColor = getColor(R.color.slate_200)
                cardPersonal.setCardBackgroundColor(getColor(R.color.white))
                rbPersonal.isChecked = false
            }
        }

        updateCardStyles()

        cardBusiness.setOnClickListener {
            isPersonalSelected = false
            updateCardStyles()
        }
        cardPersonal.setOnClickListener {
            isPersonalSelected = true
            updateCardStyles()
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton(tr(R.string.c_sumar)) { _, _ ->
                val amount = etAmount.text.toString().toDoubleOrNull() ?: 0.0
                if (amount > 0) performDebtIncrease(amount, 0.0, 1, System.currentTimeMillis() + (24 * 60 * 60 * 1000), isPersonalSelected)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showNuevaDeudaEstructuradaDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_loan_structured, null)
        val etAmount = dialogView.findViewById<EditText>(R.id.etStructuredAmount)
        (etAmount.parent.parent as? TextInputLayout)?.prefixText =
            com.gomezmart.app.util.CurrencyManager.getPrefix(this)
        val etInterest = dialogView.findViewById<EditText>(R.id.etStructuredInterest)
        val swInstallments = dialogView.findViewById<MaterialSwitch>(R.id.swEnableInstallments)
        val tilInstallments = dialogView.findViewById<TextInputLayout>(R.id.tilStructuredInstallments)
        val etInstallments = dialogView.findViewById<EditText>(R.id.etStructuredInstallments)
        val btnDate = dialogView.findViewById<MaterialButton>(R.id.btnStructuredDate)

        val cardBusiness = dialogView.findViewById<MaterialCardView>(R.id.cardBusinessStruct)
        val rbBusiness = dialogView.findViewById<RadioButton>(R.id.rbBusinessStruct)
        val cardPersonal = dialogView.findViewById<MaterialCardView>(R.id.cardPersonalStruct)
        val rbPersonal = dialogView.findViewById<RadioButton>(R.id.rbPersonalStruct)

        var isPersonalSelected = protectedFundingSource ?: currentLoan?.isPersonal ?: false

        fun updateCardStyles() {
            if (isPersonalSelected) {
                cardPersonal.strokeWidth = 3
                cardPersonal.strokeColor = getColor(R.color.purple_600)
                cardPersonal.setCardBackgroundColor(getColor(R.color.purple_50))
                rbPersonal.isChecked = true

                cardBusiness.strokeWidth = 1
                cardBusiness.strokeColor = getColor(R.color.slate_200)
                cardBusiness.setCardBackgroundColor(getColor(R.color.white))
                rbBusiness.isChecked = false
            } else {
                cardBusiness.strokeWidth = 3
                cardBusiness.strokeColor = getColor(R.color.purple_600)
                cardBusiness.setCardBackgroundColor(getColor(R.color.purple_50))
                rbBusiness.isChecked = true

                cardPersonal.strokeWidth = 1
                cardPersonal.strokeColor = getColor(R.color.slate_200)
                cardPersonal.setCardBackgroundColor(getColor(R.color.white))
                rbBusiness.isChecked = false
            }
        }

        updateCardStyles()

        cardBusiness.setOnClickListener {
            isPersonalSelected = false
            updateCardStyles()
        }
        cardPersonal.setOnClickListener {
            isPersonalSelected = true
            updateCardStyles()
        }

        swInstallments.setOnCheckedChangeListener { _, isChecked ->
            tilInstallments.visibility = if (isChecked) View.VISIBLE else View.GONE
        }
        
        var selectedDate = System.currentTimeMillis() + (24 * 60 * 60 * 1000)
        btnDate.text = "📅 " + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(selectedDate))
        
        btnDate.setOnClickListener {
            val cal = Calendar.getInstance().apply { timeInMillis = selectedDate }
            android.app.DatePickerDialog(this, { _, y, m, d ->
                cal.set(y, m, d, 23, 59, 59)
                selectedDate = cal.timeInMillis
                btnDate.text = "📅 " + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(cal.time)
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton(tr(R.string.c_crear)) { _, _ ->
                val amount = etAmount.text.toString().toDoubleOrNull() ?: 0.0
                val interest = etInterest.text.toString().toDoubleOrNull() ?: 0.0
                val installments = if (swInstallments.isChecked) {
                    etInstallments.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1
                } else {
                    1
                }
                if (amount > 0) lifecycleScope.launch { performDebtIncrease(amount, interest, installments, selectedDate, isPersonalSelected) }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun performDebtIncrease(amount: Double, interest: Double, installments: Int, startDate: Long, isPersonal: Boolean) {
        val client = currentClient ?: return
        val isSimple = interest == 0.0 && installments == 1
        
        lifecycleScope.launch(Dispatchers.IO) {
            val total = amount + (amount * (interest / 100))
            val activeLoans = database.loanDao().getLoansByClientSyncNoSuspend(client.id).filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
            val existingLoan = activeLoans.maxByOrNull { it.createdAt }
            var targetLoanId = ""

            val allAccounts = database.accountDao().getAllAccountsList().filter { !it.isDeleted }
            val targetOrigin = if (isPersonal) "PERSONAL" else "BUSINESS"
            val sourceAccount = allAccounts.firstOrNull { it.origin == targetOrigin && it.balance >= amount }
                ?: allAccounts.firstOrNull { it.origin == targetOrigin }
                ?: allAccounts.firstOrNull()
            val usedAccountId = sourceAccount?.id ?: ""
            val usedAccountName = sourceAccount?.name ?: ""

            database.runInTransaction {
                if (existingLoan != null) {
                    targetLoanId = existingLoan.id
                    val existingInsts = database.loanDao().getInstallmentsByLoanSyncNoSuspend(existingLoan.id)
                        .filter { !it.isDeleted }
                    val nextNum = (existingInsts.maxOfOrNull { it.installmentNumber } ?: 0) + 1
                    val merged = com.gomezmart.app.util.LoanDebtIncrease.merge(
                        existingLoan, activeInstallmentCount = existingInsts.size,
                        addedAmount = amount, addedTotal = total, addedInstallments = installments
                    )
                    // La deuda aumentada queda en el MISMO préstamo: se actualizan también la cantidad de
                    // cuotas, la frecuencia y la tasa efectiva. Antes solo se sumaban los montos y la
                    // limpieza automática (sanitizeAllLoans) borraba las cuotas nuevas por "sobrantes".
                    val updatedLoan = merged.copy(isPersonal = isPersonal, isSynced = false)
                    database.loanDao().updateLoanTransaction(updatedLoan)

                    activeLoans.filter { it.id != existingLoan.id }.forEach { old ->
                        database.loanDao().updateLoanTransaction(old.copy(status = "REFINANCED", isSynced = false))
                    }

                    val schedule = com.gomezmart.app.util.LoanScheduleCalculator.buildSchedule(
                        total = total,
                        installments = installments,
                        frequency = updatedLoan.frequency,
                        hasPaymentPlan = installments > 1,
                        hasDueDate = true,
                        firstDueDate = startDate,
                        skipSundays = false,
                        firstNumber = nextNum
                    ).map { s ->
                        LoanInstallmentEntity(
                            loanId = existingLoan.id,
                            installmentNumber = s.number,
                            amount = s.amount,
                            dueDate = s.dueDate,
                            isSynced = false
                        )
                    }
                    database.loanDao().insertInstallmentsTransaction(schedule)

                    database.loanDao().insertPaymentTransaction(LoanPaymentEntity(
                        loanId = existingLoan.id,
                        installmentId = null,
                        amount = amount,
                        type = 1, // AUMENTO
                        accountId = usedAccountId,
                        accountName = usedAccountName,
                        isSynced = false
                    ))
                } else {
                    targetLoanId = UUID.randomUUID().toString()
                    val newLoan = LoanEntity(
                        id = targetLoanId,
                        clientId = client.id,
                        amount = amount,
                        interestRate = interest,
                        totalToPay = total,
                        installmentsCount = installments,
                        frequency = if (installments > 1) "DAILY" else "NONE",
                        startDate = System.currentTimeMillis(),
                        isPersonal = isPersonal,
                        isSynced = false
                    )
                    database.loanDao().insertLoanTransaction(newLoan)
                    
                    // Cuotas redondeadas a céntimos (la última absorbe la diferencia).
                    val schedule = com.gomezmart.app.util.LoanScheduleCalculator.buildSchedule(
                        total = total,
                        installments = installments,
                        frequency = newLoan.frequency,
                        hasPaymentPlan = installments > 1,
                        hasDueDate = true,
                        firstDueDate = startDate,
                        skipSundays = false
                    ).map { s ->
                        LoanInstallmentEntity(
                            loanId = targetLoanId,
                            installmentNumber = s.number,
                            amount = s.amount,
                            dueDate = s.dueDate,
                            isSynced = false
                        )
                    }
                    database.loanDao().insertInstallmentsTransaction(schedule)
                    
                    database.loanDao().insertPaymentTransaction(LoanPaymentEntity(
                        loanId = targetLoanId,
                        installmentId = null,
                        amount = amount,
                        type = 1, // AUMENTO
                        accountId = usedAccountId,
                        accountName = usedAccountName,
                        isSynced = false
                    ))
                }
            }

            // Descontar el aumento de la cuenta de origen si existe
            if (sourceAccount != null) {
                try {
                    val updatedAcc = sourceAccount.copy(
                        balance = (sourceAccount.balance - amount).coerceAtLeast(0.0),
                        updatedAt = System.currentTimeMillis(),
                        isSynced = false
                    )
                    database.accountDao().update(updatedAcc)
                } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
            }

            if (targetLoanId.isNotEmpty()) {
                database.loanDao().insertFundingSource(
                    LoanFundingSourceEntity(
                        loanId = targetLoanId,
                        isPersonal = isPersonal,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            
            SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
            withContext(Dispatchers.Main) {
                val msg = if (isSimple) "Deuda aumentada OK" else "Nueva deuda estructurada creada correctamente ✅"
                Toast.makeText(this@LoanDetailsActivity, msg, Toast.LENGTH_SHORT).show()
                loadLoanData(client.id)
            }
        }
    }

    private fun showEditClientDialog() {
        val client = currentClient ?: return
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_client, null)
        val etName = dialogView.findViewById<EditText>(R.id.etEditClientName)
        val etPhone = dialogView.findViewById<EditText>(R.id.etEditClientPhone)
        val etDoc = dialogView.findViewById<EditText>(R.id.etEditClientDoc)
        val etAddress = dialogView.findViewById<EditText>(R.id.etEditClientAddress)
        val btnCancel = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnCancelEditClient)
        val btnSave = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSaveEditClient)

        etName.setText(client.name)
        etPhone.setText(client.phone)
        etDoc.setText(client.doc)
        etAddress.setText(client.address)

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnSave.setOnClickListener {
            lifecycleScope.launch {
                val updated = client.copy(
                    name = etName.text.toString().trim(),
                    phone = etPhone.text.toString().trim(),
                    doc = etDoc.text.toString().trim(),
                    address = etAddress.text.toString().trim()
                )
                database.loanDao().updateClient(updated)

                // REGISTRAR EN HISTORIAL DE MOVIMIENTOS
                val clientLog = MovementLogEntity(
                    type = "CLIENT_UPDATED",
                    title = "Cliente Actualizado",
                    description = tr(R.string.c_datos_actualizados_de, updated.name),
                    value = "",
                    colorHex = "#3B82F6",
                    iconRes = android.R.drawable.ic_menu_edit
                )
                database.movementLogDao().insert(clientLog)
                SyncManager(this@LoanDetailsActivity).syncLogToCloud(clientLog)

                SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_informacion_actualizada), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showEditLoanTermsDialog() {
        val loan = currentLoan ?: return
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_loan_terms, null)
        
        val etAmount = dialogView.findViewById<EditText>(R.id.etEditLoanAmount)
        (etAmount.parent.parent as? TextInputLayout)?.prefixText =
            com.gomezmart.app.util.CurrencyManager.getPrefix(this)
        val etInterest = dialogView.findViewById<EditText>(R.id.etEditInterestRate)
        val etInstallments = dialogView.findViewById<EditText>(R.id.etEditInstallmentsCount)
        val tvInstallmentsExplanation = dialogView.findViewById<TextView>(R.id.tvInstallmentsExplanation)
        val tvTotalSummary = dialogView.findViewById<TextView>(R.id.tvEditTotalToPaySummary)
        val tvQuotaSummary = dialogView.findViewById<TextView>(R.id.tvEditQuotaAmountSummary)

        val togglePlan = dialogView.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.toggleEditPlan)
        val btnStartDate = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnEditStartDate)
        val btnDueDate = dialogView.findViewById<MaterialButton>(R.id.btnEditDueDate)
        val btnRemoveDueDate = dialogView.findViewById<MaterialButton>(R.id.btnRemoveDueDate)
        val etLateFeePercent = dialogView.findViewById<EditText>(R.id.etEditLateFeePercent)
        val etLateFeeAmountAuto = dialogView.findViewById<EditText>(R.id.etEditLateFeeAmountAuto)
        (etLateFeeAmountAuto.parent.parent as? TextInputLayout)?.prefixText =
            com.gomezmart.app.util.CurrencyManager.getPrefix(this)
        val etGraceDays = dialogView.findViewById<EditText>(R.id.etEditGraceDays)
        val btnReschedule = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDialogRescheduleDates)
        val btnCancel = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDialogCancelTerms)
        val btnSave = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDialogSaveTerms)

        etAmount.setText(CurrencyManager.formatNumber(loan.amount))
        etInterest.setText(String.format(Locale.US, "%.1f", loan.interestRate))

        if (loan.installmentsCount <= 1 || loan.frequency == "NONE") {
            etInstallments.setText("0")
            togglePlan.check(R.id.btnEditFreqNone)
        } else {
            etInstallments.setText(loan.installmentsCount.toString())
            val planButtonId = when(loan.frequency) {
                "WEEKLY" -> R.id.btnEditFreqWeekly
                "MONTHLY" -> R.id.btnEditFreqMonthly
                else -> R.id.btnEditFreqDaily
            }
            togglePlan.check(planButtonId)
        }

        var tempStartDate = if (loan.startDate > 0L) loan.startDate else System.currentTimeMillis()
        var hasStartDateSet = loan.startDate > 0L

        val firstUnpaidInst = currentInstallments.firstOrNull { it.status != "PAID" }
        var tempDueDate = firstUnpaidInst?.dueDate ?: 0L
        var hasDueDateSet = tempDueDate > 0L

        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

        fun updateDateButtonsText(isSinglePayment: Boolean) {
            btnStartDate.text = if (hasStartDateSet) {
                tr(R.string.c_cambiar_fecha_de_inicio, sdf.format(Date(tempStartDate)))
            } else {
                tr(R.string.c_agregar_fecha_de_inicio)
            }

            val labelPrefix = if (isSinglePayment) tr(R.string.c_fecha_de_cobro_pago_unico) else tr(R.string.c_fecha_de_cobro_1_cuota)

            if (hasDueDateSet && tempDueDate > 0L) {
                btnDueDate.text = "$labelPrefix: ${sdf.format(Date(tempDueDate))}"
                btnRemoveDueDate.visibility = View.VISIBLE
            } else {
                btnDueDate.text = labelPrefix
                btnRemoveDueDate.visibility = View.GONE
            }
        }

        fun recalculateSummary() {
            val amount = etAmount.text.toString().toDoubleOrNull() ?: 0.0
            val interest = etInterest.text.toString().toDoubleOrNull() ?: 0.0
            val rawCount = etInstallments.text.toString().toIntOrNull() ?: 0
            val selectedFreqId = togglePlan.checkedButtonId

            val isSinglePayment = (selectedFreqId == R.id.btnEditFreqNone) || rawCount <= 1
            val count = if (isSinglePayment) 1 else rawCount

            val totalToPay = amount + (amount * (interest / 100.0))
            val quotaAmount = if (count > 0) totalToPay / count else totalToPay

            tvTotalSummary.text = tr(R.string.c_total_a_pagar, CurrencyManager.format(totalToPay, this))
            
            if (isSinglePayment) {
                tvQuotaSummary.text = tr(R.string.c_pago_unico, CurrencyManager.format(totalToPay, this))
                tvInstallmentsExplanation.text = tr(R.string.c_pago_unico_se_cobrara_la_totalidad)
                btnReschedule.visibility = View.GONE
            } else {
                tvQuotaSummary.text = tr(R.string.c_monto_por_cuota_x, count, CurrencyManager.format(quotaAmount, this))
                tvInstallmentsExplanation.text = tr(R.string.c_estructurado_en_cuotas_de, count, CurrencyManager.format(quotaAmount, this))
                btnReschedule.visibility = View.VISIBLE
            }

            updateDateButtonsText(isSinglePayment)
        }

        togglePlan.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                if (checkedId == R.id.btnEditFreqNone) {
                    if (etInstallments.text.toString() != "0") {
                        etInstallments.setText("0")
                    }
                } else {
                    val currentVal = etInstallments.text.toString().toIntOrNull() ?: 0
                    if (currentVal <= 1) {
                        etInstallments.setText("24")
                    }
                }
                recalculateSummary()
            }
        }

        val summaryWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                recalculateSummary()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        val installmentsWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val inputCount = s.toString().toIntOrNull() ?: 0
                if (inputCount > 1 && togglePlan.checkedButtonId == R.id.btnEditFreqNone) {
                    togglePlan.check(R.id.btnEditFreqDaily)
                } else if (inputCount <= 1 && togglePlan.checkedButtonId != R.id.btnEditFreqNone) {
                    togglePlan.check(R.id.btnEditFreqNone)
                }
                recalculateSummary()
            }
            override fun afterTextChanged(s: Editable?) {}
        }

        etAmount.addTextChangedListener(summaryWatcher)
        etInterest.addTextChangedListener(summaryWatcher)
        etInstallments.addTextChangedListener(installmentsWatcher)
        recalculateSummary()

        btnRemoveDueDate.setOnClickListener {
            tempDueDate = 0L
            hasDueDateSet = false
            val rawCount = etInstallments.text.toString().toIntOrNull() ?: 0
            val isSingle = (togglePlan.checkedButtonId == R.id.btnEditFreqNone) || rawCount <= 1
            updateDateButtonsText(isSingle)
        }

        val quotaBase = if (loan.installmentsCount > 0) loan.totalToPay / loan.installmentsCount else loan.totalToPay
        etGraceDays.setText(loan.graceDays.toString())

        val currentPercent = if (quotaBase > 0) (loan.lateFeeAmount / quotaBase) * 100 else 0.0
        if (currentPercent > 0) {
            etLateFeePercent.setText(String.format(Locale.US, "%.1f", currentPercent))
        } else {
            etLateFeePercent.setText("")
        }
        etLateFeeAmountAuto.setText(CurrencyManager.formatNumber(loan.lateFeeAmount))

        etLateFeePercent.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val percent = s.toString().toDoubleOrNull() ?: 0.0
                val calculatedAmount = quotaBase * (percent / 100)
                etLateFeeAmountAuto.setText(CurrencyManager.formatNumber(calculatedAmount))
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnStartDate.setOnClickListener {
            val cal = Calendar.getInstance().apply { timeInMillis = tempStartDate }
            DatePickerDialog(this, { _, y, m, d ->
                cal.set(y, m, d, 23, 59, 59)
                tempStartDate = cal.timeInMillis
                hasStartDateSet = true
                val rawCount = etInstallments.text.toString().toIntOrNull() ?: 0
                val isSingle = (togglePlan.checkedButtonId == R.id.btnEditFreqNone) || rawCount <= 1
                updateDateButtonsText(isSingle)
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }

        btnDueDate.setOnClickListener {
            val baseTime = if (hasDueDateSet) tempDueDate else (tempStartDate + 24 * 60 * 60 * 1000)
            val cal = Calendar.getInstance().apply { timeInMillis = baseTime }
            DatePickerDialog(this, { _, y, m, d ->
                cal.set(y, m, d, 23, 59, 59)
                tempDueDate = cal.timeInMillis
                hasDueDateSet = true
                val rawCount = etInstallments.text.toString().toIntOrNull() ?: 0
                val isSingle = (togglePlan.checkedButtonId == R.id.btnEditFreqNone) || rawCount <= 1
                updateDateButtonsText(isSingle)
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        
        btnReschedule.setOnClickListener { dialog.dismiss(); showRescheduleDialog() }
        btnCancel.setOnClickListener { dialog.dismiss() }
        
        btnSave.setOnClickListener {
            val rawCount = etInstallments.text.toString().toIntOrNull() ?: 0
            val selectedFreqId = togglePlan.checkedButtonId
            val isSinglePayment = (selectedFreqId == R.id.btnEditFreqNone) || rawCount <= 1

            val newFreq = if (isSinglePayment) "NONE" else when(selectedFreqId) {
                R.id.btnEditFreqWeekly -> "WEEKLY"
                R.id.btnEditFreqMonthly -> "MONTHLY"
                else -> "DAILY"
            }
            val newInstallmentsCount = if (isSinglePayment) 0 else rawCount.coerceAtLeast(1)

            val newAmount = etAmount.text.toString().toDoubleOrNull() ?: loan.amount
            val newInterestRate = etInterest.text.toString().toDoubleOrNull() ?: loan.interestRate
            val newTotalToPay = newAmount + (newAmount * (newInterestRate / 100.0))
            val newLateFee = etLateFeeAmountAuto.text.toString().toDoubleOrNull() ?: loan.lateFeeAmount
            val newGraceDays = etGraceDays.text.toString().toIntOrNull() ?: loan.graceDays

            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    database.runInTransaction {
                        val payments = database.loanDao().getPaymentsByLoanTransaction(loan.id)
                            .filter { !it.isDeleted && it.type != 1 }
                        val totalPaid = payments.sumOf { it.amount }

                        // Marcar como eliminadas (soft-delete) todas las cuotas anteriores para que
                        // también se eliminen en Firestore y no reaparezcan al sincronizar.
                        database.loanDao().softDeleteAllInstallmentsTransaction(loan.id)

                        val newSchedule = mutableListOf<LoanInstallmentEntity>()
                        val effectiveDueDate = if (hasDueDateSet && tempDueDate > 0L) tempDueDate else 0L

                        if (isSinglePayment) {
                            val paidClamped = totalPaid.coerceIn(0.0, newTotalToPay)
                            val singleStatus = when {
                                paidClamped >= newTotalToPay - 0.01 -> "PAID"
                                paidClamped > 0.0 -> "PARTIAL"
                                else -> "PENDING"
                            }
                            newSchedule.add(
                                LoanInstallmentEntity(
                                    loanId = loan.id,
                                    installmentNumber = 1,
                                    amount = newTotalToPay,
                                    amountPaid = paidClamped,
                                    status = singleStatus,
                                    dueDate = effectiveDueDate,
                                    isSynced = false
                                )
                            )
                        } else {
                            val totalCount = newInstallmentsCount.coerceAtLeast(2)
                            val baseQuota = newTotalToPay / totalCount
                            val cal = Calendar.getInstance().apply {
                                timeInMillis = if (effectiveDueDate > 0L) effectiveDueDate else (if (hasStartDateSet) tempStartDate else System.currentTimeMillis())
                            }
                            cal.set(Calendar.HOUR_OF_DAY, 23)
                            cal.set(Calendar.MINUTE, 59)
                            cal.set(Calendar.SECOND, 59)
                            cal.set(Calendar.MILLISECOND, 999)

                            var remainingPaidToDistribute = totalPaid
                            for (i in 1..totalCount) {
                                if (i > 1) {
                                    when (newFreq) {
                                        "DAILY" -> cal.add(Calendar.DAY_OF_YEAR, 1)
                                        "WEEKLY" -> cal.add(Calendar.WEEK_OF_YEAR, 1)
                                        "MONTHLY" -> cal.add(Calendar.MONTH, 1)
                                    }
                                }
                                val quotaAmount = if (i == totalCount) {
                                    newTotalToPay - baseQuota * (totalCount - 1)
                                } else {
                                    baseQuota
                                }
                                val paidForInst = Math.min(quotaAmount, remainingPaidToDistribute.coerceAtLeast(0.0))
                                remainingPaidToDistribute -= paidForInst
                                val instStatus = when {
                                    paidForInst >= quotaAmount - 0.01 -> "PAID"
                                    paidForInst > 0.0 -> "PARTIAL"
                                    else -> "PENDING"
                                }
                                newSchedule.add(
                                    LoanInstallmentEntity(
                                        loanId = loan.id,
                                        installmentNumber = i,
                                        amount = quotaAmount,
                                        amountPaid = paidForInst,
                                        status = instStatus,
                                        dueDate = if (effectiveDueDate > 0L) cal.timeInMillis else 0L,
                                        isSynced = false
                                    )
                                )
                            }
                        }

                        val now = System.currentTimeMillis()
                        val hasOverdue = newSchedule.any { it.status != "PAID" && it.dueDate > 0L && it.dueDate < now }
                        val updatedStatus = when {
                            totalPaid >= newTotalToPay - 0.01 -> "PAID"
                            hasOverdue -> "OVERDUE"
                            else -> "ACTIVE"
                        }

                        val updatedLoan = loan.copy(
                            amount = newAmount,
                            interestRate = newInterestRate,
                            totalToPay = newTotalToPay,
                            installmentsCount = newInstallmentsCount,
                            frequency = newFreq,
                            status = updatedStatus,
                            startDate = if (hasStartDateSet) tempStartDate else loan.startDate,
                            lateFeeAmount = newLateFee,
                            graceDays = newGraceDays,
                            isSynced = false
                        )

                        database.loanDao().updateLoanTransaction(updatedLoan)
                        if (newSchedule.isNotEmpty()) {
                            database.loanDao().insertInstallmentsTransaction(newSchedule)
                        }
                    }

                    SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_prestamo_y_cuotas_actualizados), Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                        loadLoanData(loan.clientId)
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_error_al_actualizar_el_prestamo), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showRescheduleDialog() {
        val pendingInstallments = currentInstallments.filter { it.status != "PAID" }
        if (pendingInstallments.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_hay_cuotas_pendientes_para_reprograma), Toast.LENGTH_SHORT).show()
            return
        }
        val installmentNumbers = pendingInstallments.map { "Cuota #${it.installmentNumber} - Actual: ${SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(it.dueDate))}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_seleccione_cuota_a_reprogramar))
            .setItems(installmentNumbers) { _, which ->
                val target = pendingInstallments[which]
                val cal = Calendar.getInstance().apply { timeInMillis = target.dueDate }
                android.app.DatePickerDialog(this, { _, y, m, d ->
                    lifecycleScope.launch {
                        val newDateCal = Calendar.getInstance()
                        newDateCal.set(y, m, d, 23, 59, 59)
                        newDateCal.set(Calendar.MILLISECOND, 999)
                        database.loanDao().updateInstallment(target.copy(dueDate = newDateCal.timeInMillis))
                        SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                        Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_fecha_actualizada), Toast.LENGTH_SHORT).show()
                    }
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
            }
            .show()
    }

    private fun setupRecyclerView() {
        adapter = InstallmentsAdapter { installment -> showPaymentDialog(installment) }
        paymentsAdapter = PaymentsAdapter()
        binding.rvInstallments.layoutManager = LinearLayoutManager(this)
        binding.rvInstallments.adapter = adapter
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        if (ev?.action == android.view.MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is EditText) {
                val outRect = android.graphics.Rect()
                v.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    v.clearFocus()
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun loadLoanData(clientId: String) {
        loadDataJob?.cancel()
        loadDataJob = lifecycleScope.launch {
            // Escuchar el cliente
            launch {
                database.loanDao().getClientByIdFlow(clientId).collectLatest { client ->
                    currentClient = client
                    if (!::binding.isInitialized) return@collectLatest
                    binding.tvDetailClientName.text = client?.name ?: "Cargando..."
                    binding.tvDetailClientAddress.text = "📍 " + (client?.address ?: "")
                    binding.tvDetailClientAddress.visibility = if (client?.address.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
            }

            // Escuchar la deuda total
            launch {
                database.loanDao().getTotalDebtByClientFlow(clientId).collectLatest { balance ->
                    if (!::binding.isInitialized) return@collectLatest
                    binding.tvDetailPendingBalance.text = CurrencyManager.format(balance ?: 0.0, this@LoanDetailsActivity)
                }
            }

            // Escuchar los préstamos y cuotas para el listado
            database.loanDao().getLoansByClient(clientId).collectLatest { loans ->
                withContext(Dispatchers.IO) {
                    val activeLoans = loans.filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
                    val loan = activeLoans.maxByOrNull { it.createdAt } ?: loans.firstOrNull()
                    currentLoan = loan

                    // El origen de fondos se lee de la tabla PROTEGIDA (no la nube)
                    protectedFundingSource = loan?.let {
                        database.loanDao().getFundingSource(it.id)?.isPersonal ?: it.isPersonal
                    }

                    // Consolidar préstamos activos duplicados por error
                    if (activeLoans.size > 1 && loan != null) {
                        activeLoans.filter { it.id != loan.id }.forEach { oldLoan ->
                            database.loanDao().updateLoanSync(oldLoan.copy(status = "REFINANCED", isSynced = false))
                        }
                    }

                    var hasAnyOverdue = false
                    val now = System.currentTimeMillis()
                    val installments = if (loan != null) database.loanDao().getInstallmentsByLoanSync(loan.id) else emptyList()
                    val loanPayments = if (loan != null) database.loanDao().getPaymentsByLoanSync(loan.id) else emptyList()
                    val totalAumentos = loanPayments.filter { !it.isDeleted && it.type == 1 }.sumOf { it.amount }
                    
                    if (installments.any { it.status != "PAID" && it.dueDate > 0L && it.dueDate < now }) {
                        hasAnyOverdue = true
                    }
                    
                    val sortedInstallments = installments.sortedBy { it.dueDate }

                    withContext(Dispatchers.Main) {
                        if (!::binding.isInitialized) return@withContext
                        
                        val initialCapital = loan?.amount ?: 0.0
                        val totalToPay = loan?.totalToPay ?: 0.0
                        val rate = loan?.interestRate ?: 0.0
                        val originalCapital = (initialCapital - totalAumentos).coerceAtLeast(0.0)

                        if (rate > 0.0 && totalToPay > initialCapital) {
                            binding.tvDetailCapitalLent.text = tr(R.string.c_capital_prestado, CurrencyManager.format(initialCapital, this@LoanDetailsActivity))
                            binding.tvDetailTotalToPay.visibility = View.VISIBLE
                            binding.tvDetailTotalToPay.text = tr(R.string.c_deuda_total_con_interes, CurrencyManager.format(totalToPay, this@LoanDetailsActivity))
                            if (totalAumentos > 0) {
                                binding.tvDetailInterestInfo.text = tr(R.string.c_base_inicial_aumentos_interes, CurrencyManager.format(originalCapital, this@LoanDetailsActivity), CurrencyManager.format(totalAumentos, this@LoanDetailsActivity), String.format(Locale.US, "%.1f", rate))
                            } else {
                                binding.tvDetailInterestInfo.text = tr(R.string.c_se_aplico_el_de_interes_para, String.format(Locale.US, "%.1f", rate))
                            }
                        } else {
                            binding.tvDetailCapitalLent.text = tr(R.string.c_dinero_prestado_2, CurrencyManager.format(initialCapital, this@LoanDetailsActivity))
                            binding.tvDetailTotalToPay.visibility = View.GONE
                            if (totalAumentos > 0) {
                                binding.tvDetailInterestInfo.text = tr(R.string.c_base_inicial_aumentos, CurrencyManager.format(originalCapital, this@LoanDetailsActivity), CurrencyManager.format(totalAumentos, this@LoanDetailsActivity))
                            } else {
                                binding.tvDetailInterestInfo.text = tr(R.string.c_no_se_aplico_interes_para_este)
                            }
                        }

                        // --- FECHAS SEPARADAS Y ESTADO DE MORA (2 COLUMNAS REDISEÑADAS) ---
                        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
                        
                        // 1. Fecha de Registro en App
                        val regDate = if ((loan?.createdAt ?: 0L) > 0L) loan?.createdAt ?: 0L else (loan?.startDate ?: 0L)
                        val regDateStr = if (regDate > 0L) sdf.format(Date(regDate)) else "Reciente"
                        binding.tvDetailRegisterDate.text = regDateStr

                        // 2. Fecha de Inicio del Préstamo
                        val startDate = loan?.startDate ?: 0L
                        val startDateStr = if (startDate > 0L) sdf.format(Date(startDate)) else "Reciente"
                        binding.tvDetailStartDate.text = startDateStr

                        // Si registro en app coincide con inicio de crédito, mostrar únicamente registro en app centrado
                        val sameDates = regDateStr == startDateStr
                        binding.layoutDetailStartDate.visibility = if (sameDates) View.GONE else View.VISIBLE
                        binding.layoutDetailRegisterDate.gravity = if (sameDates) android.view.Gravity.CENTER_HORIZONTAL else android.view.Gravity.START

                        // 3. Fecha de Cobro
                        val firstUnpaid = sortedInstallments.firstOrNull { it.status != "PAID" }
                        val dueDate = firstUnpaid?.dueDate ?: 0L
                        binding.tvDetailDueDate.text = if (dueDate > 0L) sdf.format(Date(dueDate)) else tr(R.string.c_sin_fecha_limite)

                        // 4. Estado de Mora en la pastilla/pill
                        val daysOld = if (startDate > 0L) ((now - startDate) / (1000 * 60 * 60 * 24)).coerceAtLeast(0L) else 0L

                        if (dueDate > 0L && now > dueDate && firstUnpaid != null) {
                            val daysLate = ((now - dueDate) / (1000 * 60 * 60 * 24)).coerceAtLeast(1L)
                            binding.tvDetailMoraStatus.text = tr(R.string.c_con_mora_d, daysLate)
                            binding.tvDetailMoraStatus.setTextColor(getColor(R.color.red_600))
                            binding.tvDetailMoraStatus.backgroundTintList = ColorStateList.valueOf(getColor(R.color.red_50))
                        } else if (hasAnyOverdue || loan?.status == "OVERDUE") {
                            val ageText = if (daysOld > 0L) "hace $daysOld d" else "hoy"
                            binding.tvDetailMoraStatus.text = tr(R.string.c_con_mora_2, ageText)
                            binding.tvDetailMoraStatus.setTextColor(getColor(R.color.red_600))
                            binding.tvDetailMoraStatus.backgroundTintList = ColorStateList.valueOf(getColor(R.color.red_50))
                        } else {
                            binding.tvDetailMoraStatus.text = tr(R.string.c_al_dia_2)
                            binding.tvDetailMoraStatus.setTextColor(getColor(R.color.emerald_600))
                            binding.tvDetailMoraStatus.backgroundTintList = ColorStateList.valueOf(getColor(R.color.purple_50))
                        }

                        // --- ORIGEN DE FONDOS ---
                        val isPersonal = protectedFundingSource ?: (loan?.isPersonal == true)
                        if (isPersonal) {
                            binding.tvFundingSourceIcon.text = "👤"
                            binding.tvFundingSourceTitle.text = tr(R.string.c_origen_capital_personal)
                            binding.tvFundingSourceDesc.text = tr(R.string.c_financiado_con_dinero_propio_fuera_del)
                        } else {
                            binding.tvFundingSourceIcon.text = "💼"
                            binding.tvFundingSourceTitle.text = tr(R.string.c_origen_presupuesto_del_negocio)
                            binding.tvFundingSourceDesc.text = tr(R.string.c_financiado_con_capital_oficial_del_negoc)
                        }

                        if (hasAnyOverdue) {
                            binding.cardPendingBalanceContainer.setCardBackgroundColor(getColor(R.color.red_600))
                            binding.tvPendingBalanceLabel.setTextColor(getColor(R.color.white))
                            binding.tvDetailPendingBalance.setTextColor(getColor(R.color.white))
                        } else {
                            binding.cardPendingBalanceContainer.setCardBackgroundColor(getColor(R.color.emerald_50))
                            binding.tvPendingBalanceLabel.setTextColor(getColor(R.color.emerald_600))
                            binding.tvDetailPendingBalance.setTextColor(getColor(R.color.emerald_700))
                        }

                        currentInstallments = sortedInstallments
                        loan?.let { l ->
                            // Mostrar u ocultar garantía
                            binding.tvLabelCollateral.visibility = if (l.collateralDescription.isNullOrEmpty() && l.collateralPhotoPath.isNullOrEmpty()) View.GONE else View.VISIBLE
                            binding.cardCollateralDisplay.visibility = if (l.collateralDescription.isNullOrEmpty() && l.collateralPhotoPath.isNullOrEmpty()) View.GONE else View.VISIBLE
                            binding.tvCollateralDescDetail.text = l.collateralDescription ?: ""
                            
                            if (!l.collateralPhotoPath.isNullOrEmpty()) {
                                val file = File(l.collateralPhotoPath)
                                if (file.exists()) {
                                    Glide.with(this@LoanDetailsActivity).load(file).into(binding.ivCollateralPreview)
                                    binding.ivCollateralPreview.visibility = View.VISIBLE
                                } else {
                                    binding.ivCollateralPreview.visibility = View.GONE
                                }
                            } else {
                                binding.ivCollateralPreview.visibility = View.GONE
                            }

                            // ESCUCHAR TODOS LOS PAGOS Y PRÉSTAMOS DEL CLIENTE PARA EL HISTORIAL UNIFICADO
                            lifecycleScope.launch(Dispatchers.IO) {
                                kotlinx.coroutines.flow.combine(
                                    database.loanDao().getAllPaymentsByClientFlow(clientId),
                                    database.loanDao().getLoansByClient(clientId)
                                ) { payments, loans ->
                                    groupPayments(payments, loans)
                                }.collectLatest { historyRows ->
                                    withContext(Dispatchers.Main) {
                                        if (::binding.isInitialized) {
                                            paymentsAdapter.submitList(historyRows)
                                        }
                                    }
                                }
                            }

                            val allAreSingle = activeLoans.all { it.frequency == "NONE" || it.installmentsCount == 1 }
                            if (allAreSingle) {
                                binding.tvLabelInstallments.text = tr(R.string.c_historial_de_actividad)
                                binding.cardQuickPayContainer.visibility = if (activeLoans.any { it.status != "PAID" }) View.VISIBLE else View.GONE
                                binding.rvInstallments.adapter = paymentsAdapter
                            } else {
                                binding.tvLabelInstallments.text = tr(R.string.c_estado_de_cuotas_unificado)
                                binding.cardQuickPayContainer.visibility = if (sortedInstallments.any { it.status != "PAID" }) View.VISIBLE else View.GONE
                                binding.rvInstallments.adapter = adapter
                                adapter.submitList(sortedInstallments)
                            }

                            // Lógica de Garantía
                            if (!l.collateralDescription.isNullOrEmpty() || !l.collateralPhotoPath.isNullOrEmpty()) {
                                binding.tvLabelCollateral.visibility = View.VISIBLE
                                binding.cardCollateralDisplay.visibility = View.VISIBLE
                                binding.tvCollateralDescDetail.text = l.collateralDescription ?: tr(R.string.c_sin_descripcion)
                                if (!l.collateralPhotoPath.isNullOrEmpty()) {
                                    binding.ivCollateralPreview.visibility = View.VISIBLE
                                    Glide.with(this@LoanDetailsActivity).load(File(l.collateralPhotoPath)).into(binding.ivCollateralPreview)
                                } else {
                                    binding.ivCollateralPreview.visibility = View.GONE
                                }
                            } else {
                                binding.tvLabelCollateral.visibility = View.GONE
                                binding.cardCollateralDisplay.visibility = View.GONE
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showNoPhoneRegisteredDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_sin_numero_registrado))
            .setMessage(tr(R.string.c_no_hay_un_numero_de_telefono))
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .setPositiveButton(tr(R.string.c_agregar_numero)) { _, _ ->
                showAddPhoneDialog()
            }
            .show()
    }

    private fun showAddPhoneDialog() {
        val client = currentClient ?: return
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_client_phone, null)
        val etPhone = dialogView.findViewById<EditText>(R.id.etAddClientPhone)
        val btnPickContacts = dialogView.findViewById<MaterialButton>(R.id.btnPickPhoneFromContacts)
        val btnCancel = dialogView.findViewById<MaterialButton>(R.id.btnCancelAddPhone)
        val btnConfirm = dialogView.findViewById<MaterialButton>(R.id.btnConfirmAddPhone)

        pendingPhoneEditText = etPhone

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setOnDismissListener {
            if (pendingPhoneEditText === etPhone) {
                pendingPhoneEditText = null
            }
        }

        btnPickContacts.setOnClickListener { launchPhoneContactPicker() }

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        btnConfirm.setOnClickListener {
            val newPhone = etPhone.text.toString().trim()
            if (newPhone.isEmpty()) {
                Toast.makeText(this, tr(R.string.c_por_favor_escribe_o_selecciona_un), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            lifecycleScope.launch {
                val updated = client.copy(phone = newPhone, isSynced = false)
                database.loanDao().updateClient(updated)
                currentClient = updated

                val clientLog = MovementLogEntity(
                    type = "CLIENT_UPDATED",
                    title = tr(R.string.c_telefono_registrado),
                    description = tr(R.string.c_se_registro_el_numero_de, updated.name),
                    value = newPhone,
                    colorHex = "#3B82F6",
                    iconRes = android.R.drawable.ic_menu_call
                )
                database.movementLogDao().insert(clientLog)
                SyncManager(this@LoanDetailsActivity).syncLogToCloud(clientLog)
                SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()

                Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_numero_guardado_correctamente), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun sendWhatsAppReminderFromDetails() {
        val client = currentClient ?: return
        if (client.phone.isBlank()) {
            showNoPhoneRegisteredDialog()
            return
        }

        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "LOANS") ?: "LOANS"
        
        val ownerName = prefs.getString("${businessType}_owner_name", "")?.takeIf { it.isNotBlank() }
            ?: prefs.getString("business_owner_name", "")?.takeIf { it.isNotBlank() }
            ?: FirebaseAuth.getInstance().currentUser?.displayName?.takeIf { it.isNotBlank() }
            ?: ""

        val systemName = prefs.getString("${businessType}_name", "")?.takeIf { it.isNotBlank() }
            ?: prefs.getString("business_name", "")?.takeIf { it.isNotBlank() }
            ?: ""
        
        val senderLabel = when {
            ownerName.isNotEmpty() -> ownerName
            systemName.isNotEmpty() -> systemName
            else -> "tu gestor"
        }

        val isCollabMode = prefs.getBoolean("is_collaborator_mode", false)
        val writeVerb = if (isCollabMode) "Te escribimos" else "Te escribo"
        val thanksVerb = if (isCollabMode) "Agradecemos" else "Agradezco"
        val requestVerb = if (isCollabMode) "Te pedimos" else "Te pido"

        val loan = currentLoan
        val pendingInstallments = currentInstallments.filter { it.status != "PAID" }
        val totalPendingDebt = pendingInstallments.sumOf { it.amount - it.amountPaid }

        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val now = System.currentTimeMillis()

        val startDate = loan?.startDate ?: 0L
        val daysOld = if (startDate > 0L) ((now - startDate) / (1000 * 60 * 60 * 24)).coerceAtLeast(0L) else 0L
        val ageText = when {
            daysOld == 0L -> "registrado hoy"
            daysOld == 1L -> "hace 1 día"
            daysOld < 30L -> "hace $daysOld días"
            daysOld < 365L -> "hace ${daysOld / 30} mes(es)"
            else -> "hace ${daysOld / 365} año(s)"
        }
        val startDateStr = if (startDate > 0L) sdf.format(Date(startDate)) else "Reciente"
        val montoStr = CurrencyManager.format(totalPendingDebt, this)

        val firstUnpaid = pendingInstallments.minByOrNull { it.dueDate }
        val dueDate = firstUnpaid?.dueDate ?: 0L

        val statusSection = if (dueDate > 0L) {
            val dueDateStr = sdf.format(Date(dueDate))
            val diffDaysDue = ((dueDate - now) / (1000 * 60 * 60 * 24))
            when {
                diffDaysDue < -1 -> tr(R.string.c_aviso_de_vencimiento_tu_saldo_tenia, dueDateStr, -diffDaysDue, requestVerb)
                diffDaysDue in -1..0 -> tr(R.string.c_recordatorio_de_hoy_hoy_vence_tu, dueDateStr)
                else -> tr(R.string.c_proximo_vencimiento_tu_fecha_de_pago, dueDateStr)
            }
        } else {
            tr(R.string.c_por_favor_contactame_para_coordinar_la)
        }

        val message = "Hola *${client.name}*, te saluda *${senderLabel}*. 👋\n\n" +
               tr(R.string.c_para_recordarte_tu_prestamo_activo_por, writeVerb, montoStr) +
               tr(R.string.c_detalles_del_prestamo) +
               tr(R.string.c_fecha_de_prestamo, startDateStr, ageText) +
               "• Saldo Pendiente: *$montoStr*\n\n" +
               "$statusSection\n\n" +
               tr(R.string.c_mucho_tu_puntualidad_y_preferencia_que, thanksVerb)

        try {
            val finalNumber = CurrencyManager.formatWhatsAppNumber(client.phone, this)
            val url = "https://api.whatsapp.com/send?phone=$finalNumber&text=" + URLEncoder.encode(message, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_whatsapp), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showFundingSourceDialog() {
        val loan = currentLoan ?: return
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_select_funding_source, null)
        
        val cardBusiness = dialogView.findViewById<MaterialCardView>(R.id.cardOptionBusiness)
        val rbBusiness = dialogView.findViewById<RadioButton>(R.id.rbOptionBusiness)
        
        val cardPersonal = dialogView.findViewById<MaterialCardView>(R.id.cardOptionPersonal)
        val rbPersonal = dialogView.findViewById<RadioButton>(R.id.rbOptionPersonal)
        
        val btnCancel = dialogView.findViewById<MaterialButton>(R.id.btnCancelFundingSource)
        val btnSave = dialogView.findViewById<MaterialButton>(R.id.btnSaveFundingSource)

        var isPersonalSelected = protectedFundingSource ?: loan.isPersonal

        fun updateCardStyles() {
            if (isPersonalSelected) {
                cardPersonal.strokeWidth = 4
                cardPersonal.strokeColor = getColor(R.color.purple_600)
                cardPersonal.setCardBackgroundColor(getColor(R.color.purple_50))
                rbPersonal.isChecked = true

                cardBusiness.strokeWidth = 2
                cardBusiness.strokeColor = getColor(R.color.slate_200)
                cardBusiness.setCardBackgroundColor(getColor(R.color.white))
                rbBusiness.isChecked = false
            } else {
                cardBusiness.strokeWidth = 4
                cardBusiness.strokeColor = getColor(R.color.purple_600)
                cardBusiness.setCardBackgroundColor(getColor(R.color.purple_50))
                rbBusiness.isChecked = true

                cardPersonal.strokeWidth = 2
                cardPersonal.strokeColor = getColor(R.color.slate_200)
                cardPersonal.setCardBackgroundColor(getColor(R.color.white))
                rbPersonal.isChecked = false
            }
        }

        updateCardStyles()

        cardBusiness.setOnClickListener {
            isPersonalSelected = false
            updateCardStyles()
        }

        cardPersonal.setOnClickListener {
            isPersonalSelected = true
            updateCardStyles()
        }

        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSave.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                val updatedLoan = loan.copy(isPersonal = isPersonalSelected, isSynced = false)
                database.loanDao().updateLoanTransaction(updatedLoan)
                // Guardar además en la tabla PROTEGIDA de origen de fondos, que la
                // sincronización con la nube nunca sobrescribe. Así el origen elegido
                // por el usuario se mantiene de forma permanente.
                database.loanDao().insertFundingSource(
                    LoanFundingSourceEntity(
                        loanId = updatedLoan.id,
                        isPersonal = isPersonalSelected,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                // Subir a la nube de inmediato para que ninguna sincronización
                // posterior revierta el origen de fondos recién configurado.
                SyncManager(this@LoanDetailsActivity).syncLoanToCloud(updatedLoan)
                SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                
                withContext(Dispatchers.Main) {
                    dialog.dismiss()
                    Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_origen_de_fondos_actualizado_correctamen), Toast.LENGTH_SHORT).show()
                    loadLoanData(loan.clientId)
                }
            }
        }

        dialog.show()
    }

    private fun showPdfOptionsDialog() {
        val options = arrayOf("📄 Generar Contrato Formal", tr(R.string.c_generar_recordatorio_de_pago))
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_seleccione_el_tipo_de_documento))
            .setItems(options) { _, which ->
                if (which == 0) shareContract() else shareReminder()
            }.show()
    }

    private fun shareReminder() {
        val client = currentClient ?: return
        val loan = currentLoan ?: return
        val totalPending = currentInstallments.filter { it.status != "PAID" }.sumOf { it.amount - it.amountPaid }
        LoanPdfGenerator(this).generateDebtReminder(client, loan, totalPending)?.let { file ->
            val intent = Intent(this, PdfViewerActivity::class.java).apply {
                putExtra("PDF_PATH", file.absolutePath)
                putExtra("GUEST_PHONE", client.phone)
                putExtra("GUEST_NAME", client.name)
            }
            startActivity(intent)
        }
    }

    private fun shareContract() {
        val client = currentClient
        val loan = currentLoan
        if (client != null && loan != null && currentInstallments.isNotEmpty()) {
            LoanPdfGenerator(this).generateLoanContract(client, loan, currentInstallments)?.let { file ->
                val intent = Intent(this, PdfViewerActivity::class.java).apply {
                    putExtra("PDF_PATH", file.absolutePath)
                    putExtra("GUEST_PHONE", client.phone)
                    putExtra("GUEST_NAME", client.name)
                }
                startActivity(intent)
            }
        }
    }

    private fun showSettlementDialog() {
        val client = currentClient ?: return
        val pendingTotal = currentInstallments.filter { it.status != "PAID" }.sumOf { it.amount - it.amountPaid }

        lifecycleScope.launch(Dispatchers.IO) {
            val accounts = database.accountDao().getAllAccountsList().filter { !it.isDeleted }
            val isPersonalLoan = protectedFundingSource ?: (currentLoan?.isPersonal == true)
            val preferredOrigin = if (isPersonalLoan) "PERSONAL" else "BUSINESS"
            val sortedAccounts = accounts.sortedByDescending { it.origin == preferredOrigin }

            withContext(Dispatchers.Main) {
                var selectedAcc: AccountEntity? = sortedAccounts.firstOrNull()
                val builder = AlertDialog.Builder(this@LoanDetailsActivity)
                    .setTitle(tr(R.string.c_liquidar_deuda_total, CurrencyManager.format(pendingTotal, this@LoanDetailsActivity)))

                if (sortedAccounts.isNotEmpty()) {
                    val labels = sortedAccounts.map { "${it.name} (${it.bankName}) - ${CurrencyManager.format(it.balance, this@LoanDetailsActivity)}" }.toTypedArray()
                    builder.setSingleChoiceItems(labels, 0) { _, which ->
                        selectedAcc = sortedAccounts.getOrNull(which)
                    }
                } else {
                    builder.setMessage(tr(R.string.c_el_saldo_total_acumulado_de_todas, CurrencyManager.format(pendingTotal, this@LoanDetailsActivity)))
                }

                builder.setPositiveButton(tr(R.string.c_si_liquidar_todo)) { _, _ ->
                    val chosenAcc = selectedAcc
                    lifecycleScope.launch(Dispatchers.IO) {
                        val activeLoans = database.loanDao().getLoansByClientSync(client.id).filter { it.status != "PAID" }

                        database.runInTransaction {
                            activeLoans.forEach { loan ->
                                val installments = database.loanDao().getInstallmentsByLoanTransaction(loan.id)
                                installments.filter { it.status != "PAID" }.forEach { inst ->
                                    database.loanDao().updateInstallmentTransaction(inst.copy(
                                        amountPaid = inst.amount,
                                        status = "PAID",
                                        isSynced = false
                                    ))
                                    database.loanDao().insertPaymentTransaction(LoanPaymentEntity(
                                        loanId = loan.id,
                                        installmentId = inst.id,
                                        amount = inst.amount - inst.amountPaid,
                                        accountId = chosenAcc?.id ?: "",
                                        accountName = chosenAcc?.name ?: "",
                                        isSynced = false
                                    ))
                                }
                                database.loanDao().updateLoanTransaction(loan.copy(
                                    status = "PAID",
                                    isSynced = false
                                ))
                            }
                        }

                        if (chosenAcc != null && pendingTotal > 0.0) {
                            try {
                                val freshAcc = database.accountDao().getAllAccountsList().find { it.id == chosenAcc.id } ?: chosenAcc
                                database.accountDao().update(freshAcc.copy(
                                    balance = freshAcc.balance + pendingTotal,
                                    updatedAt = System.currentTimeMillis(),
                                    isSynced = false
                                ))
                            } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
                        }

                        SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
                        withContext(Dispatchers.Main) {
                            val accMsg = if (chosenAcc != null) " en ${chosenAcc.name}" else ""
                            Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_deuda_liquidada, accMsg), Toast.LENGTH_SHORT).show()
                            showCelebrationAnimation()
                        }
                    }
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
            }
        }
    }

    private fun showPaymentDialog(installment: LoanInstallmentEntity) {
        val loan = currentLoan ?: return
        val client = currentClient ?: return
        val totalPendingDebt = currentInstallments.filter { it.status != "PAID" }.sumOf { it.amount - it.amountPaid }
        val now = System.currentTimeMillis()
        var lateFee = 0.0
        if (now > installment.dueDate && installment.status != "PAID") {
            val daysLate = (java.util.concurrent.TimeUnit.MILLISECONDS.toDays(now - installment.dueDate)).toInt()
            if (daysLate > loan.graceDays) lateFee = (daysLate - loan.graceDays) * loan.lateFeeAmount
        }

        val totalToPayThisAmount = totalPendingDebt + lateFee
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_loan_payment, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvDialogTitle)
        val tvClient = dialogView.findViewById<TextView>(R.id.tvDialogClientName)
        val tvInstallment = dialogView.findViewById<TextView>(R.id.tvDialogInstallmentInfo)
        val tvAmountDue = dialogView.findViewById<TextView>(R.id.tvDialogAmountDue)
        val tvLateFee = dialogView.findViewById<TextView>(R.id.tvDialogLateFee)
        val etAmount = dialogView.findViewById<EditText>(R.id.etPaymentAmount)
        (etAmount.parent.parent as? com.google.android.material.textfield.TextInputLayout)?.prefixText =
            com.gomezmart.app.util.CurrencyManager.getPrefix(this)
        val autoAccount = dialogView.findViewById<MaterialAutoCompleteTextView>(R.id.autoCompletePaymentAccount)
        val btnAddReceipt = dialogView.findViewById<MaterialButton>(R.id.btnAddPaymentReceipt)
        val cardReceiptContainer = dialogView.findViewById<View>(R.id.cardPaymentReceiptContainer)
        val ivReceiptThumbnail = dialogView.findViewById<ImageView>(R.id.ivPaymentReceiptThumbnail)
        val btnCancel = dialogView.findViewById<MaterialButton>(R.id.btnCancelPayment)
        val btnConfirm = dialogView.findViewById<MaterialButton>(R.id.btnConfirmPayment)

        var accountList = emptyList<AccountEntity>()
        var selectedAccountId = ""
        var selectedAccountName = ""

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val allAccs = database.accountDao().getAllAccountsList().filter { !it.isDeleted }
                val isPersonalLoan = protectedFundingSource ?: loan.isPersonal
                val preferredOrigin = if (isPersonalLoan) "PERSONAL" else "BUSINESS"
                accountList = allAccs.sortedByDescending { it.origin == preferredOrigin }

                withContext(Dispatchers.Main) {
                    if (accountList.isNotEmpty()) {
                        val names = accountList.map { "${it.name} (${it.bankName}) - ${CurrencyManager.format(it.balance, this@LoanDetailsActivity)}" }
                        autoAccount?.setAdapter(ArrayAdapter(this@LoanDetailsActivity, android.R.layout.simple_dropdown_item_1line, names))
                        autoAccount?.setText(names[0], false)
                        selectedAccountId = accountList[0].id
                        selectedAccountName = accountList[0].name
                    } else {
                        autoAccount?.setText(tr(R.string.c_sin_cuenta_registrada), false)
                    }
                }
            } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
        }

        autoAccount?.setOnItemClickListener { _, _, position, _ ->
            if (position in accountList.indices) {
                selectedAccountId = accountList[position].id
                selectedAccountName = accountList[position].name
            }
        }

        currentPaymentReceiptCard = cardReceiptContainer
        currentPaymentReceiptImage = ivReceiptThumbnail
        selectedPaymentReceiptUri = null
        cardReceiptContainer?.visibility = View.GONE

        btnAddReceipt?.setOnClickListener {
            val options = arrayOf(tr(R.string.c_tomar_foto_con_camara), tr(R.string.c_elegir_de_galeria))
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_adjuntar_comprobante_de_pago))
                .setItems(options) { _, which ->
                    if (which == 0) {
                        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 108)
                        } else {
                            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                            paymentReceiptFile = File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "receipt_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(this, "$packageName.provider", paymentReceiptFile!!)
                            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
                            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            takePaymentReceiptLauncher.launch(intent)
                        }
                    } else {
                        pickPaymentReceiptLauncher.launch("image/*")
                    }
                }
                .show()
        }

        tvTitle.text = tr(R.string.c_registrar_cobro)
        tvClient.text = tr(R.string.c_cliente, client.name)
        tvInstallment.text = tr(R.string.c_saldo_restante_acumulado)
        tvAmountDue.text = tr(R.string.c_saldo_pendiente, CurrencyManager.format(totalPendingDebt, this))
        if (lateFee > 0) {
            tvLateFee.visibility = View.VISIBLE
            tvLateFee.text = tr(R.string.c_mora_por_atraso, CurrencyManager.format(lateFee, this))
        }

        (etAmount.parent.parent as? com.google.android.material.textfield.TextInputLayout)?.prefixText = CurrencyManager.getPrefix(this)
        etAmount.setText("")
        etAmount.hint = "0.00"
        etAmount.requestFocus()
        
        val dialog = AlertDialog.Builder(this).setView(dialogView).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.setOnShowListener {
            etAmount.postDelayed({
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(etAmount, InputMethodManager.SHOW_IMPLICIT)
            }, 100)
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirm.setOnClickListener {
            val amountValue = etAmount.text.toString().toDoubleOrNull() ?: 0.0
            if (amountValue > 0) {
                if (amountValue > totalToPayThisAmount + 0.01) {
                    Toast.makeText(this, tr(R.string.c_no_puede_cobrar_mas_de_la, CurrencyManager.format(totalToPayThisAmount, this)), Toast.LENGTH_LONG).show()
                } else {
                    val receiptPath = selectedPaymentReceiptUri?.toString()
                    processUnifiedPayment(amountValue, lateFee, receiptPath, selectedAccountId, selectedAccountName)
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun processUnifiedPayment(
        amount: Double,
        lateFee: Double,
        receiptPhotoPath: String? = null,
        accountId: String = "",
        accountName: String = ""
    ) {
        val client = currentClient ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            var remainingPayment = amount
            var allPaid = false
            database.runInTransaction {
                val feeToPay = Math.min(lateFee, remainingPayment)
                remainingPayment -= feeToPay
                val pendingInstallments = currentInstallments.filter { it.status != "PAID" }
                // Si el abono solo alcanza para la mora, igual queda registrado como pago
                // (antes el dinero entraba a la cuenta pero no aparecía en el historial).
                if (feeToPay > 0.0 && remainingPayment <= 0.0) {
                    val target = pendingInstallments.firstOrNull() ?: currentInstallments.firstOrNull()
                    if (target != null) {
                        database.loanDao().insertPaymentTransaction(LoanPaymentEntity(
                            loanId = target.loanId,
                            installmentId = target.id,
                            amount = 0.0,
                            lateFeeAmount = feeToPay,
                            accountId = accountId,
                            accountName = accountName,
                            receiptPhotoPath = receiptPhotoPath,
                            isSynced = false
                        ))
                    }
                }
                for (inst in pendingInstallments) {
                    if (remainingPayment <= 0.0) break
                    val debtInThisInst = inst.amount - inst.amountPaid
                    val paymentForThisInst = Math.min(debtInThisInst, remainingPayment)
                    val newAmountPaid = inst.amountPaid + paymentForThisInst
                    database.loanDao().updateInstallmentTransaction(inst.copy(
                        amountPaid = newAmountPaid,
                        status = if (newAmountPaid >= inst.amount - 0.01) "PAID" else "PARTIAL",
                        isSynced = false
                    ))
                    database.loanDao().insertPaymentTransaction(LoanPaymentEntity(
                        loanId = inst.loanId, 
                        installmentId = inst.id, 
                        amount = paymentForThisInst, 
                        lateFeeAmount = if (inst.id == pendingInstallments.first().id) feeToPay else 0.0,
                        accountId = accountId,
                        accountName = accountName,
                        receiptPhotoPath = receiptPhotoPath,
                        isSynced = false
                    ))
                    remainingPayment -= paymentForThisInst
                    val loanInsts = database.loanDao().getInstallmentsByLoanTransaction(inst.loanId)
                    if (loanInsts.all { it.status == "PAID" }) {
                        val loan = database.loanDao().getLoanByIdTransaction(inst.loanId)
                        loan?.let { 
                            database.loanDao().updateLoanTransaction(it.copy(
                                status = "PAID",
                                isSynced = false
                            )) 
                        }
                    }
                }

                val remainingTotalAfter = database.loanDao().getLoansByClientSyncNoSuspend(client.id)
                    .filter { it.status != "PAID" }
                    .sumOf { loan ->
                        database.loanDao().getInstallmentsByLoanSyncNoSuspend(loan.id)
                            .filter { it.status != "PAID" }
                            .sumOf { it.amount - it.amountPaid }
                    }
                allPaid = remainingTotalAfter <= 0.01
            }

            // Sumar el cobro recibido al saldo de la cuenta destino seleccionada
            if (accountId.isNotEmpty()) {
                try {
                    val acc = database.accountDao().getAllAccountsList().find { it.id == accountId }
                    acc?.let {
                        database.accountDao().update(it.copy(
                            balance = it.balance + amount,
                            updatedAt = System.currentTimeMillis(),
                            isSynced = false
                        ))
                    }
                } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
            }

            SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()

            // Registrar en el Historial de Movimientos
            try {
                val accSuffix = if (accountName.isNotEmpty()) " ➔ $accountName" else ""
                val log = MovementLogEntity(
                    type = "PAYMENT_REGISTERED",
                    title = "Abono Registrado",
                    description = tr(R.string.c_abono_de_2, client.name, accSuffix, CurrencyManager.formatNumberGrouped(amount)),
                    value = CurrencyManager.format(amount, this@LoanDetailsActivity),
                    colorHex = "#059669",
                    iconRes = android.R.drawable.ic_menu_agenda
                )
                database.movementLogDao().insert(log)
                SyncManager(this@LoanDetailsActivity).syncLogToCloud(log)
            } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }

            withContext(Dispatchers.Main) { 
                val accToast = if (accountName.isNotEmpty()) " en $accountName" else ""
                Toast.makeText(this@LoanDetailsActivity, tr(R.string.c_cobro_registrado, accToast), Toast.LENGTH_SHORT).show() 
                if (allPaid) {
                    showCelebrationAnimation()
                } else {
                    com.gomezmart.app.util.AppSounds.play(this@LoanDetailsActivity, com.gomezmart.app.util.AppSounds.Sound.DINERO)
                }
            }
        }
    }

    private fun showCelebrationAnimation() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_debt_celebration, null)
        val tvEmoji = dialogView.findViewById<TextView>(R.id.tvCelebrationEmoji)
        val btnClose = dialogView.findViewById<MaterialButton>(R.id.btnCelebrationClose)

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        // Momento especial: deuda liquidada por completo.
        com.gomezmart.app.util.AppSounds.play(this, com.gomezmart.app.util.AppSounds.Sound.CELEBRACION)

        tvEmoji.scaleX = 0f
        tvEmoji.scaleY = 0f
        tvEmoji.animate()
            .scaleX(1.2f)
            .scaleY(1.2f)
            .rotation(360f)
            .setDuration(600)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
            .withEndAction {
                tvEmoji.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200)
                    .start()
            }
            .start()

        btnClose.setOnClickListener {
            dialog.dismiss()
        }
    }

    inner class InstallmentsAdapter(private val onPay: (LoanInstallmentEntity) -> Unit) : RecyclerView.Adapter<InstallmentsAdapter.ViewHolder>() {
        private var items = emptyList<LoanInstallmentEntity>()
        fun submitList(newItems: List<LoanInstallmentEntity>) { items = newItems; notifyDataSetChanged() }
        inner class ViewHolder(val b: ItemLoanInstallmentBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemLoanInstallmentBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            with(holder.b) {
                tvInstallmentNumber.text = item.installmentNumber.toString()
                tvInstallmentAmount.text = CurrencyManager.format(item.amount, holder.itemView.context)
                tvInstallmentDueDate.text = if (item.dueDate > 0L) "Vence: ${sdf.format(Date(item.dueDate))}" else tr(R.string.c_sin_fecha_limite)
                val now = System.currentTimeMillis()
                val statusColor = when {
                    item.status == "PAID" -> R.color.emerald_600
                    item.dueDate <= 0L -> R.color.sky_600
                    now > item.dueDate -> R.color.red_600
                    SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now)) == SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(item.dueDate)) -> R.color.orange_600
                    else -> R.color.sky_600
                }
                cardInstallmentStatusColor.setCardBackgroundColor(getColor(statusColor))
                if (item.status == "PAID") { btnPayInstallment.visibility = View.GONE; ivInstallmentStatus.visibility = View.VISIBLE }
                else { btnPayInstallment.visibility = View.VISIBLE; ivInstallmentStatus.visibility = View.GONE }
                btnPayInstallment.setOnClickListener { onPay(item) }
            }
        }
        override fun getItemCount() = items.size
    }

    /**
     * Agrupa los pagos y préstamos iniciales pertenecientes al cliente
     * para mostrarlos de forma unificada en el historial de actividad.
     */
    data class PaymentRow(
        val primary: LoanPaymentEntity,
        val totalAmount: Double,
        val paymentIds: List<String>,
        val isInitialLoan: Boolean = false,
        val initialAmount: Double = 0.0,
        val interestRate: Double = 0.0,
        val totalToPay: Double = 0.0
    )

    private fun groupPayments(payments: List<LoanPaymentEntity>, loans: List<LoanEntity>): List<PaymentRow> {
        val paymentRows = payments
            .filter { !it.isDeleted }
            .groupBy { it.loanId to (it.timestamp / 1000L) }
            .map { (_, group) ->
                PaymentRow(
                    primary = group.first(),
                    totalAmount = group.sumOf { it.amount + it.lateFeeAmount },
                    paymentIds = group.map { it.id }
                )
            }.toMutableList()

        loans.filter { !it.isDeleted }.forEach { loan ->
            val timestamp = if (loan.startDate > 0L) loan.startDate else loan.createdAt

            // Calcular de forma robusta la suma de todos los aumentos de deuda (type == 1) para este préstamo
            val totalAumentos = payments
                .filter { !it.isDeleted && (it.loanId == loan.id || loans.size == 1) && it.type == 1 }
                .sumOf { it.amount }

            // El capital otorgado inicialmente es el monto acumulado menos todos los aumentos posteriores
            val realInitialAmount = (loan.amount - totalAumentos).coerceAtLeast(0.0)

            // El total a pagar inicial (capital inicial + interés base del préstamo)
            val realInitialTotalToPay = if (loan.interestRate > 0.0) {
                realInitialAmount * (1.0 + (loan.interestRate / 100.0))
            } else {
                realInitialAmount
            }

            val dummyPayment = LoanPaymentEntity(
                id = "loan_${loan.id}",
                loanId = loan.id,
                amount = realInitialAmount,
                type = 2, // 2 = PRÉSTAMO OTORGADO
                timestamp = timestamp
            )
            paymentRows.add(
                PaymentRow(
                    primary = dummyPayment,
                    totalAmount = realInitialAmount,
                    paymentIds = emptyList(),
                    isInitialLoan = true,
                    initialAmount = realInitialAmount,
                    interestRate = loan.interestRate,
                    totalToPay = realInitialTotalToPay
                )
            )
        }

        return paymentRows.sortedByDescending { it.primary.timestamp }
    }

    inner class PaymentsAdapter : RecyclerView.Adapter<PaymentsAdapter.ViewHolder>() {
        private var items = emptyList<PaymentRow>()
        fun submitList(newItems: List<PaymentRow>) { items = newItems; notifyDataSetChanged() }
        inner class ViewHolder(val b: ItemLoanPaymentBinding) : RecyclerView.ViewHolder(b.root)
        
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemLoanPaymentBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val row = items[position]
            val item = row.primary
            val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            
            with(holder.b) {
                val ctx = holder.itemView.context
                if (row.isInitialLoan) {
                    val initialStr = CurrencyManager.format(row.initialAmount, ctx)
                    tvPaymentAmount.text = tr(R.string.c_prestamo_otorgado, initialStr)
                    tvPaymentAmount.setTextColor(getColor(R.color.purple_600))
                    tvPaymentDate.text = sdf.format(Date(item.timestamp))

                    val hasInterest = row.interestRate > 0.01 || (row.totalToPay > row.initialAmount + 0.01)
                    if (hasInterest) {
                        val rate = row.interestRate
                        val rateStr = if (rate % 1.0 == 0.0) "${rate.toInt()}%" else String.format(Locale.US, "%.1f%%", rate)
                        val totalStr = CurrencyManager.format(row.totalToPay, ctx)
                        tvPaymentDetail.visibility = View.VISIBLE
                        tvPaymentDetail.text = tr(R.string.c_mas_interes_del, rateStr, totalStr)
                    } else {
                        tvPaymentDetail.visibility = View.VISIBLE
                        tvPaymentDetail.text = tr(R.string.c_sin_interes)
                    }

                    btnReversePayment.visibility = View.GONE
                    cardPaymentVoucher.visibility = View.GONE
                    btnDownloadReceipt.visibility = View.GONE
                } else if (item.type == 1) {
                    tvPaymentAmount.text = tr(R.string.c_aumento, CurrencyManager.format(row.totalAmount, ctx))
                    tvPaymentAmount.setTextColor(getColor(R.color.indigo_500))
                    tvPaymentDate.text = sdf.format(Date(item.timestamp))

                    val details = mutableListOf<String>()
                    if (item.accountName.isNotEmpty()) details.add("Desde: ${item.accountName}")
                    if (item.lateFeeAmount > 0) details.add(tr(R.string.c_incluye_de_mora, CurrencyManager.format(item.lateFeeAmount, ctx)))

                    if (details.isNotEmpty()) {
                        tvPaymentDetail.visibility = View.VISIBLE
                        tvPaymentDetail.text = details.joinToString(" • ")
                    } else {
                        tvPaymentDetail.visibility = View.GONE
                    }

                    btnReversePayment.visibility = View.GONE
                    cardPaymentVoucher.visibility = View.GONE
                    btnDownloadReceipt.visibility = View.GONE
                } else {
                    tvPaymentAmount.text = tr(R.string.c_abono_de, CurrencyManager.format(row.totalAmount, ctx))
                    tvPaymentAmount.setTextColor(getColor(R.color.emerald_600))
                    tvPaymentDate.text = sdf.format(Date(item.timestamp))

                    val details = mutableListOf<String>()
                    if (item.accountName.isNotEmpty()) details.add("Cuenta: ${item.accountName}")
                    if (item.lateFeeAmount > 0) details.add(tr(R.string.c_incluye_de_mora, CurrencyManager.format(item.lateFeeAmount, ctx)))

                    if (details.isNotEmpty()) {
                        tvPaymentDetail.visibility = View.VISIBLE
                        tvPaymentDetail.text = details.joinToString(" • ")
                    } else {
                        tvPaymentDetail.visibility = View.GONE
                    }

                    if (!item.receiptPhotoPath.isNullOrEmpty()) {
                        cardPaymentVoucher.visibility = View.VISIBLE
                        Glide.with(ivPaymentReceiptPreview.context)
                            .load(item.receiptPhotoPath)
                            .centerCrop()
                            .into(ivPaymentReceiptPreview)

                        cardPaymentVoucher.setOnClickListener {
                            showFullImageDialog(item.receiptPhotoPath)
                        }
                    } else {
                        cardPaymentVoucher.visibility = View.GONE
                    }

                    btnReversePayment.visibility = View.VISIBLE
                    btnReversePayment.setOnClickListener {
                        showReversePaymentDialog(row)
                    }

                    btnDownloadReceipt.visibility = View.VISIBLE
                    btnDownloadReceipt.setOnClickListener {
                        // Recibo PDF
                        lifecycleScope.launch {
                            val client = currentClient ?: return@launch
                            val loan = database.loanDao().getLoanById(item.loanId) ?: return@launch
                            val inst = if (item.installmentId != null) {
                                database.loanDao().getInstallmentById(item.installmentId)
                            } else {
                                LoanInstallmentEntity(
                                    loanId = item.loanId,
                                    installmentNumber = 0,
                                    amount = item.amount,
                                    dueDate = item.timestamp,
                                    status = "PAID"
                                )
                            } ?: return@launch

                            val receipt = LoanPdfGenerator(this@LoanDetailsActivity).generatePaymentReceipt(client, loan, inst, item.amount + item.lateFeeAmount)
                            receipt?.let { file ->
                                val intent = Intent(this@LoanDetailsActivity, PdfViewerActivity::class.java).apply {
                                    putExtra("PDF_PATH", file.absolutePath)
                                    putExtra("GUEST_PHONE", client.phone)
                                    putExtra("GUEST_NAME", client.name)
                                }
                                startActivity(intent)
                            }
                        }
                    }
                }
            }
        }
        override fun getItemCount() = items.size
    }

    /**
     * Muestra la confirmación para DESHACER un cobro registrado por error.
     * Anula el pago, recalcula la cuota afectada y deja el préstamo activo si estaba cancelado.
     */
    private fun showReversePaymentDialog(row: PaymentRow) {
        val total = row.totalAmount
        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_deshacer_este_cobro))
            .setMessage(
                tr(R.string.c_se_anulara_el_cobro_de, CurrencyManager.format(total, this)) +
                "registrado el ${sdf.format(Date(row.primary.timestamp))}.\n\n" +
                tr(R.string.c_el_pago_se_eliminara_del_historial) +
                tr(R.string.c_la_cuota_volvera_a_estar_pendiente) +
                tr(R.string.c_si_el_prestamo_estaba_cancelado_se)
            )
            .setPositiveButton(tr(R.string.c_si_deshacer)) { _, _ ->
                performReversePayment(row)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun performReversePayment(row: PaymentRow) {
        lifecycleScope.launch(Dispatchers.IO) {
            val revertedAmount = try {
                database.loanDao().reversePayments(row.paymentIds)
            } catch (e: Exception) {
                0.0
            }
            val ok = revertedAmount > 0.0

            if (ok) {
                // Si el cobro había ingresado a una cuenta, revertir el saldo de esa cuenta
                val targetAccountId = row.primary.accountId
                if (targetAccountId.isNotEmpty()) {
                    try {
                        val acc = database.accountDao().getAllAccountsList().find { it.id == targetAccountId }
                        acc?.let {
                            database.accountDao().update(it.copy(
                                balance = (it.balance - revertedAmount).coerceAtLeast(0.0),
                                updatedAt = System.currentTimeMillis(),
                                isSynced = false
                            ))
                        }
                    } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("LoanDetails", e, "Escritura de préstamo o cuenta no guardada") }
                }

                val total = row.totalAmount
                val client = currentClient
                val log = MovementLogEntity(
                    type = "PAYMENT_REVERSED",
                    title = "Cobro Deshecho",
                    description = tr(R.string.c_se_anulo_el_cobro_de, client?.name ?: CurrencyManager.format(total, this@LoanDetailsActivity)) +
                            " • ${CurrencyManager.formatNumberGrouped(total)}",
                    value = CurrencyManager.format(total, this@LoanDetailsActivity),
                    colorHex = "#DC2626",
                    iconRes = android.R.drawable.ic_menu_revert
                )
                database.movementLogDao().insert(log)
                SyncManager(this@LoanDetailsActivity).syncLogToCloud(log)
                SyncManager(this@LoanDetailsActivity).scheduleOfflineSync()
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@LoanDetailsActivity,
                    if (ok) "Cobro deshecho ✅" else tr(R.string.c_no_se_pudo_deshacer_el_cobro),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun showFullImageDialog(photoPath: String) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_image_preview, null)
        val ivFull = dialogView.findViewById<ImageView>(R.id.ivFullPreview)
        val btnClose = dialogView.findViewById<View>(R.id.btnCloseFullPreview)

        Glide.with(this).load(photoPath).into(ivFull)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            .setView(dialogView)
            .create()

        btnClose?.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }
}
