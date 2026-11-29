package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.utils.DynamicFeatureModule
import com.gomezmart.app.utils.DynamicModuleManager

/**
 * Motor determinístico para adaptar el tutorial interactivo de Nexi y la interfaz
 * de BuyerHomeActivity según los sistemas de gestión descargados en el dispositivo.
 *
 * Regla única y coherente (aplica por igual a Modo Invitado y Usuarios Registrados):
 * - Si el dispositivo tiene >= 1 sistema descargado -> [TourTrack.WITH_SYSTEMS] + botón Interfaz visible.
 * - Si el dispositivo tiene 0 sistemas descargados -> [TourTrack.BUYER_ONLY] + botón Interfaz oculto.
 */
object NexiTourModeResolver {

    enum class TourTrack {
        BUYER_ONLY,
        WITH_SYSTEMS
    }

    enum class SystemKind(val displayName: String, val emoji: String) {
        PRODUCTS("Tienda", "🛍️"),
        HOTEL("Hotel", "🏨"),
        LOANS("Préstamos", "💳")
    }

    data class TourResolution(
        val track: TourTrack,
        val isGuest: Boolean,
        val installedSystems: List<SystemKind>,
        val userFirstName: String
    ) {
        val hasInstalledSystems: Boolean
            get() = installedSystems.isNotEmpty()

        val showCreateAccountCta: Boolean
            get() = isGuest

        val installedSystemsSummary: String
            get() = formatSystemsList(installedSystems)
    }

    fun resolve(
        isGuest: Boolean,
        installedSystems: List<SystemKind>,
        fullName: String? = null
    ): TourResolution {
        val distinctSystems = installedSystems.distinct()
        val track = if (distinctSystems.isNotEmpty()) {
            TourTrack.WITH_SYSTEMS
        } else {
            TourTrack.BUYER_ONLY
        }
        val firstName = if (isGuest) "" else extractFirstName(fullName)
        return TourResolution(
            track = track,
            isGuest = isGuest,
            installedSystems = distinctSystems,
            userFirstName = firstName
        )
    }

    fun resolveFromDevice(
        context: Context,
        isGuest: Boolean,
        fullName: String? = null
    ): TourResolution {
        val installed = detectInstalledSystems(context)
        return resolve(
            isGuest = isGuest,
            installedSystems = installed,
            fullName = fullName
        )
    }

    fun detectInstalledSystems(context: Context): List<SystemKind> {
        val manager = DynamicModuleManager(context)
        val result = mutableListOf<SystemKind>()
        if (manager.isModuleInstalled(DynamicFeatureModule.PRODUCTS)) {
            result.add(SystemKind.PRODUCTS)
        }
        if (manager.isModuleInstalled(DynamicFeatureModule.HOTEL)) {
            result.add(SystemKind.HOTEL)
        }
        if (manager.isModuleInstalled(DynamicFeatureModule.LOANS)) {
            result.add(SystemKind.LOANS)
        }
        return result
    }

    fun shouldShowInterfaceButton(installedSystems: List<SystemKind>): Boolean {
        return installedSystems.isNotEmpty()
    }

    fun extractFirstName(rawFullName: String?): String {
        val clean = UserDeduplicationHelper.cleanDisplayName(rawFullName)
        if (!CanonicalUserIdentityResolver.isUsablePersonName(clean)) return ""
        if (clean.equals("Modo Invitado", ignoreCase = true)) return ""
        val first = clean.split(Regex("\\s+")).firstOrNull()?.trim().orEmpty()
        return if (first.length >= 2) first else ""
    }

    fun formatSystemsList(systems: List<SystemKind>): String {
        val names = systems.distinct().map { it.displayName }
        return when (names.size) {
            0 -> ""
            1 -> names[0]
            2 -> "${names[0]} y ${names[1]}"
            else -> "${names.dropLast(1).joinToString(", ")} y ${names.last()}"
        }
    }
}
