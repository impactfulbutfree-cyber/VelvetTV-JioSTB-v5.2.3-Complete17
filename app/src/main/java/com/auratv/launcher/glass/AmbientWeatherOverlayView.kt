package com.auratv.launcher.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import com.auratv.launcher.ui.TvDisplayMotion
import kotlin.math.sin
import kotlin.random.Random

/**
 * Subtle opt-in ambient weather atmosphere for Idle Showcase and Screensaver.
 * Uses fixed-size pre-allocated primitive FloatArrays (halved on low-RAM STBs),
 * VSYNC-locked Choreographer pacing on every 2nd VSYNC (25.0 fps @ 50Hz / 30.0 fps @ 60Hz),
 * batched rain line rendering, and costs 0 GPU cycles (View.GONE) when clear, disabled, or throttled.
 */
class AmbientWeatherOverlayView(context: Context) : View(context) {

    enum class WeatherEffect {
        NONE,
        RAIN,
        SNOW
    }

    private val density = context.resources.displayMetrics.density
    private val isLowRam: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        WallpaperGenerator.isLowRamEnvironment(context.applicationContext)
    }
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(58, 205, 228, 255)
        strokeWidth = (1.15f * density).coerceAtLeast(1f)
        strokeCap = Paint.Cap.ROUND
        style = Paint.Style.STROKE
    }
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(92, 240, 246, 255)
        style = Paint.Style.FILL
    }

    private val posX = FloatArray(MAX_PARTICLES)
    private val posY = FloatArray(MAX_PARTICLES)
    private val speedY = FloatArray(MAX_PARTICLES)
    private val sizeArr = FloatArray(MAX_PARTICLES)
    private val phaseArr = FloatArray(MAX_PARTICLES)
    private val rainPoints = FloatArray(MAX_PARTICLES * 4)

    private var activeEffect: WeatherEffect = WeatherEffect.NONE
    private var enabledByUser: Boolean = false
    private var running: Boolean = false
    private var pausedByThermal: Boolean = false
    private var initializedW: Int = 0
    private var initializedH: Int = 0
    private var lastFrameMs: Long = 0L

    private var choreographer: Choreographer? = null
    private var frameCallbackPosted: Boolean = false
    private var vsyncToggle: Boolean = false

    private fun activeParticleCount(): Int {
        val base = if (activeEffect == WeatherEffect.RAIN) RAIN_COUNT else SNOW_COUNT
        return if (isLowRam) (base / 2).coerceAtLeast(8) else base
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameCallbackPosted = false
            if (!running || !isAttachedToWindow || !isShown || !hasWindowFocus()) {
                return
            }
            vsyncToggle = !vsyncToggle
            if (vsyncToggle) {
                invalidate()
            }
            scheduleNextFrame()
        }
    }

    private fun scheduleNextFrame() {
        if (!running || frameCallbackPosted || !isAttachedToWindow || !isShown || !hasWindowFocus()) {
            return
        }
        val ch = choreographer ?: runCatching { Choreographer.getInstance() }.getOrNull()?.also {
            choreographer = it
        } ?: return
        frameCallbackPosted = true
        ch.postFrameCallback(frameCallback)
    }

    private fun cancelScheduledFrame() {
        if (frameCallbackPosted) {
            choreographer?.removeFrameCallback(frameCallback)
            frameCallbackPosted = false
        }
    }

    private val thermalListener: (ThermalGuard.ThermalTier) -> Unit = {
        if (ThermalGuard.shouldPauseAmbientMotion) {
            if (running) {
                stop()
                pausedByThermal = true
            }
            invalidate()
        } else if (pausedByThermal) {
            pausedByThermal = false
            if (enabledByUser && activeEffect != WeatherEffect.NONE && isAttachedToWindow && isShown) {
                start()
            }
        }
    }

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun configure(enabled: Boolean, wmoCode: Int?) {
        enabledByUser = enabled
        val mapped = if (enabled) mapWmoCodeToEffect(wmoCode) else WeatherEffect.NONE
        if (activeEffect != mapped) {
            activeEffect = mapped
            initializedW = 0
            initializedH = 0
        }
        if (mapped == WeatherEffect.NONE || !TvDisplayMotion.areAnimationsEnabled()) {
            stop()
            visibility = GONE
        } else if (ThermalGuard.shouldPauseAmbientMotion) {
            stop()
            pausedByThermal = true
            visibility = VISIBLE
            invalidate()
        } else {
            pausedByThermal = false
            visibility = VISIBLE
            if (width > 0 && height > 0 && (initializedW != width || initializedH != height)) {
                seedParticles(width, height)
            }
            start()
        }
    }

    fun start() {
        if (!enabledByUser || activeEffect == WeatherEffect.NONE) {
            running = false
            pausedByThermal = false
            visibility = GONE
            return
        }
        if (!TvDisplayMotion.areAnimationsEnabled()) {
            running = false
            pausedByThermal = false
            visibility = GONE
            return
        }
        if (ThermalGuard.shouldPauseAmbientMotion) {
            running = false
            pausedByThermal = true
            visibility = VISIBLE
            return
        }
        pausedByThermal = false
        if (running) {
            scheduleNextFrame()
            return
        }
        running = true
        vsyncToggle = false
        lastFrameMs = SystemClock.uptimeMillis()
        visibility = VISIBLE
        cancelScheduledFrame()
        scheduleNextFrame()
    }

    fun stop() {
        running = false
        pausedByThermal = false
        vsyncToggle = false
        cancelScheduledFrame()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && activeEffect != WeatherEffect.NONE) {
            seedParticles(w, h)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stop()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            stop()
        } else if (enabledByUser && activeEffect != WeatherEffect.NONE) {
            start()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            cancelScheduledFrame()
        } else if (running && isAttachedToWindow && isShown) {
            lastFrameMs = SystemClock.uptimeMillis()
            cancelScheduledFrame()
            scheduleNextFrame()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ThermalGuard.addListener(thermalListener)
        if (enabledByUser && activeEffect != WeatherEffect.NONE && isShown) {
            start()
        }
    }

    override fun onDetachedFromWindow() {
        ThermalGuard.removeListener(thermalListener)
        stop()
        super.onDetachedFromWindow()
    }

    private fun seedParticles(w: Int, h: Int) {
        initializedW = w
        initializedH = h
        val count = activeParticleCount()
        val wf = w.toFloat()
        val hf = h.toFloat()
        for (i in 0 until count) {
            posX[i] = Random.nextFloat() * wf
            posY[i] = Random.nextFloat() * hf
            if (activeEffect == WeatherEffect.RAIN) {
                speedY[i] = (340f + Random.nextFloat() * 240f) * density
                sizeArr[i] = (14f + Random.nextFloat() * 14f) * density
            } else {
                speedY[i] = (22f + Random.nextFloat() * 26f) * density
                sizeArr[i] = (1.6f + Random.nextFloat() * 2.2f) * density
            }
            phaseArr[i] = Random.nextFloat() * 6.28318f
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!running || activeEffect == WeatherEffect.NONE) return
        if (!isAttachedToWindow || !isShown) {
            stop()
            return
        }
        if (!TvDisplayMotion.areAnimationsEnabled()) {
            stop()
            return
        }
        if (ThermalGuard.shouldPauseAmbientMotion) {
            stop()
            pausedByThermal = true
            return
        }
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (initializedW != w || initializedH != h) {
            seedParticles(w, h)
        }
        val now = SystemClock.uptimeMillis()
        val dtSec = ((now - lastFrameMs).coerceIn(16L, 80L)) / 1000f
        lastFrameMs = now

        val wf = w.toFloat()
        val hf = h.toFloat()
        val count = activeParticleCount()

        if (activeEffect == WeatherEffect.RAIN) {
            val slantX = -3.2f * density
            for (i in 0 until count) {
                var y = posY[i] + speedY[i] * dtSec
                var x = posX[i] + slantX * dtSec * 14f
                val len = sizeArr[i]
                if (y - len > hf) {
                    y = -len
                    x += wf * 1.37f
                }
                x = ((x % wf) + wf) % wf
                posX[i] = x
                posY[i] = y
                val base = i * 4
                rainPoints[base] = x
                rainPoints[base + 1] = y
                rainPoints[base + 2] = x + slantX
                rainPoints[base + 3] = y + len
            }
            if (count > 0) {
                canvas.drawLines(rainPoints, 0, count * 4, rainPaint)
            }
        } else {
            val driftScale = 16f * density
            for (i in 0 until count) {
                var y = posY[i] + speedY[i] * dtSec
                val phase = phaseArr[i] + dtSec * 1.15f
                phaseArr[i] = phase
                var x = posX[i] + sin(phase.toDouble()).toFloat() * driftScale * dtSec
                val r = sizeArr[i]
                if (y - r > hf) {
                    y = -r * 2f
                    x = (posX[i] + wf * 0.618f) % wf
                }
                if (x < 0f) x += wf else if (x > wf) x -= wf
                posX[i] = x
                posY[i] = y
                canvas.drawCircle(x, y, r, snowPaint)
            }
        }
    }

    companion object {
        const val RAIN_COUNT = 36
        const val SNOW_COUNT = 28
        private const val MAX_PARTICLES = 36

        fun mapWmoCodeToEffect(wmoCode: Int?): WeatherEffect = when (wmoCode) {
            in 51..67, in 80..82, 95, 96, 99 -> WeatherEffect.RAIN
            in 71..77, 85, 86 -> WeatherEffect.SNOW
            else -> WeatherEffect.NONE
        }
    }
}
