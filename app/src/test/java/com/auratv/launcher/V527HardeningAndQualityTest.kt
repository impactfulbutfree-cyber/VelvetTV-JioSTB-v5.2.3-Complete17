package com.auratv.launcher

import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.glass.WallpaperGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the v5.2.3-pro hardening pass:
 * - Strict 1920x1080 wallpaper preservation
 * - Non-recursive secret redaction regex (no StackOverflowError on 16 KB traces)
 * - Compound secret key redaction without false positives on benign launcher fields
 */
class V527HardeningAndQualityTest {

    @Test
    fun nativeWallpaperResolutionRemainsExact1920x1080() {
        assertEquals(1920, WallpaperGenerator.NATIVE_WALLPAPER_WIDTH)
        assertEquals(1080, WallpaperGenerator.NATIVE_WALLPAPER_HEIGHT)
        assertEquals(1920 to 1080, WallpaperGenerator.resolveWallpaperTargetSize(1920, 1080))
        assertEquals(1, WallpaperGenerator.computeDecodeSampleSize(1920, 1080, 1920, 1080))
    }

    @Test
    fun diagnosticsScrubberHandlesLargeQuotedJsonWithoutStackOverflow() {
        val longPayload = "a".repeat(16_000)
        val input = """{"token":"$longPayload","pinned_apps":["com.netflix.ninja"]}"""
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(input)
        assertNotNull(scrubbed)
        assertFalse("Long token payload must be redacted", scrubbed!!.contains(longPayload))
        assertTrue("Benign pinned_apps field must remain intact", scrubbed.contains("com.netflix.ninja"))
    }

    @Test
    fun diagnosticsScrubberRedactsCompoundSecretKeysWithoutFalsePositives() {
        val input = """{"parental_pin_hash":"abc123def456","sessionPin":"987654","access_token":"tok_live_999","refresh_token":"ref_live_888","pinned_apps":["com.spotify.tv.android"],"author":"VelvetTV"}"""
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(input)
        assertNotNull(scrubbed)
        assertFalse(scrubbed!!.contains("abc123def456"))
        assertFalse(scrubbed.contains("987654"))
        assertFalse(scrubbed.contains("tok_live_999"))
        assertFalse(scrubbed.contains("ref_live_888"))
        assertTrue("pinned_apps must not be falsely scrubbed", scrubbed.contains("com.spotify.tv.android"))
        assertTrue("author must not be falsely scrubbed", scrubbed.contains("VelvetTV"))
    }
}
