package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.auratv.launcher.R
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassEngine
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.model.FocusGlowMode
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.GlassMaterial
import com.auratv.launcher.model.UiSoundMode
import com.auratv.launcher.service.HomeOverrideBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Screen 3: Glass Lab Studio — Live Slide-Over Drawer (v5.2.3).
 * Floating Spatial Liquid Glass drawer anchored to the right edge with ZERO full-screen dim,
 * sticky header + 4-tab segmented bar (Glass · Scenes · Display · System),
 * 2-tap destructive Reset to Aura Prism, persistent System StatusBanner,
 * dialog-scoped CoroutineScope thumbnail decoding, and deterministic 2D D-pad focus routing.
 */
object GlassLabDialog {

    private const val SAVE_DEBOUNCE_MS = 150L
    private const val CONFIRM_RESET_TIMEOUT_MS = 4_000L
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private enum class StudioTab(val label: String) {
        GLASS("Glass"),
        SCENES("Scenes"),
        DISPLAY("Display"),
        SYSTEM("System")
    }

    fun show(
        context: Context,
        store: PrefsStore,
        onConfigChanged: (GlassConfig) -> Unit,
        onPickCustomWallpaper: () -> Unit,
        onWallpaperSelected: (() -> Unit)? = null,
        onOpenSystemSettings: (() -> Unit)? = null,
        onOpenWifiSettings: (() -> Unit)? = null,
        onOpenBluetoothSettings: (() -> Unit)? = null,
        onOpenAccessibilitySettings: (() -> Unit)? = null,
        onSwitchHomeLauncher: (() -> Unit)? = null,
        onOverscanChanged: ((Int) -> Unit)? = null,
        onOverscanPreviewActive: ((Boolean) -> Unit)? = null,
        onShowHiddenChanged: (() -> Unit)? = null,
        onOpenLocalDrop: (() -> Unit)? = null,
        onConfigureWeatherCity: (() -> Unit)? = null,
        onConfigureRemoteShortcuts: (() -> Unit)? = null,
        onCheckUpdates: (() -> Unit)? = null,
        onForce50HzChanged: ((Boolean) -> Unit)? = null,
        onReduceMotionChanged: ((Boolean) -> Unit)? = null,
        onDockCapacityChanged: ((Int) -> Unit)? = null,
        onOpenProfiles: (() -> Unit)? = null,
        onConfigureParentalPin: (() -> Unit)? = null,
        onUiSoundModeChanged: ((UiSoundMode) -> Unit)? = null,
        onDismiss: (() -> Unit)? = null
    ): Dialog {
        val dm = context.resources.displayMetrics
        fun dp(v: Int) = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float) = AuraDesignSystem.dpf(context, v)

        var cfg = LiquidGlassEngine.config
        var pendingConfigToPersist: GlassConfig? = null
        val refreshCallbacks = mutableListOf<() -> Unit>()
        val thumbImageViews = mutableListOf<ImageView>()
        val pendingThumbLoaders = mutableListOf<() -> Unit>()
        var scenesThumbsLoaded = false
        val dismissed = AtomicBoolean(false)
        val cleanedUp = AtomicBoolean(false)
        var suppressCallerOnDismiss = false
        var animatedShell: View? = null
        val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var saveConfigJob: Job? = null
        var resetConfirmJob: Job? = null
        var resetArmed = false
        var cachedServiceActive: Boolean = HomeOverrideBridge.isServiceEnabledInSystem(context)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        fun flushPendingConfigSave() {
            saveConfigJob?.cancel()
            saveConfigJob = null
            pendingConfigToPersist?.let { pending ->
                pendingConfigToPersist = null
                store.saveGlassConfig(pending)
            }
        }

        var dismissFailsafe: Runnable? = null
        var runCleanup: ((Boolean) -> Unit)? = null
        val dialog = object : Dialog(context, R.style.Theme_AuraTV_Dialog_NoDim), AuraDismissibleDialog {
            var isDismissing = false
                private set
            private var forceImmediate = false

            override fun dismiss() {
                val hostFinishing = hostActivity?.let { it.isFinishing || it.isDestroyed } == true
                if (forceImmediate || hostFinishing) {
                    isDismissing = true
                    dismissFailsafe?.let { mainHandler.removeCallbacks(it) }
                    dismissFailsafe = null
                    animatedShell?.animate()?.cancel()
                    if (isShowing) runCatching { super.dismiss() }
                    return
                }
                if (isDismissing) return
                val target = animatedShell
                val exitDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION)
                if (target != null && isShowing && exitDur > 0L) {
                    isDismissing = true
                    if (!suppressCallerOnDismiss) AuraSoundFeedback.playBack(context)
                    val finishDismiss = Runnable {
                        dismissFailsafe = null
                        forceImmediate = true
                        if (isShowing) runCatching { super.dismiss() }
                    }
                    dismissFailsafe = finishDismiss
                    mainHandler.postDelayed(finishDismiss, 360L)
                    target.animate().cancel()
                    target.animate()
                        .translationX(dpf(80f))
                        .alpha(0f)
                        .setDuration(exitDur)
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                        .withEndAction {
                            mainHandler.removeCallbacks(finishDismiss)
                            finishDismiss.run()
                        }
                        .start()
                } else {
                    isDismissing = true
                    if (!suppressCallerOnDismiss) AuraSoundFeedback.playBack(context)
                    if (isShowing) runCatching { super.dismiss() }
                }
            }

            override fun dismissImmediately(invokeCallerOnDismiss: Boolean) {
                if (!invokeCallerOnDismiss) suppressCallerOnDismiss = true
                forceImmediate = true
                dismiss()
                runCleanup?.invoke(invokeCallerOnDismiss)
            }
        }

        fun updateConfig(next: GlassConfig, immediatePersist: Boolean = false) {
            if (dialog.isDismissing || dismissed.get()) return
            cfg = next
            if (immediatePersist) {
                pendingConfigToPersist = null
                saveConfigJob?.cancel()
                saveConfigJob = null
                store.saveGlassConfig(cfg)
            } else {
                pendingConfigToPersist = cfg
                saveConfigJob?.cancel()
                saveConfigJob = dialogScope.launch {
                    delay(SAVE_DEBOUNCE_MS)
                    val toSave = pendingConfigToPersist ?: return@launch
                    pendingConfigToPersist = null
                    store.saveGlassConfig(toSave)
                }
            }
            LiquidGlassEngine.applyConfigAsync(context, cfg)
            onConfigChanged(cfg)
            refreshCallbacks.forEach { it() }
        }

        fun dismissAndInvoke(action: () -> Unit) {
            if (dialog.isDismissing || dismissed.get()) return
            flushPendingConfigSave()
            suppressCallerOnDismiss = true
            dialog.dismissImmediately(invokeCallerOnDismiss = false)
            onDismiss?.invoke()
            action()
        }

        val overscanPct = store.getOverscanInsetPercent()
        val (ovPadX, ovPadY) = PrefsStore.computeOverscanPx(dm.widthPixels, dm.heightPixels, overscanPct)
        val outerPadTopBottom = maxOf(dp(20), ovPadY)
        val outerPadRight = maxOf(dp(20), ovPadX)

        val outerFrame = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(8), outerPadTopBottom, outerPadRight, outerPadTopBottom)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val shell = LiquidGlassView(context).apply {
            overrideCornerRadiusDp = null
            enableFocusScale = false
            showTopSpecularGlint = true
            clipChildren = true
            clipToPadding = true
            clipChildrenToGlassBounds = true
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        animatedShell = shell

        val shellCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // --- STICKY HEADER ---
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val prismIcon = ImageView(context).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.PRISM, Color.WHITE, dp(32)))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginEnd = dp(12)
            }
        }

        val hzLabel = "${TvDisplayMotion.activeRefreshHz.roundToInt()}Hz"
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Glass Lab"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 22f
            typeface = AuraDesignSystem.TYPE_BOLD
        })
        titleCol.addView(TextView(context).apply {
            text = "Spatial Engine · v5.2 · $hzLabel"
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            textSize = 13f
            typeface = AuraDesignSystem.TYPE_REGULAR
        })

        val closeIcon = ImageView(context).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.CLOSE, AuraDesignSystem.TEXT_PRIMARY, dp(16)))
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val closeBtn = LiquidGlassView(context).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.07f
            focusLiftDp = 2f
            isNestedPill = true
            showTopSpecularGlint = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = "Close Glass Lab"
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnFocusChangeListener { _, hasFocus ->
                isLuminousPill = hasFocus
                closeIcon.drawable?.mutate()?.setTint(
                    if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY
                )
            }
            setOnClickListener {
                if (dialog.isDismissing) return@setOnClickListener
                if (dialog.isShowing) runCatching { dialog.dismiss() }
            }
        }
        AuraDesignSystem.applyRoleDelegate(closeBtn, "android.widget.Button")
        closeBtn.addView(closeIcon)
        headerRow.addView(prismIcon)
        headerRow.addView(titleCol)
        headerRow.addView(closeBtn)
        shellCol.addView(headerRow)

        // --- STICKY 4-TAB SEGMENTED BAR ---
        var activeTab = StudioTab.GLASS
        val tabContainers = LinkedHashMap<StudioTab, LinearLayout>()
        val tabFocusRows = LinkedHashMap<StudioTab, MutableList<List<View>>>()
        StudioTab.entries.forEach { tab ->
            tabContainers[tab] = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                visibility = if (tab == activeTab) View.VISIBLE else View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            tabFocusRows[tab] = ArrayList()
        }

        lateinit var tabSegments: List<LiquidGlassView>
        lateinit var scroll: ScrollView

        fun wireActiveTabFocusGraph() {
            val activeRows = ArrayList<List<View>>()
            activeRows.add(listOf(closeBtn))
            activeRows.add(tabSegments)
            activeRows.addAll(tabFocusRows[activeTab].orEmpty())
            val activeTabViewId = tabSegments.getOrNull(activeTab.ordinal)?.id ?: tabSegments.first().id
            for (r in activeRows.indices) {
                val row = activeRows[r]
                val upRow = activeRows.getOrNull(r - 1)
                val downRow = activeRows.getOrNull(r + 1)
                for (c in row.indices) {
                    val v = row[c]
                    v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                    v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                    v.nextFocusUpId = when {
                        upRow == null -> v.id
                        r == 2 -> activeTabViewId
                        else -> upRow[c.coerceAtMost(upRow.lastIndex)].id
                    }
                    v.nextFocusDownId = when {
                        downRow == null -> v.id
                        r == 0 -> activeTabViewId
                        else -> downRow[c.coerceAtMost(downRow.lastIndex)].id
                    }
                }
            }
        }

        fun ensureScenesThumbsLoaded() {
            if (scenesThumbsLoaded || dismissed.get()) return
            scenesThumbsLoaded = true
            val loaders = pendingThumbLoaders.toList()
            pendingThumbLoaders.clear()
            loaders.forEach { it() }
        }

        fun selectTab(tab: StudioTab) {
            if (activeTab == tab) return
            activeTab = tab
            StudioTab.entries.forEach { t ->
                tabContainers[t]?.visibility = if (t == tab) View.VISIBLE else View.GONE
            }
            if (tab == StudioTab.SCENES) {
                ensureScenesThumbsLoaded()
            }
            if (tab != StudioTab.DISPLAY) {
                onOverscanPreviewActive?.invoke(false)
            }
            scroll.scrollTo(0, 0)
            refreshCallbacks.forEach { it() }
            wireActiveTabFocusGraph()
        }

        val (tabTrack, builtTabSegments) = GlassLabControls.createSegmentedTrack(
            context = context,
            options = StudioTab.entries,
            labelOf = { it.label },
            selectedValue = { activeTab },
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks,
            onSelected = { tab -> selectTab(tab) }
        )
        tabSegments = builtTabSegments
        (tabTrack.layoutParams as? LinearLayout.LayoutParams)?.apply {
            marginStart = dp(4)
            marginEnd = dp(4)
            bottomMargin = dp(4)
        }
        shellCol.addView(tabTrack)
        shellCol.addView(AuraDesignSystem.createHairlineDivider(context, topMarginDp = 6, bottomMarginDp = 6))

        scroll = object : ScrollView(context) {
            override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
                val pad = dp(12)
                rectangle.top = (rectangle.top - pad).coerceAtLeast(0)
                rectangle.bottom += pad
                return super.requestChildRectangleOnScreen(child, rectangle, immediate)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            clipChildren = true
            clipToPadding = true
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val scrollContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(8), dp(6), dp(8), dp(14))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        StudioTab.entries.forEach { tab ->
            scrollContent.addView(tabContainers.getValue(tab))
        }

        fun addSectionLabel(target: LinearLayout, textStr: String, topMarginDp: Int = 12) {
            target.addView(
                AuraDesignSystem.createSectionKicker(
                    context,
                    textStr,
                    topMarginDp = topMarginDp,
                    bottomMarginDp = 6
                )
            )
        }

        // =========================================================================
        // TAB 1: GLASS (Material, Focus Glow, Blur, Opacity, Corner Radius, Reset)
        // =========================================================================
        val glassCol = tabContainers.getValue(StudioTab.GLASS)
        val glassRows = tabFocusRows.getValue(StudioTab.GLASS)

        addSectionLabel(glassCol, "MATERIAL", topMarginDp = 2)
        val (materialTrack, materialSegments) = GlassLabControls.createSegmentedTrack(
            context = context,
            options = GlassMaterial.entries,
            labelOf = { it.label },
            selectedValue = { cfg.material },
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks,
            onSelected = { mat -> updateConfig(GlassConfig.applyMaterial(cfg, mat)) }
        )
        glassCol.addView(materialTrack)
        glassRows.add(materialSegments)
        val activeMatIdx = GlassMaterial.entries.indexOf(cfg.material).coerceAtLeast(0)
        val firstFocusable: View? = materialSegments.getOrNull(activeMatIdx) ?: materialSegments.firstOrNull()

        addSectionLabel(glassCol, "FOCUS GLOW", topMarginDp = 12)
        val (glowTrack, glowSegments) = GlassLabControls.createSegmentedTrack(
            context = context,
            options = FocusGlowMode.studioModes,
            labelOf = { it.label },
            selectedValue = { cfg.focusGlow },
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks,
            prismaticPredicate = { it == FocusGlowMode.PRISM },
            onSelected = { mode -> updateConfig(cfg.copy(focusGlow = mode)) }
        )
        glassCol.addView(glowTrack)
        glassRows.add(glowSegments)

        val blurSlider = GlassLabControls.createSliderRow(
            context = context,
            label = "Blur",
            unit = "%",
            minVal = 0,
            maxVal = 100,
            step = 5,
            getter = { cfg.blurPercent },
            setter = { pct -> updateConfig(cfg.withBlurPercent(pct)) },
            topMarginDp = 12,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        )
        glassCol.addView(blurSlider)
        glassRows.add(listOf(blurSlider))

        val opacitySlider = GlassLabControls.createSliderRow(
            context = context,
            label = "Opacity",
            unit = "%",
            minVal = 0,
            maxVal = 100,
            step = 5,
            getter = { cfg.opacity },
            setter = { op -> updateConfig(cfg.copy(opacity = op)) },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        )
        glassCol.addView(opacitySlider)
        glassRows.add(listOf(opacitySlider))

        val radiusSlider = GlassLabControls.createSliderRow(
            context = context,
            label = "Corner Radius",
            unit = "dp",
            minVal = 8,
            maxVal = 36,
            step = 2,
            getter = { cfg.cornerRadius },
            setter = { r -> updateConfig(cfg.copy(cornerRadius = r)) },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        )
        glassCol.addView(radiusSlider)
        glassRows.add(listOf(radiusSlider))

        lateinit var resetBtnRefs: AuraDesignSystem.ActionButtonRefs
        resetBtnRefs = AuraDesignSystem.createActionButton(
            context = context,
            label = "Reset to Aura Prism",
            variant = AuraDesignSystem.ButtonVariant.DESTRUCTIVE
        ) {
            if (dialog.isDismissing || dismissed.get()) return@createActionButton
            if (!resetArmed) {
                resetArmed = true
                resetBtnRefs.labelView.text = "Confirm Reset?"
                resetBtnRefs.container.contentDescription = "Confirm Reset to Aura Prism"
                resetConfirmJob?.cancel()
                resetConfirmJob = dialogScope.launch {
                    delay(CONFIRM_RESET_TIMEOUT_MS)
                    if (!dismissed.get()) {
                        resetArmed = false
                        resetBtnRefs.labelView.text = "Reset to Aura Prism"
                        resetBtnRefs.container.contentDescription = "Reset to Aura Prism"
                    }
                }
            } else {
                resetArmed = false
                resetConfirmJob?.cancel()
                resetConfirmJob = null
                resetBtnRefs.labelView.text = "Reset to Aura Prism"
                resetBtnRefs.container.contentDescription = "Reset to Aura Prism"
                store.setSlideshowEnabled(false)
                onWallpaperSelected?.invoke()
                updateConfig(GlassConfig(), immediatePersist = true)
            }
        }
        val resetBtn = resetBtnRefs.container.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply {
                topMargin = dp(14)
                bottomMargin = dp(2)
            }
        }
        glassCol.addView(resetBtn)
        glassRows.add(listOf(resetBtn))

        // =========================================================================
        // TAB 2: SCENES (Cinema Scenes, Procedural Aurora, Slideshow, Zen, Hidden)
        // =========================================================================
        val scenesCol = tabContainers.getValue(StudioTab.SCENES)
        val scenesRows = tabFocusRows.getValue(StudioTab.SCENES)

        addSectionLabel(scenesCol, "CINEMA SCENES", topMarginDp = 2)
        val wpScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = true
            clipToPadding = true
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val wpRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        val wpStripItems = mutableListOf<View>()
        val auroraStripItems = mutableListOf<View>()

        fun scrollStripItemIntoView(scrollView: HorizontalScrollView, v: View) {
            scrollView.post {
                if (dismissed.get() || !scrollView.isAttachedToWindow) return@post
                val targetX = (v.left - (scrollView.width - v.width) / 2).coerceAtLeast(0)
                scrollView.smoothScrollTo(targetX, 0)
            }
        }

        fun buildPresetCard(presetId: Int, hostScroll: HorizontalScrollView, addMarginEnd: Boolean): LinearLayout {
            val itemWrap = LinearLayout(context).apply {
                id = View.generateViewId()
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (addMarginEnd) marginEnd = dp(8)
                }
            }
            AuraDesignSystem.applyRoleDelegate(itemWrap, "android.widget.Button")

            val thumbBorder = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(10f)
                setColor(Color.argb(40, 255, 255, 255))
            }
            val thumbContainer = FrameLayout(context).apply {
                background = thumbBorder
                setPadding(dp(2), dp(2), dp(2), dp(2))
                layoutParams = LinearLayout.LayoutParams(dp(76), dp(46))
            }
            val thumbImg = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        if (view.width <= 0 || view.height <= 0) return
                        outline.setRoundRect(0, 0, view.width, view.height, dpf(8f))
                    }
                }
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            thumbImageViews.add(thumbImg)
            thumbContainer.addView(thumbImg)

            val labelTv = TextView(context).apply {
                text = WallpaperGenerator.SHORT_NAMES[presetId]
                textSize = 12.5f
                typeface = AuraDesignSystem.TYPE_MEDIUM
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }

            fun syncThumb(focused: Boolean = itemWrap.isFocused) {
                val active = cfg.customWallpaperUri.isNullOrBlank() && cfg.wallpaperId == presetId
                when {
                    focused -> thumbBorder.setStroke(dp(2), Color.WHITE)
                    active -> thumbBorder.setStroke(dp(2), WallpaperGenerator.accentForPreset(presetId))
                    else -> thumbBorder.setStroke(dp(1), Color.argb(55, 255, 255, 255))
                }
                labelTv.setTextColor(when { focused -> AuraDesignSystem.TEXT_PRIMARY; active -> WallpaperGenerator.accentForPreset(presetId); else -> AuraDesignSystem.TEXT_SECONDARY })
                itemWrap.contentDescription = "${WallpaperGenerator.presetName(presetId)} wallpaper${if (active) ", selected" else ""}"
            }
            syncThumb(false)
            refreshCallbacks.add { syncThumb() }

            itemWrap.setOnFocusChangeListener { v, hasFocus ->
                syncThumb(hasFocus)
                if (hasFocus) scrollStripItemIntoView(hostScroll, v)
                v.animate().cancel()
                val scale = if (hasFocus) 1.07f else 1f
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
                if (dur == 0L) {
                    v.scaleX = scale
                    v.scaleY = scale
                } else {
                    v.animate()
                        .scaleX(scale)
                        .scaleY(scale)
                        .setDuration(dur)
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                        .start()
                }
            }
            itemWrap.setOnClickListener {
                if (dialog.isDismissing) return@setOnClickListener
                AuraSoundFeedback.playConfirm(context)
                onWallpaperSelected?.invoke()
                updateConfig(cfg.copy(wallpaperId = presetId, customWallpaperUri = null), immediatePersist = true)
            }

            val appCtx = context.applicationContext
            pendingThumbLoaders.add {
                dialogScope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        if (dismissed.get()) null
                        else runCatching { WallpaperGenerator.createThumbnail(appCtx, presetId, 160, 90) }.getOrNull()
                    } ?: return@launch
                    if (!dismissed.get()) {
                        thumbImg.setImageBitmap(bmp)
                    } else if (!bmp.isRecycled) {
                        runCatching { bmp.recycle() }
                    }
                }
            }

            itemWrap.addView(thumbContainer)
            itemWrap.addView(labelTv)
            return itemWrap
        }

        for (presetId in 0 until WallpaperGenerator.CINEMA_WALLPAPER_COUNT) {
            val itemWrap = buildPresetCard(presetId, wpScroll, addMarginEnd = true)
            wpStripItems.add(itemWrap)
            wpRow.addView(itemWrap)
        }

        val customWrap = LinearLayout(context).apply {
            id = View.generateViewId()
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        AuraDesignSystem.applyRoleDelegate(customWrap, "android.widget.Button")
        val customBorder = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(10f)
            setColor(Color.argb(56, 255, 255, 255))
            setStroke(dp(1), Color.argb(75, 255, 255, 255))
        }
        val customBox = FrameLayout(context).apply {
            background = customBorder
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(46))
        }
        customBox.addView(ImageView(context).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.GALLERY, Color.WHITE, dp(20)))
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        val customLabel = TextView(context).apply {
            text = "Custom…"
            textSize = 12.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        }
        fun syncCustom(focused: Boolean = customWrap.isFocused) {
            val active = !cfg.customWallpaperUri.isNullOrBlank()
            when {
                focused -> customBorder.setStroke(dp(2), Color.WHITE)
                active -> customBorder.setStroke(dp(2), AuraDesignSystem.ACCENT_GOLD)
                else -> customBorder.setStroke(dp(1), Color.argb(75, 255, 255, 255))
            }
            customLabel.setTextColor(if (focused || active) AuraDesignSystem.TEXT_PRIMARY else AuraDesignSystem.TEXT_SECONDARY)
            customWrap.contentDescription = "Choose custom wallpaper${if (active) ", active" else ""}"
        }
        syncCustom(false)
        refreshCallbacks.add { syncCustom() }
        customWrap.setOnFocusChangeListener { v, hasFocus ->
            syncCustom(hasFocus)
            if (hasFocus) scrollStripItemIntoView(wpScroll, v)
            v.animate().cancel()
            val scale = if (hasFocus) 1.07f else 1f
            val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
            if (dur == 0L) {
                v.scaleX = scale
                v.scaleY = scale
            } else {
                v.animate().scaleX(scale).scaleY(scale).setDuration(dur).setInterpolator(TvDisplayMotion.EASE_OUT_QUINT).start()
            }
        }
        customWrap.setOnClickListener {
            AuraSoundFeedback.playConfirm(context)
            dismissAndInvoke(onPickCustomWallpaper)
        }
        customWrap.addView(customBox)
        customWrap.addView(customLabel)
        wpStripItems.add(customWrap)
        wpRow.addView(customWrap)
        wpScroll.addView(wpRow)
        scenesCol.addView(wpScroll)
        scenesRows.add(wpStripItems)

        addSectionLabel(scenesCol, "SPATIAL AURORA", topMarginDp = 10)
        val auroraScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = true
            clipToPadding = true
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val auroraRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        val auroraPresetIds = listOf(12, 13, 14, 15, 16)
        auroraPresetIds.forEachIndexed { index, presetId ->
            val card = buildPresetCard(presetId, auroraScroll, addMarginEnd = index < auroraPresetIds.lastIndex)
            auroraStripItems.add(card)
            auroraRow.addView(card)
        }
        auroraScroll.addView(auroraRow)
        scenesCol.addView(auroraScroll)
        scenesRows.add(auroraStripItems)

        val slideshowPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "Screensaver Slideshow",
            isChecked = { store.isSlideshowEnabled() },
            topMarginDp = 10,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            store.setSlideshowEnabled(!store.isSlideshowEnabled())
        }
        scenesCol.addView(slideshowPill)
        scenesRows.add(listOf(slideshowPill))

        val zenPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "One-Line Zen Mode",
            isChecked = { cfg.oneLineMode },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            updateConfig(cfg.copy(oneLineMode = !cfg.oneLineMode))
        }
        scenesCol.addView(zenPill)
        scenesRows.add(listOf(zenPill))

        val showHiddenPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "Show Hidden Apps",
            isChecked = { store.isShowHidden() },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            store.setShowHidden(!store.isShowHidden())
            onShowHiddenChanged?.invoke()
        }
        scenesCol.addView(showHiddenPill)
        scenesRows.add(listOf(showHiddenPill))

        // =========================================================================
        // TAB 3: DISPLAY (Dock Capacity, 50Hz, Reduce Motion, Overscan, Household)
        // =========================================================================
        val displayCol = tabContainers.getValue(StudioTab.DISPLAY)
        val displayRows = tabFocusRows.getValue(StudioTab.DISPLAY)

        addSectionLabel(displayCol, "DISPLAY & DOCK", topMarginDp = 2)
        val (dockCapTrack, dockCapSegments) = GlassLabControls.createSegmentedTrack(
            context = context,
            options = PrefsStore.DOCK_CAPACITY_OPTIONS,
            labelOf = { "$it Apps" },
            selectedValue = { store.getDockCapacity() },
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks,
            onSelected = { cap ->
                store.setDockCapacity(cap)
                refreshCallbacks.forEach { it() }
                onDockCapacityChanged?.invoke(cap)
            }
        )
        displayCol.addView(dockCapTrack)
        displayRows.add(dockCapSegments)

        val force50HzPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "Force 50Hz Output",
            isChecked = { store.isForce50HzEnabled() },
            topMarginDp = 8,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            val next = !store.isForce50HzEnabled()
            store.setForce50HzEnabled(next)
            onForce50HzChanged?.invoke(next)
        }
        displayCol.addView(force50HzPill)
        displayRows.add(listOf(force50HzPill))

        val reduceMotionPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "Reduce Motion",
            isChecked = { store.isReduceMotionEnabled() },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            val next = !store.isReduceMotionEnabled()
            store.setReduceMotionEnabled(next)
            onReduceMotionChanged?.invoke(next)
        }
        displayCol.addView(reduceMotionPill)
        displayRows.add(listOf(reduceMotionPill))

        val overscanSlider = GlassLabControls.createSliderRow(
            context = context,
            label = "Overscan",
            unit = "%",
            minVal = 0,
            maxVal = PrefsStore.MAX_OVERSCAN_PERCENT,
            step = 1,
            getter = { store.getOverscanInsetPercent() },
            setter = { pct ->
                store.setOverscanInsetPercent(pct)
                onOverscanChanged?.invoke(pct)
                refreshCallbacks.forEach { it() }
            },
            topMarginDp = 8,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks,
            onFocusChanged = { hasFocus ->
                onOverscanPreviewActive?.invoke(hasFocus && !dismissed.get() && !dialog.isDismissing)
            }
        )
        displayCol.addView(overscanSlider)
        displayRows.add(listOf(overscanSlider))

        addSectionLabel(displayCol, "HOUSEHOLD & AUDIO", topMarginDp = 12)
        val householdRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            )
        }
        val activeProfileName = store.getActiveProfile().name
        val profilesBtn = GlassLabControls.createActionPill(
            context = context,
            labelText = "Profile: $activeProfileName",
            marginEndDp = 8,
            iconType = PrismIcons.Type.USER,
            contentDescriptionOverride = "Switch household profile, currently $activeProfileName",
            isDismissing = { dialog.isDismissing }
        ) {
            dismissAndInvoke { onOpenProfiles?.invoke() }
        }
        val pinLabel = if (store.isParentalPinEnabled()) "Parental PIN ✓" else "Parental PIN"
        val parentalPinBtn = GlassLabControls.createActionPill(
            context = context,
            labelText = pinLabel,
            marginEndDp = 0,
            iconType = PrismIcons.Type.LOCK,
            contentDescriptionOverride = "Configure Parental PIN",
            isDismissing = { dialog.isDismissing }
        ) {
            dismissAndInvoke { onConfigureParentalPin?.invoke() }
        }
        householdRow.addView(profilesBtn)
        householdRow.addView(parentalPinBtn)
        displayCol.addView(householdRow)
        displayRows.add(listOf(profilesBtn, parentalPinBtn))

        val uiSoundRow = GlassLabControls.createCycleRow(
            context = context,
            label = "UI Sound",
            valueText = { store.getUiSoundMode().label },
            topMarginDp = 6,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) { delta ->
            val all = UiSoundMode.entries
            val cur = all.indexOf(store.getUiSoundMode()).coerceAtLeast(0)
            val next = all[(cur + delta + all.size) % all.size]
            store.setUiSoundMode(next)
            onUiSoundModeChanged?.invoke(next)
        }
        displayCol.addView(uiSoundRow)
        displayRows.add(listOf(uiSoundRow))

        // =========================================================================
        // TAB 4: SYSTEM (Power Tools, System Shortcuts, Home Override, Boot, Banner)
        // =========================================================================
        val systemCol = tabContainers.getValue(StudioTab.SYSTEM)
        val systemRows = tabFocusRows.getValue(StudioTab.SYSTEM)

        addSectionLabel(systemCol, "POWER TOOLS", topMarginDp = 2)
        val toolsRow1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { bottomMargin = dp(8) }
        }
        val wifiDropBtn = GlassLabControls.createActionPill(context, "Wi-Fi Drop", 8, isDismissing = { dialog.isDismissing }) {
            dismissAndInvoke { onOpenLocalDrop?.invoke() }
        }
        val weatherCityBtn = GlassLabControls.createActionPill(context, "Weather City", 0, isDismissing = { dialog.isDismissing }) {
            dismissAndInvoke { onConfigureWeatherCity?.invoke() }
        }
        toolsRow1.addView(wifiDropBtn)
        toolsRow1.addView(weatherCityBtn)
        systemCol.addView(toolsRow1)
        systemRows.add(listOf(wifiDropBtn, weatherCityBtn))

        val toolsRow2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { bottomMargin = dp(8) }
        }
        val remoteKeysBtn = GlassLabControls.createActionPill(context, "Remote Keys", 8, isDismissing = { dialog.isDismissing }) {
            dismissAndInvoke { onConfigureRemoteShortcuts?.invoke() }
        }
        val updatesBtn = GlassLabControls.createActionPill(context, "App Updates", 0, isDismissing = { dialog.isDismissing }) {
            dismissAndInvoke { onCheckUpdates?.invoke() }
        }
        toolsRow2.addView(remoteKeysBtn)
        toolsRow2.addView(updatesBtn)
        systemCol.addView(toolsRow2)
        systemRows.add(listOf(remoteKeysBtn, updatesBtn))

        addSectionLabel(systemCol, "SYSTEM", topMarginDp = 8)
        val systemRow1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            )
        }
        val systemRow2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { topMargin = dp(8) }
        }
        val row1Pad = 8
        val sysSettingsBtn = GlassLabControls.createActionPill(context, "Settings", 6, PrismIcons.Type.GEAR, horizontalPadDp = row1Pad, isDismissing = { dialog.isDismissing }) {
            dismissAndInvoke { onOpenSystemSettings?.invoke() }
        }
        val sysWifiBtn = GlassLabControls.createActionPill(
            context,
            "Wi-Fi",
            6,
            PrismIcons.Type.WIFI,
            horizontalPadDp = row1Pad,
            isDismissing = { dialog.isDismissing }
        ) {
            dismissAndInvoke { onOpenWifiSettings?.invoke() }
        }
        val sysHomeBtn = GlassLabControls.createActionPill(
            context,
            "Home",
            0,
            PrismIcons.Type.PLAY,
            horizontalPadDp = row1Pad,
            isDismissing = { dialog.isDismissing }
        ) {
            dismissAndInvoke { onSwitchHomeLauncher?.invoke() }
        }
        val sysBluetoothBtn = GlassLabControls.createActionPill(
            context,
            "Bluetooth",
            if (HomeOverrideBridge.IS_SUPPORTED) 6 else 0,
            PrismIcons.Type.BLUETOOTH,
            "Bluetooth & Remotes Settings",
            isDismissing = { dialog.isDismissing }
        ) {
            dismissAndInvoke { onOpenBluetoothSettings?.invoke() }
        }
        systemRow1.addView(sysSettingsBtn)
        systemRow1.addView(sysWifiBtn)
        systemRow1.addView(sysHomeBtn)
        systemRow2.addView(sysBluetoothBtn)
        systemRows.add(listOf(sysSettingsBtn, sysWifiBtn, sysHomeBtn))
        if (HomeOverrideBridge.IS_SUPPORTED) {
            val sysAccessibilityBtn = GlassLabControls.createActionPill(
                context,
                "Accessibility",
                0,
                PrismIcons.Type.INFO,
                "Open Accessibility Settings",
                isDismissing = { dialog.isDismissing }
            ) {
                dismissAndInvoke { onOpenAccessibilitySettings?.invoke() }
            }
            systemRow2.addView(sysAccessibilityBtn)
            systemRows.add(listOf(sysBluetoothBtn, sysAccessibilityBtn))
        } else {
            systemRows.add(listOf(sysBluetoothBtn))
        }
        systemCol.addView(systemRow1)
        systemCol.addView(systemRow2)

        // Persistent, readable StatusBanner inside the System tab (replaces fleeting ADB/boot Toasts)
        val systemStatusBanner = AuraDesignSystem.createStatusBanner(context).apply {
            container.visibility = View.GONE
        }

        if (HomeOverrideBridge.IS_SUPPORTED) {
            val homeOverridePill = GlassLabControls.createSwitchRow(
                context = context,
                label = "Jio STB Home Override",
                isChecked = { store.isHomeButtonOverrideEnabled() },
                subtitleProvider = {
                    if (cachedServiceActive) {
                        "Service: Active" to AuraDesignSystem.SEMANTIC_SUCCESS
                    } else {
                        "Service: Off (Open Accessibility)" to AuraDesignSystem.TEXT_MUTED
                    }
                },
                topMarginDp = 8,
                isDismissing = { dialog.isDismissing },
                refreshCallbacks = refreshCallbacks
            ) {
                val next = !store.isHomeButtonOverrideEnabled()
                store.setHomeButtonOverrideEnabled(next)
                cachedServiceActive = HomeOverrideBridge.isServiceEnabledInSystem(context)
                if (next && !cachedServiceActive) {
                    val hint = if (Build.VERSION.SDK_INT >= 33) {
                        "Enable 'VelvetTV Jio STB Home Override' in Accessibility Settings. If grayed out on Android 13+, run: adb shell appops set ${context.packageName} ACCESS_RESTRICTED_SETTINGS allow"
                    } else {
                        "Enable 'VelvetTV Jio STB Home Override' in Accessibility Settings to activate."
                    }
                    systemStatusBanner.update(hint, AuraDesignSystem.StatusTone.INFO)
                } else if (next) {
                    systemStatusBanner.update("Jio STB Home Override is active.", AuraDesignSystem.StatusTone.SUCCESS)
                } else {
                    systemStatusBanner.update("", AuraDesignSystem.StatusTone.NEUTRAL)
                }
            }
            systemCol.addView(homeOverridePill)
            systemRows.add(listOf(homeOverridePill))

            if (store.isHomeButtonOverrideEnabled() && !cachedServiceActive) {
                val initHint = if (Build.VERSION.SDK_INT >= 33) {
                    "Enable 'VelvetTV Jio STB Home Override' in Accessibility Settings. If grayed out on Android 13+, run: adb shell appops set ${context.packageName} ACCESS_RESTRICTED_SETTINGS allow"
                } else {
                    "Enable 'VelvetTV Jio STB Home Override' in Accessibility Settings to activate."
                }
                systemStatusBanner.update(initHint, AuraDesignSystem.StatusTone.INFO)
            }
        }

        val bootAutoStartPill = GlassLabControls.createSwitchRow(
            context = context,
            label = "Auto-Start on Boot",
            isChecked = { store.isAutoStartOnBootEnabled() },
            topMarginDp = 8,
            isDismissing = { dialog.isDismissing },
            refreshCallbacks = refreshCallbacks
        ) {
            val next = !store.isAutoStartOnBootEnabled()
            store.setAutoStartOnBootEnabled(next)
            if (next && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val bootHint = if (HomeOverrideBridge.IS_SUPPORTED) {
                    "Android 10+ requires VelvetTV as default Home or Accessibility Home Override for boot auto-start."
                } else {
                    "Android 10+ requires VelvetTV as default Home for boot auto-start."
                }
                systemStatusBanner.update(bootHint, AuraDesignSystem.StatusTone.INFO)
            } else {
                systemStatusBanner.update("", AuraDesignSystem.StatusTone.NEUTRAL)
            }
        }
        systemCol.addView(bootAutoStartPill)
        systemRows.add(listOf(bootAutoStartPill))

        systemCol.addView(
            systemStatusBanner.container,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
        )

        wireActiveTabFocusGraph()

        scroll.addView(scrollContent)
        shellCol.addView(scroll)
        shell.addView(shellCol)
        outerFrame.addView(shell)
        dialog.setContentView(outerFrame)

        fun cleanup(invokeCaller: Boolean) {
            if (!cleanedUp.compareAndSet(false, true)) return
            dismissed.set(true)
            resetConfirmJob?.cancel()
            resetConfirmJob = null
            flushPendingConfigSave()
            dialogScope.cancel()
            onOverscanPreviewActive?.invoke(false)
            dismissFailsafe?.let { mainHandler.removeCallbacks(it) }
            dismissFailsafe = null
            shell.animate().cancel()
            wpStripItems.forEach { it.animate().cancel() }
            auroraStripItems.forEach { it.animate().cancel() }
            pendingThumbLoaders.clear()
            thumbImageViews.forEach { it.setImageDrawable(null) }
            if (invokeCaller && !suppressCallerOnDismiss) onDismiss?.invoke()
        }

        runCleanup = ::cleanup
        dialog.setOnDismissListener { cleanup(invokeCaller = true) }
        dialog.setOnKeyListener { dlg, keyCode, event ->
            val isToggleCloseKey = keyCode == KeyEvent.KEYCODE_MENU ||
                keyCode == KeyEvent.KEYCODE_INFO ||
                keyCode == KeyEvent.KEYCODE_SETTINGS ||
                keyCode == KeyEvent.KEYCODE_HELP ||
                keyCode == KeyEvent.KEYCODE_PROG_BLUE
            if (isToggleCloseKey && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                runCatching { dlg.dismiss() }
                true
            } else {
                false
            }
        }

        val entranceDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION)
        if (entranceDur > 0L) {
            shell.translationX = dpf(80f)
            shell.alpha = 0f
        } else {
            shell.translationX = 0f
            shell.alpha = 1f
        }

        dialog.window?.apply {
            setWindowAnimations(0)
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            val drawerInnerW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 396, widthFraction = 0.88f, overscanPercent = overscanPct)
            val totalWidthPx = (drawerInnerW + dp(8) + outerPadRight).coerceAtMost(dm.widthPixels)
            setLayout(totalWidthPx, WindowManager.LayoutParams.MATCH_PARENT)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        if (hostActivity?.let { it.isFinishing || it.isDestroyed } == true) {
            cleanup(invokeCaller = false)
            return dialog
        }
        runCatching { dialog.show() }.onFailure {
            cleanup(invokeCaller = false)
            return dialog
        }
        if (entranceDur > 0L) {
            shell.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(entranceDur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
        }

        firstFocusable?.let { target ->
            target.requestFocus()
            target.post {
                if (!dismissed.get() && dialog.isShowing && !dialog.isDismissing && target.isAttachedToWindow) {
                    target.requestFocus()
                }
            }
        }
        return dialog
    }
}
