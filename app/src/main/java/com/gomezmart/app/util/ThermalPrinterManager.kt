package com.gomezmart.app.util

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Motor de impresión térmica ESC/POS (Bluetooth SPP 58mm / 80mm), conversión monocromo real
 * (Floyd-Steinberg B/N) y despacho A4 / Wi-Fi mediante Android PrintManager para GoMezMart.
 */
object ThermalPrinterManager {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val ESC_INIT = byteArrayOf(0x1B, 0x40)
    private val ESC_SELECT_CP858 = byteArrayOf(0x1B, 0x74, 0x13)
    private val ESC_ALIGN_LEFT = byteArrayOf(0x1B, 0x61, 0x00)
    private val ESC_ALIGN_CENTER = byteArrayOf(0x1B, 0x61, 0x01)
    private val ESC_FEED_4_LINES = byteArrayOf(0x1B, 0x64, 0x04)
    private val GS_PARTIAL_CUT = byteArrayOf(0x1D, 0x56, 0x42, 0x00)

    data class PairedPrinter(
        val name: String,
        val address: String
    )

    data class TicketLineItem(
        val name: String,
        val quantity: Int,
        val unitPrice: Double
    )

    data class TicketPayload(
        val docType: String,
        val seriesNumber: String,
        val config: ComprobantePdfGenerator.ComprobanteConfig,
        val customerName: String,
        val customerDoc: String,
        val items: List<TicketLineItem>,
        val currencySymbol: String = "S/",
        val isSimulation: Boolean = true,
        val logoBitmap: Bitmap? = null,
        val showGoMezMartFooter: Boolean = true
    )

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun getPairedPrinters(context: Context): List<PairedPrinter> {
        if (!hasBluetoothConnectPermission(context)) return emptyList()
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: return emptyList()
            val bonded = adapter.bondedDevices ?: return emptyList()
            bonded.mapNotNull { device ->
                val address = device.address?.trim().orEmpty()
                if (address.isBlank()) {
                    null
                } else {
                    val name = device.name?.trim()?.takeIf { it.isNotBlank() } ?: "Impresora Bluetooth"
                    PairedPrinter(name = name, address = address)
                }
            }.sortedBy { it.name.lowercase(Locale.ROOT) }
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Recorta los bordes vacíos (transparentes o blanco puro) de un logo para que
     * no se vea diminuto dentro de un cuadrado sobredimensionado.
     */
    fun trimLogoWhitespace(source: Bitmap): Bitmap {
        if (source.width <= 0 || source.height <= 0) return source
        val bounds = findContentBounds(source)
        if (bounds.left == 0 && bounds.top == 0 &&
            bounds.right == source.width && bounds.bottom == source.height
        ) {
            return source
        }
        return Bitmap.createBitmap(
            source,
            bounds.left,
            bounds.top,
            max(1, bounds.width()),
            max(1, bounds.height())
        )
    }

    /**
     * Convierte cualquier imagen/logo en un bitmap monocromo real (1-bit visual)
     * con recorte automático de márgenes vacíos y dithering Floyd-Steinberg.
     * Los píxeles blancos se exportan como [Color.TRANSPARENT] y los negros como #111827
     * para fundirse directamente sobre el papel térmico sin parche cuadrado blanco.
     */
    fun toThermalMonochromePreview(source: Bitmap, maxWidthPx: Int = 280): Bitmap {
        if (source.width <= 0 || source.height <= 0) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.TRANSPARENT)
            }
        }

        val srcRect = findContentBounds(source)
        val srcWidth = max(1, srcRect.width())
        val srcHeight = max(1, srcRect.height())

        val clampedMaxWidth = max(8, maxWidthPx)
        val scale = if (srcWidth > clampedMaxWidth) {
            clampedMaxWidth.toFloat() / srcWidth.toFloat()
        } else {
            1f
        }
        val targetWidth = max(8, (srcWidth * scale).roundToInt())
        val targetHeight = max(8, (srcHeight * scale).roundToInt())

        // Componer sobre fondo blanco puro para calcular luminancia/dithering limpia en PNG transparentes.
        val flattened = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flattened)
        canvas.drawColor(Color.WHITE)
        val dstRect = android.graphics.Rect(0, 0, targetWidth, targetHeight)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, srcRect, dstRect, paint)

        val pixelCount = targetWidth * targetHeight
        val pixels = IntArray(pixelCount)
        flattened.getPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)

        // Luminancia en escala de grises + leve refuerzo de contraste para papel térmico.
        val luma = FloatArray(pixelCount)
        for (i in 0 until pixelCount) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val gray = 0.299f * r + 0.587f * g + 0.114f * b
            val contrasted = ((gray - 128f) * 1.15f + 128f).coerceIn(0f, 255f)
            luma[i] = contrasted
        }

        // Dithering Floyd-Steinberg real en B/N con fondo transparente y tinta #111827
        val inkColor = 0xFF111827.toInt()
        val outPixels = IntArray(pixelCount)
        for (y in 0 until targetHeight) {
            val rowOffset = y * targetWidth
            for (x in 0 until targetWidth) {
                val idx = rowOffset + x
                val oldVal = luma[idx]
                val newVal = if (oldVal < 128f) 0f else 255f
                outPixels[idx] = if (newVal == 0f) inkColor else Color.TRANSPARENT
                val error = oldVal - newVal

                if (x + 1 < targetWidth) {
                    luma[idx + 1] = (luma[idx + 1] + error * (7f / 16f)).coerceIn(0f, 255f)
                }
                if (y + 1 < targetHeight) {
                    val nextRow = (y + 1) * targetWidth
                    if (x - 1 >= 0) {
                        luma[nextRow + x - 1] = (luma[nextRow + x - 1] + error * (3f / 16f)).coerceIn(0f, 255f)
                    }
                    luma[nextRow + x] = (luma[nextRow + x] + error * (5f / 16f)).coerceIn(0f, 255f)
                    if (x + 1 < targetWidth) {
                        luma[nextRow + x + 1] = (luma[nextRow + x + 1] + error * (1f / 16f)).coerceIn(0f, 255f)
                    }
                }
            }
        }

        flattened.recycle()
        return Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
        }
    }

    private fun findContentBounds(source: Bitmap): android.graphics.Rect {
        val w = source.width
        val h = source.height
        val row = IntArray(w)
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1

        for (y in 0 until h) {
            source.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                val a = (c ushr 24) and 0xFF
                if (a < 24) continue
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r >= 245 && g >= 245 && b >= 245) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }

        if (maxX < minX || maxY < minY) {
            return android.graphics.Rect(0, 0, w, h)
        }
        val left = max(0, minX - 1)
        val top = max(0, minY - 1)
        val right = min(w, maxX + 2)
        val bottom = min(h, maxY + 2)
        return android.graphics.Rect(left, top, right, bottom)
    }

    /**
     * Formatea el ticket monoespaciado exacto a 32 columnas (58mm) o 48 columnas (80mm / A4).
     */
    fun formatPlainTextTicket(payload: TicketPayload): String {
        val cols = if (payload.config.paperFormat.equals(
                ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM,
                ignoreCase = true
            )
        ) 32 else 48

        val sb = StringBuilder()
        val cfg = payload.config
        val docTypeUpper = payload.docType.trim().uppercase(Locale.ROOT)
        val currency = payload.currencySymbol.ifBlank { "S/" }

        // 1. Cabecera del negocio
        val businessName = cfg.businessName.trim().ifBlank { "MI NEGOCIO" }.uppercase(Locale.getDefault())
        appendCenteredWrapped(sb, businessName, cols)
        if (cfg.ruc.isNotBlank()) {
            appendCenteredWrapped(sb, "RUC: ${cfg.ruc.trim()}", cols)
        }
        if (cfg.address.isNotBlank()) {
            appendCenteredWrapped(sb, cfg.address.trim(), cols)
        }
        if (cfg.phone.isNotBlank()) {
            appendCenteredWrapped(sb, "Tel: ${cfg.phone.trim()}", cols)
        }
        sb.appendLine(repeatChar('=', cols))

        // 2. Banner de simulación
        if (payload.isSimulation) {
            appendCenteredWrapped(sb, "*** MODO SIMULACION ***", cols)
            appendCenteredWrapped(sb, "SIN VALIDEZ TRIBUTARIA", cols)
            sb.appendLine(repeatChar('-', cols))
        }

        // 3. Tipo de comprobante y serie-número
        val docTitle = when (docTypeUpper) {
            "BOLETA" -> "BOLETA DE VENTA ELECTRONICA"
            "FACTURA" -> "FACTURA ELECTRONICA"
            else -> "NOTA DE VENTA"
        }
        appendCenteredWrapped(sb, docTitle, cols)
        if (payload.seriesNumber.isNotBlank()) {
            appendCenteredWrapped(sb, payload.seriesNumber.trim(), cols)
        }
        sb.appendLine(repeatChar('-', cols))

        // 4. Fecha y cliente
        val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        sb.appendLine(fitLine("Fecha: $dateStr", cols))
        val customerName = payload.customerName.trim().ifBlank { "CLIENTE VARIOS" }
        appendWrapped(sb, "Cliente: $customerName", cols)
        val customerDoc = payload.customerDoc.trim()
        if (customerDoc.isNotBlank() && customerDoc != "---") {
            sb.appendLine(fitLine("Doc: $customerDoc", cols))
        }
        sb.appendLine(repeatChar('-', cols))

        // 5. Tabla de ítems
        sb.appendLine(twoColumns("CANT  DESCRIPCION", "IMPORTE", cols))
        sb.appendLine(repeatChar('-', cols))

        var grandTotal = 0.0
        for (item in payload.items) {
            val safeQty = max(0, item.quantity)
            val lineTotal = safeQty * item.unitPrice
            grandTotal += lineTotal

            val itemName = item.name.trim().ifBlank { "Producto" }
            val qtyPrefix = "${safeQty}x "
            val priceRight = "$currency${formatMoney(lineTotal)}"
            val singleLineLeft = "$qtyPrefix$itemName"

            if (singleLineLeft.length + 1 + priceRight.length <= cols) {
                sb.appendLine(twoColumns(singleLineLeft, priceRight, cols))
            } else {
                appendWrapped(sb, itemName, cols)
                val detailLeft = "  $safeQty x $currency${formatMoney(item.unitPrice)}"
                sb.appendLine(twoColumns(detailLeft, priceRight, cols))
            }
        }

        sb.appendLine(repeatChar('-', cols))

        // 6. Totales (Subtotal + IGV 18% si FACTURA o BOLETA)
        if (docTypeUpper == "FACTURA" || docTypeUpper == "BOLETA") {
            val subtotal = grandTotal / 1.18
            val igv = grandTotal - subtotal
            sb.appendLine(twoColumns("SUBTOTAL:", "$currency ${formatMoney(subtotal)}", cols))
            sb.appendLine(twoColumns("IGV (18%):", "$currency ${formatMoney(igv)}", cols))
        }
        sb.appendLine(twoColumns("TOTAL:", "$currency ${formatMoney(grandTotal)}", cols))
        sb.appendLine(repeatChar('=', cols))

        // 7. Aviso legal / simulación SUNAT
        when {
            docTypeUpper == "NOTA_VENTA" || docTypeUpper.isBlank() -> {
                appendCenteredWrapped(sb, tr(com.gomezmart.app.R.string.c_documento_interno_de_control), cols)
                appendCenteredWrapped(sb, "No valido como comprobante SUNAT.", cols)
            }
            payload.isSimulation -> {
                appendCenteredWrapped(sb, tr(com.gomezmart.app.R.string.c_vista_previa_en_modo_simulacion), cols)
                appendCenteredWrapped(sb, "Emision oficial requiere SUNAT.", cols)
            }
            else -> {
                appendCenteredWrapped(sb, tr(com.gomezmart.app.R.string.c_representacion_impresa_de_la), cols)
                appendCenteredWrapped(sb, "$docTypeUpper ELECTRONICA", cols)
            }
        }

        // 8. Pie de página configurable
        val footer = cfg.footerMessage.trim()
        if (footer.isNotBlank()) {
            sb.appendLine()
            appendCenteredWrapped(sb, footer, cols)
        }

        if (payload.showGoMezMartFooter) {
            sb.appendLine()
            appendCenteredWrapped(sb, tr(com.gomezmart.app.R.string.c_emitido_con_gomezmart), cols)
        }

        return sb.toString().trimEnd()
    }

    /**
     * Envía el ticket vía Bluetooth SPP ESC/POS (inicialización, logo raster GS v 0 si existe,
     * texto CP858 seguro, avance de papel y corte parcial GS V 66 0).
     */
    @SuppressLint("MissingPermission")
    suspend fun printEscPosBluetooth(
        context: Context,
        macAddress: String,
        payload: TicketPayload
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!hasBluetoothConnectPermission(context)) {
            return@withContext Result.failure(
                SecurityException(tr(com.gomezmart.app.R.string.c_se_requiere_permiso_de_bluetooth_para))
            )
        }
        val cleanMac = macAddress.trim()
        if (cleanMac.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException(tr(com.gomezmart.app.R.string.c_no_hay_una_ticketera_bluetooth_vinculada))
            )
        }

        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
            ?: return@withContext Result.failure(
                IllegalStateException(tr(com.gomezmart.app.R.string.c_este_dispositivo_no_cuenta_con_bluetooth))
            )
        if (!adapter.isEnabled) {
            return@withContext Result.failure(
                IllegalStateException(tr(com.gomezmart.app.R.string.c_activa_el_bluetooth_antes_de_imprimir))
            )
        }

        var socket: BluetoothSocket? = null
        var outputStream: OutputStream? = null
        try {
            val device = adapter.getRemoteDevice(cleanMac)
            try {
                adapter.cancelDiscovery()
            } catch (_: Exception) {
                // Ignorar si no hay permiso de scan; no impide la conexión SPP
            }

            socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket.connect()
            outputStream = socket.outputStream

            val buffer = ByteArrayOutputStream()
            buffer.write(ESC_INIT)
            buffer.write(ESC_SELECT_CP858)

            // Logo raster 1-bit GS v 0
            payload.logoBitmap?.let { logo ->
                val is58mm = payload.config.paperFormat.equals(
                    ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM,
                    ignoreCase = true
                )
                val targetWidth = if (is58mm) 280 else 384
                val monoLogo = toThermalMonochromePreview(logo, maxWidthPx = targetWidth)
                try {
                    buffer.write(ESC_ALIGN_CENTER)
                    buffer.write(encodeRasterBitImageGsV0(monoLogo))
                    buffer.write(0x0A)
                } finally {
                    monoLogo.recycle()
                }
            }

            // Texto formateado en CP858 / ISO-8859-1 seguro
            buffer.write(ESC_ALIGN_LEFT)
            val text = formatPlainTextTicket(payload) + "\n"
            buffer.write(encodeEscPosCp858(text))

            // Avance de papel y corte parcial
            buffer.write(ESC_FEED_4_LINES)
            buffer.write(GS_PARTIAL_CUT)

            val data = buffer.toByteArray()
            val chunkSize = 512
            var offset = 0
            while (offset < data.size) {
                val len = min(chunkSize, data.size - offset)
                outputStream.write(data, offset, len)
                outputStream.flush()
                offset += len
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try {
                outputStream?.close()
            } catch (_: Exception) {
            }
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Lanza el flujo nativo de impresión Android (PrintManager) para impresoras A4 / Wi-Fi / PDF.
     */
    fun printPdfWithAndroidPrintManager(activity: Activity, pdfFile: File, jobName: String) {
        if (!pdfFile.exists() || activity.isFinishing || activity.isDestroyed) return
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val safeJobName = jobName.trim().ifBlank { "GoMezMart_Comprobante" }
        val adapter = PdfFilePrintDocumentAdapter(pdfFile, safeJobName)
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
            .build()
        printManager.print(safeJobName, adapter, attributes)
    }

    private class PdfFilePrintDocumentAdapter(
        private val pdfFile: File,
        private val documentName: String
    ) : PrintDocumentAdapter() {

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: CancellationSignal?,
            callback: LayoutResultCallback?,
            extras: Bundle?
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback?.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(documentName)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                .build()
            callback?.onLayoutFinished(info, true)
        }

        override fun onWrite(
            pages: Array<out PageRange>?,
            destination: ParcelFileDescriptor?,
            cancellationSignal: CancellationSignal?,
            callback: WriteResultCallback?
        ) {
            if (destination == null) {
                callback?.onWriteFailed(tr(com.gomezmart.app.R.string.c_destino_de_impresion_no_disponible))
                return
            }
            try {
                FileInputStream(pdfFile).use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        val buf = ByteArray(8192)
                        var read: Int
                        while (input.read(buf).also { read = it } >= 0) {
                            if (cancellationSignal?.isCanceled == true) {
                                callback?.onWriteCancelled()
                                return
                            }
                            if (read > 0) {
                                output.write(buf, 0, read)
                            }
                        }
                        output.flush()
                    }
                }
                callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback?.onWriteFailed(e.message ?: tr(com.gomezmart.app.R.string.c_error_al_escribir_el_documento_pdf))
            }
        }
    }

    /**
     * Codifica un bitmap monocromo en comando ESC/POS raster bit image `GS v 0`.
     */
    private fun encodeRasterBitImageGsV0(monoBitmap: Bitmap): ByteArray {
        val width = monoBitmap.width
        val height = monoBitmap.height
        val widthBytes = (width + 7) / 8

        val pixels = IntArray(width * height)
        monoBitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val out = ByteArrayOutputStream(8 + widthBytes * height)
        // GS v 0 m xL xH yL yH
        out.write(0x1D)
        out.write(0x76)
        out.write(0x30)
        out.write(0x00) // modo normal
        out.write(widthBytes and 0xFF)
        out.write((widthBytes shr 8) and 0xFF)
        out.write(height and 0xFF)
        out.write((height shr 8) and 0xFF)

        for (y in 0 until height) {
            val rowOffset = y * width
            for (byteCol in 0 until widthBytes) {
                var slice = 0
                for (bit in 0 until 8) {
                    val x = byteCol * 8 + bit
                    if (x < width) {
                        val color = pixels[rowOffset + x]
                        val a = (color ushr 24) and 0xFF
                        val r = (color shr 16) and 0xFF
                        val g = (color shr 8) and 0xFF
                        val b = color and 0xFF
                        val isBlack = a >= 128 && (r + g + b) < 384
                        if (isBlack) {
                            slice = slice or (1 shl (7 - bit))
                        }
                    }
                }
                out.write(slice)
            }
        }
        return out.toByteArray()
    }

    /**
     * Convierte texto Unicode a bytes CP858 seguros para impresoras térmicas ESC/POS.
     */
    private fun encodeEscPosCp858(text: String): ByteArray {
        val out = ByteArrayOutputStream(text.length)
        for (ch in text) {
            val mapped: Int = when (ch) {
                in '\u0000'..'\u007F' -> ch.code
                'á' -> 0xA0
                'é' -> 0x82
                'í' -> 0xA1
                'ó' -> 0xA2
                'ú' -> 0xA3
                'ü' -> 0x81
                'ñ' -> 0xA4
                'Ñ' -> 0xA5
                'Á' -> 0xB5
                'É' -> 0x90
                'Í' -> 0xD6
                'Ó' -> 0xE0
                'Ú' -> 0xE9
                'Ü' -> 0x9A
                '¡' -> 0xAD
                '¿' -> 0xA8
                '°' -> 0xF8
                '€' -> 0xD5
                '—', '–' -> '-'.code
                '•' -> '*'.code
                else -> '?'.code
            }
            out.write(mapped)
        }
        return out.toByteArray()
    }

    private fun formatMoney(value: Double): String {
        return CurrencyManager.formatNumberGrouped(value)
    }

    private fun repeatChar(ch: Char, count: Int): String {
        return ch.toString().repeat(max(0, count))
    }

    private fun fitLine(text: String, cols: Int): String {
        return if (text.length <= cols) text else text.take(cols)
    }

    private fun twoColumns(left: String, right: String, cols: Int): String {
        if (right.length >= cols) return right.take(cols)
        val maxLeft = max(0, cols - right.length - 1)
        val trimmedLeft = if (left.length > maxLeft) left.take(maxLeft) else left
        val spaces = max(1, cols - trimmedLeft.length - right.length)
        return trimmedLeft + " ".repeat(spaces) + right
    }

    private fun appendWrapped(sb: StringBuilder, text: String, cols: Int) {
        for (line in wrapText(text, cols)) {
            sb.appendLine(line)
        }
    }

    private fun appendCenteredWrapped(sb: StringBuilder, text: String, cols: Int) {
        for (line in wrapText(text, cols)) {
            val pad = max(0, (cols - line.length) / 2)
            sb.appendLine(" ".repeat(pad) + line)
        }
    }

    private fun wrapText(text: String, cols: Int): List<String> {
        val clean = text.replace("\r", "").trim()
        if (clean.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        for (paragraph in clean.split("\n")) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            var current = StringBuilder()
            for (word in words) {
                if (word.length > cols) {
                    if (current.isNotEmpty()) {
                        result.add(current.toString())
                        current = StringBuilder()
                    }
                    var start = 0
                    while (start < word.length) {
                        val end = min(start + cols, word.length)
                        val chunk = word.substring(start, end)
                        if (end < word.length) {
                            result.add(chunk)
                        } else {
                            current.append(chunk)
                        }
                        start = end
                    }
                } else if (current.isEmpty()) {
                    current.append(word)
                } else if (current.length + 1 + word.length <= cols) {
                    current.append(' ').append(word)
                } else {
                    result.add(current.toString())
                    current = StringBuilder(word)
                }
            }
            if (current.isNotEmpty()) {
                result.add(current.toString())
            }
        }
        return result
    }
}
