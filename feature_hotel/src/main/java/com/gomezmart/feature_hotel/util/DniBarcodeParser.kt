package com.gomezmart.feature_hotel.util

data class ParsedDniResult(
    val dni: String?,
    val fullName: String?,
    val rawText: String
)

object DniBarcodeParser {

    fun parse(raw: String): ParsedDniResult {
        val clean = raw.trim()
        if (clean.isEmpty()) return ParsedDniResult(null, null, raw)

        // Caso 1: Formato con separadores estándar de DNI PDF417 (| o tab o salto de línea)
        if (clean.contains("|")) {
            val parts = clean.split("|").map { it.trim() }.filter { it.isNotEmpty() }
            val dniPart = parts.firstOrNull { it.matches(Regex("^\\d{8}$")) }
            // En RENIEC suele ser: DNI | DIGITO | PATERNO | MATERNO | NOMBRES
            val textParts = parts.filter { !it.matches(Regex("^[0-9]+$")) }
            val name = if (textParts.size >= 2) {
                textParts.joinToString(" ")
            } else textParts.firstOrNull()

            if (!dniPart.isNullOrEmpty() || !name.isNullOrEmpty()) {
                return ParsedDniResult(dniPart, name?.uppercase(), raw)
            }
        }

        // Caso 2: Formato MRZ (DNI Electrónico / Pasaporte) con caracteres '<'
        if (clean.contains("<")) {
            val lines = clean.split("\n", "\r").map { it.trim() }.filter { it.isNotEmpty() }
            var foundDni: String? = null
            var foundName: String? = null

            for (line in lines) {
                val dniMatch = Regex("(\\d{8})").find(line)
                if (dniMatch != null && foundDni == null) {
                    foundDni = dniMatch.value
                }
                if (line.contains("<<")) {
                    val nameParts = line.split("<<")
                    val surnames = nameParts.getOrNull(0)?.replace("<", " ")?.trim() ?: ""
                    val givenNames = nameParts.getOrNull(1)?.replace("<", " ")?.trim() ?: ""
                    foundName = "$givenNames $surnames".trim().uppercase()
                }
            }

            if (foundDni != null || foundName != null) {
                return ParsedDniResult(foundDni, foundName, raw)
            }
        }

        // Caso 3: Buscar DNI de 8 dígitos con regex
        val dniRegex = Regex("\\b(\\d{8})\\b").find(clean)
        val extractedDni = dniRegex?.value

        // Si no se pudo estructurar el nombre, buscar si hay palabras en mayúscula
        val words = clean.split(Regex("[^A-Za-zÁÉÍÓÚáéíóúÑñ]+")).filter { it.length > 2 }
        val extractedName = if (words.isNotEmpty()) words.joinToString(" ").uppercase() else null

        return ParsedDniResult(extractedDni, extractedName, raw)
    }
}
