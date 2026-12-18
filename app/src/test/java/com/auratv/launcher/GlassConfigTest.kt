package com.auratv.launcher

import com.auratv.launcher.model.FocusGlowMode
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.GlassMaterial
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassConfigTest {

    @Test
    fun defaultsMatchCinemaTheaterSpec() {
        val cfg = GlassConfig()
        assertEquals(34, cfg.blur)
        assertEquals(72, cfg.opacity)
        assertEquals(170, cfg.saturation)
        assertEquals(26, cfg.borderAlpha)
        assertEquals(26, cfg.cornerRadius)
        assertEquals(12, cfg.tintR)
        assertEquals(15, cfg.tintG)
        assertEquals(22, cfg.tintB)
        assertEquals(GlassMaterial.REGULAR, cfg.material)
        assertEquals(FocusGlowMode.PRISM, cfg.focusGlow)
        assertEquals(0, cfg.wallpaperId)
    }

    @Test
    fun jsonRoundTripAndClampingAndLegacyMaterialInference() {
        val custom = GlassConfig(
            blur = 28,
            opacity = 62,
            saturation = 190,
            borderAlpha = 40,
            cornerRadius = 18,
            tintR = 20,
            tintG = 24,
            tintB = 34,
            material = GlassMaterial.TINTED,
            focusGlow = FocusGlowMode.SHINE,
            reduceBlur = true,
            oneLineMode = true,
            wallpaperId = 3,
            customWallpaperUri = "content://media/wp/1"
        )
        val parsed = GlassConfig.fromJson(custom.toJson())
        assertEquals(custom, parsed)

        val outOfRange = JSONObject().apply {
            put("blur", 999)
            put("opacity", -10)
            put("saturation", 500)
            put("borderAlpha", 2)
            put("cornerRadius", 100)
            put("wallpaperId", 99)
        }
        val clamped = GlassConfig.fromJson(outOfRange)
        assertEquals(44, clamped.blur)
        assertEquals(0, clamped.opacity)
        assertEquals(240, clamped.saturation)
        assertEquals(8, clamped.borderAlpha)
        assertEquals(36, clamped.cornerRadius)
        assertEquals(16, clamped.wallpaperId)

        val legacyClear = GlassConfig.fromJson(JSONObject().apply {
            put("opacity", 35)
            put("tintR", 235)
        })
        assertEquals(GlassMaterial.CLEAR, legacyClear.material)

        val legacyTinted = GlassConfig.fromJson(JSONObject().apply {
            put("opacity", 85)
            put("tintR", 14)
            put("tintB", 30)
        })
        assertEquals(GlassMaterial.TINTED, legacyTinted.material)

        val legacyRegular = GlassConfig.fromJson(JSONObject().apply {
            put("opacity", 74)
            put("tintR", 16)
            put("tintB", 20)
        })
        assertEquals(GlassMaterial.REGULAR, legacyRegular.material)
    }

    @Test
    fun materialVariantsAndBlurPercentRounding() {
        val base = GlassConfig()

        val clear = GlassConfig.applyClearVariant(base)
        assertEquals(GlassMaterial.CLEAR, clear.material)
        assertEquals(24, clear.blur)
        assertEquals(35, clear.opacity)
        assertEquals(205, clear.saturation)
        assertEquals(36, clear.borderAlpha)
        assertEquals(235, clear.tintR)
        assertEquals(242, clear.tintG)
        assertEquals(255, clear.tintB)

        val regular = GlassConfig.applyRegularVariant(clear)
        assertEquals(GlassMaterial.REGULAR, regular.material)
        assertEquals(33, regular.blur)
        assertEquals(74, regular.opacity)
        assertEquals(165, regular.saturation)
        assertEquals(26, regular.borderAlpha)

        val tinted = GlassConfig.applyTintedVariant(regular)
        assertEquals(GlassMaterial.TINTED, tinted.material)
        assertEquals(38, tinted.blur)
        assertEquals(85, tinted.opacity)
        assertEquals(145, tinted.saturation)
        assertEquals(34, tinted.borderAlpha)
        assertEquals(14, tinted.tintR)
        assertEquals(18, tinted.tintG)
        assertEquals(30, tinted.tintB)

        assertEquals(75, base.blurPercent)
        assertEquals(22, base.withBlurPercent(50).blur)
        assertEquals(44, base.withBlurPercent(100).blur)
        assertEquals(0, base.withBlurPercent(0).blur)
    }

    @Test
    fun cinemaWallpaperDetectionMatchesDefaultPreset() {
        val cinemaDefault = GlassConfig()
        assertTrue(cinemaDefault.isCinemaWallpaper)

        val otherPreset = cinemaDefault.copy(wallpaperId = 3)
        assertFalse(otherPreset.isCinemaWallpaper)

        val customWallpaper = cinemaDefault.copy(customWallpaperUri = "content://media/wp/custom")
        assertFalse(customWallpaper.isCinemaWallpaper)
    }
}
