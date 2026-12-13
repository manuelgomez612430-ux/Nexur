package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class BitmapSamplingTest {

    @Test
    fun cameraPhotoIsReducedButStaysAboveTarget() {
        // Foto de 48 MP (8000x6000) para subir a 1080 px: se carga a 1/4 (2000x1500).
        assertEquals(4, BitmapSampling.sampleSizeFor(8000, 6000, 1080))
    }

    @Test
    fun smallImageIsLoadedWhole() {
        assertEquals(1, BitmapSampling.sampleSizeFor(1200, 900, 1080))
        assertEquals(1, BitmapSampling.sampleSizeFor(800, 600, 1080))
    }

    @Test
    fun longestSideNeverDropsBelowTarget() {
        val sample = BitmapSampling.sampleSizeFor(4032, 3024, 768)
        assertEquals(4, sample)
        assert(4032 / sample >= 768)
    }

    @Test
    fun invalidSizesFallBackToOne() {
        assertEquals(1, BitmapSampling.sampleSizeFor(0, 0, 1080))
        assertEquals(1, BitmapSampling.sampleSizeFor(-1, 500, 1080))
        assertEquals(1, BitmapSampling.sampleSizeFor(4000, 3000, 0))
    }
}
