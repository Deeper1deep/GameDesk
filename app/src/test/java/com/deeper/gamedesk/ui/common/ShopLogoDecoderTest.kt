package com.deeper.gamedesk.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/** Downsampling math of the logo loader: powers of two, never below the target size. */
class ShopLogoDecoderTest {

    @Test
    fun `small images are decoded at full size`() {
        assertEquals(1, ShopLogoDecoder.sampleSizeFor(200, 100, 256))
        assertEquals(1, ShopLogoDecoder.sampleSizeFor(256, 256, 256))
    }

    @Test
    fun `large images are halved by powers of two`() {
        assertEquals(2, ShopLogoDecoder.sampleSizeFor(1024, 512, 256))
        assertEquals(4, ShopLogoDecoder.sampleSizeFor(2048, 1024, 256))
        assertEquals(8, ShopLogoDecoder.sampleSizeFor(8000, 4000, 256))
    }

    @Test
    fun `one small dimension keeps the image at full size`() {
        // Both dimensions must stay at or above the target; 100 is already below 256.
        assertEquals(1, ShopLogoDecoder.sampleSizeFor(100, 4000, 256))
    }

    @Test
    fun `sampling never shrinks both dimensions below the target`() {
        // 300x300: halving to 150x150 would undershoot 256 on both axes, so stay at 1.
        assertEquals(1, ShopLogoDecoder.sampleSizeFor(300, 300, 256))
        // 511x511: halving once gives 255x255, and both are below 256, so stay at 1.
        assertEquals(1, ShopLogoDecoder.sampleSizeFor(511, 511, 256))
        // 513x513: halving once keeps 256 on both axes, so 2 is allowed.
        assertEquals(2, ShopLogoDecoder.sampleSizeFor(513, 513, 256))
    }
}
