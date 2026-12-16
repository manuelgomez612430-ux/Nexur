package com.gomezmart.app.util

import java.text.Normalizer
import java.util.Locale

/**
 * Busca un producto, cliente o deudor por el nombre que dijo el usuario (o la IA), sin tomar
 * "el primero que contenga el texto". Si dos candidatos empatan, se considera ambiguo y Nexi
 * debe preguntar cuál es, en vez de actuar sobre el equivocado.
 */
object NexiNameMatcher {

    data class Outcome<T>(val best: T?, val ranked: List<T>, val ambiguous: Boolean) {
        /** Un solo candidato claro: se puede actuar. */
        val unique: T? get() = if (!ambiguous) best else null
    }

    fun normalize(text: String): String {
        val noAccents = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return noAccents.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9ñ ]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /** 100 igual · 80 empieza igual · 60 todas las palabras · 40 contiene · 0 nada. */
    fun score(query: String, name: String): Int {
        val q = normalize(query)
        val n = normalize(name)
        if (q.isEmpty() || n.isEmpty()) return 0
        if (n == q) return 100
        if (n.startsWith("$q ") || n.startsWith(q)) return 80
        val words = n.split(' ')
        val tokens = q.split(' ')
        if (tokens.all { t -> words.any { it.startsWith(t) } }) return 60
        if (n.contains(q)) return 40
        return 0
    }

    fun <T> match(query: String?, items: List<T>, name: (T) -> String): Outcome<T> {
        if (query.isNullOrBlank()) return Outcome(null, emptyList(), false)
        val scored = items.map { it to score(query, name(it)) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<T, Int>> { it.second }.thenBy { name(it.first).length })
        if (scored.isEmpty()) return Outcome(null, emptyList(), false)
        val top = scored.first()
        val tied = scored.count { it.second == top.second }
        // Ambiguo solo si hay empate en el mejor puntaje (una coincidencia exacta única gana).
        val ambiguous = tied > 1
        return Outcome(top.first, scored.map { it.first }, ambiguous)
    }

    /** Mensaje para pedir que el usuario elija o confirme el nombre. */
    fun <T> askMessage(query: String?, outcome: Outcome<T>, what: String, name: (T) -> String): String =
        if (outcome.ranked.isEmpty()) {
            tr(com.gomezmart.app.R.string.c_no_encontre_ningun_llamado_revisa_el, what, query.orEmpty().trim())
        } else {
            "Encontré varios ${what}s parecidos: " + outcome.ranked.take(5).joinToString(", ") { "**${name(it)}**" } +
                tr(com.gomezmart.app.R.string.c_cual_es)
        }
}
