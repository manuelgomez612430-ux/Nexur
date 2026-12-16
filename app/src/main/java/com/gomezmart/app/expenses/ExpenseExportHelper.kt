package com.gomezmart.app.expenses

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.gomezmart.app.util.CurrencyManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Genera reportes de gastos en formato CSV (compatible con Excel / Google Sheets en español)
 * y los comparte de forma segura vía FileProvider (`${applicationId}.provider`).
 */
object ExpenseExportHelper {

    fun exportAndShareCsv(
        context: Context,
        items: List<UnifiedExpenseItem>,
        periodLabel: String,
        systemLabel: String
    ): Boolean {
        return try {
            val dateFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            val fileStamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            val sb = StringBuilder()
            // BOM UTF-8 para que Excel abra acentos y símbolos correctamente
            sb.append('\uFEFF')
            sb.appendLine("Fecha,Sistema,Tipo,Categoría,Concepto,Cuenta,Estado,Monto")

            var total = 0.0
            for (item in items) {
                val fecha = dateFmt.format(Date(item.timestamp))
                val tipo = if (item.isPersonal) "Personal" else "Negocio"
                val estado = if (item.isPaid) "Pagado" else "Programado"
                if (item.isPaid) total += item.amount
                sb.appendLine(
                    listOf(
                        csvEscape(fecha),
                        csvEscape(item.system.displayName),
                        csvEscape(tipo),
                        csvEscape(item.category),
                        csvEscape(item.concept),
                        csvEscape(item.accountName.ifBlank { "Efectivo" }),
                        csvEscape(estado),
                        com.gomezmart.app.util.CurrencyManager.formatNumber(item.amount)
                    ).joinToString(",")
                )
            }
            sb.appendLine(",,,,,,TOTAL PAGADO,${com.gomezmart.app.util.CurrencyManager.formatNumber(total)}")

            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(exportDir, "Gastos_${systemLabel.replace(" ", "_")}_$fileStamp.csv")
            file.writeText(sb.toString(), Charsets.UTF_8)

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
            val shareText = "Reporte de Gastos ($systemLabel · $periodLabel)\n" +
                "Registros: ${items.size} | Total pagado: ${CurrencyManager.format(total, context)}"

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "Reporte de Gastos · $periodLabel")
                putExtra(Intent.EXTRA_TEXT, shareText)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, tr(com.gomezmart.app.R.string.c_compartir_reporte_de_gastos)))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun csvEscape(raw: String): String {
        val clean = raw.replace("\"", "\"\"")
        return "\"$clean\""
    }
}
