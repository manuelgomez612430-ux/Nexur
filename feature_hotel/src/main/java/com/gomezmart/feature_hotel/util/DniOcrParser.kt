package com.gomezmart.feature_hotel.util

import java.util.Calendar
import java.util.Locale

/**
 * Datos leídos de la foto de un DNI peruano (azul o electrónico).
 * Todo se procesa en el teléfono: el texto llega de ML Kit en el dispositivo.
 */
data class DniOcrResult(
    val dni: String? = null,
    val givenNames: String? = null,
    val surnames: String? = null,
    /** "M" o "F" */
    val sex: String? = null,
    /** Fecha de nacimiento como yyyy-MM-dd */
    val birthDate: String? = null,
    val age: Int? = null,
    val fromMrz: Boolean = false
) {
    val hasAnyData: Boolean
        get() = !dni.isNullOrBlank() || !givenNames.isNullOrBlank() || !surnames.isNullOrBlank() ||
            !sex.isNullOrBlank() || !birthDate.isNullOrBlank()

    /** Cuántos de los 5 datos principales se pudieron leer. */
    val foundCount: Int
        get() = listOf(dni, givenNames, surnames, sex, birthDate).count { !it.isNullOrBlank() }
}

object DniOcrParser {

    private val LABEL_WORDS = listOf(
        "APELLIDO", "NOMBRE", "NACIMIENTO", "SEXO", "ESTADO", "CIVIL", "EMISION", "EMISIÓN",
        "CADUCIDAD", "VENCIMIENTO", "INSCRIPCION", "INSCRIPCIÓN", "REPUBLICA", "REPÚBLICA",
        "PERU", "PERÚ", "DOCUMENTO", "IDENTIDAD", "NACIONAL", "REGISTRO", "UBIGEO", "DNI",
        "RENIEC", "DONACION", "DONACIÓN", "ORGANOS", "ÓRGANOS", "GRUPO", "RESTRICCION", "DIRECCION",
        "DOMICILIO", "FIRMA"
    )

    fun parse(rawText: String, today: Calendar = Calendar.getInstance()): DniOcrResult {
        val mrz = parseMrz(rawText, today)
        val front = parseFront(rawText, today)
        if (mrz == null) return front
        // La zona MRZ (reverso) es la más fiable; el anverso completa lo que falte.
        return DniOcrResult(
            dni = mrz.dni ?: front.dni,
            givenNames = mrz.givenNames ?: front.givenNames,
            surnames = mrz.surnames ?: front.surnames,
            sex = mrz.sex ?: front.sex,
            birthDate = mrz.birthDate ?: front.birthDate,
            age = mrz.age ?: front.age,
            fromMrz = true
        )
    }

    // ---------------- MRZ (reverso del DNI electrónico / DNI azul) ----------------

    private val MRZ_LINE2 = Regex("(\\d{6})(\\d)([MF<])(\\d{6})(\\d)([A-Z]{3})")

    internal fun parseMrz(rawText: String, today: Calendar = Calendar.getInstance()): DniOcrResult? {
        val lines = rawText.uppercase(Locale.ROOT)
            .replace('«', '<')
            .split('\n', '\r')
            .map { it.replace(" ", "").trim() }
            .filter { it.length >= 15 }

        var dni: String? = null
        var sex: String? = null
        var birthDate: String? = null
        var age: Int? = null
        var givenNames: String? = null
        var surnames: String? = null

        for (line in lines) {
            if (dni == null && (line.startsWith("I<PER") || line.startsWith("IPER") || line.startsWith("1<PER"))) {
                val afterCountry = line.substringAfter("PER")
                dni = Regex("\\d{8}").find(afterCountry)?.value
            }
            if (birthDate == null) {
                val candidate = fixDigits(line.take(18)) + line.drop(18)
                val m = MRZ_LINE2.find(candidate)
                if (m != null) {
                    val (yymmdd, _, sx) = m.destructured
                    val parsed = parseYyMmDd(yymmdd, today)
                    if (parsed != null) {
                        birthDate = parsed
                        age = ageFrom(parsed, today)
                    }
                    if (sx == "M" || sx == "F") sex = sx
                }
            }
            if (surnames == null && line.contains("<<") && !line.contains("PER<") &&
                line.count { it.isDigit() } == 0 && !line.startsWith("I<")
            ) {
                val core = line.trimEnd('<')
                val parts = core.split("<<").filter { it.isNotBlank() }
                if (parts.size >= 2) {
                    surnames = cleanName(parts[0].replace('<', ' '))
                    givenNames = cleanName(parts.drop(1).joinToString(" ").replace('<', ' '))
                }
            }
        }

        if (dni == null && birthDate == null && surnames == null) return null
        return DniOcrResult(dni, givenNames, surnames, sex, birthDate, age, fromMrz = true)
    }

    private fun fixDigits(s: String): String = s
        .replace('O', '0').replace('Q', '0').replace('D', '0')
        .replace('I', '1').replace('L', '1')
        .replace('S', '5').replace('B', '8')
        .let { fixed ->
            // Recupera la letra de sexo que pudo convertirse por error (posición 7 de la línea 2).
            if (fixed.length > 7 && s.length > 7 && (s[7] == 'M' || s[7] == 'F' || s[7] == '<')) {
                fixed.substring(0, 7) + s[7] + fixed.substring(8)
            } else fixed
        }

    private fun parseYyMmDd(yymmdd: String, today: Calendar): String? {
        val yy = yymmdd.substring(0, 2).toIntOrNull() ?: return null
        val mm = yymmdd.substring(2, 4).toIntOrNull() ?: return null
        val dd = yymmdd.substring(4, 6).toIntOrNull() ?: return null
        if (mm !in 1..12 || dd !in 1..31) return null
        val currentYy = today.get(Calendar.YEAR) % 100
        val century = if (yy > currentYy) 1900 else 2000
        return String.format(Locale.US, "%04d-%02d-%02d", century + yy, mm, dd)
    }

    // ---------------- Anverso (etiquetas impresas) ----------------

    private val DATE_REGEX = Regex("(\\d{2})\\s*[/.\\- ]\\s*(\\d{2})\\s*[/.\\- ]\\s*(\\d{4})")

    internal fun parseFront(rawText: String, today: Calendar = Calendar.getInstance()): DniOcrResult {
        val lines = rawText.split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }
        val upperLines = lines.map { it.uppercase(Locale.ROOT) }

        val firstSurname = valueAfterLabel(lines, upperLines) { it.contains("PRIMER") && it.contains("APELLIDO") }
        val secondSurname = valueAfterLabel(lines, upperLines) { it.contains("SEGUNDO") && it.contains("APELLIDO") }
        val names = valueAfterLabel(lines, upperLines) {
            it.contains("PRENOMBRE") || it.contains("PRE NOMBRE") || it == "NOMBRES" || it.startsWith("NOMBRES")
        }
        val surnames = listOfNotNull(firstSurname, secondSurname).joinToString(" ").ifBlank { null }

        // Sexo: "SEXO M" en la misma línea o "M" en la línea siguiente
        var sex: String? = null
        upperLines.forEachIndexed { i, line ->
            if (sex == null && line.contains("SEXO")) {
                val sameLine = Regex("SEXO\\s*[:.]?\\s*([MF])\\b").find(line)?.groupValues?.get(1)
                sex = sameLine ?: upperLines.drop(i + 1).take(3).firstOrNull { it == "M" || it == "F" }
            }
        }

        // Fecha de nacimiento: la que sigue a la etiqueta, si no la más antigua (las otras son de emisión/caducidad)
        var birth: String? = null
        val birthLabelIdx = upperLines.indexOfFirst { it.contains("NACIMIENTO") }
        if (birthLabelIdx >= 0) {
            for (line in upperLines.drop(birthLabelIdx).take(4)) {
                val d = DATE_REGEX.find(line)?.let { toIsoDate(it) }
                if (d != null) { birth = d; break }
            }
        }
        if (birth == null) {
            birth = DATE_REGEX.findAll(rawText).mapNotNull { toIsoDate(it) }.minOrNull()
        }
        // Una fecha que daría menos de 1 año no es de nacimiento
        val age = birth?.let { ageFrom(it, today) }?.takeIf { it in 1..120 }
        if (age == null) birth = null

        val dni = findDni(rawText)

        return DniOcrResult(
            dni = dni,
            givenNames = names?.let { cleanName(it) },
            surnames = surnames?.let { cleanName(it) },
            sex = sex,
            birthDate = birth,
            age = age
        )
    }

    private fun findDni(rawText: String): String? {
        val upper = rawText.uppercase(Locale.ROOT)
        // "DNI 12345678" / "DNI N° 12345678-9" / "12345678 - 9"
        Regex("DNI[^0-9]{0,8}(\\d{8})").find(upper)?.let { return it.groupValues[1] }
        Regex("(?<!\\d)(\\d{8})\\s*-\\s*\\d(?!\\d)").find(upper)?.let { return it.groupValues[1] }
        return Regex("(?<!\\d)(\\d{8})(?!\\d)").find(upper)?.groupValues?.get(1)
    }

    private fun valueAfterLabel(
        lines: List<String>,
        upperLines: List<String>,
        isLabel: (String) -> Boolean
    ): String? {
        val idx = upperLines.indexOfFirst(isLabel)
        if (idx < 0) return null
        // Valor en la misma línea después de la etiqueta (p. ej. "Primer Apellido LOPEZ")
        val sameLine = lines[idx].split(Regex("\\s+"))
            .filter { w -> w.length > 1 && w.all { it.isLetter() } && w == w.uppercase(Locale.ROOT) }
            .filterNot { w -> LABEL_WORDS.any { w.uppercase(Locale.ROOT).contains(it) } || w.uppercase(Locale.ROOT) in setOf("PRIMER", "SEGUNDO", "PRE") }
        if (sameLine.isNotEmpty()) return sameLine.joinToString(" ")

        for (j in (idx + 1) until minOf(lines.size, idx + 3)) {
            val candidate = lines[j]
            val upper = upperLines[j]
            if (LABEL_WORDS.any { upper.contains(it) }) continue
            val letters = candidate.filter { it.isLetter() || it == ' ' }.trim()
            if (letters.length >= 2 && letters.length >= candidate.length * 0.7) return letters
        }
        return null
    }

    private fun toIsoDate(m: MatchResult): String? {
        val dd = m.groupValues[1].toIntOrNull() ?: return null
        val mm = m.groupValues[2].toIntOrNull() ?: return null
        val yyyy = m.groupValues[3].toIntOrNull() ?: return null
        if (dd !in 1..31 || mm !in 1..12 || yyyy !in 1900..2100) return null
        return String.format(Locale.US, "%04d-%02d-%02d", yyyy, mm, dd)
    }

    fun ageFrom(isoDate: String, today: Calendar = Calendar.getInstance()): Int? {
        val parts = isoDate.split("-").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3) return null
        val (y, m, d) = parts
        var age = today.get(Calendar.YEAR) - y
        val curM = today.get(Calendar.MONTH) + 1
        val curD = today.get(Calendar.DAY_OF_MONTH)
        if (curM < m || (curM == m && curD < d)) age--
        return age.takeIf { it in 0..120 }
    }

    private fun cleanName(s: String): String? =
        s.uppercase(Locale.ROOT)
            .replace(Regex("[^A-ZÁÉÍÓÚÜÑ' ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { null }
}
