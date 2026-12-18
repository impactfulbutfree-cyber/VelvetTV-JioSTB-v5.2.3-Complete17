package com.auratv.launcher.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.auratv.launcher.data.AppRepository
import com.auratv.launcher.glass.LiquidGlassEngine
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.model.AppItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Spatial Liquid Glass 16:9 App Card Adapter tuned for 32-inch 1920×1080 @ 50Hz TVs.
 * Shared by:
 *   - Screen 1: Bottom Floating Curved Liquid Glass Dock
 *   - Screen 2: All Apps Spacious Grid
 *
 * Smoothly crossfades asynchronously loaded brand banners & icons over 8 frames @ 50Hz (160ms),
 * eliminating jarring tile pop-in during cold start or fast D-Pad scrolling.
 */
class AppTileAdapter(
    private val repo: AppRepository,
    private val scope: CoroutineScope,
    private val isDockMode: Boolean,
    private val onLaunch: (AppItem) -> Unit,
    private val onLongPress: (AppItem) -> Unit,
    private val onFocused: ((AppItem, Int) -> Unit)? = null,
    private val onFocusCleared: (() -> Unit)? = null,
    private val onNavigateUpFromTop: (() -> Boolean)? = null,
    private val onCardGlowReady: ((AppItem, Int) -> Unit)? = null
) : RecyclerView.Adapter<AppTileAdapter.TileVH>() {

    companion object {
        private const val PAYLOAD_ACCENT = "accent"
        private const val PAYLOAD_DIMENSIONS = "dimensions"
        private const val CARD_CORNER_SCALE = 13f / 26f
        private const val BANNER_LABEL_BG = 0xDE0B0E16.toInt()
        private const val PIN_DOT_BORDER = 0xCC0B0E16.toInt()
    }

    private data class LoadedTileArt(
        val brandBanner: Drawable?,
        val icon: Drawable?,
        val domColor: Int,
        val isDarkIcon: Boolean,
        val showBannerLabel: Boolean = false,
        val prebakedWave: Bitmap? = null
    )

    private var items: List<AppItem> = emptyList()
    private val activeLoadJobs: MutableSet<Job> = Collections.newSetFromMap(ConcurrentHashMap<Job, Boolean>())
    private var diffJob: Job? = null
    private var diffGeneration = 0
    private var pinnedSet: Set<String> = emptySet()
    private var hiddenSet: Set<String> = emptySet()
    private var itemCacheVersions: Map<String, Int> = emptyMap()
    private var reorderingPackage: String? = null
    private var focusedTileCount = 0
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val focusClearRunnable = Runnable {
        if (focusedTileCount <= 0) {
            onFocusCleared?.invoke()
        }
    }
    private var tileWidthPx: Int = 0
    private var tileHeightPx: Int = 0
    private var spanCount: Int = 5
    private var cachedIsLowRam: Boolean? = null

    private val stableIds = HashMap<String, Long>()
    private var nextStableId = 1L
    private val mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    init {
        setHasStableIds(true)
    }

    fun setReorderingPackage(pkg: String?) {
        val prev = reorderingPackage
        if (prev == pkg) return
        reorderingPackage = pkg
        if (prev != null) {
            val idx = items.indexOfFirst { it.packageName == prev }
            if (idx >= 0) notifyItemChanged(idx)
        }
        if (pkg != null) {
            val idx = items.indexOfFirst { it.packageName == pkg }
            if (idx >= 0) notifyItemChanged(idx)
        }
    }

    fun setTileDimensions(widthPx: Int, heightPx: Int, gridSpan: Int = 5) {
        val newSpan = gridSpan.coerceAtLeast(1)
        val changed = tileWidthPx != widthPx || tileHeightPx != heightPx || spanCount != newSpan
        tileWidthPx = widthPx
        tileHeightPx = heightPx
        spanCount = newSpan
        if (changed && items.isNotEmpty()) {
            notifyItemRangeChanged(0, items.size, PAYLOAD_DIMENSIONS)
        }
    }

    override fun getItemId(position: Int): Long {
        val pkg = items.getOrNull(position)?.packageName ?: return RecyclerView.NO_ID
        return stableIds.getOrPut(pkg) { nextStableId++ }
    }

    fun refreshAccentColors() {
        if (items.isNotEmpty()) {
            notifyItemRangeChanged(0, items.size, PAYLOAD_ACCENT)
        }
    }

    fun submitList(
        newItems: List<AppItem>,
        pinned: Set<String>,
        hidden: Set<String>,
        onCommitted: (() -> Unit)? = null
    ) {
        val nextItems = newItems.toList()
        val nextPinned = pinned.toSet()
        val nextHidden = hidden.toSet()

        val gen = ++diffGeneration
        diffJob?.cancel()
        diffJob = null

        val oldItems = items
        val oldPinned = pinnedSet
        val oldHidden = hiddenSet
        val oldCacheVersions = itemCacheVersions

        // Cold-start fast path: bypass DiffUtil completely when hydrating from empty
        if (oldItems.isEmpty()) {
            val newCacheVersions = nextItems.associate { it.packageName to repo.getCacheVersion(it.packageName) }
            items = nextItems
            pinnedSet = nextPinned
            hiddenSet = nextHidden
            itemCacheVersions = newCacheVersions
            if (nextItems.isNotEmpty()) {
                notifyItemRangeInserted(0, nextItems.size)
            }
            onCommitted?.invoke()
            return
        }

        // Fast synchronous path for clear or tiny lists (<= 12 items) to avoid Frame-0 flicker
        if (nextItems.isEmpty() || (oldItems.size <= 12 && nextItems.size <= 12)) {
            val newCacheVersions = nextItems.associate { it.packageName to repo.getCacheVersion(it.packageName) }
            val diffResult = computeDiff(oldItems, nextItems, oldPinned, nextPinned, oldHidden, nextHidden, oldCacheVersions, newCacheVersions)
            items = nextItems
            pinnedSet = nextPinned
            hiddenSet = nextHidden
            itemCacheVersions = newCacheVersions
            diffResult.dispatchUpdatesTo(this)
            onCommitted?.invoke()
            return
        }

        diffJob = scope.launch {
            val (newCacheVersions, diffResult) = withContext(Dispatchers.Default) {
                val versions = nextItems.associate { it.packageName to repo.getCacheVersion(it.packageName) }
                val diff = computeDiff(oldItems, nextItems, oldPinned, nextPinned, oldHidden, nextHidden, oldCacheVersions, versions)
                versions to diff
            }
            if (gen != diffGeneration) return@launch
            items = nextItems
            pinnedSet = nextPinned
            hiddenSet = nextHidden
            itemCacheVersions = newCacheVersions
            if (stableIds.size > nextItems.size + 64) {
                val activePkgs = nextItems.mapTo(HashSet(nextItems.size)) { it.packageName }
                stableIds.keys.retainAll(activePkgs)
            }
            diffResult.dispatchUpdatesTo(this@AppTileAdapter)
            onCommitted?.invoke()
        }
    }

    private fun computeDiff(
        oldItems: List<AppItem>,
        nextItems: List<AppItem>,
        oldPinned: Set<String>,
        nextPinned: Set<String>,
        oldHidden: Set<String>,
        nextHidden: Set<String>,
        oldCacheVersions: Map<String, Int>,
        newCacheVersions: Map<String, Int>
    ): DiffUtil.DiffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldItems.size
        override fun getNewListSize(): Int = nextItems.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldItems[oldItemPosition].packageName == nextItems[newItemPosition].packageName

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val oldItem = oldItems[oldItemPosition]
            val newItem = nextItems[newItemPosition]
            return oldItem.label == newItem.label &&
                oldItem.isTvApp == newItem.isTvApp &&
                oldItem.hasBanner == newItem.hasBanner &&
                oldItem.launchIntent.component == newItem.launchIntent.component &&
                oldPinned.contains(oldItem.packageName) == nextPinned.contains(newItem.packageName) &&
                oldHidden.contains(oldItem.packageName) == nextHidden.contains(newItem.packageName) &&
                oldCacheVersions[oldItem.packageName] == newCacheVersions[newItem.packageName]
        }
    })

    override fun getItemCount(): Int = items.size

    private fun triggerBoundaryNudge(holder: TileVH, dxDp: Float, dyDp: Float) {
        val ctx = holder.card.context
        AuraSoundFeedback.playBoundaryBump(ctx)
        if (!TvDisplayMotion.areAnimationsEnabled()) return
        val d = ctx.resources.displayMetrics.density
        val outDur = TvDisplayMotion.quantizeToActiveDisplay(60L)
        val backDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO).coerceAtLeast(100L)
        if (dxDp != 0f) {
            holder.innerClip.animate().cancel()
            holder.innerClip.animate()
                .translationX(dxDp * d)
                .setDuration(outDur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    holder.innerClip.animate()
                        .translationX(0f)
                        .setDuration(backDur)
                        .setInterpolator(TvDisplayMotion.SPRING_SETTLE)
                        .start()
                }
                .start()
        }
        if (dyDp != 0f) {
            holder.innerClip.animate().cancel()
            holder.innerClip.animate()
                .translationY(dyDp * d)
                .setDuration(outDur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    holder.innerClip.animate()
                        .translationY(0f)
                        .setDuration(backDur)
                        .setInterpolator(TvDisplayMotion.SPRING_SETTLE)
                        .start()
                }
                .start()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileVH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val wPx = if (tileWidthPx > 0) tileWidthPx else dp(if (isDockMode) 136 else 160)
        val hPx = if (tileHeightPx > 0) tileHeightPx else (wPx * 9f / 16f).toInt()
        val hMargin = dp(if (isDockMode) 6 else 9)
        val vMargin = dp(if (isDockMode) 0 else 9)

        val card = LiquidGlassView(ctx).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            isLongClickable = true
            overrideCornerRadiusDp = null
            cornerRadiusScale = CARD_CORNER_SCALE
            focusScale = 1.095f
            focusLiftDp = 8.0f
            showTopSpecularGlint = false
            drawBorderOverChildren = true
            restingBorderAlphaOverride = 68
            layoutParams = RecyclerView.LayoutParams(wPx, hPx).apply {
                setMargins(hMargin, vMargin, hMargin, vMargin)
            }
        }

        // Inner rounded container so both brand banners and translucent tint washes clip cleanly to glass corners
        val innerClip = FrameLayout(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width <= 0 || view.height <= 0) return
                    val r = (LiquidGlassEngine.config.cornerRadius * CARD_CORNER_SCALE * d)
                        .coerceAtMost(min(view.width, view.height) * 0.5f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
        }

        // Full-bleed 16:9 brand banner artwork for matched apps
        val bannerImg = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Fallback unified translucent dark-tinted glass row: centered-left icon in squircle + single-line label
        val iconRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            val padH = dp(if (isDockMode) 11 else 13)
            setPadding(padH, dp(8), padH, dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val badgeSize = dp(if (isDockMode) 38 else 42)
        val iconBadge = FrameLayout(ctx).apply {
            val badgePad = dp(5)
            setPadding(badgePad, badgePad, badgePad, badgePad)
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(10)
            }
        }

        val iconImg = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        iconBadge.addView(iconImg)

        val labelTv = TextView(ctx).apply {
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = if (isDockMode) 14.2f else 15f
            typeface = mediumTypeface
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setShadowLayer(4.5f, 0f, 1.5f, Color.argb(195, 0, 0, 0))
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        iconRow.addView(iconBadge)
        iconRow.addView(labelTv)

        val badgeTv = TextView(ctx).apply {
            setTextColor(AuraDesignSystem.TEXT_ON_LIGHT)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.05f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(7), dp(2), dp(7), dp(2))
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.argb(232, 20, 17, 13))
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(0, dp(6), dp(6), 0)
            }
        }

        // Subtle 12dp champagne-gold pinned indicator dot in All Apps grid mode (hidden in dock mode)
        val pinDotView = View(ctx).apply {
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AuraDesignSystem.ACCENT_GOLD)
                setStroke((1.5f * d).toInt().coerceAtLeast(2), PIN_DOT_BORDER)
            }
            layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(7), dp(7), 0)
            }
        }

        val bannerLabelTv = TextView(ctx).apply {
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = if (isDockMode) 13f else 14f
            typeface = mediumTypeface
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            includeFontPadding = false
            setPadding(dp(10), dp(3), dp(10), dp(3))
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(BANNER_LABEL_BG)
                setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_WELL)
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                setMargins(dp(7), 0, dp(7), dp(6))
            }
        }

        innerClip.addView(bannerImg)
        innerClip.addView(bannerLabelTv)
        innerClip.addView(iconRow)
        innerClip.addView(pinDotView)
        innerClip.addView(badgeTv)
        card.addView(innerClip)

        val holder = TileVH(card, innerClip, bannerImg, bannerLabelTv, iconRow, iconBadge, iconImg, labelTv, badgeTv, pinDotView)

        card.setOnFocusChangeListener { _, hasFocus ->
            holder.card.showTopSpecularGlint = hasFocus
            holder.card.alpha = if (hasFocus || !isDockMode) 1f else 0.92f
            holder.card.elevation = if (hasFocus) 14f * d else 3f * d
            holder.labelTv.setTextColor(if (hasFocus) Color.WHITE else AuraDesignSystem.TEXT_PRIMARY)
            holder.labelTv.typeface = if (hasFocus) Typeface.DEFAULT_BOLD else mediumTypeface
            holder.labelTv.isSelected = hasFocus
            holder.bannerLabelTv.isSelected = hasFocus
            holder.card.invalidate()
            if (hasFocus) {
                if (!holder.isCountedFocused) {
                    holder.isCountedFocused = true
                    focusedTileCount++
                }
                mainHandler.removeCallbacks(focusClearRunnable)
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    items.getOrNull(pos)?.let { onFocused?.invoke(it, pos) }
                }
            } else {
                if (holder.isCountedFocused) {
                    holder.isCountedFocused = false
                    focusedTileCount = (focusedTileCount - 1).coerceAtLeast(0)
                }
                if (onFocusCleared != null) {
                    mainHandler.removeCallbacks(focusClearRunnable)
                    mainHandler.post(focusClearRunnable)
                }
            }
        }
        card.setOnClickListener {
            currentItemFor(holder)?.let { onLaunch(it) }
        }
        card.setOnLongClickListener {
            val item = currentItemFor(holder) ?: return@setOnLongClickListener false
            onLongPress(item)
            true
        }
        card.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val isOptionsKey = keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO
            if (event.repeatCount == 0 && isOptionsKey) {
                val item = currentItemFor(holder) ?: return@setOnKeyListener false
                onLongPress(item)
                return@setOnKeyListener true
            }
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || items.isEmpty()) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (onNavigateUpFromTop != null) {
                        val isTopRow = if (isDockMode) true else (pos in 0 until spanCount)
                        if (isTopRow) onNavigateUpFromTop.invoke() else false
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    val atLeftEdge = if (isDockMode) pos == 0 else (pos % spanCount == 0)
                    if (atLeftEdge) {
                        if (event.repeatCount == 0) triggerBoundaryNudge(holder, dxDp = -4f, dyDp = 0f)
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val atRightEdge = if (isDockMode) pos == items.lastIndex else (pos % spanCount == spanCount - 1 || pos == items.lastIndex)
                    if (atRightEdge) {
                        if (event.repeatCount == 0) triggerBoundaryNudge(holder, dxDp = 4f, dyDp = 0f)
                        true
                    } else {
                        false
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (isDockMode) {
                        if (event.repeatCount == 0) triggerBoundaryNudge(holder, dxDp = 0f, dyDp = 4f)
                        true
                    } else {
                        val lastRowStart = ((items.size - 1) / spanCount) * spanCount
                        if (pos >= lastRowStart) {
                            if (event.repeatCount == 0) triggerBoundaryNudge(holder, dxDp = 0f, dyDp = 4f)
                            true
                        } else if (pos + spanCount >= items.size) {
                            val targetIdx = items.lastIndex
                            val rv = holder.itemView.parent as? RecyclerView
                            if (rv != null) {
                                rv.scrollToPosition(targetIdx)
                                val targetView = rv.findViewHolderForLayoutPosition(targetIdx)?.itemView
                                if (targetView != null) {
                                    targetView.requestFocus()
                                } else {
                                    rv.post {
                                        if (!rv.isAttachedToWindow || targetIdx !in items.indices) return@post
                                        rv.findViewHolderForLayoutPosition(targetIdx)?.itemView?.requestFocus()
                                    }
                                }
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                    }
                }
                else -> false
            }
        }

        return holder
    }

    private fun currentItemFor(holder: TileVH): AppItem? {
        val pos = holder.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION) return null
        return items.getOrNull(pos)
    }

    override fun onBindViewHolder(holder: TileVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_ACCENT || it == PAYLOAD_DIMENSIONS }) {
            val hasDimensions = payloads.any { it == PAYLOAD_DIMENSIONS }
            val hasAccent = payloads.any { it == PAYLOAD_ACCENT }
            val item = items.getOrNull(position) ?: return
            if (holder.boundPackage != item.packageName ||
                holder.boundCacheVersion != repo.getCacheVersion(item.packageName)
            ) {
                super.onBindViewHolder(holder, position, payloads)
                return
            }
            if (hasDimensions && tileWidthPx > 0 && tileHeightPx > 0) {
                val lp = holder.card.layoutParams
                if (lp != null && (lp.width != tileWidthPx || lp.height != tileHeightPx)) {
                    lp.width = tileWidthPx
                    lp.height = tileHeightPx
                    holder.card.layoutParams = lp
                }
                holder.lastCornerRadiusDp = LiquidGlassEngine.config.cornerRadius
                holder.card.invalidateOutline()
                holder.innerClip.invalidateOutline()
            }
            if (hasAccent) {
                if (holder.boundPackage == item.packageName && holder.artLoaded) {
                    val resolvedGlow = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                        ?: BrandBannerFactory.peekDominantColor(item.packageName)
                    holder.card.customGlowColor = resolvedGlow
                    holder.card.invalidate()
                } else {
                    super.onBindViewHolder(holder, position, payloads)
                    return
                }
            }
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onBindViewHolder(holder: TileVH, position: Int) {
        val item = items[position]
        val appCtx = holder.card.context.applicationContext
        val d = holder.card.resources.displayMetrics.density
        val currentCacheVer = repo.getCacheVersion(item.packageName)
        val samePackageAndCache = holder.boundPackage == item.packageName && holder.boundCacheVersion == currentCacheVer
        if (tileWidthPx > 0 && tileHeightPx > 0) {
            val lp = holder.card.layoutParams
            if (lp != null && (lp.width != tileWidthPx || lp.height != tileHeightPx)) {
                lp.width = tileWidthPx
                lp.height = tileHeightPx
                holder.card.layoutParams = lp
            }
        }
        holder.boundPackage = item.packageName
        holder.boundCacheVersion = currentCacheVer
        holder.labelTv.text = item.label
        holder.bannerLabelTv.text = item.label
        val initialGlow = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
        if (initialGlow != null || !samePackageAndCache) {
            holder.card.customGlowColor = initialGlow
        }
        val currentCornerRadiusDp = LiquidGlassEngine.config.cornerRadius
        if (holder.lastCornerRadiusDp != currentCornerRadiusDp) {
            holder.lastCornerRadiusDp = currentCornerRadiusDp
            holder.innerClip.invalidateOutline()
        }

        val focused = holder.card.isFocused
        holder.card.showTopSpecularGlint = focused
        holder.labelTv.setTextColor(if (focused) Color.WHITE else AuraDesignSystem.TEXT_PRIMARY)
        holder.labelTv.typeface = if (focused) Typeface.DEFAULT_BOLD else mediumTypeface
        holder.labelTv.isSelected = focused
        holder.bannerLabelTv.isSelected = focused
        if (!focused) {
            holder.card.animate().cancel()
            holder.innerClip.animate().cancel()
            holder.card.scaleX = 1f
            holder.card.scaleY = 1f
            holder.card.translationX = 0f
            holder.card.translationY = 0f
            holder.card.translationZ = 0f
            holder.innerClip.translationX = 0f
            holder.innerClip.translationY = 0f
        }

        // Keep cards ultra-clean (show reorder pill when reordering, HIDDEN badge when revealed, or subtle pin dot in All Apps grid)
        val isPinned = pinnedSet.contains(item.packageName)
        val isHidden = hiddenSet.contains(item.packageName)
        val isReordering = reorderingPackage == item.packageName
        val badgeStrokePx = (1f * d).toInt().coerceAtLeast(1)
        if (isReordering) {
            holder.badgeTv.visibility = View.VISIBLE
            holder.badgeTv.text = "← → Move · OK Drop"
            holder.badgeTv.setTextColor(AuraDesignSystem.ACCENT_GOLD)
            (holder.badgeTv.background as? GradientDrawable)?.apply {
                setColor(Color.argb(232, 20, 17, 13))
                setStroke(badgeStrokePx, Color.argb(175, 239, 201, 120))
            }
            holder.pinDotView.visibility = View.GONE
        } else if (isHidden) {
            holder.badgeTv.visibility = View.VISIBLE
            holder.badgeTv.text = "HIDDEN"
            holder.badgeTv.setTextColor(Color.WHITE)
            (holder.badgeTv.background as? GradientDrawable)?.apply {
                setColor(Color.argb(232, 20, 17, 13))
                setStroke(badgeStrokePx, Color.argb(175, 252, 165, 165))
            }
            holder.pinDotView.visibility = View.GONE
        } else {
            holder.badgeTv.visibility = View.GONE
            holder.pinDotView.visibility = if (!isDockMode && isPinned) View.VISIBLE else View.GONE
        }
        holder.card.contentDescription = buildString {
            append(item.label)
            if (isReordering) append(", reordering mode")
            if (isPinned) append(", pinned to dock")
            if (isHidden) append(", hidden")
        }

        val alreadyLoaded = samePackageAndCache && (holder.artLoaded || holder.bannerImg.drawable != null || holder.iconImg.drawable != null)
        val alreadyLoading = samePackageAndCache && holder.loadJob?.isActive == true
        if (alreadyLoaded) {
            holder.bannerImg.animate().cancel()
            holder.iconRow.animate().cancel()
            holder.iconImg.animate().cancel()
            holder.bannerImg.alpha = 1f
            holder.iconRow.alpha = 1f
            holder.iconImg.alpha = 1f
            val resolvedGlow = holder.card.customGlowColor
                ?: BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                ?: BrandBannerFactory.peekDominantColor(item.packageName)
                ?: LiquidGlassEngine.accentColor
            onCardGlowReady?.invoke(item, resolvedGlow)
            return
        }
        if (!alreadyLoading) {
            holder.artLoaded = false
            holder.loadJob?.cancel()
            holder.loadJob = null
            holder.bannerImg.animate().cancel()
            holder.bannerImg.alpha = 1f
            holder.bannerImg.setImageDrawable(null)
            holder.bannerImg.visibility = View.GONE
            holder.bannerLabelTv.visibility = View.GONE
            holder.iconRow.animate().cancel()
            holder.iconRow.alpha = 1f
            holder.iconRow.visibility = View.VISIBLE
            holder.iconImg.animate().cancel()
            holder.iconImg.alpha = 1f
            holder.iconImg.setImageDrawable(null)
            holder.iconBadge.background = null
            holder.iconRow.background = null
            holder.card.isOpaqueContentCovered = false

            val fallbackAccent = LiquidGlassEngine.accentColor

            // Synchronous RAM-cache fast path: binds immediately on Frame 0 with zero blank flash
            val hasCustomDiskBanner = BrandBannerFactory.hasCustomBannerOnDisk(appCtx, item.packageName)
            val cachedBanner = BrandBannerFactory.peekCachedBrandBanner(appCtx, item.packageName, item.label)
            if (cachedBanner != null) {
                val dom = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label) ?: fallbackAccent
                val showGenericLabel = !hasCustomDiskBanner && BrandBannerFactory.isGenericCategoryBanner(item.packageName, item.label)
                applyTileArt(holder, item, LoadedTileArt(cachedBanner, null, dom, false, showGenericLabel), fallbackAccent, d, animateIn = false)
                return
            }
            val hasBundledBrand = BrandBannerFactory.detectBrandKey(item.packageName, item.label) != null
            if (BrandBannerFactory.isKnownNoCustomBannerOnDisk(item.packageName) && !hasBundledBrand) {
                val cachedNativeBanner = repo.peekCachedBanner(item.packageName)
                if (cachedNativeBanner != null) {
                    val dom = BrandBannerFactory.peekDominantColor(item.packageName) ?: fallbackAccent
                    applyTileArt(holder, item, LoadedTileArt(cachedNativeBanner, null, dom, false, false), fallbackAccent, d, animateIn = false)
                    return
                }
                if (!item.hasBanner) {
                    val cachedIcon = repo.peekCachedIcon(item.packageName)
                    val cachedDom = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                        ?: BrandBannerFactory.peekDominantColor(item.packageName)
                    val cachedDark = BrandBannerFactory.peekDarkIcon(item.packageName)
                    val cachedWave = cachedDom?.let { BrandBannerFactory.peekWaveBackdrop(it) }
                    if (cachedIcon != null && cachedDom != null && cachedDark != null && cachedWave != null) {
                        applyTileArt(holder, item, LoadedTileArt(null, cachedIcon, cachedDom, cachedDark, false, cachedWave), fallbackAccent, d, animateIn = false)
                        return
                    }
                }
            }

            val job = scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    try {
                        val brandBanner = BrandBannerFactory.getBrandBanner(appCtx, item.packageName, item.label)
                        val isCustom = BrandBannerFactory.hasCustomBannerOnDisk(appCtx, item.packageName)
                        if (brandBanner != null) {
                            val dom = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                                ?: BrandBannerFactory.extractDominantColor(item.packageName, brandBanner, fallbackAccent)
                            val showGenericLabel = !isCustom && BrandBannerFactory.isGenericCategoryBanner(item.packageName, item.label)
                            LoadedTileArt(brandBanner, null, dom, false, showGenericLabel)
                        } else {
                            val nativeBanner = repo.loadBanner(item.packageName, item.launchIntent.component)
                            if (nativeBanner != null) {
                                val dom = BrandBannerFactory.extractDominantColor(item.packageName, nativeBanner, fallbackAccent)
                                LoadedTileArt(nativeBanner, null, dom, false, false)
                            } else {
                                val icon = repo.loadIcon(item.packageName, item.launchIntent.component)
                                val dom = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                                    ?: BrandBannerFactory.extractDominantColor(item.packageName, icon, fallbackAccent)
                                val darkIcon = BrandBannerFactory.isDarkIcon(item.packageName, icon)
                                val waveBmp = BrandBannerFactory.prebakeWaveBackdrop(dom)
                                LoadedTileArt(null, icon, dom, darkIcon, false, waveBmp)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (holder.boundPackage == item.packageName && holder.boundCacheVersion == currentCacheVer) {
                    val canFade = holder.card.isAttachedToWindow && holder.card.isShown && holder.card.width > 0
                    applyTileArt(holder, item, loaded, fallbackAccent, d, animateIn = canFade)
                }
            }
            activeLoadJobs.add(job)
            job.invokeOnCompletion { activeLoadJobs.remove(job) }
            holder.loadJob = job
        }
    }

    private fun applyTileArt(
        holder: TileVH,
        item: AppItem,
        loaded: LoadedTileArt?,
        fallbackAccent: Int,
        density: Float,
        animateIn: Boolean
    ) {
        holder.artLoaded = loaded != null && (loaded.brandBanner != null || loaded.icon != null)
        val domColor = loaded?.domColor ?: fallbackAccent
        holder.card.customGlowColor = domColor
        onCardGlowReady?.invoke(item, domColor)

        holder.bannerImg.animate().cancel()
        holder.iconRow.animate().cancel()
        holder.iconImg.animate().cancel()

        val shouldAnimate = animateIn && TvDisplayMotion.areAnimationsEnabled()
        val banner = loaded?.brandBanner
        if (banner != null) {
            holder.card.isOpaqueContentCovered = true
            holder.bannerImg.setImageDrawable(banner)
            holder.bannerImg.visibility = View.VISIBLE
            holder.bannerLabelTv.visibility = if (loaded.showBannerLabel) View.VISIBLE else View.GONE
            holder.iconRow.visibility = View.GONE
            holder.iconRow.alpha = 1f
            holder.iconImg.setImageDrawable(null)
            holder.iconImg.alpha = 1f
            holder.iconBadge.background = null
            holder.iconRow.background = null
            if (shouldAnimate) {
                holder.bannerImg.alpha = 0f
                holder.bannerImg.animate()
                    .alpha(1f)
                    .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE))
                    .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                    .withEndAction { holder.bannerImg.alpha = 1f }
                    .start()
            } else {
                holder.bannerImg.alpha = 1f
            }
        } else {
            holder.card.isOpaqueContentCovered = false
            holder.bannerImg.setImageDrawable(null)
            holder.bannerImg.alpha = 1f
            holder.bannerImg.visibility = View.GONE
            holder.bannerLabelTv.visibility = View.GONE
            holder.iconRow.visibility = View.VISIBLE
            holder.iconRow.alpha = 1f
            holder.iconImg.setImageDrawable(loaded?.icon)
            holder.iconBadge.background = BrandBannerFactory.createIconBackingDrawable(
                domColor,
                loaded?.isDarkIcon ?: false,
                density
            )
            holder.iconRow.background = BrandBannerFactory.createUnifiedCardBackground(domColor, loaded?.prebakedWave)
            if (shouldAnimate && loaded?.icon != null) {
                holder.iconImg.alpha = 0f
                holder.iconImg.animate()
                    .alpha(1f)
                    .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE))
                    .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                    .withEndAction { holder.iconImg.alpha = 1f }
                    .start()
            } else {
                holder.iconImg.alpha = 1f
            }
        }
        holder.card.invalidate()
    }

    override fun onViewAttachedToWindow(holder: TileVH) {
        super.onViewAttachedToWindow(holder)
        holder.iconRow.animate().cancel()
        holder.iconRow.alpha = 1f
        if (holder.artLoaded) {
            holder.bannerImg.animate().cancel()
            holder.iconImg.animate().cancel()
            holder.bannerImg.alpha = 1f
            holder.iconImg.alpha = 1f
        }
    }

    override fun onViewDetachedFromWindow(holder: TileVH) {
        super.onViewDetachedFromWindow(holder)
        if (holder.isCountedFocused) {
            holder.isCountedFocused = false
            focusedTileCount = (focusedTileCount - 1).coerceAtLeast(0)
            if (focusedTileCount <= 0 && onFocusCleared != null) {
                mainHandler.removeCallbacks(focusClearRunnable)
                mainHandler.post(focusClearRunnable)
            }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        diffJob?.cancel()
        diffJob = null
        mainHandler.removeCallbacks(focusClearRunnable)
        focusedTileCount = 0
        val snapshot = activeLoadJobs.toList()
        activeLoadJobs.clear()
        snapshot.forEach { it.cancel() }
    }

    override fun onFailedToRecycleView(holder: TileVH): Boolean {
        holder.bannerImg.animate().cancel()
        holder.iconRow.animate().cancel()
        holder.iconImg.animate().cancel()
        holder.card.animate().cancel()
        holder.innerClip.animate().cancel()
        holder.card.scaleX = 1f
        holder.card.scaleY = 1f
        holder.card.translationX = 0f
        holder.card.translationY = 0f
        holder.card.translationZ = 0f
        holder.innerClip.translationX = 0f
        holder.innerClip.translationY = 0f
        return true
    }

    override fun onViewRecycled(holder: TileVH) {
        super.onViewRecycled(holder)
        if (holder.isCountedFocused) {
            holder.isCountedFocused = false
            focusedTileCount = (focusedTileCount - 1).coerceAtLeast(0)
        }
        holder.boundPackage = ""
        holder.boundCacheVersion = -1
        holder.artLoaded = false
        holder.loadJob?.let {
            it.cancel()
            activeLoadJobs.remove(it)
        }
        holder.loadJob = null
        holder.bannerImg.animate().cancel()
        holder.bannerImg.alpha = 1f
        holder.bannerImg.setImageDrawable(null)
        holder.bannerImg.visibility = View.GONE
        holder.bannerLabelTv.visibility = View.GONE
        holder.pinDotView.visibility = View.GONE
        holder.iconRow.animate().cancel()
        holder.iconRow.alpha = 1f
        holder.iconRow.visibility = View.VISIBLE
        holder.iconImg.animate().cancel()
        holder.iconImg.alpha = 1f
        holder.iconImg.setImageDrawable(null)
        holder.iconBadge.background = null
        holder.iconRow.background = null
        holder.card.isOpaqueContentCovered = false
        holder.card.showTopSpecularGlint = false
        holder.card.animate().cancel()
        holder.innerClip.animate().cancel()
        holder.card.scaleX = 1f
        holder.card.scaleY = 1f
        holder.card.translationX = 0f
        holder.card.translationY = 0f
        holder.card.translationZ = 0f
        holder.innerClip.translationX = 0f
        holder.innerClip.translationY = 0f
    }

    class TileVH(
        val card: LiquidGlassView,
        val innerClip: FrameLayout,
        val bannerImg: ImageView,
        val bannerLabelTv: TextView,
        val iconRow: LinearLayout,
        val iconBadge: FrameLayout,
        val iconImg: ImageView,
        val labelTv: TextView,
        val badgeTv: TextView,
        val pinDotView: View
    ) : RecyclerView.ViewHolder(card) {
        var boundPackage: String = ""
        var boundCacheVersion: Int = -1
        var lastCornerRadiusDp: Int = -1
        var artLoaded: Boolean = false
        var isCountedFocused: Boolean = false
        var loadJob: Job? = null
    }
}
