package com.gomezmart.app.util

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Generador nativo y ultraligero de archivos Excel reales (.xlsx - Office Open XML)
 * usando ZipOutputStream sin dependencias externas pesadas.
 * Abre directamente en Microsoft Excel, Google Sheets y WPS Office con tildes/ñ intactas.
 */
object HotelClientRegistryExcelGenerator {

    fun generateXlsx(
        context: Context,
        hotelName: String,
        periodLabel: String,
        rows: List<ClientPdfRow>,
        isStayBookMode: Boolean
    ): File {
        val sdfDate = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

        val headers = if (isStayBookMode) {
            listOf("#", "Fecha", "Cliente", "Documento", "Nacionalidad", "Teléfono", "Procedencia", "Habitación", "Noches", "Total", "Notas")
        } else {
            listOf("#", "Cliente", "Documento", "Nacionalidad", "Teléfono", "Procedencia", "Visitas", tr(com.gomezmart.app.R.string.c_ultima_visita), "Total Gastado", "Descripción / Notas")
        }

        val colWidths = if (isStayBookMode) {
            listOf(6, 18, 28, 16, 14, 15, 20, 14, 10, 14, 30)
        } else {
            listOf(6, 28, 16, 14, 15, 20, 10, 18, 15, 34)
        }

        val sheetXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("<cols>")
            colWidths.forEachIndexed { idx, w ->
                val c = idx + 1
                append("""<col min="$c" max="$c" width="$w" customWidth="1"/>""")
            }
            append("</cols>")
            append("<sheetData>")

            // Fila 1: Título del reporte
            val titleText = if (isStayBookMode) {
                "LIBRO DE REGISTRO DE CLIENTES - ${hotelName.ifBlank { "Mi Hotel" }} ($periodLabel)"
            } else {
                "DIRECTORIO DE CLIENTES - ${hotelName.ifBlank { "Mi Hotel" }} ($periodLabel)"
            }
            append("""<row r="1">""")
            append(inlineStringCell("A1", titleText, styleIndex = 2))
            append("</row>")

            // Fila 2: Vacía de respiro
            append("""<row r="2"/>""")

            // Fila 3: Encabezados con fondo morado y negrita
            append("""<row r="3">""")
            headers.forEachIndexed { idx, h ->
                append(inlineStringCell("${colLetter(idx)}3", h, styleIndex = 1))
            }
            append("</row>")

            // Filas de datos
            rows.forEachIndexed { i, r ->
                val rowNum = i + 4
                val nat = if (r.nationality == "FOREIGNER") "Extranjero" else "Nacional"
                val dateStr = if (r.lastDateTimestamp > 0L) sdfDate.format(Date(r.lastDateTimestamp)) else "-"
                append("""<row r="$rowNum">""")
                if (isStayBookMode) {
                    append(numberCell("${colLetter(0)}$rowNum", (i + 1).toString()))
                    append(inlineStringCell("${colLetter(1)}$rowNum", dateStr))
                    append(inlineStringCell("${colLetter(2)}$rowNum", r.name))
                    append(inlineStringCell("${colLetter(3)}$rowNum", r.doc.ifBlank { "-" }))
                    append(inlineStringCell("${colLetter(4)}$rowNum", nat))
                    append(inlineStringCell("${colLetter(5)}$rowNum", r.phone.ifBlank { "-" }))
                    append(inlineStringCell("${colLetter(6)}$rowNum", r.origin.ifBlank { "-" }))
                    append(inlineStringCell("${colLetter(7)}$rowNum", r.roomLabel))
                    append(numberCell("${colLetter(8)}$rowNum", r.nights.toString()))
                    append(numberCell("${colLetter(9)}$rowNum", CurrencyManager.formatNumber(r.totalSpent), styleIndex = 3))
                    append(inlineStringCell("${colLetter(10)}$rowNum", r.notes))
                } else {
                    append(numberCell("${colLetter(0)}$rowNum", (i + 1).toString()))
                    append(inlineStringCell("${colLetter(1)}$rowNum", r.name))
                    append(inlineStringCell("${colLetter(2)}$rowNum", r.doc.ifBlank { "-" }))
                    append(inlineStringCell("${colLetter(3)}$rowNum", nat))
                    append(inlineStringCell("${colLetter(4)}$rowNum", r.phone.ifBlank { "-" }))
                    append(inlineStringCell("${colLetter(5)}$rowNum", r.origin.ifBlank { "-" }))
                    append(numberCell("${colLetter(6)}$rowNum", r.visitsCount.toString()))
                    append(inlineStringCell("${colLetter(7)}$rowNum", dateStr))
                    append(numberCell("${colLetter(8)}$rowNum", CurrencyManager.formatNumber(r.totalSpent), styleIndex = 3))
                    append(inlineStringCell("${colLetter(9)}$rowNum", r.notes))
                }
                append("</row>")
            }

            append("</sheetData></worksheet>")
        }

        val prefix = if (isStayBookMode) "Libro_Clientes" else "Registro_Clientes"
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val outFile = File(exportDir, "${prefix}_$stamp.xlsx")

        ZipOutputStream(FileOutputStream(outFile)).use { zip ->
            writeZipEntry(zip, "[Content_Types].xml", CONTENT_TYPES_XML)
            writeZipEntry(zip, "_rels/.rels", RELS_XML)
            writeZipEntry(zip, "xl/workbook.xml", WORKBOOK_XML)
            writeZipEntry(zip, "xl/_rels/workbook.xml.rels", WORKBOOK_RELS_XML)
            writeZipEntry(zip, "xl/styles.xml", STYLES_XML)
            writeZipEntry(zip, "xl/worksheets/sheet1.xml", sheetXml)
        }

        return outFile
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun colLetter(index: Int): String {
        return ('A'.code + index).toChar().toString()
    }

    private fun escapeXml(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
            .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")
    }

    private fun inlineStringCell(ref: String, text: String, styleIndex: Int = 0): String {
        val styleAttr = if (styleIndex > 0) """ s="$styleIndex"""" else ""
        return """<c r="$ref" t="inlineStr"$styleAttr><is><t>${escapeXml(text)}</t></is></c>"""
    }

    private fun numberCell(ref: String, num: String, styleIndex: Int = 0): String {
        val styleAttr = if (styleIndex > 0) """ s="$styleIndex"""" else ""
        return """<c r="$ref"$styleAttr><v>$num</v></c>"""
    }

    private const val CONTENT_TYPES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>"""

    private const val RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    private const val WORKBOOK_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="Registro de Clientes" sheetId="1" r:id="rId1"/>
  </sheets>
</workbook>"""

    private const val WORKBOOK_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="3">
    <font><sz val="11"/><name val="Calibri"/></font>
    <font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
    <font><b/><sz val="13"/><color rgb="FF4C1D95"/><name val="Calibri"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FF6D28D9"/><bgColor indexed="64"/></patternFill></fill>
  </fills>
  <borders count="1">
    <border><left/><right/><top/><bottom/><diagonal/></border>
  </borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="4">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
    <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
  </cellXfs>
</styleSheet>"""
}
