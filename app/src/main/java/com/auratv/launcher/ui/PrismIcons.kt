package com.auratv.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin crisp vector icon drawables and 50fps animated waveform for Aura Prism.
 * Zero external libraries, zero PNG bloat, razor-sharp at 1920x1080 TV density.
 */
object PrismIcons {

    enum class Type {
        WIFI,
        GEAR,
        SORT,
        PRISM,
        SEARCH,
        CLOSE,
        PLAY,
        PIN,
        UNPIN,
        MOVE,
        HIDE,
        INFO,
        MUSIC,
        GALLERY,
        BLUETOOTH,
        TRASH,
        FOLDER,
        USER,
        LOCK
    }

    fun drawable(type: Type, color: Int = Color.WHITE, sizePx: Int = 24): Drawable =
        VectorIconDrawable(type, color, sizePx)

    private class VectorIconDrawable(
        private val type: Type,
        private var tintColor: Int,
        private val sizePx: Int
    ) : Drawable() {

        private var currentAlpha = 255
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = tintColor
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = tintColor
        }
        private val path = Path()
        private val arcRect = RectF()
        private val lastPrismBounds = Rect()
        private var prismLeftShader: LinearGradient? = null
        private var prismRightShader: LinearGradient? = null
        private var prismCrownShader: LinearGradient? = null

        private fun applyTintAndAlpha() {
            val effectiveAlpha = (Color.alpha(tintColor) * currentAlpha) / 255
            strokePaint.color = tintColor
            strokePaint.alpha = effectiveAlpha
            fillPaint.color = tintColor
            fillPaint.alpha = effectiveAlpha
        }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx

        override fun setAlpha(alpha: Int) {
            currentAlpha = alpha.coerceIn(0, 255)
            applyTintAndAlpha()
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        override fun setTint(tint: Int) {
            tintColor = tint
            applyTintAndAlpha()
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat().coerceAtLeast(1f)
            val h = b.height().toFloat().coerceAtLeast(1f)
            val s = minOf(w, h)
            val cx = b.centerX().toFloat()
            val cy = b.centerY().toFloat()
            val left = cx - s * 0.5f
            val top = cy - s * 0.5f

            applyTintAndAlpha()
            strokePaint.strokeWidth = (s * 0.082f).coerceAtLeast(1.35f)
            path.reset()

            when (type) {
                Type.WIFI -> {
                    val baseY = top + s * 0.80f
                    canvas.drawCircle(cx, baseY, s * 0.068f, fillPaint)
                    for (i in 0..2) {
                        val r = s * (0.24f + i * 0.18f)
                        arcRect.set(cx - r, baseY - r, cx + r, baseY + r)
                        canvas.drawArc(arcRect, 225f, 90f, false, strokePaint)
                    }
                }
                Type.GEAR -> {
                    val outerR = s * 0.36f
                    val innerR = s * 0.24f
                    val teeth = 8
                    for (i in 0 until teeth) {
                        val a = (i * 2.0 * PI / teeth)
                        val x1 = cx + (innerR * cos(a)).toFloat()
                        val y1 = cy + (innerR * sin(a)).toFloat()
                        val x2 = cx + (outerR * cos(a)).toFloat()
                        val y2 = cy + (outerR * sin(a)).toFloat()
                        canvas.drawLine(x1, y1, x2, y2, strokePaint)
                    }
                    canvas.drawCircle(cx, cy, s * 0.23f, strokePaint)
                    canvas.drawCircle(cx, cy, s * 0.09f, strokePaint)
                }
                Type.SEARCH -> {
                    val r = s * 0.27f
                    val gx = cx - s * 0.06f
                    val gy = cy - s * 0.06f
                    canvas.drawCircle(gx, gy, r, strokePaint)
                    val d = r * 0.72f
                    canvas.drawLine(gx + d, gy + d, left + s * 0.83f, top + s * 0.83f, strokePaint)
                }
                Type.SORT -> {
                    // 3 horizontal bars on left + down arrow on right
                    val x0 = left + s * 0.14f
                    canvas.drawLine(x0, top + s * 0.28f, left + s * 0.52f, top + s * 0.28f, strokePaint)
                    canvas.drawLine(x0, top + s * 0.50f, left + s * 0.44f, top + s * 0.50f, strokePaint)
                    canvas.drawLine(x0, top + s * 0.72f, left + s * 0.36f, top + s * 0.72f, strokePaint)
                    val ax = left + s * 0.72f
                    canvas.drawLine(ax, top + s * 0.24f, ax, top + s * 0.76f, strokePaint)
                    path.moveTo(ax - s * 0.14f, top + s * 0.62f)
                    path.lineTo(ax, top + s * 0.78f)
                    path.lineTo(ax + s * 0.14f, top + s * 0.62f)
                    canvas.drawPath(path, strokePaint)
                }
                Type.PRISM -> {
                    // Refined Optical Glass Lab Gem-Prism:
                    // Translucent faceted crystal silhouette with champagne-gold & icy-glass refraction,
                    // crisp geometric facet lines matching WIFI/GEAR stroke weight, and a specular 4-point star glint.
                    val topL = left + s * 0.29f
                    val topR = left + s * 0.71f
                    val topY = top + s * 0.17f
                    val midL = left + s * 0.12f
                    val midR = left + s * 0.88f
                    val midY = top + s * 0.43f
                    val botX = cx
                    val botY = top + s * 0.87f
                    val innerL = left + s * 0.35f
                    val innerR = left + s * 0.65f

                    if (prismLeftShader == null || prismRightShader == null || prismCrownShader == null || lastPrismBounds != b) {
                        lastPrismBounds.set(b)
                        prismCrownShader = LinearGradient(
                            topL, topY, topR, midY,
                            intArrayOf(0x66FFF4D6.toInt(), 0x44E8CFA0.toInt(), 0x55BAE6FD.toInt()),
                            null, Shader.TileMode.CLAMP
                        )
                        prismLeftShader = LinearGradient(
                            midL, midY, botX, botY,
                            intArrayOf(0x4DE8CFA0.toInt(), 0x1A94A3B8.toInt()),
                            null, Shader.TileMode.CLAMP
                        )
                        prismRightShader = LinearGradient(
                            botX, midY, midR, botY,
                            intArrayOf(0x66FFFFFF.toInt(), 0x33F3D598.toInt()),
                            null, Shader.TileMode.CLAMP
                        )
                    }

                    // 1. Translucent Crown Fill
                    path.moveTo(topL, topY)
                    path.lineTo(topR, topY)
                    path.lineTo(midR, midY)
                    path.lineTo(midL, midY)
                    path.close()
                    fillPaint.shader = prismCrownShader
                    fillPaint.alpha = currentAlpha
                    canvas.drawPath(path, fillPaint)

                    // 2. Left Pavilion Facet
                    path.reset()
                    path.moveTo(midL, midY)
                    path.lineTo(innerL, midY)
                    path.lineTo(botX, botY)
                    path.close()
                    fillPaint.shader = prismLeftShader
                    canvas.drawPath(path, fillPaint)

                    // 3. Center-Right Luminous Pavilion Facet
                    path.reset()
                    path.moveTo(innerL, midY)
                    path.lineTo(midR, midY)
                    path.lineTo(botX, botY)
                    path.close()
                    fillPaint.shader = prismRightShader
                    canvas.drawPath(path, fillPaint)
                    fillPaint.shader = null

                    // 4. Outer Crisp Geometric Outline (matches Wi-Fi & Gear visual weight)
                    val outerStroke = (s * 0.072f).coerceAtLeast(1.25f)
                    val innerStroke = (s * 0.050f).coerceAtLeast(1.0f)
                    strokePaint.strokeWidth = outerStroke
                    strokePaint.color = Color.argb((240 * currentAlpha) / 255, 245, 232, 206)

                    path.reset()
                    path.moveTo(topL, topY)
                    path.lineTo(topR, topY)
                    path.lineTo(midR, midY)
                    path.lineTo(botX, botY)
                    path.lineTo(midL, midY)
                    path.close()
                    canvas.drawPath(path, strokePaint)

                    // 5. Delicate Internal Optical Refraction Facets
                    strokePaint.strokeWidth = innerStroke
                    strokePaint.color = Color.argb((175 * currentAlpha) / 255, 255, 248, 232)
                    canvas.drawLine(midL, midY, midR, midY, strokePaint)
                    canvas.drawLine(topL, topY, innerL, midY, strokePaint)
                    canvas.drawLine(topR, topY, innerR, midY, strokePaint)
                    canvas.drawLine(innerL, midY, botX, botY, strokePaint)
                    canvas.drawLine(innerR, midY, botX, botY, strokePaint)

                    // 6. Crisp 4-Point Specular Light Sparkle at upper-right crown
                    val spX = left + s * 0.84f
                    val spY = top + s * 0.16f
                    val spR = s * 0.11f
                    val spIn = spR * 0.28f
                    path.reset()
                    path.moveTo(spX, spY - spR)
                    path.lineTo(spX + spIn, spY - spIn)
                    path.lineTo(spX + spR, spY)
                    path.lineTo(spX + spIn, spY + spIn)
                    path.lineTo(spX, spY + spR)
                    path.lineTo(spX - spIn, spY + spIn)
                    path.lineTo(spX - spR, spY)
                    path.lineTo(spX - spIn, spY - spIn)
                    path.close()
                    fillPaint.color = Color.argb((245 * currentAlpha) / 255, 255, 240, 198)
                    canvas.drawPath(path, fillPaint)

                    applyTintAndAlpha()
                }
                Type.CLOSE -> {
                    val m = s * 0.28f
                    canvas.drawLine(left + m, top + m, left + s - m, top + s - m, strokePaint)
                    canvas.drawLine(left + s - m, top + m, left + m, top + s - m, strokePaint)
                }
                Type.PLAY -> {
                    path.moveTo(left + s * 0.28f, top + s * 0.18f)
                    path.lineTo(left + s * 0.80f, cy)
                    path.lineTo(left + s * 0.28f, top + s * 0.82f)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                Type.PIN, Type.UNPIN -> {
                    // Clean vertical push-pin with optional slash for unpin
                    path.moveTo(left + s * 0.34f, top + s * 0.20f)
                    path.lineTo(left + s * 0.66f, top + s * 0.20f)
                    path.lineTo(left + s * 0.60f, top + s * 0.48f)
                    path.lineTo(left + s * 0.72f, top + s * 0.58f)
                    path.lineTo(left + s * 0.28f, top + s * 0.58f)
                    path.lineTo(left + s * 0.40f, top + s * 0.48f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(cx, top + s * 0.58f, cx, top + s * 0.86f, strokePaint)
                    if (type == Type.UNPIN) {
                        canvas.drawLine(left + s * 0.18f, top + s * 0.18f, left + s * 0.82f, top + s * 0.82f, strokePaint)
                    }
                }
                Type.MOVE -> {
                    val pad = s * 0.16f
                    val arm = s * 0.12f
                    canvas.drawLine(left + pad, cy, left + s - pad, cy, strokePaint)
                    canvas.drawLine(cx, top + pad, cx, top + s - pad, strokePaint)
                    // Left arrow
                    canvas.drawLine(left + pad, cy, left + pad + arm, cy - arm, strokePaint)
                    canvas.drawLine(left + pad, cy, left + pad + arm, cy + arm, strokePaint)
                    // Right arrow
                    canvas.drawLine(left + s - pad, cy, left + s - pad - arm, cy - arm, strokePaint)
                    canvas.drawLine(left + s - pad, cy, left + s - pad - arm, cy + arm, strokePaint)
                    // Up arrow
                    canvas.drawLine(cx, top + pad, cx - arm, top + pad + arm, strokePaint)
                    canvas.drawLine(cx, top + pad, cx + arm, top + pad + arm, strokePaint)
                    // Down arrow
                    canvas.drawLine(cx, top + s - pad, cx - arm, top + s - pad - arm, strokePaint)
                    canvas.drawLine(cx, top + s - pad, cx + arm, top + s - pad - arm, strokePaint)
                }
                Type.HIDE -> {
                    path.moveTo(left + s * 0.12f, cy)
                    path.quadTo(cx, top + s * 0.18f, left + s * 0.88f, cy)
                    path.quadTo(cx, top + s * 0.82f, left + s * 0.12f, cy)
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(cx, cy, s * 0.11f, strokePaint)
                    canvas.drawLine(left + s * 0.18f, top + s * 0.18f, left + s * 0.82f, top + s * 0.82f, strokePaint)
                }
                Type.INFO -> {
                    canvas.drawCircle(cx, cy, s * 0.38f, strokePaint)
                    canvas.drawCircle(cx, top + s * 0.33f, s * 0.048f, fillPaint)
                    canvas.drawLine(cx, top + s * 0.46f, cx, top + s * 0.69f, strokePaint)
                }
                Type.MUSIC -> {
                    canvas.drawLine(left + s * 0.36f, top + s * 0.68f, left + s * 0.36f, top + s * 0.24f, strokePaint)
                    canvas.drawLine(left + s * 0.72f, top + s * 0.60f, left + s * 0.72f, top + s * 0.18f, strokePaint)
                    canvas.drawLine(left + s * 0.36f, top + s * 0.24f, left + s * 0.72f, top + s * 0.18f, strokePaint)
                    canvas.drawCircle(left + s * 0.28f, top + s * 0.72f, s * 0.10f, fillPaint)
                    canvas.drawCircle(left + s * 0.64f, top + s * 0.64f, s * 0.10f, fillPaint)
                }
                Type.GALLERY -> {
                    arcRect.set(left + s * 0.14f, top + s * 0.20f, left + s * 0.86f, top + s * 0.80f)
                    canvas.drawRoundRect(arcRect, s * 0.10f, s * 0.10f, strokePaint)
                    path.moveTo(left + s * 0.22f, top + s * 0.70f)
                    path.lineTo(left + s * 0.42f, top + s * 0.46f)
                    path.lineTo(left + s * 0.56f, top + s * 0.60f)
                    path.lineTo(left + s * 0.68f, top + s * 0.48f)
                    path.lineTo(left + s * 0.80f, top + s * 0.70f)
                    canvas.drawPath(path, strokePaint)
                }
                Type.BLUETOOTH -> {
                    path.moveTo(left + s * 0.28f, top + s * 0.30f)
                    path.lineTo(left + s * 0.72f, top + s * 0.68f)
                    path.lineTo(cx, top + s * 0.86f)
                    path.lineTo(cx, top + s * 0.14f)
                    path.lineTo(left + s * 0.72f, top + s * 0.32f)
                    path.lineTo(left + s * 0.28f, top + s * 0.70f)
                    canvas.drawPath(path, strokePaint)
                }
                Type.TRASH -> {
                    canvas.drawLine(left + s * 0.20f, top + s * 0.26f, left + s * 0.80f, top + s * 0.26f, strokePaint)
                    canvas.drawLine(left + s * 0.38f, top + s * 0.16f, left + s * 0.62f, top + s * 0.16f, strokePaint)
                    path.moveTo(left + s * 0.27f, top + s * 0.26f)
                    path.lineTo(left + s * 0.31f, top + s * 0.82f)
                    path.lineTo(left + s * 0.69f, top + s * 0.82f)
                    path.lineTo(left + s * 0.73f, top + s * 0.26f)
                    canvas.drawPath(path, strokePaint)
                    canvas.drawLine(left + s * 0.43f, top + s * 0.42f, left + s * 0.43f, top + s * 0.68f, strokePaint)
                    canvas.drawLine(left + s * 0.57f, top + s * 0.42f, left + s * 0.57f, top + s * 0.68f, strokePaint)
                }
                Type.FOLDER -> {
                    path.moveTo(left + s * 0.14f, top + s * 0.26f)
                    path.lineTo(left + s * 0.42f, top + s * 0.26f)
                    path.lineTo(left + s * 0.50f, top + s * 0.35f)
                    path.lineTo(left + s * 0.86f, top + s * 0.35f)
                    path.lineTo(left + s * 0.86f, top + s * 0.78f)
                    path.lineTo(left + s * 0.14f, top + s * 0.78f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }
                Type.USER -> {
                    canvas.drawCircle(cx, top + s * 0.33f, s * 0.16f, strokePaint)
                    arcRect.set(left + s * 0.20f, top + s * 0.54f, left + s * 0.80f, top + s * 1.02f)
                    canvas.drawArc(arcRect, 180f, 180f, false, strokePaint)
                }
                Type.LOCK -> {
                    arcRect.set(left + s * 0.24f, top + s * 0.46f, left + s * 0.76f, top + s * 0.84f)
                    canvas.drawRoundRect(arcRect, s * 0.08f, s * 0.08f, strokePaint)
                    arcRect.set(left + s * 0.33f, top + s * 0.18f, left + s * 0.67f, top + s * 0.58f)
                    canvas.drawArc(arcRect, 180f, 180f, false, strokePaint)
                    canvas.drawLine(left + s * 0.33f, top + s * 0.38f, left + s * 0.33f, top + s * 0.46f, strokePaint)
                    canvas.drawLine(left + s * 0.67f, top + s * 0.38f, left + s * 0.67f, top + s * 0.46f, strokePaint)
                    canvas.drawCircle(cx, top + s * 0.65f, s * 0.045f, fillPaint)
                }
            }
        }
    }
}

/**
 * 5-bar glowing white animated audio waveform for Screen 5 ("Now Playing" idle pill).
 * Locked to exact 20ms frame multiples (1200ms cycle = 60 frames @ 50fps), zero per-frame allocations.
 */
class AudioWaveformView(context: Context) : View(context) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val barRect = RectF()
    private val phaseOffsets = floatArrayOf(0f, 1.15f, 2.3f, 3.45f, 4.6f)
    private val baseWeights = floatArrayOf(0.45f, 0.82f, 1.0f, 0.74f, 0.48f)
    private var animPhase = 0f
    private var animator: ValueAnimator? = null
    private var shouldAnimate = false
    private var thermalRegistered = false
    private val thermalListener: (com.auratv.launcher.glass.ThermalGuard.ThermalTier) -> Unit = { _ ->
        if (com.auratv.launcher.glass.ThermalGuard.shouldPauseAmbientMotion) {
            stopAnimator()
        } else if (shouldAnimate && isAttachedToWindow && isShown && hasWindowFocus()) {
            startAnimator()
        }
    }

    fun setAnimating(active: Boolean) {
        shouldAnimate = active
        if (active && isAttachedToWindow && isShown && hasWindowFocus()) {
            startAnimator()
        } else {
            stopAnimator()
        }
    }

    private fun startAnimator() {
        if (animator != null || !TvDisplayMotion.areAnimationsEnabled()) return
        if (com.auratv.launcher.glass.ThermalGuard.shouldPauseAmbientMotion) return
        animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = 1200L // 60 frames @ 50fps
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                animPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimator() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!thermalRegistered) {
            com.auratv.launcher.glass.ThermalGuard.addListener(thermalListener)
            thermalRegistered = true
        }
        if (shouldAnimate && isShown && hasWindowFocus()) startAnimator()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && shouldAnimate && isAttachedToWindow && isShown) {
            startAnimator()
        } else if (!hasWindowFocus) {
            stopAnimator()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && shouldAnimate && isAttachedToWindow && hasWindowFocus()) {
            startAnimator()
        } else if (!isVisible) {
            stopAnimator()
        }
    }

    override fun onDetachedFromWindow() {
        if (thermalRegistered) {
            com.auratv.launcher.glass.ThermalGuard.removeListener(thermalListener)
            thermalRegistered = false
        }
        stopAnimator()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val count = 5
        val barW = (w / (count * 2f - 1f)).coerceAtLeast(2f)
        val gap = barW
        val cy = h * 0.5f
        for (i in 0 until count) {
            val wave = 0.35f + 0.65f * ((sin((animPhase + phaseOffsets[i]).toDouble()).toFloat() + 1f) * 0.5f)
            val minBarH = minOf(barW * 1.4f, h)
            val barH = (h * baseWeights[i] * wave).coerceIn(minBarH, h)
            val x = i * (barW + gap)
            barRect.set(x, cy - barH * 0.5f, x + barW, cy + barH * 0.5f)
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, barPaint)
        }
    }
}
