package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductAiPhotoStudioClientTest {

    @Test
    fun `401 se traduce a sesion invalida`() {
        val r = ProductAiPhotoStudioClient.mapErrorReply(401, null)
        assertTrue(r is ProductAiPhotoStudioClient.StudioResult.SessionInvalid)
    }

    @Test
    fun `5xx es error de servidor reintentable con mensaje amable`() {
        listOf(500, 502, 503).forEach { code ->
            val r = ProductAiPhotoStudioClient.mapErrorReply(code, null)
            assertTrue(r is ProductAiPhotoStudioClient.StudioResult.Error)
            r as ProductAiPhotoStudioClient.StudioResult.Error
            assertTrue(r.retryable)
            assertFalse(r.message.contains("HTTP"))
        }
    }

    @Test
    fun `429 sin codigo es rafaga reintentable y 403 sin codigo no es upsell`() {
        val burst = ProductAiPhotoStudioClient.mapErrorReply(429, null)
        assertTrue(burst is ProductAiPhotoStudioClient.StudioResult.Error)
        val forbidden = ProductAiPhotoStudioClient.mapErrorReply(403, null)
        assertTrue(forbidden is ProductAiPhotoStudioClient.StudioResult.Error)
    }

    @Test
    fun `payload envia hasta 3 fotos de referencia y conserva imageBase64 retrocompatible`() {
        val payload = ProductAiPhotoStudioClient.buildRequestPayloadMap(
            encodedImages = listOf("img1", " ", "img2", "img3", "img4"),
            productName = "Perfume Gala",
            category = "Perfumería",
            format = ProductMarketplacePolicy.CardFormat.SQUARE_1_1
        )
        assertEquals("img1", payload["imageBase64"])
        assertEquals("1:1", payload["aspectRatio"])
        @Suppress("UNCHECKED_CAST")
        val images = payload["images"] as List<Map<String, String>>
        assertEquals(3, images.size)
        assertEquals("img1", images[0]["base64"])
        assertEquals("img2", images[1]["base64"])
        assertEquals("img3", images[2]["base64"])
    }

    @Test
    fun `429 con DAILY_LIMIT bloquea reintento y conserva mensaje del servidor`() {
        val daily = ProductAiPhotoStudioClient.mapErrorCode(429, "DAILY_LIMIT", "Tope de 20 generaciones por día.")
        assertTrue(daily is ProductAiPhotoStudioClient.StudioResult.DailyLimit)
        assertEquals("Tope de 20 generaciones por día.", (daily as ProductAiPhotoStudioClient.StudioResult.DailyLimit).message)
    }

    @Test
    fun `402 INSUFFICIENT_CREDITS abre la tienda de creditos con mensaje`() {
        val withMsg = ProductAiPhotoStudioClient.mapErrorCode(402, "INSUFFICIENT_CREDITS", "Necesitas 3 créditos IA.")
        assertTrue(withMsg is ProductAiPhotoStudioClient.StudioResult.InsufficientCredits)
        assertEquals("Necesitas 3 créditos IA.", (withMsg as ProductAiPhotoStudioClient.StudioResult.InsufficientCredits).message)

        val noMsg = ProductAiPhotoStudioClient.mapErrorCode(402, "", null)
        assertTrue(noMsg is ProductAiPhotoStudioClient.StudioResult.InsufficientCredits)
        assertTrue((noMsg as ProductAiPhotoStudioClient.StudioResult.InsufficientCredits).message.contains("créditos"))
    }

    @Test
    fun `503 de creditos no disponibles es reintentable`() {
        val r = ProductAiPhotoStudioClient.mapErrorCode(503, "CREDITS_UNAVAILABLE", null)
        assertTrue(r is ProductAiPhotoStudioClient.StudioResult.Error)
        assertTrue((r as ProductAiPhotoStudioClient.StudioResult.Error).retryable)
    }
}
