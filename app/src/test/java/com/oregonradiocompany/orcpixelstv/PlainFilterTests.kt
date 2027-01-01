package com.oregonradiocompany.orcpixelstv

import com.oregonradiocompany.orcpixelstv.gl.LedMatrixRenderer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainFilterTests {
    @Test
    fun lowResFramesUseNearest() {
        assertTrue(LedMatrixRenderer.plainFilterIsNearest(64, 64))
        assertTrue(LedMatrixRenderer.plainFilterIsNearest(128, 72))
        assertTrue(LedMatrixRenderer.plainFilterIsNearest(160, 90))
        assertTrue(LedMatrixRenderer.plainFilterIsNearest(192, 108))
        assertTrue(LedMatrixRenderer.plainFilterIsNearest(320, 180))
    }

    @Test
    fun hiResFramesUseLinear() {
        assertFalse(LedMatrixRenderer.plainFilterIsNearest(640, 360))
        assertFalse(LedMatrixRenderer.plainFilterIsNearest(1280, 720))
        assertFalse(LedMatrixRenderer.plainFilterIsNearest(1920, 1080))
    }
}
