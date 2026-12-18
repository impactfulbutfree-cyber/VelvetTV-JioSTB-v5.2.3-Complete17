package com.auratv.launcher.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Window
import android.view.WindowManager
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Dedicated 32-inch 1920×1080 @ 50Hz TV Display & Motion Engineering Engine.
 *
 * Quantizes all animation durations to exact active-display frame multiples with smooth
 * cubic-bezier easing, caches display bounds to avoid per-view WindowManager IPC, and
 * preserves native 4K @ 50Hz / 60Hz modes unless Force 1080p @ 50Hz is explicitly enabled.
 */
object TvDisplayMotion {

    const val TARGET_WIDTH_PX = 1920
    const val TARGET_HEIGHT_PX = 1080
    const val TARGET_REFRESH_HZ = 50f
    const val FRAME_MS = 20L

    // Exact 50fps frame-locked animation durations (all exact multiples of 20ms)
    const val DUR_SNAP = 120L                 // 6 frames @ 50fps
    const val DUR_MICRO = 140L                // 7 frames @ 50fps
    const val DUR_CARD_FADE = 160L            // 8 frames @ 50fps
    const val DUR_FOCUS = 180L                // 9 frames @ 50fps
    const val DUR_GLIDE = 200L                // 10 frames @ 50fps
    const val DUR_TRANSITION = 220L           // 11 frames @ 50fps
    const val DUR_WAKE = 260L                 // 13 frames @ 50fps
    const val DUR_HERO_CROSSFADE = 280L       // 14 frames @ 50fps
    const val DUR_WALLPAPER_CROSSFADE = 400L  // 20 frames @ 50fps
    const val DUR_IDLE_ENTER = 600L           // 30 frames @ 50fps
    const val DUR_SLIDESHOW = 800L            // 40 frames @ 50fps
    const val DUR_ORBIT = 1200L               // 60 frames @ 50fps

    val EASE_OUT_QUINT: Interpolator by lazy { PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f) }
    val EASE_OUT_EXPO: Interpolator by lazy { PathInterpolator(0.16f, 1.0f, 0.30f, 1.0f) }
    val SPRING_SETTLE: Interpolator by lazy { PathInterpolator(0.20f, 1.05f, 0.32f, 1.0f) }
    val SINE_IN_OUT: Interpolator by lazy { PathInterpolator(0.37f, 0.0f, 0.63f, 1.0f) }
    val CINEMA_CROSSFADE: Interpolator by lazy { PathInterpolator(0.25f, 0.10f, 0.25f, 1.0f) }

    @Volatile
    var activeRefreshHz: Float = 60f
        private set

    @Volatile
    var activeFrameMs: Float = 1000f / 60f
        private set

    @Volatile
    var reduceMotionPreference: Boolean = false

    @Volatile
    private var cachedScreenW: Int = 0

    @Volatile
    private var cachedScreenH: Int = 0

    fun getCachedScreenSize(context: Context): Pair<Int, Int> {
        val w = cachedScreenW
        val h = cachedScreenH
        if (w > 0 && h > 0) return w to h
        return refreshCachedScreenSize(context)
    }

    fun refreshCachedScreenSize(context: Context, display: Display? = null): Pair<Int, Int> {
        val dm = context.resources.displayMetrics
        var w = dm.widthPixels
        var h = dm.heightPixels
        if (display != null) {
            runCatching {
                val mode = display.mode
                if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                    w = mode.physicalWidth
                    h = mode.physicalHeight
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && context is Activity) {
            runCatching {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val b = wm?.currentWindowMetrics?.bounds
                if (b != null && b.width() > 0 && b.height() > 0) {
                    w = b.width()
                    h = b.height()
                }
            }
        }
        val safeW = w.coerceAtLeast(1)
        val safeH = h.coerceAtLeast(1)
        cachedScreenW = safeW
        cachedScreenH = safeH
        return safeW to safeH
    }

    fun registerDisplayListener(context: Context): DisplayManager.DisplayListener? {
        val appContext = context.applicationContext ?: context
        val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    runCatching {
                        val defaultDisplay = dm.getDisplay(Display.DEFAULT_DISPLAY)
                        syncDisplayRefreshRate(defaultDisplay)
                        refreshCachedScreenSize(appContext, defaultDisplay)
                    }
                }
            }
        }
        return runCatching {
            dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            listener
        }.getOrNull()
    }

    fun unregisterDisplayListener(context: Context, listener: DisplayManager.DisplayListener?) {
        if (listener == null) return
        val appContext = context.applicationContext ?: context
        val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        runCatching { dm.unregisterDisplayListener(listener) }
    }

    fun syncDisplayRefreshRate(display: Display?) {
        val rawHz = runCatching { display?.refreshRate }.getOrNull()
        val safeHz = if (rawHz != null && rawHz.isFinite() && rawHz > 0f) {
            rawHz.coerceIn(24f, 120f)
        } else {
            60f
        }
        syncRefreshRateHz(safeHz)
    }

    fun syncRefreshRateHz(hz: Float) {
        val clamped = if (hz.isFinite() && hz > 0f) hz.coerceIn(24f, 120f) else 60f
        activeRefreshHz = clamped
        activeFrameMs = 1000f / clamped
    }

    fun areSystemAnimatorsQuerySupported(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.O

    fun areWindowMetricsSupported(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.R

    fun areAnimationsEnabled(): Boolean {
        if (reduceMotionPreference) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return try {
            ValueAnimator.areAnimatorsEnabled()
        } catch (_: Throwable) {
            true
        }
    }

    fun effectiveDuration(durationMs: Long): Long =
        if (areAnimationsEnabled()) quantizeToActiveDisplay(durationMs) else 0L

    fun quantizeToRefreshRate(durationMs: Long, refreshHz: Float): Long {
        if (durationMs <= 0L) return 0L
        val clampedHz = if (refreshHz.isFinite() && refreshHz > 0f) refreshHz.coerceIn(24f, 120f) else 60f
        val frameMs = 1000.0 / clampedHz.toDouble()
        val frames = max(1L, (durationMs.toDouble() / frameMs).roundToLong())
        return (frames * frameMs).roundToLong().coerceAtLeast(1L)
    }

    fun quantizeToActiveDisplay(durationMs: Long): Long =
        quantizeToRefreshRate(durationMs, activeRefreshHz)

    fun quantizeTo50Hz(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val frames = max(1L, (durationMs.toDouble() / FRAME_MS.toDouble()).roundToLong())
        return frames * FRAME_MS
    }

    fun selectBest50HzModeIndex(modes: List<Triple<Int, Int, Float>>): Int {
        if (modes.isEmpty()) return -1
        var bestIdx = -1
        var bestScore = Float.MAX_VALUE
        for (i in modes.indices) {
            val (w, h, hz) = modes[i]
            val resPenalty = if (w == TARGET_WIDTH_PX && h == TARGET_HEIGHT_PX) {
                0f
            } else {
                1000f + abs(w - TARGET_WIDTH_PX) * 0.1f + abs(h - TARGET_HEIGHT_PX) * 0.1f
            }
            val hzDelta = abs(hz - TARGET_REFRESH_HZ)
            val hzPenalty = if (hzDelta <= 0.6f) hzDelta else 10_000f + hzDelta * 4f
            val score = resPenalty + hzPenalty
            if (score < bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun shouldApply50HzMode(activeRefreshHz: Float?, force50Hz: Boolean): Boolean {
        if (force50Hz) return true
        return activeRefreshHz != null && activeRefreshHz in 49f..51f
    }

    private fun resolveDisplaySafely(window: Window): Display? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { window.context.display }.getOrNull()?.let { return it }
            val dm = window.context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { return it }
        }
        @Suppress("DEPRECATION")
        return runCatching { window.windowManager?.defaultDisplay }.getOrNull()
    }

    fun apply50HzDisplayMode(window: Window?, force50Hz: Boolean = false) {
        if (window == null) return
        runCatching {
            refreshCachedScreenSize(window.context)
            val display = resolveDisplaySafely(window)
            val attrs = window.attributes
            val prevModeId = attrs.preferredDisplayModeId
            val prevRefreshRate = attrs.preferredRefreshRate
            val activeMode = display?.mode
            val activeHz = activeMode?.refreshRate
            syncDisplayRefreshRate(display)

            if (force50Hz) {
                val supportedModes = display?.supportedModes
                var matched50Hz = false
                var matchedHz = TARGET_REFRESH_HZ
                if (supportedModes != null && supportedModes.isNotEmpty()) {
                    val tuples = supportedModes.map {
                        Triple(it.physicalWidth, it.physicalHeight, it.refreshRate)
                    }
                    val bestIdx = selectBest50HzModeIndex(tuples)
                    val chosen = if (bestIdx >= 0) supportedModes[bestIdx] else null
                    if (chosen != null && abs(chosen.refreshRate - TARGET_REFRESH_HZ) <= 1.0f) {
                        attrs.preferredDisplayModeId = chosen.modeId
                        matched50Hz = true
                        matchedHz = chosen.refreshRate
                    } else {
                        attrs.preferredDisplayModeId = 0
                    }
                } else {
                    attrs.preferredDisplayModeId = 0
                }
                attrs.preferredRefreshRate = if (matched50Hz) matchedHz else 0f
                if (matched50Hz) {
                    syncRefreshRateHz(matchedHz)
                }
            } else if (shouldApply50HzMode(activeHz, force50Hz = false) && activeMode != null) {
                attrs.preferredDisplayModeId = activeMode.modeId
                attrs.preferredRefreshRate = activeHz ?: TARGET_REFRESH_HZ
            } else {
                attrs.preferredDisplayModeId = 0
                attrs.preferredRefreshRate = if (activeHz != null && activeHz > 0f) activeHz else 0f
            }
            if (attrs.preferredDisplayModeId != prevModeId ||
                attrs.preferredRefreshRate != prevRefreshRate
            ) {
                window.attributes = attrs
            }
        }
    }

    fun computeFloatingHeroStageRect(screenW: Float, screenH: Float): FloatArray {
        val stageW = screenW * 0.56f
        val stageH = screenH * 0.41f
        val left = (screenW - stageW) * 0.5f
        val top = screenH * 0.165f
        return floatArrayOf(left, top, stageW, stageH)
    }
}
