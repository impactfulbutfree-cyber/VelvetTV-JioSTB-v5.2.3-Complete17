package com.auratv.launcher.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.auratv.launcher.model.FocusGlowMode
import com.auratv.launcher.model.GlassConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashSafeGuard {

    const val CRASH_WINDOW_MS = 15_000L
    const val SAFE_MODE_LOOKBACK_MS = 300_000L
    const val HEALTHY_UPTIME_MS = 20_000L
    const val MAX_SUMMARY_BYTES = 1024
    private const val MAX_TRACE_CHARS = 16 * 1024
    private const val PREFS_NAME = "auratv_prefs"
    private const val KEY_CRASH_COUNT = "boot_crash_count"
    private const val KEY_CRASH_TS = "boot_crash_ts"
    private const val KEY_CRASH_ELAPSED_MS = "boot_crash_elapsed_ms"
    private const val KEY_CRASH_BOOT_COUNT = "boot_crash_boot_count"
    private const val KEY_CRASH_BOOT_ID = "boot_crash_boot_id"
    private const val KEY_LAST_CRASH_SUMMARY = "last_crash_summary"
    private const val LAST_CRASH_FILE = "last_crash.txt"

    @Volatile
    private var installed = false

    private val crashRecorded = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var processStartMs: Long = 0L

    @Volatile
    private var processStartElapsedMs: Long = 0L

    @Volatile
    private var safeModeActive: Boolean = false

    @Volatile
    private var cachedBootCount: Int? = null

    @Volatile
    private var cachedKernelBootId: String? = null

    @Volatile
    private var kernelBootIdChecked: Boolean = false

    private fun currentMonotonicMs(fallbackWallMs: Long): Long {
        val elapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        return if (elapsed > 0L) elapsed else fallbackWallMs
    }

    private fun currentBootCount(context: Context): Int {
        cachedBootCount?.let { return it }
        val resolved = runCatching {
            Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        cachedBootCount = resolved
        return resolved
    }

    private fun currentKernelBootId(): String? {
        if (kernelBootIdChecked) return cachedKernelBootId
        val resolved = runCatching {
            val file = File("/proc/sys/kernel/random/boot_id")
            if (!file.canRead()) return@runCatching null
            file.readText().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
        cachedKernelBootId = resolved
        kernelBootIdChecked = true
        return resolved
    }

    private fun isWithinLookback(
        appContext: Context,
        prefs: SharedPreferences,
        nowMs: Long
    ): Boolean {
        val lastCrashTs = prefs.getLong(KEY_CRASH_TS, 0L)
        if (lastCrashTs <= 0L) return false
        val wallRecent = (nowMs - lastCrashTs) in 0L..SAFE_MODE_LOOKBACK_MS
        if (wallRecent) return true
        val bootCount = currentBootCount(appContext)
        val prevBootCount = prefs.getInt(KEY_CRASH_BOOT_COUNT, -1)
        val prevElapsed = prefs.getLong(KEY_CRASH_ELAPSED_MS, 0L)
        val nowElapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        val sameBoot = if (bootCount >= 0) {
            prevBootCount == bootCount
        } else {
            val kernelBootId = currentKernelBootId()
            val prevBootId = prefs.getString(KEY_CRASH_BOOT_ID, null)?.takeIf { it.isNotBlank() }
            !kernelBootId.isNullOrBlank() && kernelBootId == prevBootId
        }
        if (sameBoot && prevElapsed > 0L && nowElapsed >= prevElapsed) {
            return (nowElapsed - prevElapsed) <= SAFE_MODE_LOOKBACK_MS
        }
        return false
    }

    @Synchronized
    fun install(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val crashCount = prefs.getInt(KEY_CRASH_COUNT, 0)
        val lastCrashTs = prefs.getLong(KEY_CRASH_TS, 0L)
        if (!installed) {
            installed = true
            processStartMs = nowMs
            processStartElapsedMs = currentMonotonicMs(nowMs)
            previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                if (crashRecorded.compareAndSet(false, true)) {
                    recordCrash(appContext, prefs, thread, throwable, System.currentTimeMillis())
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
        }

        safeModeActive = crashCount >= 2 && (shouldTriggerSafeMode(crashCount, lastCrashTs, nowMs) || isWithinLookback(appContext, prefs, nowMs))
        return safeModeActive
    }

    fun safeModeConfig(): GlassConfig {
        return GlassConfig(
            reduceBlur = true,
            focusGlow = FocusGlowMode.NONE,
            wallpaperId = 9,
            customWallpaperUri = null
        )
    }

    fun isSafeModeActive(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val crashCount = prefs.getInt(KEY_CRASH_COUNT, 0)
        if (crashCount < 2) {
            safeModeActive = false
            return false
        }
        val lastCrashTs = prefs.getLong(KEY_CRASH_TS, 0L)
        val active = shouldTriggerSafeMode(crashCount, lastCrashTs, nowMs) || isWithinLookback(appContext, prefs, nowMs)
        if (!active) {
            safeModeActive = false
        }
        return active
    }

    fun getCrashCount(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_CRASH_COUNT, 0)

    fun getLastCrashTimestamp(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_CRASH_TS, 0L)

    fun getLastCrashSummary(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CRASH_SUMMARY, null)
            ?.takeIf { it.isNotBlank() }

    fun scheduleHealthyReset(context: Context, handler: Handler = Handler(Looper.getMainLooper())): Runnable {
        val appContext = context.applicationContext
        val runnable = Runnable { markHealthy(appContext) }
        handler.postDelayed(runnable, HEALTHY_UPTIME_MS)
        return runnable
    }

    fun markHealthy(context: Context) {
        safeModeActive = false
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(KEY_CRASH_COUNT, 0)
            .apply()
    }

    @SuppressLint("ApplySharedPref")
    fun resetCrashState(context: Context) {
        safeModeActive = false
        val appContext = context.applicationContext
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CRASH_COUNT, 0)
            .remove(KEY_CRASH_TS)
            .remove(KEY_CRASH_ELAPSED_MS)
            .remove(KEY_CRASH_BOOT_COUNT)
            .remove(KEY_CRASH_BOOT_ID)
            .remove(KEY_LAST_CRASH_SUMMARY)
            .commit()
        runCatching { File(appContext.filesDir, LAST_CRASH_FILE).delete() }
    }

    fun shouldTriggerSafeMode(crashCount: Int, lastCrashTs: Long, nowMs: Long): Boolean {
        if (crashCount < 2 || lastCrashTs <= 0L) return false
        val ageMs = nowMs - lastCrashTs
        return ageMs in 0L..SAFE_MODE_LOOKBACK_MS
    }

    fun formatCrashSummary(
        throwable: Throwable,
        crashTsMs: Long,
        maxBytes: Int = MAX_SUMMARY_BYTES
    ): String {
        val tsLabel = runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(crashTsMs))
        }.getOrDefault(crashTsMs.toString())
        val exName = throwable.javaClass.simpleName.ifBlank { throwable.javaClass.name }
        val msg = throwable.message?.replace('\n', ' ')?.trim()?.take(180).orEmpty()
        val frames = throwable.stackTrace.take(3).joinToString("\n") { frame ->
            "  at ${frame.className.substringAfterLast('.')}.${frame.methodName}(${frame.fileName ?: "?"}:${frame.lineNumber})"
        }
        val raw = buildString {
            append("[").append(tsLabel).append("] ").append(exName)
            if (msg.isNotEmpty()) append(": ").append(msg)
            if (frames.isNotEmpty()) {
                append('\n')
                append(frames)
            }
        }
        return capUtf8Bytes(raw, maxBytes)
    }

    internal fun capUtf8Bytes(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        var byteCount = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            val charCount = Character.charCount(cp)
            val cpBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (byteCount + cpBytes > maxBytes) {
                return text.substring(0, i)
            }
            byteCount += cpBytes
            i += charCount
        }
        return text
    }

    @SuppressLint("ApplySharedPref")
    private fun recordCrash(
        appContext: Context,
        prefs: SharedPreferences,
        thread: Thread,
        throwable: Throwable,
        crashTsMs: Long
    ) {
        try {
            val elapsedNowMs = currentMonotonicMs(crashTsMs)
            val withinStartupWindow = (elapsedNowMs - processStartElapsedMs) in 0L..CRASH_WINDOW_MS
            val prevRecent = isWithinLookback(appContext, prefs, crashTsMs)
            val prevCount = if (prevRecent) prefs.getInt(KEY_CRASH_COUNT, 0) else 0
            val nextCount = if (withinStartupWindow) {
                prevCount + 1
            } else {
                1
            }
            val bootCount = currentBootCount(appContext)
            val bootId = if (bootCount < 0) currentKernelBootId() else null
            // Commit Safe Mode crash counters first so a secondary OOM during summary formatting
            // or regex scrubbing can never bypass Safe Mode activation on 2 GB RAM STBs.
            val counterEditor = prefs.edit()
                .putInt(KEY_CRASH_COUNT, nextCount)
                .putLong(KEY_CRASH_TS, crashTsMs)
                .putLong(KEY_CRASH_ELAPSED_MS, elapsedNowMs)
                .putInt(KEY_CRASH_BOOT_COUNT, bootCount)
            if (!bootId.isNullOrBlank()) {
                counterEditor.putString(KEY_CRASH_BOOT_ID, bootId)
            } else {
                counterEditor.remove(KEY_CRASH_BOOT_ID)
            }
            counterEditor.commit()

            val summary = runCatching {
                if (throwable is OutOfMemoryError) {
                    capUtf8Bytes("[$crashTsMs] OutOfMemoryError", MAX_SUMMARY_BYTES)
                } else {
                    val rawSummary = formatCrashSummary(throwable, crashTsMs, MAX_SUMMARY_BYTES)
                    val scrubbedSummary = DiagnosticsReportBuilder.scrubCrashSummary(rawSummary) ?: rawSummary
                    capUtf8Bytes(scrubbedSummary, MAX_SUMMARY_BYTES)
                }
            }.getOrElse {
                capUtf8Bytes("[$crashTsMs] ${throwable::class.java.simpleName}", MAX_SUMMARY_BYTES)
            }
            prefs.edit().putString(KEY_LAST_CRASH_SUMMARY, summary).commit()
        } catch (t: Throwable) {
            Log.e("CrashSafeGuard", "Failed updating crash counter", t)
        }

        try {
            val truncated = if (throwable is OutOfMemoryError) {
                // Avoid regex allocations on OOM while omitting arbitrary throwable.message text
                // so unscrubbed sensitive strings are never written to disk.
                buildString {
                    append("timestampMs=").append(crashTsMs).append(" thread=").append(thread.name).append('\n')
                    append(throwable::class.java.name).append('\n')
                    for (frame in throwable.stackTrace.take(32)) {
                        append("\tat ").append(frame).append('\n')
                        if (length >= MAX_TRACE_CHARS) break
                    }
                }.take(MAX_TRACE_CHARS)
            } else {
                val sw = StringWriter()
                PrintWriter(sw).use { pw ->
                    pw.println("timestampMs=$crashTsMs thread=${thread.name}")
                    throwable.printStackTrace(pw)
                }
                val fullText = sw.toString()
                val preTrimmed = if (fullText.length > MAX_TRACE_CHARS) {
                    fullText.substring(0, MAX_TRACE_CHARS)
                } else {
                    fullText
                }
                (DiagnosticsReportBuilder.scrubCrashSummary(preTrimmed) ?: preTrimmed).take(MAX_TRACE_CHARS)
            }
            File(appContext.filesDir, LAST_CRASH_FILE).writeText(truncated, Charsets.UTF_8)
        } catch (t: Throwable) {
            Log.e("CrashSafeGuard", "Failed writing crash log", t)
        }
    }
}
