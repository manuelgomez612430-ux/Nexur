package com.gomezmart.app.expenses

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Evaluador seguro y puro (sin dependencias Android) para la calculadora integrada
 * en la hoja de registro rápido de gastos. Soporta expresiones encadenadas como:
 *   "96+58", "120.5-15+4", "12*3", "100/4", "35.50".
 */
object ExpenseCalculatorEngine {

    private val operators = setOf('+', '-', '*', '/', '×', '÷')

    fun appendToken(current: String, token: String): String {
        val clean = current.trim()
        if (token.isEmpty()) return clean

        // Operadores
        if (token.length == 1 && token[0] in operators) {
            val op = normalizeOp(token[0])
            if (clean.isEmpty()) return ""
            val last = clean.last()
            if (last in operators) {
                return clean.dropLast(1) + op
            }
            if (last == '.') {
                return clean.dropLast(1) + op
            }
            return clean + op
        }

        // Punto decimal
        if (token == ".") {
            val lastSegment = currentNumberSegment(clean)
            if (lastSegment.contains('.')) return clean
            return if (lastSegment.isEmpty()) "${clean}0." else "$clean."
        }

        // Dígitos ("0".."9" o "00")
        val lastSegment = currentNumberSegment(clean)
        if (lastSegment.length >= 10) return clean
        val dotIdx = lastSegment.indexOf('.')
        if (dotIdx >= 0 && (lastSegment.length - dotIdx - 1) >= 2) {
            return clean
        }

        if (token == "00") {
            if (lastSegment.isEmpty() || lastSegment == "0") return if (lastSegment.isEmpty()) "${clean}0" else clean
            if (dotIdx >= 0) {
                val decimals = lastSegment.length - dotIdx - 1
                return if (decimals == 1) "${clean}0" else clean
            }
            return clean + "00"
        }

        if (lastSegment == "0" && token != ".") {
            return clean.dropLast(1) + token
        }

        return clean + token
    }

    fun backspace(current: String): String {
        return if (current.isNotEmpty()) current.dropLast(1) else ""
    }

    fun hasPendingOperator(expression: String): Boolean {
        val clean = expression.trim()
        if (clean.isEmpty()) return false
        return clean.any { it in operators }
    }

    /**
     * Evalúa una expresión aritmética respetando precedencia (*, / antes que +, -).
     * Retorna null si la expresión está vacía o inválida, y 0.0 si el resultado es <= 0.
     */
    fun evaluate(expression: String): Double? {
        val clean = expression
            .replace("×", "*")
            .replace("÷", "/")
            .replace(",", ".")
            .replace(" ", "")
            .trimEnd('+', '-', '*', '/', '.')

        if (clean.isEmpty()) return null

        val numbers = mutableListOf<Double>()
        val ops = mutableListOf<Char>()

        var i = 0
        while (i < clean.length) {
            val start = i
            if (clean[i] == '-' && (i == 0 || clean[i - 1] in operators)) {
                i++
            }
            while (i < clean.length && (clean[i].isDigit() || clean[i] == '.')) {
                i++
            }
            if (i == start) return null
            val num = clean.substring(start, i).toDoubleOrNull() ?: return null
            numbers.add(num)

            if (i < clean.length) {
                val ch = clean[i]
                if (ch !in setOf('+', '-', '*', '/')) return null
                ops.add(ch)
                i++
            }
        }

        if (numbers.isEmpty()) return null
        if (ops.size >= numbers.size) {
            ops.removeAt(ops.lastIndex)
        }

        // Paso 1: multiplicación y división
        var idx = 0
        while (idx < ops.size) {
            val op = ops[idx]
            if (op == '*' || op == '/') {
                val left = numbers[idx]
                val right = numbers[idx + 1]
                val res = when (op) {
                    '*' -> left * right
                    '/' -> if (abs(right) < 1e-9) return null else left / right
                    else -> left
                }
                numbers[idx] = res
                numbers.removeAt(idx + 1)
                ops.removeAt(idx)
            } else {
                idx++
            }
        }

        // Paso 2: suma y resta
        var total = numbers[0]
        for (j in ops.indices) {
            val right = numbers[j + 1]
            total = if (ops[j] == '+') total + right else total - right
        }

        if (total.isNaN() || total.isInfinite()) return null
        val rounded = (total * 100.0).roundToLong() / 100.0
        return rounded.coerceAtLeast(0.0)
    }

    fun formatEditableResult(value: Double): String {
        val rounded = (value * 100.0).roundToLong() / 100.0
        return if (abs(rounded - rounded.toLong().toDouble()) < 1e-6) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded)
        }
    }

    fun formatDisplayExpression(expression: String): String {
        return expression
            .replace("*", " × ")
            .replace("/", " ÷ ")
            .replace("+", " + ")
            .replace("-", " − ")
            .replace("  ", " ")
            .trim()
    }

    private fun normalizeOp(op: Char): Char = when (op) {
        '×' -> '*'
        '÷' -> '/'
        else -> op
    }

    private fun currentNumberSegment(expr: String): String {
        val lastOpIdx = expr.indexOfLast { it in operators }
        return if (lastOpIdx >= 0) expr.substring(lastOpIdx + 1) else expr
    }
}
