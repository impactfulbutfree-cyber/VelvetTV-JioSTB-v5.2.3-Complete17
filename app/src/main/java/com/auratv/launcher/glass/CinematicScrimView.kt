package com.auratv.launcher.glass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import android.view.View
import kotlin.math.max

/**
 * Aura Prism Adaptive Cinematic Scrim — pre-baked into a single 240x135 (~129 KB) bilinear-upscaled
 * bitmap so full-screen vignette + top/bottom contrast veils execute in ONE texture blit per frame
 * instead of 3 full-screen radial/linear fragment shader passes on 2 GB RAM STBs.
 */
class CinematicScrimView(context: Context) : View(context) {

    var oneLineZenMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                rebuildBakedScrim()
                invalidate()
            }
        }

    private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val dstRect = Rect()
    private var bakedScrim: Bitmap? = null
    private var bakedZenMode: Boolean? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (bakedScrim == null || bakedScrim?.isRecycled == true) {
            rebuildBakedScrim()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dstRect.set(0, 0, w, h)
        if (w > 0 && h > 0 && (bakedScrim == null || bakedScrim?.isRecycled == true)) {
            rebuildBakedScrim()
        }
    }

    override fun onDetachedFromWindow() {
        val old = bakedScrim
        bakedScrim = null
        bakedZenMode = null
        if (old != null && !old.isRecycled && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            runCatching { old.recycle() }
        }
        super.onDetachedFromWindow()
    }

    private fun rebuildBakedScrim() {
        val zen = oneLineZenMode
        val existing = bakedScrim
        if (existing != null && !existing.isRecycled && bakedZenMode == zen) return

        val bw = BAKED_WIDTH
        val bh = BAKED_HEIGHT
        val w = bw.toFloat()
        val h = bh.toFloat()

        val bmp = runCatching {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return

        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        val topAlpha = if (zen) 42 else 74
        val bottomMidAlpha = if (zen) 32 else 68
        val bottomEdgeAlpha = if (zen) 126 else 184

        if (!zen) {
            paint.shader = RadialGradient(
                w * 0.5f,
                h * 0.46f,
                max(w, h) * 0.68f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(26, 6, 5, 6),
                    Color.argb(74, 5, 4, 6)
                ),
                floatArrayOf(0.55f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }

        paint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.17f,
            intArrayOf(
                Color.argb(topAlpha, 6, 5, 5),
                Color.argb(topAlpha / 3, 6, 5, 5),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.17f, paint)

        paint.shader = LinearGradient(
            0f, h * 0.66f, 0f, h,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(bottomMidAlpha, 6, 8, 14),
                Color.argb(bottomEdgeAlpha, 4, 6, 10)
            ),
            floatArrayOf(0f, 0.54f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.66f, w, h, paint)

        val old = bakedScrim
        bakedScrim = bmp
        bakedZenMode = zen
        if (old != null && old !== bmp && !old.isRecycled && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            postDelayed({
                if (old !== bakedScrim && !old.isRecycled) {
                    runCatching { old.recycle() }
                }
            }, 200L)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val bmp = bakedScrim?.takeIf { !it.isRecycled } ?: return
        dstRect.set(0, 0, width, height)
        canvas.drawBitmap(bmp, null, dstRect, blitPaint)
    }

    companion object {
        private const val BAKED_WIDTH = 240
        private const val BAKED_HEIGHT = 135
    }
}
