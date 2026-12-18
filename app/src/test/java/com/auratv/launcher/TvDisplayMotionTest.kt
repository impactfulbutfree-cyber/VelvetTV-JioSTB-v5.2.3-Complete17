package com.auratv.launcher

import com.auratv.launcher.ui.TvDisplayMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TvDisplayMotionTest {

    @Test
    fun allMotionDurationsAreExact50HzFrameMultiples() {
        val durations = listOf(
            TvDisplayMotion.DUR_SNAP,
            TvDisplayMotion.DUR_MICRO,
            TvDisplayMotion.DUR_CARD_FADE,
            TvDisplayMotion.DUR_FOCUS,
            TvDisplayMotion.DUR_GLIDE,
            TvDisplayMotion.DUR_TRANSITION,
            TvDisplayMotion.DUR_WAKE,
            TvDisplayMotion.DUR_HERO_CROSSFADE,
            TvDisplayMotion.DUR_WALLPAPER_CROSSFADE,
            TvDisplayMotion.DUR_IDLE_ENTER,
            TvDisplayMotion.DUR_SLIDESHOW,
            TvDisplayMotion.DUR_ORBIT
        )
        for (d in durations) {
            assertTrue("Duration $d must be positive", d > 0L)
            assertEquals("Duration $d must be an exact multiple of 20ms (50Hz)", 0L, d % TvDisplayMotion.FRAME_MS)
        }
    }

    @Test
    fun quantizeTo50HzSnapsToNearest20MsFrameBoundary() {
        assertEquals(0L, TvDisplayMotion.quantizeTo50Hz(0L))
        assertEquals(20L, TvDisplayMotion.quantizeTo50Hz(5L))
        assertEquals(120L, TvDisplayMotion.quantizeTo50Hz(115L))
        assertEquals(140L, TvDisplayMotion.quantizeTo50Hz(140L))
        assertEquals(220L, TvDisplayMotion.quantizeTo50Hz(215L))
        assertEquals(440L, TvDisplayMotion.quantizeTo50Hz(449L))
        assertEquals(460L, TvDisplayMotion.quantizeTo50Hz(450L))
    }

    @Test
    fun selectBest50HzModeIndexPrefersNative1080p50Hz() {
        val modes = listOf(
            Triple(1280, 720, 60.0f),
            Triple(1920, 1080, 60.0f),
            Triple(1920, 1080, 50.0f),
            Triple(3840, 2160, 50.0f)
        )
        assertEquals(2, TvDisplayMotion.selectBest50HzModeIndex(modes))
        assertEquals(-1, TvDisplayMotion.selectBest50HzModeIndex(emptyList()))
    }

    @Test
    fun floatingHeroStageRectIsCenteredAndProportionalFor1080p() {
        val rect = TvDisplayMotion.computeFloatingHeroStageRect(1920f, 1080f)
        val left = rect[0]
        val top = rect[1]
        val width = rect[2]
        val height = rect[3]

        assertEquals(1920f, left * 2f + width, 0.5f)
        assertTrue("Stage width should fill 50%-64% of 1080p screen", width in 960f..1228.8f)
        assertTrue("Stage height should fill 34%-45% of 1080p screen", height in 367.2f..486f)
        assertTrue("Stage top should clear the top navigation capsule", top >= 140f)
        assertTrue("Stage bottom should clear the bottom app dock", top + height <= 760f)
    }
}
