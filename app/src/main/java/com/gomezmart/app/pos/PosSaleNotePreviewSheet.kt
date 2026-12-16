package com.gomezmart.app.pos

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.SheetPosSaleNotePreviewBinding
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.ComprobantePdfGenerator
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ThermalPrinterManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import com.gomezmart.app.util.tr

interface PosSaleNoteHost {
    fun getSaleNoteItems(): List<SaleEntity>
}

/**
 * Vista previa e impresión real de Nota de Venta sincronizada al 100 % con la configuración
 * de "Mi tiquetera" (`ComprobantePdfGenerator.loadConfig` + `ThermalPrinterManager`):
 * - Misma tiquetera Bluetooth guardada (`printerMac`, `printerName`).
 * - Mismo formato de papel (`58mm` / `80mm`), cabecera, dirección, teléfono y pie de página.
 * - Misma regla de logo térmico B/N según suscripción: plan pago con logo activado -> logo propio;
 *   plan gratuito o logo propio desactivado -> logo oficial grande de GoMezMart.
 */
class PosSaleNotePreviewSheet : BottomSheetDialogFragment() {

    private var _binding: SheetPosSaleNotePreviewBinding? = null
    private val binding get() = _binding!!

    private var pairedPrinters: List<ThermalPrinterManager.PairedPrinter> = emptyList()
    private var selectedPrinter: ThermalPrinterManager.PairedPrinter? = null
    private var activeConfig: ComprobantePdfGenerator.ComprobanteConfig? = null
    private var resolvedLogoBitmap: Bitmap? = null
    private var useOwnLogoEffective: Boolean = false
    private var isPrinting: Boolean = false
    private var logoJob: Job? = null

    private val host: PosSaleNoteHost?
        get() = activity as? PosSaleNoteHost

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                requireContext(),
                tr(R.string.c_permite_el_acceso_a_dispositivos_cercano_2),
                Toast.LENGTH_LONG
            ).show()
        }
        refreshPrinters()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetPosSaleNotePreviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base
        val baseBottom = binding.rootSaleNoteSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootSaleNoteSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootSaleNoteSheet)

        val items = host?.getSaleNoteItems().orEmpty()
        if (items.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }

        binding.btnSaleNoteCancel.setOnClickListener { dismiss() }
        binding.btnPrinterAction.setOnClickListener { handlePrinterActionClick() }
        binding.btnSaleNotePrint.setOnClickListener { triggerPrint(items) }

        loadTicketConfigAndPreview(items)
        refreshPrinters()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            refreshPrinters()
        }
    }

    private fun loadTicketConfigAndPreview(items: List<SaleEntity>) {
        val ctx = requireContext()
        val cfg = ComprobantePdfGenerator.loadConfig(ctx)
        activeConfig = cfg

        val effectiveTier = BillingManager.normalizeTier(BillingManager.getActiveTier(ctx))
        val canUseCustomLogo = BillingManager.canUseCustomTicketLogo(effectiveTier)
        val planDisplayName = BillingManager.getDisplayName(effectiveTier)
        useOwnLogoEffective = canUseCustomLogo && cfg.useBusinessLogo

        val is58mm = cfg.paperFormat.equals(
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM,
            ignoreCase = true
        )
        binding.tvTicketFormatBadge.text = if (is58mm) tr(R.string.c_58_mm_termico_b_n) else tr(R.string.c_80_mm_termico_b_n)
        binding.tvReceiptPreview.textSize = if (is58mm) 11f else 9.5f

        val payload = buildTicketPayload(items, cfg, logoBitmap = null)
        binding.tvReceiptPreview.text = ThermalPrinterManager.formatPlainTextTicket(payload)

        // Cargar logo térmico B/N exacto según plan y configuración
        val maxLogoWidth = if (is58mm) 220 else 280
        logoJob?.cancel()
        logoJob = lifecycleScope.launch(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            var monoLogo: Bitmap? = null
            val caption: String

            if (useOwnLogoEffective) {
                val logoUrl = resolveActiveBusinessLogoUrl(appCtx)
                if (!logoUrl.isNullOrBlank()) {
                    val fetched = runCatching {
                        Glide.with(appCtx)
                            .asBitmap()
                            .load(logoUrl)
                            .submit(320, 320)
                            .get()
                    }.getOrNull()
                    if (fetched != null) {
                        monoLogo = ThermalPrinterManager.toThermalMonochromePreview(fetched, maxWidthPx = maxLogoWidth)
                        caption = tr(R.string.c_logo_termico_b_n_tu_empresa, planDisplayName)
                    } else {
                        monoLogo = loadGoMezMartMonoLogo(appCtx, maxLogoWidth)
                        caption = tr(R.string.c_logo_termico_b_n_gomezmart_no)
                    }
                } else {
                    monoLogo = loadGoMezMartMonoLogo(appCtx, maxLogoWidth)
                    caption = tr(R.string.c_logo_termico_b_n_gomezmart_sube)
                }
            } else {
                monoLogo = loadGoMezMartMonoLogo(appCtx, maxLogoWidth)
                caption = tr(R.string.c_logo_termico_b_n_gomezmart_plan, planDisplayName)
            }

            withContext(Dispatchers.Main) {
                if (_binding == null || !isAdded) return@withContext
                resolvedLogoBitmap = monoLogo
                if (monoLogo != null) {
                    binding.ivSaleNoteLogo.visibility = View.VISIBLE
                    binding.ivSaleNoteLogo.setImageBitmap(monoLogo)
                } else {
                    binding.ivSaleNoteLogo.visibility = View.GONE
                }
                binding.tvSaleNoteLogoCaption.text = caption
            }
        }
    }

    private fun buildTicketPayload(
        items: List<SaleEntity>,
        cfg: ComprobantePdfGenerator.ComprobanteConfig,
        logoBitmap: Bitmap?
    ): ThermalPrinterManager.TicketPayload {
        val ctx = requireContext()
        val first = items.firstOrNull()
        val docType = first?.documentType?.takeIf { it.isNotBlank() } ?: "NOTA_VENTA"
        val series = first?.series?.takeIf { it.isNotBlank() } ?: "NV01"
        val correlative = first?.correlative ?: 0
        val seriesNumber = String.format(Locale.getDefault(), "%s-%06d", series, correlative)
        val currency = CurrencyManager.getCurrency(ctx).symbol

        val lineItems = items.map { sale ->
            ThermalPrinterManager.TicketLineItem(
                name = sale.nombreProducto,
                quantity = sale.cantidad,
                unitPrice = sale.precioVenta
            )
        }

        // Asegurar formato térmico (si el usuario tenía A4 en PDF, el ticket térmico usa 58mm/80mm)
        val thermalCfg = if (cfg.paperFormat.equals(ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4, ignoreCase = true)) {
            cfg.copy(paperFormat = ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM)
        } else {
            cfg
        }

        return ThermalPrinterManager.TicketPayload(
            docType = docType,
            seriesNumber = seriesNumber,
            config = thermalCfg,
            customerName = first?.customerName.orEmpty(),
            customerDoc = first?.customerDoc.orEmpty(),
            items = lineItems,
            currencySymbol = currency,
            isSimulation = false,
            logoBitmap = logoBitmap,
            showGoMezMartFooter = !useOwnLogoEffective
        )
    }

    private fun refreshPrinters() {
        if (_binding == null || !isAdded) return
        val ctx = requireContext()

        if (!ThermalPrinterManager.hasBluetoothConnectPermission(ctx) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pairedPrinters = emptyList()
            selectedPrinter = null
            binding.tvPrinterName.text = tr(R.string.c_permiso_bluetooth_requerido)
            binding.tvPrinterStatus.text = tr(R.string.c_toca_para_habilitar_y_detectar_tu)
            binding.btnPrinterAction.text = tr(R.string.c_vincular_tiquetera)
            binding.cardPrinterStatus.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.amber_50))
            binding.cardPrinterStatus.strokeColor = ContextCompat.getColor(ctx, R.color.orange_200)
            updatePrintButtonEnabled(false)
            return
        }

        pairedPrinters = ThermalPrinterManager.getPairedPrinters(ctx)
        val cfg = activeConfig ?: ComprobantePdfGenerator.loadConfig(ctx).also { activeConfig = it }
        val savedMac = cfg.printerAddress.trim()

        selectedPrinter = pairedPrinters.firstOrNull { it.address.equals(savedMac, ignoreCase = true) }
            ?: selectedPrinter?.takeIf { sel -> pairedPrinters.any { it.address == sel.address } }
            ?: pairedPrinters.firstOrNull()

        val current = selectedPrinter
        if (current != null) {
            binding.tvPrinterName.text = current.name
            binding.tvPrinterStatus.text = if (pairedPrinters.size > 1) {
                "Tiquetera vinculada · ${pairedPrinters.size} disponibles"
            } else {
                tr(R.string.c_tiquetera_vinculada_lista_para_imprimir)
            }
            binding.btnPrinterAction.text = tr(R.string.c_cambiar)
            binding.cardPrinterStatus.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.emerald_50))
            binding.cardPrinterStatus.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_200)
            updatePrintButtonEnabled(!isPrinting)
        } else {
            binding.tvPrinterName.text = tr(R.string.c_sin_tiquetera_vinculada)
            binding.tvPrinterStatus.text = tr(R.string.c_vincula_tu_impresora_termica_por_bluetoo)
            binding.btnPrinterAction.text = tr(R.string.c_vincular_tiquetera)
            binding.cardPrinterStatus.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.slate_50))
            binding.cardPrinterStatus.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
            updatePrintButtonEnabled(false)
        }
    }

    private fun updatePrintButtonEnabled(enabled: Boolean) {
        binding.btnSaleNotePrint.isEnabled = enabled
        binding.btnSaleNotePrint.alpha = if (enabled) 1f else 0.45f
    }

    private fun handlePrinterActionClick() {
        val ctx = requireContext()
        if (!ThermalPrinterManager.hasBluetoothConnectPermission(ctx) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }

        if (pairedPrinters.isEmpty()) {
            openBluetoothSettings()
            return
        }

        val options = pairedPrinters.map { printer ->
            if (printer.address == selectedPrinter?.address) "✓ ${printer.name}" else printer.name
        } + tr(R.string.c_vincular_nueva_tiquetera_bluetooth)

        AlertDialog.Builder(ctx)
            .setTitle(tr(R.string.c_seleccionar_tiquetera))
            .setItems(options.toTypedArray()) { _, which ->
                if (which == pairedPrinters.size) {
                    openBluetoothSettings()
                } else {
                    val chosen = pairedPrinters[which]
                    selectedPrinter = chosen
                    savePrinterInTicketConfig(chosen)
                    refreshPrinters()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun triggerPrint(items: List<SaleEntity>) {
        if (isPrinting) return
        val printer = selectedPrinter
        if (printer == null) {
            handlePrinterActionClick()
            return
        }
        val ctx = requireContext()
        val cfg = activeConfig ?: ComprobantePdfGenerator.loadConfig(ctx)
        savePrinterInTicketConfig(printer)
        val payload = buildTicketPayload(items, cfg, logoBitmap = resolvedLogoBitmap)

        isPrinting = true
        binding.btnSaleNotePrint.text = ""
        binding.progressSaleNotePrint.visibility = View.VISIBLE
        updatePrintButtonEnabled(false)

        lifecycleScope.launch {
            val result = ThermalPrinterManager.printEscPosBluetooth(ctx, printer.address, payload)
            if (_binding == null || !isAdded) return@launch
            isPrinting = false
            binding.progressSaleNotePrint.visibility = View.GONE
            binding.btnSaleNotePrint.text = tr(R.string.c_imprimir)
            updatePrintButtonEnabled(selectedPrinter != null)

            result.onSuccess {
                Toast.makeText(ctx, tr(R.string.c_nota_de_venta_enviada_a, printer.name), Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(
                    ctx,
                    err.message ?: tr(R.string.c_no_se_pudo_conectar_con, printer.name),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun savePrinterInTicketConfig(printer: ThermalPrinterManager.PairedPrinter) {
        val ctx = requireContext()
        val current = activeConfig ?: ComprobantePdfGenerator.loadConfig(ctx)
        val updated = current.copy(printerAddress = printer.address, printerName = printer.name)
        activeConfig = updated
        ComprobantePdfGenerator.saveConfig(ctx, updated)
    }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            Toast.makeText(
                requireContext(),
                tr(R.string.c_vincula_tu_tiquetera_y_regresa_a),
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            Toast.makeText(requireContext(), tr(R.string.c_abre_ajustes_bluetooth_para_vincular_tu), Toast.LENGTH_LONG).show()
        }
    }

    private fun loadGoMezMartMonoLogo(appCtx: Context, maxWidthPx: Int): Bitmap? {
        val raw = runCatching {
            BitmapFactory.decodeResource(appCtx.resources, R.drawable.logotipo_de_gomezmart)
        }.getOrNull() ?: return null
        return ThermalPrinterManager.toThermalMonochromePreview(raw, maxWidthPx = maxWidthPx)
    }

    private fun resolveActiveBusinessLogoUrl(appCtx: Context): String? {
        val prefs = appCtx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val bType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        return prefs.getString("${bType}_logo_url", null)?.trim()?.takeIf { it.isNotBlank() }
            ?: prefs.getString("business_logo_url", null)?.trim()?.takeIf { it.isNotBlank() }
    }

    override fun onDestroyView() {
        logoJob?.cancel()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "PosSaleNotePreviewSheet"
    }
}
