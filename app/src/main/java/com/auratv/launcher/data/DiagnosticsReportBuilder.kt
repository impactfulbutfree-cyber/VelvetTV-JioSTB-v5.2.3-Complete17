package com.auratv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import com.auratv.launcher.BuildConfig
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.ui.TvDisplayMotion
import org.json.JSONObject

/**
 * Generates strictly anonymized diagnostic bundles for troubleshooting TV / STB issues.
 * Deliberately excludes Wi-Fi Drop PINs, Parental PIN hashes, LAN IPs,
 * city names/coordinates, and installed package lists.
 */
object DiagnosticsReportBuilder {

    private val JSON_QUOTED_SECRET_REGEX = Regex(
        """(?i)("(?:(?:parental|session|access|refresh|client|server|bearer|drop|aura|x-aura|x-drop|x-api)[_-]?)?(?:api_?key|pin|token|password|secret|auth|authorization|cookie)(?:[_-]?(?:hash|code|key|value|salt|token|secret))?"\s*:\s*)"[^"\\]*(?:\\.[^"\\]*)*""""
    )
    private val EMAIL_REGEX = Regex(
        """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"""
    )
    private val JSON_UNQUOTED_SECRET_REGEX = Regex(
        """(?i)("(?:(?:parental|session|access|refresh|client|server|bearer|drop|aura|x-aura|x-drop|x-api)[_-]?)?(?:api_?key|pin|token|password|secret|auth)(?:[_-]?(?:hash|code|key|value|salt|token|secret))?"\s*:\s*)[^"\s,}\]]+"""
    )
    private val PBKDF2_HASH_REGEX = Regex(
        """(?i)\bv2:[0-9a-f]{32}:[0-9a-f]{64}\b"""
    )
    private val QUERY_SECRET_REGEX = Regex(
        """(?i)\b((?:(?:parental|session|access|refresh|client|server|bearer|drop|aura|x-aura|x-drop|x-api)[_-]?)?(?:api_?key|pin|token|password|secret|auth)(?:[_-]?(?:hash|code|key|value|salt|token|secret))?)\s*[:=]\s*[^\s&;,)'"]+"""
    )
    private val BEARER_SECRET_REGEX = Regex(
        """(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]+"""
    )
    private val COOKIE_HEADER_REGEX = Regex(
        """(?i)\b(Set-Cookie|Cookie)\s*:\s*[^\r\n)]+"""
    )
    private val HEADER_SECRET_REGEX = Regex(
        """(?i)\b(X-Aura-Pin|X-Drop-Pin|X-Api-Key|Authorization)\s*[:=]\s*[^\r\n;,)]+"""
    )
    private val MAC_REGEX = Regex(
        """\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b"""
    )
    private val URL_REGEX = Regex(
        """(?i)\b(?:https?|ftp|file|content|wol)://[^\s'"<>)]+"""
    )
    private val IPV4_REGEX = Regex(
        """\b(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?::\d{1,5})?\b"""
    )
    private val IPV6_BRACKETED_REGEX = Regex(
        """\[[0-9a-fA-F:]+(?:%[0-9a-zA-Z._-]+)?\](?::\d{1,5})?"""
    )
    private val IPV6_UNBRACKETED_REGEX = Regex(
        """(?<![0-9a-fA-F:])(?:(?:[0-9a-fA-F]{1,4}:){4,7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}:){1,6}:(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)?|::[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4})*)(?:%[0-9a-zA-Z._-]+)?(?![0-9a-fA-F:A-Za-z_])"""
    )
    private val QUOTED_LOCAL_PATH_REGEX = Regex(
        """(['"])/(?:[^'"\r\n/]+/)+[^'"\r\n/]+\1"""
    )
    private val LOCAL_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_.:])/(?:[A-Za-z0-9._-]+(?: [A-Za-z0-9._-]+)*/)+[A-Za-z0-9._-]+(?:(?: [A-Za-z0-9_-]+){1,4}\.[A-Za-z0-9]{1,6})?"""
    )

    internal fun scrubCrashSummary(raw: String?): String? {
        if (raw == null) return null
        return raw
            .replace(URL_REGEX, "<redacted-url>")
            .replace(PBKDF2_HASH_REGEX, "<redacted-hash>")
            .replace(JSON_QUOTED_SECRET_REGEX, "\$1\"<redacted>\"")
            .replace(JSON_UNQUOTED_SECRET_REGEX, "\$1\"<redacted>\"")
            .replace(COOKIE_HEADER_REGEX, "\$1: <redacted>")
            .replace(HEADER_SECRET_REGEX, "\$1: <redacted>")
            .replace(BEARER_SECRET_REGEX, "\$1 <redacted>")
            .replace(QUERY_SECRET_REGEX, "\$1=<redacted>")
            .replace(MAC_REGEX, "<redacted-mac>")
            .replace(IPV4_REGEX, "<redacted-ip>")
            .replace(IPV6_BRACKETED_REGEX, "<redacted-ip>")
            .replace(IPV6_UNBRACKETED_REGEX, "<redacted-ip>")
            .replace(QUOTED_LOCAL_PATH_REGEX, "\$1<redacted-path>\$1")
            .replace(LOCAL_PATH_REGEX, "<redacted-path>")
            .replace(EMAIL_REGEX, "<redacted-email>")
    }

    data class ReportInput(
        val versionName: String,
        val versionCode: Int,
        val apiLevel: Int,
        val manufacturer: String,
        val model: String,
        val isLowRamDevice: Boolean,
        val heapUsedMb: Long,
        val heapMaxMb: Long,
        val displayWidthPx: Int,
        val displayHeightPx: Int,
        val activeRefreshHz: Float,
        val force50Hz: Boolean,
        val reduceMotion: Boolean,
        val glassConfig: GlassConfig,
        val safeModeActive: Boolean,
        val crashCount: Int,
        val lastCrashSummary: String?,
        val appCountsByCategory: Map<AppCategory, Int>,
        val iconCacheKb: Int,
        val weatherCacheAgeMinutes: Long?
    )

    fun captureFromDevice(
        context: Context,
        store: PrefsStore,
        appCountsByCategory: Map<AppCategory, Int>,
        iconCacheKb: Int,
        displayWidthPx: Int,
        displayHeightPx: Int
    ): ReportInput {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val maxMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
        val now = System.currentTimeMillis()
        val weatherTs = store.loadCachedTempTimestamp()
        return ReportInput(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            apiLevel = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            isLowRamDevice = am?.isLowRamDevice == true,
            heapUsedMb = usedMb,
            heapMaxMb = maxMb,
            displayWidthPx = displayWidthPx,
            displayHeightPx = displayHeightPx,
            activeRefreshHz = TvDisplayMotion.activeRefreshHz,
            force50Hz = store.isForce50HzEnabled(),
            reduceMotion = store.isReduceMotionEnabled(),
            glassConfig = store.loadGlassConfig(),
            safeModeActive = CrashSafeGuard.isSafeModeActive(appCtx),
            crashCount = CrashSafeGuard.getCrashCount(appCtx),
            lastCrashSummary = CrashSafeGuard.getLastCrashSummary(appCtx),
            appCountsByCategory = appCountsByCategory,
            iconCacheKb = iconCacheKb,
            weatherCacheAgeMinutes = if (weatherTs > 0L && now >= weatherTs) (now - weatherTs) / 60_000L else null
        )
    }

    fun buildAnonymizedJson(input: ReportInput): JSONObject {
        val redactedWallpaper = if (!input.glassConfig.customWallpaperUri.isNullOrBlank()) "<custom>" else "none"
        val safeGlass = input.glassConfig.toJson().apply {
            put("customWallpaperUri", redactedWallpaper)
        }
        val streamingCount = input.appCountsByCategory[AppCategory.STREAMING] ?: 0
        val gamesCount = input.appCountsByCategory[AppCategory.GAMES] ?: 0
        val toolsCount = input.appCountsByCategory[AppCategory.TOOLS] ?: 0
        val categoryCounts = JSONObject().apply {
            put("streaming", streamingCount)
            put("games", gamesCount)
            put("tools", toolsCount)
            put("total", streamingCount + gamesCount + toolsCount)
        }
        return JSONObject().apply {
            put("schema", "auratv-diagnostics-v1")
            put("app", JSONObject().apply {
                put("versionName", input.versionName)
                put("versionCode", input.versionCode)
            })
            put("device", JSONObject().apply {
                put("apiLevel", input.apiLevel)
                put("manufacturer", input.manufacturer)
                put("model", input.model)
                put("isLowRamDevice", input.isLowRamDevice)
            })
            put("memory", JSONObject().apply {
                put("heapUsedMb", input.heapUsedMb)
                put("heapMaxMb", input.heapMaxMb)
                put("iconCacheKb", input.iconCacheKb.coerceAtLeast(0))
            })
            put("display", JSONObject().apply {
                put("widthPx", input.displayWidthPx)
                put("heightPx", input.displayHeightPx)
                put("activeRefreshHz", input.activeRefreshHz.takeIf { it.isFinite() }?.toDouble() ?: 0.0)
                put("force50Hz", input.force50Hz)
                put("reduceMotion", input.reduceMotion)
            })
            put("glass", safeGlass)
            put("health", JSONObject().apply {
                put("safeModeActive", input.safeModeActive)
                put("crashCount", input.crashCount)
                put("lastCrashSummary", scrubCrashSummary(input.lastCrashSummary) ?: JSONObject.NULL)
            })
            put("caches", JSONObject().apply {
                put("weatherAgeMinutes", input.weatherCacheAgeMinutes ?: JSONObject.NULL)
            })
            put("appCounts", categoryCounts)
        }
    }

    fun buildAnonymizedText(input: ReportInput): String = buildAnonymizedJson(input).toString(2)
}
