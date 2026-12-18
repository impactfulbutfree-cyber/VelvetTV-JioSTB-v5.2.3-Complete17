package com.auratv.launcher.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified Spatial Cinema Design System for AuraTV Launcher.
 *
 * Establishes one coherent visual grammar across every TV dialog, panel, input, and status surface:
 *   - Warm Obsidian & Champagne-Gold palette with WCAG AA legibility at 10-foot TV viewing distance
 *   - Unambiguous 4-variant D-Pad focus affordances (Primary gold CTA, Secondary frosted glass, Subtle, Destructive)
 *   - Consistent modal entrance & exit choreography respecting system reduced-motion preferences
 *   - Built-in TalkBack accessibility labels and polite live-region status banners
 */
internal object AuraDesignSystem {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    // --- Typography Colors ---
    const val TEXT_PRIMARY: Int = 0xFFF7F5F2.toInt()
    const val TEXT_SECONDARY: Int = 0xFFC3C8D4.toInt()
    const val TEXT_MUTED: Int = 0xFF8E95A6.toInt()
    const val TEXT_ON_LIGHT: Int = 0xFF0E1118.toInt()
    const val TEXT_ON_LIGHT_SECONDARY: Int = 0xFF343A4A.toInt()

    // --- Signature Accents ---
    const val ACCENT_GOLD: Int = 0xFFF3CE7A.toInt()
    const val ACCENT_GOLD_SOFT: Int = 0xFFFAEAC2.toInt()
    const val ACCENT_GOLD_BRIGHT: Int = 0xFFFFF0C8.toInt()
    const val ACCENT_GOLD_DEEP: Int = 0xFFE3B154.toInt()
    private const val PRIMARY_FOCUS_TOP: Int = 0xFFFFF6D6.toInt()
    private const val PRIMARY_FOCUS_BOTTOM: Int = 0xFFF0C25E.toInt()

    // --- Semantic Feedback Colors ---
    const val SEMANTIC_INFO: Int = 0xFF8BD8FF.toInt()
    const val SEMANTIC_SUCCESS: Int = 0xFF6EE7B7.toInt()
    const val SEMANTIC_ERROR: Int = 0xFFFDA4AF.toInt()
    private const val DESTRUCTIVE_REST_BG: Int = 0x426A1624
    private const val DESTRUCTIVE_FOCUS_BG: Int = 0xFFC82840.toInt()

    // --- Surface Wells & Hairlines ---
    const val SURFACE_WELL: Int = 0xA6080B12.toInt()
    const val SURFACE_WELL_ELEVATED: Int = 0xC6101521.toInt()
    const val SURFACE_SECONDARY_REST: Int = 0xAE181E2B.toInt()
    const val SURFACE_SECONDARY_FOCUS: Int = 0xFAF9F6EF.toInt()
    const val BORDER_SUBTLE: Int = 0x3DF8EFE2.toInt()
    const val BORDER_WELL: Int = 0x56F2DFAF.toInt()
    const val BORDER_FOCUS: Int = 0xFFF8DB96.toInt()
    const val DIVIDER_HAIRLINE: Int = 0x30F8EFE2.toInt()

    // --- Shared Typefaces ---
    val TYPE_REGULAR: Typeface by lazy { Typeface.create("sans-serif", Typeface.NORMAL) }
    val TYPE_MEDIUM: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    val TYPE_BOLD: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.BOLD) }
    val TYPE_CONDENSED_BOLD: Typeface by lazy { Typeface.create("sans-serif-condensed", Typeface.BOLD) }

    enum class ButtonVariant {
        PRIMARY,
        SECONDARY,
        SUBTLE,
        DESTRUCTIVE
    }

    enum class StatusTone {
        NEUTRAL,
        INFO,
        SUCCESS,
        ERROR
    }

    data class ActionButtonRefs(
        val container: FrameLayout,
        val labelView: TextView
    )

    data class StatusBannerRefs(
        val container: LinearLayout,
        val iconView: TextView,
        val messageView: TextView
    ) {
        fun update(message: String, tone: StatusTone) {
            val d = container.resources.displayMetrics.density
            val strokePx = (1f * d).roundToInt().coerceAtLeast(1)
            val (glyph, fgColor, bgColor, strokeColor) = when (tone) {
                StatusTone.SUCCESS -> Quad("✓", SEMANTIC_SUCCESS, 0x3014533C, 0x706EE7B7)
                StatusTone.ERROR -> Quad("!", SEMANTIC_ERROR, 0x38591C1C, 0x78FCA5A5)
                StatusTone.INFO -> Quad("i", SEMANTIC_INFO, 0x2E10364D, 0x668BD8FF)
                StatusTone.NEUTRAL -> Quad("·", TEXT_SECONDARY, 0x44161412, BORDER_SUBTLE)
            }
            iconView.text = glyph
            iconView.setTextColor(fgColor)
            messageView.text = message
            messageView.setTextColor(if (tone == StatusTone.NEUTRAL) TEXT_SECONDARY else fgColor)
            (container.background as? GradientDrawable)?.apply {
                setColor(bgColor)
                setStroke(strokePx, strokeColor)
            }
            container.contentDescription = message
            container.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    fun dpf(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    /**
     * Computes a modal width clamped safely inside the user's live TV overscan safe-area insets.
     */
    fun computeOverscanClampedWidth(
        context: Context,
        maxWidthDp: Int,
        widthFraction: Float = 0.86f,
        overscanPercent: Int = PrefsStore(context).getOverscanInsetPercent()
    ): Int {
        val dm = context.resources.displayMetrics
        val (padX, _) = PrefsStore.computeOverscanPx(dm.widthPixels, dm.heightPixels, overscanPercent)
        val safeW = (dm.widthPixels - padX * 2).coerceAtLeast(dp(context, 280))
        val target = min(dp(context, maxWidthDp), (safeW * widthFraction).roundToInt())
        return target.coerceAtMost(safeW).coerceAtLeast(dp(context, 260))
    }

    /**
     * Computes a modal height clamped safely inside the user's live TV overscan safe-area insets.
     */
    fun computeOverscanClampedHeight(
        context: Context,
        maxHeightDp: Int,
        heightFraction: Float = 0.85f,
        overscanPercent: Int = PrefsStore(context).getOverscanInsetPercent()
    ): Int {
        val dm = context.resources.displayMetrics
        val (_, padY) = PrefsStore.computeOverscanPx(dm.widthPixels, dm.heightPixels, overscanPercent)
        val safeH = (dm.heightPixels - padY * 2).coerceAtLeast(dp(context, 240))
        val target = min(dp(context, maxHeightDp), (safeH * heightFraction).roundToInt())
        return target.coerceAtMost(safeH).coerceAtLeast(dp(context, 200))
    }

    /**
     * Attaches a TalkBack role delegate so custom FrameLayout/LiquidGlassView buttons announce properly.
     */
    fun applyRoleDelegate(view: View, className: String = "android.widget.Button") {
        view.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = className
            }
        }
    }

    fun createModalCard(
        context: Context,
        cornerRadiusDp: Float = 24f,
        padHDp: Int = 26,
        padVDp: Int = 24
    ): LiquidGlassView {
        return LiquidGlassView(context).apply {
            overrideCornerRadiusDp = cornerRadiusDp
            enableFocusScale = false
            showTopSpecularGlint = true
            clipChildren = true
            clipToPadding = true
            clipChildrenToGlassBounds = true
            setPadding(dp(context, padHDp), dp(context, padVDp), dp(context, padHDp), dp(context, padVDp))
        }
    }

    /**
     * ScrollView that wraps content naturally on 1080p displays while clamping strictly within
     * [maxHeightPx] on compact 720p/overscan viewports so bottom action buttons never clip.
     */
    fun createMaxHeightScrollView(
        context: Context,
        maxHeightPx: Int,
        showScrollBar: Boolean = true
    ): ScrollView {
        return object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
                } else {
                    val allowed = MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(maxHeightPx)
                    MeasureSpec.makeMeasureSpec(allowed, MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, cappedH)
            }
        }.apply {
            isVerticalScrollBarEnabled = showScrollBar
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false
            clipChildren = true
            clipToPadding = true
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
        }
    }

    fun createSectionKicker(context: Context, text: String, topMarginDp: Int = 0, bottomMarginDp: Int = 6): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(ACCENT_GOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = TYPE_BOLD
            letterSpacing = 0.11f
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, topMarginDp)
                bottomMargin = dp(context, bottomMarginDp)
            }
        }
    }

    fun createModalTitle(context: Context, text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 25.5f)
            typeface = TYPE_BOLD
            letterSpacing = -0.015f
            includeFontPadding = false
        }
    }

    fun createModalSubtitle(
        context: Context,
        text: String,
        topMarginDp: Int = 6,
        bottomMarginDp: Int = 16
    ): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = TYPE_REGULAR
            setLineSpacing(dpf(context, 3f), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, topMarginDp)
                bottomMargin = dp(context, bottomMarginDp)
            }
        }
    }

    fun createHairlineDivider(context: Context, topMarginDp: Int = 14, bottomMarginDp: Int = 14): View {
        return View(context).apply {
            setBackgroundColor(DIVIDER_HAIRLINE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 1).coerceAtLeast(1)
            ).apply {
                topMargin = dp(context, topMarginDp)
                bottomMargin = dp(context, bottomMarginDp)
            }
        }
    }

    fun createTextInput(
        context: Context,
        hint: String,
        initialText: String = "",
        inputType: Int,
        imeOptions: Int,
        monospace: Boolean = false
    ): EditText {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(context, 14f)
            setColor(SURFACE_WELL)
            setStroke(dp(context, 1).coerceAtLeast(1), BORDER_WELL)
        }
        return EditText(context).apply {
            id = View.generateViewId()
            setText(initialText)
            this.hint = hint
            setHintTextColor(TEXT_MUTED)
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = if (monospace) Typeface.MONOSPACE else TYPE_MEDIUM
            this.inputType = inputType
            isSingleLine = true
            this.imeOptions = imeOptions
            setPadding(dp(context, 15), dp(context, 12), dp(context, 15), dp(context, 12))
            background = bg
            contentDescription = hint
            setOnFocusChangeListener { _, hasFocus ->
                bg.setColor(if (hasFocus) SURFACE_WELL_ELEVATED else SURFACE_WELL)
                bg.setStroke(
                    if (hasFocus) dp(context, 2).coerceAtLeast(2) else dp(context, 1).coerceAtLeast(1),
                    if (hasFocus) BORDER_FOCUS else BORDER_WELL
                )
            }
        }
    }

    /**
     * Builds an unmistakable TV focusable pill button:
     *   - PRIMARY unfocused: Champagne-gold gradient with dark obsidian text
     *   - PRIMARY focused: Luminous champagne-gold gradient (#FFF3CC -> #F2C86B) + crisp 2.5dp white rim + gentle scale lift
     *   - SECONDARY/SUBTLE unfocused: Calm warm-obsidian glass with subtle hairline
     *   - SECONDARY/SUBTLE focused: Luminous alabaster pill with dark obsidian text + gentle scale lift
     *   - DESTRUCTIVE unfocused: Muted crimson surface with semantic error border/text
     *   - DESTRUCTIVE focused: Bold solid #EF4444 pill + crisp 2.5dp white rim + white bold text
     */
    fun createActionButton(
        context: Context,
        label: String,
        variant: ButtonVariant = ButtonVariant.SECONDARY,
        contentDescriptionOverride: String? = null,
        playConfirmSound: Boolean = true,
        onClick: () -> Unit
    ): ActionButtonRefs {
        val radiusPx = dpf(context, 999f)
        val strokeRestPx = dp(context, 1).coerceAtLeast(1)
        val strokeFocusPx = dp(context, 2).coerceAtLeast(2)
        val strokePrimaryFocusPx = dpf(context, 2.5f).roundToInt().coerceAtLeast(2)

        val bg = when (variant) {
            ButtonVariant.PRIMARY -> GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(ACCENT_GOLD_BRIGHT, ACCENT_GOLD_DEEP)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setStroke(0, Color.TRANSPARENT)
            }
            ButtonVariant.DESTRUCTIVE -> GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(DESTRUCTIVE_REST_BG)
                setStroke(strokeRestPx, SEMANTIC_ERROR)
            }
            ButtonVariant.SECONDARY -> GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(SURFACE_SECONDARY_REST)
                setStroke(strokeRestPx, BORDER_SUBTLE)
            }
            ButtonVariant.SUBTLE -> GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(Color.TRANSPARENT)
                setStroke(strokeRestPx, 0x24FFF5E4)
            }
        }

        val labelTv = TextView(context).apply {
            text = label
            setTextColor(
                when (variant) {
                    ButtonVariant.PRIMARY -> TEXT_ON_LIGHT
                    ButtonVariant.DESTRUCTIVE -> SEMANTIC_ERROR
                    ButtonVariant.SECONDARY, ButtonVariant.SUBTLE -> TEXT_PRIMARY
                }
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = if (variant == ButtonVariant.PRIMARY) TYPE_BOLD else TYPE_MEDIUM
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val btn = FrameLayout(context).apply {
            id = View.generateViewId()
            background = bg
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            contentDescription = contentDescriptionOverride ?: label
            minimumHeight = dp(context, 44)
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 8))
            elevation = dpf(context, if (variant == ButtonVariant.PRIMARY) 4f else 2f)
            addView(
                labelTv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
            setOnFocusChangeListener { v, hasFocus ->
                when (variant) {
                    ButtonVariant.PRIMARY -> {
                        bg.colors = if (hasFocus) {
                            intArrayOf(PRIMARY_FOCUS_TOP, PRIMARY_FOCUS_BOTTOM)
                        } else {
                            intArrayOf(ACCENT_GOLD_BRIGHT, ACCENT_GOLD_DEEP)
                        }
                        bg.setStroke(
                            if (hasFocus) strokePrimaryFocusPx else 0,
                            if (hasFocus) Color.WHITE else Color.TRANSPARENT
                        )
                        labelTv.setTextColor(TEXT_ON_LIGHT)
                        labelTv.typeface = TYPE_BOLD
                    }
                    ButtonVariant.DESTRUCTIVE -> {
                        if (hasFocus) {
                            bg.setColor(DESTRUCTIVE_FOCUS_BG)
                            bg.setStroke(strokePrimaryFocusPx, Color.WHITE)
                            labelTv.setTextColor(Color.WHITE)
                            labelTv.typeface = TYPE_BOLD
                        } else {
                            bg.setColor(DESTRUCTIVE_REST_BG)
                            bg.setStroke(strokeRestPx, SEMANTIC_ERROR)
                            labelTv.setTextColor(SEMANTIC_ERROR)
                            labelTv.typeface = TYPE_MEDIUM
                        }
                    }
                    ButtonVariant.SECONDARY, ButtonVariant.SUBTLE -> {
                        if (hasFocus) {
                            bg.setColor(SURFACE_SECONDARY_FOCUS)
                            bg.setStroke(strokeFocusPx, Color.WHITE)
                            labelTv.setTextColor(TEXT_ON_LIGHT)
                            labelTv.typeface = TYPE_BOLD
                        } else {
                            bg.setColor(if (variant == ButtonVariant.SECONDARY) SURFACE_SECONDARY_REST else Color.TRANSPARENT)
                            bg.setStroke(strokeRestPx, if (variant == ButtonVariant.SECONDARY) BORDER_SUBTLE else 0x24FFF5E4)
                            labelTv.setTextColor(TEXT_PRIMARY)
                            labelTv.typeface = TYPE_MEDIUM
                        }
                    }
                }
                v.animate().cancel()
                val scale = if (hasFocus) 1.045f else 1f
                val z = if (hasFocus) dpf(context, 10f) else 0f
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                if (dur == 0L) {
                    v.scaleX = scale
                    v.scaleY = scale
                    v.translationZ = z
                } else {
                    v.animate()
                        .scaleX(scale)
                        .scaleY(scale)
                        .translationZ(z)
                        .setDuration(dur)
                        .setInterpolator(if (hasFocus) TvDisplayMotion.SPRING_SETTLE else TvDisplayMotion.EASE_OUT_QUINT)
                        .start()
                }
            }
            setOnClickListener {
                if (playConfirmSound) AuraSoundFeedback.playConfirm(context)
                onClick()
            }
        }
        applyRoleDelegate(btn, "android.widget.Button")
        return ActionButtonRefs(btn, labelTv)
    }

    /**
     * Accessible semantic status banner pairing a clear glyph icon with status text (never hue-only).
     */
    fun createStatusBanner(context: Context): StatusBannerRefs {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(context, 12f)
            setColor(0x44161412)
            setStroke(dp(context, 1).coerceAtLeast(1), BORDER_SUBTLE)
        }
        val iconView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = TYPE_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)).apply {
                marginEnd = dp(context, 8)
            }
        }
        val msgView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = TYPE_MEDIUM
            setLineSpacing(dpf(context, 2.5f), 1f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(context, 13), dp(context, 10), dp(context, 13), dp(context, 10))
            addView(iconView)
            addView(msgView)
        }
        return StatusBannerRefs(box, iconView, msgView)
    }

    fun prepareModalEntrance(view: View) {
        if (!TvDisplayMotion.areAnimationsEnabled()) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.alpha = 1f
            return
        }
        view.scaleX = 0.95f
        view.scaleY = 0.95f
        view.alpha = 0f
    }

    fun runModalEntrance(view: View) {
        view.animate().cancel()
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE)
        if (dur == 0L) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.alpha = 1f
            return
        }
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(dur)
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .start()
    }

    /**
     * Returns true when [context] wraps an Activity that is finishing or already destroyed.
     */
    fun isHostActivityFinishing(context: Context): Boolean {
        var cur: Context? = context
        while (cur is android.content.ContextWrapper && cur !is android.app.Activity) {
            cur = cur.baseContext
        }
        val activity = cur as? android.app.Activity ?: return false
        return activity.isFinishing || activity.isDestroyed
    }

    /**
     * Smoothly exits a modal card (scale 1.0 -> 0.96, alpha 1.0 -> 0.0 over DUR_CARD_FADE)
     * with a 260ms failsafe handler so [onEnd] is guaranteed to run exactly once.
     *
     * Returns a cancellation handle that aborts the in-flight animation and failsafe callback
     * (used by [AuraDismissibleDialog.dismissImmediately] to avoid WindowLeaked or stale callbacks).
     */
    fun runModalExit(view: View, onEnd: () -> Unit): () -> Unit {
        val completed = AtomicBoolean(false)
        var failsafe: Runnable? = null
        fun finishOnce() {
            if (!completed.compareAndSet(false, true)) return
            failsafe?.let { mainHandler.removeCallbacks(it) }
            failsafe = null
            onEnd()
        }
        val cancelHandle: () -> Unit = {
            completed.set(true)
            failsafe?.let { mainHandler.removeCallbacks(it) }
            failsafe = null
            view.animate().cancel()
        }
        view.animate().cancel()
        if (!TvDisplayMotion.areAnimationsEnabled()) {
            finishOnce()
            return cancelHandle
        }
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
        if (dur <= 0L) {
            finishOnce()
            return cancelHandle
        }
        val guard = Runnable { finishOnce() }
        failsafe = guard
        mainHandler.postDelayed(guard, (dur + 120L).coerceAtLeast(260L))
        view.animate()
            .scaleX(0.96f)
            .scaleY(0.96f)
            .alpha(0f)
            .setDuration(dur)
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .withEndAction { finishOnce() }
            .start()
        return cancelHandle
    }

    fun configureTvDialogWindow(
        window: Window?,
        widthPx: Int,
        heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        gravity: Int = Gravity.CENTER,
        softInputMode: Int? = null
    ) {
        window?.apply {
            setWindowAnimations(0)
            setLayout(widthPx, heightPx)
            setGravity(gravity)
            if (softInputMode != null) {
                setSoftInputMode(softInputMode)
            }
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}
