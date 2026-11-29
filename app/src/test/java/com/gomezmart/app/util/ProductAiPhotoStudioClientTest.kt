package com.gomezmart.app.util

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
}
