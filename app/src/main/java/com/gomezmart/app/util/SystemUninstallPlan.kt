package com.gomezmart.app.util

/**
 * Qué hay que limpiar al desinstalar un sistema de este teléfono para que no quede rastro de él.
 *
 * Desinstalar SOLO quita el módulo del teléfono y su estado local de interfaz. Nunca borra datos del negocio
 * ni `activeModules` en la nube: ese resumen dice si el negocio tiene datos (de él dependen el selector de
 * negocios y el rol), no si el módulo está instalado. Borrar el negocio es otra acción ("Eliminar datos").
 */
object SystemUninstallPlan {

    data class Result(
        /** Sistema que queda activo, o null si no queda ninguno instalado. */
        val newActive: String?,
        /** Si no queda ningún sistema: la interfaz pasa al Mercado (modo comprador). */
        val goToMarket: Boolean,
        /** Orden reciente de sistemas sin el desinstalado. */
        val recentOrder: List<String>,
        /** Claves de `BusinessPrefs` a borrar (estado de interfaz del sistema, no datos del negocio). */
        val businessPrefKeysToRemove: List<String>,
        /** Claves booleanas de `AppPrefs` a dejar en false (bienvenidas y avisos de recién instalado). */
        val appPrefFlagsToReset: List<String>,
        /**
         * Nuevo valor de `active_business_type` en el perfil de la nube: null = no tocar; "" = borrar el campo;
         * otro = el sistema que queda activo. Solo cambia si el desinstalado era el que figuraba.
         */
        val cloudActiveBusinessType: String?
    )

    fun plan(
        uninstalled: String,
        savedActive: String?,
        remainingInstalled: Collection<String>,
        configured: Collection<String> = emptyList(),
        recentOrder: List<String> = emptyList(),
        cloudActive: String? = null
    ): Result {
        val type = ActiveSystemPolicy.normalize(uninstalled)
        val remaining = remainingInstalled.map { ActiveSystemPolicy.normalize(it) }.filter { it.isNotEmpty() && it != type }
        val saved = ActiveSystemPolicy.normalize(savedActive).takeIf { it != type }
        val newActive = ActiveSystemPolicy.resolve(saved, remaining, configured)
        val cloud = ActiveSystemPolicy.normalize(cloudActive)
        return Result(
            newActive = newActive,
            goToMarket = newActive == null,
            recentOrder = recentOrder.map { ActiveSystemPolicy.normalize(it) }.filter { it.isNotEmpty() && it != type }.distinct(),
            businessPrefKeysToRemove = listOf("is_exploring_$type"),
            appPrefFlagsToReset = listOf(
                "has_shown_guest_system_welcome_$type",
                "just_installed_module_$type",
                "just_installed_module"
            ),
            cloudActiveBusinessType = if (cloud == type) newActive.orEmpty() else null
        )
    }
}
