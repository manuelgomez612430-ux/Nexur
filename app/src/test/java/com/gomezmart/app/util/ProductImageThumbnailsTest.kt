package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductImageThumbnailsTest {

    private val base = "https://x.supabase.co/storage/v1/object/public/user-images/users/u1/products/p1_main_1700"

    @Test
    fun fotoNueva_tieneMiniatura() {
        assertEquals("${base}_v2_t.webp", ProductImageThumbnails.thumbnailUrl("${base}_v2.webp"))
    }

    @Test
    fun conservaLosParametrosDeLaUrl() {
        assertEquals("${base}_v2_t.webp?v=3", ProductImageThumbnails.thumbnailUrl("${base}_v2.webp?v=3"))
    }

    @Test
    fun fotoVieja_localODataUri_sinMiniatura() {
        assertNull(ProductImageThumbnails.thumbnailUrl("$base.webp"))
        assertNull(ProductImageThumbnails.thumbnailUrl("/data/user/0/app/files/p1_v2.webp"))
        assertNull(ProductImageThumbnails.thumbnailUrl("data:image/webp;base64,AAAA"))
        assertNull(ProductImageThumbnails.thumbnailUrl(null))
        // Una miniatura no tiene a su vez miniatura.
        assertNull(ProductImageThumbnails.thumbnailUrl("${base}_v2_t.webp"))
    }

    @Test
    fun rutaDeLaMiniaturaEnElBucket() {
        assertEquals("users/u1/products/p1_main_1700_v2_t.webp", ProductImageThumbnails.thumbnailPath("users/u1/products/p1_main_1700_v2.webp"))
        assertNull(ProductImageThumbnails.thumbnailPath("users/u1/products/p1_main_1700.webp"))
    }
}
