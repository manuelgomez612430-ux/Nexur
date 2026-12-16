package com.gomezmart.app.fragment

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.gomezmart.app.AccountsActivity
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.CommitmentsActivity
import com.gomezmart.app.MainActivity
import com.gomezmart.app.MovementsActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.LoanBudgetEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.databinding.FragmentLoansHomeBinding
import com.gomezmart.app.util.BillingManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import com.gomezmart.app.util.tr

class LoansHomeFragment : Fragment() {

    private var _binding: FragmentLoansHomeBinding? = null
    private val binding get() = _binding!!
    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private val registrations = mutableListOf<ListenerRegistration>()
    private var syncEventsJob: kotlinx.coroutines.Job? = null
    private var budgetJob: Job? = null
    private var dashboardJob: Job? = null
    private var billingManager: BillingManager? = null
    private var isStoreVerified: Boolean = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentLoansHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupToolbar()
        setupListeners()
        setupPlanProButton()
        com.gomezmart.app.dialog.AiCreditsStoreSheet.bindChip(this, binding.btnAiCreditsChip) { billingManager }
        loadDashboardData()
        loadBudgetData()
        renderMarketHero()
        binding.scrollLoansHome.post {
            _binding?.scrollLoansHome?.scrollTo(0, 0)
        }
    }

    override fun onStart() {
        super.onStart()
        if (registrations.isEmpty()) {
            attachPlanProListener()
        }
        syncEventsJob?.cancel()
        syncEventsJob = viewLifecycleOwner.lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.LOANS ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    if (_binding != null) {
                        loadBudgetData()
                        loadDashboardData()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePlanProButtonUI()
        loadDashboardData()
        loadBudgetData()
        refreshHeaderUserName()
        renderMarketHero()
        (activity as? MainActivity)?.refreshGlobalNexiVisibility()
    }

    fun refreshFromCopilot() {
        if (!isAdded || _binding == null) return
        loadDashboardData()
        loadBudgetData()
    }

    /** Actualiza el nombre mostrado en la cabecera. */
    private fun refreshHeaderUserName() {
        if (_binding == null) return
        val prefs = context?.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE) ?: return
        val user = FirebaseAuth.getInstance().currentUser
        binding.tvHeaderUserName.text = prefs.getString("user_full_name", null)
            ?: user?.displayName
            ?: "Usuario"
    }

    private fun setupPlanProButton() {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        if (isCollab) {
            binding.btnLoansPlanPro.visibility = View.GONE
            return
        }

        binding.btnLoansPlanPro.visibility = View.VISIBLE
        binding.btnLoansPlanPro.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest("obtener el Plan Profesional y la insignia oficial") == true) return@setOnClickListener
            val hasCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
            val activeTier = BillingManager.getActiveTier(ctx)
            if (hasCourtesy) {
                com.gomezmart.app.util.CourtesyExperienceManager.showCourtesyExperienceDialog(
                    requireActivity(),
                    isFirstCelebration = false
                )
            } else if (isStoreVerified || activeTier != BillingManager.TIER_FREE) {
                showVerifiedStoreInfoDialog()
            } else {
                showSubscriptionBottomSheet()
            }
        }

        billingManager = BillingManager(ctx) { verified, _ ->
            isStoreVerified = verified
            if (_binding != null && isAdded) activity?.runOnUiThread { updatePlanProButtonUI() }
        }
        billingManager?.startConnection()
        updatePlanProButtonUI()
    }

    private fun attachPlanProListener() {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        if (bizPrefs.getBoolean("is_collaborator_mode", false)) return
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (!uid.isNullOrEmpty() && !SyncManager(ctx).isGuestUser()) {
            val reg = FirebaseFirestore.getInstance().collection("users").document(uid)
                .collection("settings").document("LOANS")
                .addSnapshotListener { doc, _ ->
                    val safeCtx = context ?: return@addSnapshotListener
                    if (doc != null && doc.exists()) {
                        isStoreVerified = doc.getBoolean("is_verified") ?: false
                        val tier = doc.getString("subscription_tier")
                        if (!tier.isNullOrEmpty()) {
                            safeCtx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                                .putString("subscription_tier", tier)
                                .apply()
                        }
                        if (_binding != null && isAdded) updatePlanProButtonUI()
                    }
                }
            registrations.add(reg)
        }
    }

    fun refreshPlanStatus() {
        if (_binding != null && isAdded) updatePlanProButtonUI()
    }

    private fun updatePlanProButtonUI() {
        val ctx = context ?: return
        val hasCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
        val tier = BillingManager.getActiveTier(ctx)
        val hasActivePlan = hasCourtesy || tier != BillingManager.TIER_FREE
        if (hasActivePlan) {
            binding.btnLoansPlanPro.text = when {
                hasCourtesy -> com.gomezmart.app.util.CourtesyExperienceManager.formatCompactCountdownBadge(ctx)
                tier == BillingManager.TIER_VIP_30 -> "👑 Plan Empresarial Activo ✔"
                else -> "🛡️ Plan Profesional Activo ✔"
            }
            val textColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.amber_700 else R.color.emerald_700
            val strokeColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.orange_200 else R.color.emerald_200
            val bgColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.amber_50 else R.color.emerald_50
            binding.btnLoansPlanPro.setTextColor(ContextCompat.getColor(ctx, textColorRes))
            binding.btnLoansPlanPro.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, strokeColorRes))
            binding.btnLoansPlanPro.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColorRes))
        } else {
            binding.btnLoansPlanPro.text = tr(R.string.c_comprar_plan_profesional)
            binding.btnLoansPlanPro.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
            binding.btnLoansPlanPro.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_200))
            binding.btnLoansPlanPro.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_50))
        }
    }

    private fun showSubscriptionBottomSheet() {
        val act = activity ?: return
        BillingManager.showSubscriptionBottomSheet(act, billingManager)
    }

    private fun showVerifiedStoreInfoDialog() {
        val act = activity ?: return
        com.gomezmart.app.util.CourtesyExperienceManager.showActivePlanDashboardSheet(
            activity = act,
            billingManager = billingManager,
            isFirstCelebration = false
        )
    }

    private fun loadBudgetData() {
        val dbInstance = database ?: return
        budgetJob?.cancel()
        budgetJob = viewLifecycleOwner.lifecycleScope.launch {
            dbInstance.loanDao().getLatestBudget().collectLatest { budget ->
                if (budget == null) {
                    binding.tvBudgetTitle.text = tr(R.string.c_presupuesto_operativo)
                    binding.tvBudgetRemaining.text = com.gomezmart.app.util.CurrencyManager.format(0.0, requireContext())
                    binding.tvBudgetRemaining.setTextColor(Color.parseColor("#64748B"))
                    binding.tvBudgetDetail.text = tr(R.string.c_sin_presupuesto_activo_pulsa_ajustar_cap)
                    binding.progressBudget.progress = 0
                    binding.progressBudget.setIndicatorColor(Color.parseColor("#94A3B8"))
                    return@collectLatest
                }

                val loansFlow = dbInstance.loanDao().getAllLoans()
                val expensesFlow = dbInstance.loanDao().getAllExpenses()
                val paymentsFlow = dbInstance.loanDao().getAllPaymentsFlowV2()
                val installmentsFlow = dbInstance.loanDao().getAllInstallmentsFlow()

                combine(loansFlow, expensesFlow, paymentsFlow, installmentsFlow) { loans, expenses, payments, installments ->
                    val loansMap = loans.associateBy { it.id }
                    val startTime = budget.startDate

                    // 1. Calcular Ganancia Cobrada del negocio dentro del periodo del presupuesto
                    var collectedProfit = 0.0
                    payments
                        .filter { !it.isDeleted && it.type == 0 && (startTime == 0L || it.timestamp >= startTime) }
                        .forEach { p ->
                            val loan = loansMap[p.loanId]
                            if (loan != null && !loan.isDeleted && !loan.isPersonal) {
                                val profitRatio = if (loan.totalToPay > 0.0) (loan.totalToPay - loan.amount) / loan.totalToPay else 0.0
                                collectedProfit += (p.amount * profitRatio) + p.lateFeeAmount
                            }
                        }

                    // 2. Calcular Capital en la Calle ACTUAL (Basado en el principal del préstamo menos lo pagado a capital)
                    var capitalInStreet = 0.0
                    val paidByLoan = HashMap<String, Double>()
                    installments.forEach { if (!it.isDeleted) paidByLoan[it.loanId] = (paidByLoan[it.loanId] ?: 0.0) + it.amountPaid }
                    val activeBusinessLoans = loans.filter { !it.isDeleted && !it.isPersonal && (it.status == "ACTIVE" || it.status == "OVERDUE") && (budget.startDate == 0L || it.startDate >= budget.startDate) }
                    activeBusinessLoans.forEach { loan ->
                        val totalPaidToLoan = paidByLoan[loan.id] ?: 0.0
                        val totalToPay = loan.totalToPay
                        val interestRatio = if (totalToPay > 0.0) (totalToPay - loan.amount) / totalToPay else 0.0
                        val capitalRatio = 1.0 - interestRatio
                        val capitalPaid = totalPaidToLoan * capitalRatio
                        val remCapital = (loan.amount - capitalPaid).coerceAtLeast(0.0)
                        capitalInStreet += remCapital
                    }

                    // Se muestra el capital real; antes se reemplazaba por el capital base si estaba a ±10-30 %.

                    // 3. Gastos registrados DESDE que se inició este presupuesto
                    // FILTRAR: Solo gastos de negocio (No personales)
                    val totalSpent = expenses.filter { !it.isDeleted && it.timestamp >= startTime && !it.isPersonal }.sumOf { it.amount }
                    
                    // 4. Calcular presupuesto disponible y uso
                    // El capital total disponible para el negocio es Presupuesto + Ganancias
                    val totalCapital = budget.amount + collectedProfit
                    
                    // El capital usado es lo que está prestado actualmente + gastos del periodo
                    val used = capitalInStreet + totalSpent
                    
                    // Lo disponible es el capital total menos lo que ya está fuera
                    val remaining = (totalCapital - used).coerceAtLeast(0.0)
                    
                    val percent = if (totalCapital > 0) (used / totalCapital * 100).toInt() else 0

                    withContext(Dispatchers.Main) {
                        if (_binding == null) return@withContext
                        
                        binding.tvBudgetTitle.text = tr(R.string.c_presupuesto, if(budget.period == "MONTHLY") "Mensual" else "Semanal")
                        binding.tvBudgetRemaining.text = tr(R.string.c_disponibles, com.gomezmart.app.util.CurrencyManager.format(remaining, requireContext()))
                        binding.tvBudgetDetail.text = tr(R.string.c_has_usado_de, com.gomezmart.app.util.CurrencyManager.format(used, requireContext()), com.gomezmart.app.util.CurrencyManager.format(totalCapital, requireContext()))
                        
                        binding.progressBudget.progress = percent.coerceIn(0, 100)
                        if (percent >= 90) {
                            binding.progressBudget.setIndicatorColor(android.graphics.Color.parseColor("#DC2626"))
                            binding.tvBudgetRemaining.setTextColor(android.graphics.Color.parseColor("#DC2626"))
                        } else {
                            binding.progressBudget.setIndicatorColor(android.graphics.Color.parseColor("#059669"))
                            binding.tvBudgetRemaining.setTextColor(android.graphics.Color.parseColor("#059669"))
                        }
                    }
                }.collectLatest { }
            }
        }
    }

    private fun showBudgetConfigDialog() {
        val dbInstance = database ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val currentBudget = withContext(Dispatchers.IO) {
                dbInstance.loanDao().getLatestBudgetOnce()
            }
            
            withContext(Dispatchers.Main) {
                val layout = LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(60, 40, 60, 20)
                }
                
                val tvCurrentInfo = TextView(requireContext()).apply {
                    text = if (currentBudget != null) "Capital actual en marcha: ${com.gomezmart.app.util.CurrencyManager.format(currentBudget.amount, requireContext())}" else "No hay presupuesto activo."
                    textSize = 12f
                    setTextColor(Color.parseColor("#059669"))
                    setPadding(0, 0, 0, 10)
                }

                val toggleModeGroup = MaterialButtonToggleGroup(requireContext()).apply {
                    id = View.generateViewId()
                    isSingleSelection = true
                    isSelectionRequired = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 5, 0, 15) }
                }

                val btnModeBase = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = View.generateViewId()
                    text = tr(R.string.c_definir_base)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnModeInject = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = View.generateViewId()
                    text = tr(R.string.c_inyeccion_extra)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                toggleModeGroup.addView(btnModeBase)
                toggleModeGroup.addView(btnModeInject)
                toggleModeGroup.check(btnModeBase.id)

                val tvExplanation = TextView(requireContext()).apply {
                    text = tr(R.string.c_ingresa_tu_capital_total_de_inversion)
                    textSize = 13f
                    setTextColor(Color.GRAY)
                    setPadding(0, 0, 0, 15)
                }

                val etAmount = EditText(requireContext()).apply {
                    hint = tr(R.string.c_ej_1500_00)
                    setTextColor(Color.BLACK)
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    currentBudget?.let { 
                        setText(it.amount.toString())
                        setSelection(text.length)
                    }
                }

                toggleModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
                    if (isChecked) {
                        if (checkedId == btnModeInject.id) {
                            etAmount.setText("")
                            etAmount.hint = tr(R.string.c_monto_a_inyectar_ej_500_00)
                            tvExplanation.text = tr(R.string.c_inyeccion_de_capital_operativo_ingresa_e)
                        } else {
                            currentBudget?.let { etAmount.setText(it.amount.toString()) }
                            etAmount.hint = tr(R.string.c_nuevo_capital_total_ej_2000_00)
                            tvExplanation.text = tr(R.string.c_ingresa_tu_capital_total_de_inversion)
                        }
                    }
                }

                val toggleGroup = MaterialButtonToggleGroup(requireContext()).apply {
                    id = View.generateViewId()
                    isSingleSelection = true
                    isSelectionRequired = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 20, 0, 20) }
                }

                val btnWeekly = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = View.generateViewId()
                    text = tr(R.string.c_semanal)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnMonthly = MaterialButton(requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    id = View.generateViewId()
                    text = tr(R.string.c_mensual)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                toggleGroup.addView(btnWeekly)
                toggleGroup.addView(btnMonthly)
                
                if (currentBudget?.period == "WEEKLY") toggleGroup.check(btnWeekly.id)
                else toggleGroup.check(btnMonthly.id)

                val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                val savedIgnorePast = prefs.getBoolean("budget_ignore_past_loans", true)

                val cbResetPeriod = MaterialCheckBox(requireContext()).apply {
                    val initialAmt = etAmount.text.toString().toDoubleOrNull() ?: 0.0
                    text = tr(R.string.c_iniciar_presupuesto_desde_hoy_libres, com.gomezmart.app.util.CurrencyManager.format(initialAmt, requireContext()))
                    isChecked = savedIgnorePast
                    setPadding(0, 20, 0, 10)
                }

                etAmount.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        val currentAmt = s?.toString()?.toDoubleOrNull() ?: 0.0
                        cbResetPeriod.text = tr(R.string.c_iniciar_presupuesto_desde_hoy_libres, com.gomezmart.app.util.CurrencyManager.format(currentAmt, requireContext()))
                    }
                    override fun afterTextChanged(s: Editable?) {}
                })

                layout.addView(tvCurrentInfo)
                layout.addView(TextView(requireContext()).apply { text = "Modo de Ajuste:"; setPadding(0,5,0,5); setTextColor(Color.BLACK); setTypeface(null, android.graphics.Typeface.BOLD) })
                layout.addView(toggleModeGroup)
                layout.addView(tvExplanation)
                layout.addView(TextView(requireContext()).apply { text = "Monto:"; setPadding(0,10,0,10); setTextColor(Color.BLACK) })
                layout.addView(etAmount)
                layout.addView(TextView(requireContext()).apply { text = "Periodo de Revisión:"; setPadding(0,30,0,10); setTextColor(Color.BLACK) })
                layout.addView(toggleGroup)
                layout.addView(cbResetPeriod)

                val builder = AlertDialog.Builder(requireContext())
                    .setTitle(tr(R.string.c_ajuste_de_capital_operativo))
                    .setView(layout)
                    .setPositiveButton(tr(R.string.c_guardar_cambios_2)) { _, _ ->
                        val inputAmount = etAmount.text.toString().toDoubleOrNull() ?: 0.0
                        val isInject = toggleModeGroup.checkedButtonId == btnModeInject.id
                        val finalAmount = if (isInject && currentBudget != null) currentBudget.amount + inputAmount else inputAmount

                        val period = if (toggleGroup.checkedButtonId == btnWeekly.id) "WEEKLY" else "MONTHLY"
                        val resetStart = cbResetPeriod.isChecked
                        saveBudget(finalAmount, period, resetStart, isInject)
                    }
                    .setNegativeButton(tr(R.string.c_cancelar), null)

                if (currentBudget != null) {
                    builder.setNeutralButton(tr(R.string.c_eliminar_2)) { _, _ ->
                        showDeleteBudgetConfirmation()
                    }
                }
                
                builder.show()
            }
        }
    }

    private fun showDeleteBudgetConfirmation() {
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_eliminar_presupuesto))
            .setMessage(tr(R.string.c_se_borrara_tu_capital_de_trabajo))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ -> deleteBudget() }
            .setNegativeButton(tr(R.string.c_no_mantener), null)
            .show()
    }

    private fun deleteBudget() {
        val dbInstance = database ?: return
        val ctx = context ?: return
        val appCtx = ctx.applicationContext
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        prefs.edit().putFloat("base_budget_amount", 0f).apply()

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val activeBudgets = dbInstance.loanDao().getAllActiveBudgetsOnce()
            if (activeBudgets.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val syncManager = SyncManager(appCtx)
                activeBudgets.forEach { item ->
                    val deletedBudget = item.copy(isDeleted = true, isSynced = false, timestamp = now)
                    dbInstance.loanDao().updateBudget(deletedBudget)
                    syncManager.deleteLoanBudgetFromCloud(item.id)
                }
                syncManager.scheduleOfflineSync()
                withContext(Dispatchers.Main) {
                    if (isAdded) {
                        Toast.makeText(ctx, tr(R.string.c_presupuesto_eliminado), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun saveBudget(amount: Double, period: String, resetStart: Boolean, isInject: Boolean) {
        val dbInstance = database ?: return
        val ctx = context ?: return
        val appCtx = ctx.applicationContext

        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("budget_ignore_past_loans", resetStart).apply()

        if (!isInject) {
            prefs.edit().putFloat("base_budget_amount", amount.toFloat()).apply()
        } else {
            val currentBase = com.gomezmart.app.util.SafePrefs.float(prefs, "base_budget_amount", 0f)
            if (currentBase == 0f) {
                prefs.edit().putFloat("base_budget_amount", (amount - 100.0).coerceAtLeast(0.0).toFloat()).apply()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val newStartDate = if (resetStart) now else 0L
            val syncManager = SyncManager(appCtx)

            // Limpiar posibles presupuestos duplicados de versiones anteriores con IDs aleatorios
            dbInstance.loanDao().getAllActiveBudgetsOnce()
                .filter { it.id != "active_loan_budget" }
                .forEach { legacy ->
                    dbInstance.loanDao().updateBudget(legacy.copy(isDeleted = true, isSynced = false, timestamp = now))
                    syncManager.deleteLoanBudgetFromCloud(legacy.id)
                }

            val budget = LoanBudgetEntity(
                id = "active_loan_budget", // ID FIJO para evitar duplicados y errores de sincronización
                amount = amount,
                period = period,
                startDate = newStartDate,
                timestamp = now,
                isSynced = false,
                isDeleted = false
            )
            dbInstance.loanDao().insertBudget(budget)

            // REGISTRAR EN HISTORIAL DE MOVIMIENTOS
            val budgetLog = MovementLogEntity(
                type = "LOAN_BUDGET_UPDATED",
                title = "Presupuesto Actualizado",
                description = if (isInject) "Inyección al presupuesto de préstamos" else "Presupuesto de préstamos reemplazado",
                value = com.gomezmart.app.util.CurrencyManager.format(amount, ctx),
                colorHex = "#6366F1",
                iconRes = android.R.drawable.ic_menu_edit
            )
            dbInstance.movementLogDao().insert(budgetLog)
            syncManager.syncLogToCloud(budgetLog)

            syncManager.syncLoanBudgetToCloud(budget)
            
            // Sincronización inmediata
            syncManager.scheduleOfflineSync()

            withContext(Dispatchers.Main) {
                if (isAdded) {
                    Toast.makeText(ctx, tr(R.string.c_presupuesto_guardado), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setupToolbar() {
        val base = activity as? BaseActivity
        base?.applyWindowInsets(binding.pinnedHeaderLoansContainer, applyTop = true, applyBottom = false, applyHorizontal = true)
        base?.applyWindowInsets(binding.layoutLoansScrollContent, applyTop = false, applyBottom = false, applyHorizontal = true)

        binding.btnProfileLoans.setOnClickListener {
            (activity as? MainActivity)?.openSideMenu()
        }

        // Cargar foto de perfil en el botón
        val user = FirebaseAuth.getInstance().currentUser
        val prefs = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val photoUrl = prefs.getString("user_photo_url", user?.photoUrl?.toString())
        
        if (!photoUrl.isNullOrEmpty()) {
            Glide.with(this)
                .load(photoUrl)
                .circleCrop()
                .placeholder(R.drawable.gomezmart_icon)
                .into(binding.ivProfileLoans)
        }

        // Nombre del usuario en la cabecera
        val userName = prefs.getString("user_full_name", null)
            ?: user?.displayName
            ?: "Usuario"
        binding.tvHeaderUserName.text = userName

        binding.tvLoansVersionFooter.text = tr(R.string.c_gomezmart_prestamos_acceso_anticipado)
    }

    private fun setupListeners() {
        binding.btnQuickNewLoan.setOnClickListener { showNewLoanOptions() }
        binding.btnQuickRegisterExpense.setOnClickListener { showQuickExpenseDialog() }

        // Tarjeta 1: Resumen de mi negocio (Desplegable independiente)
        binding.headerSummaryCard.setOnClickListener {
            val isVisible = binding.layoutSummaryContent.visibility == View.VISIBLE
            binding.layoutSummaryContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.tvToggleSummaryIcon.text = if (isVisible) "Ver detalles ▾" else "Ocultar ▴"
        }

        binding.btnExplainSummary.setOnClickListener {
            showSummaryExplanationDialog()
        }

        // Tarjeta 2: Mi Presupuesto (Desplegable independiente)
        binding.headerBudgetCard.setOnClickListener {
            val isVisible = binding.layoutBudgetContent.visibility == View.VISIBLE
            binding.layoutBudgetContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.tvToggleBudgetIcon.text = if (isVisible) "Ver ▾" else "Ocultar ▴"
        }

        binding.btnConfigBudget.setOnClickListener { showBudgetConfigDialog() }
        
        // "Clientes" ya está en la barra de abajo: este cuadro abre el Simulador de préstamo.
        binding.toolLoansClients.setOnClickListener {
            com.gomezmart.app.dialog.LoanQuickSimulatorSheet.show(requireContext()) { intent ->
                startLoansTool(intent)
            }
        }
        binding.cardTodayCollections.setOnClickListener {
            val intent = Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity")
            startLoansTool(intent)
        }
        binding.toolLoansExpenses.setOnClickListener {
            startActivity(
                com.gomezmart.app.GastosActivity.createIntent(
                    requireContext(),
                    com.gomezmart.app.expenses.ExpenseSystemContext.LOANS
                )
            )
        }
        binding.toolLoansCommitments.setOnClickListener {
            startActivity(Intent(requireContext(), CommitmentsActivity::class.java))
        }
        binding.cardMarketHero.setOnClickListener {
            handleMarketClick()
        }
        binding.toolLoansMovements.setOnClickListener {
            startActivity(Intent(requireContext(), MovementsActivity::class.java))
        }
        binding.toolLoansAccounts.setOnClickListener {
            startActivity(Intent(requireContext(), AccountsActivity::class.java))
        }
        binding.toolLoansReorganization.setOnClickListener {
            val intent = Intent(requireContext(), com.gomezmart.app.FinancialReorganizationActivity::class.java)
            startActivity(intent)
        }

        binding.btnReportErrorLoans.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            baseActivity?.showReportErrorDialog(requireActivity())
        }
    }

    private fun handleMarketClick() {
        if (!com.gomezmart.app.util.AppRemoteConfigGuard.isFeatureEnabled(requireContext(), "loans_marketplace", true)) {
            Toast.makeText(requireContext(), tr(R.string.c_el_mercado_en_linea_para_prestamos), Toast.LENGTH_SHORT).show()
            return
        }
        val baseActivity = activity as? BaseActivity
        if (baseActivity?.requireLoginForGuest("ofrecer tu servicio en el Mercado en Línea") == true) {
            return
        }
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: ""
        val prefs = requireContext().getSharedPreferences("BusinessPrefs", android.content.Context.MODE_PRIVATE)
        startActivity(Intent(requireContext(), com.gomezmart.app.StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", uid)
            putExtra("IS_OWNER", true)
            putExtra("FORCE_RUBRO", "LOANS")
            putExtra("STORE_NAME", prefs.getString("LOANS_name", "") ?: "")
        })
    }

    private fun renderMarketHero() {
        val ctx = context ?: return
        val b = _binding ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", android.content.Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)

        if (isCollab) {
            b.cardMarketHero.visibility = View.GONE
        } else {
            b.cardMarketHero.visibility = View.VISIBLE
            val isOnline = bizPrefs.getBoolean("LOANS_is_online", bizPrefs.getBoolean("is_online_store", false))
            if (isOnline) {
                b.tvMarketHeroTag.text = tr(R.string.c_pagina_publicada_rol_dueno)
                b.tvMarketHeroTitle.text = tr(R.string.c_mi_pagina_servicios_online)
                b.tvMarketHeroSubtitle.text = tr(R.string.c_visible_en_el_mercado_simulador_requisit)
                b.tvMarketHeroAction.text = tr(R.string.c_abrir_editor_en_vivo)
            } else {
                b.tvMarketHeroTag.text = tr(R.string.c_modo_privado_sin_publicar)
                b.tvMarketHeroTitle.text = tr(R.string.c_prepara_y_publica_tu_servicio)
                b.tvMarketHeroSubtitle.text = tr(R.string.c_gestiona_en_privado_sin_prisa_al)
                b.tvMarketHeroAction.text = tr(R.string.c_preparar_pagina)
            }
        }
    }

    private fun startLoansTool(intent: Intent) {
        val baseAct = activity as? BaseActivity
        if (baseAct != null) {
            baseAct.safeStartToolActivity(intent, "LOANS")
        } else {
            startActivity(intent)
        }
    }

    private fun showNewLoanOptions() {
        val options = arrayOf("👤 Cliente existente", "🆕 Nuevo cliente")
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_registrar_prestamo))
            .setItems(options) { _, which ->
                if (which == 0) {
                    val intent = Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_loans.LoansClientsActivity")
                    intent.putExtra("PICK_MODE", true)
                    startLoansTool(intent)
                } else {
                    val intent = Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_loans.AddLoanActivity")
                    startLoansTool(intent)
                }
            }
            .show()
    }

    private fun showQuickExpenseDialog() {
        val sheet = com.gomezmart.app.expenses.QuickExpenseBottomSheet.newInstance(
            system = com.gomezmart.app.expenses.ExpenseSystemContext.LOANS
        )
        sheet.show(childFragmentManager, com.gomezmart.app.expenses.QuickExpenseBottomSheet.TAG)
    }

    private fun showSummaryExplanationDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(tr(R.string.c_explicacion_del_resumen))
            .setMessage(
                tr(R.string.c_dinero_prestado) +
                "Es el capital total original que entregaste a tus clientes en tus préstamos activos.\n\n" +
                "• 💸 Saldo por cobrar:\n" +
                "Es la cantidad total de dinero que te falta recibir hoy (capital restante + intereses acumulados).\n\n" +
                "• 📊 Ganancia Estimada:\n" +
                "Es el dinero en intereses que vas a ganar una vez que cobres el 100% de tus préstamos activos.\n\n" +
                "• 📈 Ganancia Obtenida:\n" +
                "Es la ganancia neta real (intereses cobrados + moras - gastos del negocio) que ya ha ingresado efectivamente a tu bolsillo."
            )
            .setPositiveButton(tr(R.string.c_entendido_2), null)
            .show()
    }

    /**
     * Resumen del inicio de préstamos. Se suscribe UNA sola vez por vista: los flujos de Room ya
     * se actualizan solos cuando la sincronización escribe. Antes cada aviso de sincronización y
     * cada onResume lanzaba otro collector sin cancelar el anterior; se acumulaban decenas y cada
     * escritura de Room recalculaba todo en el hilo principal (congelaba la app varios segundos).
     */
    private fun loadDashboardData() {
        if (dashboardJob?.isActive == true) return
        val ctx = context ?: return
        val dbInstance = database ?: return
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val currency = prefs.getString("currency_symbol", "S/")
        loadTodayCollections(dbInstance, currency ?: "S/")

        dashboardJob = viewLifecycleOwner.lifecycleScope.launch {
            val totalExpensesFlow = dbInstance.loanDao().getAllExpenses()
            val allPaymentsFlow = dbInstance.loanDao().getAllPaymentsFlowV2()
            val allInstallmentsFlow = dbInstance.loanDao().getAllInstallmentsFlow()
            val allLoansFlow = dbInstance.loanDao().getAllLoans()

            combine(allInstallmentsFlow, allLoansFlow, totalExpensesFlow, allPaymentsFlow) { insts, loans, expenses, payments ->
                val activeLoans = loans.filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
                // Pagado por préstamo en una sola pasada (antes: filtrar todas las cuotas por cada préstamo).
                val paidByLoan = HashMap<String, Double>()
                insts.forEach { if (!it.isDeleted) paidByLoan[it.loanId] = (paidByLoan[it.loanId] ?: 0.0) + it.amountPaid }

                val rawBizCap = activeLoans.filter { !it.isPersonal }.sumOf { it.amount }
                // Capital real (antes se reemplazaba por el capital base si estaba a ±10-30 %).
                val capitalLentBusiness = rawBizCap
                val capitalLentPersonal = activeLoans.filter { it.isPersonal }.sumOf { it.amount }
                val capitalLentTotal = capitalLentBusiness + capitalLentPersonal
                var outstandingBalance = 0.0
                var estimatedProfit = 0.0
                activeLoans.forEach { loan ->
                    val totalPaid = paidByLoan[loan.id] ?: 0.0
                    val totalToPay = loan.totalToPay

                    val interestRatio = if (totalToPay > 0.0) (totalToPay - loan.amount) / totalToPay else 0.0
                    val capitalRatio = 1.0 - interestRatio

                    val capitalPaid = totalPaid * capitalRatio
                    val interestPaid = totalPaid * interestRatio

                    val remCapital = (loan.amount - capitalPaid).coerceAtLeast(0.0)
                    val remInterest = ((totalToPay - loan.amount) - interestPaid).coerceAtLeast(0.0)

                    estimatedProfit += remInterest
                    outstandingBalance += (remCapital + remInterest)
                }

                // Ganancia neta histórica con el mismo cálculo que Rendimiento: intereses y mora de TODOS
                // los cobros (también de préstamos ya pagados) menos los gastos de negocio pagados.
                // Antes solo contaba préstamos activos y sumaba una mora que nunca se guardaba.
                val netProfit = com.gomezmart.app.performance.LoansPerformanceEngine.summarize(
                    loans = loans.filter { !it.isDeleted }.associateBy { it.id },
                    payments = payments.filter { !it.isDeleted },
                    insts = emptyList(),
                    expenses = expenses.orEmpty().filter { !it.isDeleted && !it.isPersonal && it.isPaid },
                    from = 0L,
                    to = Long.MAX_VALUE - 1,
                    now = System.currentTimeMillis()
                ).net

                doubleArrayOf(capitalLentTotal, outstandingBalance, estimatedProfit, netProfit, capitalLentBusiness, capitalLentPersonal)
            }
                // El cálculo va fuera del hilo principal; una ráfaga de escrituras de la sincronización
                // se resume en un solo repintado.
                .flowOn(Dispatchers.Default)
                .conflate()
                .distinctUntilChanged { a, b -> a.contentEquals(b) }
                .collectLatest { stats ->
                if (_binding == null) return@collectLatest

                val cap = stats[0]
                val bal = stats[1]
                val est = stats[2]
                val net = stats[3]
                val bizCap = stats[4]
                val persCap = stats[5]

                val sym = currency ?: "S/"
                binding.tvStatCapitalLent.text = com.gomezmart.app.util.CurrencyManager.format(cap, sym)
                binding.tvStatCapitalLentBusiness.text = com.gomezmart.app.util.CurrencyManager.format(bizCap, sym)
                binding.tvStatCapitalLentPersonal.text = com.gomezmart.app.util.CurrencyManager.format(persCap, sym)
                binding.tvStatOutstandingBalance.text = com.gomezmart.app.util.CurrencyManager.format(bal, sym)
                binding.tvStatEstimatedProfit.text = com.gomezmart.app.util.CurrencyManager.format(est, sym)
                binding.tvStatNetProfit.text = com.gomezmart.app.util.CurrencyManager.format(net, sym)

                if (net < 0) {
                    binding.tvStatNetProfit.setTextColor(Color.parseColor("#DC2626"))
                } else {
                    binding.tvStatNetProfit.setTextColor(Color.parseColor("#059669"))
                }
            }
        }
    }

    /**
     * "¿A quién cobramos hoy?": misma fuente que Cobranzas (la cuota pendiente más antigua de cada
     * cliente con préstamo activo o vencido), limitada a las que vencen hoy o ya vencieron.
     * Si no hay ninguna, se deja el texto original de la tarjeta.
     */
    private var collectionsJob: Job? = null

    private data class TodayCollection(val name: String, val amount: Double, val overdue: Boolean)

    private fun loadTodayCollections(dbInstance: com.gomezmart.app.data.AppDatabase, sym: String) {
        if (collectionsJob?.isActive == true) return
        collectionsJob = viewLifecycleOwner.lifecycleScope.launch {
            dbInstance.loanDao().getAllPendingInstallmentsFlow()
                .conflate()
                .collectLatest { installments ->
                    val items = withContext(Dispatchers.IO) {
                        val startOfToday = Calendar.getInstance().apply {
                            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        val endOfToday = startOfToday + 24L * 60 * 60 * 1000
                        val loansById = dbInstance.loanDao().getAllLoansOnce().associateBy { it.id }
                        val clientsById = dbInstance.loanDao().getAllClientsOnce().associateBy { it.id }
                        val seenClients = HashSet<String>()
                        val result = mutableListOf<TodayCollection>()
                        // La consulta ya viene ordenada por fecha de vencimiento: lo vencido sale primero.
                        for (inst in installments) {
                            val loan = loansById[inst.loanId] ?: continue
                            if (loan.isDeleted || (loan.status != "ACTIVE" && loan.status != "OVERDUE")) continue
                            if (!seenClients.add(loan.clientId)) continue
                            if (inst.dueDate <= 0L || inst.dueDate >= endOfToday) continue
                            val pending = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
                            if (pending <= 0.0) continue
                            val name = clientsById[loan.clientId]?.name?.takeIf { it.isNotBlank() } ?: "Cliente"
                            result.add(TodayCollection(name, pending, inst.dueDate < startOfToday))
                        }
                        result
                    }
                    val b = _binding ?: return@collectLatest
                    if (items.isEmpty()) {
                        b.tvCollectionsSummary.text = tr(R.string.c_toca_aqui_para_ver_tu_lista)
                        b.tvCollectionsNames.visibility = View.GONE
                        return@collectLatest
                    }
                    val total = items.sumOf { it.amount }
                    val n = items.size
                    b.tvCollectionsSummary.text = tr(R.string.c_en_total, n, if (n == 1) "cobro" else "cobros", com.gomezmart.app.util.CurrencyManager.format(total, sym))
                    b.tvCollectionsNames.text = items.take(2).joinToString("\n") {
                        val tag = if (it.overdue) " · vencido" else ""
                        "${it.name.substringBefore(" ")} · ${com.gomezmart.app.util.CurrencyManager.format(it.amount, sym)}$tag"
                    }
                    b.tvCollectionsNames.visibility = View.VISIBLE
                }
        }
    }

    override fun onStop() {
        super.onStop()
        syncEventsJob?.cancel()
        syncEventsJob = null
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        billingManager?.destroy()
        billingManager = null
        _binding = null
    }
}
