package com.auratv.launcher.glass

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import com.auratv.launcher.model.FocusGlowMode
import com.auratv.launcher.model.GlassMaterial
import com.auratv.launcher.ui.TvDisplayMotion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Aura Prism — Spatial Liquid Glass Surface dedicated to 1080p @ 50Hz/60Hz TVs & 2 GB RAM STBs.
 *
 * GPU optimizations:
 * - Zero `canvas.clipPath()` calls: renders rounded blurred backdrop via `BitmapShader` + subpixel
 *   `Matrix` in `canvas.drawRoundRect()`, eliminating stencil FBO switches and 8px truncation jitter.
 * - Uses hardware `ViewOutlineProvider` + `clipToOutline` when `clipChildrenToGlassBounds = true`.
 * - Zero per-view `WindowManager` IPC and zero global `ViewTreeObserver` scroll listeners.
 * - Lazy shader allocation sharing one `SweepGradient`, skipping interior shaders on opaque banners,
 *   and collapsing decorative highlight passes on low-RAM STBs.
 * - Auto-settles continuous focus glow after 6s idle so resting GPU draw load drops to 0 fps.
 */
class LiquidGlassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var overrideCornerRadiusDp: Float? = null
        set(value) {
            if (field != value) {
                field = value
                lastAppliedCornerRadiusDp = effectiveCornerRadiusDp()
                invalidateOutline()
                invalidate()
            }
        }
    var cornerRadiusScale: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                lastAppliedCornerRadiusDp = effectiveCornerRadiusDp()
                invalidateOutline()
                invalidate()
            }
        }
    var focusScale: Float = 1.07f
    var focusLiftDp: Float = 4f
    var enableFocusScale: Boolean = true
    var isActiveHighlight: Boolean = false
    var isLuminousPill: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) {
                    glintSweepAnimator?.cancel()
                    glintSweepAnimator = null
                    glintSweepProgress = -1f
                }
                invalidate()
            }
        }
    var isNestedPill: Boolean = false
    var showTopSpecularGlint: Boolean = true
    var customGlowColor: Int? = null
    var prismaticEdgeOnActive: Boolean = false
    var drawBorderOverChildren: Boolean = false
    var clipChildrenToGlassBounds: Boolean = false
        set(value) {
            field = value
            clipToOutline = value
            if (value) invalidateOutline()
        }
    var restingBorderAlphaOverride: Int? = null
    var isOpaqueContentCovered: Boolean = false

    private val cachedDensity: Float = resources.displayMetrics.density

    private val isLowRamBox: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        WallpaperGenerator.isLowRamEnvironment(context.applicationContext)
    }

    private val boundsRect = RectF()
    private val borderRect = RectF()
    private val haloRect = RectF()
    private val topBloomRect = RectF()
    private val locationOnScreen = IntArray(2)
    private val backdropMatrix = Matrix()
    private val prismMatrix = Matrix()
    private val shineMatrix = Matrix()
    private val floorGlowMatrix = Matrix()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private val focusInnerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val topBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private val topGlintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.35f)
        strokeCap = Paint.Cap.ROUND
    }
    private val topInnerHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
    }
    private val bottomBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
    }
    private val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(6.5f)
    }
    private val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
    }
    private val focusInnerKeylinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.0f)
    }
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val luminousFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val floorGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private val floorGlowTargetPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }

    private var cachedBlurredBitmap: Bitmap? = null
    private var cachedBackdropShader: BitmapShader? = null
    private var locationDirty = true
    private var lastLocScaleX = Float.NaN
    private var lastLocScaleY = Float.NaN
    private var lastLocTranslationX = Float.NaN
    private var lastLocTranslationY = Float.NaN
    private var lastBackdropBitmap: Bitmap? = null
    private var lastBackdropLeft = Float.NaN
    private var lastBackdropTop = Float.NaN
    private var lastBackdropScaleX = Float.NaN
    private var lastBackdropScaleY = Float.NaN
    private var lastBackdropScreenW = Float.NaN
    private var lastBackdropScreenH = Float.NaN

    private var glowPhase = 0f
    private var glowAnimator: ValueAnimator? = null
    private var activeGlowMode: FocusGlowMode? = null
    private var glowIdlePaused = false
    private var glowVsyncToggle = false

    private var focusProgress = 0f
    private var focusProgressAnimator: ValueAnimator? = null

    private var glintSweepProgress = -1f
    private var glintSweepAnimator: ValueAnimator? = null

    private var shaderWidth = -1
    private var shaderHeight = -1
    private var lastShadersW = -1
    private var lastShadersH = -1
    private var lastShadersOpaque = false
    private var lastShadersLuminous = false
    private var interiorShadersBuilt = false
    private var lastAppliedCornerRadiusDp = Float.NaN
    private var cachedScreenW = 1920f
    private var cachedScreenH = 1080f

    private var prismShader: SweepGradient? = null
    private var shineShader: LinearGradient? = null
    private var borderShader: LinearGradient? = null

    private var targetFloorGlowX: Float = -1f
    private var currentFloorGlowX: Float = -1f
    private var floorGlowStartColor: Int = Color.TRANSPARENT
    private var floorGlowTargetColor: Int = Color.TRANSPARENT
    private var floorGlowBlendFraction: Float = 1f
    private var floorGlowStartFilterColor: Int = Color.TRANSPARENT
    private var floorGlowTargetFilterColor: Int = Color.TRANSPARENT
    private var floorGlowShaderHeight: Int = -1
    private var floorGlowShader: RadialGradient? = null
    private var floorGlowAnimator: ValueAnimator? = null

    private val idleGlowStopRunnable = Runnable {
        if (glowAnimator != null) {
            glowAnimator?.cancel()
            glowAnimator = null
            glowIdlePaused = true
            glowPhase = 0.72f // Rest at luminous calm highlight with 0 fps GPU redraw
            invalidate()
        }
    }

    /**
     * Allows scroll containers (e.g. RecyclerView) to notify visible glass tiles when scroll
     * position changes without registering global ViewTreeObserver listeners on every view.
     */
    private fun updateCachedLocationOnScreen() {
        if (isAttachedToWindow) {
            getLocationOnScreen(locationOnScreen)
            locationDirty = false
        } else {
            locationDirty = true
        }
    }

    fun refreshBackdropPosition() {
        updateCachedLocationOnScreen()
        if (isAttachedToWindow && isShown && !isLuminousPill && !isOpaqueContentCovered && !LiquidGlassEngine.isBlurEffectivelyReduced()) {
            invalidate()
        }
    }

    fun setFloorGlow(centerX: Float, color: Int) {
        if (centerX < 0f || color == Color.TRANSPARENT) {
            if (targetFloorGlowX < 0f && floorGlowTargetColor == Color.TRANSPARENT) return
            floorGlowAnimator?.cancel()
            floorGlowAnimator = null
            targetFloorGlowX = -1f
            currentFloorGlowX = -1f
            floorGlowStartColor = Color.TRANSPARENT
            floorGlowTargetColor = Color.TRANSPARENT
            floorGlowBlendFraction = 1f
            invalidate()
            return
        }

        val currentDominantColor = when {
            floorGlowTargetColor == Color.TRANSPARENT -> color
            floorGlowBlendFraction < 0.5f && floorGlowStartColor != Color.TRANSPARENT -> floorGlowStartColor
            else -> floorGlowTargetColor
        }
        val colorChanged = floorGlowTargetColor != color || floorGlowStartColor != color || floorGlowBlendFraction < 1f

        if (currentFloorGlowX < 0f || !isAttachedToWindow || !isShown || !TvDisplayMotion.areAnimationsEnabled()) {
            floorGlowAnimator?.cancel()
            floorGlowAnimator = null
            targetFloorGlowX = centerX
            currentFloorGlowX = centerX
            floorGlowStartColor = color
            floorGlowTargetColor = color
            floorGlowBlendFraction = 1f
            rebuildFloorGlowShader()
            invalidate()
            return
        }

        if (abs(centerX - targetFloorGlowX) < 1f && !colorChanged) {
            return
        }

        val startX = currentFloorGlowX
        val sameTargetColor = floorGlowTargetColor == color
        targetFloorGlowX = centerX
        if (sameTargetColor) {
            if (floorGlowStartColor == Color.TRANSPARENT) {
                floorGlowStartColor = color
            }
        } else {
            floorGlowStartColor = currentDominantColor
            floorGlowTargetColor = color
            floorGlowBlendFraction = if (currentDominantColor == color) 1f else 0f
        }
        val startBlend = floorGlowBlendFraction.coerceIn(0f, 1f)
        rebuildFloorGlowShader()
        floorGlowAnimator?.cancel()
        floorGlowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE)
            interpolator = TvDisplayMotion.EASE_OUT_QUINT
            addUpdateListener { anim ->
                val frac = anim.animatedValue as Float
                currentFloorGlowX = startX + (centerX - startX) * frac
                if (floorGlowStartColor != floorGlowTargetColor) {
                    floorGlowBlendFraction = startBlend + (1f - startBlend) * frac
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (floorGlowAnimator === animation) floorGlowAnimator = null
                }
            })
            start()
        }
    }

    private fun rebuildFloorGlowShader() {
        val activeTarget = floorGlowTargetColor
        if (activeTarget != Color.TRANSPARENT && width > 0 && height > 0) {
            if (floorGlowShader == null || floorGlowShaderHeight != height) {
                val r = dp(116f).coerceAtLeast(1f)
                val shader = RadialGradient(
                    0f, height.toFloat(), r,
                    intArrayOf(
                        Color.argb(112, 255, 255, 255),
                        Color.argb(38, 255, 255, 255),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                floorGlowShader = shader
                floorGlowShaderHeight = height
                floorGlowPaint.shader = shader
                floorGlowTargetPaint.shader = shader
            }
            val activeStart = if (floorGlowStartColor != Color.TRANSPARENT) floorGlowStartColor else activeTarget
            if (floorGlowStartFilterColor != activeStart) {
                floorGlowStartFilterColor = activeStart
                floorGlowPaint.colorFilter = PorterDuffColorFilter(
                    Color.rgb(Color.red(activeStart), Color.green(activeStart), Color.blue(activeStart)),
                    PorterDuff.Mode.SRC_IN
                )
            }
            if (floorGlowTargetFilterColor != activeTarget) {
                floorGlowTargetFilterColor = activeTarget
                floorGlowTargetPaint.colorFilter = PorterDuffColorFilter(
                    Color.rgb(Color.red(activeTarget), Color.green(activeTarget), Color.blue(activeTarget)),
                    PorterDuff.Mode.SRC_IN
                )
            }
        } else {
            floorGlowShader = null
            floorGlowStartFilterColor = Color.TRANSPARENT
            floorGlowTargetFilterColor = Color.TRANSPARENT
            floorGlowShaderHeight = -1
            floorGlowPaint.shader = null
            floorGlowPaint.colorFilter = null
            floorGlowTargetPaint.shader = null
            floorGlowTargetPaint.colorFilter = null
        }
    }

    private fun refreshFullScreenSize() {
        val (sw, sh) = TvDisplayMotion.getCachedScreenSize(context)
        cachedScreenW = sw.toFloat()
        cachedScreenH = sh.toFloat()
    }

    private fun effectiveCornerRadiusDp(): Float =
        overrideCornerRadiusDp ?: (LiquidGlassEngine.config.cornerRadius * cornerRadiusScale)

    private val engineRefreshRunnable = Runnable {
        if (isAttachedToWindow && isShown) {
            if (isFocused && hasWindowFocus() && activeGlowMode != effectiveGlowMode()) {
                startGlowAnimation()
            }
            if (overrideCornerRadiusDp == null) {
                val currentRadiusDp = effectiveCornerRadiusDp()
                if (currentRadiusDp != lastAppliedCornerRadiusDp) {
                    lastAppliedCornerRadiusDp = currentRadiusDp
                    invalidateOutline()
                    for (i in 0 until childCount) {
                        getChildAt(i).invalidateOutline()
                    }
                }
            }
            invalidate()
        }
    }

    private val engineListener: () -> Unit = {
        val currentBlurred = LiquidGlassEngine.blurredBackdrop
        if (currentBlurred == null || currentBlurred !== cachedBlurredBitmap) {
            clearCachedBackdropShader()
        }
        if (isAttachedToWindow && isShown) {
            removeCallbacks(engineRefreshRunnable)
            post(engineRefreshRunnable)
        }
    }

    init {
        setWillNotDraw(false)
        clipToPadding = false
        clipChildren = false
        elevation = dp(2f)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width <= 0 || view.height <= 0) return
                val radiusPx = computeRadiusPx(view.width.toFloat(), view.height.toFloat())
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
    }

    private fun computeRadiusPx(w: Float, h: Float): Float {
        val cfg = LiquidGlassEngine.config
        return dp(overrideCornerRadiusDp ?: (cfg.cornerRadius * cornerRadiusScale))
            .coerceAtMost(min(w, h) * 0.5f)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateCachedLocationOnScreen()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            refreshFullScreenSize()
            lastAppliedCornerRadiusDp = effectiveCornerRadiusDp()
            invalidateOutline()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshFullScreenSize()
        updateCachedLocationOnScreen()
        LiquidGlassEngine.addListener(engineListener)
        lastAppliedCornerRadiusDp = effectiveCornerRadiusDp()
        invalidateOutline()
        for (i in 0 until childCount) {
            getChildAt(i).invalidateOutline()
        }
        focusProgress = if (isFocused) 1f else 0f
        if (enableFocusScale) {
            if (isFocused) {
                scaleX = focusScale
                scaleY = focusScale
                translationY = -dp(focusLiftDp)
                translationZ = dp(12f)
            } else {
                scaleX = 1f
                scaleY = 1f
                translationY = 0f
                translationZ = 0f
            }
        }
        if (isFocused && hasWindowFocus() && isShown) {
            startGlowAnimation()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        LiquidGlassEngine.removeListener(engineListener)
        removeCallbacks(engineRefreshRunnable)
        removeCallbacks(idleGlowStopRunnable)
        animate().cancel()
        stopGlowAnimation()
        glintSweepAnimator?.cancel()
        glintSweepAnimator = null
        glintSweepProgress = -1f
        focusProgressAnimator?.cancel()
        focusProgressAnimator = null
        floorGlowAnimator?.cancel()
        floorGlowAnimator = null
        focusProgress = 0f
        clearCachedBackdropShader()
        locationDirty = true
        if (enableFocusScale) {
            scaleX = 1f
            scaleY = 1f
            translationY = 0f
            translationZ = 0f
        }
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            pauseAllAnimators()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            focusProgress = if (isFocused) 1f else 0f
            if (enableFocusScale) {
                if (isFocused) {
                    scaleX = focusScale
                    scaleY = focusScale
                    translationY = -dp(focusLiftDp)
                    translationZ = dp(12f)
                } else {
                    scaleX = 1f
                    scaleY = 1f
                    translationY = 0f
                    translationZ = 0f
                }
            }
            currentFloorGlowX = targetFloorGlowX
            if (floorGlowBlendFraction < 1f || floorGlowStartColor != floorGlowTargetColor) {
                floorGlowStartColor = floorGlowTargetColor
                floorGlowBlendFraction = 1f
                rebuildFloorGlowShader()
            }
            if (overrideCornerRadiusDp == null) {
                lastAppliedCornerRadiusDp = effectiveCornerRadiusDp()
                invalidateOutline()
                for (i in 0 until childCount) {
                    getChildAt(i).invalidateOutline()
                }
            }
            if (isFocused && hasWindowFocus() && isAttachedToWindow) {
                startGlowAnimation()
            }
            invalidate()
        } else {
            pauseAllAnimators()
        }
    }

    private fun pauseAllAnimators() {
        removeCallbacks(idleGlowStopRunnable)
        animate().cancel()
        stopGlowAnimation()
        glintSweepAnimator?.cancel()
        glintSweepAnimator = null
        glintSweepProgress = -1f
        focusProgressAnimator?.cancel()
        focusProgressAnimator = null
        floorGlowAnimator?.cancel()
        floorGlowAnimator = null
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            focusProgress = if (isFocused) 1f else 0f
            if (enableFocusScale) {
                if (isFocused) {
                    scaleX = focusScale
                    scaleY = focusScale
                    translationY = -dp(focusLiftDp)
                    translationZ = dp(12f)
                } else {
                    scaleX = 1f
                    scaleY = 1f
                    translationY = 0f
                    translationZ = 0f
                }
            }
            currentFloorGlowX = targetFloorGlowX
            if (floorGlowBlendFraction < 1f || floorGlowStartColor != floorGlowTargetColor) {
                floorGlowStartColor = floorGlowTargetColor
                floorGlowBlendFraction = 1f
                rebuildFloorGlowShader()
            }
            if (isFocused && isAttachedToWindow && isShown) {
                startGlowAnimation()
            } else {
                stopGlowAnimation()
            }
        } else {
            pauseAllAnimators()
            focusProgress = if (isFocused) 1f else 0f
            if (enableFocusScale) {
                scaleX = if (isFocused) focusScale else 1f
                scaleY = if (isFocused) focusScale else 1f
                translationY = if (isFocused) -dp(focusLiftDp) else 0f
                translationZ = if (isFocused) dp(12f) else 0f
            }
        }
        invalidate()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        val animateMotion = TvDisplayMotion.areAnimationsEnabled()
        if (enableFocusScale) {
            animate().cancel()
            val targetScale = if (gainFocus) focusScale else 1f
            val targetTy = if (gainFocus) -dp(focusLiftDp) else 0f
            val targetTz = if (gainFocus) dp(12f) else 0f
            if (!animateMotion) {
                scaleX = targetScale
                scaleY = targetScale
                translationY = targetTy
                translationZ = targetTz
            } else {
                animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .translationY(targetTy)
                    .translationZ(targetTz)
                    .setDuration(TvDisplayMotion.quantizeToActiveDisplay(if (gainFocus) TvDisplayMotion.DUR_FOCUS else TvDisplayMotion.DUR_CARD_FADE))
                    .setInterpolator(if (gainFocus) TvDisplayMotion.SPRING_SETTLE else TvDisplayMotion.EASE_OUT_QUINT)
                    .start()
            }
        }

        focusProgressAnimator?.cancel()
        focusProgressAnimator = null
        val targetProgress = if (gainFocus) 1f else 0f
        if (animateMotion && isAttachedToWindow && isShown) {
            focusProgressAnimator = ValueAnimator.ofFloat(focusProgress, targetProgress).apply {
                duration = TvDisplayMotion.quantizeToActiveDisplay(if (gainFocus) TvDisplayMotion.DUR_FOCUS else TvDisplayMotion.DUR_CARD_FADE)
                interpolator = TvDisplayMotion.EASE_OUT_QUINT
                addUpdateListener { anim ->
                    focusProgress = anim.animatedValue as Float
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (focusProgressAnimator === animation) focusProgressAnimator = null
                    }
                })
                start()
            }
        } else {
            focusProgress = targetProgress
        }

        if (gainFocus && isAttachedToWindow && hasWindowFocus() && isShown) {
            startGlowAnimation()
            triggerFocusSpecularGlint()
        } else {
            stopGlowAnimation()
            glintSweepAnimator?.cancel()
            glintSweepAnimator = null
            glintSweepProgress = -1f
        }
        invalidate()
    }

    private fun triggerFocusSpecularGlint() {
        glintSweepAnimator?.cancel()
        glintSweepAnimator = null
        val cfg = LiquidGlassEngine.config
        if (isLowRamBox ||
            !TvDisplayMotion.areAnimationsEnabled() ||
            ThermalGuard.shouldForceReduceBlur ||
            cfg.focusGlow == FocusGlowMode.NONE ||
            isLuminousPill
        ) {
            glintSweepProgress = -1f
            return
        }
        glintSweepProgress = 0f
        glintSweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TvDisplayMotion.quantizeToActiveDisplay(260L)
            interpolator = TvDisplayMotion.EASE_OUT_QUINT
            addUpdateListener { anim ->
                glintSweepProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (glintSweepAnimator === animation) glintSweepAnimator = null
                    glintSweepProgress = -1f
                    invalidate()
                }
            })
            start()
        }
    }

    private fun effectiveGlowMode(): FocusGlowMode =
        if (!TvDisplayMotion.areAnimationsEnabled() || ThermalGuard.shouldForceReduceBlur) {
            FocusGlowMode.NONE
        } else {
            LiquidGlassEngine.config.focusGlow
        }

    private fun startGlowAnimation() {
        stopGlowAnimation()
        val mode = effectiveGlowMode()
        activeGlowMode = mode
        if (mode == FocusGlowMode.NONE) return
        val baseDurationMs = when (mode) {
            FocusGlowMode.BREATH -> 2000L
            FocusGlowMode.PULSE -> 1200L
            FocusGlowMode.SHINE -> 1400L
            FocusGlowMode.PRISM -> 2400L
            FocusGlowMode.NONE -> 0L
        }
        val durationMs = TvDisplayMotion.quantizeToActiveDisplay(baseDurationMs)
        val isLinearLoop = (mode == FocusGlowMode.SHINE || mode == FocusGlowMode.PRISM)
        glowIdlePaused = false
        glowVsyncToggle = false
        glowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = if (isLinearLoop) ValueAnimator.RESTART else ValueAnimator.REVERSE
            interpolator = if (isLinearLoop) LinearInterpolator() else TvDisplayMotion.SINE_IN_OUT
            addUpdateListener {
                if (isLowRamBox) {
                    glowVsyncToggle = !glowVsyncToggle
                    if (!glowVsyncToggle) return@addUpdateListener
                }
                glowPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        // Auto-settle idle glow after 6 seconds so resting launcher reaches 0 fps GPU overhead
        removeCallbacks(idleGlowStopRunnable)
        postDelayed(idleGlowStopRunnable, IDLE_GLOW_TIMEOUT_MS)
    }

    private fun stopGlowAnimation() {
        removeCallbacks(idleGlowStopRunnable)
        glowAnimator?.cancel()
        glowAnimator = null
        activeGlowMode = null
        glowIdlePaused = false
        glowVsyncToggle = false
        glowPhase = 0f
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cfg = LiquidGlassEngine.config
        val glowAccent = customGlowColor ?: LiquidGlassEngine.accentColor
        val radiusPx = computeRadiusPx(w, h)
        boundsRect.set(0f, 0f, w, h)

        ensureShaders(w, h)

        if (isOpaqueContentCovered && !isLuminousPill) {
            clearCachedBackdropShader()
            if (!drawBorderOverChildren) {
                drawRimAndFocus(canvas, w, h, radiusPx, cfg, glowAccent)
            }
            return
        }

        if (isLuminousPill) {
            clearCachedBackdropShader()
            luminousFillPaint.color = Color.argb(240, 246, 248, 252)
            canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, luminousFillPaint)
            if (sheenPaint.shader != null) {
                canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, sheenPaint)
            }
        } else {
            val blurred = LiquidGlassEngine.blurredBackdrop
            val reduceBlurNow = cfg.reduceBlur || ThermalGuard.shouldForceReduceBlur
            if (!reduceBlurNow && blurred != null && !blurred.isRecycled && blurred.width > 0 && blurred.height > 0) {
                drawRoundedBlurredBackdrop(canvas, blurred, radiusPx)

                val opFactor = (cfg.opacity / 100f).coerceIn(0f, 1f)
                val tintAlpha = when {
                    isNestedPill -> (52 + opFactor * 42).toInt().coerceIn(44, 110)
                    isActiveHighlight -> (64 + opFactor * 48).toInt().coerceIn(56, 128)
                    cfg.material == GlassMaterial.CLEAR -> (16 + opFactor * 42).toInt().coerceIn(12, 72)
                    cfg.material == GlassMaterial.TINTED -> (68 + opFactor * 116).toInt().coerceIn(58, 198)
                    else -> (30 + opFactor * 88).toInt().coerceIn(22, 138)
                }
                tintPaint.color = when {
                    isNestedPill -> Color.argb(tintAlpha, 214, 210, 204)
                    isActiveHighlight -> Color.argb(tintAlpha, 255, 255, 255)
                    else -> Color.argb(tintAlpha, cfg.tintR, cfg.tintG, cfg.tintB)
                }
                canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, tintPaint)
            } else {
                clearCachedBackdropShader()
                val opFactor = (cfg.opacity / 100f).coerceIn(0f, 1f)
                val fallbackAlpha = when {
                    isNestedPill || isActiveHighlight -> (168 + opFactor * 64).toInt().coerceIn(156, 236)
                    cfg.material == GlassMaterial.CLEAR -> (112 + opFactor * 72).toInt().coerceIn(96, 196)
                    cfg.material == GlassMaterial.TINTED -> (186 + opFactor * 58).toInt().coerceIn(176, 244)
                    else -> (156 + opFactor * 76).toInt().coerceIn(144, 236)
                }
                tintPaint.color = when {
                    isNestedPill || isActiveHighlight -> {
                        val r = (54 * 0.75f + cfg.tintR * 0.25f).toInt().coerceIn(0, 255)
                        val g = (52 * 0.75f + cfg.tintG * 0.25f).toInt().coerceIn(0, 255)
                        val b = (56 * 0.75f + cfg.tintB * 0.25f).toInt().coerceIn(0, 255)
                        Color.argb(fallbackAlpha, r, g, b)
                    }
                    cfg.material == GlassMaterial.CLEAR -> Color.argb(fallbackAlpha, 28, 34, 46)
                    else -> Color.argb(fallbackAlpha, cfg.tintR, cfg.tintG, cfg.tintB)
                }
                canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, tintPaint)
            }

            if (sheenPaint.shader != null) {
                canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, sheenPaint)
            }

            if (focusProgress > 0.01f && !drawBorderOverChildren) {
                focusInnerGlowPaint.color = Color.argb((focusProgress * 22f).toInt(), 255, 255, 255)
                canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, focusInnerGlowPaint)
            }

            val activeFloorShader = floorGlowShader
            if (currentFloorGlowX >= 0f && activeFloorShader != null) {
                floorGlowMatrix.setTranslate(currentFloorGlowX, 0f)
                activeFloorShader.setLocalMatrix(floorGlowMatrix)
                val blend = floorGlowBlendFraction.coerceIn(0f, 1f)
                if (blend < 0.999f && floorGlowStartColor != floorGlowTargetColor) {
                    val startAlpha = ((1f - blend) * 255f).toInt().coerceIn(0, 255)
                    val targetAlpha = (blend * 255f).toInt().coerceIn(0, 255)
                    if (startAlpha > 0) {
                        floorGlowPaint.alpha = startAlpha
                        canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, floorGlowPaint)
                    }
                    if (targetAlpha > 0) {
                        floorGlowTargetPaint.alpha = targetAlpha
                        canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, floorGlowTargetPaint)
                    }
                } else {
                    floorGlowTargetPaint.alpha = 255
                    canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, floorGlowTargetPaint)
                }
            }

            if (!isLowRamBox && !reduceBlurNow && showTopSpecularGlint && topBloomPaint.shader != null) {
                topBloomRect.set(0f, 0f, w, min(h * 0.44f, dp(28f)))
                canvas.drawRoundRect(topBloomRect, radiusPx, radiusPx, topBloomPaint)
            }

            if (!drawBorderOverChildren) {
                drawShineSweep(canvas, w, radiusPx)
            }
        }

        // Preserve lightweight top + bottom optical specular rims even on 2GB STBs for sculpted glass depth
        if (!isLuminousPill) {
            val edgeInset = radiusPx * 0.42f
            if (w > edgeInset * 2f) {
                if (topInnerHighlightPaint.shader != null || (isLowRamBox && interiorShadersBuilt)) {
                    canvas.drawLine(edgeInset, dp(1.1f), w - edgeInset, dp(1.1f), topInnerHighlightPaint)
                }
                if (bottomBevelPaint.shader != null || (isLowRamBox && interiorShadersBuilt)) {
                    canvas.drawLine(edgeInset, h - dp(1f), w - edgeInset, h - dp(1f), bottomBevelPaint)
                }
                if (!LiquidGlassEngine.isBlurEffectivelyReduced() && showTopSpecularGlint && topGlintPaint.shader != null) {
                    val glintY = dp(1.0f)
                    canvas.drawLine(edgeInset, glintY, w - edgeInset, glintY, topGlintPaint)
                }
            }
        }

        if (!drawBorderOverChildren) {
            drawRimAndFocus(canvas, w, h, radiusPx, cfg, glowAccent)
        }
    }

    /**
     * Subpixel-aligned BitmapShader sampling into a native hardware `drawRoundRect` —
     * zero `canvas.clipPath()` stencil overhead and zero 8px integer-rounding jitter.
     */
    private fun clearCachedBackdropShader() {
        if (cachedBlurredBitmap != null || cachedBackdropShader != null || bitmapPaint.shader != null || lastBackdropBitmap != null) {
            cachedBlurredBitmap = null
            cachedBackdropShader = null
            bitmapPaint.shader = null
            lastBackdropBitmap = null
            lastBackdropLeft = Float.NaN
            lastBackdropTop = Float.NaN
            lastBackdropScaleX = Float.NaN
            lastBackdropScaleY = Float.NaN
            lastBackdropScreenW = Float.NaN
            lastBackdropScreenH = Float.NaN
        }
    }

    private fun drawRoundedBlurredBackdrop(
        canvas: Canvas,
        blurred: Bitmap,
        radiusPx: Float
    ) {
        val shaderRecreated = cachedBlurredBitmap !== blurred || cachedBackdropShader == null
        if (shaderRecreated) {
            cachedBlurredBitmap = blurred
            cachedBackdropShader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            bitmapPaint.shader = cachedBackdropShader
        }
        val shader = cachedBackdropShader ?: return

        val curScaleX = scaleX
        val curScaleY = scaleY
        val curTx = translationX
        val curTy = translationY
        val transformChanged = curScaleX != lastLocScaleX ||
            curScaleY != lastLocScaleY ||
            curTx != lastLocTranslationX ||
            curTy != lastLocTranslationY
        if (locationDirty || transformChanged) {
            if (isAttachedToWindow) {
                getLocationOnScreen(locationOnScreen)
                lastLocScaleX = curScaleX
                lastLocScaleY = curScaleY
                lastLocTranslationX = curTx
                lastLocTranslationY = curTy
                locationDirty = false
            } else {
                locationDirty = true
            }
        }
        val screenW = cachedScreenW
        val screenH = cachedScreenH
        val viewLeft = locationOnScreen[0].toFloat()
        val viewTop = locationOnScreen[1].toFloat()
        val sx = scaleX.takeIf { it > 0.01f } ?: 1f
        val sy = scaleY.takeIf { it > 0.01f } ?: 1f

        if (shaderRecreated ||
            lastBackdropBitmap !== blurred ||
            lastBackdropLeft != viewLeft ||
            lastBackdropTop != viewTop ||
            lastBackdropScaleX != sx ||
            lastBackdropScaleY != sy ||
            lastBackdropScreenW != screenW ||
            lastBackdropScreenH != screenH
        ) {
            val bw = blurred.width.toFloat()
            val bh = blurred.height.toFloat()
            val cropScale = max(screenW / bw, screenH / bh)
            val drawnW = bw * cropScale
            val drawnH = bh * cropScale
            val offsetX = (screenW - drawnW) * 0.5f
            val offsetY = (screenH - drawnH) * 0.5f

            // Map blurred bitmap coords -> full-screen coords -> this view's local unscaled canvas coords
            backdropMatrix.reset()
            backdropMatrix.postScale(cropScale, cropScale)
            backdropMatrix.postTranslate(offsetX - viewLeft, offsetY - viewTop)
            if (sx != 1f || sy != 1f) {
                backdropMatrix.postScale(1f / sx, 1f / sy)
            }
            shader.setLocalMatrix(backdropMatrix)
            lastBackdropBitmap = blurred
            lastBackdropLeft = viewLeft
            lastBackdropTop = viewTop
            lastBackdropScaleX = sx
            lastBackdropScaleY = sy
            lastBackdropScreenW = screenW
            lastBackdropScreenH = screenH
        }
        canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, bitmapPaint)
    }

    private fun drawShineSweep(
        canvas: Canvas,
        w: Float,
        radiusPx: Float
    ) {
        val activeShine = shineShader ?: return
        if (isLuminousPill) return
        val phase = when {
            glintSweepProgress in 0f..1f -> glintSweepProgress
            isFocused && !glowIdlePaused && effectiveGlowMode() == FocusGlowMode.SHINE -> glowPhase
            else -> return
        }
        val sweepX = -w * 0.45f + phase * (w * 1.9f)
        shineMatrix.setTranslate(sweepX, 0f)
        activeShine.setLocalMatrix(shineMatrix)
        canvas.drawRoundRect(boundsRect, radiusPx, radiusPx, shinePaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (clipChildrenToGlassBounds && !clipToOutline) {
            clipToOutline = true
        }
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (drawBorderOverChildren && w > 0f && h > 0f) {
            val cfg = LiquidGlassEngine.config
            val glowAccent = customGlowColor ?: LiquidGlassEngine.accentColor
            val radiusPx = computeRadiusPx(w, h)
            boundsRect.set(0f, 0f, w, h)
            if (lastShadersW != width || lastShadersH != height ||
                lastShadersOpaque != isOpaqueContentCovered || lastShadersLuminous != isLuminousPill
            ) {
                ensureShaders(w, h)
            }
            val shouldSweep = !isLuminousPill && shineShader != null &&
                (glintSweepProgress in 0f..1f || (isFocused && !glowIdlePaused && effectiveGlowMode() == FocusGlowMode.SHINE))
            if (shouldSweep) {
                drawShineSweep(canvas, w, radiusPx)
            }
            drawRimAndFocus(canvas, w, h, radiusPx, cfg, glowAccent)
        }
    }

    private fun drawRimAndFocus(
        canvas: Canvas,
        w: Float,
        h: Float,
        radiusPx: Float,
        cfg: com.auratv.launcher.model.GlassConfig,
        glowAccent: Int
    ) {
        val inset = dp(0.75f)
        borderRect.set(inset, inset, w - inset, h - inset)
        val restingOverride = restingBorderAlphaOverride
        val borderAlphaInt = when {
            restingOverride != null -> restingOverride.coerceIn(0, 255)
            isLuminousPill -> 225
            isNestedPill -> 144
            LiquidGlassEngine.isBlurEffectivelyReduced() -> 104
            else -> ((cfg.borderAlpha / 100f) * 255f).toInt().coerceIn(40, 215)
        }
        val activeBorderShader = borderShader
        if (activeBorderShader != null && !isLuminousPill) {
            borderPaint.shader = activeBorderShader
            borderPaint.alpha = borderAlphaInt
        } else {
            borderPaint.shader = null
            borderPaint.color = Color.argb(borderAlphaInt, 255, 255, 255)
        }
        val borderRadius = (radiusPx - inset).coerceAtLeast(0f)
        canvas.drawRoundRect(borderRect, borderRadius, borderRadius, borderPaint)

        if (prismaticEdgeOnActive && isLuminousPill) {
            val sharedPrism = ensurePrismShader(w, h)
            prismMatrix.reset()
            sharedPrism.setLocalMatrix(prismMatrix)
            val haloExpand = dp(1.0f)
            haloRect.set(-haloExpand, -haloExpand, w + haloExpand, h + haloExpand)
            val haloRadius = radiusPx + haloExpand
            outerHaloPaint.shader = sharedPrism
            outerHaloPaint.alpha = 120
            canvas.drawRoundRect(haloRect, haloRadius, haloRadius, outerHaloPaint)
            outerHaloPaint.shader = null
        }

        val fp = if (isFocused) max(focusProgress, 0.05f) else focusProgress
        if (fp > 0.01f) {
            val glowMode = effectiveGlowMode()
            val glowIntensity = when (glowMode) {
                FocusGlowMode.BREATH -> 0.58f + glowPhase * 0.42f
                FocusGlowMode.PULSE -> 0.36f + glowPhase * 0.64f
                FocusGlowMode.SHINE -> 0.90f
                FocusGlowMode.PRISM -> 0.96f
                FocusGlowMode.NONE -> 0.80f
            } * fp

            // Layered spatial outer aura + crisp luminous focus ring for effortless 10-foot TV focus tracking
            val haloAlpha = (glowIntensity * 148f).toInt().coerceIn(0, 168)
            outerHaloPaint.shader = null
            outerHaloPaint.color = Color.argb(
                haloAlpha,
                Color.red(glowAccent),
                Color.green(glowAccent),
                Color.blue(glowAccent)
            )
            val haloExpand = dp(2.2f)
            haloRect.set(-haloExpand, -haloExpand, w + haloExpand, h + haloExpand)
            val haloRadius = radiusPx + haloExpand
            canvas.drawRoundRect(haloRect, haloRadius, haloRadius, outerHaloPaint)

            if (cfg.highContrastFocus) {
                val ringInset = dp(1.5f)
                borderRect.set(ringInset, ringInset, w - ringInset, h - ringInset)
                focusRingPaint.shader = null
                focusRingPaint.strokeWidth = dp(3.2f)
                focusRingPaint.color = Color.argb((255f * fp).toInt().coerceIn(0, 255), 0xFF, 0xE8, 0xA8)
                val ringRadius = (radiusPx - ringInset).coerceAtLeast(0f)
                canvas.drawRoundRect(borderRect, ringRadius, ringRadius, focusRingPaint)
            } else {
                val ringInset = dp(1.0f)
                borderRect.set(ringInset, ringInset, w - ringInset, h - ringInset)
                focusRingPaint.strokeWidth = dp(2.4f)
                if (glowMode == FocusGlowMode.PRISM) {
                    val activePrism = ensurePrismShader(w, h)
                    prismMatrix.setRotate(glowPhase * 360f, w * 0.5f, h * 0.5f)
                    activePrism.setLocalMatrix(prismMatrix)
                    focusRingPaint.shader = activePrism
                    focusRingPaint.alpha = (255f * fp).toInt().coerceIn(0, 255)
                } else {
                    focusRingPaint.shader = null
                    val focusAlpha = ((196f * fp) + (glowIntensity * 59f)).toInt().coerceIn(0, 255)
                    val r = (255 * 0.64f + Color.red(glowAccent) * 0.36f).toInt().coerceIn(0, 255)
                    val g = (255 * 0.64f + Color.green(glowAccent) * 0.36f).toInt().coerceIn(0, 255)
                    val b = (255 * 0.64f + Color.blue(glowAccent) * 0.36f).toInt().coerceIn(0, 255)
                    focusRingPaint.color = Color.argb(focusAlpha, r, g, b)
                }
                val ringRadius = (radiusPx - ringInset).coerceAtLeast(0f)
                // Crisp dark inner keyline ensures focused tiles pop sharply against bright anime artwork
                val keylineInset = ringInset + dp(1.65f)
                if (w > keylineInset * 2f && h > keylineInset * 2f) {
                    focusInnerKeylinePaint.color = Color.argb((172f * fp).toInt().coerceIn(0, 184), 6, 8, 14)
                    val keylineRadius = (radiusPx - keylineInset).coerceAtLeast(0f)
                    haloRect.set(keylineInset, keylineInset, w - keylineInset, h - keylineInset)
                    canvas.drawRoundRect(haloRect, keylineRadius, keylineRadius, focusInnerKeylinePaint)
                }
                canvas.drawRoundRect(borderRect, ringRadius, ringRadius, focusRingPaint)
            }
        }
    }

    private fun ensurePrismShader(w: Float, h: Float): SweepGradient {
        val existing = prismShader
        if (existing != null && shaderWidth == width && shaderHeight == height) {
            return existing
        }
        val prismColors = intArrayOf(
            0xFF7DD3FC.toInt(),
            0xFFFFFFFF.toInt(),
            0xFFFDE68A.toInt(),
            0xFFF9A8D4.toInt(),
            0xFFC4B5FD.toInt(),
            0xFF7DD3FC.toInt()
        )
        return SweepGradient(w * 0.5f, h * 0.5f, prismColors, null).also { prismShader = it }
    }

    private fun ensureShaders(w: Float, h: Float) {
        val curW = width
        val curH = height
        val curOpaque = isOpaqueContentCovered
        val curLuminous = isLuminousPill
        if (lastShadersW == curW && lastShadersH == curH &&
            lastShadersOpaque == curOpaque && lastShadersLuminous == curLuminous
        ) {
            return
        }
        val sizeChanged = shaderWidth != curW || shaderHeight != curH
        val needsSheen = !curOpaque || curLuminous
        val needsInterior = !curOpaque && !curLuminous
        if (!sizeChanged && (!needsSheen || sheenPaint.shader != null) && (!needsInterior || interiorShadersBuilt)) {
            lastShadersW = curW
            lastShadersH = curH
            lastShadersOpaque = curOpaque
            lastShadersLuminous = curLuminous
            return
        }

        if (sizeChanged) {
            prismShader = null
            borderShader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.argb(255, 255, 252, 246),
                    Color.argb(145, 240, 244, 252),
                    Color.argb(95, 200, 210, 224)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            shineShader = LinearGradient(
                -w * 0.24f, 0f, w * 0.24f, h * 0.65f,
                intArrayOf(Color.TRANSPARENT, Color.argb(96, 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            shinePaint.shader = shineShader
            sheenPaint.shader = null
            rebuildFloorGlowShader()
            interiorShadersBuilt = false
            shaderWidth = width
            shaderHeight = height
        }

        if (needsSheen && sheenPaint.shader == null) {
            sheenPaint.shader = LinearGradient(
                0f, 0f, w * 0.72f, h,
                intArrayOf(
                    Color.argb(50, 255, 255, 255),
                    Color.argb(14, 245, 248, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.36f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        if (needsInterior && !interiorShadersBuilt) {
            if (isLowRamBox) {
                topInnerHighlightPaint.shader = null
                topInnerHighlightPaint.color = Color.argb(68, 255, 255, 255)
                bottomBevelPaint.shader = null
                bottomBevelPaint.color = Color.argb(64, 0, 0, 0)
            } else {
                topInnerHighlightPaint.shader = LinearGradient(
                    0f, 0f, w, 0f,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb(72, 255, 255, 255),
                        Color.argb(88, 255, 255, 255),
                        Color.argb(72, 255, 255, 255),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.14f, 0.50f, 0.86f, 1f),
                    Shader.TileMode.CLAMP
                )
                bottomBevelPaint.shader = LinearGradient(
                    0f, 0f, w, 0f,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb(60, 0, 0, 0),
                        Color.argb(72, 0, 0, 0),
                        Color.argb(60, 0, 0, 0),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.14f, 0.50f, 0.86f, 1f),
                    Shader.TileMode.CLAMP
                )
                topGlintPaint.shader = LinearGradient(
                    w * 0.06f, 0f, w * 0.94f, 0f,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb(155, 232, 236, 244),
                        Color.argb(248, 255, 255, 255),
                        Color.argb(145, 242, 234, 218),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.28f, 0.50f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
                topBloomPaint.shader = RadialGradient(
                    w * 0.5f, 0f, max(w * 0.36f, dp(48f)).coerceAtLeast(1f),
                    intArrayOf(
                        Color.argb(52, 246, 246, 252),
                        Color.argb(16, 255, 255, 255),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            interiorShadersBuilt = true
        }
        lastShadersW = curW
        lastShadersH = curH
        lastShadersOpaque = curOpaque
        lastShadersLuminous = curLuminous
    }

    private fun dp(value: Float): Float = value * cachedDensity

    companion object {
        private const val IDLE_GLOW_TIMEOUT_MS = 6_000L
    }
}
