package com.gomezmart.app.util

import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import com.gomezmart.app.util.ProductMarketplacePolicy.PhotoSlot

/**
 * Características rápidas de una habitación (descripción por puntos).
 * Se guardan como etiquetas separadas por "|" en `HotelRoomEntity.amenities`.
 */
object HotelRoomAmenities {

    /** Etiquetas de la plantilla, en el orden en que se muestran. */
    val TEMPLATE: List<String> = listOf(
        tr(com.gomezmart.app.R.string.c_bano_privado),
        "Agua caliente",
        "TV",
        "Wi-Fi",
        "Cama 2 plazas",
        "Cama 1½ plazas",
        "Aire acond.",
        "Ventilador",
        "Balcón",
        "Cochera"
    )

    fun decode(raw: String?): List<String> =
        raw.orEmpty().split("|").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun encode(items: Collection<String>): String =
        items.map { it.trim() }.filter { it.isNotEmpty() && !it.contains("|") }.distinct().joinToString("|")
}

/**
 * Reglas para que una habitación (y su tipo) pueda mostrarse en el Mercado:
 * al menos [MIN_PHOTOS] fotos, descripción por puntos o escrita, y precio por noche.
 * Fuente única en la app; la Fase 3 aplicará la misma regla en el servidor.
 */
object HotelRoomMarketplaceReadiness {

    /**
     * Normaliza estados heredados o aliases (p. ej. "AVAILABLE" o vacío) al estado canónico "FREE"
     * usado en Room, el panel del hotel, Nexi, la página pública y Firestore.
     */
    fun normalizeRoomStatus(status: String?): String {
        val clean = status?.trim()?.uppercase().orEmpty()
        return when (clean) {
            "", "AVAILABLE", "LIBRE", "DISPONIBLE" -> "FREE"
            else -> clean
        }
    }

    /**
     * Regla única de "habitación libre" para toda la app (panel, Nexi, página del negocio) y el servidor:
     * libre = estado FREE. De aquí sale "Disponible"/"Lleno". Las fotos y características NO cuentan aquí:
     * solo deciden qué se muestra en el Mercado y qué habitaciones se listan con detalle al cliente.
     */
    fun isRoomFree(status: String?): Boolean = status.equals("FREE", ignoreCase = true)

    /** Lo que ve el cliente según las habitaciones: listar, consultar por chat, o lleno. */
    enum class PublicAvailability { SHOW_ROOMS, ASK_BY_CHAT, FULL }

    fun publicAvailability(freeRooms: Int, freeReadyRooms: Int): PublicAvailability = when {
        freeReadyRooms > 0 -> PublicAvailability.SHOW_ROOMS
        freeRooms > 0 -> PublicAvailability.ASK_BY_CHAT
        else -> PublicAvailability.FULL
    }

    const val MIN_PHOTOS = 2
    const val MAX_PHOTOS = 3

    /** Fotos de la habitación (principal + extras), alineadas ruta↔URL. */
    fun photoSlots(room: HotelRoomEntity): List<PhotoSlot> =
        ProductMarketplacePolicy.readSlots(room.photoPath, room.photoUrl, room.extraPhotoPaths, room.extraPhotoUrls)
            .take(MAX_PHOTOS)

    fun photoCount(room: HotelRoomEntity): Int = photoSlots(room).size

    fun hasDescription(room: HotelRoomEntity): Boolean =
        HotelRoomAmenities.decode(room.amenities).isNotEmpty() ||
            !room.description.isNullOrBlank() ||
            !room.specificDescription.isNullOrBlank()

    /** Lo que le falta a la habitación para el Mercado, en frases cortas. Vacío = lista. */
    fun missing(room: HotelRoomEntity): List<String> {
        val out = mutableListOf<String>()
        val photosLeft = MIN_PHOTOS - photoCount(room)
        if (photosLeft == 1) out.add(tr(com.gomezmart.app.R.string.c_1_foto_mas))
        if (photosLeft > 1) out.add("$photosLeft fotos")
        if (!hasDescription(room)) out.add("características")
        if (room.baseRate <= 0.0) out.add("precio")
        return out
    }

    fun isReady(room: HotelRoomEntity): Boolean = !room.isDeleted && missing(room).isEmpty()

    /** Texto para mostrar al dueño, p. ej. "Para el Mercado falta: 1 foto más · características". */
    fun summary(room: HotelRoomEntity): String {
        val miss = missing(room)
        return if (miss.isEmpty()) tr(com.gomezmart.app.R.string.c_lista_para_el_mercado) else tr(com.gomezmart.app.R.string.c_para_el_mercado_falta, miss.joinToString(" · "))
    }

    data class TypeSummary(val type: HotelRoomTypeEntity, val roomCount: Int, val readyCount: Int) {
        /** Un tipo sale en el Mercado si al menos una de sus habitaciones está lista. */
        val isPublishable: Boolean get() = readyCount > 0
    }

    fun summarizeTypes(types: List<HotelRoomTypeEntity>, rooms: List<HotelRoomEntity>): List<TypeSummary> {
        val active = rooms.filterNot { it.isDeleted }
        return types.filterNot { it.isDeleted }.map { type ->
            val ofType = active.filter { it.roomTypeId == type.id }
            TypeSummary(type, ofType.size, ofType.count { isReady(it) })
        }
    }

    /** Precio que corresponde a una habitación según su tipo (si no tiene precio propio). */
    fun effectiveRate(room: HotelRoomEntity, type: HotelRoomTypeEntity?): Double =
        if (room.hasCustomRate || type == null || type.baseRate <= 0.0) room.baseRate else type.baseRate

    /**
     * Arma los tipos a partir de habitaciones antiguas (sin `roomTypeId`): uno por nombre de tipo,
     * con el precio más repetido. Las habitaciones con otro precio quedan con precio propio.
     * Devuelve los tipos nuevos y las habitaciones actualizadas (solo las que cambian).
     */
    fun deriveTypesFromLegacyRooms(
        existingTypes: List<HotelRoomTypeEntity>,
        rooms: List<HotelRoomEntity>,
        newId: () -> String,
        now: Long = System.currentTimeMillis()
    ): Pair<List<HotelRoomTypeEntity>, List<HotelRoomEntity>> {
        val activeTypes = existingTypes.filterNot { it.isDeleted }
        val createdTypes = mutableListOf<HotelRoomTypeEntity>()
        val updatedRooms = mutableListOf<HotelRoomEntity>()
        val legacy = rooms.filter { !it.isDeleted && it.roomTypeId.isNullOrBlank() }
        legacy.groupBy { normalizeTypeName(it.type) }.forEach { (name, group) ->
            val type = (activeTypes + createdTypes).firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: run {
                    val commonRate = group.map { it.baseRate }.filter { it > 0.0 }
                        .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0.0
                    HotelRoomTypeEntity(id = newId(), name = name, baseRate = commonRate, updatedAt = now)
                        .also { createdTypes.add(it) }
                }
            group.forEach { room ->
                val custom = type.baseRate > 0.0 && room.baseRate > 0.0 && room.baseRate != type.baseRate
                updatedRooms.add(room.copy(roomTypeId = type.id, type = type.name, hasCustomRate = custom, isSynced = false))
            }
        }
        return createdTypes to updatedRooms
    }

    /** "SIMPLE", "simple" o "" → "Simple"; "DOUBLE" → "Doble". */
    fun normalizeTypeName(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return "Simple"
        return when (clean.uppercase()) {
            "SIMPLE" -> "Simple"
            "DOUBLE", "DOBLE" -> "Doble"
            "MATRIMONIAL" -> "Matrimonial"
            "SUITE" -> "Suite"
            else -> clean.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
    }
}
