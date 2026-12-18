package com.auratv.launcher

import com.auratv.launcher.data.BackupMigration
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.RemoteShortcutSlot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security, architecture, and rendering regression tests for the hardening pass.
 */
class V526HardeningAndQualityTest {

    @Test
    fun spatialAuroraPresetsHaveDistinctIdsNamesAndDrawableResources() {
        val cinemaNames = (0 until WallpaperGenerator.CINEMA_WALLPAPER_COUNT)
            .map { WallpaperGenerator.presetName(it) }
            .toSet()
        val auroraIds = 12..16
        val auroraNames = auroraIds.map { WallpaperGenerator.presetName(it) }

        assertEquals(5, auroraNames.toSet().size)
        for (id in auroraIds) {
            assertNotEquals("Spatial aurora preset $id must map to a drawable resource", 0, WallpaperGenerator.drawableForPreset(id))
            val name = WallpaperGenerator.presetName(id)
            assertTrue("Preset $id name must be non-blank", name.isNotBlank())
            assertFalse("Aurora name '$name' must not collide with cinema scenes", name in cinemaNames)
            val roundTrip = GlassConfig.fromJson(GlassConfig(wallpaperId = id).toJson())
            assertEquals("Procedural aurora preset $id must persist across JSON round-trip", id, roundTrip.wallpaperId)
        }
        assertEquals(16, GlassConfig.MAX_WALLPAPER_ID)
    }

    @Test
    fun customShortcutTileEnforcesStrictAndroidPackageRegex() {
        val invalidPackages = listOf(
            "singleword",
            "123.invalid.pkg",
            "com.example.",
            ".com.example",
            "com..example",
            "com.example.123bad",
            "com.exa mple.app",
            "com." + "a".repeat(130)
        )
        for (pkg in invalidPackages) {
            assertFalse(
                "Malformed package '$pkg' must not unlock custom URI schemes",
                CustomShortcutTile.isAllowedUri("customscheme://open", pkg)
            )
        }
        assertTrue(
            CustomShortcutTile.isAllowedUri("customscheme://open", "com.example.valid_app")
        )
        assertTrue(
            CustomShortcutTile.isAllowedUri("https://www.youtube.com/tv", null)
        )
    }

    @Test
    fun backupDeserializationClampsAndStripsControlCharsFromStrings() {
        val dirtyCity = "New\nDelhi\r\t" + "x".repeat(150)
        val dirtyBootPkg = "com.netflix.ninja\u0000\n" + "z".repeat(160)
        val dirtyShortcutVal = "com.youtube.tv\r\n" + "y".repeat(160)

        val root = JSONObject().apply {
            put("schemaVersion", 2)
            put("glass", JSONObject())
            put("manualCity", dirtyCity)
            put("bootAutoLaunchPackage", dirtyBootPkg)
            put("remoteShortcuts", JSONObject().apply {
                put("RED", dirtyShortcutVal)
            })
        }

        val parsed = PrefsStore.deserializeMigratedBackup(root)
        val city = parsed.manualCity.orEmpty()
        val bootPkg = parsed.bootAutoLaunchPackage.orEmpty()
        val redTarget = parsed.remoteShortcuts[RemoteShortcutSlot.RED].orEmpty()

        assertTrue("manualCity must be clamped to <= 80 chars, got ${city.length}", city.length <= 80)
        assertFalse("manualCity must strip control chars", city.any { Character.isISOControl(it) })
        assertTrue("bootAutoLaunchPackage must be clamped to <= 128 chars, got ${bootPkg.length}", bootPkg.length <= 128)
        assertFalse("bootAutoLaunchPackage must strip control chars", bootPkg.any { Character.isISOControl(it) })
        assertTrue("remoteShortcut value must be clamped to <= 128 chars, got ${redTarget.length}", redTarget.length <= 128)
        assertFalse("remoteShortcut value must strip control chars", redTarget.any { Character.isISOControl(it) })
    }

    @Test
    fun nestingDepthGuardBlocksDeepPayloadsForLanEndpoints() {
        val deepTheme = "{".repeat(25) + "\"blur\":20" + "}".repeat(25)
        val deepNote = "{\"text\":" + "[".repeat(25) + "\"hi\"" + "]".repeat(25) + "}"
        val flatShortcut = """{"label":"YouTube","uri":"https://www.youtube.com/tv"}"""

        assertTrue(BackupMigration.exceedsMaxNestingDepth(deepTheme))
        assertTrue(BackupMigration.exceedsMaxNestingDepth(deepNote))
        assertFalse(BackupMigration.exceedsMaxNestingDepth(flatShortcut))
    }

    @Test
    fun wallpaperGeneratorPreservesAllTwelveCinemaDrawables() {
        for (id in 0 until WallpaperGenerator.CINEMA_WALLPAPER_COUNT) {
            assertNotEquals("Cinema preset $id must map to a drawable resource", 0, WallpaperGenerator.drawableForPreset(id))
        }
    }

    @Test
    fun wallpaperGeneratorPreservesNative1920x1080DecodeWithoutDownsampling() {
        assertEquals(1920 to 1080, WallpaperGenerator.resolveWallpaperTargetSize(1920, 1080))
        assertEquals(1920 to 1080, WallpaperGenerator.resolveWallpaperTargetSize(3840, 2160))
        assertEquals(1, WallpaperGenerator.computeDecodeSampleSize(1920, 1080, 1920, 1080))
        assertEquals(2, WallpaperGenerator.computeDecodeSampleSize(3840, 2160, 1920, 1080))
    }
}
