package com.auratv.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.auratv.launcher.glass.LiquidGlassView
import kotlin.math.roundToInt

/**
 * Reusable 10-foot Spatial Liquid Glass controls shared by GlassLabDialog and v5.2.0 modals.
 * Enforces >= 13sp typography, >= 44dp D-pad focus targets, smooth micro-animations, and TalkBack role delegates.
 */
internal object GlassLabControls {

    private const val SEGMENT_SELECTED_BG: Int = 0x38EFC978
    private const val SEGMENT_SELECTED_STROKE: Int = 0xB8EFC978.toInt()

    fun createSwitchRow(
        context: Context,
        label: String,
        subtitle: String? = null,
        isChecked: () -> Boolean,
        subtitleProvider: (() -> Pair<String, Int>)? = null,
        topMarginDp: Int = 6,
        isDismissing: () -> Boolean,
        refreshCallbacks: MutableList<() -> Unit>,
        onToggle: () -> Unit
    ): LiquidGlassView {
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        val rowHeightDp = if (subtitle != null || subtitleProvider != null) 54 else 46

        val pill = LiquidGlassView(context).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 12f
            focusScale = 1.02f
            focusLiftDp = 1.5f
            showTopSpecularGlint = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(rowHeightDp)
            ).apply { topMargin = dp(topMarginDp) }
        }
        AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Switch")
        pill.nextFocusLeftId = pill.id
        pill.nextFocusRightId = pill.id

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(context).apply {
            text = label
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 14f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        textCol.addView(titleTv)

        val subTv = if (subtitle != null || subtitleProvider != null) {
            TextView(context).apply {
                text = subtitle.orEmpty()
                setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                textSize = 13f
                typeface = AuraDesignSystem.TYPE_REGULAR
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }.also { textCol.addView(it) }
        } else {
            null
        }

        val sw = GlassSwitchView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(26)).apply {
                marginStart = dp(10)
            }
        }

        var lastSubRestColor = AuraDesignSystem.TEXT_SECONDARY

        fun sync(animateSwitch: Boolean = false) {
            val checked = isChecked()
            val focused = pill.isFocused
            sw.setChecked(checked, animate = animateSwitch)
            sw.setFocused(focused)
            val subInfo = subtitleProvider?.invoke()
            if (subTv != null) {
                if (subInfo != null) {
                    subTv.text = subInfo.first
                    lastSubRestColor = subInfo.second
                }
                subTv.setTextColor(if (focused) AuraDesignSystem.TEXT_ON_LIGHT_SECONDARY else lastSubRestColor)
            }
            val subDesc = subInfo?.first ?: subtitle
            pill.contentDescription = buildString {
                append(label)
                append(", ")
                append(if (checked) "on" else "off")
                if (!subDesc.isNullOrBlank()) {
                    append(". ")
                    append(subDesc)
                }
            }
        }
        sync(animateSwitch = false)
        refreshCallbacks.add { sync(animateSwitch = false) }

        pill.setOnFocusChangeListener { _, hasFocus ->
            pill.isLuminousPill = hasFocus
            titleTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
            titleTv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
            subTv?.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT_SECONDARY else lastSubRestColor)
            sw.setFocused(hasFocus)
            pill.invalidate()
        }

        pill.setOnClickListener {
            if (isDismissing()) return@setOnClickListener
            AuraSoundFeedback.playConfirm(context)
            onToggle()
            sync(animateSwitch = true)
        }

        row.addView(textCol)
        row.addView(sw)
        pill.addView(row)
        return pill
    }

    fun createSliderRow(
        context: Context,
        label: String,
        unit: String,
        minVal: Int,
        maxVal: Int,
        step: Int,
        getter: () -> Int,
        setter: (Int) -> Unit,
        topMarginDp: Int = 8,
        isDismissing: () -> Boolean,
        refreshCallbacks: MutableList<() -> Unit>,
        onFocusChanged: ((Boolean) -> Unit)? = null
    ): LiquidGlassView {
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        val rowPill = LiquidGlassView(context).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 12f
            focusScale = 1.02f
            focusLiftDp = 1.5f
            showTopSpecularGlint = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { topMargin = dp(topMarginDp) }
        }
        AuraDesignSystem.applyRoleDelegate(rowPill, "android.widget.SeekBar")
        rowPill.nextFocusLeftId = rowPill.id
        rowPill.nextFocusRightId = rowPill.id

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val titleTv = TextView(context).apply {
            text = label
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(112), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val sliderBar = GlassSliderBar(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(0, dp(24), 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(8)
            }
        }
        val valueTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            gravity = Gravity.END
            maxLines = 1
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        fun syncSlider(focused: Boolean = rowPill.isFocused) {
            val cur = getter().coerceIn(minVal, maxVal)
            val frac = (cur - minVal).toFloat() / (maxVal - minVal).coerceAtLeast(1).toFloat()
            sliderBar.setProgress(frac)
            valueTv.text = if (focused) "◀ $cur$unit ▶" else "$cur$unit"
            rowPill.contentDescription = "$label: $cur$unit. Press left or right to adjust."
        }
        syncSlider(focused = false)
        refreshCallbacks.add { syncSlider() }

        rowPill.setOnFocusChangeListener { _, hasFocus ->
            rowPill.isLuminousPill = hasFocus
            sliderBar.setHighlighted(hasFocus)
            titleTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
            titleTv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
            valueTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
            valueTv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
            syncSlider(focused = hasFocus)
            onFocusChanged?.invoke(hasFocus)
        }
        rowPill.setOnKeyListener { _, keyCode, event ->
            if (isDismissing()) return@setOnKeyListener true
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
                return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_UP) return@setOnKeyListener true
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val cur = getter()
            val next = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                (cur - step).coerceIn(minVal, maxVal)
            } else {
                (cur + step).coerceIn(minVal, maxVal)
            }
            if (next != cur) {
                setter(next)
            } else {
                AuraSoundFeedback.playBoundaryBump(context)
            }
            true
        }
        rowPill.setOnClickListener {
            if (isDismissing()) return@setOnClickListener
            val cur = getter()
            val next = when {
                cur >= maxVal -> minVal
                cur + step > maxVal -> maxVal
                else -> cur + step
            }
            if (next != cur) setter(next)
        }

        row.addView(titleTv)
        row.addView(sliderBar)
        row.addView(valueTv)
        rowPill.addView(row)
        return rowPill
    }

    fun <T> createSegmentedTrack(
        context: Context,
        options: List<T>,
        labelOf: (T) -> String,
        selectedValue: () -> T,
        isDismissing: () -> Boolean,
        refreshCallbacks: MutableList<() -> Unit>,
        prismaticPredicate: (T) -> Boolean = { false },
        onSelected: (T) -> Unit
    ): Pair<LiquidGlassView, List<LiquidGlassView>> {
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float) = AuraDesignSystem.dpf(context, v)
        val track = LiquidGlassView(context).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = false
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            )
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val segments = ArrayList<LiquidGlassView>(options.size)
        for (opt in options) {
            val labelText = labelOf(opt)
            val selectedPillDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(999f)
                setColor(SEGMENT_SELECTED_BG)
                setStroke(dp(1).coerceAtLeast(1), SEGMENT_SELECTED_STROKE)
            }
            val seg = LiquidGlassView(context).apply {
                id = View.generateViewId()
                overrideCornerRadiusDp = 999f
                focusScale = 1.05f
                focusLiftDp = 1.5f
                showTopSpecularGlint = false
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                prismaticEdgeOnActive = prismaticPredicate(opt)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            AuraDesignSystem.applyRoleDelegate(seg, "android.widget.Button")
            val labelTv = TextView(context).apply {
                text = labelText
                textSize = 13f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(4), 0)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            seg.addView(labelTv)
            fun sync(focused: Boolean = seg.isFocused) {
                val selected = selectedValue() == opt
                seg.isLuminousPill = focused
                seg.background = if (selected && !focused) selectedPillDrawable else null
                when {
                    focused -> {
                        labelTv.setTextColor(AuraDesignSystem.TEXT_ON_LIGHT)
                        labelTv.typeface = AuraDesignSystem.TYPE_BOLD
                    }
                    selected -> {
                        labelTv.setTextColor(AuraDesignSystem.ACCENT_GOLD_BRIGHT)
                        labelTv.typeface = AuraDesignSystem.TYPE_BOLD
                    }
                    else -> {
                        labelTv.setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                        labelTv.typeface = AuraDesignSystem.TYPE_MEDIUM
                    }
                }
                seg.contentDescription = "$labelText${if (selected) ", selected" else ""}"
                seg.invalidate()
            }
            sync(focused = false)
            refreshCallbacks.add { sync() }
            seg.setOnFocusChangeListener { _, hasFocus ->
                sync(focused = hasFocus)
            }
            seg.setOnClickListener {
                if (!isDismissing()) {
                    AuraSoundFeedback.playConfirm(context)
                    onSelected(opt)
                }
            }
            segments.add(seg)
            row.addView(seg)
        }
        for (idx in segments.indices) {
            val seg = segments[idx]
            seg.nextFocusLeftId = if (idx > 0) segments[idx - 1].id else seg.id
            seg.nextFocusRightId = if (idx < segments.lastIndex) segments[idx + 1].id else seg.id
            seg.setOnKeyListener { _, keyCode, event ->
                if (isDismissing()) return@setOnKeyListener true
                if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return@setOnKeyListener false
                }
                if (event.action == KeyEvent.ACTION_UP) return@setOnKeyListener true
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val targetIdx = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    (idx - 1).coerceAtLeast(0)
                } else {
                    (idx + 1).coerceAtMost(segments.lastIndex)
                }
                if (targetIdx != idx) {
                    segments[targetIdx].requestFocus()
                    onSelected(options[targetIdx])
                } else {
                    AuraSoundFeedback.playBoundaryBump(context)
                }
                true
            }
        }
        track.addView(row)
        return track to segments
    }

    fun createCycleRow(
        context: Context,
        label: String,
        valueText: () -> String,
        topMarginDp: Int = 6,
        isDismissing: () -> Boolean,
        refreshCallbacks: MutableList<() -> Unit>,
        onCycle: (delta: Int) -> Unit
    ): LiquidGlassView {
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        val pill = LiquidGlassView(context).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 12f
            focusScale = 1.02f
            focusLiftDp = 1.5f
            showTopSpecularGlint = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { topMargin = dp(topMarginDp) }
        }
        AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")
        pill.nextFocusLeftId = pill.id
        pill.nextFocusRightId = pill.id

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val titleTv = TextView(context).apply {
            text = label
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 14f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.ACCENT_GOLD)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10)
            }
        }
        fun sync() {
            val v = valueText()
            valTv.text = "‹ $v ›"
            pill.contentDescription = "$label: $v. Press OK, left, or right to change."
        }
        sync()
        refreshCallbacks.add { sync() }
        pill.setOnFocusChangeListener { _, hasFocus ->
            pill.isLuminousPill = hasFocus
            titleTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
            titleTv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
            valTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.ACCENT_GOLD)
            pill.invalidate()
        }
        pill.setOnClickListener {
            if (!isDismissing()) {
                AuraSoundFeedback.playConfirm(context)
                onCycle(1)
                sync()
            }
        }
        pill.setOnKeyListener { _, keyCode, event ->
            if (isDismissing()) return@setOnKeyListener true
            if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
                return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_UP) return@setOnKeyListener true
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            onCycle(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
            sync()
            true
        }
        row.addView(titleTv)
        row.addView(valTv)
        pill.addView(row)
        return pill
    }

    fun createActionPill(
        context: Context,
        labelText: String,
        marginEndDp: Int,
        iconType: PrismIcons.Type? = null,
        contentDescriptionOverride: String? = null,
        horizontalPadDp: Int = 12,
        isDismissing: () -> Boolean,
        onClick: () -> Unit
    ): LiquidGlassView {
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        val pill = LiquidGlassView(context).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.03f
            focusLiftDp = 1.5f
            isNestedPill = true
            showTopSpecularGlint = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = contentDescriptionOverride ?: labelText
            setPadding(dp(horizontalPadDp), 0, dp(horizontalPadDp), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginEnd = dp(marginEndDp)
            }
        }
        AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val iconDrawable = iconType?.let { PrismIcons.drawable(it, AuraDesignSystem.TEXT_PRIMARY, dp(15)) }
        val iconView = iconDrawable?.let { d ->
            ImageView(context).apply {
                setImageDrawable(d)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                    marginEnd = dp(if (horizontalPadDp < 10) 4 else 6)
                }
            }
        }
        val tv = TextView(context).apply {
            text = labelText
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pill.setOnFocusChangeListener { _, hasFocus ->
            pill.isLuminousPill = hasFocus
            val fg = if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY
            tv.setTextColor(fg)
            tv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
            iconDrawable?.setTint(fg)
            iconView?.invalidate()
            pill.invalidate()
        }
        pill.setOnClickListener {
            if (!isDismissing()) {
                AuraSoundFeedback.playConfirm(context)
                onClick()
            }
        }
        if (iconView != null) inner.addView(iconView)
        inner.addView(tv)
        pill.addView(inner)
        return pill
    }

    private fun lerpColor(start: Int, end: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(start) + (Color.alpha(end) - Color.alpha(start)) * f).roundToInt()
        val r = (Color.red(start) + (Color.red(end) - Color.red(start)) * f).roundToInt()
        val g = (Color.green(start) + (Color.green(end) - Color.green(start)) * f).roundToInt()
        val b = (Color.blue(start) + (Color.blue(end) - Color.blue(start)) * f).roundToInt()
        return Color.argb(a, r, g, b)
    }

    /**
     * Custom horizontal glass slider with frosted track, luminous filled progress, and smoothly animated glowing thumb halo.
     */
    class GlassSliderBar(context: Context) : View(context) {
        private var progress = 0.5f
        private var highlighted = false
        private var haloProgress = 0f
        private var haloAnimator: ValueAnimator? = null
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(58, 255, 255, 255)
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 245, 240, 230)
            style = Paint.Style.FILL
        }
        private val thumbHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, 242, 206, 128)
            style = Paint.Style.FILL
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val trackRect = RectF()
        private val fillRect = RectF()

        fun setProgress(frac: Float) {
            progress = frac.coerceIn(0f, 1f)
            invalidate()
        }

        fun setHighlighted(active: Boolean) {
            if (highlighted == active) return
            highlighted = active
            haloAnimator?.cancel()
            val target = if (active) 1f else 0f
            val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
            if (dur <= 0L || !isAttachedToWindow) {
                haloProgress = target
                invalidate()
                return
            }
            haloAnimator = ValueAnimator.ofFloat(haloProgress, target).apply {
                duration = dur
                interpolator = TvDisplayMotion.EASE_OUT_QUINT
                addUpdateListener { anim ->
                    haloProgress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            haloAnimator?.cancel()
            haloAnimator = null
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val d = resources.displayMetrics.density
            val hp = haloProgress.coerceIn(0f, 1f)
            val thumbR = (6.2f + 1.3f * hp) * d
            val maxHaloR = 7.5f * 1.6f * d
            val trackH = 3.6f * d
            val cy = h * 0.5f
            val startX = maxHaloR
            val endX = (w - maxHaloR).coerceAtLeast(startX + 1f)
            val thumbX = startX + (endX - startX) * progress

            fillPaint.color = lerpColor(Color.argb(225, 245, 240, 230), AuraDesignSystem.ACCENT_GOLD, hp)

            trackRect.set(startX, cy - trackH * 0.5f, endX, cy + trackH * 0.5f)
            canvas.drawRoundRect(trackRect, trackH * 0.5f, trackH * 0.5f, trackPaint)

            fillRect.set(startX, cy - trackH * 0.5f, thumbX, cy + trackH * 0.5f)
            canvas.drawRoundRect(fillRect, trackH * 0.5f, trackH * 0.5f, fillPaint)

            if (hp > 0.01f) {
                thumbHaloPaint.alpha = (84f * hp).roundToInt()
                val haloR = thumbR * (1.0f + 0.60f * hp)
                canvas.drawCircle(thumbX, cy, haloR, thumbHaloPaint)
            }
            canvas.drawCircle(thumbX, cy, thumbR, thumbPaint)
        }
    }

    /**
     * Sleek Spatial Cinema pill switch for Glass Lab toggles with smooth thumb/track transition and focus rim.
     */
    class GlassSwitchView(context: Context) : View(context) {
        private var checked = true
        private var focused = false
        private var checkedProgress = 1f
        private var progressAnimator: ValueAnimator? = null
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(120, 255, 246, 228)
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val rect = RectF()

        fun setChecked(isChecked: Boolean, animate: Boolean = false) {
            if (checked == isChecked && (!animate || checkedProgress == (if (isChecked) 1f else 0f))) return
            checked = isChecked
            val target = if (isChecked) 1f else 0f
            progressAnimator?.cancel()
            val dur = if (animate) TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO) else 0L
            if (dur <= 0L || !isAttachedToWindow) {
                checkedProgress = target
                invalidate()
                return
            }
            progressAnimator = ValueAnimator.ofFloat(checkedProgress, target).apply {
                duration = dur
                interpolator = TvDisplayMotion.EASE_OUT_QUINT
                addUpdateListener { anim ->
                    checkedProgress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun setFocused(isFocused: Boolean) {
            if (focused != isFocused) {
                focused = isFocused
                invalidate()
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            progressAnimator?.cancel()
            progressAnimator = null
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val d = resources.displayMetrics.density
            val p = checkedProgress.coerceIn(0f, 1f)

            val strokeW = (if (focused) 1.75f else 1f) * d
            borderPaint.strokeWidth = strokeW
            val inset = strokeW * 0.5f
            rect.set(inset, inset, w - inset, h - inset)

            val uncheckedTrack = if (focused) Color.argb(56, 20, 17, 13) else Color.argb(48, 255, 255, 255)
            val checkedTrack = if (focused) AuraDesignSystem.ACCENT_GOLD_DEEP else AuraDesignSystem.ACCENT_GOLD
            trackPaint.color = lerpColor(uncheckedTrack, checkedTrack, p)

            val restBorder = lerpColor(Color.argb(100, 255, 246, 228), AuraDesignSystem.ACCENT_GOLD_BRIGHT, p)
            borderPaint.color = if (focused) AuraDesignSystem.TEXT_ON_LIGHT else restBorder

            canvas.drawRoundRect(rect, h * 0.5f, h * 0.5f, trackPaint)
            canvas.drawRoundRect(rect, h * 0.5f, h * 0.5f, borderPaint)

            val pad = 3.2f * d
            val thumbR = (h * 0.5f - pad).coerceAtLeast(2f)
            val leftCx = pad + thumbR
            val rightCx = w - pad - thumbR
            val cx = leftCx + (rightCx - leftCx) * p
            val uncheckedThumb = if (focused) AuraDesignSystem.TEXT_ON_LIGHT else Color.WHITE
            thumbPaint.color = lerpColor(uncheckedThumb, AuraDesignSystem.TEXT_ON_LIGHT, p)
            canvas.drawCircle(cx, h * 0.5f, thumbR, thumbPaint)
        }
    }
}
