package com.auratv.launcher.service

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.auratv.launcher.MainActivity
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.PrefsStore
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Optional boot auto-start receiver for Android STBs.
 * Only launches [MainActivity] when the user has explicitly enabled "Auto-Start on Boot"
 * in [PrefsStore] (disabled by default) and [CrashSafeGuard] Safe Mode is not active.
 *
 * Uses [goAsync] to offload preference & Settings IPC off the main thread and leaves
 * [markAutoLaunchedForCurrentBoot] to [MainActivity.onCreate] so Android 10+ silent BAL drops
 * never poison the boot flag before [AuraHomeAccessibilityService] can perform its fallback.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED ||
            !shouldHandleBootAction(action, SystemClock.elapsedRealtime())
        ) {
            return
        }
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        bootExecutor.execute {
            try {
                runCatching {
                    if (!PrefsStore(appContext).isAutoStartOnBootEnabled()) {
                        return@runCatching
                    }
                    if (CrashSafeGuard.isSafeModeActive(appContext)) {
                        return@runCatching
                    }
                    tryAutoLaunchForCurrentBoot(appContext)
                }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
        private const val MAX_QUICKBOOT_UPTIME_MS = 180_000L
        private const val DISPATCH_COOLDOWN_MS = 2_000L
        private const val MIN_VALID_RTC_WALL_MS = 1_577_836_800_000L // 2020-01-01T00:00:00Z
        private const val BOOT_WALL_TOLERANCE_MS = 60_000L
        private const val DUPLICATE_BROADCAST_WINDOW_MS = 5_000L
        private const val PREFS_BOOT_STATE = "auratv_boot_state"
        private const val KEY_LAST_AUTO_LAUNCHED_BOOT_COUNT = "last_auto_launched_boot_count"
        private const val KEY_LAST_AUTO_LAUNCHED_BOOT_ID = "last_auto_launched_boot_id"
        private const val KEY_LAST_AUTO_LAUNCHED_ELAPSED_MS = "last_auto_launched_elapsed_ms"
        private const val KEY_LAST_AUTO_LAUNCHED_BOOT_WALL_MS = "last_auto_launched_boot_wall_ms"
        private val bootLaunchLock = Any()
        private var lastDispatchElapsedMs: Long = -DISPATCH_COOLDOWN_MS
        @Volatile
        private var markedLaunchedInCurrentProcess: Boolean = false
        private val bootExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "AuraBootReceiver").apply { isDaemon = true }
        }

        private fun currentBootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)

        private fun readKernelBootId(): String? = runCatching {
            val file = File("/proc/sys/kernel/random/boot_id")
            if (!file.canRead()) return@runCatching null
            file.readText().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()

        internal fun hasAutoLaunchedForBootState(
            bootCount: Int,
            savedBootCount: Int,
            kernelBootId: String?,
            savedBootId: String?,
            currentElapsedMs: Long,
            savedElapsedMs: Long,
            currentWallMs: Long = 0L,
            savedBootWallMs: Long = -1L,
            launchedInProcess: Boolean = false
        ): Boolean {
            if (launchedInProcess) {
                return true
            }
            if (bootCount >= 0) {
                return savedBootCount == bootCount
            }
            if (!kernelBootId.isNullOrBlank()) {
                return kernelBootId == savedBootId
            }
            if (savedElapsedMs < 0L || currentElapsedMs < savedElapsedMs) {
                return false
            }
            if (currentWallMs >= MIN_VALID_RTC_WALL_MS && savedBootWallMs >= MIN_VALID_RTC_WALL_MS) {
                val estimatedBootWallMs = currentWallMs - currentElapsedMs
                return abs(estimatedBootWallMs - savedBootWallMs) <= BOOT_WALL_TOLERANCE_MS
            }
            // RTC unset (< 2020) across processes: only suppress within duplicate-broadcast window.
            return (currentElapsedMs - savedElapsedMs) < DUPLICATE_BROADCAST_WINDOW_MS
        }

        private fun hasAutoLaunchedForCurrentBoot(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_BOOT_STATE, Context.MODE_PRIVATE)
            return hasAutoLaunchedForBootState(
                bootCount = currentBootCount(context),
                savedBootCount = prefs.getInt(KEY_LAST_AUTO_LAUNCHED_BOOT_COUNT, -1),
                kernelBootId = readKernelBootId(),
                savedBootId = prefs.getString(KEY_LAST_AUTO_LAUNCHED_BOOT_ID, null),
                currentElapsedMs = SystemClock.elapsedRealtime(),
                savedElapsedMs = prefs.getLong(KEY_LAST_AUTO_LAUNCHED_ELAPSED_MS, -1L),
                currentWallMs = System.currentTimeMillis(),
                savedBootWallMs = prefs.getLong(KEY_LAST_AUTO_LAUNCHED_BOOT_WALL_MS, -1L),
                launchedInProcess = markedLaunchedInCurrentProcess
            )
        }

        @SuppressLint("ApplySharedPref")
        fun markAutoLaunchedForCurrentBoot(context: Context) {
            val appContext = context.applicationContext ?: context
            synchronized(bootLaunchLock) {
                markedLaunchedInCurrentProcess = true
                val prefs = appContext.getSharedPreferences(PREFS_BOOT_STATE, Context.MODE_PRIVATE)
                val bootCount = currentBootCount(appContext)
                val kernelBootId = if (bootCount < 0) readKernelBootId() else null
                val elapsedMs = SystemClock.elapsedRealtime()
                val nowWallMs = System.currentTimeMillis()
                prefs.edit().apply {
                    if (bootCount >= 0) {
                        putInt(KEY_LAST_AUTO_LAUNCHED_BOOT_COUNT, bootCount)
                    } else if (!kernelBootId.isNullOrBlank()) {
                        putString(KEY_LAST_AUTO_LAUNCHED_BOOT_ID, kernelBootId)
                    } else {
                        putLong(KEY_LAST_AUTO_LAUNCHED_ELAPSED_MS, elapsedMs)
                        if (nowWallMs >= MIN_VALID_RTC_WALL_MS) {
                            putLong(KEY_LAST_AUTO_LAUNCHED_BOOT_WALL_MS, nowWallMs - elapsedMs)
                        } else {
                            remove(KEY_LAST_AUTO_LAUNCHED_BOOT_WALL_MS)
                        }
                    }
                }.commit()
            }
        }

        internal fun isDefaultHomeLauncher(context: Context): Boolean = runCatching {
            val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            resolved?.activityInfo?.packageName?.equals(context.packageName, ignoreCase = true) == true
        }.getOrDefault(false)

        internal fun shouldAllowDispatchNow(nowElapsedMs: Long, lastDispatchMs: Long): Boolean =
            (nowElapsedMs - lastDispatchMs) >= DISPATCH_COOLDOWN_MS

        fun tryAutoLaunchForCurrentBootAsync(context: Context, bypassCooldown: Boolean = false) {
            val appContext = context.applicationContext ?: context
            bootExecutor.execute {
                runCatching {
                    if (!PrefsStore(appContext).isAutoStartOnBootEnabled()) return@runCatching
                    if (CrashSafeGuard.isSafeModeActive(appContext)) return@runCatching
                    tryAutoLaunchForCurrentBoot(appContext, bypassCooldown = bypassCooldown)
                }
            }
        }

        fun tryAutoLaunchForCurrentBoot(context: Context, bypassCooldown: Boolean = false): Boolean {
            val appContext = context.applicationContext ?: context
            synchronized(bootLaunchLock) {
                if (hasAutoLaunchedForCurrentBoot(appContext)) {
                    return false
                }
                val now = SystemClock.elapsedRealtime()
                if (!bypassCooldown && !shouldAllowDispatchNow(now, lastDispatchElapsedMs)) {
                    return false
                }
                val canReliablyLaunch = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                    HomeOverrideBridge.isServiceEnabledInSystem(appContext) ||
                    isDefaultHomeLauncher(appContext)
                if (!canReliablyLaunch) {
                    Log.w(
                        TAG,
                        "Auto-start on boot on API ${Build.VERSION.SDK_INT} without default Home role or Home Override may be silently blocked by Android BAL restrictions."
                    )
                }
                val launched = runCatching {
                    val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    appContext.startActivity(launchIntent)
                }.isSuccess
                if (launched) {
                    // Prevent back-to-back broadcast floods (BOOT_COMPLETED + QUICKBOOT_POWERON);
                    // MainActivity.onCreate() remains the sole writer of markAutoLaunchedForCurrentBoot().
                    lastDispatchElapsedMs = now
                }
                return launched && canReliablyLaunch
            }
        }

        private val SUPPORTED_BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )

        fun isSupportedBootAction(action: String?): Boolean =
            action != null && action in SUPPORTED_BOOT_ACTIONS

        fun shouldHandleBootAction(action: String?, elapsedRealtimeMs: Long): Boolean {
            if (!isSupportedBootAction(action)) return false
            if (action != Intent.ACTION_BOOT_COMPLETED && elapsedRealtimeMs > MAX_QUICKBOOT_UPTIME_MS) {
                return false
            }
            return true
        }
    }
}
