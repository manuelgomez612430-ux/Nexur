package com.gomezmart.app.performance

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import com.gomezmart.app.util.tr

/** PDF A4 sencillo con los números del Rendimiento, para el banco, un socio o el contador. */
object PerformanceReportPdf {

    /** Renglones con etiqueta vacía se dibujan como subtítulo de sección. */
    fun write(file: File, business: String, subtitle: String, rows: List<Pair<String, String>>) {
        val doc = PdfDocument()
        val w = 595; val h = 842; val margin = 48f
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 22f; typeface = Typeface.DEFAULT_BOLD; color = Color.parseColor("#1E1B4B") }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f; color = Color.parseColor("#5B6170") }
        val section = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f; typeface = Typeface.DEFAULT_BOLD; color = Color.parseColor("#7C3AED") }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f; color = Color.parseColor("#111827") }
        val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; color = Color.parseColor("#111827"); textAlign = Paint.Align.RIGHT }
        val line = Paint().apply { color = Color.parseColor("#ECEAF3"); strokeWidth = 1f }

        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create())
        var c = page.canvas
        var y = margin + 10
        c.drawText(business, margin, y, title); y += 20
        c.drawText(subtitle + tr(com.gomezmart.app.R.string.c_generado_el) + SimpleDateFormat("dd/MM/yyyy HH:mm", PerformancePeriod.LOCALE).format(Date()), margin, y, sub); y += 28

        for ((k, v) in rows) {
            if (y > h - margin - 30) {
                c.drawText("GoMezMart", margin, h - 24f, sub)
                doc.finishPage(page)
                pageNo++
                page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create())
                c = page.canvas
                y = margin
            }
            if (k.isEmpty()) {
                y += 10
                c.drawText(v, margin, y, section); y += 18
            } else {
                c.drawText(k.take(60), margin, y, label)
                c.drawText(v.take(30), w - margin, y, value)
                y += 6; c.drawLine(margin, y, w - margin, y, line); y += 14
            }
        }
        c.drawText(tr(com.gomezmart.app.R.string.c_hecho_con_gomezmart), margin, h - 24f, sub)
        doc.finishPage(page)
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}
