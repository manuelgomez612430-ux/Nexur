package com.gomezmart.app

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.data.AccountEntity
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.LoanBudgetEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.databinding.ActivityFinancialReorganizationBinding
import com.gomezmart.app.databinding.DialogReorganizationWizardBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

class FinancialReorganizationActivity : BaseActivity() {

    private lateinit var binding: ActivityFinancialReorganizationBinding
    private lateinit var database: AppDatabase
    private var allAccounts: List<AccountEntity> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFinancialReorganizationBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        applyWindowInsets(binding.toolbarReorganization, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        database = AppDatabase.getDatabase(this)

        setupListeners()
        loadInitialData()
    }

    private fun setupListeners() {
        binding.btnBackReorganization.setOnClickListener {
            finish()
        }

        binding.btnStartWizard.setOnClickListener {
            openReorganizationWizard()
        }

        binding.cardToolAccounts.setOnClickListener {
            openAccountsAdjustmentDialog()
        }

        binding.cardToolBudget.setOnClickListener {
            openBudgetAdjustmentDialog()
        }

        binding.cardToolLoans.setOnClickListener {
            Toast.makeText(this, "👥 Redirigiendo a gestión y reorganización de préstamos...", Toast.LENGTH_SHORT).show()
            val intent = android.content.Intent().setClassName(packageName, "com.gomezmart.feature_loans.LoansClientsActivity")
            safeStartToolActivity(intent, "LOANS")
        }

        binding.cardToolExpenses.setOnClickListener {
            val intent = android.content.Intent().setClassName(packageName, "com.gomezmart.feature_loans.LoansExpensesActivity")
            safeStartToolActivity(intent, "LOANS")
        }

        binding.cardToolSummary.setOnClickListener {
            showConsolidatedSummaryDialog()
        }
    }

    private fun loadInitialData() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                allAccounts = database.accountDao().getAllAccountsList()
            } catch (e: Exception) {
                Log.e("FinancialReorganization", "Error loading initial data: ${e.message}")
            }
        }
    }

    // --- ENCUESTA / ASISTENTE GUIADO PASO A PASO ---
    private fun openReorganizationWizard() {
        lifecycleScope.launch(Dispatchers.IO) {
            val accounts = database.accountDao().getAllAccountsList()
            val currentBudget = database.loanDao().getLatestBudgetOnce()?.amount ?: 0.0

            withContext(Dispatchers.Main) {
                var currentStep = 1
                val wizardBinding = DialogReorganizationWizardBinding.inflate(LayoutInflater.from(this@FinancialReorganizationActivity))
                val dialog = AlertDialog.Builder(this@FinancialReorganizationActivity)
                    .setView(wizardBinding.root)
                    .create()

                val accountEditMap = mutableMapOf<String, EditText>()
                var budgetEditText: EditText? = null

                fun renderStep(step: Int) {
                    wizardBinding.layoutWizardInputsContainer.removeAllViews()

                    when (step) {
                        1 -> {
                            wizardBinding.tvWizardStepTitle.text = "Paso 1: Ajuste de Saldos de Cuentas"
                            wizardBinding.tvWizardStepIndicator.text = "1/3"
                            wizardBinding.tvWizardStepDescription.text = "Ingresa el saldo real disponible en cada una de tus cuentas registradas para sobreescribir y dejar al día tu dinero."
                            wizardBinding.btnWizardPrev.visibility = View.GONE
                            wizardBinding.btnWizardNext.text = "Siguiente ➔"

                            if (accounts.isEmpty()) {
                                val emptyTv = TextView(this@FinancialReorganizationActivity).apply {
                                    text = "No tienes cuentas registradas. Ve a Ajustes > Cuentas para agregar tus tarjetas o efectivo."
                                    textSize = 13f
                                    setTextColor(getColor(R.color.slate_500))
                                }
                                wizardBinding.layoutWizardInputsContainer.addView(emptyTv)
                            } else {
                                accounts.forEach { acc ->
                                    val itemLayout = LinearLayout(this@FinancialReorganizationActivity).apply {
                                        orientation = LinearLayout.VERTICAL
                                        setPadding(0, 0, 0, 16)
                                    }
                                    val label = TextView(this@FinancialReorganizationActivity).apply {
                                        text = "Saldo en ${acc.name} (${acc.bankName}):"
                                        textSize = 13f
                                        setTextColor(getColor(R.color.slate_800))
                                    }
                                    val input = EditText(this@FinancialReorganizationActivity).apply {
                                        setText(com.gomezmart.app.util.CurrencyManager.formatNumber(acc.balance))
                                        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                                        setBackgroundResource(R.drawable.bg_rounded_8)
                                        setPadding(24, 16, 24, 16)
                                        textSize = 14f
                                    }
                                    accountEditMap[acc.id] = input
                                    itemLayout.addView(label)
                                    itemLayout.addView(input)
                                    wizardBinding.layoutWizardInputsContainer.addView(itemLayout)
                                }
                            }
                        }
                        2 -> {
                            wizardBinding.tvWizardStepTitle.text = "Paso 2: Presupuesto del Negocio"
                            wizardBinding.tvWizardStepIndicator.text = "2/3"
                            wizardBinding.tvWizardStepDescription.text = "Define el capital de trabajo o presupuesto total asignado para el negocio."
                            wizardBinding.btnWizardPrev.visibility = View.VISIBLE
                            wizardBinding.btnWizardNext.text = "Siguiente ➔"

                            val itemLayout = LinearLayout(this@FinancialReorganizationActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(0, 0, 0, 16)
                            }
                            val label = TextView(this@FinancialReorganizationActivity).apply {
                                text = "Presupuesto Mensual de Trabajo (${com.gomezmart.app.util.CurrencyManager.getSymbol(this@FinancialReorganizationActivity)}):"
                                textSize = 13f
                                setTextColor(getColor(R.color.slate_800))
                            }
                            val input = EditText(this@FinancialReorganizationActivity).apply {
                                setText(com.gomezmart.app.util.CurrencyManager.formatNumber(currentBudget))
                                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                                setBackgroundResource(R.drawable.bg_rounded_8)
                                setPadding(24, 16, 24, 16)
                                textSize = 14f
                            }
                            budgetEditText = input
                            itemLayout.addView(label)
                            itemLayout.addView(input)
                            wizardBinding.layoutWizardInputsContainer.addView(itemLayout)
                        }
                        3 -> {
                            wizardBinding.tvWizardStepTitle.text = "Paso 3: Confirmación y Sincronización"
                            wizardBinding.tvWizardStepIndicator.text = "3/3"
                            wizardBinding.tvWizardStepDescription.text = "Confirma los datos para aplicar la reorganización financiera. Esto sobreescribirá tus saldos y registrará el ajuste en el historial."
                            wizardBinding.btnWizardPrev.visibility = View.VISIBLE
                            wizardBinding.btnWizardNext.text = "💾 Guardar Reorganización"

                            val confirmTv = TextView(this@FinancialReorganizationActivity).apply {
                                text = "✅ Todo listo para actualizar tu información financiera.\n\nAl hacer clic en Guardar Reorganización, tus nuevos saldos y presupuestos quedarán guardados y sincronizados."
                                textSize = 14f
                                setTextColor(getColor(R.color.slate_800))
                            }
                            wizardBinding.layoutWizardInputsContainer.addView(confirmTv)
                        }
                    }
                }

                renderStep(currentStep)

                wizardBinding.btnWizardPrev.setOnClickListener {
                    if (currentStep > 1) {
                        currentStep--
                        renderStep(currentStep)
                    }
                }

                wizardBinding.btnWizardNext.setOnClickListener {
                    if (currentStep < 3) {
                        currentStep++
                        renderStep(currentStep)
                    } else {
                        // APLICAR REORGANIZACIÓN
                        lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                val syncManager = SyncManager(this@FinancialReorganizationActivity)
                                // 1. Actualizar saldos de cuentas
                                accounts.forEach { acc ->
                                    val edit = accountEditMap[acc.id]
                                    if (edit != null) {
                                        val newBal = edit.text.toString().toDoubleOrNull() ?: acc.balance
                                        val updatedAcc = acc.copy(balance = newBal, updatedAt = System.currentTimeMillis(), isSynced = false)
                                        database.accountDao().update(updatedAcc)
                                    }
                                }

                                // 2. Actualizar presupuesto
                                val newBudval = budgetEditText?.text?.toString()?.toDoubleOrNull() ?: currentBudget
                                if (newBudval > 0) {
                                    getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                                        .edit().putFloat("base_budget_amount", newBudval.toFloat()).apply()
                                    val budgetEntity = LoanBudgetEntity(
                                        id = "active_loan_budget",
                                        amount = newBudval,
                                        period = "MONTHLY",
                                        includedAccountIds = accounts.joinToString(",") { it.id },
                                        timestamp = System.currentTimeMillis()
                                    )
                                    database.loanDao().insertBudget(budgetEntity)
                                    syncManager.syncLoanBudgetToCloud(budgetEntity)
                                }

                                // 3. Registrar evento en historial
                                val log = MovementLogEntity(
                                    type = "REORGANIZATION",
                                    title = "Reorganización Financiera",
                                    description = "Se actualizaron los saldos de cuentas y presupuesto del negocio.",
                                    value = "",
                                    colorHex = "#4F46E5",
                                    iconRes = android.R.drawable.ic_popup_sync
                                )
                                database.movementLogDao().insert(log)
                                syncManager.syncLogToCloud(log)
                                syncManager.scheduleOfflineSync()

                                withContext(Dispatchers.Main) {
                                    dialog.dismiss()
                                    Toast.makeText(this@FinancialReorganizationActivity, "✅ Reorganización Financiera guardada con éxito", Toast.LENGTH_LONG).show()
                                }
                            } catch (e: Exception) {
                                Log.e("FinancialReorganization", "Error applying wizard changes: ${e.message}")
                            }
                        }
                    }
                }

                dialog.show()
            }
        }
    }

    // --- AJUSTE DIRECTO DE CUENTAS ---
    private fun openAccountsAdjustmentDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val accounts = database.accountDao().getAllAccountsList()
            withContext(Dispatchers.Main) {
                if (accounts.isEmpty()) {
                    Toast.makeText(this@FinancialReorganizationActivity, "No tienes cuentas registradas para ajustar", Toast.LENGTH_SHORT).show()
                    return@withContext
                }

                val container = LinearLayout(this@FinancialReorganizationActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(40, 20, 40, 20)
                }

                val inputs = mutableMapOf<String, EditText>()
                accounts.forEach { acc ->
                    val label = TextView(this@FinancialReorganizationActivity).apply {
                        text = "${acc.name} (${acc.bankName}):"
                        textSize = 13f
                        setTextColor(getColor(R.color.slate_800))
                    }
                    val edit = EditText(this@FinancialReorganizationActivity).apply {
                        setText(com.gomezmart.app.util.CurrencyManager.formatNumber(acc.balance))
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                        setBackgroundResource(R.drawable.bg_rounded_8)
                        setPadding(24, 16, 24, 16)
                    }
                    inputs[acc.id] = edit
                    container.addView(label)
                    container.addView(edit)
                }

                AlertDialog.Builder(this@FinancialReorganizationActivity)
                    .setTitle("🏦 Ajuste Rápido de Cuentas")
                    .setMessage("Ingresa el saldo real para cada cuenta:")
                    .setView(container)
                    .setPositiveButton("Guardar") { _, _ ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            accounts.forEach { acc ->
                                val edit = inputs[acc.id]
                                if (edit != null) {
                                    val newBal = edit.text.toString().toDoubleOrNull() ?: acc.balance
                                    val updatedAcc = acc.copy(balance = newBal, updatedAt = System.currentTimeMillis(), isSynced = false)
                                    database.accountDao().update(updatedAcc)
                                }
                            }
                            SyncManager(this@FinancialReorganizationActivity).scheduleOfflineSync()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@FinancialReorganizationActivity, "✅ Saldos actualizados", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
    }

    // --- AJUSTE DIRECTO DE PRESUPUESTO ---
    private fun openBudgetAdjustmentDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val currentBudget = database.loanDao().getLatestBudgetOnce()?.amount ?: 0.0

            withContext(Dispatchers.Main) {
                val input = EditText(this@FinancialReorganizationActivity).apply {
                    setText(com.gomezmart.app.util.CurrencyManager.formatNumber(currentBudget))
                    inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                    setBackgroundResource(R.drawable.bg_rounded_8)
                    setPadding(24, 16, 24, 16)
                }

                val container = LinearLayout(this@FinancialReorganizationActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(40, 20, 40, 20)
                    addView(input)
                }

                AlertDialog.Builder(this@FinancialReorganizationActivity)
                    .setTitle("💰 Reconfigurar Presupuesto")
                    .setMessage("Ingresa el monto del nuevo presupuesto de trabajo (${com.gomezmart.app.util.CurrencyManager.getSymbol(this@FinancialReorganizationActivity)}):")
                    .setView(container)
                    .setPositiveButton("Guardar") { _, _ ->
                        val newAmount = input.text.toString().toDoubleOrNull() ?: 0.0
                        if (newAmount > 0) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                                    .edit().putFloat("base_budget_amount", newAmount.toFloat()).apply()
                                val budget = LoanBudgetEntity(
                                    id = "active_loan_budget",
                                    amount = newAmount,
                                    period = "MONTHLY",
                                    includedAccountIds = allAccounts.joinToString(",") { it.id },
                                    timestamp = System.currentTimeMillis()
                                )
                                database.loanDao().insertBudget(budget)
                                val syncManager = SyncManager(this@FinancialReorganizationActivity)
                                syncManager.syncLoanBudgetToCloud(budget)
                                syncManager.scheduleOfflineSync()
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(this@FinancialReorganizationActivity, "✅ Presupuesto actualizado a ${com.gomezmart.app.util.CurrencyManager.format(newAmount, this@FinancialReorganizationActivity)}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
    }

    // --- DIÁLOGO DE RESUMEN CONSOLIDADO ---
    private fun showConsolidatedSummaryDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val accounts = database.accountDao().getAllAccountsList()
            val totalInAccounts = accounts.sumOf { it.balance }

            val allLoans = database.loanDao().getAllLoansOnce()
            val allInstallments = database.loanDao().getAllInstallmentsOnce()
            val activeLoans = allLoans.filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
            val activeLoanIds = activeLoans.map { it.id }.toSet()
            val totalPending = allInstallments
                .filter { !it.isDeleted && it.status != "PAID" && it.loanId in activeLoanIds }
                .sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }

            val currentBudget = database.loanDao().getLatestBudgetOnce()?.amount ?: 0.0

            withContext(Dispatchers.Main) {
                val msg = """
                    📊 Balance Financiero Consolidado:

                    • Total en Cuentas/Dinero disponible: ${com.gomezmart.app.util.CurrencyManager.format(totalInAccounts, this@FinancialReorganizationActivity)}
                    • Presupuesto configurado: ${com.gomezmart.app.util.CurrencyManager.format(currentBudget, this@FinancialReorganizationActivity)}
                    • Préstamos Activos: ${activeLoans.size} créditos
                    • Saldo Total por Cobrar: ${com.gomezmart.app.util.CurrencyManager.format(totalPending, this@FinancialReorganizationActivity)}

                    Todos tus módulos están reorganizados y al día.
                """.trimIndent()

                AlertDialog.Builder(this@FinancialReorganizationActivity)
                    .setTitle("📊 Resumen del Ajuste Financiero")
                    .setMessage(msg)
                    .setPositiveButton("Entendido", null)
                    .show()
            }
        }
    }
}
