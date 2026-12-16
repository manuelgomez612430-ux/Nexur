package com.gomezmart.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ClientPdfRow(
    val name: String,
    val doc: String,
    val phone: String,
    val origin: String,
    val nationality: String,
    val notes: String,
    val visitsCount: Int,
    val totalSpent: Double,
    val lastDateTimestamp: Long,
    val roomLabel: String = "",
    val nights: Int = 0,
    val clientTag: String = "NORMAL"
)

/**
 * Generador profesional de PDF (A4) para el Registro de Clientes y Libro de Estadías del Hotel.
 */
object HotelClientRegistryPdfGenerator {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN_X = 28f

    fun generateDirectoryPdf(
        context: Context,
        hotelName: String,
        periodLabel: String,
        rows: List<ClientPdfRow>,
        isStayBookMode: Boolean
    ): File {
        val doc = PdfDocument()
        val sdfDate = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val sdfDateTime = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val nowStr = sdfDateTime.format(Date())

        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#6D28D9") }
        val tableHeaderBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EDE9FE") }
        val rowAltBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F8FAFC") }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            strokeWidth = 0.7f
        }
        val kpiBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F5F3FF") }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E9D5FF")
            textSize = 9.5f
        }
        val thPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4C1D95")
            textSize = 8.2f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 8f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 7.8f
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 7.2f
        }
        val totalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#059669")
            textSize = 8f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val totalRevenue = rows.sumOf { it.totalSpent }
        val totalVisits = if (isStayBookMode) rows.size else rows.sumOf { it.visitsCount }

        val rowsPerFirstPage = 23
        val rowsPerNextPage = 28
        val totalPages = if (rows.size <= rowsPerFirstPage) {
            1
        } else {
            1 + ((rows.size - rowsPerFirstPage + rowsPerNextPage - 1) / rowsPerNextPage)
        }

        var rowIdx = 0
        for (pageNum in 1..totalPages) {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNum).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            var y = 0f

            if (pageNum == 1) {
                // Cabecera principal morada
                canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), 76f, headerBgPaint)
                val reportTitle = if (isStayBookMode) "LIBRO DE REGISTRO DE CLIENTES" else "DIRECTORIO DE CLIENTES DEL HOTEL"
                canvas.drawText(reportTitle, MARGIN_X, 30f, titlePaint)
                canvas.drawText(
                    tr(com.gomezmart.app.R.string.c_periodo, hotelName.ifBlank { "Mi Hotel" }, periodLabel),
                    MARGIN_X, 48f, subtitlePaint
                )
                canvas.drawText("Generado: $nowStr", MARGIN_X, 63f, subtitlePaint)

                // Tarjeta de resumen KPI
                y = 88f
                canvas.drawRoundRect(RectF(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + 40f), 8f, 8f, kpiBgPaint)
                val kpiLabelPaint = Paint(mutedPaint).apply { textSize = 7.5f }
                val kpiValuePaint = Paint(cellBoldPaint).apply { textSize = 11f; color = Color.parseColor("#4C1D95") }

                canvas.drawText(if (isStayBookMode) "REGISTROS" else "CLIENTES", MARGIN_X + 14f, y + 15f, kpiLabelPaint)
                canvas.drawText("${rows.size}", MARGIN_X + 14f, y + 31f, kpiValuePaint)

                canvas.drawText("ESTADÍAS / VISITAS", MARGIN_X + 155f, y + 15f, kpiLabelPaint)
                canvas.drawText("$totalVisits", MARGIN_X + 155f, y + 31f, kpiValuePaint)

                canvas.drawText("TOTAL ACUMULADO", MARGIN_X + 320f, y + 15f, kpiLabelPaint)
                val kpiMoneyPaint = Paint(kpiValuePaint).apply { color = Color.parseColor("#059669") }
                canvas.drawText(CurrencyManager.format(totalRevenue, context), MARGIN_X + 320f, y + 31f, kpiMoneyPaint)

                y = 140f
            } else {
                canvas.drawText(
                    tr(com.gomezmart.app.R.string.c_registro_de_clientes_cont, hotelName.ifBlank { "Mi Hotel" }),
                    MARGIN_X, 32f, mutedPaint
                )
                y = 44f
            }

            // Encabezado de tabla
            canvas.drawRoundRect(RectF(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + 22f), 4f, 4f, tableHeaderBgPaint)
            val thY = y + 14f
            if (isStayBookMode) {
                canvas.drawText("#", MARGIN_X + 4f, thY, thPaint)
                canvas.drawText("FECHA", MARGIN_X + 22f, thY, thPaint)
                canvas.drawText("CLIENTE", MARGIN_X + 74f, thY, thPaint)
                canvas.drawText("DOCUMENTO", MARGIN_X + 206f, thY, thPaint)
                canvas.drawText("TELÉFONO", MARGIN_X + 274f, thY, thPaint)
                canvas.drawText("PROCEDENCIA", MARGIN_X + 340f, thY, thPaint)
                canvas.drawText("HAB.", MARGIN_X + 428f, thY, thPaint)
                canvas.drawText("TOTAL", MARGIN_X + 478f, thY, thPaint)
            } else {
                canvas.drawText("#", MARGIN_X + 4f, thY, thPaint)
                canvas.drawText("CLIENTE", MARGIN_X + 22f, thY, thPaint)
                canvas.drawText("DOCUMENTO", MARGIN_X + 168f, thY, thPaint)
                canvas.drawText("TELÉFONO", MARGIN_X + 240f, thY, thPaint)
                canvas.drawText("PROCEDENCIA", MARGIN_X + 308f, thY, thPaint)
                canvas.drawText("VISITAS", MARGIN_X + 394f, thY, thPaint)
                canvas.drawText(tr(com.gomezmart.app.R.string.c_ult_visita), MARGIN_X + 434f, thY, thPaint)
                canvas.drawText("TOTAL", MARGIN_X + 488f, thY, thPaint)
            }
            y += 24f

            val maxRowsThisPage = if (pageNum == 1) rowsPerFirstPage else rowsPerNextPage
            var drawnOnPage = 0
            val rowHeight = 25f

            while (rowIdx < rows.size && drawnOnPage < maxRowsThisPage) {
                val r = rows[rowIdx]
                if (drawnOnPage % 2 == 1) {
                    canvas.drawRect(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + rowHeight, rowAltBgPaint)
                }

                val textY = y + 11.5f
                val subY = y + 21f
                val docTxt = r.doc.ifBlank { "-" }
                val phoneTxt = r.phone.ifBlank { "-" }
                val originTxt = r.origin.ifBlank { "-" }
                val dateTxt = if (r.lastDateTimestamp > 0L) sdfDate.format(Date(r.lastDateTimestamp)) else "-"
                val moneyTxt = CurrencyManager.format(r.totalSpent, context)

                if (isStayBookMode) {
                    canvas.drawText("${rowIdx + 1}", MARGIN_X + 4f, textY, mutedPaint)
                    canvas.drawText(dateTxt, MARGIN_X + 22f, textY, cellPaint)
                    canvas.drawText(fitText(r.name, cellBoldPaint, 126f), MARGIN_X + 74f, textY, cellBoldPaint)
                    if (r.notes.isNotBlank()) {
                        canvas.drawText(fitText("Nota: ${r.notes}", mutedPaint, 190f), MARGIN_X + 74f, subY, mutedPaint)
                    }
                    canvas.drawText(fitText(docTxt, cellPaint, 64f), MARGIN_X + 206f, textY, cellPaint)
                    canvas.drawText(fitText(phoneTxt, cellPaint, 62f), MARGIN_X + 274f, textY, cellPaint)
                    canvas.drawText(fitText(originTxt, cellPaint, 82f), MARGIN_X + 340f, textY, cellPaint)
                    canvas.drawText(fitText("${r.roomLabel} (${r.nights}n)", cellPaint, 48f), MARGIN_X + 428f, textY, cellPaint)
                    canvas.drawText(fitText(moneyTxt, totalPaint, 60f), MARGIN_X + 478f, textY, totalPaint)
                } else {
                    canvas.drawText("${rowIdx + 1}", MARGIN_X + 4f, textY, mutedPaint)
                    canvas.drawText(fitText(r.name, cellBoldPaint, 140f), MARGIN_X + 22f, textY, cellBoldPaint)
                    val natLabel = if (r.nationality == "FOREIGNER") "Extranjero" else "Nacional"
                    val subInfo = if (r.notes.isNotBlank()) "$natLabel · ${r.notes}" else natLabel
                    canvas.drawText(fitText(subInfo, mutedPaint, 210f), MARGIN_X + 22f, subY, mutedPaint)
                    canvas.drawText(fitText(docTxt, cellPaint, 68f), MARGIN_X + 168f, textY, cellPaint)
                    canvas.drawText(fitText(phoneTxt, cellPaint, 64f), MARGIN_X + 240f, textY, cellPaint)
                    canvas.drawText(fitText(originTxt, cellPaint, 82f), MARGIN_X + 308f, textY, cellPaint)
                    canvas.drawText("${r.visitsCount}", MARGIN_X + 404f, textY, cellBoldPaint)
                    canvas.drawText(dateTxt, MARGIN_X + 434f, textY, cellPaint)
                    canvas.drawText(fitText(moneyTxt, totalPaint, 56f), MARGIN_X + 488f, textY, totalPaint)
                }

                y += rowHeight
                canvas.drawLine(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y, dividerPaint)
                rowIdx++
                drawnOnPage++
            }

            // Pie de página
            drawFooter(canvas, pageNum, totalPages, mutedPaint)
            doc.finishPage(page)
        }

        val prefix = if (isStayBookMode) "Libro_Clientes" else "Registro_Clientes"
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportDir, "${prefix}_$stamp.pdf")
        FileOutputStream(outFile).use { doc.writeTo(it) }
        doc.close()
        return outFile
    }

    /**
     * Genera una ficha PDF individual de un cliente con sus datos y sus estadías.
     */
    fun generateSingleClientPdf(
        context: Context,
        hotelName: String,
        client: ClientPdfRow,
        stays: List<ClientPdfRow>
    ): File {
        val doc = PdfDocument()
        val sdfDate = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create()
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas

        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#6D28D9") }
        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F8FAFC") }
        val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E9D5FF")
            textSize = 9.5f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 8.5f
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4C1D95")
            textSize = 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#334155")
            textSize = 8.5f
        }

        // Header
        canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), 74f, headerBgPaint)
        canvas.drawText("FICHA DE CLIENTE", MARGIN_X, 30f, titlePaint)
        canvas.drawText(hotelName.ifBlank { "Mi Hotel" }, MARGIN_X, 49f, subtitlePaint)
        canvas.drawText("Emitido: ${SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())}", MARGIN_X, 63f, subtitlePaint)

        // Datos principales
        var y = 92f
        val cardRect = RectF(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + 150f)
        canvas.drawRoundRect(cardRect, 10f, 10f, cardBgPaint)
        canvas.drawRoundRect(cardRect, 10f, 10f, cardStrokePaint)

        canvas.drawText("NOMBRE COMPLETO", MARGIN_X + 16f, y + 22f, labelPaint)
        canvas.drawText(fitText(client.name, valuePaint, 340f), MARGIN_X + 16f, y + 38f, valuePaint)

        val natTxt = if (client.nationality == "FOREIGNER") "Extranjero" else "Nacional"
        canvas.drawText("NACIONALIDAD", MARGIN_X + 380f, y + 22f, labelPaint)
        canvas.drawText(natTxt, MARGIN_X + 380f, y + 38f, valuePaint)

        canvas.drawText("DOCUMENTO (DNI / PASAPORTE)", MARGIN_X + 16f, y + 66f, labelPaint)
        canvas.drawText(client.doc.ifBlank { "No registrado" }, MARGIN_X + 16f, y + 82f, valuePaint)

        canvas.drawText("TELÉFONO", MARGIN_X + 210f, y + 66f, labelPaint)
        canvas.drawText(client.phone.ifBlank { "No registrado" }, MARGIN_X + 210f, y + 82f, valuePaint)

        canvas.drawText("PROCEDENCIA", MARGIN_X + 380f, y + 66f, labelPaint)
        canvas.drawText(fitText(client.origin.ifBlank { "-" }, valuePaint, 145f), MARGIN_X + 380f, y + 82f, valuePaint)

        canvas.drawText("DESCRIPCIÓN / NOTAS", MARGIN_X + 16f, y + 110f, labelPaint)
        canvas.drawText(
            fitText(client.notes.ifBlank { "Sin notas adicionales" }, cellPaint, PAGE_WIDTH - MARGIN_X * 2 - 32f),
            MARGIN_X + 16f, y + 128f, cellPaint
        )

        // Historial de estadías
        y = 266f
        canvas.drawText(tr(com.gomezmart.app.R.string.c_historial_de_estadias, stays.size), MARGIN_X, y, sectionPaint)
        y += 14f

        if (stays.isEmpty()) {
            canvas.drawText(tr(com.gomezmart.app.R.string.c_este_cliente_aun_no_registra_estadias), MARGIN_X, y + 14f, labelPaint)
        } else {
            val thBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EDE9FE") }
            val thPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#4C1D95")
                textSize = 8.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawRoundRect(RectF(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + 22f), 4f, 4f, thBg)
            canvas.drawText("FECHA", MARGIN_X + 10f, y + 14f, thPaint)
            canvas.drawText("HABITACIÓN", MARGIN_X + 115f, y + 14f, thPaint)
            canvas.drawText("NOCHES", MARGIN_X + 260f, y + 14f, thPaint)
            canvas.drawText("TOTAL", MARGIN_X + 360f, y + 14f, thPaint)
            y += 28f

            val divider = Paint().apply { color = Color.parseColor("#E2E8F0"); strokeWidth = 0.7f }
            stays.take(20).forEach { s ->
                val dStr = if (s.lastDateTimestamp > 0L) sdfDate.format(Date(s.lastDateTimestamp)) else "-"
                canvas.drawText(dStr, MARGIN_X + 10f, y + 10f, cellPaint)
                canvas.drawText(s.roomLabel, MARGIN_X + 115f, y + 10f, cellPaint)
                canvas.drawText("${s.nights} noche(s)", MARGIN_X + 260f, y + 10f, cellPaint)
                canvas.drawText(CurrencyManager.format(s.totalSpent, context), MARGIN_X + 360f, y + 10f, valuePaint)
                y += 22f
                canvas.drawLine(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y, divider)
            }
        }

        drawFooter(canvas, 1, 1, labelPaint)
        doc.finishPage(page)

        val safeName = client.name.replace(Regex("[^a-zA-Z0-9_]"), "_").take(24)
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportDir, "Ficha_Cliente_${safeName}_${System.currentTimeMillis()}.pdf")
        FileOutputStream(outFile).use { doc.writeTo(it) }
        doc.close()
        return outFile
    }

    private fun drawFooter(canvas: Canvas, pageNum: Int, totalPages: Int, paint: Paint) {
        canvas.drawText(tr(com.gomezmart.app.R.string.c_gomezmart_registro_de_clientes), MARGIN_X, PAGE_HEIGHT - 16f, paint)
        val pageLabel = "Página $pageNum de $totalPages"
        val textW = paint.measureText(pageLabel)
        canvas.drawText(pageLabel, PAGE_WIDTH - MARGIN_X - textW, PAGE_HEIGHT - 16f, paint)
    }

    private fun fitText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}
