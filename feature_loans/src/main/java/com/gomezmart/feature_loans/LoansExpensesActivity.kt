package com.gomezmart.feature_loans

import android.os.Bundle
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.GastosActivity
import com.gomezmart.app.expenses.ExpenseSystemContext

/**
 * Compatibilidad retroactiva para todos los accesos previos hacia el módulo de gastos de Préstamos.
 * Delega de inmediato al Centro de Gastos Unificado ([GastosActivity]) filtrado en contexto LOANS.
 */
class LoansExpensesActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val openQuickAdd = intent?.getBooleanExtra(GastosActivity.EXTRA_OPEN_QUICK_ADD, false) == true
        startActivity(
            GastosActivity.createIntent(
                context = this,
                system = ExpenseSystemContext.LOANS,
                openQuickAdd = openQuickAdd
            )
        )
        finish()
    }
}
