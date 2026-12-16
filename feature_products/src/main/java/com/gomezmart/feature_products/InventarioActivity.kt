package com.gomezmart.feature_products

import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.fragment.StockFragment
import com.gomezmart.app.util.tr

/**
 * Entrada del módulo dinámico de productos. Muestra la misma pantalla de Inventario que la app
 * principal (StockFragment, rediseño 2026-12) para no mantener dos copias que se desincronizan.
 */
class InventarioActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            enableEdgeToEdge()
            if (savedInstanceState == null) {
                supportFragmentManager.beginTransaction()
                    .replace(android.R.id.content, StockFragment(), TAG)
                    .commit()
            }
        } catch (e: Exception) {
            android.util.Log.e("Inventario", "Error al iniciar InventarioActivity", e)
            Toast.makeText(this, tr(com.gomezmart.app.R.string.c_error_al_abrir_inventario, e.message), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private companion object {
        const val TAG = "inventario"
    }
}
