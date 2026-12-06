package com.gomezmart.app.util

import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.StoreModel
import java.util.Locale

/**
 * Lógica pura para el flujo minimalista de hospedajes en el Mercado:
 * - En la grilla del Mercado se muestra exactamente 1 tarjeta por cada hospedaje publicado
 *   (tenga o no fotos de habitaciones; las fotos son una recomendación, no un requisito).
 * - Sus tipos de habitación se conservan agrupados por `storeId` para mostrarlos lado a lado
 *   en la vista previa rápida (BottomSheet) y para que el buscador siga encontrando hospedajes por tipo.
 */
object HotelMarketplaceHelper {

    const val HOTEL_STORE_CARD_PREFIX = "hotel_store:"
    const val MAX_PREVIEW_ROOM_TYPES = 2

    data class CollapsedMarketplaceResult(
        val feedItems: List<MarketplaceProduct>,
        val hotelRoomTypesByStore: Map<String, List<MarketplaceProduct>>
    )

    data class PreviewSelection(
        val displayedTypes: List<MarketplaceProduct>,
        val remainingCount: Int
    ) {
        val totalCount: Int get() = displayedTypes.size + remainingCount
    }

    fun isHotelStoreCard(product: MarketplaceProduct): Boolean {
        return product.storeType.equals("HOTEL", ignoreCase = true) &&
            product.id.startsWith(HOTEL_STORE_CARD_PREFIX)
    }

    /**
     * Reemplaza todos los tipos de habitación / ítems de cada hospedaje por una única tarjeta del negocio
     * y asegura que TODO hospedaje publicado en [stores] aparezca con su tarjeta minimalista en el Mercado
     * aunque aún no tenga fotos o tipos indexados en `marketplace_products`.
     */
    fun collapseHotelsIntoStoreCards(
        products: List<MarketplaceProduct>,
        stores: List<StoreModel>
    ): CollapsedMarketplaceResult {
        val hotelItemsByStore = products
            .filter { it.storeType.equals("HOTEL", ignoreCase = true) && it.storeId.isNotBlank() }
            .groupBy { it.storeId }

        val publishedHotelStores = stores
            .filter { it.businessType.equals("HOTEL", ignoreCase = true) && it.id.isNotBlank() }
            .distinctBy { it.id }

        if (hotelItemsByStore.isEmpty() && publishedHotelStores.isEmpty()) {
            return CollapsedMarketplaceResult(products, emptyMap())
        }

        val hotelStoresById = publishedHotelStores.associateBy { it.id }

        val roomTypesByStore = LinkedHashMap<String, List<MarketplaceProduct>>()
        hotelItemsByStore.forEach { (storeId, items) ->
            val cleanTypes = items
                .filter { !it.id.startsWith(HOTEL_STORE_CARD_PREFIX) }
                .distinctBy { typeDedupKey(it) }
            if (cleanTypes.isNotEmpty()) {
                roomTypesByStore[storeId] = cleanTypes
            }
        }

        val out = mutableListOf<MarketplaceProduct>()
        val emittedStores = mutableSetOf<String>()

        products.forEach { item ->
            if (!item.storeType.equals("HOTEL", ignoreCase = true)) {
                out.add(item)
                return@forEach
            }
            if (item.storeId.isBlank() || !emittedStores.add(item.storeId)) {
                return@forEach
            }
            val store = hotelStoresById[item.storeId]
            val types = roomTypesByStore[item.storeId].orEmpty()
            if (store != null) {
                out.add(buildHotelStoreCard(store, types))
            } else if (item.id.startsWith(HOTEL_STORE_CARD_PREFIX)) {
                out.add(item)
            } else {
                out.add(buildFallbackHotelCardFromItem(item, types))
            }
        }

        // Hospedajes publicados que aún no tienen tipos indexados en `marketplace_products`
        // (por ejemplo, sin fotos de habitaciones todavía): igualmente muestran su tarjeta minimalista.
        publishedHotelStores.forEach { store ->
            if (emittedStores.add(store.id)) {
                val types = roomTypesByStore[store.id].orEmpty()
                out.add(buildHotelStoreCard(store, types))
            }
        }

        return CollapsedMarketplaceResult(
            feedItems = out,
            hotelRoomTypesByStore = roomTypesByStore
        )
    }

    fun buildHotelStoreCard(
        store: StoreModel,
        types: List<MarketplaceProduct>
    ): MarketplaceProduct {
        val available = if (types.isEmpty()) true else types.any { it.hotelAvailable || it.isAvailable }
        val cover = store.coverUrl?.takeIf { it.isNotBlank() }
            ?: types.firstNotNullOfOrNull { it.resolvedPhotoUrls().firstOrNull() }
        val minPositivePrice = types.map { it.price }.filter { it > 0.0 }.minOrNull() ?: 0.0

        return MarketplaceProduct(
            id = "$HOTEL_STORE_CARD_PREFIX${store.id}",
            name = store.name.ifBlank { "Hospedaje" },
            category = store.category.ifBlank { "Hospedaje y Turismo" },
            price = minPositivePrice,
            description = if (available) "Disponible" else "Sin disponibilidad",
            photoUrl = cover,
            photoUrls = listOfNotNull(cover),
            storeId = store.id,
            storeName = store.name.ifBlank { "Hospedaje" },
            storeAddress = store.address,
            storeLogoUrl = store.logoUrl,
            storeType = "HOTEL",
            averageRating = store.averageRating,
            reviewCount = store.reviewCount,
            isStoreVerified = store.isVerified,
            storePlanTier = store.ownerPlanTier,
            storePlanExpiresAt = store.ownerPlanExpiresAt,
            priceFrom = true,
            isAvailable = available,
            hotelAvailable = available,
            currencyCode = store.currencyCode
        )
    }

    private fun buildFallbackHotelCardFromItem(
        item: MarketplaceProduct,
        types: List<MarketplaceProduct>
    ): MarketplaceProduct {
        val available = if (types.isEmpty()) item.hotelAvailable else types.any { it.hotelAvailable || it.isAvailable }
        val cover = item.resolvedPhotoUrls().firstOrNull()
        val minPositivePrice = types.map { it.price }.filter { it > 0.0 }.minOrNull() ?: item.price
        return MarketplaceProduct(
            id = "$HOTEL_STORE_CARD_PREFIX${item.storeId}",
            name = item.storeName.ifBlank { item.name.ifBlank { "Hospedaje" } },
            category = "Hospedaje y Turismo",
            price = minPositivePrice,
            description = if (available) "Disponible" else "Sin disponibilidad",
            photoUrl = cover,
            photoUrls = listOfNotNull(cover),
            storeId = item.storeId,
            storeName = item.storeName.ifBlank { "Hospedaje" },
            storeAddress = item.storeAddress,
            storeLogoUrl = item.storeLogoUrl,
            storeType = "HOTEL",
            averageRating = item.averageRating,
            reviewCount = item.reviewCount,
            isStoreVerified = item.isStoreVerified,
            storePlanTier = item.storePlanTier,
            storePlanExpiresAt = item.storePlanExpiresAt,
            priceFrom = true,
            isAvailable = available,
            hotelAvailable = available,
            currencyCode = item.currencyCode
        )
    }

    /**
     * Construye los tipos de habitación de un hospedaje directamente desde sus `hotel_rooms`
     * y/o su mapa `hotel_room_types` en `settings/HOTEL`, sin exigir fotos.
     */
    fun aggregateRoomTypesFromRooms(
        storeId: String,
        rooms: List<HotelRoomEntity>,
        configuredTypes: List<HotelRoomTypeEntity> = emptyList()
    ): List<MarketplaceProduct> {
        val activeRooms = rooms.filter { !it.isDeleted }
        val activeConfigured = configuredTypes.filter { !it.isDeleted && it.name.isNotBlank() }
        val configuredById = activeConfigured.associateBy { it.id }
        val hotelHasAnyFreeRoom = if (activeRooms.isEmpty()) {
            true
        } else {
            activeRooms.any { it.status.equals("FREE", ignoreCase = true) }
        }

        val groupedRooms = LinkedHashMap<String, MutableList<HotelRoomEntity>>()
        val displayNameByKey = LinkedHashMap<String, String>()
        val typeIdByKey = LinkedHashMap<String, String>()
        val baseRateByKey = LinkedHashMap<String, Double>()

        activeRooms.forEach { room ->
            val linkedType = room.roomTypeId?.let { configuredById[it] }
            val resolvedName = HotelRoomMarketplaceReadiness.normalizeTypeName(
                linkedType?.name?.takeIf { it.isNotBlank() } ?: room.type
            )
            val key = resolvedName.lowercase(Locale.ROOT)
            groupedRooms.getOrPut(key) { mutableListOf() }.add(room)
            displayNameByKey.putIfAbsent(key, resolvedName)
            typeIdByKey.putIfAbsent(key, linkedType?.id ?: room.roomTypeId?.takeIf { it.isNotBlank() } ?: key)
            if (linkedType != null && linkedType.baseRate > 0.0) {
                baseRateByKey.putIfAbsent(key, linkedType.baseRate)
            }
        }

        // Incluir tipos configurados que aún no tienen habitaciones creadas
        activeConfigured.forEach { cfg ->
            val resolvedName = HotelRoomMarketplaceReadiness.normalizeTypeName(cfg.name)
            val key = resolvedName.lowercase(Locale.ROOT)
            if (key !in groupedRooms) {
                groupedRooms[key] = mutableListOf()
                displayNameByKey[key] = resolvedName
                typeIdByKey[key] = cfg.id
                if (cfg.baseRate > 0.0) baseRateByKey[key] = cfg.baseRate
            }
        }

        return groupedRooms.entries.mapNotNull { (key, typeRooms) ->
            val name = displayNameByKey[key]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val typeId = typeIdByKey[key].orEmpty().ifBlank { key }

            val positivePrices = typeRooms.map { it.baseRate }.filter { it > 0.0 }.distinct()
            val minPrice = positivePrices.minOrNull() ?: baseRateByKey[key] ?: 0.0
            val priceFrom = positivePrices.size > 1
            val isAvailable = if (typeRooms.isEmpty()) {
                hotelHasAnyFreeRoom
            } else {
                typeRooms.any { it.status.equals("FREE", ignoreCase = true) }
            }

            val photos = typeRooms.flatMap { room ->
                HotelRoomMarketplaceReadiness.photoSlots(room)
                    .map { it.url.trim() }
                    .filter { isRenderableImageRef(it) }
            }.distinct()

            MarketplaceProduct(
                id = typeId,
                name = name,
                category = name,
                price = minPrice,
                photoUrl = photos.firstOrNull(),
                photoUrls = photos,
                storeId = storeId,
                storeType = "HOTEL",
                roomTypeId = typeId,
                priceFrom = priceFrom,
                isAvailable = isAvailable,
                hotelAvailable = hotelHasAnyFreeRoom
            )
        }
    }

    /**
     * Selecciona hasta [maxVisible] (por defecto 2) tipos de habitación para mostrar en la misma fila
     * dentro de la vista previa rápida, priorizando disponibles, con foto y menor precio.
     */
    fun selectPreviewRoomTypes(
        types: List<MarketplaceProduct>,
        maxVisible: Int = MAX_PREVIEW_ROOM_TYPES
    ): PreviewSelection {
        val deduped = types
            .filter { !it.id.startsWith(HOTEL_STORE_CARD_PREFIX) && it.name.isNotBlank() }
            .distinctBy { typeDedupKey(it) }
            .sortedWith(
                compareByDescending<MarketplaceProduct> { it.isAvailable }
                    .thenByDescending { it.resolvedPhotoUrls().isNotEmpty() }
                    .thenBy { if (it.price > 0.0) it.price else Double.MAX_VALUE }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )

        val limit = maxVisible.coerceAtLeast(0)
        val displayed = deduped.take(limit)
        val remaining = (deduped.size - displayed.size).coerceAtLeast(0)
        return PreviewSelection(displayedTypes = displayed, remainingCount = remaining)
    }

    /**
     * Evalúa si una tarjeta del feed coincide con la búsqueda del usuario.
     * Para tarjetas de hospedaje también busca dentro de los nombres/categorías de sus tipos de habitación
     * (p. ej. "matrimonial", "simple", "doble") aunque estos no aparezcan como tarjetas sueltas.
     */
    fun matchesSearchQuery(
        product: MarketplaceProduct,
        queryLower: String,
        hotelRoomTypesByStore: Map<String, List<MarketplaceProduct>>
    ): Boolean {
        val q = queryLower.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true

        val matchesDirect = product.name.lowercase(Locale.ROOT).contains(q) ||
            product.storeName.lowercase(Locale.ROOT).contains(q) ||
            product.category.lowercase(Locale.ROOT).contains(q) ||
            product.description.lowercase(Locale.ROOT).contains(q) ||
            product.storeAddress.lowercase(Locale.ROOT).contains(q)

        if (matchesDirect) return true

        if (isHotelStoreCard(product)) {
            val roomTypes = hotelRoomTypesByStore[product.storeId].orEmpty()
            return roomTypes.any { rt ->
                rt.name.lowercase(Locale.ROOT).contains(q) ||
                    rt.category.lowercase(Locale.ROOT).contains(q) ||
                    rt.description.lowercase(Locale.ROOT).contains(q)
            }
        }
        return false
    }

    /**
     * Texto sutil y minimalista debajo de los tipos de habitación en la vista previa rápida
     * (sin agregar botones extra).
     */
    fun buildPreviewHintText(totalTypesCount: Int, remainingCount: Int): String {
        return when {
            remainingCount > 0 -> {
                val moreLabel = if (remainingCount == 1) "+1 tipo más" else "+$remainingCount tipos más"
                "$moreLabel · Presiona \"Ver página\" para ver más habitaciones o \"Consultar\" para más detalles."
            }
            totalTypesCount > 0 -> {
                "Presiona \"Ver página\" para ver el hospedaje completo o \"Consultar\" para más precios y disponibilidad."
            }
            else -> {
                "Presiona \"Ver página\" para conocer el hospedaje o \"Consultar\" para preguntar por habitaciones y precios."
            }
        }
    }

    fun isRenderableImageRef(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return ProductMarketplacePolicy.isHttpUrl(trimmed) ||
            trimmed.startsWith("data:image/", ignoreCase = true) ||
            trimmed.startsWith("/") ||
            trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.length > 200
    }

    private fun typeDedupKey(item: MarketplaceProduct): String {
        val cleanName = item.name.trim().lowercase(Locale.ROOT)
        return if (cleanName.isNotEmpty()) cleanName else item.roomTypeId.ifBlank { item.id }
    }
}
