package com.auratv.launcher.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import com.auratv.launcher.MainActivity
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.PrefsStore
import java.util.Locale

/**
 * Lightweight, opt-in AccessibilityService built for Jio Set-Top Boxes (Jio STB) where the stock
 * Reliance/JioOS launcher cannot be permanently disabled via standard Android TV settings.
 *
 * Disabled by default via [PrefsStore.isHomeButtonOverrideEnabled]; never intercepts Jio remote
 * voice/mic, search, volume, or media keys; automatically yields when [CrashSafeGuard] Safe Mode
 * is active so a startup crash loop can never lock the user out of the Jio STB.
 */
class AuraHomeAccessibilityService : AccessibilityService() {

    private val store by lazy { PrefsStore(this) }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var lastRedirectElapsedMs: Long = -REDIRECT_DEBOUNCE_MS
    private var lastWindowPackage: String = ""
    private var interceptedHomeDown: Boolean = false
    private var homeLongPressTriggered: Boolean = false
    private var swallowNextHomeUp: Boolean = false
    private var bootAutoStartAttempted: Boolean = false
    private var cachedDefaultHomePkg: String? = null
    private var hasCachedDefaultHome: Boolean = false
    private var lastHomeLookupElapsedMs: Long = 0L

    private val homeLongPressRunnable = Runnable {
        if (interceptedHomeDown) {
            interceptedHomeDown = false
            val isInteractive = runCatching {
                getSystemService(PowerManager::class.java)?.isInteractive
            }.getOrNull() ?: true
            if (isInteractive &&
                store.isHomeButtonOverrideEnabled() &&
                !CrashSafeGuard.isSafeModeActive(this)
            ) {
                homeLongPressTriggered = true
                runCatching { performGlobalAction(GLOBAL_ACTION_RECENTS) }
            }
        }
    }

    private val bootAutoStartRunnable = Runnable {
        runCatching {
            val isInteractive = runCatching {
                getSystemService(PowerManager::class.java)?.isInteractive
            }.getOrNull() ?: true
            if (!isInteractive) return@runCatching
            val elapsedMs = SystemClock.elapsedRealtime()
            if (elapsedMs > BOOT_AUTO_START_WINDOW_MS) return@runCatching
            val activePkg = lastWindowPackage.trim()
            if (activePkg.isEmpty() ||
                isSystemSettingsPackage(activePkg) ||
                activePkg.equals(packageName, ignoreCase = true)
            ) {
                return@runCatching
            }
            if (isBlockedOemLauncher(activePkg) || isDynamicOemHomePackage(activePkg)) {
                bootAutoStartAttempted = true
                BootCompletedReceiver.tryAutoLaunchForCurrentBootAsync(applicationContext, bypassCooldown = true)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        mainHandler.removeCallbacks(bootAutoStartRunnable)
        // Delay slightly so TYPE_WINDOW_STATE_CHANGED delivers System Settings package
        // when the user manually toggles the service in Android TV Settings.
        mainHandler.postDelayed(bootAutoStartRunnable, SERVICE_CONNECTED_BOOT_DELAY_MS)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(bootAutoStartRunnable)
        mainHandler.removeCallbacks(homeLongPressRunnable)
        interceptedHomeDown = false
        homeLongPressTriggered = false
        swallowNextHomeUp = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty()) return
        lastWindowPackage = pkg
        if (!bootAutoStartAttempted &&
            SystemClock.elapsedRealtime() <= BOOT_AUTO_START_WINDOW_MS &&
            !isSystemSettingsPackage(pkg) &&
            !pkg.equals(packageName, ignoreCase = true) &&
            (isBlockedOemLauncher(pkg) || isDynamicOemHomePackage(pkg))
        ) {
            bootAutoStartAttempted = true
            mainHandler.removeCallbacks(bootAutoStartRunnable)
            BootCompletedReceiver.tryAutoLaunchForCurrentBootAsync(applicationContext, bypassCooldown = true)
        }
        if (!store.isHomeButtonOverrideEnabled()) {
            cachedDefaultHomePkg = null
            hasCachedDefaultHome = false
            lastHomeLookupElapsedMs = 0L
            return
        }
        if (CrashSafeGuard.isSafeModeActive(this)) return
        if (pkg.equals(packageName, ignoreCase = true)) return
        val className = event.className?.toString()
        if (className.isNullOrBlank() || isAllowedSystemOverlayClass(className)) return
        if (isBlockedOemLauncher(pkg) || isDynamicOemHomePackage(pkg)) {
            redirectToAuraHome()
        }
    }

    override fun onInterrupt() {
        // No ongoing speech/feedback to interrupt.
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_HOME) {
            if (interceptedHomeDown) {
                mainHandler.removeCallbacks(homeLongPressRunnable)
                interceptedHomeDown = false
                swallowNextHomeUp = true
            }
            return false
        }
        if (!store.isHomeButtonOverrideEnabled()) {
            mainHandler.removeCallbacks(homeLongPressRunnable)
            interceptedHomeDown = false
            homeLongPressTriggered = false
            swallowNextHomeUp = false
            return false
        }
        if (CrashSafeGuard.isSafeModeActive(this)) {
            mainHandler.removeCallbacks(homeLongPressRunnable)
            interceptedHomeDown = false
            homeLongPressTriggered = false
            swallowNextHomeUp = false
            return false
        }
        val isInteractive = runCatching {
            getSystemService(PowerManager::class.java)?.isInteractive
        }.getOrNull() ?: true
        if (!isInteractive) {
            mainHandler.removeCallbacks(homeLongPressRunnable)
            interceptedHomeDown = false
            homeLongPressTriggered = false
            swallowNextHomeUp = false
            return false
        }
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if ((event.flags and KeyEvent.FLAG_LONG_PRESS) != 0) {
                    mainHandler.removeCallbacks(homeLongPressRunnable)
                    if (!homeLongPressTriggered) {
                        homeLongPressTriggered = true
                        interceptedHomeDown = false
                        runCatching { performGlobalAction(GLOBAL_ACTION_RECENTS) }
                    }
                    true
                } else if (event.repeatCount == 0) {
                    interceptedHomeDown = true
                    homeLongPressTriggered = false
                    swallowNextHomeUp = false
                    mainHandler.removeCallbacks(homeLongPressRunnable)
                    mainHandler.postDelayed(
                        homeLongPressRunnable,
                        ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(350L)
                    )
                    true
                } else {
                    interceptedHomeDown || homeLongPressTriggered
                }
            }
            KeyEvent.ACTION_UP -> {
                mainHandler.removeCallbacks(homeLongPressRunnable)
                when {
                    homeLongPressTriggered -> {
                        homeLongPressTriggered = false
                        interceptedHomeDown = false
                        swallowNextHomeUp = false
                        true
                    }
                    interceptedHomeDown -> {
                        interceptedHomeDown = false
                        swallowNextHomeUp = false
                        if ((event.flags and KeyEvent.FLAG_CANCELED) == 0) {
                            redirectToAuraHome()
                        }
                        true
                    }
                    swallowNextHomeUp -> {
                        swallowNextHomeUp = false
                        true
                    }
                    else -> false
                }
            }
            else -> false
        }
    }

    private fun isDynamicOemHomePackage(pkg: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!hasCachedDefaultHome || (now - lastHomeLookupElapsedMs) > HOME_LOOKUP_CACHE_MS) {
            lastHomeLookupElapsedMs = now
            cachedDefaultHomePkg = runCatching {
                val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.resolveActivity(
                        homeIntent,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
                }
                resolved?.activityInfo?.packageName?.trim()?.takeIf {
                    it.isNotEmpty() && !it.equals("android", ignoreCase = true) && !it.equals(packageName, ignoreCase = true)
                }
            }.getOrNull()
            hasCachedDefaultHome = true
        }
        val dynamicHome = cachedDefaultHomePkg ?: return false
        return pkg.equals(dynamicHome, ignoreCase = true)
    }

    private fun redirectToAuraHome() {
        if (CrashSafeGuard.isSafeModeActive(this)) return
        val isInteractive = runCatching {
            getSystemService(PowerManager::class.java)?.isInteractive
        }.getOrNull() ?: true
        if (!isInteractive) return
        val now = SystemClock.elapsedRealtime()
        if (!shouldAllowRedirect(now, lastRedirectElapsedMs)) return
        val launched = runCatching {
            val homeIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
            }
            startActivity(homeIntent)
        }.isSuccess
        if (launched) {
            lastRedirectElapsedMs = now
        }
    }

    companion object {
        internal const val REDIRECT_DEBOUNCE_MS = 600L
        private const val SERVICE_CONNECTED_BOOT_DELAY_MS = 500L
        private const val HOME_LOOKUP_CACHE_MS = 30_000L
        private const val BOOT_AUTO_START_WINDOW_MS = 180_000L

        internal fun shouldAllowRedirect(nowElapsedMs: Long, lastRedirectMs: Long): Boolean =
            (nowElapsedMs - lastRedirectMs) >= REDIRECT_DEBOUNCE_MS

        private val SYSTEM_SETTINGS_PACKAGES = setOf(
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.tv.settings",
            "com.jio.stb.settings",
            "com.iwedia.ui.rjio.settings"
        )

        internal fun isSystemSettingsPackage(packageName: String?): Boolean {
            val normalized = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.isNotEmpty() && normalized in SYSTEM_SETTINGS_PACKAGES
        }

        private val KNOWN_OEM_LAUNCHER_PACKAGES = setOf(
            "com.jio.stb.launcher",
            "com.jio.media.stb.launcher",
            "com.jio.media.stblauncher",
            "com.iwedia.ui.rjio.launcher.reliance",
            "com.jio.stb.home",
            "com.jio.media.stb.home",
            "com.reliance.jio.stb.launcher",
            "com.droidlogic.launcher",
            "com.google.android.tvlauncher",
            "com.android.tv.launcher",
            "com.android.launcher3"
        )

        /**
         * Keys that must ALWAYS pass straight through to the OS / TV remote stack and never be consumed.
         */
        fun shouldPassThroughKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_MEDIA_EJECT,
            KeyEvent.KEYCODE_MEDIA_CLOSE,
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
            KeyEvent.KEYCODE_MEDIA_TOP_MENU,
            KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> true
            else -> false
        }

        private val ALLOWED_OVERLAY_CLASS_TOKENS = listOf(
            "settings",
            "bluetooth",
            "wifi",
            "network",
            "dialog",
            "chooser",
            "permission",
            "volume",
            "input",
            "toast",
            "alert",
            "recents",
            "overview",
            "search",
            "assistant",
            "notification",
            "dashboard",
            "panel",
            "pip",
            "voice",
            "mic",
            "pair",
            "remote",
            "power",
            "shutdown",
            "reboot"
        )

        /**
         * Avoids bouncing users out of OEM quick-settings, Bluetooth, Wi-Fi, HDMI input,
         * volume, recents, assistant, notification, or permission overlays that some ISP STBs
         * host inside the OEM launcher package.
         */
        fun isAllowedSystemOverlayClass(className: String?): Boolean {
            val normalized = className?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return false
            val simpleName = normalized.substringAfterLast('.')
            if (simpleName.isEmpty()) return false
            return ALLOWED_OVERLAY_CLASS_TOKENS.any { simpleName.contains(it) }
        }

        fun isBlockedOemLauncher(packageName: String?): Boolean {
            val normalized = packageName?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.isNotEmpty() && normalized in KNOWN_OEM_LAUNCHER_PACKAGES
        }

        fun isServiceEnabledInSystem(context: Context): Boolean {
            val accessibilityEnabled = runCatching {
                Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0
                )
            }.getOrDefault(0)
            if (accessibilityEnabled != 1) return false
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull().orEmpty()
            if (enabledServices.isBlank()) return false
            val expected = ComponentName(context.applicationContext, AuraHomeAccessibilityService::class.java)
            val fullName = expected.flattenToString()
            val shortName = expected.flattenToShortString()
            return enabledServices.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.equals(fullName, ignoreCase = true) ||
                    trimmed.equals(shortName, ignoreCase = true)
            }
        }
    }
}
