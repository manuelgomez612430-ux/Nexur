package com.gomezmart.app.performance

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.databinding.FragmentPerformanceBinding
import com.gomezmart.app.featured.FeaturedMetricsSection
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar
import com.gomezmart.app.util.tr

/**
 * Esqueleto común del Rendimiento: cabecera, periodos, carga, plan de pago y reporte PDF.
 * Cada sistema (Tienda, Hospedaje, Préstamos) solo arma sus tarjetas en [buildContent].
 */
abstract class BasePerformanceFragment : Fragment() {

    /** PRODUCTS, HOTEL o LOANS. */
    protected abstract val system: String
    protected abstract val defaultName: String
    /** Hospedaje y Préstamos abrían el menú lateral desde esta pantalla: se conserva. */
    protected open val showMenuButton: Boolean = false

    /** Carga los datos (en segundo plano) y arma las tarjetas dentro de [into]. Devuelve el reporte. */
    protected abstract suspend fun buildContent(into: LinearLayout, period: PerformancePeriod, isPaid: Boolean): List<Pair<String, String>>

    private var _binding: FragmentPerformanceBinding? = null
    protected val binding get() = _binding!!
    protected lateinit var ui: PerformanceUi
    private lateinit var content: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var featuredSlot: FrameLayout
    protected lateinit var period: PerformancePeriod
    private var loadJob: Job? = null
    private var lastReport: List<Pair<String, String>> = emptyList()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPerformanceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ui = PerformanceUi(requireContext())
        period = PerformancePeriod.load(requireContext(), system)
        val col = binding.columnPerformance
        val basePad = col.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            col.setPadding(col.paddingLeft, basePad + top, col.paddingRight, col.paddingBottom)
            insets
        }

        col.addView(header())
        chips = ui.row(6)
        col.addView(HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, spaced(12))
        content = ui.column(14)
        col.addView(content, spaced(14))
        featuredSlot = FrameLayout(requireContext())
        col.addView(featuredSlot, spaced(4))

        // Destacados (vistas/clics del Mercado): FeaturedMetricsSection lo pone arriba; lo
        // bajamos al final, junto a "Tu negocio en el Mercado", para que arriba quede la ganancia.
        activity?.let { FeaturedMetricsSection.attach(it, viewLifecycleOwner, view, system) }
        col.findViewWithTag<View>("featured_metrics_section")?.let { card ->
            col.removeView(card)
            featuredSlot.addView(card)
        }
        renderChips()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) reload()
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        super.onDestroyView()
        _binding = null
    }

    protected fun isPaidPlan(ctx: Context): Boolean =
        BillingManager.isPaidTier(BillingManager.getActiveTier(ctx)) || BillingManager.hasActiveCourtesyPlan(ctx)

    protected fun money(v: Double): String = CurrencyManager.format(v, requireContext())

    protected fun openPlans() {
        activity?.let { BillingManager.showSubscriptionBottomSheet(it, null) }
    }

    protected fun reload() {
        val ctx = context ?: return
        if (_binding == null) return
        // Refresca "hoy/este mes" si la app quedó abierta de un día para otro.
        if (period.kind != PerformancePeriod.Kind.CUSTOM) period = PerformancePeriod.load(ctx, system)
        loadJob?.cancel()
        if (content.childCount == 0) content.addView(ui.empty(tr(com.gomezmart.app.R.string.c_calculando_tu_rendimiento)))
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            val fresh = ui.column(14)
            val report = runCatching { buildContent(fresh, period, isPaidPlan(ctx)) }
                .onFailure { it.printStackTrace() }
                .getOrNull()
            if (_binding == null) return@launch
            content.removeAllViews()
            if (report == null) {
                content.addView(ui.empty(tr(com.gomezmart.app.R.string.c_no_pudimos_calcular_el_rendimiento_desli)))
                return@launch
            }
            lastReport = report
            while (fresh.childCount > 0) {
                val v = fresh.getChildAt(0)
                fresh.removeViewAt(0)
                content.addView(v)
            }
        }
    }

    private fun spaced(topDp: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(topDp) }

    private fun businessName(): String {
        val p = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return p.getString("${system}_name", null)?.takeIf { it.isNotBlank() }
            ?: p.getString("business_name", null)?.takeIf { it.isNotBlank() }
            ?: defaultName
    }

    private fun header(): View = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (showMenuButton) {
            addView(ui.text("☰", 22f, PerformanceUi.Palette.INK, bold = true).apply {
                gravity = Gravity.CENTER
                minWidth = ui.dp(44); minHeight = ui.dp(44)
                contentDescription = tr(com.gomezmart.app.R.string.c_abrir_menu)
                isClickable = true
                setOnClickListener { (activity as? com.gomezmart.app.MainActivity)?.openSideMenu() }
            }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { marginEnd = ui.dp(6) })
        }
        val left = ui.column(2)
        left.addView(ui.text("RENDIMIENTO", 12f, PerformanceUi.Palette.MUTED, bold = true).apply { letterSpacing = 0.05f })
        left.addView(ui.text(businessName(), 22f, PerformanceUi.Palette.INK, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(MaterialButton(requireContext()).apply {
            text = tr(com.gomezmart.app.R.string.c_reporte)
            isAllCaps = false
            cornerRadius = ui.dp(12)
            minHeight = ui.dp(44)
            setBackgroundColor(PerformanceUi.Palette.PURPLE)
            setTextColor(Color.WHITE)
            contentDescription = "Descargar reporte PDF"
            setOnClickListener { shareReport() }
        })
    }

    private fun renderChips() {
        chips.removeAllViews()
        val k = period.kind
        chips.addView(ui.chip("Hoy", k == PerformancePeriod.Kind.TODAY) { pick(PerformancePeriod.today()) })
        chips.addView(ui.chip("7 días", k == PerformancePeriod.Kind.WEEK) { pick(PerformancePeriod.week()) })
        chips.addView(ui.chip("Este mes", k == PerformancePeriod.Kind.MONTH) { pick(PerformancePeriod.month()) })
        chips.addView(ui.chip(if (k == PerformancePeriod.Kind.CUSTOM) period.heroSuffix().removePrefix("del ") else "Elegir fechas…", k == PerformancePeriod.Kind.CUSTOM) { pickRange() })
    }

    private fun pick(p: PerformancePeriod) {
        period = p
        PerformancePeriod.save(requireContext(), system, p.kind)
        renderChips()
        content.removeAllViews()
        reload()
    }

    private fun pickRange() {
        val ctx = context ?: return
        val now = Calendar.getInstance()
        DatePickerDialog(ctx, { _, y1, m1, d1 ->
            val start = Calendar.getInstance().apply { set(y1, m1, d1, 0, 0, 0) }.timeInMillis
            DatePickerDialog(ctx, { _, y2, m2, d2 ->
                val end = Calendar.getInstance().apply { set(y2, m2, d2, 0, 0, 0) }.timeInMillis
                pick(PerformancePeriod.custom(minOf(start, end), maxOf(start, end)))
            }, y1, m1, d1).apply { setTitle("Fecha final") }.show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).apply { setTitle("Fecha inicial") }.show()
    }

    /** Reporte PDF del periodo (función de los planes de pago). */
    private fun shareReport() {
        val ctx = context ?: return
        if (!isPaidPlan(ctx)) {
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_el_reporte_pdf_es_parte_de), Toast.LENGTH_SHORT).show()
            openPlans()
            return
        }
        if (lastReport.isEmpty()) {
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_espera_a_que_termine_de_calcular), Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, "Rendimiento_${system}_${System.currentTimeMillis()}.pdf")
            PerformanceReportPdf.write(file, businessName(), "Rendimiento " + period.heroSuffix(), lastReport)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Rendimiento - ${businessName()}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, tr(com.gomezmart.app.R.string.c_compartir_reporte)))
        }.onFailure {
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_no_se_pudo_crear_el_reporte), Toast.LENGTH_SHORT).show()
        }
    }
}
