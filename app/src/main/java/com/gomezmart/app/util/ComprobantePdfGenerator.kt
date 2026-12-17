package com.gomezmart.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.gomezmart.app.data.SaleEntity
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

typealias ComprobanteConfig = ComprobantePdfGenerator.ComprobanteConfig

class ComprobantePdfGenerator(private val context: Context) {

    data class ComprobanteConfig(
        val businessName: String = "",
        val ruc: String = "",
        val address: String = "",
        val phone: String = "",
        val boletaSeries: String = DEFAULT_SERIE_BOLETA,
        val facturaSeries: String = DEFAULT_SERIE_FACTURA,
        val footerMessage: String = DEFAULT_FOOTER_MESSAGE,
        val paperFormat: String = PAPER_FORMAT_58MM, // "58MM", "80MM", "A4"
        val useBusinessLogo: Boolean = false,
        val printerName: String = "",
        val printerAddress: String = ""
    ) {
        // Alias retrocompatibles con nombres previos
        val razonSocial: String get() = businessName
        val direccion: String get() = address
        val telefono: String get() = phone
        val serieBoleta: String get() = boletaSeries
        val serieFactura: String get() = facturaSeries

        fun resolveSeries(documentType: String): String {
            return when (documentType.uppercase(Locale.ROOT)) {
                "BOLETA" -> boletaSeries.trim().ifBlank { DEFAULT_SERIE_BOLETA }.uppercase(Locale.ROOT)
                "FACTURA" -> facturaSeries.trim().ifBlank { DEFAULT_SERIE_FACTURA }.uppercase(Locale.ROOT)
                else -> "NV01"
            }
        }

        companion object {
            const val DEFAULT_SERIE_BOLETA = "B001"
            const val DEFAULT_SERIE_FACTURA = "F001"
            const val DEFAULT_FOOTER_MESSAGE = "¡Gracias por su compra!"
            const val PAPER_FORMAT_58MM = "58MM"
            const val PAPER_FORMAT_80MM = "80MM"
            const val PAPER_FORMAT_A4 = "A4"
        }
    }

    companion object {
        private const val PREFS_NAME = "BusinessPrefs"
        private val VALID_PAPER_FORMATS = setOf(
            ComprobanteConfig.PAPER_FORMAT_58MM,
            ComprobanteConfig.PAPER_FORMAT_80MM,
            ComprobanteConfig.PAPER_FORMAT_A4
        )

        fun loadConfig(context: Context): ComprobanteConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val bType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"

            val businessName = prefs.getString("${bType}_comprobante_name", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("${bType}_name", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("business_name", null)?.takeIf { it.isNotBlank() }
                ?: "MI NEGOCIO"

            val ruc = prefs.getString("${bType}_comprobante_ruc", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("${bType}_ruc", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("business_ruc", null)?.takeIf { it.isNotBlank() }
                ?: ""

            val address = prefs.getString("${bType}_comprobante_address", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("${bType}_address", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("business_address", null)?.takeIf { it.isNotBlank() }
                ?: ""

            val phone = prefs.getString("${bType}_comprobante_phone", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("${bType}_phone", null)?.takeIf { it.isNotBlank() }
                ?: prefs.getString("business_phone", null)?.takeIf { it.isNotBlank() }
                ?: ""

            val boletaSeries = prefs.getString("${bType}_comprobante_serie_boleta", null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.uppercase(Locale.ROOT)
                ?: ComprobanteConfig.DEFAULT_SERIE_BOLETA

            val facturaSeries = prefs.getString("${bType}_comprobante_serie_factura", null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.uppercase(Locale.ROOT)
                ?: ComprobanteConfig.DEFAULT_SERIE_FACTURA

            val footerKey = "${bType}_comprobante_footer"
            val footerMessage = if (prefs.contains(footerKey)) {
                prefs.getString(footerKey, "") ?: ""
            } else {
                ComprobanteConfig.DEFAULT_FOOTER_MESSAGE
            }

            val rawPaperFormat = prefs.getString("${bType}_comprobante_paper_format", null)
                ?.trim()
                ?.uppercase(Locale.ROOT)
            val paperFormat = if (rawPaperFormat in VALID_PAPER_FORMATS) {
                rawPaperFormat!!
            } else {
                ComprobanteConfig.PAPER_FORMAT_58MM
            }

            val useBusinessLogo = prefs.getBoolean("${bType}_comprobante_use_business_logo", false)
            val printerName = prefs.getString("${bType}_comprobante_printer_name", "")?.trim() ?: ""
            val printerAddress = prefs.getString("${bType}_comprobante_printer_address", "")?.trim() ?: ""

            return ComprobanteConfig(
                businessName = businessName,
                ruc = ruc,
                address = address,
                phone = phone,
                boletaSeries = boletaSeries,
                facturaSeries = facturaSeries,
                footerMessage = footerMessage,
                paperFormat = paperFormat,
                useBusinessLogo = useBusinessLogo,
                printerName = printerName,
                printerAddress = printerAddress
            )
        }

        fun saveConfig(context: Context, config: ComprobanteConfig) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val bType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"

            val cleanSerieBoleta = config.boletaSeries.trim()
                .ifBlank { ComprobanteConfig.DEFAULT_SERIE_BOLETA }
                .uppercase(Locale.ROOT)
            val cleanSerieFactura = config.facturaSeries.trim()
                .ifBlank { ComprobanteConfig.DEFAULT_SERIE_FACTURA }
                .uppercase(Locale.ROOT)
            val cleanPaperFormat = config.paperFormat.trim()
                .uppercase(Locale.ROOT)
                .takeIf { it in VALID_PAPER_FORMATS }
                ?: ComprobanteConfig.PAPER_FORMAT_58MM

            prefs.edit().apply {
                putString("${bType}_comprobante_name", config.businessName.trim())
                putString("${bType}_comprobante_ruc", config.ruc.trim())
                putString("${bType}_comprobante_address", config.address.trim())
                putString("${bType}_comprobante_phone", config.phone.trim())
                putString("${bType}_comprobante_serie_boleta", cleanSerieBoleta)
                putString("${bType}_comprobante_serie_factura", cleanSerieFactura)
                putString("${bType}_comprobante_footer", config.footerMessage.trim())
                putString("${bType}_comprobante_paper_format", cleanPaperFormat)
                putBoolean("${bType}_comprobante_use_business_logo", config.useBusinessLogo)
                putString("${bType}_comprobante_printer_name", config.printerName.trim())
                putString("${bType}_comprobante_printer_address", config.printerAddress.trim())
                apply()
            }
        }
    }

    fun generateComprobantePdf(
        transactions: List<SaleEntity>,
        isSimulation: Boolean = false,
        configOverride: ComprobanteConfig? = null
    ): File? {
        if (transactions.isEmpty()) return null

        val firstSale = transactions[0]
        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create() // A4
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val bType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val config = configOverride ?: loadConfig(context)

        val bName = config.razonSocial.ifBlank { "MI NEGOCIO" }
        val bRuc = config.ruc
        val bAddr = config.direccion
        val bPhone = config.telefono
        val oName = prefs.getString("${bType}_owner_name", "")
        val oDni = prefs.getString("${bType}_owner_dni", "")

        val showOwner = prefs.getBoolean("${bType}_show_owner", false)
        val showBusiness = prefs.getBoolean("${bType}_show_business", true)
        val showAddress = prefs.getBoolean("${bType}_show_address", true)
        val showPhone = prefs.getBoolean("${bType}_show_phone", true)

        val currency = com.gomezmart.app.util.CurrencyManager.getSymbol(context)

        // Banner superior discreto solo en modo simulación
        if (isSimulation) {
            val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FEE2E2")
                style = Paint.Style.FILL
            }
            val bannerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#B91C1C")
                textSize = 9.5f
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }
            canvas.drawRect(0f, 0f, 595f, 22f, bannerBg)
            canvas.drawText(
                tr(com.gomezmart.app.R.string.c_vista_previa_simulacion_documento_de_pru),
                595f / 2f,
                15f,
                bannerText
            )
        }

        // 1. CABECERA (EMISOR)
        boldPaint.textSize = 18f; boldPaint.color = Color.BLACK

        var headerY = 60f
        if ((showBusiness || configOverride != null) && bName.isNotEmpty()) {
            canvas.drawText(bName.uppercase(Locale.getDefault()), 50f, headerY, boldPaint)
            headerY += 20f
        }

        if (showOwner && !oName.isNullOrEmpty()) {
            paint.textSize = 12f; paint.color = Color.BLACK; paint.isFakeBoldText = true
            canvas.drawText("Titular: ${oName.uppercase(Locale.getDefault())}", 50f, headerY, paint)
            headerY += 15f
            if (!oDni.isNullOrEmpty()) {
                paint.isFakeBoldText = false
                canvas.drawText("DNI: $oDni", 50f, headerY, paint)
                headerY += 15f
            }
        }

        paint.textSize = 10f; paint.color = Color.DKGRAY; paint.isFakeBoldText = false
        if ((showAddress || configOverride != null) && bAddr.isNotEmpty()) {
            canvas.drawText(bAddr, 50f, headerY, paint)
            headerY += 15f
        }
        if ((showPhone || configOverride != null) && bPhone.isNotEmpty()) {
            canvas.drawText("Teléfono: $bPhone", 50f, headerY, paint)
        }

        // 2. RECUADRO DERECHO (NUMERACION)
        val rectPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.BLACK
        }
        canvas.drawRect(350f, 30f, 550f, 110f, rectPaint)

        boldPaint.textSize = 14f
        val docTitle = when (firstSale.documentType) {
            "BOLETA" -> tr(com.gomezmart.app.R.string.c_boleta_de_venta_electronica)
            "FACTURA" -> tr(com.gomezmart.app.R.string.c_factura_electronica)
            else -> "NOTA DE VENTA"
        }

        val titleY = if (docTitle.contains("\n")) 65f else 75f
        if (bRuc.isNotEmpty()) {
            canvas.drawText("RUC: $bRuc", 370f, 50f, boldPaint)
        } else if (showOwner && !oDni.isNullOrEmpty()) {
            canvas.drawText("DNI: $oDni", 370f, 50f, boldPaint)
        }

        boldPaint.textSize = 12f
        val lines = docTitle.split("\n")
        var currentY = titleY
        lines.forEach {
            canvas.drawText(it, 370f, currentY, boldPaint)
            currentY += 15f
        }

        boldPaint.textSize = 14f
        val resolvedSeries = if (isSimulation || firstSale.series.isBlank()) {
            config.resolveSeries(firstSale.documentType)
        } else {
            firstSale.series
        }
        val numbering = "$resolvedSeries-${String.format(Locale.US, "%06d", firstSale.correlative)}"
        canvas.drawText(numbering, 370f, currentY + 5f, boldPaint)

        // 3. DATOS DEL CLIENTE
        paint.color = Color.BLACK; paint.textSize = 10f
        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        canvas.drawText(tr(com.gomezmart.app.R.string.c_fecha_de_emision_2, sdf.format(Date(firstSale.timestamp))), 50f, 150f, paint)
        canvas.drawText("Cliente: ${firstSale.customerName.ifBlank { "ANÓNIMO" }}", 50f, 165f, paint)
        canvas.drawText("Documento: ${firstSale.customerDoc.ifBlank { "---" }}", 50f, 180f, paint)
        canvas.drawText("Dirección: ${firstSale.customerAddress.ifBlank { "---" }}", 50f, 195f, paint)
        canvas.drawText("Moneda: SOLES", 50f, 210f, paint)

        // 4. TABLA DE PRODUCTOS
        paint.isFakeBoldText = true
        canvas.drawText("Cant.", 50f, 245f, paint)
        canvas.drawText("Descripción", 100f, 245f, paint)
        canvas.drawText("P. Unit", 420f, 245f, paint)
        canvas.drawText("Importe", 500f, 245f, paint)
        canvas.drawLine(50f, 250f, 550f, 250f, paint)
        paint.isFakeBoldText = false

        var y = 270f
        for (item in transactions) {
            canvas.drawText(item.cantidad.toString(), 50f, y, paint)

            // Texto con salto de linea si es muy largo
            val name = item.nombreProducto
            if (name.length > 45) {
                canvas.drawText(name.take(45), 100f, y, paint)
                y += 15f
                canvas.drawText(name.substring(45), 100f, y, paint)
            } else {
                canvas.drawText(name, 100f, y, paint)
            }

            canvas.drawText(CurrencyManager.formatNumberGrouped(item.precioVenta), 420f, y, paint)
            canvas.drawText(CurrencyManager.formatNumberGrouped(item.total), 500f, y, paint)
            y += 20f
            if (y > 680) break // Evitar desborde
        }

        // 5. TOTALES Y MONTO EN LETRAS
        val total = transactions.sumOf { it.total }
        y += 20f
        canvas.drawLine(350f, y, 550f, y, paint)
        y += 20f

        if (firstSale.documentType == "FACTURA") {
            val subtotal = total / 1.18
            val igv = total - subtotal
            canvas.drawText("Gravada: $currency", 350f, y, paint); canvas.drawText(CurrencyManager.formatNumberGrouped(subtotal), 500f, y, paint); y += 15f
            canvas.drawText("IGV (18%): $currency", 350f, y, paint); canvas.drawText(CurrencyManager.formatNumberGrouped(igv), 500f, y, paint); y += 15f
        }

        boldPaint.textSize = 12f
        canvas.drawText("TOTAL: $currency", 350f, y, boldPaint)
        canvas.drawText(CurrencyManager.formatNumberGrouped(total), 500f, y, boldPaint)

        y += 35f
        paint.textSize = 10f; paint.isFakeBoldText = true
        val montoLetras = "SON: ${NumberToLetterConverter.convert(total)} SOLES"
        canvas.drawText(montoLetras, 50f, y, paint)

        paint.isFakeBoldText = false
        y += 25f
        if (firstSale.documentType != "NOTA_VENTA" && firstSale.documentType.isNotBlank()) {
            canvas.drawText(tr(com.gomezmart.app.R.string.c_representacion_impresa_de_la_electronica_2, firstSale.documentType), 50f, y, paint)
            y += 20f
        }

        // 6. PIE DE PÁGINA CONFIGURABLE
        val footer = config.footerMessage.trim()
        if (footer.isNotEmpty() && y < 810f) {
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = 10f
                isFakeBoldText = true
            }
            val footerY = maxOf(y + 10f, 770f).coerceAtMost(815f)
            canvas.drawLine(50f, footerY - 14f, 550f, footerY - 14f, Paint().apply {
                color = Color.LTGRAY
                strokeWidth = 1f
            })
            val chunks = footer.chunked(78)
            var currentFooterY = footerY
            for (line in chunks.take(2)) {
                canvas.drawText(line, 50f, currentFooterY, footerPaint)
                currentFooterY += 14f
            }
        }

        doc.finishPage(page)

        val file = if (isSimulation) {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeType = firstSale.documentType.ifBlank { "NOTA_VENTA" }
            File(exportDir, "SIMULACION_${safeType}_${resolvedSeries}.pdf")
        } else {
            val safeType = firstSale.documentType.ifBlank { "NOTA_VENTA" }
            val fileName = "${safeType}_${resolvedSeries}_${firstSale.correlative}.pdf"
            File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS), fileName)
        }
        return try {
            file.outputStream().use { doc.writeTo(it) }
            doc.close()
            file
        } catch (e: Exception) {
            doc.close()
            e.printStackTrace()
            null
        }
    }
}

object NumberToLetterConverter {
    private val UNIDADES = arrayOf("", "UN ", "DOS ", "TRES ", "CUATRO ", "CINCO ", "SEIS ", "SIETE ", "OCHO ", "NUEVE ")
    private val DECENAS = arrayOf("DIEZ ", "ONCE ", "DOCE ", "TRECE ", "CATORCE ", "QUINCE ", "DIECISEIS ", "DIECISIETE ", "DIECIOCHO ", "DIECINUEVE ")
    private val DECENAS_COMP = arrayOf("", "", "VEINTE ", "TREINTA ", "CUARENTA ", "CINCUENTA ", "SESENTA ", "SETENTA ", "OCHENTA ", "NOVENTA ")
    private val CENTENAS = arrayOf("", "CIENTO ", "DOSCIENTOS ", "TRESCIENTOS ", "CUATROCIENTOS ", "QUINIENTOS ", "SEISCIENTOS ", "SETECIENTOS ", "OCHOCIENTOS ", "NOVECIENTOS ")

    fun convert(amount: Double): String {
        val total = amount.toLong()
        val cents = ((amount - total) * 100).toInt()
        
        var result = ""
        if (total == 0L) result = "CERO "
        else if (total < 10) result = UNIDADES[total.toInt()]
        else if (total < 20) result = DECENAS[total.toInt() - 10]
        else if (total < 100) {
            val d = (total / 10).toInt()
            val u = (total % 10).toInt()
            result = DECENAS_COMP[d] + (if (u > 0) "Y " + UNIDADES[u] else "")
        } else if (total < 1000) {
            val c = (total / 100).toInt()
            val resto = (total % 100).toInt()
            result = if (c == 1 && resto == 0) "CIEN " else CENTENAS[c] + convertBase(resto)
        } else {
            result = total.toString() + " " // Simplificado para montos grandes por ahora
        }
        
        return "${result.trim()} CON ${String.format("%02d", cents)}/100"
    }

    private fun convertBase(n: Int): String {
        if (n == 0) return ""
        if (n < 10) return UNIDADES[n]
        if (n < 20) return DECENAS[n - 10]
        val d = n / 10
        val u = n % 10
        return DECENAS_COMP[d] + (if (u > 0) "Y " + UNIDADES[u] else "")
    }
}
