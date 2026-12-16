package com.gomezmart.app.expenses

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.AccountsActivity
import com.gomezmart.app.R
import com.gomezmart.app.data.AccountEntity
import com.gomezmart.app.data.ExpenseCategoryEntity
import com.gomezmart.app.databinding.BottomSheetQuickExpenseBinding
import com.gomezmart.app.util.BitmapSampling
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.VoiceRecognitionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Hoja modal de registro ultrarrápido de gastos (2-3 toques) compartida por
 * Productos, Préstamos y Hotel.
 *
 * Incluye:
 *  - Cuadrícula visual de categorías personalizables con iconos y colores.
 *  - Calculadora integrada (+, -, decimales) sin necesidad de abrir el teclado del sistema.
 *  - Selector limpio de Cuenta/Billetera, Fecha y Programación/Recurrencia.
 *  - Dictado inteligente por Voz (offline instantáneo) y Escáner de Boletas/Yape con Gemini IA.
 *  - Soporte completo para Crear y Editar gastos existentes.
 */
class QuickExpenseBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetQuickExpenseBinding? = null
    private val binding get() = _binding!!

    private val repository by lazy { UnifiedExpenseRepository(requireContext()) }
    private var voiceHelper: VoiceRecognitionHelper? = null

    private var activeSystem: ExpenseSystemContext = ExpenseSystemContext.PRODUCTS
    private var isPersonal: Boolean = false
    private var editingItem: UnifiedExpenseItem? = null

    private var categories: List<ExpenseCategoryEntity> = emptyList()
    private var selectedCategory: ExpenseCategoryEntity? = null
    private var accounts: List<AccountEntity> = emptyList()
    private var selectedAccountId: String = ""
    private var selectedAccountName: String = ""

    private var selectedTimestamp: Long = System.currentTimeMillis()
    private var isScheduledFuture: Boolean = false
    private var recurrenceRule: String = "NONE" // NONE, WEEKLY, MONTHLY
    private var receiptPhotoPath: String = ""

    private var expression: String = ""
    private var pendingCameraFile: File? = null
    private lateinit var categoryAdapter: CategoryGridAdapter

    var onExpenseSaved: ((UnifiedExpenseItem) -> Unit)? = null

    companion object {
        const val TAG = "QuickExpenseBottomSheet"
        const val REQUEST_KEY = "quick_expense_saved"
        private const val ARG_SYSTEM = "arg_system"
        private const val ARG_EDIT_ID = "arg_edit_id"
        private const val ARG_INITIAL_PERSONAL = "arg_initial_personal"

        fun newInstance(
            system: ExpenseSystemContext,
            editExpenseId: String? = null,
            initialPersonal: Boolean = false
        ): QuickExpenseBottomSheet {
            return QuickExpenseBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_SYSTEM, system.code)
                    if (!editExpenseId.isNullOrBlank()) putString(ARG_EDIT_ID, editExpenseId)
                    putBoolean(ARG_INITIAL_PERSONAL, initialPersonal)
                }
            }
        }
    }

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoiceDictation()
        else Toast.makeText(requireContext(), tr(R.string.c_permiso_de_microfono_requerido_para_dict), Toast.LENGTH_SHORT).show()
    }

    private val pickGalleryImage = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) processReceiptUri(uri)
    }

    private val requestCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchCameraForReceipt()
        else Toast.makeText(requireContext(), tr(R.string.c_permiso_de_camara_requerido_para_tomar), Toast.LENGTH_SHORT).show()
    }

    private val takeCameraPhoto = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val file = pendingCameraFile
        if (ok && file != null && file.exists()) {
            processReceiptFile(file)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeSystem = ExpenseSystemContext.fromCode(arguments?.getString(ARG_SYSTEM))
        isPersonal = arguments?.getBoolean(ARG_INITIAL_PERSONAL, false) ?: false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetQuickExpenseBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
            isDraggable = true
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootQuickExpenseSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val baseBottom = (12 * resources.displayMetrics.density).toInt()
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + navBottom)
            insets
        }

        setupScopeToggle()
        setupCategoryGrid()
        setupChips()
        setupAiButtons()
        setupKeypad()

        val editId = arguments?.getString(ARG_EDIT_ID)
        loadInitialData(editId)
    }

    private fun setupScopeToggle() {
        binding.toggleScopeQuick.check(if (isPersonal) R.id.btnScopePersonal else R.id.btnScopeBusiness)
        binding.toggleScopeQuick.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val newPersonal = (checkedId == R.id.btnScopePersonal)
            if (newPersonal != isPersonal) {
                isPersonal = newPersonal
                reloadCategories()
            }
        }
    }

    private fun setupCategoryGrid() {
        categoryAdapter = CategoryGridAdapter(
            onCategorySelected = { cat ->
                selectedCategory = cat
                updateHeaderDisplay()
                binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            },
            onCategoryLongPress = { cat ->
                openCategoryEditor(cat)
            },
            onAddCategoryClick = {
                openCategoryEditor(null)
            }
        )
        binding.rvQuickCategories.layoutManager = GridLayoutManager(requireContext(), 4)
        binding.rvQuickCategories.adapter = categoryAdapter
    }

    private fun setupChips() {
        updateSystemChipLabel()
        binding.chipQuickSystem.setOnClickListener {
            if (editingItem != null) {
                Toast.makeText(requireContext(), tr(R.string.c_el_sistema_no_se_cambia_al), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val options = arrayOf("Tienda (Productos)", "Préstamos", "Hotel")
            val systems = arrayOf(ExpenseSystemContext.PRODUCTS, ExpenseSystemContext.LOANS, ExpenseSystemContext.HOTEL)
            val currentIdx = systems.indexOf(activeSystem).coerceAtLeast(0)
            AlertDialog.Builder(requireContext())
                .setTitle(tr(R.string.c_sistema_del_gasto))
                .setSingleChoiceItems(options, currentIdx) { dlg, which ->
                    activeSystem = systems[which]
                    updateSystemChipLabel()
                    reloadCategories()
                    dlg.dismiss()
                }
                .show()
        }

        binding.chipQuickAccount.setOnClickListener { showAccountPicker() }
        binding.chipQuickDate.setOnClickListener { showDateQuickPicker() }
        binding.chipQuickSchedule.setOnClickListener { showScheduleDialog() }
        binding.tvReceiptAttachedBadge.setOnClickListener { showReceiptOptionsDialog() }
    }

    private fun setupAiButtons() {
        binding.btnQuickVoiceAi.setOnClickListener {
            val granted = ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) startVoiceDictation()
            else requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        binding.btnQuickScanReceipt.setOnClickListener {
            val options = arrayOf(tr(R.string.c_tomar_foto_de_boleta_ticket), tr(R.string.c_elegir_captura_yape_plin_galeria))
            AlertDialog.Builder(requireContext())
                .setTitle(tr(R.string.c_escanear_gasto_con_nexi_ia))
                .setItems(options) { _, which ->
                    if (which == 0) launchCameraForReceipt()
                    else pickGalleryImage.launch("image/*")
                }
                .show()
        }
    }

    private fun setupKeypad() {
        val append: (String) -> Unit = { token ->
            expression = ExpenseCalculatorEngine.appendToken(expression, token)
            updateAmountDisplay()
            binding.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        binding.key0.setOnClickListener { append("0") }
        binding.key00.setOnClickListener { append("00") }
        binding.key1.setOnClickListener { append("1") }
        binding.key2.setOnClickListener { append("2") }
        binding.key3.setOnClickListener { append("3") }
        binding.key4.setOnClickListener { append("4") }
        binding.key5.setOnClickListener { append("5") }
        binding.key6.setOnClickListener { append("6") }
        binding.key7.setOnClickListener { append("7") }
        binding.key8.setOnClickListener { append("8") }
        binding.key9.setOnClickListener { append("9") }
        binding.keyDot.setOnClickListener { append(".") }
        binding.keyPlus.setOnClickListener { append("+") }
        binding.keyMinus.setOnClickListener { append("-") }

        binding.keyBack.setOnClickListener {
            expression = ExpenseCalculatorEngine.backspace(expression)
            updateAmountDisplay()
        }
        binding.keyBack.setOnLongClickListener {
            expression = ""
            updateAmountDisplay()
            true
        }

        binding.btnQuickSave.setOnClickListener {
            if (ExpenseCalculatorEngine.hasPendingOperator(expression)) {
                val evaluated = ExpenseCalculatorEngine.evaluate(expression)
                if (evaluated != null) {
                    expression = ExpenseCalculatorEngine.formatEditableResult(evaluated)
                    updateAmountDisplay()
                    return@setOnClickListener
                }
            }
            saveExpenseNow()
        }
    }

    private fun loadInitialData(editExpenseId: String?) {
        lifecycleScope.launch {
            accounts = repository.getAccounts()

            if (!editExpenseId.isNullOrBlank()) {
                val loaded = repository.getExpenseById(editExpenseId, activeSystem)
                if (loaded != null) {
                    editingItem = loaded
                    activeSystem = loaded.system
                    isPersonal = loaded.isPersonal
                    selectedAccountId = loaded.accountId
                    selectedAccountName = loaded.accountName
                    selectedTimestamp = loaded.timestamp
                    isScheduledFuture = !loaded.isPaid
                    recurrenceRule = loaded.recurrenceRule
                    receiptPhotoPath = loaded.receiptPhotoPath
                    expression = ExpenseCalculatorEngine.formatEditableResult(loaded.amount)
                    binding.toggleScopeQuick.check(if (isPersonal) R.id.btnScopePersonal else R.id.btnScopeBusiness)
                    binding.etQuickNote.setText(loaded.concept)
                    updateSystemChipLabel()
                    updateReceiptBadge()
                }
            }

            updateAccountChipLabel()
            updateDateChipLabel()
            updateScheduleChipState()
            reloadCategories(preselectName = editingItem?.category)
            updateAmountDisplay()
        }
    }

    private fun reloadCategories(preselectName: String? = null) {
        lifecycleScope.launch {
            categories = repository.getCategoriesFor(activeSystem, isPersonal)
            val targetName = preselectName ?: selectedCategory?.name
            selectedCategory = categories.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
                ?: categories.firstOrNull()
            categoryAdapter.submit(categories, selectedCategory?.id)
            updateHeaderDisplay()
        }
    }

    private fun updateSystemChipLabel() {
        binding.chipQuickSystem.text = activeSystem.badgeLabel
    }

    private fun updateAccountChipLabel() {
        val currentAcc = accounts.firstOrNull { it.id == selectedAccountId }
        binding.chipQuickAccount.text = when {
            currentAcc != null -> "${currentAcc.name} · ${CurrencyManager.format(currentAcc.balance, requireContext())}"
            selectedAccountName.isNotBlank() -> selectedAccountName
            else -> "Efectivo"
        }
    }

    private fun updateDateChipLabel() {
        val now = System.currentTimeMillis()
        val label = ExpenseAnalyticsEngine.formatPeriodLabel(ExpensePeriodFilter.DAY, selectedTimestamp, now)
        binding.chipQuickDate.text = label
    }

    private fun updateScheduleChipState() {
        binding.chipQuickSchedule.isChecked = isScheduledFuture || recurrenceRule != "NONE"
        binding.chipQuickSchedule.text = when {
            recurrenceRule == "MONTHLY" -> "Mensual"
            recurrenceRule == "WEEKLY" -> "Semanal"
            isScheduledFuture -> "Programado"
            else -> "Programar"
        }
    }

    private fun updateReceiptBadge() {
        binding.tvReceiptAttachedBadge.visibility = if (receiptPhotoPath.isNotBlank()) View.VISIBLE else View.GONE
    }

    private fun updateHeaderDisplay() {
        val cat = selectedCategory
        val scopeTxt = if (isPersonal) "Personal" else activeSystem.badgeLabel
        binding.tvSelectedCategoryLabel.text = "${cat?.name ?: "Otros"} · $scopeTxt"
        val colorInt = runCatching { Color.parseColor(cat?.colorHex ?: "#7C3AED") }
            .getOrDefault(ContextCompat.getColor(requireContext(), R.color.purple_600))
        binding.tvSelectedCategoryLabel.setTextColor(colorInt)
        binding.btnQuickSave.setBackgroundColor(colorInt)
    }

    private fun updateAmountDisplay() {
        val prefix = CurrencyManager.getPrefix(requireContext())
        val hasOp = ExpenseCalculatorEngine.hasPendingOperator(expression)
        val evaluated = ExpenseCalculatorEngine.evaluate(expression)

        if (hasOp) {
            binding.tvCalcExpression.visibility = View.VISIBLE
            binding.tvCalcExpression.text = ExpenseCalculatorEngine.formatDisplayExpression(expression)
            binding.tvCalcAmount.text = if (evaluated != null) {
                "$prefix${ExpenseCalculatorEngine.formatEditableResult(evaluated)}"
            } else {
                "${prefix}0"
            }
            binding.btnQuickSave.text = tr(R.string.c_calcular)
        } else {
            binding.tvCalcExpression.visibility = View.GONE
            binding.tvCalcAmount.text = if (expression.isBlank()) "${prefix}0" else "$prefix$expression"
            binding.btnQuickSave.text = if (editingItem != null) "✓ Actualizar" else "✓ Listo"
        }
    }

    private fun showAccountPicker() {
        val labels = mutableListOf(tr(R.string.c_efectivo_sin_descontar_cuenta))
        accounts.forEach { acc ->
            val bank = acc.bankName.takeIf { it.isNotBlank() && !it.equals(acc.name, true) }?.let { " ($it)" } ?: ""
            labels.add("💳 ${acc.name}$bank — ${CurrencyManager.format(acc.balance, requireContext())}")
        }
        labels.add("➕ Administrar / crear cuenta...")

        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_cuenta_de_origen))
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        selectedAccountId = ""
                        selectedAccountName = ""
                        updateAccountChipLabel()
                    }
                    labels.lastIndex -> {
                        startActivity(Intent(requireContext(), AccountsActivity::class.java))
                    }
                    else -> {
                        val acc = accounts[which - 1]
                        selectedAccountId = acc.id
                        selectedAccountName = acc.name
                        updateAccountChipLabel()
                    }
                }
            }
            .show()
    }

    private fun showDateQuickPicker() {
        val options = arrayOf("Hoy", "Ayer", "Elegir otra fecha...")
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_fecha_del_gasto))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        selectedTimestamp = System.currentTimeMillis()
                        updateDateChipLabel()
                    }
                    1 -> {
                        selectedTimestamp = System.currentTimeMillis() - 86_400_000L
                        updateDateChipLabel()
                    }
                    2 -> openDatePickerDialog { picked ->
                        selectedTimestamp = picked
                        updateDateChipLabel()
                    }
                }
            }
            .show()
    }

    private fun showScheduleDialog() {
        val options = arrayOf(
            "Pagado ahora (inmediato)",
            tr(R.string.c_programar_pago_futuro_recordatorio_unico),
            "Gasto fijo mensual (recordatorio recurrente)",
            "Gasto fijo semanal (recordatorio recurrente)"
        )
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_programacion_y_recordatorio))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        isScheduledFuture = false
                        recurrenceRule = "NONE"
                        updateScheduleChipState()
                    }
                    1 -> {
                        openDatePickerDialog(minToday = true) { picked ->
                            selectedTimestamp = picked
                            isScheduledFuture = true
                            recurrenceRule = "NONE"
                            updateDateChipLabel()
                            updateScheduleChipState()
                        }
                    }
                    2 -> {
                        openDatePickerDialog(minToday = true) { picked ->
                            selectedTimestamp = picked
                            isScheduledFuture = true
                            recurrenceRule = "MONTHLY"
                            updateDateChipLabel()
                            updateScheduleChipState()
                        }
                    }
                    3 -> {
                        openDatePickerDialog(minToday = true) { picked ->
                            selectedTimestamp = picked
                            isScheduledFuture = true
                            recurrenceRule = "WEEKLY"
                            updateDateChipLabel()
                            updateScheduleChipState()
                        }
                    }
                }
            }
            .show()
    }

    private fun openDatePickerDialog(minToday: Boolean = false, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = selectedTimestamp }
        val picker = DatePickerDialog(
            requireContext(),
            { _, year, month, day ->
                val chosen = Calendar.getInstance().apply {
                    set(year, month, day, 10, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                onPicked(chosen.timeInMillis)
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        )
        if (minToday) picker.datePicker.minDate = System.currentTimeMillis() - 3600_000L
        picker.show()
    }

    private fun openCategoryEditor(existing: ExpenseCategoryEntity?) {
        val editor = CategoryEditorBottomSheet.newInstance(activeSystem, isPersonal, existing)
        editor.onCategorySaved = { saved ->
            reloadCategories(preselectName = saved.name)
        }
        editor.onCategoryDeleted = {
            reloadCategories()
        }
        editor.show(childFragmentManager, "CategoryEditor")
    }

    // =========================================================================
    // IA: DICTADO POR VOZ + ESCÁNER DE BOLETAS / CAPTURAS YAPE-PLIN
    // =========================================================================

    private fun startVoiceDictation() {
        val ctx = context ?: return
        if (voiceHelper == null) {
            voiceHelper = VoiceRecognitionHelper(ctx)
        }
        voiceHelper?.startListening { spokenText ->
            val catNames = categories.map { it.name }
            val draft = ExpenseSmartParser.parseVoiceTextOffline(spokenText, catNames)
            applyParsedDraft(draft, fallbackText = spokenText)
        }
    }

    private fun launchCameraForReceipt() {
        val ctx = requireContext()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        try {
            val dir = File(ctx.filesDir, "expense_receipts").apply { mkdirs() }
            val file = File(dir, "receipt_${System.currentTimeMillis()}.jpg")
            pendingCameraFile = file
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", file)
            takeCameraPhoto.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(ctx, tr(R.string.c_no_se_pudo_abrir_la_camara_2, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun processReceiptUri(uri: Uri) {
        lifecycleScope.launch {
            val savedFile = withContext(Dispatchers.IO) {
                try {
                    val dir = File(requireContext().filesDir, "expense_receipts").apply { mkdirs() }
                    val outFile = File(dir, "receipt_${System.currentTimeMillis()}.jpg")
                    requireContext().contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                    outFile
                } catch (_: Exception) {
                    null
                }
            }
            if (savedFile != null && savedFile.exists()) {
                processReceiptFile(savedFile)
            } else {
                Toast.makeText(requireContext(), tr(R.string.c_no_se_pudo_leer_la_imagen), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun processReceiptFile(file: File) {
        receiptPhotoPath = file.absolutePath
        updateReceiptBadge()
        showAiBanner(loading = true, message = tr(R.string.c_analizando_boleta_captura_con_nexi_ia))

        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                // Nexi IA reduce la boleta a 1024 px: no hace falta cargar la foto completa.
                BitmapSampling.decodeFile(file.absolutePath, 1024)
            }
            if (bitmap == null) {
                showAiBanner(loading = false, message = tr(R.string.c_comprobante_adjuntado_ingresa_el_monto))
                return@launch
            }
            val allCatNames = (categories.map { it.name } +
                ExpenseCategoryCatalog.defaultCategoriesFor(activeSystem, true).map { it.name } +
                ExpenseCategoryCatalog.defaultCategoriesFor(activeSystem, false).map { it.name }).distinct()

            val draft = ExpenseSmartParser.parseReceiptImageWithGemini(
                context = requireContext(),
                bitmap = bitmap,
                availableCategories = allCatNames
            )
            if (draft != null) {
                applyParsedDraft(draft, fallbackText = "")
            } else {
                showAiBanner(loading = false, message = tr(R.string.c_comprobante_adjuntado_revisa_o_escribe_e))
            }
        }
    }

    private fun applyParsedDraft(draft: ParsedExpenseDraft, fallbackText: String) {
        if (draft.isPersonal != null && draft.isPersonal != isPersonal) {
            isPersonal = draft.isPersonal
            binding.toggleScopeQuick.check(if (isPersonal) R.id.btnScopePersonal else R.id.btnScopeBusiness)
            reloadCategories(preselectName = draft.category)
        } else if (!draft.category.isNullOrBlank()) {
            val match = categories.firstOrNull { it.name.equals(draft.category, ignoreCase = true) }
            if (match != null) {
                selectedCategory = match
                categoryAdapter.submit(categories, match.id)
                updateHeaderDisplay()
            }
        }

        if (draft.amount != null && draft.amount > 0.0) {
            expression = ExpenseCalculatorEngine.formatEditableResult(draft.amount)
            updateAmountDisplay()
        }

        val note = draft.concept?.takeIf { it.isNotBlank() } ?: fallbackText
        if (note.isNotBlank()) {
            binding.etQuickNote.setText(note)
        }

        if (!draft.accountHint.isNullOrBlank() && accounts.isNotEmpty()) {
            val acc = accounts.firstOrNull {
                it.name.contains(draft.accountHint, ignoreCase = true) ||
                    it.bankName.contains(draft.accountHint, ignoreCase = true)
            }
            if (acc != null) {
                selectedAccountId = acc.id
                selectedAccountName = acc.name
                updateAccountChipLabel()
            }
        }

        if (draft.timestamp != null) {
            selectedTimestamp = draft.timestamp
            updateDateChipLabel()
        }

        val amountSummary = draft.amount?.let { CurrencyManager.format(it, requireContext()) } ?: "sin monto"
        showAiBanner(
            loading = false,
            message = tr(R.string.c_revisa_y_pulsa_listo, draft.sourceLabel, draft.category ?: "Gasto", amountSummary)
        )
    }

    private fun showAiBanner(loading: Boolean, message: String) {
        if (_binding == null) return
        binding.layoutAiStatusBanner.visibility = View.VISIBLE
        binding.progressAiParsing.visibility = if (loading) View.VISIBLE else View.GONE
        binding.tvAiStatusText.text = message
    }

    private fun showReceiptOptionsDialog() {
        val options = arrayOf("Ver comprobante adjunto", "Quitar comprobante")
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_comprobante_adjunto))
            .setItems(options) { _, which ->
                if (which == 0) {
                    val bmp = BitmapSampling.decodeFile(receiptPhotoPath, 1600)
                    if (bmp != null) {
                        val iv = ImageView(requireContext()).apply {
                            setImageBitmap(bmp)
                            adjustViewBounds = true
                            setPadding(24, 24, 24, 24)
                        }
                        AlertDialog.Builder(requireContext())
                            .setView(iv)
                            .setPositiveButton(tr(R.string.c_cerrar), null)
                            .show()
                    }
                } else {
                    receiptPhotoPath = ""
                    updateReceiptBadge()
                }
            }
            .show()
    }

    private fun saveExpenseNow() {
        val amount = ExpenseCalculatorEngine.evaluate(expression) ?: 0.0
        if (amount <= 0.0) {
            Toast.makeText(requireContext(), tr(R.string.c_ingresa_un_monto_mayor_a_0), Toast.LENGTH_SHORT).show()
            return
        }
        val cat = selectedCategory
        val categoryName = cat?.name?.ifBlank { "Otros" } ?: "Otros"
        val note = binding.etQuickNote.text?.toString()?.trim().orEmpty()
        val concept = note.ifBlank { categoryName }

        binding.btnQuickSave.isEnabled = false
        val draft = UnifiedExpenseItem(
            id = editingItem?.id ?: "",
            system = activeSystem,
            concept = concept,
            category = categoryName,
            iconKey = cat?.iconKey ?: ExpenseCategoryCatalog.inferKeyAndColor(categoryName).first,
            colorHex = cat?.colorHex ?: ExpenseCategoryCatalog.inferKeyAndColor(categoryName).second,
            amount = amount,
            timestamp = selectedTimestamp,
            isPersonal = isPersonal,
            accountId = selectedAccountId,
            accountName = selectedAccountName,
            isPaid = !isScheduledFuture,
            isRecurring = recurrenceRule != "NONE",
            recurrenceRule = recurrenceRule,
            scheduledDate = if (isScheduledFuture) selectedTimestamp else 0L,
            receiptPhotoPath = receiptPhotoPath,
            isSynced = false
        )

        lifecycleScope.launch {
            try {
                val saved = repository.upsertExpense(draft, existingBefore = editingItem)
                binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val msg = when {
                    editingItem != null -> "✅ Gasto actualizado"
                    !saved.isPaid -> "⏰ Gasto programado (${SimpleDateFormat("dd/MM", Locale.getDefault()).format(Date(saved.scheduledDate))})"
                    else -> "✅ Gasto guardado (${CurrencyManager.format(saved.amount, requireContext())})"
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                onExpenseSaved?.invoke(saved)
                parentFragmentManager.setFragmentResult(REQUEST_KEY, bundleOf("expense_id" to saved.id, "system" to saved.system.code))
                dismiss()
            } catch (e: Exception) {
                binding.btnQuickSave.isEnabled = true
                Toast.makeText(requireContext(), tr(R.string.c_error_al_guardar, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroyView() {
        voiceHelper?.destroy()
        voiceHelper = null
        _binding = null
        super.onDestroyView()
    }

    // =========================================================================
    // ADAPTER CUADRÍCULA DE CATEGORÍAS (4 COLUMNAS + BOTÓN CREAR)
    // =========================================================================

    private class CategoryGridAdapter(
        private val onCategorySelected: (ExpenseCategoryEntity) -> Unit,
        private val onCategoryLongPress: (ExpenseCategoryEntity) -> Unit,
        private val onAddCategoryClick: () -> Unit
    ) : RecyclerView.Adapter<CategoryGridAdapter.VH>() {

        private var items: List<ExpenseCategoryEntity> = emptyList()
        private var selectedId: String? = null

        fun submit(list: List<ExpenseCategoryEntity>, activeId: String?) {
            items = list
            selectedId = activeId
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val card: MaterialCardView = view.findViewById(R.id.cardCategoryIcon)
            val icon: ImageView = view.findViewById(R.id.ivCategoryIcon)
            val label: TextView = view.findViewById(R.id.tvCategoryName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_expense_category_grid, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = items.size + 1

        override fun onBindViewHolder(holder: VH, position: Int) {
            if (position == items.size) {
                holder.label.text = tr(R.string.c_crear)
                holder.icon.setImageResource(R.drawable.ic_exp_add)
                val slate = ContextCompat.getColor(holder.itemView.context, R.color.slate_600)
                val bg = ContextCompat.getColor(holder.itemView.context, R.color.slate_100)
                holder.card.setCardBackgroundColor(bg)
                holder.card.strokeColor = ContextCompat.getColor(holder.itemView.context, R.color.slate_300)
                holder.icon.setColorFilter(slate)
                holder.itemView.setOnClickListener { onAddCategoryClick() }
                holder.itemView.setOnLongClickListener(null)
                return
            }

            val cat = items[position]
            val isSelected = cat.id == selectedId
            val accent = runCatching { Color.parseColor(cat.colorHex) }.getOrDefault(Color.parseColor("#7C3AED"))
            val resId = ExpenseCategoryCatalog.resolveIconRes(cat.iconKey, cat.name)

            holder.label.text = cat.name
            holder.icon.setImageResource(resId)
            if (isSelected) {
                holder.card.setCardBackgroundColor(accent)
                holder.card.strokeColor = accent
                holder.icon.setColorFilter(Color.WHITE)
                holder.label.setTextColor(accent)
            } else {
                holder.card.setCardBackgroundColor(
                    Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent))
                )
                holder.card.strokeColor = Color.TRANSPARENT
                holder.icon.setColorFilter(accent)
                holder.label.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.slate_700))
            }

            holder.itemView.setOnClickListener {
                selectedId = cat.id
                notifyDataSetChanged()
                onCategorySelected(cat)
            }
            holder.itemView.setOnLongClickListener {
                onCategoryLongPress(cat)
                true
            }
        }
    }
}
