package com.gomezmart.app.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import com.google.android.material.textfield.TextInputLayout

/**
 * Muchas pantallas traen "S/" escrito en el diseño (prefijos de campos y montos de ejemplo).
 * Cuando el negocio usa otra moneda, esto los cambia por el símbolo elegido en toda la app,
 * también en hojas y diálogos. Con soles no hace nada.
 */
object CurrencyViewFixer {

    private const val SOL = "S/"
    private val watched = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {
                (a as? FragmentActivity)?.supportFragmentManager?.registerFragmentLifecycleCallbacks(
                    object : FragmentManager.FragmentLifecycleCallbacks() {
                        override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                            if (f is NexiHotelBottomSheetDialog) return
                            try { f.view?.let { watch(it) } } catch (_: Exception) {}
                            try { (f as? DialogFragment)?.dialog?.window?.decorView?.let { watch(it) } } catch (_: Exception) {}
                        }
                    }, true
                )
            }
            override fun onActivityStarted(a: Activity) { if (a !is NexiChatActivity) try { watch(a.window.decorView) } catch (_: Exception) {} }
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Revisa la vista ahora y cada vez que se vuelve a dibujar (listas, montos que cambian). */
    fun watch(root: View) {
        if (!watched.add(root)) { fix(root); return }
        root.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (!root.isAttachedToWindow) return
                try { fix(root) } catch (_: Exception) {}
            }
        })
        fix(root)
    }

    fun fix(root: View) {
        val symbol = try { CurrencyManager.getSymbol(root.context).trim() } catch (_: Exception) { return }
        if (symbol == SOL || symbol.isBlank()) return
        walk(root, symbol)
    }

    /**
     * Solo cambia lo que sin duda es un texto de ejemplo del diseño: el prefijo de un campo, "(S/)",
     * "Tarifa S/", un "S/" suelto o montos en cero ("S/ 0.00"). Precios reales con S/ (por ejemplo,
     * de tiendas de Perú en el Mercado) no se tocan.
     */
    internal fun replaceSafe(text: String, symbol: String): String? {
        if (!text.contains(SOL) || text.length > 120) return null
        var out = text
        if (out.trim() == SOL) return out.replace(SOL, symbol)
        out = out.replace("($SOL)", "($symbol)")
        out = Regex("""S/(\s?)0(\.00)?(?![\d.,])""").replace(out) { "$symbol${it.groupValues[1].ifEmpty { " " }}0${it.groupValues[2]}" }
        if (out.endsWith(" $SOL")) out = out.removeSuffix(SOL) + symbol
        return out.takeIf { it != text }
    }

    private fun walk(v: View, symbol: String) {
        when (v) {
            is TextInputLayout -> {
                val p = v.prefixText?.toString()
                if (p != null && p.trim() == SOL) v.prefixText = "$symbol "
                v.hint?.toString()?.let { h -> replaceSafe(h, symbol)?.let { v.hint = it } }
            }
            is TextView -> {
                if (v !is EditText) v.text?.toString()?.let { t -> replaceSafe(t, symbol)?.let { v.text = it } }
                v.hint?.toString()?.let { h -> replaceSafe(h, symbol)?.let { v.hint = it } }
            }
        }
        // Las listas (chat de Nexi, Mercado, historial) se llenan desde el código con la moneda correcta
        // o la del anuncio: no se tocan.
        if (v is ViewGroup && v !is androidx.recyclerview.widget.RecyclerView) for (i in 0 until v.childCount) walk(v.getChildAt(i), symbol)
    }
}
