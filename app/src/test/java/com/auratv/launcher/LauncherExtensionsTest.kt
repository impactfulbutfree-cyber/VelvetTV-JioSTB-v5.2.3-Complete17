package com.auratv.launcher

import android.view.KeyEvent
import com.auratv.launcher.data.AppRepository
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.data.UpdateRepository
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.FocusGlowMode
import com.auratv.launcher.model.RemoteShortcutSlot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherExtensionsTest {

    @Test
    fun classifyAppMapsStreamingGamesAndTools() {
        assertEquals(AppCategory.GAMES, AppRepository.classifyApp("com.jio.jiogames", "JioGames"))
        assertEquals(AppCategory.GAMES, AppRepository.classifyApp("com.retroarch", "RetroArch"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("com.netflix.ninja", "Netflix"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("in.startv.hotstar", "JioHotstar"))
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("org.localsend.localsend_app", "LocalSend"))
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("com.android.tv.settings", "Settings"))
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("com.jio.web", "JioSphere"))
        assertEquals(AppCategory.TOOLS, AppRepository.classifyApp("com.jio.stb.store", "JioStore"))
        assertEquals(AppCategory.STREAMING, AppRepository.classifyApp("com.jio.media.stb.ondemand", "JioCinema"))
    }

    @Test
    fun crashSafeGuardTriggersOnTwoConsecutiveStartupCrashes() {
        assertFalse(CrashSafeGuard.shouldTriggerSafeMode(0, 0L, 20_000L))
        assertFalse(CrashSafeGuard.shouldTriggerSafeMode(1, 10_000L, 20_000L))
        assertTrue(CrashSafeGuard.shouldTriggerSafeMode(2, 10_000L, 20_000L))
        assertFalse(
            CrashSafeGuard.shouldTriggerSafeMode(
                2,
                10_000L,
                10_000L + CrashSafeGuard.SAFE_MODE_LOOKBACK_MS + 1_000L
            )
        )

        val safe = CrashSafeGuard.safeModeConfig()
        assertTrue(safe.reduceBlur)
        assertEquals(FocusGlowMode.NONE, safe.focusGlow)
        assertEquals(9, safe.wallpaperId)
        assertNull(safe.customWallpaperUri)
    }

    @Test
    fun updateRepositorySemVerAndReleaseParsing() {
        assertEquals(Triple(5, 0, 1), UpdateRepository.normalizeSemVer("v5.0.1"))
        assertEquals(Triple(5, 0, 0), UpdateRepository.normalizeSemVer("5.0.0-cinema-ultimate"))
        assertTrue(UpdateRepository.isNewerVersion("v5.0.1", "5.0.0-cinema-ultimate"))
        assertTrue(UpdateRepository.isNewerVersion("v5.1.0", "5.0.0-cinema-ultimate"))
        assertFalse(UpdateRepository.isNewerVersion("v5.0.0", "5.0.0-cinema-ultimate"))
        assertFalse(UpdateRepository.isNewerVersion("v4.5.1", "5.0.0-cinema-ultimate"))

        assertTrue(UpdateRepository.isTrustedReleaseHost("https://github.com/auratv/AuraTVLauncher/releases/download/v5.0.1/app.apk"))
        assertTrue(UpdateRepository.isTrustedReleaseHost("https://objects.githubusercontent.com/github-production-release-asset/app.apk"))
        assertFalse(UpdateRepository.isTrustedReleaseHost("http://github.com/auratv/app.apk"))
        assertFalse(UpdateRepository.isTrustedReleaseHost("https://evil-mirror.example.com/app.apk"))

        val releaseJson = JSONObject().apply {
            put("tag_name", "v5.0.1")
            put("body", "- Unified Cinema Ultimate build\n- Bug fixes")
            put("assets", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "untrusted.apk")
                    put("browser_download_url", "https://example.com/untrusted.apk")
                    put("size", 128L)
                })
                put(JSONObject().apply {
                    put("name", "AuraTVLauncher-5.0.1-release.apk")
                    put("browser_download_url", "https://github.com/auratv/AuraTVLauncher/releases/download/v5.0.1/app-release.apk")
                    put("size", 9_500_000L)
                })
            })
        }
        val info = UpdateRepository.parseReleaseJson(releaseJson)
        assertNotNull(info)
        assertEquals("v5.0.1", info!!.tagName)
        assertEquals("5.0.1", info.versionName)
        assertEquals(9_500_000L, info.apkSizeBytes)
        assertTrue(info.apkDownloadUrl.startsWith("https://github.com/"))
        assertTrue(info.apkDownloadUrl.endsWith(".apk"))

        val validApkHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        val htmlErrorHeader = "<!DO".toByteArray(Charsets.US_ASCII)
        assertTrue(UpdateRepository.hasValidApkMagic(validApkHeader))
        assertFalse(UpdateRepository.hasValidApkMagic(htmlErrorHeader))
        assertFalse(UpdateRepository.hasValidApkMagic(byteArrayOf(0x50, 0x4B)))
    }

    @Test
    fun localDropServerValidatesImageMagicPinAndSanitizesPackages() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val webp = "RIFF0000WEBP".toByteArray(Charsets.US_ASCII)
        val bad = "<html><body>bad</body></html>".toByteArray(Charsets.US_ASCII)

        assertTrue(LocalDropServer.hasValidImageMagic(jpeg))
        assertTrue(LocalDropServer.hasValidImageMagic(png))
        assertTrue(LocalDropServer.hasValidImageMagic(webp))
        assertFalse(LocalDropServer.hasValidImageMagic(bad))

        val pin = LocalDropServer.generateSessionPin()
        assertEquals(4, pin.length)
        assertTrue(pin.all { it.isDigit() })
        assertTrue(LocalDropServer.isPinValid(pin, pin))
        assertFalse(LocalDropServer.isPinValid("0000", "9999"))
        assertFalse(LocalDropServer.isPinValid("", pin))

        assertEquals("com.netflix.ninja", LocalDropServer.sanitizePackageName(" com.netflix.ninja "))
        assertEquals("com.bad__pkg", LocalDropServer.sanitizePackageName("../com.bad//pkg"))
        assertEquals("", LocalDropServer.sanitizePackageName(".."))
        assertEquals("", LocalDropServer.sanitizePackageName("../../.."))

        val now = 1_000_000L
        assertEquals(0L, LocalDropServer.computeNextPinLockout(LocalDropServer.MAX_PIN_ATTEMPTS - 1, now))
        val lockoutUntil = LocalDropServer.computeNextPinLockout(LocalDropServer.MAX_PIN_ATTEMPTS, now)
        assertEquals(now + LocalDropServer.PIN_LOCKOUT_MS, lockoutUntil)
        assertTrue(LocalDropServer.isPinLockedOut(now + 1_000L, lockoutUntil))
        assertFalse(LocalDropServer.isPinLockedOut(lockoutUntil, lockoutUntil))
    }

    @Test
    fun remoteShortcutSlotsMapColorKeysAndDefaults() {
        assertEquals(PrefsStore.SHORTCUT_GLASS_LAB, PrefsStore.defaultShortcutFor(RemoteShortcutSlot.BLUE))
        assertEquals(PrefsStore.SHORTCUT_ALL_APPS, PrefsStore.defaultShortcutFor(RemoteShortcutSlot.YELLOW))
        assertEquals(PrefsStore.SHORTCUT_SEARCH, PrefsStore.defaultShortcutFor(RemoteShortcutSlot.RED))
        assertEquals(PrefsStore.SHORTCUT_ZEN_MODE, PrefsStore.defaultShortcutFor(RemoteShortcutSlot.GREEN))
        assertEquals(RemoteShortcutSlot.BLUE, RemoteShortcutSlot.fromKeyCode(KeyEvent.KEYCODE_PROG_BLUE))
        assertNull(RemoteShortcutSlot.fromKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
    }
}
