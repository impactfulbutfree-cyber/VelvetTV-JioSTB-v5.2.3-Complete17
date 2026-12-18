package com.auratv.launcher.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import com.auratv.launcher.data.PrefsStore

/**
 * Full-screen non-focusable corner-bracket overlay shown live while calibrating
 * TV Overscan / Safe-Area inset padding (0%..8%) in Glass Lab.
 * Includes a centered zero-allocation safe-area dimension readout badge.
 */
class OverscanGuideOverlayView(context: Context) : View(context) {

    data class SafeAreaMetrics(
        val padX: Int,
        val padY: Int,
        val safeWidth: Int,
        val safeHeight: Int,
        val insetPercent: Int
    )

    companion object {
        fun computeSafeAreaMetrics(screenW: Int, screenH: Int, insetPercent: Int): SafeAreaMetrics {
            val safeScreenW = screenW.coerceAtLeast(0)
            val safeScreenH = screenH.coerceAtLeast(0)
            val clampedPct = insetPercent.coerceIn(0, 8)
            val (padX, padY) = PrefsStore.computeOverscanPx(safeScreenW, safeScreenH, clampedPct)
            val safeW = (safeScreenW - padX * 2).coerceAtLeast(0)
            val safeH = (safeScreenH - padY * 2).coerceAtLeast(0)
            return SafeAreaMetrics(
                padX = padX,
                padY = padY,
                safeWidth = safeW,
                safeHeight = safeH,
                insetPercent = clampedPct
            )
        }
    }

    private var insetX: Int = 0
    private var insetY: Int = 0
    private var insetPercent: Int = 0
    private var cachedReadoutText: String = "Safe Area: 0%  •  0×0 px"
    private var lastW: Int = -1
    private var lastH: Int = -1

    private var d: Float = context.resources.displayMetrics.density

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(135, 239, 201, 120)
    }

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        color = AuraDesignSystem.ACCENT_GOLD_BRIGHT
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(224, 16, 14, 12)
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = AuraDesignSystem.ACCENT_GOLD
    }

    private val readoutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AuraDesignSystem.TEXT_PRIMARY
        typeface = AuraDesignSystem.TYPE_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val pillRect = RectF()
    private val fontMetrics = Paint.FontMetrics()

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
        refreshDensityMetrics()
    }

    private fun refreshDensityMetrics() {
        d = resources.displayMetrics.density.coerceAtLeast(1f)
        borderPaint.strokeWidth = (1.5f * d).coerceAtLeast(1.5f)
        borderPaint.pathEffect = DashPathEffect(floatArrayOf(8f * d, 6f * d), 0f)
        bracketPaint.strokeWidth = (3.5f * d).coerceAtLeast(3f)
        pillStrokePaint.strokeWidth = (1.5f * d).coerceAtLeast(1.5f)
        readoutTextPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            14f,
            resources.displayMetrics
        ).coerceAtLeast(14f * d)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshDensityMetrics()
        invalidate()
    }

    fun setOverscanInsets(padX: Int, padY: Int, percent: Int) {
        val clampedX = padX.coerceAtLeast(0)
        val clampedY = padY.coerceAtLeast(0)
        val clampedPct = percent.coerceIn(0, 8)
        if (insetX != clampedX || insetY != clampedY || insetPercent != clampedPct) {
            insetX = clampedX
            insetY = clampedY
            insetPercent = clampedPct
            updateReadoutText()
            invalidate()
        }
    }

    private fun updateReadoutText() {
        val safeW = (width - insetX * 2).coerceAtLeast(0)
        val safeH = (height - insetY * 2).coerceAtLeast(0)
        cachedReadoutText = "Safe Area: $insetPercent%  •  ${safeW}×${safeH} px"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            updateReadoutText()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val halfStroke = bracketPaint.strokeWidth * 0.5f
        val left = insetX.toFloat().coerceAtLeast(halfStroke)
        val top = insetY.toFloat().coerceAtLeast(halfStroke)
        val right = (w - insetX.toFloat()).coerceAtMost(w - halfStroke)
        val bottom = (h - insetY.toFloat()).coerceAtMost(h - halfStroke)
        if (right <= left || bottom <= top) return

        canvas.drawRect(left, top, right, bottom, borderPaint)

        val arm = (36f * d).coerceAtMost((right - left) * 0.25f).coerceAtMost((bottom - top) * 0.25f)

        // Top-Left corner bracket
        canvas.drawLine(left, top, left + arm, top, bracketPaint)
        canvas.drawLine(left, top, left, top + arm, bracketPaint)

        // Top-Right corner bracket
        canvas.drawLine(right, top, right - arm, top, bracketPaint)
        canvas.drawLine(right, top, right, top + arm, bracketPaint)

        // Bottom-Left corner bracket
        canvas.drawLine(left, bottom, left + arm, bottom, bracketPaint)
        canvas.drawLine(left, bottom, left, bottom - arm, bracketPaint)

        // Bottom-Right corner bracket
        canvas.drawLine(right, bottom, right - arm, bottom, bracketPaint)
        canvas.drawLine(right, bottom, right, bottom - arm, bracketPaint)

        // Centered zero-allocation live safe-area readout pill
        val textW = readoutTextPaint.measureText(cachedReadoutText)
        readoutTextPaint.getFontMetrics(fontMetrics)
        val textH = fontMetrics.descent - fontMetrics.ascent
        val padH = 22f * d
        val padV = 12f * d
        val pillW = (textW + padH * 2f).coerceAtMost((right - left - 16f * d).coerceAtLeast(textW))
        val pillH = textH + padV * 2f
        val cx = (left + right) * 0.5f
        val cy = top + 46f * d + pillH * 0.5f
        val radius = pillH * 0.5f

        pillRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f)
        canvas.drawRoundRect(pillRect, radius, radius, pillBgPaint)
        canvas.drawRoundRect(pillRect, radius, radius, pillStrokePaint)
        val baselineY = cy - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(cachedReadoutText, cx, baselineY, readoutTextPaint)
    }
}
