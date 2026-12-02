package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductMarketplacePolicyTest {

    @Test
    fun `producto rapido interno no es visible en mercado aunque tenga todos los datos`() {
        val result = ProductMarketplacePolicy.evaluateForMarketplace(
            nombre = "Zentro Yanbal",
            categoria = "Perfumería",
            precioVenta = 120.0,
            hasValidPhoto = true,
            publishToMarketplace = false
        )

        assertTrue(result.meetsMarketplaceRequirements)
        assertFalse(result.isPublishedInMarketplace)
        assertEquals(ProductMarketplacePolicy.InventoryPublishState.INTERNAL_ONLY, result.publishState)
    }

    @Test
    fun `producto para mercado con 1 foto nombre precio y categoria es elegible`() {
        val result = ProductMarketplacePolicy.evaluateForMarketplace(
            nombre = "Café Orgánico 250g",
            categoria = "Abarrotes",
            precioVenta = 24.50,
            hasValidPhoto = true,
            publishToMarketplace = true
        )

        assertTrue(result.meetsMarketplaceRequirements)
        assertTrue(result.isPublishedInMarketplace)
        assertEquals(ProductMarketplacePolicy.InventoryPublishState.PUBLISHED_MARKETPLACE, result.publishState)
        assertTrue(result.missingReasons.isEmpty())
    }

    @Test
    fun `producto para mercado sin foto queda incompleto y no sale en mercado`() {
        val result = ProductMarketplacePolicy.evaluateForMarketplace(
            nombre = "Camisa Polo",
            categoria = "Ropa",
            precioVenta = 49.90,
            hasValidPhoto = false,
            publishToMarketplace = true
        )

        assertFalse(result.meetsMarketplaceRequirements)
        assertFalse(result.isPublishedInMarketplace)
        assertEquals(ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE, result.publishState)
        assertEquals(1, result.missingReasons.size)
        assertTrue(result.missingReasons.first().contains("foto", ignoreCase = true))
    }

    @Test
    fun `filtro firestore oculta productos internos y legacy sin foto pero conserva legacy validos`() {
        // 1. Interno explícito -> oculto
        assertFalse(
            ProductMarketplacePolicy.isFirestoreProductEligibleForMarketplace(
                name = "Arroz Costeño",
                category = "Abarrotes",
                price = 4.5,
                photoUrls = listOf("https://example.com/a.webp"),
                publishToMarketplaceField = false,
                isDeleted = false
            )
        )

        // 2. Legacy sin campo publishToMarketplace pero SIN foto -> oculto
        assertFalse(
            ProductMarketplacePolicy.isFirestoreProductEligibleForMarketplace(
                name = "Arroz Costeño",
                category = "Abarrotes",
                price = 4.5,
                photoUrls = emptyList(),
                publishToMarketplaceField = null,
                isDeleted = false
            )
        )

        // 3. Legacy sin campo publishToMarketplace CON foto válida, nombre y precio -> visible
        assertTrue(
            ProductMarketplacePolicy.isFirestoreProductEligibleForMarketplace(
                name = "Zentro Yanbal",
                category = "Perfumería",
                price = 120.0,
                photoUrls = listOf("https://example.com/zentro.webp"),
                publishToMarketplaceField = null,
                isDeleted = false
            )
        )
    }

    @Test
    fun `multi imagen deduplica limita a 3 y preserva portada primero`() {
        val encoded = ProductMarketplacePolicy.encodeImageList(
            listOf(
                "https://cdn/2.webp",
                "https://cdn/3.webp",
                "https://cdn/4.webp"
            )
        )
        val merged = ProductMarketplacePolicy.collectAllPhotoUrls(
            primaryUrl = "https://cdn/1.webp",
            extraUrlsRaw = encoded,
            firestorePhotoUrls = listOf("https://cdn/1.webp", "https://cdn/5.webp")
        )

        assertEquals(3, merged.size)
        assertEquals("https://cdn/1.webp", merged[0])
        assertEquals("https://cdn/2.webp", merged[1])
        assertEquals("https://cdn/3.webp", merged[2])
    }

    private fun firestoreEligible(
        name: String? = "Café Orgánico",
        category: String? = "Abarrotes",
        price: Double = 10.0,
        photos: List<String> = listOf("https://cdn/a.webp"),
        publish: Boolean? = true
    ) = ProductMarketplacePolicy.isFirestoreProductEligibleForMarketplace(
        name = name,
        category = category,
        price = price,
        photoUrls = photos,
        publishToMarketplaceField = publish,
        isDeleted = false
    )

    @Test
    fun `precio cero no es elegible`() {
        assertFalse(firestoreEligible(price = 0.0))
        assertFalse(firestoreEligible(price = 0.0, publish = null))
        val r = ProductMarketplacePolicy.evaluateForMarketplace("Arroz", "Abarrotes", 0.0, true, true)
        assertFalse(r.hasValidPrice)
        assertEquals(ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE, r.publishState)
    }

    @Test
    fun `nombre corto no es elegible aunque tenga espacios`() {
        assertFalse(firestoreEligible(name = "Té"))
        assertFalse(firestoreEligible(name = "  ab  "))
        assertTrue(firestoreEligible(name = " Pan "))
    }

    @Test
    fun `categoria vacia con publish true no es elegible`() {
        assertFalse(firestoreEligible(category = ""))
        assertFalse(firestoreEligible(category = "   "))
        assertFalse(firestoreEligible(category = null))
    }

    @Test
    fun `legacy sin categoria usa General y es elegible`() {
        assertTrue(firestoreEligible(category = null, publish = null))
        assertTrue(firestoreEligible(category = "", publish = null))
    }

    @Test
    fun `tres fotos se conservan en orden y la cuarta se descarta`() {
        val extras = ProductMarketplacePolicy.encodeImageList(listOf("https://cdn/2.webp", "https://cdn/3.webp"))
        val all = ProductMarketplacePolicy.collectAllPhotoUrls("https://cdn/1.webp", extras, listOf("https://cdn/4.webp"))
        assertEquals(listOf("https://cdn/1.webp", "https://cdn/2.webp", "https://cdn/3.webp"), all)
        assertTrue(firestoreEligible(photos = all))
    }

    @Test
    fun `json malformado en extraPhotoUrls no crashea y conserva la portada`() {
        assertEquals(emptyList<String>(), ProductMarketplacePolicy.decodeImageList("[\"https://cdn/2.webp\", "))
        assertEquals(emptyList<String>(), ProductMarketplacePolicy.decodeSlotList("[{oops"))
        val all = ProductMarketplacePolicy.collectAllPhotoUrls("https://cdn/1.webp", "[\"https://cdn/2.webp\"")
        assertEquals(listOf("https://cdn/1.webp"), all)
    }

    @Test
    fun `slots alineados al cambiar portada la extra 1 no pasa a ser portada`() {
        val p = com.gomezmart.app.data.ProductEntity()
        ProductMarketplacePolicy.writeSlots(
            p,
            listOf(
                ProductMarketplacePolicy.PhotoSlot(path = "/local/new_cover.webp", url = ""),
                ProductMarketplacePolicy.PhotoSlot(path = "", url = "https://cdn/extra1.webp")
            )
        )
        assertEquals(null, p.photoUrl)
        val slots = ProductMarketplacePolicy.readSlots(p)
        assertEquals(2, slots.size)
        assertEquals("/local/new_cover.webp", slots[0].path)
        assertEquals("", slots[0].url)
        assertEquals("https://cdn/extra1.webp", slots[1].url)
    }

    @Test
    fun `merge remoto conserva ruta local si la url no cambio y descarta rutas ajenas`() {
        val local = listOf(
            ProductMarketplacePolicy.PhotoSlot(path = "/mine/a.webp", url = "https://cdn/a.webp"),
            ProductMarketplacePolicy.PhotoSlot(path = "/mine/b.webp", url = "https://cdn/b-old.webp")
        )
        val remote = listOf(
            ProductMarketplacePolicy.PhotoSlot(path = "/other/a.webp", url = "https://cdn/a.webp"),
            ProductMarketplacePolicy.PhotoSlot(path = "/other/b.webp", url = "https://cdn/b-new.webp"),
            ProductMarketplacePolicy.PhotoSlot(path = "/other/c.webp", url = "")
        )
        val existing = setOf("/mine/a.webp", "/mine/b.webp")
        val merged = ProductMarketplacePolicy.mergeRemoteSlotsWithLocal(remote, local) { it in existing }
        assertEquals(2, merged.size)
        assertEquals("/mine/a.webp", merged[0].path)
        assertEquals("", merged[1].path)
        assertEquals("https://cdn/b-new.webp", merged[1].url)
    }

    @Test
    fun `normalizacion de formato de tarjeta soporta 1_1 y 16_9`() {
        assertEquals(ProductMarketplacePolicy.CardFormat.SQUARE_1_1, ProductMarketplacePolicy.CardFormat.fromCode(null))
        assertEquals(ProductMarketplacePolicy.CardFormat.SQUARE_1_1, ProductMarketplacePolicy.CardFormat.fromCode("1:1"))
        assertEquals(ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9, ProductMarketplacePolicy.CardFormat.fromCode("16:9"))
        assertEquals(ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9, ProductMarketplacePolicy.CardFormat.fromCode("horizontal"))
        assertEquals(1600, ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9.outputWidth)
        assertEquals(900, ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9.outputHeight)
    }

    @Test
    fun `el formato vertical antiguo se muestra cuadrado`() {
        assertEquals(ProductMarketplacePolicy.CardFormat.SQUARE_1_1, ProductMarketplacePolicy.CardFormat.fromCode("3:4"))
        assertEquals(ProductMarketplacePolicy.CardFormat.SQUARE_1_1, ProductMarketplacePolicy.CardFormat.fromCode("PORTRAIT_3_4"))
        assertEquals(ProductMarketplacePolicy.CardFormat.SQUARE_1_1, ProductMarketplacePolicy.CardFormat.fromCode("9:16"))
    }

    @Test
    fun `decodifica listas de fotos guardadas en JSON sin TypeToken`() {
        assertEquals(
            listOf("https://a/1.webp", "https://a/2.webp"),
            ProductMarketplacePolicy.decodeImageList("[\"https://a/1.webp\",\"https://a/2.webp\"]")
        )
        assertEquals(listOf("", "https://a/2.webp"), ProductMarketplacePolicy.decodeSlotList("[\"\",\"https://a/2.webp\"]"))
        assertEquals(
            listOf("", "https://a/2.webp"),
            ProductMarketplacePolicy.decodeSlotList(ProductMarketplacePolicy.encodeSlotList(listOf("", "https://a/2.webp")))
        )
    }

    @Test
    fun `cuenta solo fotos locales existentes sin url remota`() {
        val Slot = ProductMarketplacePolicy::PhotoSlot
        val slots = listOf(
            Slot("/data/fotos/a.jpg", ""),                       // pendiente
            Slot("file:///data/fotos/b.jpg", ""),                // pendiente (prefijo file://)
            Slot("/data/fotos/c.jpg", "https://cdn/c.webp"),     // ya subida
            Slot("/data/fotos/borrada.jpg", ""),                 // archivo perdido: no se puede subir
            Slot("content://media/1", ""),                       // content:// no cuenta
            Slot("", "https://cdn/d.webp")                       // solo remota
        )
        val existing = setOf("/data/fotos/a.jpg", "/data/fotos/b.jpg", "/data/fotos/c.jpg")
        assertEquals(2, ProductMarketplacePolicy.countPendingLocalPhotos(slots) { it in existing })
    }

    @Test
    fun `descripcion obligatoria solo cuando el formulario la exige`() {
        val sinDesc = ProductMarketplacePolicy.evaluateForMarketplace(
            "Perfume Zentro", "Perfumes", 120.0, true, true, descripcion = "", requireDescription = true
        )
        org.junit.Assert.assertFalse(sinDesc.meetsMarketplaceRequirements)
        org.junit.Assert.assertEquals(5, sinDesc.totalRequiredCount)
        org.junit.Assert.assertEquals(4, sinDesc.completedCount)

        val conDesc = ProductMarketplacePolicy.evaluateForMarketplace(
            "Perfume Zentro", "Perfumes", 120.0, true, true,
            descripcion = "Perfume masculino de 100 ml, aroma amaderado.", requireDescription = true
        )
        org.junit.Assert.assertTrue(conDesc.meetsMarketplaceRequirements)

        // Productos ya publicados (sin exigir) no se ocultan por no tener descripción.
        val legado = ProductMarketplacePolicy.evaluateForMarketplace("Perfume Zentro", "Perfumes", 120.0, true, true)
        org.junit.Assert.assertTrue(legado.meetsMarketplaceRequirements)
        org.junit.Assert.assertFalse(ProductMarketplacePolicy.isValidDescription("corto"))
    }
}
