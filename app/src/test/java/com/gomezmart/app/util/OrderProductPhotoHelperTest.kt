package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class OrderProductPhotoHelperTest {

    @Test
    fun `extractPhotoUrl prioriza photoUrl directa y hace fallback a photoUrls`() {
        assertEquals(
            "https://cdn.example.com/main.jpg",
            OrderProductPhotoHelper.extractPhotoUrl("  https://cdn.example.com/main.jpg  ", listOf("https://cdn.example.com/alt.jpg"))
        )
        assertEquals(
            "https://cdn.example.com/alt.jpg",
            OrderProductPhotoHelper.extractPhotoUrl("", listOf(" ", "https://cdn.example.com/alt.jpg"))
        )
        assertEquals(
            "",
            OrderProductPhotoHelper.extractPhotoUrl(null, null)
        )
    }
}
