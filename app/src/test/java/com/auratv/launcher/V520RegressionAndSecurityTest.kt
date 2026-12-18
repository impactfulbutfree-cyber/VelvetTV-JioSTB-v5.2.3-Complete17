package com.auratv.launcher

import android.content.Intent
import com.auratv.launcher.data.BackupMigration
import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.data.UpdateRepository
import com.auratv.launcher.glass.ThermalGuard
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.DockSnapshotItem
import com.auratv.launcher.model.LauncherProfile
import com.auratv.launcher.ui.AuraSoundFeedback
import com.auratv.launcher.ui.OverscanGuideOverlayView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive v5.2.0 security, reliability, and feature-contract regression suite.
 */
class V520RegressionAndSecurityTest {

    @Test
    fun localDropPinAndHostHeaderAndOriginHardening() {
        val defaultPin = LocalDropServer.generateSessionPin()
        assertEquals(4, defaultPin.length)
        assertTrue(defaultPin.all { it.isDigit() })

        val sixDigitPin = LocalDropServer.generateSessionPin(6)
        assertEquals(6, sixDigitPin.length)
        assertTrue(sixDigitPin.all { it.isDigit() })

        assertTrue(LocalDropServer.isPinValid("482910", "482910"))
        assertFalse(LocalDropServer.isPinValid("482911", "482910"))
        assertFalse(LocalDropServer.isPinValid("", "482910"))

        // Backward-compatible default vs strict non-blank host check
        assertTrue(LocalDropServer.isAllowedHostHeader(""))
        assertFalse(LocalDropServer.isAllowedHostHeader("", requireNonBlank = true))
        assertTrue(LocalDropServer.isAllowedHostHeader("192.168.1.50:8472", requireNonBlank = true))
        assertFalse(LocalDropServer.isAllowedHostHeader("evil.example.com:8472", requireNonBlank = true))

        // Portal HTML must never embed installed app package names before authentication
        val sampleApps = listOf(
            AppItem("com.secret.privateapp", "Secret Private App", true, false, Intent())
        )
        val html = LocalDropServer.buildPortalHtml(sampleApps)
        assertFalse("Unauthenticated HTML must not leak package names", html.contains("com.secret.privateapp"))
        assertFalse("Unauthenticated HTML must not leak app labels", html.contains("Secret Private App"))
    }

    @Test
    fun diagnosticsReportScrubsSecretsAndTokens() {
        val raw = "Crash at https://api.themoviedb.org/3/movie?api_key=abcdef1234567890 Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig pin=482910"
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(raw).orEmpty()
        assertFalse("api_key value must be redacted", scrubbed.contains("abcdef1234567890"))
        assertFalse("Bearer JWT must be redacted", scrubbed.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse("PIN value must be redacted", scrubbed.contains("482910"))
    }

    @Test
    fun backupMigrationRejectsOversizedAndMalformedPayloads() {
        val oversized = " ".repeat(BackupMigration.MAX_BACKUP_BYTES + 16) + "{}"
        var threwSize = false
        try {
            BackupMigration.parseAndMigrate(oversized)
        } catch (_: IllegalArgumentException) {
            threwSize = true
        }
        assertTrue("Oversized payload must throw before trim()", threwSize)

        var threwArray = false
        try {
            BackupMigration.parseAndMigrate("[1,2,3]")
        } catch (_: IllegalArgumentException) {
            threwArray = true
        }
        assertTrue("Top-level JSON array must be rejected", threwArray)
    }

    @Test
    fun thermalGuardHysteresisPreventsRapidDowngradeFlapping() {
        try {
            ThermalGuard.applySimulatedStatusForTest(0)
            // Escalation to THROTTLED is immediate
            val escalated = ThermalGuard.applySimulatedStatusWithHysteresisForTest(3, nowMs = 1_000L)
            assertEquals(ThermalGuard.ThermalTier.THROTTLED, escalated)

            // Downgrade attempt after only 5 seconds must hold THROTTLED
            val held = ThermalGuard.applySimulatedStatusWithHysteresisForTest(0, nowMs = 6_000L)
            assertEquals(ThermalGuard.ThermalTier.THROTTLED, held)

            // After >= 25 seconds cool-down window, downgrade to NORMAL succeeds
            val cooled = ThermalGuard.applySimulatedStatusWithHysteresisForTest(0, nowMs = 30_000L)
            assertEquals(ThermalGuard.ThermalTier.NORMAL, cooled)

            // Fallback FrameJank(0) must never downgrade active hardware THROTTLED state
            ThermalGuard.applySimulatedStatusForTest(3)
            ThermalGuard.reportFrameJank(0)
            assertEquals(ThermalGuard.ThermalTier.THROTTLED, ThermalGuard.currentTier)
        } finally {
            ThermalGuard.applySimulatedStatusForTest(0)
        }
    }

    @Test
    fun updateRepositoryVersionAndSha256Verification() {
        assertFalse(UpdateRepository.isNewerVersion("v5.0.0", "5.0.0-cinema-ultimate"))
        assertTrue(UpdateRepository.isNewerVersion("v5.2.0", "5.1.0-cinema-50hz"))
        assertFalse(UpdateRepository.isNewerVersion("v5.2.0-beta.1", "5.2.0-cinema-50hz"))

        val bytes = "velvettv-v5.2.0-apk-payload".toByteArray(Charsets.UTF_8)
        val hex = UpdateRepository.computeSha256Hex(bytes)
        assertTrue(UpdateRepository.isValidSha256Hex(hex))
        assertEquals(hex, UpdateRepository.extractSha256FromText("$hex  VelvetTV-v5.2.0-PlayProtectSafe.apk", "VelvetTV-v5.2.0-PlayProtectSafe.apk"))
        assertEquals(hex, UpdateRepository.extractSha256FromText("$hex  VelvetTV-v5.2.4+23-PlayProtectSafe.apk", "VelvetTV-v5.2.4+23-PlayProtectSafe.apk"))
        assertEquals(hex, UpdateRepository.extractSha256FromText("$hex  VelvetTV-v5.2.4+23-PlayProtectSafe.apk", "VelvetTV-v5.2.4%2B23-PlayProtectSafe.apk"))

        // Repo/tag names containing 'jiostb' must not misclassify a generic/standard APK as stbOverride
        val releaseJson = org.json.JSONObject().apply {
            put("tag_name", "v5.2.4-jiostb")
            put("body", "Release notes")
            put("assets", org.json.JSONArray().apply {
                put(org.json.JSONObject().apply {
                    put("name", "VelvetTV-v5.2.4.apk")
                    put("browser_download_url", "https://github.com/example/VelvetTV-JioSTB/releases/download/v5.2.4-jiostb/VelvetTV-v5.2.4.apk")
                    put("size", 1024L)
                })
            })
        }
        val standardParsed = UpdateRepository.parseReleaseJson(releaseJson, preferStbOverride = false)
        assertNotNull("Standard flavor must accept generic APK even when repo/tag contains jiostb", standardParsed)
        assertEquals("https://github.com/example/VelvetTV-JioSTB/releases/download/v5.2.4-jiostb/VelvetTV-v5.2.4.apk", standardParsed?.apkDownloadUrl)
    }

    @Test
    fun localDropRejectsMalformedIpv6AndNonUlaPrefixes() {
        assertFalse(LocalDropServer.isAllowedHostHeader("[:::]:8472", requireNonBlank = true))
        assertFalse(LocalDropServer.isAllowedHostHeader("[::1::2]:8472", requireNonBlank = true))
        assertTrue(LocalDropServer.isAllowedHostHeader("[::1]:8472", requireNonBlank = true))
        assertTrue(LocalDropServer.isAllowedHostHeader("[fd12:3456:789a::1]:8472", requireNonBlank = true))
        // [fc::1] is 00fc::1 (not fc00::/7 ULA) — Origin check must reject it
        assertFalse(LocalDropServer.isAllowedOriginAndFetchSite(originHeader = "http://[fc::1]:8472", secFetchSiteHeader = "same-origin", hostHeader = null))
        assertTrue(LocalDropServer.isAllowedOriginAndFetchSite(originHeader = "http://[fd12:3456:789a::1]:8472", secFetchSiteHeader = "same-origin", hostHeader = null))
        assertTrue(LocalDropServer.isAllowedOriginAndFetchSite(originHeader = "http://[fe90::1]:8472", secFetchSiteHeader = "same-origin", hostHeader = null))
    }

    @Test
    fun kidsSafeFolderAndProfilePolicies() {
        val folder = AppFolder("f1", "Streaming", listOf("com.netflix.ninja", "com.kids.app"))
        val kidsVisible = folder.visiblePackages(
            hiddenPackages = emptySet(),
            lockedPackages = setOf("com.netflix.ninja"),
            isKidsSafe = true
        )
        assertEquals(listOf("com.kids.app"), kidsVisible)

        val kidsProfile = LauncherProfile(id = "kids", name = "Kids", isKidsSafe = true)
        assertTrue(LauncherProfile.requiresPinToSwitchAway(kidsProfile, "default", parentalPinEnabled = true))
        assertFalse(LauncherProfile.requiresPinToSwitchAway(kidsProfile, "kids", parentalPinEnabled = true))
        assertFalse(LauncherProfile.requiresPinToSwitchAway(kidsProfile, "default", parentalPinEnabled = false))
    }

    @Test
    fun overscanSafeAreaMetricsAndDockSnapshotAndUiSoundContracts() {
        val metrics = OverscanGuideOverlayView.computeSafeAreaMetrics(1920, 1080, 5)
        assertEquals(5, metrics.insetPercent)
        assertTrue(metrics.padX > 0)
        assertTrue(metrics.padY > 0)
        assertEquals(1920, metrics.safeWidth + metrics.padX * 2)
        assertEquals(1080, metrics.safeHeight + metrics.padY * 2)
        assertTrue(metrics.safeWidth in 1600..1800)
        assertTrue(metrics.safeHeight in 900..1020)

        val snap = listOf(
            DockSnapshotItem("com.netflix.ninja", "Netflix"),
            DockSnapshotItem("com.removed.app", "Removed"),
            DockSnapshotItem(
                packageName = "auratv.shortcut.plex_web",
                label = "Plex Web",
                intentAction = "android.intent.action.VIEW",
                intentData = "https://app.plex.tv"
            )
        )
        val reconciled = DockSnapshotItem.reconcileWithInstalled(snap, setOf("com.netflix.ninja"))
        assertEquals(2, reconciled.size)
        assertEquals("com.netflix.ninja", reconciled[0].packageName)
        assertEquals("auratv.shortcut.plex_web", reconciled[1].packageName)

        // Unsafe DockSnapshotItem intent action / URI scheme rejected on deserialization
        val maliciousSnap = org.json.JSONObject().apply {
            put("packageName", "auratv.shortcut.bad")
            put("label", "Bad")
            put("intentAction", "android.intent.action.VIEW")
            put("intentData", "file:///etc/hosts")
        }
        assertNull(DockSnapshotItem.fromJson(maliciousSnap))

        // PIN tiered lockout starts at 5 failed attempts (60s -> 120s -> 300s)
        assertEquals(0L, PrefsStore.computePinLockoutDurationMs(4))
        assertEquals(60_000L, PrefsStore.computePinLockoutDurationMs(5))
        assertEquals(120_000L, PrefsStore.computePinLockoutDurationMs(6))
        assertEquals(300_000L, PrefsStore.computePinLockoutDurationMs(7))

        // Synthesized WAV header integrity
        val wav = AuraSoundFeedback.synthesizePcmWavBytes(
            durationMs = 18,
            freqHz = 920.0,
            decayRate = 220.0,
            gain = 0.25
        )
        assertTrue(wav.size > 44)
        assertEquals('R'.code.toByte(), wav[0])
        assertEquals('I'.code.toByte(), wav[1])
        assertEquals('F'.code.toByte(), wav[2])
        assertEquals('F'.code.toByte(), wav[3])
    }
}
