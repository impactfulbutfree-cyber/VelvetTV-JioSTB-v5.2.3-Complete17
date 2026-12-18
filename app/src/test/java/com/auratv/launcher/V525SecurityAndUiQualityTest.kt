package com.auratv.launcher

import android.content.Intent
import com.auratv.launcher.controller.LauncherLocaleClock
import com.auratv.launcher.data.AppSearchMatcher
import com.auratv.launcher.data.BackupMigration
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.data.UnsupportedBackupSchemaException
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.LauncherProfile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Locale

class V525SecurityAndUiQualityTest {

    @Test
    fun backupMigrationRejectsDeeplyNestedJsonWithoutStackOverflow() {
        val depth = 64
        val nested = buildString {
            append("{\"schemaVersion\":2,\"pinned\":")
            repeat(depth) { append("[") }
            append("\"com.example.app\"")
            repeat(depth) { append("]") }
            append("}")
        }
        assertTrue(BackupMigration.exceedsMaxNestingDepth(nested))
        try {
            BackupMigration.parseAndMigrate(nested)
            fail("Expected deeply nested JSON to be rejected")
        } catch (e: UnsupportedBackupSchemaException) {
            assertTrue(e.message.orEmpty().contains("depth", ignoreCase = true))
        }
    }

    @Test
    fun backupDeserializationEnforcesCollectionAndPackageLengthBounds() {
        val hugePinned = JSONArray()
        val hugeOverrides = JSONObject()
        val longPkg = "com." + "a".repeat(220)
        for (i in 0 until 750) {
            val pkg = if (i == 0) longPkg else "com.example.app$i"
            hugePinned.put(pkg)
            hugeOverrides.put(pkg, "STREAMING")
        }
        val root = JSONObject().apply {
            put("schemaVersion", 2)
            put("glass", JSONObject())
            put("pinned", hugePinned)
            put("hidden", hugePinned)
            put("lockedPackages", hugePinned)
            put("appCategoryOverrides", hugeOverrides)
        }
        val parsed = PrefsStore.deserializeMigratedBackup(root)
        assertEquals(500, parsed.pinned?.size)
        assertEquals(500, parsed.hidden?.size)
        assertEquals(500, parsed.lockedPackages?.size)
        assertEquals(500, parsed.appCategoryOverrides?.size)
        assertTrue((parsed.pinned?.firstOrNull()?.length ?: 999) <= 128)
    }

    @Test
    fun appFolderAndProfileEnforcePackageListBounds() {
        val arr = JSONArray()
        for (i in 0 until 120) arr.put("com.example.pkg$i")
        val folder = AppFolder.fromJson(JSONObject().apply {
            put("id", "f1")
            put("name", "Streaming")
            put("packages", arr)
        })
        assertNotNull(folder)
        assertEquals(64, folder!!.packages.size)

        val largeArr = JSONArray()
        for (i in 0 until 620) largeArr.put("com.example.pkg$i")
        val profile = LauncherProfile.fromJson(JSONObject().apply {
            put("id", "p1")
            put("name", "Living Room")
            put("pinnedPackages", largeArr)
            put("hiddenPackages", largeArr)
        })
        assertNotNull(profile)
        assertEquals(500, profile!!.pinnedPackages.size)
        assertEquals(500, profile.hiddenPackages.size)
    }

    @Test
    fun localDropPortalSanitizesCspNonceAndIncludesTimeoutGuard() {
        val html = LocalDropServer.buildPortalHtml(
            apps = emptyList(),
            cspNonce = "abc123\" onclick=\"alert(1)"
        )
        assertFalse("Injected quote breakout must be stripped from CSP nonce", html.contains("\" onclick="))
        assertTrue("Sanitized nonce attribute should be safely quoted", html.contains("nonce=\"abc123onclick=alert1\""))
        assertTrue("Upload XHR should configure timeout", html.contains("xhr.timeout = 35000"))
        assertTrue("Narrow screen responsive tab rule should exist", html.contains("@media (max-width: 380px)"))
    }

    @Test
    fun diagnosticsScrubberRedactsEscapedQuoteSecretsAndEmails() {
        val raw = """{"token":"abc\"def\"ghi"} user=alice.tester@example.com"""
        val scrubbed = DiagnosticsReportBuilder.scrubCrashSummary(raw).orEmpty()
        assertFalse("Escaped-quote secret suffix leaked: $scrubbed", scrubbed.contains("def"))
        assertFalse("Escaped-quote secret tail leaked: $scrubbed", scrubbed.contains("ghi"))
        assertFalse("Email address leaked: $scrubbed", scrubbed.contains("alice.tester@example.com"))
        assertTrue(scrubbed.contains("<redacted-email>"))
    }

    @Test
    fun crashSafeGuardCapUtf8BytesRespectsByteBudgetAndSurrogates() {
        val text = "Hello 🚀🔥 World"
        val capped = CrashSafeGuard.capUtf8Bytes(text, 10)
        assertTrue(capped.toByteArray(Charsets.UTF_8).size <= 10)
        assertEquals("Hello 🚀", capped)
        assertEquals("", CrashSafeGuard.capUtf8Bytes(text, 0))
    }

    @Test
    fun appSearchMatcherGuardsNonPositiveLimitAndPrioritizesWordBoundary() {
        val apps = listOf(
            AppItem(packageName = "com.example.reprime", label = "Reprime Player", launchIntent = Intent(), isTvApp = true, hasBanner = false, category = AppCategory.TOOLS),
            AppItem(packageName = "com.amazon.prime", label = "Amazon Prime Video", launchIntent = Intent(), isTvApp = true, hasBanner = true, category = AppCategory.STREAMING)
        )
        assertTrue(AppSearchMatcher.rankApps(apps, "prime", limit = 0).isEmpty())
        assertTrue(AppSearchMatcher.rankApps(apps, "prime", limit = -5).isEmpty())
        val ranked = AppSearchMatcher.rankApps(apps, "prime", limit = 5)
        assertEquals(2, ranked.size)
        assertEquals("com.amazon.prime", ranked.first().packageName)
    }

    @Test
    fun localeClockDetectsIndicVsLatinScripts() {
        assertTrue(LauncherLocaleClock.isLatinScript(Locale.US))
        assertFalse(LauncherLocaleClock.isLatinScript(Locale("hi", "IN")))
        assertFalse(LauncherLocaleClock.isLatinScript(Locale("ta", "IN")))
    }
}
