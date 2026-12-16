package com.gomezmart.feature_loans

import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.util.LoanScheduleCalculator
import com.gomezmart.app.data.AccountEntity
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.data.LoanClientEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanFundingSourceEntity
import com.gomezmart.app.data.LoanInstallmentEntity
import com.gomezmart.app.data.LoanPaymentEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.databinding.ActivityLoansAddBinding
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.gomezmart.app.util.tr

class AddLoanActivity : BaseActivity() {

    private lateinit var binding: ActivityLoansAddBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private var clientPhotoPath: String? = null
    private var docPhotoPath: String? = null
    private var collateralPhotoPath: String? = null
    private var activeCaptureType: String? = null
    private var pendingCameraPermissionType: String? = null

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val type = pendingCameraPermissionType
        pendingCameraPermissionType = null
        if (granted && type != null) {
            launchCamera(type)
        } else if (!granted) {
            Toast.makeText(this, tr(R.string.c_permiso_de_camara_necesario_para_tomar), Toast.LENGTH_SHORT).show()
        }
    }
    
    private var selectedStartDate = System.currentTimeMillis()
    private var selectedDueDate = System.currentTimeMillis() + (24 * 60 * 60 * 1000)
    private var selectedClientId: String? = null
    private var allClients: List<LoanClientEntity> = emptyList()
    private var isNetworkAvailable = true
    private var lastUnsyncedCount = 0
    private var syncStatusText = "Sincronizado"

    private var allOriginAccounts: List<AccountEntity> = emptyList()
    private val selectedAccountIds = mutableSetOf<String>()

    private val pickContactLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val contactUri = result.data?.data ?: return@registerForActivityResult
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            contentResolver.query(contactUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    val number = cursor.getString(1)
                    binding.etLoanClientName.setText(name)
                    binding.etLoanClientPhone.setText(number)
                    selectedClientId = null
                }
            }
        }
    }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            when(activeCaptureType) {
                "CLIENT" -> {
                    Toast.makeText(this, tr(R.string.c_foto_del_cliente_capturada), Toast.LENGTH_SHORT).show()
                    if (!clientPhotoPath.isNullOrEmpty()) {
                        val file = File(clientPhotoPath!!)
                        if (file.exists()) {
                            com.bumptech.glide.Glide.with(this)
                                .load(file)
                                .circleCrop()
                                .into(binding.ivClientPhotoPreview)
                        }
                    }
                }
                "DOC" -> Toast.makeText(this, tr(R.string.c_foto_del_documento_capturada), Toast.LENGTH_SHORT).show()
                "COLLATERAL" -> Toast.makeText(this, tr(R.string.c_foto_de_la_garantia_capturada), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            binding = ActivityLoansAddBinding.inflate(layoutInflater)
            setContentView(binding.root)
            
            ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
                val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0)
                
                val footer = binding.btnSaveLoan.parent as View
                footer.setPadding(
                    footer.paddingLeft,
                    footer.paddingTop,
                    footer.paddingRight,
                    systemBars.bottom + (16 * resources.displayMetrics.density).toInt()
                )
                insets
            }

            binding.toolbarAddLoan.setNavigationOnClickListener { finish() }
            (binding.etLoanAmount.parent.parent as? com.google.android.material.textfield.TextInputLayout)?.prefixText = CurrencyManager.getPrefix(this)
            (binding.etLoanLateFee.parent.parent as? com.google.android.material.textfield.TextInputLayout)?.prefixText = CurrencyManager.getPrefix(this)
            setupSyncIndicator()
            setupCalculator()
            setupClientAutocomplete()
            setupFundingAccounts()
            
            val sdfLoanDate = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            binding.btnLoanStartDatePicker.text = tr(R.string.c_fecha_del_prestamo) + sdfLoanDate.format(Date(selectedStartDate))
            binding.btnLoanStartDatePicker.setOnClickListener { showStartDatePicker() }

            binding.switchEnableDueDate.setOnCheckedChangeListener { _, isChecked ->
                binding.btnLoanDatePicker.visibility = if (isChecked) View.VISIBLE else View.GONE
                calculate()
            }

            binding.btnLoanDatePicker.setOnClickListener { showDueDatePicker() }

            binding.switchEnablePaymentPlan.setOnCheckedChangeListener { _, isChecked ->
                binding.layoutPaymentPlanOptions.visibility = if (isChecked) View.VISIBLE else View.GONE
                calculate()
            }

            binding.switchEnableAdvancedOptions.setOnCheckedChangeListener { _, isChecked ->
                hideKeyboard()
                binding.layoutAdvancedOptions.visibility = if (isChecked) View.VISIBLE else View.GONE
            }

            binding.btnPickContact.setOnClickListener { openContactPicker() }

            val preselectedId = intent.getStringExtra("SELECTED_CLIENT_ID")
            if (preselectedId != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val client = database.loanDao().getClientById(preselectedId)
                        withContext(Dispatchers.Main) {
                            client?.let {
                                selectedClientId = it.id
                                binding.etLoanClientName.setText(it.name)
                                binding.etLoanClientPhone.setText(it.phone)
                                binding.etLoanClientDoc.setText(it.doc)
                                binding.etLoanClientAddress.setText(it.address)
                                if (!it.photoPath.isNullOrEmpty()) {
                                    clientPhotoPath = it.photoPath
                                    val file = File(it.photoPath)
                                    if (file.exists()) {
                                        com.bumptech.glide.Glide.with(this@AddLoanActivity)
                                            .load(file)
                                            .circleCrop()
                                            .into(binding.ivClientPhotoPreview)
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("AddLoanActivity", "Error loading preselected client: ${e.message}")
                    }
                }
            }

            binding.btnCaptureClientPhoto.setOnClickListener { launchCamera("CLIENT") }
            binding.btnCaptureDocPhoto.setOnClickListener { launchCamera("DOC") }
            binding.btnCaptureCollateralPhoto.setOnClickListener { launchCamera("COLLATERAL") }
            binding.btnSaveLoan.setOnClickListener { saveLoan() }
            binding.btnLoanDatePicker.setOnClickListener { showDueDatePicker() }
            setupKeyboardHelpers()

            binding.toggleLoanFrequency.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (isChecked) {
                    hideKeyboard()
                    if (checkedId == R.id.btnFreqNone) {
                        binding.etLoanInstallments.setText("1")
                    } else {
                        if (binding.etLoanInstallments.text.toString() == "1") {
                            binding.etLoanInstallments.setText("24")
                        }
                    }
                    calculate()
                }
            }

            applySimulatorPrefill()

            val refinanceAmount = intent.getDoubleExtra("REFINANCE_AMOUNT", 0.0)
            if (refinanceAmount > 0) {
                binding.etLoanAmount.setText(refinanceAmount.toString())
                val refinanceClientId = intent.getStringExtra("REFINANCE_CLIENT_ID")
                if (refinanceClientId != null) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        try {
                            val client = database.loanDao().getClientById(refinanceClientId)
                            withContext(Dispatchers.Main) {
                                client?.let { 
                                    binding.etLoanClientName.setText(it.name) 
                                    selectedClientId = it.id
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("AddLoanActivity", "Error loading refinance client: ${e.message}")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("AddLoanActivity", "Error in onCreate: ${e.message}", e)
            Toast.makeText(this, tr(R.string.c_error_al_abrir_nuevo_prestamo, e.message), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun setupSyncIndicator() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                isNetworkAvailable = true
                runOnUiThread { updateSyncIconState() }
            }
            override fun onLost(network: Network) {
                isNetworkAvailable = false
                runOnUiThread { updateSyncIconState() }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) { }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                database.loanDao().getUnsyncedCount().collectLatest { count ->
                    withContext(Dispatchers.Main) {
                        lastUnsyncedCount = count
                        updateSyncIconState()
                    }
                }
            } catch (e: Exception) {
                Log.e("AddLoanActivity", "Error loading unsynced count: ${e.message}")
            }
        }

        binding.btnSyncIndicator.setOnClickListener {
            val networkStatus = if (isNetworkAvailable) "📡 Conectado" else "📵 Sin Internet"
            AlertDialog.Builder(this)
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
                color = Color.parseColor("#DC2626")
                iconRes = android.R.drawable.ic_menu_upload
            }
            lastUnsyncedCount > 0 -> {
                syncStatusText = "Hay $lastUnsyncedCount cambios pendientes"
                color = Color.parseColor("#3B82F6")
                iconRes = android.R.drawable.stat_notify_sync
            }
            else -> {
                syncStatusText = tr(R.string.c_datos_a_salvo_en_la_nube)
                color = Color.parseColor("#059669")
                iconRes = android.R.drawable.stat_sys_download_done
            }
        }

        binding.btnSyncIndicator.apply {
            setImageResource(iconRes)
            setColorFilter(color)
        }
    }

    private fun setupKeyboardHelpers() {
        binding.etLoanClientPhone.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(); true
            } else false
        }
        binding.etLoanInstallments.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard(); true
            } else false
        }
    }

    // El selector del sistema da acceso solo al contacto elegido: no hace falta READ_CONTACTS
    // (Google Play no lo permite solo para elegir un contacto; la app lo quita del manifiesto).
    private fun openContactPicker() {
        try {
            pickContactLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, tr(R.string.c_no_hay_una_app_de_contactos), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupClientAutocomplete() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                database.loanDao().getAllClients().collectLatest { clients ->
                    withContext(Dispatchers.Main) {
                        allClients = clients
                        val names = clients.map { it.name }
                        val adapter = ArrayAdapter(this@AddLoanActivity, android.R.layout.simple_dropdown_item_1line, names)
                        val autoView = binding.etLoanClientName as? MaterialAutoCompleteTextView
                        autoView?.setAdapter(adapter)
                        autoView?.setOnItemClickListener { _, _, position, _ ->
                            val selectedName = adapter.getItem(position)
                            val client = allClients.find { it.name == selectedName }
                            client?.let {
                                selectedClientId = it.id
                                binding.etLoanClientPhone.setText(it.phone)
                                binding.etLoanClientDoc.setText(it.doc)
                                binding.etLoanClientAddress.setText(it.address)
                                if (!it.photoPath.isNullOrEmpty()) {
                                    clientPhotoPath = it.photoPath
                                    val file = File(it.photoPath)
                                    if (file.exists()) {
                                        com.bumptech.glide.Glide.with(this@AddLoanActivity)
                                            .load(file)
                                            .circleCrop()
                                            .into(binding.ivClientPhotoPreview)
                                    }
                                }
                                Toast.makeText(this@AddLoanActivity, tr(R.string.c_cliente_seleccionado, it.name), Toast.LENGTH_SHORT).show()
                                hideKeyboard()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("AddLoanActivity", "Error loading clients: ${e.message}")
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.action == MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is EditText) {
                val outRect = Rect()
                v.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    v.clearFocus()
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showStartDatePicker() {
        val cal = Calendar.getInstance().apply { timeInMillis = selectedStartDate }
        val picker = DatePickerDialog(this, { _, y, m, d ->
            cal.set(y, m, d, 23, 59, 59)
            cal.set(Calendar.MILLISECOND, 999)
            selectedStartDate = cal.timeInMillis
            binding.btnLoanStartDatePicker.text = tr(R.string.c_inicio_el) + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(cal.time)
            calculate()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH))
        picker.show()
    }

    private fun showDueDatePicker() {
        val cal = Calendar.getInstance().apply { timeInMillis = selectedDueDate }
        val picker = DatePickerDialog(this, { _, y, m, d ->
            cal.set(y, m, d, 23, 59, 59)
            cal.set(Calendar.MILLISECOND, 999)
            selectedDueDate = cal.timeInMillis
            binding.btnLoanDatePicker.text = tr(R.string.c_cobrar_el) + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(cal.time)
            calculate()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH))
        picker.show()
    }

    private fun hideKeyboard() {
        val view = this.currentFocus
        if (view != null) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
    }

    private fun launchCamera(type: String) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingCameraPermissionType = type
            requestCameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
            return
        }
        try {
            activeCaptureType = type
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)?.apply { mkdirs() }
                ?: File(filesDir, "camera_captures").apply { mkdirs() }
            val photoFile = File(dir, "loan_${type}_${System.currentTimeMillis()}.jpg")
            when(type) {
                "CLIENT" -> clientPhotoPath = photoFile.absolutePath
                "DOC" -> docPhotoPath = photoFile.absolutePath
                "COLLATERAL" -> collateralPhotoPath = photoFile.absolutePath
            }
            
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile)
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            takePhotoLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_camara_3), Toast.LENGTH_SHORT).show()
        }
    }

    private var hasConfiguredBudget = false

    private fun setupFundingAccounts() {
        lifecycleScope.launch(Dispatchers.IO) {
            val budget = database.loanDao().getLatestBudgetOnce()
            hasConfiguredBudget = budget != null && budget.amount > 0.01

            withContext(Dispatchers.Main) {
                if (!hasConfiguredBudget) {
                    binding.toggleFundingSource.check(R.id.btnFundingPersonal)
                    loadLinkedAccountsForOrigin("PERSONAL")
                } else {
                    binding.toggleFundingSource.check(R.id.btnFundingBudget)
                    loadLinkedAccountsForOrigin("BUSINESS")
                }

                binding.toggleFundingSource.addOnButtonCheckedListener { _, checkedId, isChecked ->
                    if (isChecked) {
                        if (checkedId == R.id.btnFundingBudget && !hasConfiguredBudget) {
                            binding.toggleFundingSource.check(R.id.btnFundingPersonal)
                            showNoBudgetDialog()
                        } else {
                            val origin = if (checkedId == R.id.btnFundingPersonal) "PERSONAL" else "BUSINESS"
                            loadLinkedAccountsForOrigin(origin)
                        }
                    }
                }
            }
        }
    }

    private fun showNoBudgetDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_debes_establecer_un_presupuesto_antes_de))
            .setMessage(tr(R.string.c_para_usar_el_dinero_del_negocio))
            .setPositiveButton(tr(R.string.c_establecer_presupuesto)) { _, _ ->
                val intent = Intent().setClassName(packageName, "com.gomezmart.app.FinancialReorganizationActivity")
                startActivity(intent)
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun loadLinkedAccountsForOrigin(origin: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val accounts = database.accountDao().getAllAccountsList()
                val filtered = accounts.filter { !it.isDeleted && it.origin == origin }
                val displayAccounts = if (filtered.isNotEmpty()) filtered else accounts.filter { !it.isDeleted }

                withContext(Dispatchers.Main) {
                    allOriginAccounts = displayAccounts
                    binding.layoutAccountChipsContainer.removeAllViews()
                    selectedAccountIds.clear()

                    if (displayAccounts.isEmpty()) {
                        binding.tvLinkedAccountsLabel.visibility = View.GONE
                        binding.layoutAccountChipsContainer.visibility = View.GONE
                        binding.tvAvailableFundsSummary.visibility = View.GONE
                        binding.tvFundsWarning.visibility = View.GONE
                    } else {
                        binding.tvLinkedAccountsLabel.visibility = View.VISIBLE
                        binding.layoutAccountChipsContainer.visibility = View.VISIBLE
                        binding.tvAvailableFundsSummary.visibility = View.VISIBLE
                        binding.tvLinkedAccountsLabel.text = if (origin == "PERSONAL") tr(R.string.c_cuentas_del_bolsillo_personal_selecciona) else tr(R.string.c_cuentas_del_presupuesto_del_negocio_sele)

                        displayAccounts.forEach { acc ->
                            val checkBox = com.google.android.material.checkbox.MaterialCheckBox(this@AddLoanActivity).apply {
                                text = "${acc.name} (${acc.bankName}) — ${CurrencyManager.format(acc.balance, this@AddLoanActivity)}"
                                textSize = 13f
                                setTextColor(androidx.core.content.ContextCompat.getColor(this@AddLoanActivity, R.color.slate_900))
                                isChecked = acc.balance > 0
                                setOnCheckedChangeListener { _, isChecked ->
                                    if (isChecked) {
                                        selectedAccountIds.add(acc.id)
                                    } else {
                                        selectedAccountIds.remove(acc.id)
                                    }
                                    updateFundsCheck()
                                }
                            }
                            if (checkBox.isChecked) {
                                selectedAccountIds.add(acc.id)
                            }
                            binding.layoutAccountChipsContainer.addView(checkBox)
                        }
                    }
                    updateFundsCheck()
                }
            } catch (e: Exception) {
                Log.e("AddLoanActivity", "Error loading origin accounts: ${e.message}")
            }
        }
    }

    private fun updateFundsCheck() {
        if (allOriginAccounts.isEmpty()) {
            binding.tvLinkedAccountsLabel.visibility = View.GONE
            binding.layoutAccountChipsContainer.visibility = View.GONE
            binding.tvAvailableFundsSummary.visibility = View.GONE
            binding.tvFundsWarning.visibility = View.GONE
            return
        }

        val loanAmount = binding.etLoanAmount.text.toString().toDoubleOrNull() ?: 0.0
        val selectedFunds = allOriginAccounts.filter { it.id in selectedAccountIds }.sumOf { it.balance }

        binding.tvAvailableFundsSummary.visibility = View.VISIBLE
        binding.tvAvailableFundsSummary.text = tr(R.string.c_saldo_disponible_en_cuenta_s_seleccionad, CurrencyManager.format(selectedFunds, this))

        if (loanAmount > 0 && selectedFunds < loanAmount) {
            binding.tvFundsWarning.visibility = View.VISIBLE
            binding.tvFundsWarning.text = tr(R.string.c_fondos_insuficientes_en_la_s_cuenta, CurrencyManager.format(loanAmount, this), CurrencyManager.format(selectedFunds, this))
        } else {
            binding.tvFundsWarning.visibility = View.GONE
        }
    }

    private fun setupCalculator() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { calculate() }
            override fun afterTextChanged(s: Editable?) {}
        }

        binding.etLoanAmount.addTextChangedListener(watcher)
        binding.etLoanInterest.addTextChangedListener(watcher)
        binding.etLoanInstallments.addTextChangedListener(watcher)

        binding.etLoanInterest.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                if (binding.etLoanInterest.text.toString().trim().isEmpty()) {
                    binding.etLoanInterest.setText("0")
                }
            }
        }
    }

    /** Datos que vienen del Simulador de préstamo (Herramientas de Préstamos). */
    private fun applySimulatorPrefill() {
        val amount = intent.getDoubleExtra("SIM_AMOUNT", 0.0)
        if (amount <= 0.0) return
        val interest = intent.getDoubleExtra("SIM_INTEREST", 0.0)
        val count = intent.getIntExtra("SIM_INSTALLMENTS", 1).coerceAtLeast(1)
        fun plain(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        binding.etLoanAmount.setText(plain(amount))
        binding.etLoanInterest.setText(plain(interest))
        if (count > 1) {
            binding.switchEnablePaymentPlan.isChecked = true
            binding.toggleLoanFrequency.check(
                when (intent.getStringExtra("SIM_FREQUENCY")) {
                    "WEEKLY" -> R.id.btnFreqWeekly
                    "MONTHLY" -> R.id.btnFreqMonthly
                    else -> R.id.btnFreqDaily
                }
            )
            // Después del cambio de frecuencia (que pone 24 por defecto), fija el número del simulador.
            binding.etLoanInstallments.setText(count.toString())
        }
        calculate()
    }

    private fun calculate() {
        val amount = binding.etLoanAmount.text.toString().toDoubleOrNull() ?: 0.0
        val interest = binding.etLoanInterest.text.toString().toDoubleOrNull() ?: 0.0
        val hasDueDate = binding.switchEnableDueDate.isChecked
        val hasPlan = binding.switchEnablePaymentPlan.isChecked
        val installments = if (hasPlan) (binding.etLoanInstallments.text.toString().toIntOrNull() ?: 1) else 1

        if (amount > 0) {
            binding.cardLoanCalculationSummary.visibility = View.VISIBLE

            val total = LoanScheduleCalculator.totalToPay(amount, interest)
            val quota = if (hasPlan && installments > 0) total / installments else total

            when {
                hasPlan && installments > 1 -> {
                    binding.tvLoanCalculatedQuota.text = tr(R.string.c_cuota_x, installments, CurrencyManager.format(quota, this))
                    binding.tvLoanCalculatedTotal.text = tr(R.string.c_total_a_devolver_capital, CurrencyManager.format(total, this), CurrencyManager.format(amount, this), interest)
                }
                interest > 0 -> {
                    binding.tvLoanCalculatedQuota.text = tr(R.string.c_total_a_devolver, CurrencyManager.format(total, this))
                    binding.tvLoanCalculatedTotal.text = tr(R.string.c_monto_prestado_con_de_interes, CurrencyManager.format(amount, this), interest)
                }
                else -> {
                    binding.tvLoanCalculatedQuota.text = tr(R.string.c_monto_prestado, CurrencyManager.format(amount, this))
                    binding.tvLoanCalculatedTotal.text = tr(R.string.c_sin_interes_registrado)
                }
            }

            val freqText = when(binding.toggleLoanFrequency.checkedButtonId) {
                R.id.btnFreqWeekly -> "Semanal"
                R.id.btnFreqMonthly -> "Mensual"
                else -> tr(R.string.c_unica)
            }
            
            val detailsBuilder = StringBuilder()
            if (hasPlan) {
                detailsBuilder.append("Plan: $freqText")
            } else {
                detailsBuilder.append(tr(R.string.c_pago_unico_3))
            }
            
            if (hasDueDate) {
                val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
                detailsBuilder.append(" • Vence: ${sdf.format(Date(selectedDueDate))}")
            } else {
                detailsBuilder.append(" • Sin fecha fija")
            }
            
            binding.tvLoanCalculatedDetails.text = detailsBuilder.toString()
        } else {
            binding.cardLoanCalculationSummary.visibility = View.GONE
        }
        updateFundsCheck()
    }

    private fun saveLoan() {
        val clientName = binding.etLoanClientName.text.toString().trim()
        val amount = binding.etLoanAmount.text.toString().toDoubleOrNull() ?: 0.0
        val interest = binding.etLoanInterest.text.toString().toDoubleOrNull() ?: 0.0
        
        val hasDueDate = binding.switchEnableDueDate.isChecked
        val hasPaymentPlan = binding.switchEnablePaymentPlan.isChecked
        
        val installments = if (!hasPaymentPlan) 1 else (binding.etLoanInstallments.text.toString().toIntOrNull() ?: 24)
        val lateFee = binding.etLoanLateFee.text.toString().toDoubleOrNull() ?: 0.0
        val graceDays = binding.etLoanGraceDays.text.toString().toIntOrNull() ?: 0
        val collateralDesc = binding.etLoanCollateralDesc.text.toString().trim()
        
        val clientPhone = binding.etLoanClientPhone.text.toString().trim()
        val clientDoc = binding.etLoanClientDoc.text.toString().trim()
        val clientAddress = binding.etLoanClientAddress.text.toString().trim()

        if (clientName.isEmpty() || amount <= 0) {
            Toast.makeText(this, tr(R.string.c_por_favor_ingresa_el_nombre_y), Toast.LENGTH_SHORT).show()
            return
        }

        if (allOriginAccounts.isNotEmpty()) {
            val selectedFunds = allOriginAccounts.filter { it.id in selectedAccountIds }.sumOf { it.balance }
            if (amount > selectedFunds) {
                AlertDialog.Builder(this)
                    .setTitle(tr(R.string.c_fondos_insuficientes))
                    .setMessage(tr(R.string.c_no_se_puede_efectuar_el_prestamo, CurrencyManager.format(amount, this), CurrencyManager.format(selectedFunds, this)))
                    .setPositiveButton(tr(R.string.c_entendido), null)
                    .show()
                return
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val oldLoanId = intent.getStringExtra("OLD_LOAN_ID")

            var remainingToDeduct = amount
            for (accId in selectedAccountIds) {
                if (remainingToDeduct <= 0) break
                val acc = allOriginAccounts.find { it.id == accId } ?: continue
                if (acc.balance <= 0) continue

                val deduct = Math.min(acc.balance, remainingToDeduct)
                acc.balance -= deduct
                remainingToDeduct -= deduct
                acc.isSynced = false
                database.accountDao().update(acc)
            }
            
            val existingByExactName = allClients.find { it.name.equals(clientName, ignoreCase = true) }
            // Cliente existente (seleccionado o con el mismo nombre) o uno nuevo: clientId nunca es null.
            val existingClientId = selectedClientId ?: existingByExactName?.id
            val isNewClient = existingClientId == null
            val clientId: String = existingClientId ?: UUID.randomUUID().toString()

            if (isNewClient) {
                val client = LoanClientEntity(
                    id = clientId, 
                    name = clientName, 
                    doc = clientDoc, 
                    phone = clientPhone,
                    address = clientAddress,
                    photoPath = clientPhotoPath,
                    docPhotoPath = docPhotoPath
                )
                database.loanDao().insertClient(client)

                val clientLog = MovementLogEntity(
                    type = "CLIENT_CREATED",
                    title = "Nuevo Cliente",
                    description = "Cliente registrado: $clientName",
                    value = "",
                    colorHex = "#3B82F6",
                    iconRes = android.R.drawable.ic_input_add
                )
                database.movementLogDao().insert(clientLog)
                SyncManager(this@AddLoanActivity).syncLogToCloud(clientLog)
            } else {
                val existing = database.loanDao().getClientById(clientId)
                existing?.let {
                    database.loanDao().updateClient(it.copy(
                        phone = if (clientPhone.isNotEmpty()) clientPhone else it.phone,
                        doc = if (clientDoc.isNotEmpty()) clientDoc else it.doc,
                        address = if (clientAddress.isNotEmpty()) clientAddress else it.address,
                        photoPath = clientPhotoPath ?: it.photoPath
                    ))
                }
            }

            val total = LoanScheduleCalculator.totalToPay(amount, interest)
            val freq = if (!hasPaymentPlan) "NONE" else when(binding.toggleLoanFrequency.checkedButtonId) {
                R.id.btnFreqWeekly -> "WEEKLY"
                R.id.btnFreqMonthly -> "MONTHLY"
                R.id.btnFreqNone -> "NONE"
                else -> "DAILY"
            }
            
            val isPersonalFunding = binding.toggleFundingSource.checkedButtonId == R.id.btnFundingPersonal

            val existingActiveLoans = database.loanDao().getLoansByClientSync(clientId)
                .filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
            val existingPrimaryLoan = if (oldLoanId == null) existingActiveLoans.maxByOrNull { it.createdAt } else null

            val finalCreatedAt = System.currentTimeMillis()
            val skipSundays = binding.cbSkipSundays.isChecked
            val firstDueDate = if (hasDueDate) selectedDueDate else selectedStartDate

            val schedule = mutableListOf<LoanInstallmentEntity>()
            val syncManager = SyncManager(this@AddLoanActivity)

            if (existingPrimaryLoan != null) {
                // El cliente ya tiene un préstamo activo y no es una refinanciación: consolidar capital y cuotas
                val existingInsts = database.loanDao().getInstallmentsByLoanSync(existingPrimaryLoan.id)
                    .filter { !it.isDeleted }
                val nextNum = (existingInsts.maxOfOrNull { it.installmentNumber } ?: 0) + 1
                // Misma regla que "Aumentar deuda": cuotas reales, frecuencia y tasa efectiva al día.
                val newInstallments = if (!hasPaymentPlan || freq == "NONE") 1 else installments.coerceAtLeast(1)
                val updatedLoan = com.gomezmart.app.util.LoanDebtIncrease.merge(
                    existingPrimaryLoan, activeInstallmentCount = existingInsts.size,
                    addedAmount = amount, addedTotal = total, addedInstallments = newInstallments
                ).copy(isPersonal = isPersonalFunding, isSynced = false)
                database.loanDao().updateLoan(updatedLoan)

                existingActiveLoans.filter { it.id != existingPrimaryLoan.id }.forEach { old ->
                    database.loanDao().updateLoan(old.copy(status = "REFINANCED", isSynced = false))
                }

                LoanScheduleCalculator.buildSchedule(
                    total = total,
                    installments = installments,
                    frequency = freq,
                    hasPaymentPlan = hasPaymentPlan,
                    hasDueDate = hasDueDate,
                    firstDueDate = firstDueDate,
                    skipSundays = skipSundays,
                    firstNumber = nextNum
                ).forEach { s ->
                    schedule.add(LoanInstallmentEntity(
                        loanId = existingPrimaryLoan.id,
                        installmentNumber = s.number,
                        amount = s.amount,
                        dueDate = s.dueDate
                    ))
                }
                database.loanDao().insertInstallments(schedule)

                val firstAcc = allOriginAccounts.firstOrNull { it.id in selectedAccountIds }
                val increasePayment = LoanPaymentEntity(
                    loanId = existingPrimaryLoan.id,
                    installmentId = null,
                    amount = amount,
                    type = 1, // AUMENTO DE CAPITAL
                    accountId = firstAcc?.id ?: "",
                    accountName = firstAcc?.name ?: "",
                    isSynced = false
                )
                database.loanDao().insertPayment(increasePayment)

                syncManager.syncLoanToCloud(updatedLoan)
            } else {
                // Nuevo préstamo o refinanciación explícita
                existingActiveLoans.forEach { existing ->
                    database.loanDao().updateLoan(existing.copy(status = "REFINANCED", isSynced = false))
                }

                val loanId = UUID.randomUUID().toString()
                val loan = LoanEntity(
                    id = loanId,
                    clientId = clientId,
                    amount = amount,
                    interestRate = interest,
                    totalToPay = total,
                    installmentsCount = installments,
                    frequency = freq,
                    startDate = selectedStartDate,
                    createdAt = finalCreatedAt,
                    lateFeeAmount = lateFee,
                    graceDays = graceDays,
                    collateralDescription = collateralDesc,
                    collateralPhotoPath = collateralPhotoPath,
                    isPersonal = isPersonalFunding
                )
                database.loanDao().insertLoan(loan)

                database.loanDao().insertFundingSource(
                    LoanFundingSourceEntity(
                        loanId = loan.id,
                        isPersonal = isPersonalFunding,
                        updatedAt = System.currentTimeMillis()
                    )
                )

                LoanScheduleCalculator.buildSchedule(
                    total = total,
                    installments = installments,
                    frequency = freq,
                    hasPaymentPlan = hasPaymentPlan,
                    hasDueDate = hasDueDate,
                    firstDueDate = firstDueDate,
                    skipSundays = skipSundays
                ).forEach { s ->
                    schedule.add(LoanInstallmentEntity(
                        loanId = loanId,
                        installmentNumber = s.number,
                        amount = s.amount,
                        dueDate = s.dueDate
                    ))
                }
                database.loanDao().insertInstallments(schedule)

                oldLoanId?.let { id ->
                    val oldLoan = database.loanDao().getLoanById(id)
                    oldLoan?.let { 
                        val refLoan = it.copy(status = "REFINANCED", isSynced = false)
                        database.loanDao().updateLoan(refLoan)
                        syncManager.syncLoanToCloud(refLoan)
                    }
                }

                syncManager.syncLoanToCloud(loan)
            }

            val loanLog = MovementLogEntity(
                type = "LOAN_CREATED",
                title = tr(R.string.c_nuevo_prestamo_3),
                description = tr(R.string.c_prestamo_a_capital_total, clientName, CurrencyManager.format(amount, this@AddLoanActivity), CurrencyManager.format(total, this@AddLoanActivity)),
                value = CurrencyManager.format(amount, this@AddLoanActivity),
                colorHex = "#2563EB",
                iconRes = android.R.drawable.ic_menu_send
            )
            database.movementLogDao().insert(loanLog)
            syncManager.syncLogToCloud(loanLog)

            syncManager.scheduleOfflineSync()

            withContext(Dispatchers.Main) {
                Toast.makeText(this@AddLoanActivity, if (oldLoanId != null) tr(R.string.c_prestamo_refinanciado_en_gomezmart) else tr(R.string.c_prestamo_registrado_en_gomezmart), Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }
}
