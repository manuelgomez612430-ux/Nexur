package com.gomezmart.app.dialog

import android.content.Context
import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gomezmart.app.R
import com.gomezmart.app.databinding.BottomSheetLoanSimulatorBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.LoanScheduleCalculator
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Simulador rápido de préstamos para el prestamista (Herramientas de Préstamos).
 * Usa el mismo cálculo que el alta de préstamo (interés simple: capital + %; total repartido en cuotas)
 * y puede abrir "Nuevo préstamo" con los mismos datos.
 */
object LoanQuickSimulatorSheet {

    const val EXTRA_SIM_AMOUNT = "SIM_AMOUNT"
    const val EXTRA_SIM_INTEREST = "SIM_INTEREST"
    const val EXTRA_SIM_INSTALLMENTS = "SIM_INSTALLMENTS"
    const val EXTRA_SIM_FREQUENCY = "SIM_FREQUENCY"

    private const val PREFS = "AppPrefs"
    private const val PREF_LAST = "loan_sim_last"

    /** [onCreateLoan] recibe el Intent de alta ya con los extras del simulador. */
    fun show(context: Context, onCreateLoan: (Intent) -> Unit) {
        val b = BottomSheetLoanSimulatorBinding.inflate(android.view.LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(b.root)

        ViewCompat.setOnApplyWindowInsetsListener(b.layoutLoanSimulatorRoot) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, (16 * v.resources.displayMetrics.density).toInt() + bottom)
            insets
        }

        // Últimos valores usados (interés y cuotas suelen repetirse).
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(PREF_LAST, null)?.split("|")?.takeIf { it.size == 3 }?.let { (interest, count, freq) ->
            b.etSimInterest.setText(interest)
            b.etSimInstallments.setText(count)
            b.toggleSimFrequency.check(
                when (freq) {
                    LoanScheduleCalculator.FREQ_WEEKLY -> R.id.btnSimWeekly
                    LoanScheduleCalculator.FREQ_MONTHLY -> R.id.btnSimMonthly
                    else -> R.id.btnSimDaily
                }
            )
        } ?: run {
            b.etSimInterest.setText("20")
            b.etSimInstallments.setText("24")
        }

        fun frequency(): String = when (b.toggleSimFrequency.checkedButtonId) {
            R.id.btnSimWeekly -> LoanScheduleCalculator.FREQ_WEEKLY
            R.id.btnSimMonthly -> LoanScheduleCalculator.FREQ_MONTHLY
            else -> LoanScheduleCalculator.FREQ_DAILY
        }

        fun recalc() {
            val amount = b.etSimAmount.text?.toString()?.toDoubleOrNull() ?: 0.0
            val interest = b.etSimInterest.text?.toString()?.toDoubleOrNull() ?: 0.0
            val count = (b.etSimInstallments.text?.toString()?.toIntOrNull() ?: 1).coerceIn(1, 365)
            if (amount <= 0.0) {
                b.tvSimQuota.text = tr(R.string.c_escribe_el_monto_para_calcular)
                b.tvSimTotal.text = ""
                b.tvSimProfit.text = ""
                b.tvSimDuration.text = ""
                b.btnSimCreateLoan.isEnabled = false
                return
            }
            val total = LoanScheduleCalculator.totalToPay(amount, interest)
            val quotas = LoanScheduleCalculator.splitIntoInstallments(total, count)
            val freqLabel = when (frequency()) {
                LoanScheduleCalculator.FREQ_WEEKLY -> "semanales"
                LoanScheduleCalculator.FREQ_MONTHLY -> "mensuales"
                else -> "diarias"
            }
            val last = quotas.last()
            val first = quotas.first()
            b.tvSimQuota.text = if (count == 1) {
                tr(R.string.c_pago_unico_2, CurrencyManager.format(total, context))
            } else {
                tr(R.string.c_cuotas_de, count, freqLabel, CurrencyManager.format(first, context))
            }
            val lastNote = if (count > 1 && kotlin.math.abs(last - first) >= 0.01) {
                tr(R.string.c_la_ultima_de, CurrencyManager.format(last, context))
            } else ""
            b.tvSimTotal.text = tr(R.string.c_total_a_cobrar, CurrencyManager.format(total, context), lastNote)
            b.tvSimProfit.text = tr(R.string.c_ganancia_de_interes, CurrencyManager.format(total - amount, context), formatPercent(interest))
            val days = when (frequency()) {
                LoanScheduleCalculator.FREQ_WEEKLY -> count * 7
                LoanScheduleCalculator.FREQ_MONTHLY -> count * 30
                else -> count
            }
            b.tvSimDuration.text = tr(R.string.c_duracion_aproximada, durationLabel(days))
            b.btnSimCreateLoan.isEnabled = true
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = recalc()
        }
        b.etSimAmount.addTextChangedListener(watcher)
        b.etSimInterest.addTextChangedListener(watcher)
        b.etSimInstallments.addTextChangedListener(watcher)
        b.toggleSimFrequency.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) recalc() }

        b.btnSimCreateLoan.setOnClickListener {
            val amount = b.etSimAmount.text?.toString()?.toDoubleOrNull() ?: return@setOnClickListener
            val interest = b.etSimInterest.text?.toString()?.toDoubleOrNull() ?: 0.0
            val count = (b.etSimInstallments.text?.toString()?.toIntOrNull() ?: 1).coerceIn(1, 365)
            val freq = frequency()
            prefs.edit().putString(PREF_LAST, "${b.etSimInterest.text}|$count|$freq").apply()
            val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.AddLoanActivity")
                .putExtra(EXTRA_SIM_AMOUNT, amount)
                .putExtra(EXTRA_SIM_INTEREST, interest)
                .putExtra(EXTRA_SIM_INSTALLMENTS, count)
                .putExtra(EXTRA_SIM_FREQUENCY, freq)
            dialog.dismiss()
            onCreateLoan(intent)
        }

        dialog.setOnDismissListener {
            val count = b.etSimInstallments.text?.toString()?.toIntOrNull() ?: return@setOnDismissListener
            prefs.edit().putString(PREF_LAST, "${b.etSimInterest.text}|$count|${frequency()}").apply()
        }

        // Abierta completa: el resultado queda a la vista aunque salga el teclado.
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        recalc()
        dialog.show()
    }

    private fun formatPercent(value: Double): String =
        if (value % 1.0 == 0.0) "${value.toLong()} %" else String.format(Locale.US, "%.2f %%", value)

    private fun durationLabel(days: Int): String = when {
        days < 14 -> "$days días"
        days < 60 -> "${days / 7} semanas"
        else -> "${days / 30} meses"
    }
}
