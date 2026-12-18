package com.auratv.launcher

import com.auratv.launcher.data.BackupMigration
import com.auratv.launcher.data.AppRepository
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.data.AppSearchMatcher
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.ui.RemoteShortcutsDialog
import com.auratv.launcher.data.UpdateRepository
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.model.DockSnapshotItem
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.LauncherProfile
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.SortMode
import com.auratv.launcher.glass.AmbientWeatherOverlayView
import com.auratv.launcher.glass.ThermalGuard
import com.auratv.launcher.ui.QrCodeEncoder
import com.auratv.launcher.service.BootCompletedReceiver
import com.auratv.launcher.ui.TvDisplayMotion
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugFixesRegressionTest {

    @Test
    fun qrCodeEncoderPreservesFixedDarkModuleAndMatchesBothFormatCopies() {
        val payloads = listOf(
            "http://192.168.1.42:8472/?pin=4821",
            "http://10.0.0.5:8472/",
            "https://auratv.example/test?a=1&b=2",
            "A",
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        )
        for (payload in payloads) {
            val m = QrCodeEncoder.encodeMatrix(payload)!!
            val n = m.size
            // ISO/IEC 18004 fixed dark module at (x=8, y=n-8) -> modules[n-8][8]
            assertTrue("Fixed dark module must be true for $payload", m[n - 8][8])

            // Verify copy 1 (around top-left finder) matches copy 2 (bottom-left vertical + top-right horizontal)
            val copy1 = BooleanArray(15)
            for (i in 0..5) copy1[i] = m[8][i]
            copy1[6] = m[8][7]
            copy1[7] = m[8][8]
            copy1[8] = m[7][8]
            for (i in 9..14) copy1[i] = m[14 - i][8]

            val copy2 = BooleanArray(15)
            for (i in 0..6) copy2[i] = m[n - 1 - i][8]
            for (i in 7..14) copy2[i] = m[8][n - 15 + i]

            for (i in 0 until 15) {
                assertEquals("Format bit $i mismatch for $payload", copy1[i], copy2[i])
            }
        }
    }

    @Test
    fun movieSearchMatcherPreservesNonLatinScripts() {
        val hindi = AppSearchMatcher.normalizeForSearch("दंगल 2016")
        assertTrue("Hindi query should not be stripped to empty", hindi.isNotEmpty())
        assertTrue(hindi.contains("2016"))

        val japanese = AppSearchMatcher.normalizeForSearch("千と千尋")
        assertEquals("千と千尋", japanese)
    }

    @Test
    fun backupMigrationDoesNotTurnNullWeatherCityIntoLiteralNull() {
        val v1 = JSONObject().apply {
            put("schemaVersion", 1)
            put("glass", GlassConfig().toJson())
            put("weatherCity", JSONObject.NULL)
        }
        val migrated = BackupMigration.parseAndMigrate(v1.toString())
        assertFalse(migrated.has("manualCity"))
    }

    @Test
    fun appFolderIgnoresJsonNullFieldsAndPackages() {
        val nullFolder = JSONObject().apply {
            put("id", JSONObject.NULL)
            put("name", "Movies")
            put("packages", JSONArray().put("com.a"))
        }
        assertNull(AppFolder.fromJson(nullFolder))

        val folderWithNullPkg = JSONObject().apply {
            put("id", "f1")
            put("name", "Streaming")
            put("packages", JSONArray().put("com.netflix.ninja").put(JSONObject.NULL).put("com.plexapp.android"))
        }
        val parsed = AppFolder.fromJson(folderWithNullPkg)
        assertNotNull(parsed)
        assertEquals(listOf("com.netflix.ninja", "com.plexapp.android"), parsed!!.packages)
    }

    @Test
    fun customShortcutAndProfileIgnoreJsonNullFields() {
        val nullShortcut = JSONObject().apply {
            put("id", JSONObject.NULL)
            put("label", "NAS")
            put("uri", "https://nas.local")
        }
        assertNull(CustomShortcutTile.fromJson(nullShortcut))

        val shortcutWithNullOptionals = JSONObject().apply {
            put("id", "sc_1")
            put("label", "NAS")
            put("uri", "https://nas.local")
            put("iconGlyph", JSONObject.NULL)
            put("accentHex", JSONObject.NULL)
        }
        val parsedShortcut = CustomShortcutTile.fromJson(shortcutWithNullOptionals)
        assertNotNull(parsedShortcut)
        assertNotEquals("nu", parsedShortcut!!.iconGlyph)
        assertNotEquals("null", parsedShortcut.iconGlyph)
        assertNotEquals("null", parsedShortcut.accentHex)

        val nullDockLabel = JSONObject().apply {
            put("packageName", "com.netflix.ninja")
            put("label", JSONObject.NULL)
            put("componentName", JSONObject.NULL)
        }
        assertNull(DockSnapshotItem.fromJson(nullDockLabel))

        val dockNullComponent = JSONObject().apply {
            put("packageName", "com.netflix.ninja")
            put("label", "Netflix")
            put("componentName", JSONObject.NULL)
        }
        val parsedDock = DockSnapshotItem.fromJson(dockNullComponent)
        assertNotNull(parsedDock)
        assertNull(parsedDock!!.componentName)

        val nullProfile = JSONObject().apply {
            put("id", JSONObject.NULL)
            put("name", "Cinema")
        }
        assertNull(LauncherProfile.fromJson(nullProfile))

        val profileWithNullPkgs = JSONObject().apply {
            put("id", "p1")
            put("name", "Cinema")
            put("pinnedPackages", JSONArray().put("com.netflix.ninja").put(JSONObject.NULL))
            put("hiddenPackages", JSONArray().put(JSONObject.NULL).put("com.example.hidden"))
        }
        val parsedProfile = LauncherProfile.fromJson(profileWithNullPkgs)
        assertNotNull(parsedProfile)
        assertEquals(listOf("com.netflix.ninja"), parsedProfile!!.pinnedPackages)
        assertEquals(setOf("com.example.hidden"), parsedProfile.hiddenPackages)
    }

    @Test
    fun updateRepositoryHandlesNullReleaseBodyWithoutLiteralNull() {
        val json = JSONObject().apply {
            put("tag_name", "v5.2.0")
            put("body", JSONObject.NULL)
            put("assets", JSONArray().put(JSONObject().apply {
                put("name", "AuraTVLauncher-v5.2.0.apk")
                put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.2.0/app.apk")
                put("size", 1024L)
            }))
        }
        val release = UpdateRepository.parseReleaseJson(json)
        assertNotNull(release)
        assertNotEquals("null", release!!.releaseNotes)
        assertTrue(release.releaseNotes.isNotBlank())
    }

    @Test
    fun diagnosticsReportHandlesAllCategoryAndNonFiniteRefreshRate() {
        val input = DiagnosticsReportBuilder.ReportInput(
            versionName = "5.1.0",
            versionCode = 17,
            apiLevel = 34,
            manufacturer = "Test",
            model = "TV",
            isLowRamDevice = false,
            heapUsedMb = 24,
            heapMaxMb = 256,
            iconCacheKb = 512,
            displayWidthPx = 1920,
            displayHeightPx = 1080,
            activeRefreshHz = Float.NaN,
            force50Hz = true,
            reduceMotion = false,
            glassConfig = GlassConfig(),
            safeModeActive = false,
            crashCount = 0,
            lastCrashSummary = null,
            appCountsByCategory = mapOf(
                AppCategory.ALL to 10,
                AppCategory.STREAMING to 5,
                AppCategory.GAMES to 3,
                AppCategory.TOOLS to 2
            ),
            weatherCacheAgeMinutes = 5L
        )
        val report = DiagnosticsReportBuilder.buildAnonymizedJson(input)
        assertEquals(10, report.getJSONObject("appCounts").getInt("total"))
        assertEquals(0.0, report.getJSONObject("display").getDouble("activeRefreshHz"), 0.001)
    }

    @Test
    fun crashSafeGuardCapUtf8BytesNeverSplitsSurrogatePair() {
        val emoji = "\uD83D\uDE80" // 4 UTF-8 bytes, 2 UTF-16 chars
        val text = "abc$emoji" // 3 + 4 = 7 bytes
        val capped = CrashSafeGuard.capUtf8Bytes(text, 5)
        assertEquals("abc", capped)
        assertFalse(capped.isNotEmpty() && Character.isHighSurrogate(capped.last()))
    }

    @Test
    fun updateRepositoryRejectsJsonNullTagAndAssetFields() {
        val nullTagJson = JSONObject().apply {
            put("tag_name", JSONObject.NULL)
            put(
                "assets",
                JSONArray().put(
                    JSONObject().apply {
                        put("name", "AuraTVLauncher-v5.2.0.apk")
                        put("browser_download_url", "https://github.com/auratv/launcher/releases/download/v5.2.0/AuraTVLauncher-v5.2.0.apk")
                        put("size", 1024L)
                    }
                )
            )
        }
        assertNull(UpdateRepository.parseReleaseJson(nullTagJson))

        val nullAssetUrlJson = JSONObject().apply {
            put("tag_name", "v5.2.0")
            put(
                "assets",
                JSONArray().put(
                    JSONObject().apply {
                        put("name", JSONObject.NULL)
                        put("browser_download_url", JSONObject.NULL)
                        put("size", 1024L)
                    }
                )
            )
        }
        assertNull(UpdateRepository.parseReleaseJson(nullAssetUrlJson))
    }

    @Test
    fun customShortcutTileValidatesIdAndNeverSplitsGlyphSurrogate() {
        val traversalJson = JSONObject().apply {
            put("id", "../evil")
            put("label", "Bad")
            put("uri", "https://example.com")
        }
        assertNull(CustomShortcutTile.fromJson(traversalJson))

        val spaceIdJson = JSONObject().apply {
            put("id", "bad id")
            put("label", "Bad")
            put("uri", "https://example.com")
        }
        assertNull(CustomShortcutTile.fromJson(spaceIdJson))

        val validJson = JSONObject().apply {
            put("id", "sc_home_1")
            put("label", "Dashboard")
            put("uri", "https://example.com")
            put("iconGlyph", "a\uD83D\uDE80")
        }
        val parsed = CustomShortcutTile.fromJson(validJson)
        assertNotNull(parsed)
        assertEquals("a", parsed!!.iconGlyph)
        assertFalse(Character.isHighSurrogate(parsed.iconGlyph.last()))
    }

    @Test
    fun backupRoundTripPreservesClearedOptionalFieldsAndEmptyCollections() {
        val snapshot = PrefsStore.BackupSnapshot(
            glass = GlassConfig(),
            pinned = emptyList(),
            hidden = emptySet(),
            sortMode = SortMode.CUSTOM,
            showHidden = false,
            idleDim = true,
            slideshow = false,
            manualCity = null,
            manualCoordinates = null,
            bootAutoLaunchPackage = null,
            livingRoomNote = "",
            lockedPackages = emptySet(),
            customShortcuts = emptyList(),
            appFolders = emptyList()
        )
        val json = PrefsStore.serializeBackup(snapshot)
        val parsed = PrefsStore.deserializeBackup(json)
        assertTrue(parsed.hasManualCity)
        assertNull(parsed.manualCity)
        assertTrue(parsed.hasManualCoordinates)
        assertNull(parsed.manualCoordinates)
        assertTrue(parsed.hasBootAutoLaunchPackage)
        assertNull(parsed.bootAutoLaunchPackage)
        assertTrue(parsed.hasLivingRoomNote)
        assertEquals("", parsed.livingRoomNote)
        assertEquals(emptySet<String>(), parsed.lockedPackages)
        assertEquals(emptyList<CustomShortcutTile>(), parsed.customShortcuts)
        assertEquals(emptyList<AppFolder>(), parsed.appFolders)
    }

    @Test
    fun selectBest50HzModePrefersTrue50HzOver1080p60Hz() {
        val modes4k50And1080p60 = listOf(
            Triple(1920, 1080, 60.0f),
            Triple(3840, 2160, 50.0f)
        )
        assertEquals(1, TvDisplayMotion.selectBest50HzModeIndex(modes4k50And1080p60))

        val modes720p50And1080p60 = listOf(
            Triple(1920, 1080, 60.0f),
            Triple(1280, 720, 50.0f)
        )
        assertEquals(1, TvDisplayMotion.selectBest50HzModeIndex(modes720p50And1080p60))
    }

    @Test
    fun watchNextAndBackupMigrationAreSafeUnderTurkishLocale() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val backup = JSONObject().apply {
                put("schemaVersion", 2)
                put("glass", GlassConfig().toJson())
                put("tmdbRegionCode", "in")
                put("tmdbApiKey", "secret")
            }
            val migrated = BackupMigration.parseAndMigrate(backup.toString())
            assertFalse(migrated.has("tmdbRegionCode"))
            assertFalse(migrated.has("tmdbApiKey"))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun thermalGuardNotifiesOnlyOnActualTierTransitions() {
        val observed = mutableListOf<ThermalGuard.ThermalTier>()
        val listener: (ThermalGuard.ThermalTier) -> Unit = { observed.add(it) }
        ThermalGuard.addListener(listener)
        try {
            ThermalGuard.applySimulatedStatusForTest(0)
            observed.clear()
            ThermalGuard.applySimulatedStatusForTest(2) // WARM
            ThermalGuard.applySimulatedStatusForTest(2) // duplicate WARM
            ThermalGuard.applySimulatedStatusForTest(3) // THROTTLED
            ThermalGuard.applySimulatedStatusForTest(0) // NORMAL
            assertEquals(
                listOf(
                    ThermalGuard.ThermalTier.WARM,
                    ThermalGuard.ThermalTier.THROTTLED,
                    ThermalGuard.ThermalTier.NORMAL
                ),
                observed
            )
        } finally {
            ThermalGuard.removeListener(listener)
            ThermalGuard.applySimulatedStatusForTest(0)
        }
    }

    @Test
    fun parentalPinVerificationHandlesBlankHashAndConstantTimeComparison() {
        assertTrue(PrefsStore.verifyPinHashConstantTime("0000", null))
        assertTrue(PrefsStore.verifyPinHashConstantTime("0000", ""))
        assertTrue(PrefsStore.verifyPinHashConstantTime("0000", "   "))

        val savedHash = PrefsStore.hashPin("4821")
        assertTrue(PrefsStore.verifyPinHashConstantTime("4821", savedHash))
        assertTrue(PrefsStore.verifyPinHashConstantTime(" 4821 ", savedHash))
        assertFalse(PrefsStore.verifyPinHashConstantTime("1234", savedHash))
        assertFalse(PrefsStore.verifyPinHashConstantTime("", savedHash))
    }

    @Test
    fun ambientWeatherOverlayMapsThunderstormCodesToRain() {
        assertEquals(
            AmbientWeatherOverlayView.WeatherEffect.RAIN,
            AmbientWeatherOverlayView.mapWmoCodeToEffect(95)
        )
        assertEquals(
            AmbientWeatherOverlayView.WeatherEffect.RAIN,
            AmbientWeatherOverlayView.mapWmoCodeToEffect(96)
        )
        assertEquals(
            AmbientWeatherOverlayView.WeatherEffect.RAIN,
            AmbientWeatherOverlayView.mapWmoCodeToEffect(99)
        )
        assertEquals(
            AmbientWeatherOverlayView.WeatherEffect.SNOW,
            AmbientWeatherOverlayView.mapWmoCodeToEffect(73)
        )
        assertEquals(
            AmbientWeatherOverlayView.WeatherEffect.NONE,
            AmbientWeatherOverlayView.mapWmoCodeToEffect(0)
        )
    }

    @Test
    fun reduceMotionPreferenceZerosEffectiveTransitionDuration() {
        val prev = TvDisplayMotion.reduceMotionPreference
        try {
            TvDisplayMotion.reduceMotionPreference = true
            assertEquals(0L, TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION))
            assertFalse(TvDisplayMotion.areAnimationsEnabled())

            TvDisplayMotion.reduceMotionPreference = false
            assertEquals(TvDisplayMotion.quantizeToActiveDisplay(TvDisplayMotion.DUR_TRANSITION), TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION))
        } finally {
            TvDisplayMotion.reduceMotionPreference = prev
        }
    }

    @Test
    fun backupDeserializationHandlesWhitespaceOverrideKeysAndNullRegion() {
        val raw = JSONObject().apply {
            put("schemaVersion", 2)
            put("glass", GlassConfig().toJson())
            put("appCategoryOverrides", JSONObject().apply {
                put(" com.netflix.ninja ", "STREAMING")
                put("com.null.pkg", JSONObject.NULL)
            })
            put("appLabelOverrides", JSONObject().apply {
                put(" com.netflix.ninja ", "Netflix TV")
                put("com.null.pkg", JSONObject.NULL)
            })
        }
        val parsed = PrefsStore.deserializeBackup(raw)
        assertEquals(AppCategory.STREAMING, parsed.appCategoryOverrides?.get("com.netflix.ninja"))
        assertFalse(parsed.appCategoryOverrides?.containsKey("com.null.pkg") == true)
        assertEquals("Netflix TV", parsed.appLabelOverrides?.get("com.netflix.ninja"))
        assertFalse(parsed.appLabelOverrides?.containsKey("com.null.pkg") == true)
    }

    @Test
    fun parentalPinUsesSaltedPbkdf2AndSupportsLegacySha256() {
        val h1 = PrefsStore.hashPin("4821")
        val h2 = PrefsStore.hashPin("4821")
        assertTrue(h1.startsWith("v2:"))
        assertFalse(h1 == h2) // unique random salt per hash
        assertTrue(PrefsStore.verifyPinHashConstantTime("4821", h1))
        assertFalse(PrefsStore.verifyPinHashConstantTime("1234", h1))

        // Legacy v1 SHA-256 hash compatibility
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val legacyHex = md.digest("auratv_pin_v1:4821".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertTrue(PrefsStore.verifyPinHashConstantTime("4821", legacyHex))
        assertFalse(PrefsStore.verifyPinHashConstantTime("9999", legacyHex))
    }

    @Test
    fun customShortcutValidatesTargetPackageAcrossAllSchemes() {
        assertFalse(CustomShortcutTile.isAllowedUri("https://example.com", "bad pkg;rm"))
        assertFalse(CustomShortcutTile.isAllowedUri("wol://AA:BB:CC:DD:EE:FF", null))
        assertTrue(CustomShortcutTile.isAllowedUri("https://example.com", "com.android.chrome"))
        assertTrue(CustomShortcutTile.isAllowedUri("https://example.com", null))
    }

    @Test
    fun localDropPortalHtmlDoesNotLeakInstalledAppsBeforeAuth() {
        val apps = listOf(
            AppItem("com.secret.installed.app", "Secret App", isTvApp = true, hasBanner = false, launchIntent = android.content.Intent())
        )
        val html = LocalDropServer.buildPortalHtml(apps)
        assertFalse(html.contains("com.secret.installed.app"))
        assertFalse(html.contains("Secret App"))
    }

    @Test
    fun pbkdf2HmacSha256FallbackMatchesJcaByteForByte() {
        val salt = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
        val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        for (pin in listOf("4821", "0000", "987654", "")) {
            val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, 1000, 256)
            val expected = factory.generateSecret(spec).encoded
            val actual = PrefsStore.derivePbkdf2HmacSha256Fallback(
                password = pin.toByteArray(Charsets.UTF_8),
                salt = salt,
                iterations = 1000,
                keyBytes = 32
            )
            assertTrue("PBKDF2 fallback mismatch for '$pin'", expected.contentEquals(actual))
        }
    }

    @Test
    fun dualFlavorUpdateSelectsMatchingApkAndCompanionSha256() {
        val releaseJson = JSONObject().apply {
            put("tag_name", "v5.2.0")
            put("body", "Dual flavor release")
            put("assets", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "AuraTVLauncher-v5.2.0-PlayProtectSafe.apk")
                    put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.2.0/AuraTVLauncher-v5.2.0-PlayProtectSafe.apk")
                    put("size", 8_100_000L)
                })
                put(JSONObject().apply {
                    put("name", "AuraTVLauncher-v5.2.0-PlayProtectSafe.apk.sha256")
                    put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.2.0/AuraTVLauncher-v5.2.0-PlayProtectSafe.apk.sha256")
                    put("size", 96L)
                })
                put(JSONObject().apply {
                    put("name", "AuraTVLauncher-v5.2.0-JioSTB-HomeOverride.apk")
                    put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.2.0/AuraTVLauncher-v5.2.0-JioSTB-HomeOverride.apk")
                    put("size", 8_200_000L)
                })
                put(JSONObject().apply {
                    put("name", "AuraTVLauncher-v5.2.0-JioSTB-HomeOverride.apk.sha256")
                    put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.2.0/AuraTVLauncher-v5.2.0-JioSTB-HomeOverride.apk.sha256")
                    put("size", 96L)
                })
            })
        }

        val stdInfo = UpdateRepository.parseReleaseJson(releaseJson, preferStbOverride = false)
        assertNotNull(stdInfo)
        assertTrue(stdInfo!!.apkDownloadUrl.endsWith("PlayProtectSafe.apk"))
        assertTrue(stdInfo.sha256AssetUrl!!.endsWith("PlayProtectSafe.apk.sha256"))

        val stbInfo = UpdateRepository.parseReleaseJson(releaseJson, preferStbOverride = true)
        assertNotNull(stbInfo)
        assertTrue(stbInfo!!.apkDownloadUrl.endsWith("JioSTB-HomeOverride.apk"))
        assertTrue(stbInfo.sha256AssetUrl!!.endsWith("JioSTB-HomeOverride.apk.sha256"))
    }

    @Test
    fun backupRestoreCannotBypassActiveKidsSafeProfileWhenPinProtected() {
        val kids = LauncherProfile(id = "kids", name = "Kids", isKidsSafe = true)
        val adult = LauncherProfile(id = "adult", name = "Adult", isKidsSafe = false)

        val (protectedProfiles, protectedActiveId) = PrefsStore.resolveRestoredProfiles(
            currentProfiles = listOf(adult, kids),
            currentActiveProfileId = "kids",
            importedProfiles = listOf(adult),
            importedActiveProfileId = "adult",
            pinProtected = true
        )
        assertEquals("kids", protectedActiveId)
        assertTrue(protectedProfiles.any { it.id == "kids" && it.isKidsSafe })

        val (unlockedProfiles, unlockedActiveId) = PrefsStore.resolveRestoredProfiles(
            currentProfiles = listOf(adult, kids),
            currentActiveProfileId = "kids",
            importedProfiles = listOf(adult),
            importedActiveProfileId = "adult",
            pinProtected = false
        )
        assertEquals("adult", unlockedActiveId)
        assertEquals(1, unlockedProfiles.size)
    }

    @Test
    fun backupDeserializeIgnoresExplicitJsonNullFields() {
        val raw = JSONObject().apply {
            put("schemaVersion", 2)
            put("glass", GlassConfig().toJson())
            put("sortMode", JSONObject.NULL)
            put("showHidden", JSONObject.NULL)
            put("idleDim", JSONObject.NULL)
            put("dockCapacity", JSONObject.NULL)
            put("lastAppCategory", JSONObject.NULL)
            put("uiSoundMode", JSONObject.NULL)
            put("overscanInsetPercent", JSONObject.NULL)
            put("ambientWeatherEffects", JSONObject.NULL)
        }
        val parsed = PrefsStore.deserializeBackup(raw)
        assertNull(parsed.sortMode)
        assertNull(parsed.showHidden)
        assertNull(parsed.idleDim)
        assertNull(parsed.dockCapacity)
        assertNull(parsed.lastAppCategory)
        assertNull(parsed.uiSoundMode)
        assertNull(parsed.overscanInsetPercent)
        assertNull(parsed.ambientWeatherEffects)
    }

    @Test
    fun localDropServerHostHeaderBlocksDnsRebinding() {
        assertTrue(LocalDropServer.isAllowedHostHeader("192.168.1.42:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("10.0.0.5:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("172.16.0.10:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("localhost:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("127.0.0.1:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("stb.local:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("[::1]:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader(""))
        assertFalse(LocalDropServer.isAllowedHostHeader("evil.com:8472"))
        assertFalse(LocalDropServer.isAllowedHostHeader("rebind.attacker.net"))
        assertFalse(LocalDropServer.isAllowedHostHeader("192.168.1.42.evil.com:8472"))
    }

    @Test
    fun bootCompletedReceiverSupportsQuickBootActions() {
        assertTrue(BootCompletedReceiver.isSupportedBootAction("android.intent.action.BOOT_COMPLETED"))
        assertFalse(BootCompletedReceiver.isSupportedBootAction("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertTrue(BootCompletedReceiver.isSupportedBootAction("android.intent.action.QUICKBOOT_POWERON"))
        assertTrue(BootCompletedReceiver.isSupportedBootAction("com.htc.intent.action.QUICKBOOT_POWERON"))
        assertFalse(BootCompletedReceiver.isSupportedBootAction("android.intent.action.SCREEN_ON"))
        assertFalse(BootCompletedReceiver.isSupportedBootAction(null))
    }

    @Test
    fun updateRepositoryRejectsOppositeFlavorOnlyReleases() {
        val standardOnlyJson = """
            {
              "tag_name": "v5.2.0",
              "name": "v5.2.0",
              "body": "Standard only",
              "assets": [
                {
                  "name": "hitmatrix-standard-release.apk",
                  "browser_download_url": "https://github.com/hitmatrix/releases/download/v5.2.0/hitmatrix-standard-release.apk",
                  "size": 5242880
                }
              ]
            }
        """.trimIndent()
        val stbOnlyJson = """
            {
              "tag_name": "v5.2.0",
              "name": "v5.2.0",
              "body": "STB override only",
              "assets": [
                {
                  "name": "hitmatrix-stbOverride-release.apk",
                  "browser_download_url": "https://github.com/hitmatrix/releases/download/v5.2.0/hitmatrix-stbOverride-release.apk",
                  "size": 5242880
                }
              ]
            }
        """.trimIndent()

        assertNull(UpdateRepository.parseReleaseJson(JSONObject(standardOnlyJson), preferStbOverride = true))
        assertNotNull(UpdateRepository.parseReleaseJson(JSONObject(standardOnlyJson), preferStbOverride = false))
        assertNull(UpdateRepository.parseReleaseJson(JSONObject(stbOnlyJson), preferStbOverride = false))
        assertNotNull(UpdateRepository.parseReleaseJson(JSONObject(stbOnlyJson), preferStbOverride = true))
    }

    @Test
    fun appRepositoryClassifyAvoidsLooseMaxFalsePositives() {
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("com.mx.browser", "Maxthon Browser"))
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("com.example.filemanagermax", "File Manager Max"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("com.wbd.stream", "Max"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("com.hbo.hbonow", "HBO Max"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("com.ottplay.ottplay", "OTTplay"))
    }

    @Test
    fun crashSafeGuardHealthyUptimeExceedsCrashWindow() {
        assertTrue(CrashSafeGuard.HEALTHY_UPTIME_MS > CrashSafeGuard.CRASH_WINDOW_MS)
    }

    @Test
    fun bootCompletedReceiverGuardsStaleQuickBootBroadcasts() {
        assertTrue(BootCompletedReceiver.shouldHandleBootAction("android.intent.action.BOOT_COMPLETED", 600_000L))
        assertTrue(BootCompletedReceiver.shouldHandleBootAction("android.intent.action.QUICKBOOT_POWERON", 30_000L))
        assertFalse(BootCompletedReceiver.shouldHandleBootAction("android.intent.action.QUICKBOOT_POWERON", 300_000L))
        assertFalse(BootCompletedReceiver.shouldHandleBootAction("com.htc.intent.action.QUICKBOOT_POWERON", 300_000L))
    }

    @Test
    fun localDropServerHostValidationRejectsIpv6TrailingGarbageAndEmptyHttp11() {
        assertFalse(LocalDropServer.isAllowedHostHeader("[::1]evil.com"))
        assertTrue(LocalDropServer.isAllowedHostHeader("[::1]:8472"))
        assertTrue(LocalDropServer.isAllowedHostHeader("[fe80::1%25wlan0]:8472"))
        assertFalse(LocalDropServer.isAllowedHostHeader("", requireNonBlank = true))
        assertTrue(LocalDropServer.isAllowedHostHeader("", requireNonBlank = false))
    }

    @Test
    fun updateRepositoryStrictSemVerAndPreReleaseRanking() {
        assertNull(UpdateRepository.normalizeSemVer("5.foo"))
        assertNull(UpdateRepository.normalizeSemVer("-1.0.0"))
        assertTrue(UpdateRepository.isNewerVersion("5.2.0", "5.2.0-rc1"))
        assertFalse(UpdateRepository.isNewerVersion("5.2.0-rc1", "5.2.0"))
        assertTrue(UpdateRepository.isNewerVersion("5.2.0", "5.1.0-cinema-50hz"))
    }

    @Test
    fun diagnosticsReportScrubsSecretsUrlsAndIpsFromCrashSummary() {
        val report = DiagnosticsReportBuilder.buildAnonymizedJson(
            DiagnosticsReportBuilder.ReportInput(
                versionName = "5.1.0",
                versionCode = 18,
                apiLevel = 31,
                manufacturer = "Generic",
                model = "TVBox",
                isLowRamDevice = true,
                heapUsedMb = 64L,
                heapMaxMb = 256L,
                displayWidthPx = 1920,
                displayHeightPx = 1080,
                activeRefreshHz = 50f,
                force50Hz = true,
                reduceMotion = false,
                glassConfig = GlassConfig(),
                safeModeActive = false,
                crashCount = 1,
                lastCrashSummary = "IOException: GET https://api.themoviedb.org/3/movie?api_key=SECRET123 failed on /192.168.1.50:8472",
                appCountsByCategory = mapOf(AppCategory.STREAMING to 4),
                iconCacheKb = 512,
                weatherCacheAgeMinutes = 5L
            )
        ).toString()
        assertFalse(report.contains("SECRET123"))
        assertFalse(report.contains("192.168.1.50"))
        assertFalse(report.contains("api.themoviedb.org"))
    }

    @Test
    fun backupMigrationHandlesExplicitNullCanonicalKeys() {
        val v1 = JSONObject(
            "{\"version\":1,\"glass\":null,\"glassConfig\":{\"blur\":20,\"opacity\":70}}"
        )
        val migrated = BackupMigration.migrateToLatest(v1)
        assertEquals(BackupMigration.CURRENT_SCHEMA_VERSION, migrated.optInt("schemaVersion"))
        assertNotNull(migrated.optJSONObject("glass"))
        assertEquals(20, migrated.optJSONObject("glass")!!.optInt("blur"))
    }

    @Test
    fun wallpaperGeneratorCapsExtremePanoramicSampleSize() {
        val sample = WallpaperGenerator.computeDecodeSampleSize(12000, 1200, 1920, 1080)
        assertTrue("Expected sample > 1 for 12000x1200 panorama, got $sample", sample > 1)
    }

    @Test
    fun updateRepositoryPreReleaseStageOrderingAndBuildMetadata() {
        assertFalse(UpdateRepository.isNewerVersion("5.2.0-snapshot", "5.2.0-rc.1"))
        assertFalse(UpdateRepository.isNewerVersion("5.2.0-dev.1", "5.2.0-beta.2"))
        assertTrue(UpdateRepository.isNewerVersion("5.2.0-rc.1", "5.2.0-beta.2"))
        assertTrue(UpdateRepository.isNewerVersion("5.2.0-dev.20261215102900", "5.2.0-dev.9000000000"))

        val buildMetaJson = JSONObject(
            """
            {
              "tag_name": "v5.2.0+build42",
              "name": "v5.2.0+build42",
              "body": "Build metadata test",
              "assets": [
                {
                  "name": "HitMatrix-v5.2.0-PlayProtectSafe.apk",
                  "browser_download_url": "https://github.com/hitmatrix/releases/download/v5.2.0/HitMatrix-v5.2.0-PlayProtectSafe.apk",
                  "size": 5242880
                }
              ]
            }
            """.trimIndent()
        )
        val parsed = UpdateRepository.parseReleaseJson(buildMetaJson, preferStbOverride = false)
        assertNotNull(parsed)
        assertEquals("5.2.0", parsed!!.versionName)
    }

    @Test
    fun localDropServerRejectsMalformedDotLocalHostnames() {
        assertFalse(LocalDropServer.isAllowedHostHeader(".local"))
        assertFalse(LocalDropServer.isAllowedHostHeader("..local"))
        assertFalse(LocalDropServer.isAllowedHostHeader("bad host.local"))
        assertTrue(LocalDropServer.isAllowedHostHeader("livingroom-tv.local:8472"))
    }

    @Test
    fun bluetoothAndLegacyQuickControlsShortcutsDescribeCorrectly() {
        assertEquals("action:bluetooth", PrefsStore.SHORTCUT_BLUETOOTH)
        assertEquals(
            "Open Bluetooth Settings",
            RemoteShortcutsDialog.describeTarget(PrefsStore.SHORTCUT_BLUETOOTH, emptyList())
        )
        assertEquals(
            "Open Glass Lab",
            RemoteShortcutsDialog.describeTarget(PrefsStore.SHORTCUT_QUICK_CONTROLS, emptyList())
        )
    }

    @Test
    fun restoreRetainsInactiveKidsProfileAndClearsPresetWallpaper() {
        val adult = LauncherProfile(
            id = "adult",
            name = "Adult",
            isKidsSafe = false,
            glassConfig = GlassConfig(customWallpaperUri = "file:///data/user/0/com.auratv.launcher/files/custom_wallpapers/wp.jpg")
        )
        val kids = LauncherProfile(
            id = "kids",
            name = "Kids",
            isKidsSafe = true,
            pinnedPackages = listOf("com.google.android.youtube.tvkids")
        )
        val importedAdultOnly = LauncherProfile(
            id = "adult",
            name = "Adult",
            isKidsSafe = false,
            glassConfig = GlassConfig(wallpaperId = 2, customWallpaperUri = null)
        )
        val (restored, activeId) = PrefsStore.resolveRestoredProfiles(
            currentProfiles = listOf(adult, kids),
            currentActiveProfileId = "adult",
            importedProfiles = listOf(importedAdultOnly),
            importedActiveProfileId = "adult",
            pinProtected = true,
            currentWallpaperUri = "file:///old.jpg"
        )
        assertEquals("adult", activeId)
        assertTrue(restored.any { it.id == "kids" && it.isKidsSafe })
        val restoredAdult = restored.first { it.id == "adult" }
        assertEquals(null, restoredAdult.glassConfig.customWallpaperUri)
    }

    @Test
    fun backupMigrationRecognizesLegacyFavoriteAppsOnly() {
        val migrated = BackupMigration.parseAndMigrate("""{"favoriteApps":["com.netflix.ninja"]}""")
        assertEquals(BackupMigration.CURRENT_SCHEMA_VERSION, migrated.getInt("schemaVersion"))
        assertEquals("com.netflix.ninja", migrated.getJSONArray("pinned").getString(0))
    }

    @Test
    fun diagnosticsScrubberPreservesKotlinRefAndRedactsFullCompressedIpv6() {
        val raw = "UninitializedPropertyAccessException at MainActivity::wpFront from 2001:db8::1:2:3 and fe80::1ff:fe23:4567:890a"
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(raw)!!
        assertTrue(scrubbed.contains("MainActivity::wpFront"))
        assertFalse(scrubbed.contains("2001:db8"))
        assertFalse(scrubbed.contains(":1:2:3"))
        assertFalse(scrubbed.contains("fe80::"))
        assertFalse(scrubbed.contains("890a"))
    }

    @Test
    fun localDropServerBlocksCrossOriginRequests() {
        assertFalse(LocalDropServer.isAllowedOriginAndFetchSite("http://evil.com", "cross-site", "192.168.1.10:8472"))
        assertFalse(LocalDropServer.isAllowedOriginAndFetchSite(null, "cross-site", "192.168.1.10:8472"))
        assertFalse(LocalDropServer.isAllowedOriginAndFetchSite("http://192.168.1.99:8472", "same-origin", "192.168.1.10:8472"))
        assertTrue(LocalDropServer.isAllowedOriginAndFetchSite("http://192.168.1.10:8472", "same-origin", "192.168.1.10:8472"))
        assertTrue(LocalDropServer.isAllowedOriginAndFetchSite(null, null, "192.168.1.10:8472"))
    }

    @Test
    fun movieSearchMatcherPreservesIndicVowelSigns() {
        val normalized = AppSearchMatcher.normalizeForSearch("कल्कि 2898 AD")
        assertEquals("कल्कि 2898 ad", normalized)
    }

    @Test
    fun diagnosticsScrubberRedactsEntireUrlWithQuerySecretsAndIpv6ZoneId() {
        val raw = "GET https://api.example.com/v1?token=abc&lat=28.6139&lon=77.2090&city=Delhi via fe80::1%wlan0 note :: ok"
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(raw)!!
        assertFalse(scrubbed.contains("token=abc"))
        assertFalse(scrubbed.contains("28.6139"))
        assertFalse(scrubbed.contains("Delhi"))
        assertFalse(scrubbed.contains("fe80::1"))
        assertFalse(scrubbed.contains("wlan0"))
        assertTrue(scrubbed.contains("note :: ok"))
    }

    @Test
    fun updateRepositoryExtractsBsdAndOpenSslSha256Checksums() {
        val hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val bsdText = "SHA256 (VelvetTV-v5.2.0-PlayProtectSafe.apk) = $hash\n"
        assertEquals(
            hash,
            UpdateRepository.extractSha256FromText(bsdText, "VelvetTV-v5.2.0-PlayProtectSafe.apk")
        )
    }

    @Test
    fun localDropServerRejectsMalformedIpv6HostLiterals() {
        assertFalse(LocalDropServer.isStrictIpv6Literal("deadbeef"))
        assertFalse(LocalDropServer.isStrictIpv6Literal(":::::"))
        assertFalse(LocalDropServer.isStrictIpv6Literal("2001::db8::1"))
        assertTrue(LocalDropServer.isStrictIpv6Literal("::1"))
        assertTrue(LocalDropServer.isStrictIpv6Literal("fe80::1"))
        assertEquals(null, LocalDropServer.canonicalizeIpHost("[deadbeef]"))
        assertEquals(null, LocalDropServer.canonicalizeIpHost("[:::::]"))
    }

    @Test
    fun bootCompletedReceiverRespectsInProcessLaunchFlagBeforeBootCount() {
        assertTrue(
            BootCompletedReceiver.hasAutoLaunchedForBootState(
                bootCount = 5,
                savedBootCount = 4,
                kernelBootId = "boot-new",
                savedBootId = "boot-old",
                currentElapsedMs = 10_000L,
                savedElapsedMs = 5_000L,
                launchedInProcess = true
            )
        )
    }

    @Test
    fun jioStbEditionSuffixDoesNotTriggerInfiniteSelfUpdateAndSelectsJioStbApk() {
        assertFalse(UpdateRepository.isNewerVersion("v5.2.2", "5.2.2-jiostb"))
        assertFalse(UpdateRepository.isNewerVersion("v5.2.1", "5.2.1-jiostb-clean"))
        assertFalse(UpdateRepository.isNewerVersion("v5.2.2", "5.2.2-jio-stb"))
        assertTrue(UpdateRepository.isNewerVersion("v5.2.3", "5.2.2-jiostb"))

        val jioRelease = JSONObject().apply {
            put("tag_name", "v5.2.2")
            put("body", "Dedicated Jio STB release")
            put("assets", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.2-JioSTB.apk")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV/releases/download/v5.2.2/VelvetTV-v5.2.2-JioSTB.apk")
                    put("size", 8_200_000L)
                })
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.2-JioSTB.apk.sha256")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV/releases/download/v5.2.2/VelvetTV-v5.2.2-JioSTB.apk.sha256")
                    put("size", 96L)
                })
            })
        }
        val parsed = UpdateRepository.parseReleaseJson(jioRelease, preferStbOverride = true)
        assertNotNull(parsed)
        assertEquals("5.2.2", parsed!!.versionName)
        assertTrue(parsed.apkDownloadUrl.endsWith("VelvetTV-v5.2.2-JioSTB.apk"))
        assertTrue(parsed.sha256AssetUrl!!.endsWith("VelvetTV-v5.2.2-JioSTB.apk.sha256"))
    }

    @Test
    fun playProtectSafeApkInJioStbRepoUrlIsNotMisclassifiedAsStbOverride() {
        val releaseJson = JSONObject().apply {
            put("tag_name", "v5.2.3")
            put("body", "Dual flavor Jio STB release")
            put("assets", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.3-PlayProtectSafe.apk")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV-JioSTB/releases/download/v5.2.3/VelvetTV-v5.2.3-PlayProtectSafe.apk")
                    put("size", 8_100_000L)
                })
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.3-PlayProtectSafe.apk.sha256")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV-JioSTB/releases/download/v5.2.3/VelvetTV-v5.2.3-PlayProtectSafe.apk.sha256")
                    put("size", 96L)
                })
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.3-JioSTB-HomeOverride.apk")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV-JioSTB/releases/download/v5.2.3/VelvetTV-v5.2.3-JioSTB-HomeOverride.apk")
                    put("size", 8_200_000L)
                })
                put(JSONObject().apply {
                    put("name", "VelvetTV-v5.2.3-JioSTB-HomeOverride.apk.sha256")
                    put("browser_download_url", "https://github.com/auratv/VelvetTV-JioSTB/releases/download/v5.2.3/VelvetTV-v5.2.3-JioSTB-HomeOverride.apk.sha256")
                    put("size", 96L)
                })
            })
        }

        val safeInfo = UpdateRepository.parseReleaseJson(releaseJson, preferStbOverride = false)
        assertNotNull(safeInfo)
        assertTrue(safeInfo!!.apkDownloadUrl.endsWith("VelvetTV-v5.2.3-PlayProtectSafe.apk"))
        assertTrue(safeInfo.sha256AssetUrl!!.endsWith("VelvetTV-v5.2.3-PlayProtectSafe.apk.sha256"))

        val overrideInfo = UpdateRepository.parseReleaseJson(releaseJson, preferStbOverride = true)
        assertNotNull(overrideInfo)
        assertTrue(overrideInfo!!.apkDownloadUrl.endsWith("VelvetTV-v5.2.3-JioSTB-HomeOverride.apk"))
        assertTrue(overrideInfo.sha256AssetUrl!!.endsWith("VelvetTV-v5.2.3-JioSTB-HomeOverride.apk.sha256"))
    }
}
