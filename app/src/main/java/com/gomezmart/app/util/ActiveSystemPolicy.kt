package com.gomezmart.app.util

import java.util.Locale

/**
 * Regla única para saber qué sistema de gestión (PRODUCTS, HOTEL, LOANS) puede abrirse.
 *
 * - El sistema activo SOLO puede ser uno instalado en este teléfono.
 * - Si el guardado ya no está instalado, se cambia a otro instalado (prefiriendo los que tienen negocio
 *   configurado). Si no hay ninguno instalado, no se abre ningún sistema: se va al Mercado o al selector.
 * - Nunca se cae a "PRODUCTS" por defecto.
 */
object ActiveSystemPolicy {

    val ALL_SYSTEMS = listOf("PRODUCTS", "HOTEL", "LOANS")

    fun normalize(raw: String?): String {
        val clean = raw?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return if (clean in ALL_SYSTEMS) clean else ""
    }

    /**
     * Sistema que debe quedar activo, o null si no hay ninguno instalado.
     * @param saved el guardado en `BusinessPrefs.business_type`.
     * @param installed sistemas instalados en este teléfono.
     * @param configured sistemas con negocio configurado (nombre guardado); se prefieren al elegir otro.
     */
    fun resolve(saved: String?, installed: Collection<String>, configured: Collection<String> = emptyList()): String? {
        val installedSet = installed.map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
        if (installedSet.isEmpty()) return null
        val current = normalize(saved)
        if (current in installedSet) return current
        val configuredSet = configured.map { normalize(it) }.toSet()
        return ALL_SYSTEMS.firstOrNull { it in installedSet && it in configuredSet }
            ?: ALL_SYSTEMS.firstOrNull { it in installedSet }
    }

    /** ¿Se puede abrir la interfaz de gestión? Solo si hay algún sistema instalado. */
    fun canOpenBusiness(installed: Collection<String>): Boolean = resolve(null, installed) != null
}
