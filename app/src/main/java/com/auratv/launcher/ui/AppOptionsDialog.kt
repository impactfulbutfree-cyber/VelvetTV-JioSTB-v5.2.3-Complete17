package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.auratv.launcher.R
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.CustomShortcutTile

/**
 * Screen 4: App Options Quick Menu.
 * Centered Spatial Liquid Glass card (24dp corners) with Warm Obsidian thumbnail well,
 * hairline dividers separating Launch & Layout, Privacy, and System sections,
 * and a DESTRUCTIVE-styled Uninstall button.
 */
internal interface AuraDismissibleDialog {
    fun dismissImmediately(invokeCallerOnDismiss: Boolean = false)
}

object AppOptionsDialog {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Pure helper determining whether Direct Uninstall should be shown for an app.
     * Hidden for custom shortcuts and system-partition packages ([ApplicationInfo.FLAG_SYSTEM]).
     */
    fun canUninstallApp(packageName: String, appInfoFlags: Int): Boolean {
        if (packageName.isBlank() || CustomShortcutTile.isShortcutPackage(packageName)) return false
        return (appInfoFlags and ApplicationInfo.FLAG_SYSTEM) == 0
    }

    fun show(
        context: Context,
        item: AppItem,
        thumbnail: Drawable?,
        isPinned: Boolean,
        isHidden: Boolean,
        onOpenApp: () -> Unit,
        onTogglePin: () -> Unit,
        onMovePosition: () -> Unit,
        onToggleHide: () -> Unit,
        @Suppress("UNUSED_PARAMETER")
        recycleThumbnailOnDismiss: Boolean = false,
        hasCustomBanner: Boolean = false,
        onResetCustomBanner: (() -> Unit)? = null,
        onAddToFolder: (() -> Unit)? = null,
        isLocked: Boolean = false,
        onToggleLock: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null
    ): Dialog {
        val dm = context.resources.displayMetrics
        val d = dm.density
        fun dp(v: Int) = (v * d).toInt()
        fun dpf(v: Float) = v * d

        var firstFocusable: View? = null
        val actionViews = mutableListOf<View>()
        var animatedRoot: View? = null

        var suppressCallerOnDismiss = false
        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        var cancelModalExit: (() -> Unit)? = null
        val dialog = object : Dialog(context, R.style.Theme_AuraTV_Dialog), AuraDismissibleDialog {
            var isDismissing = false
                private set
            private var forceImmediate = false

            override fun dismiss() {
                val hostFinishing = hostActivity?.let { it.isFinishing || it.isDestroyed } == true
                if (forceImmediate || hostFinishing) {
                    isDismissing = true
                    cancelModalExit?.invoke()
                    cancelModalExit = null
                    animatedRoot?.animate()?.cancel()
                    if (isShowing) runCatching { super.dismiss() }
                    return
                }
                if (isDismissing) return
                val target = animatedRoot
                if (target != null && isShowing) {
                    isDismissing = true
                    if (!suppressCallerOnDismiss) AuraSoundFeedback.playBack(context)
                    cancelModalExit = AuraDesignSystem.runModalExit(target) {
                        cancelModalExit = null
                        forceImmediate = true
                        if (isShowing) runCatching { super.dismiss() }
                    }
                } else {
                    isDismissing = true
                    if (isShowing) runCatching { super.dismiss() }
                }
            }

            override fun dismissImmediately(invokeCallerOnDismiss: Boolean) {
                if (!invokeCallerOnDismiss) suppressCallerOnDismiss = true
                forceImmediate = true
                dismiss()
            }
        }

        val widthPx = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 352, widthFraction = 0.90f)
        val root = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 20, padVDp = 20).apply {
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        animatedRoot = root

        val maxScrollHeightPx = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 560, heightFraction = 0.85f)
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val specMode = MeasureSpec.getMode(heightMeasureSpec)
                val specSize = MeasureSpec.getSize(heightMeasureSpec)
                val cappedHeightSpec = if (specMode == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(maxScrollHeightPx, MeasureSpec.AT_MOST)
                } else {
                    MeasureSpec.makeMeasureSpec(minOf(specSize, maxScrollHeightPx), MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, cappedHeightSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            clipChildren = true
            clipToPadding = true
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(8), dp(6), dp(8), dp(6))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // --- TOP APP HEADER: 78x46dp 16:9 Thumbnail + Bold App Name + Muted Subtitle ---
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val thumbFrame = FrameLayout(context).apply {
            setBackgroundColor(AuraDesignSystem.SURFACE_WELL)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width <= 0 || view.height <= 0) return
                    outline.setRoundRect(0, 0, view.width, view.height, dpf(10f))
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(78), dp(46)).apply {
                marginEnd = dp(14)
            }
        }
        val thumbImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(thumbnail)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        thumbFrame.addView(thumbImg)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            text = item.label
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 18.5f
            typeface = AuraDesignSystem.TYPE_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val isCustomShortcut = CustomShortcutTile.isShortcutPackage(item.packageName)
        val appKind = when {
            isCustomShortcut -> "Custom Shortcut"
            item.isTvApp -> "TV App"
            else -> "Sideloaded App"
        }
        val statusText = if (isPinned) "Pinned to Dock · $appKind" else appKind
        textCol.addView(TextView(context).apply {
            text = statusText
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            textSize = 13f
            typeface = AuraDesignSystem.TYPE_REGULAR
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })

        headerRow.addView(thumbFrame)
        headerRow.addView(textCol)
        col.addView(headerRow)

        col.addView(AuraDesignSystem.createHairlineDivider(context, topMarginDp = 14, bottomMarginDp = 12))

        fun addAction(
            iconType: PrismIcons.Type,
            label: String,
            action: () -> Unit
        ) {
            val pill = LiquidGlassView(context).apply {
                id = View.generateViewId()
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                overrideCornerRadiusDp = 999f
                focusScale = 1.03f
                focusLiftDp = 1.5f
                showTopSpecularGlint = false
                contentDescription = "$label for ${item.label}"
                setPadding(dp(16), dp(0), dp(16), dp(0))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(44)
                ).apply { setMargins(0, dp(4), 0, dp(4)) }
                setOnClickListener {
                    if (dialog.isDismissing) return@setOnClickListener
                    AuraSoundFeedback.playConfirm(context)
                    suppressCallerOnDismiss = true
                    dialog.dismissImmediately(invokeCallerOnDismiss = false)
                    onDismiss?.invoke()
                    action()
                }
            }
            AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")
            if (firstFocusable == null) firstFocusable = pill

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val iconDrawable = PrismIcons.drawable(iconType, AuraDesignSystem.TEXT_PRIMARY, dp(18))
            val iconView = ImageView(context).apply {
                setImageDrawable(iconDrawable)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginEnd = dp(12)
                }
            }
            val tv = TextView(context).apply {
                text = label
                setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                textSize = 14.5f
                typeface = AuraDesignSystem.TYPE_MEDIUM
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }

            pill.setOnFocusChangeListener { _, hasFocus ->
                pill.isLuminousPill = hasFocus
                val fg = if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY
                tv.setTextColor(fg)
                tv.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
                iconDrawable.setTint(fg)
                iconView.invalidate()
                pill.invalidate()
            }

            row.addView(iconView)
            row.addView(tv)
            pill.addView(row)
            actionViews.add(pill)
            col.addView(pill)
        }

        // --- SECTION 1: LAUNCH & LAYOUT ---
        addAction(PrismIcons.Type.PLAY, "Open App") { onOpenApp() }
        addAction(
            if (isPinned) PrismIcons.Type.UNPIN else PrismIcons.Type.PIN,
            if (isPinned) "Unpin from Dock" else "Pin to Dock"
        ) { onTogglePin() }
        addAction(PrismIcons.Type.MOVE, "Move Position") { onMovePosition() }
        if (hasCustomBanner && onResetCustomBanner != null) {
            addAction(PrismIcons.Type.GALLERY, "Reset Custom Banner") { onResetCustomBanner() }
        }
        if (!isCustomShortcut && onAddToFolder != null) {
            addAction(PrismIcons.Type.FOLDER, "Add to Folder…") { onAddToFolder() }
        }

        // --- SECTION 2: PRIVACY ---
        col.addView(AuraDesignSystem.createHairlineDivider(context, topMarginDp = 8, bottomMarginDp = 8))
        addAction(
            PrismIcons.Type.HIDE,
            if (isHidden) "Unhide App" else "Hide App"
        ) { onToggleHide() }
        if (onToggleLock != null) {
            addAction(
                PrismIcons.Type.LOCK,
                if (isLocked) "Unlock App (Remove PIN)" else "Lock App with PIN"
            ) { onToggleLock() }
        }

        // --- SECTION 3: SYSTEM ---
        if (!isCustomShortcut) {
            col.addView(AuraDesignSystem.createHairlineDivider(context, topMarginDp = 8, bottomMarginDp = 8))
            addAction(PrismIcons.Type.INFO, "App Info") {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", item.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(intent) }
                    .onFailure { Toast.makeText(context, "Unable to open App Info", Toast.LENGTH_SHORT).show() }
            }
            val canUninstall = runCatching {
                val appInfo = context.packageManager.getApplicationInfo(item.packageName, 0)
                canUninstallApp(item.packageName, appInfo.flags)
            }.getOrDefault(false)
            if (canUninstall) {
                val uninstallBtn = AuraDesignSystem.createActionButton(
                    context = context,
                    label = "Uninstall",
                    variant = AuraDesignSystem.ButtonVariant.DESTRUCTIVE,
                    contentDescriptionOverride = "Uninstall ${item.label}"
                ) {
                    if (dialog.isDismissing) return@createActionButton
                    suppressCallerOnDismiss = true
                    dialog.dismissImmediately(invokeCallerOnDismiss = false)
                    onDismiss?.invoke()
                    val pkgUri = Uri.fromParts("package", item.packageName, null)
                    val deleteIntent = Intent(Intent.ACTION_DELETE, pkgUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(deleteIntent) }.onFailure {
                        val fallbackIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(fallbackIntent) }
                            .onFailure { Toast.makeText(context, "Unable to uninstall app", Toast.LENGTH_SHORT).show() }
                    }
                }.container.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(44)
                    ).apply { setMargins(0, dp(4), 0, dp(4)) }
                }
                actionViews.add(uninstallBtn)
                col.addView(uninstallBtn)
            }
        }

        for (i in actionViews.indices) {
            actionViews[i].nextFocusUpId = if (i > 0) actionViews[i - 1].id else actionViews[i].id
            actionViews[i].nextFocusDownId = if (i < actionViews.lastIndex) actionViews[i + 1].id else actionViews[i].id
            actionViews[i].nextFocusLeftId = actionViews[i].id
            actionViews[i].nextFocusRightId = actionViews[i].id
        }

        scroll.addView(col)
        root.addView(scroll)
        dialog.setContentView(root, ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setOnDismissListener {
            cancelModalExit?.invoke()
            cancelModalExit = null
            root.animate().cancel()
            thumbImg.setImageDrawable(null)
            // Detach UI-bound thumbnail and let API 28+ NativeAllocationRegistry GC reclaim safely
            if (!suppressCallerOnDismiss) onDismiss?.invoke()
        }
        dialog.setOnKeyListener { dlg, keyCode, event ->
            val isToggleCloseKey = keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO
            if (isToggleCloseKey && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                runCatching { dlg.dismiss() }
                true
            } else {
                false
            }
        }

        AuraDesignSystem.prepareModalEntrance(root)

        AuraDesignSystem.configureTvDialogWindow(dialog.window, widthPx)

        if (hostActivity?.let { it.isFinishing || it.isDestroyed } == true) {
            thumbImg.setImageDrawable(null)
            return dialog
        }
        runCatching { dialog.show() }.onFailure {
            thumbImg.setImageDrawable(null)
            return dialog
        }
        AuraDesignSystem.runModalEntrance(root)

        firstFocusable?.let { target ->
            target.requestFocus()
            target.post {
                if (dialog.isShowing && !dialog.isDismissing) {
                    target.requestFocus()
                }
            }
        }
        return dialog
    }
}
