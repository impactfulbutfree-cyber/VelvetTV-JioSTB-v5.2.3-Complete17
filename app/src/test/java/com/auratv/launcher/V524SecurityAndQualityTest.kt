package com.auratv.launcher

import com.auratv.launcher.data.BackupMigration
import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.data.LocalDropPortalHtml
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.UpdateRepository
import com.auratv.launcher.data.WeatherRepository
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.ui.BrandBannerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security, architecture, and regression tests verifying v5.2.4 hardening fixes.
 */
class V524SecurityAndQualityTest {

    @Test
    fun customShortcutTileBlocksDangerousDeepLinkSchemesEvenWithTargetPackage() {
        val dangerous = listOf(
            "intent://scan/#Intent;scheme=zxing;end",
            "android-app://com.android.settings",
            "package:com.auratv.launcher",
            "tel:+911234567890",
            "sms:+911234567890",
            "smsto:+911234567890",
            "mailto:test@example.com",
            "market://details?id=com.example.app"
        )
        for (uri in dangerous) {
            assertFalse("Expected blocked scheme for $uri", CustomShortcutTile.isAllowedUri(uri, "com.android.chrome"))
            assertFalse("Expected blocked scheme for $uri (null pkg)", CustomShortcutTile.isAllowedUri(uri, null))
        }
        assertTrue(CustomShortcutTile.isAllowedUri("https://www.youtube.com/tv", "com.google.android.youtube.tv"))
        assertTrue(CustomShortcutTile.isAllowedUri("vnd.youtube:dQw4w9WgXcQ", "com.google.android.youtube.tv"))
        assertTrue(CustomShortcutTile.isAllowedUri("nflx://www.netflix.com/title/12345", "com.netflix.ninja"))
        assertTrue(CustomShortcutTile.isAllowedUri("stremio://detail/movie/tt1234567", "com.stremio.one"))
    }

    @Test
    fun weatherRepositoryAllowsOnlyHttpsAllowlistedHostsWithDefaultPort() {
        assertTrue(WeatherRepository.isAllowedWeatherUrl("https://api.open-meteo.com/v1/forecast?latitude=28.6&longitude=77.2"))
        assertTrue(WeatherRepository.isAllowedWeatherUrl("https://geocoding-api.open-meteo.com/v1/search?name=Delhi"))
        assertTrue(WeatherRepository.isAllowedWeatherUrl("https://ipwho.is/"))
        assertTrue(WeatherRepository.isAllowedWeatherUrl("https://get.geojs.io/v1/ip/geo.json"))
        assertTrue(WeatherRepository.isAllowedWeatherUrl("https://ipapi.co/json/"))

        assertFalse(WeatherRepository.isAllowedWeatherUrl("http://api.open-meteo.com/v1/forecast"))
        assertFalse(WeatherRepository.isAllowedWeatherUrl("https://192.168.1.1/admin"))
        assertFalse(WeatherRepository.isAllowedWeatherUrl("https://127.0.0.1/status"))
        assertFalse(WeatherRepository.isAllowedWeatherUrl("https://evil.example.com/"))
        assertFalse(WeatherRepository.isAllowedWeatherUrl("https://api.open-meteo.com:8443/v1/forecast"))
        assertFalse(WeatherRepository.isAllowedWeatherUrl("https://user:pass@api.open-meteo.com/v1/forecast"))
    }

    @Test
    fun updateRepositoryRejectsNonDefaultPortsAndUserInfo() {
        assertTrue(UpdateRepository.isTrustedApiHost("https://api.github.com/repos/owner/VelvetTV/releases/latest"))
        assertTrue(UpdateRepository.isTrustedReleaseHost("https://github.com/owner/VelvetTV/releases/download/v5.2.4/app.apk"))
        assertTrue(UpdateRepository.isTrustedReleaseHost("https://objects.githubusercontent.com/github-production-release-asset/123"))

        assertFalse(UpdateRepository.isTrustedApiHost("https://api.github.com:8443/repos/owner/VelvetTV/releases/latest"))
        assertFalse(UpdateRepository.isTrustedApiHost("https://user:pass@api.github.com/repos/owner/VelvetTV/releases/latest"))
        assertFalse(UpdateRepository.isTrustedReleaseHost("https://github.com:8080/owner/VelvetTV/releases/download/v5.2.4/app.apk"))
        assertFalse(UpdateRepository.isTrustedReleaseHost("https://attacker@github.com/owner/VelvetTV/releases/download/v5.2.4/app.apk"))
    }

    @Test
    fun localDropHostHeaderRestrictsLoopbackToLoopbackClients() {
        assertTrue(LocalDropServer.isAllowedHostHeader("localhost:8472", expectedHost = "192.168.1.25", expectedPort = 8472, isLoopbackClient = true))
        assertTrue(LocalDropServer.isAllowedHostHeader("127.0.0.1:8472", expectedHost = "192.168.1.25", expectedPort = 8472, isLoopbackClient = true))
        assertFalse(LocalDropServer.isAllowedHostHeader("localhost:8472", expectedHost = "192.168.1.25", expectedPort = 8472, isLoopbackClient = false))
        assertFalse(LocalDropServer.isAllowedHostHeader("127.0.0.1:8472", expectedHost = "192.168.1.25", expectedPort = 8472, isLoopbackClient = false))
        assertTrue(LocalDropServer.isAllowedHostHeader("192.168.1.25:8472", expectedHost = "192.168.1.25", expectedPort = 8472, isLoopbackClient = false))
    }

    @Test
    fun localDropPortalHtmlEmitsCspNonceNoInnerHtmlAndMobileSafeDesign() {
        val nonce = "AbCdEf1234567890"
        val html = LocalDropPortalHtml.buildHtml(nonce)
        assertTrue(html.contains("<style nonce=\"$nonce\">"))
        assertTrue(html.contains("<script nonce=\"$nonce\">"))
        assertFalse("Portal HTML must never use innerHTML", html.contains("innerHTML"))
        assertFalse("Portal HTML must not encourage storing Wi-Fi passwords in cleartext notes", html.contains("Wi-Fi guest password"))
        assertTrue("Portal inputs must use 16px to prevent iOS Safari zoom", html.contains("font-size: 16px"))
        assertTrue("Portal preview must enforce 16:9 TV framing", html.contains("aspect-ratio: 16 / 9"))
    }

    @Test
    fun backupMigrationSynthesizesDefaultGlassForPartialV1Backups() {
        val partialV1 = """{"pinned": ["com.netflix.ninja", "com.google.android.youtube.tv"]}"""
        val migrated = BackupMigration.parseAndMigrate(partialV1)
        assertEquals(BackupMigration.CURRENT_SCHEMA_VERSION, migrated.optInt("schemaVersion"))
        assertNotNull("Partial v1 backup must synthesize default glass config", migrated.optJSONObject("glass"))
    }

    @Test
    fun diagnosticsScrubsJsonSecretsCookiesAndPbkdf2Hashes() {
        val raw = """
            Failed request with {"pin": "654321", "token": "secretTok99"}
            Cookie: session=abc123def456
            Hash: v2:0123456789abcdef0123456789abcdef:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
        """.trimIndent()
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(raw) ?: ""
        assertFalse(scrubbed.contains("654321"))
        assertFalse(scrubbed.contains("secretTok99"))
        assertFalse(scrubbed.contains("abc123def456"))
        assertFalse(scrubbed.contains("0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun brandBannerKeyDetectionMemoizationIsDeterministic() {
        val first = BrandBannerFactory.detectBrandKey("com.netflix.ninja", "Netflix")
        val second = BrandBannerFactory.detectBrandKey("com.netflix.ninja", "Netflix")
        assertEquals("netflix", first)
        assertEquals(first, second)
        assertEquals(null, BrandBannerFactory.detectBrandKey("com.unknown.randomapp.xyz", "Random Tool"))
    }
}
