package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.auratv.launcher.R
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.RemoteShortcutSlot
import java.util.Locale

/**
 * Spatial Cinema modal for configuring the 4 hardware TV remote color keys (Red / Green / Yellow / Blue).
 * Supports Left/Right D-pad cycling with `‹ ... ›` chevrons on each slot pill and auto-focuses the
 * currently assigned app in the app picker.
 */
object RemoteShortcutsDialog {

    private val BUILT_IN_TARGETS = listOf(
        PrefsStore.SHORTCUT_NONE,
        PrefsStore.SHORTCUT_GLASS_LAB,
        PrefsStore.SHORTCUT_ALL_APPS,
        PrefsStore.SHORTCUT_SEARCH,
        PrefsStore.SHORTCUT_ZEN_MODE,
        PrefsStore.SHORTCUT_IDLE_NOW,
        PrefsStore.SHORTCUT_BLUETOOTH
    )

    fun describeTarget(target: String, apps: List<AppItem>): String {
        return when (target) {
            PrefsStore.SHORTCUT_NONE -> "Unassigned"
            PrefsStore.SHORTCUT_GLASS_LAB,
            PrefsStore.SHORTCUT_QUICK_CONTROLS -> "Open Glass Lab"
            PrefsStore.SHORTCUT_ALL_APPS -> "Open All Apps"
            PrefsStore.SHORTCUT_SEARCH -> "Open Quick Search"
            PrefsStore.SHORTCUT_ZEN_MODE -> "Toggle Zen Mode"
            PrefsStore.SHORTCUT_IDLE_NOW -> "Start Idle Showcase"
            PrefsStore.SHORTCUT_BLUETOOTH -> "Open Bluetooth Settings"
            else -> if (target.startsWith("app:")) {
                val pkg = target.removePrefix("app:")
                val label = apps.firstOrNull { it.packageName == pkg }?.label ?: pkg
                "App: $label"
            } else {
                "Unassigned"
            }
        }
    }

    fun show(
        context: Context,
        store: PrefsStore,
        apps: List<AppItem>,
        onDismiss: () -> Unit
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)

        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 560, widthFraction = 0.86f)
        val outerMaxH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 580, heightFraction = 0.86f)
        val listMaxH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 280, heightFraction = 0.44f)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        lateinit var dialog: Dialog
        var dismissed = false
        var suppressCallerOnDismiss = false
        var activeAppPickSlot: RemoteShortcutSlot? = null
        var firstSlotFocusable: View? = null

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 28, padVDp = 24)

        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false

        fun finishExit(invokeCaller: Boolean, animate: Boolean = false, playBackSound: Boolean = false) {
            if (dismissed) {
                if (!animate) {
                    cancelModalExit?.invoke()
                    cancelModalExit = null
                    if (dialog.isShowing) runCatching { dialog.dismiss() }
                    if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                        callerDismissInvoked = true
                        onDismiss()
                    }
                }
                return
            }
            dismissed = true
            if (playBackSound) {
                AuraSoundFeedback.playBack(context)
            }
            val completeDismiss = {
                cancelModalExit = null
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                    callerDismissInvoked = true
                    onDismiss()
                }
            }
            if (animate && !AuraDesignSystem.isHostActivityFinishing(context) && dialog.isShowing) {
                cancelModalExit = AuraDesignSystem.runModalExit(card, completeDismiss)
            } else {
                card.animate().cancel()
                completeDismiss()
            }
        }

        val rootCol = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(outerMaxH, MeasureSpec.AT_MOST)
                } else {
                    val allowed = MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(outerMaxH)
                    MeasureSpec.makeMeasureSpec(allowed, MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, cappedH)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        card.addView(
            rootCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val kickerTv = AuraDesignSystem.createSectionKicker(context, "REMOTE SHORTCUTS", topMarginDp = 0, bottomMarginDp = 6)
        val titleTv = AuraDesignSystem.createModalTitle(context, "Remote Color Keys")
        val subTv = AuraDesignSystem.createModalSubtitle(
            context,
            "Press OK or ◀ on a color key to cycle built-in actions, or press ▶ for Pick App to bind any installed app.",
            topMarginDp = 6,
            bottomMarginDp = 16
        )
        rootCol.addView(kickerTv)
        rootCol.addView(titleTv)
        rootCol.addView(subTv)

        val contentHost = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        rootCol.addView(contentHost)

        lateinit var renderSlotsMode: () -> Unit
        lateinit var renderAppPickerMode: (RemoteShortcutSlot) -> Unit

        renderSlotsMode = {
            activeAppPickSlot = null
            kickerTv.text = "REMOTE SHORTCUTS"
            titleTv.text = "Remote Color Keys"
            subTv.text = "Press OK or ◀ on a color key to cycle built-in actions, or press ▶ for Pick App to bind any installed app."
            contentHost.removeAllViews()

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(2), dp(2), dp(2), dp(4))
            }
            val orderedRows = ArrayList<List<View>>()

            RemoteShortcutSlot.entries.forEach { slot ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }

                val currentTarget = store.getRemoteShortcut(slot)
                val currentDesc = describeTarget(currentTarget, apps)

                val slotPill = LiquidGlassView(context).apply {
                    id = View.generateViewId()
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isNestedPill = true
                    overrideCornerRadiusDp = 14f
                    focusScale = 1.02f
                    focusLiftDp = 0f
                    contentDescription = "${slot.label}: $currentDesc. Press OK or Left to cycle action, or Right for Pick App."
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                }
                AuraDesignSystem.applyRoleDelegate(slotPill, "android.widget.Button")
                val slotInner = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val dot = View(context).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(slot.badgeColor)
                        setStroke(dp(1).coerceAtLeast(1), 0x88FFFFFF.toInt())
                    }
                }
                val slotNameTv = TextView(context).apply {
                    text = slot.label
                    setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPadding(dp(10), 0, dp(8), 0)
                }
                val targetTv = TextView(context).apply {
                    text = "‹ $currentDesc"
                    setTextColor(if (currentTarget == PrefsStore.SHORTCUT_NONE) AuraDesignSystem.TEXT_MUTED else AuraDesignSystem.ACCENT_GOLD)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    maxLines = 1
                    maxWidth = dp(210)
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                slotInner.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)))
                slotInner.addView(slotNameTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                slotInner.addView(targetTv)
                slotPill.addView(
                    slotInner,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_VERTICAL
                    )
                )

                fun cycleBuiltInTarget(delta: Int) {
                    val rawCur = store.getRemoteShortcut(slot)
                    val cur = if (rawCur == PrefsStore.SHORTCUT_QUICK_CONTROLS) PrefsStore.SHORTCUT_GLASS_LAB else rawCur
                    val curIdx = BUILT_IN_TARGETS.indexOf(cur)
                    val nextIdx = if (curIdx < 0) {
                        if (delta >= 0) 0 else BUILT_IN_TARGETS.lastIndex
                    } else {
                        (curIdx + delta + BUILT_IN_TARGETS.size) % BUILT_IN_TARGETS.size
                    }
                    val nextTarget = BUILT_IN_TARGETS[nextIdx]
                    store.saveRemoteShortcut(slot, nextTarget)
                    val nextDesc = describeTarget(nextTarget, apps)
                    targetTv.text = "‹ $nextDesc"
                    slotPill.contentDescription = "${slot.label}: $nextDesc. Press OK or Left to cycle action, or Right for Pick App."
                    AuraSoundFeedback.playConfirm(context)
                    if (!slotPill.isFocused) {
                        targetTv.setTextColor(
                            if (nextTarget == PrefsStore.SHORTCUT_NONE) AuraDesignSystem.TEXT_MUTED else AuraDesignSystem.ACCENT_GOLD
                        )
                    }
                }

                slotPill.setOnFocusChangeListener { _, hasFocus ->
                    val assigned = store.getRemoteShortcut(slot) != PrefsStore.SHORTCUT_NONE
                    slotPill.isLuminousPill = hasFocus
                    slotNameTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                    targetTv.setTextColor(
                        when {
                            hasFocus -> AuraDesignSystem.TEXT_ON_LIGHT
                            assigned -> AuraDesignSystem.ACCENT_GOLD
                            else -> AuraDesignSystem.TEXT_MUTED
                        }
                    )
                    slotPill.invalidate()
                }
                slotPill.setOnClickListener {
                    cycleBuiltInTarget(+1)
                }
                slotPill.setOnKeyListener { _, keyCode, event ->
                    // Let DPAD_RIGHT pass through to the adjacent "Pick App" button;
                    // OK/Click cycles forward and DPAD_LEFT cycles backward.
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        cycleBuiltInTarget(-1)
                        return@setOnKeyListener true
                    }
                    false
                }

                val pickAppRefs = AuraDesignSystem.createActionButton(
                    context,
                    "Pick App",
                    AuraDesignSystem.ButtonVariant.SECONDARY,
                    contentDescriptionOverride = "Pick app for ${slot.label}"
                ) {
                    renderAppPickerMode(slot)
                }
                val pickAppBtn = pickAppRefs.container

                row.addView(slotPill, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(10) })
                row.addView(pickAppBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
                col.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
                orderedRows.add(listOf(slotPill, pickAppBtn))
            }

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
                setPadding(0, dp(10), 0, 0)
            }
            val resetRefs = AuraDesignSystem.createActionButton(
                context,
                "Reset Defaults",
                AuraDesignSystem.ButtonVariant.SUBTLE
            ) {
                store.resetRemoteShortcuts()
                renderSlotsMode()
            }
            val doneRefs = AuraDesignSystem.createActionButton(
                context,
                "Done",
                AuraDesignSystem.ButtonVariant.PRIMARY,
                playConfirmSound = false
            ) {
                finishExit(invokeCaller = true, animate = true, playBackSound = true)
            }
            val resetBtn = resetRefs.container
            val doneBtn = doneRefs.container
            footer.addView(resetBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(10) })
            footer.addView(doneBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
            col.addView(footer)
            orderedRows.add(listOf(resetBtn, doneBtn))

            for (r in orderedRows.indices) {
                val row = orderedRows[r]
                val upRow = orderedRows.getOrNull(r - 1)
                val downRow = orderedRows.getOrNull(r + 1)
                for (c in row.indices) {
                    val v = row[c]
                    v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                    v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                    v.nextFocusUpId = if (upRow != null) upRow[c.coerceAtMost(upRow.lastIndex)].id else v.id
                    v.nextFocusDownId = if (downRow != null) downRow[c.coerceAtMost(downRow.lastIndex)].id else v.id
                }
            }

            contentHost.addView(col)
            val firstTarget = orderedRows.firstOrNull()?.firstOrNull()
            firstSlotFocusable = firstTarget
            firstTarget?.requestFocus()
            firstTarget?.post { if (!dismissed && dialog.isShowing && firstTarget.isAttachedToWindow) firstTarget.requestFocus() }
        }

        renderAppPickerMode = { slot ->
            activeAppPickSlot = slot
            kickerTv.text = "BIND APP SHORTCUT"
            titleTv.text = "Assign ${slot.label}"
            subTv.text = "Choose an installed app to launch immediately whenever ${slot.label} is pressed."
            contentHost.removeAllViews()

            val currentBoundPkg = store.getRemoteShortcut(slot).takeIf { it.startsWith("app:") }?.removePrefix("app:")

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(2), dp(2), dp(2), dp(4))
            }

            val backRefs = AuraDesignSystem.createActionButton(
                context,
                "← Back to Keys",
                AuraDesignSystem.ButtonVariant.SECONDARY,
                playConfirmSound = false
            ) {
                AuraSoundFeedback.playBack(context)
                renderSlotsMode()
            }
            val backBtn = backRefs.container

            val sortedApps = apps.sortedBy { it.label.lowercase(Locale.ROOT) }
            val boundIdx = if (currentBoundPkg != null) {
                sortedApps.indexOfFirst { it.packageName == currentBoundPkg }
            } else {
                -1
            }
            val initialFocusIdx = if (boundIdx >= 0) boundIdx else 0

            var appRecycler: RecyclerView? = null
            if (sortedApps.isEmpty()) {
                col.addView(
                    TextView(context).apply {
                        text = "No installed apps available to bind."
                        setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(28), dp(12), dp(28))
                    },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(12)
                    }
                )
            } else {
                val recycler = object : RecyclerView(context) {
                    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                        val cappedH = if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) {
                            MeasureSpec.makeMeasureSpec(listMaxH, MeasureSpec.AT_MOST)
                        } else {
                            val allowed = MeasureSpec.getSize(heightSpec).coerceAtMost(listMaxH)
                            MeasureSpec.makeMeasureSpec(allowed, MeasureSpec.AT_MOST)
                        }
                        super.onMeasure(widthSpec, cappedH)
                    }
                }.apply {
                    id = View.generateViewId()
                    layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
                    itemAnimator = null
                    setHasFixedSize(false)
                    isVerticalScrollBarEnabled = true
                    overScrollMode = View.OVER_SCROLL_NEVER
                    clipChildren = false
                    clipToPadding = false
                    outlineProvider = ViewOutlineProvider.BOUNDS
                    clipToOutline = true
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    adapter = AppPickerAdapter(
                        context = context,
                        apps = sortedApps,
                        currentBoundPkg = currentBoundPkg,
                        dp = ::dp,
                        backBtnId = backBtn.id,
                        onSelect = { app ->
                            AuraSoundFeedback.playConfirm(context)
                            store.saveRemoteShortcut(slot, "app:${app.packageName}")
                            renderSlotsMode()
                        }
                    )
                }
                appRecycler = recycler
                col.addView(
                    recycler,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(12)
                    }
                )
            }

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
            }
            footer.addView(backBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
            col.addView(footer)

            backBtn.nextFocusUpId = if (appRecycler != null) View.NO_ID else backBtn.id
            backBtn.nextFocusDownId = backBtn.id
            backBtn.nextFocusLeftId = backBtn.id
            backBtn.nextFocusRightId = backBtn.id
            appRecycler?.let { rv ->
                backBtn.setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN) {
                        val lastPos = (rv.adapter?.itemCount ?: 0) - 1
                        if (lastPos >= 0) {
                            val target = rv.findViewHolderForAdapterPosition(lastPos)?.itemView
                                ?: rv.getChildAt(rv.childCount - 1)
                            if (target != null && target.requestFocus()) {
                                return@setOnKeyListener true
                            }
                            rv.scrollToPosition(lastPos)
                            rv.post {
                                if (!dismissed && dialog.isShowing && rv.isAttachedToWindow) {
                                    rv.findViewHolderForAdapterPosition(lastPos)?.itemView?.requestFocus()
                                }
                            }
                            return@setOnKeyListener true
                        }
                    }
                    false
                }
            }

            contentHost.addView(col)
            val rv = appRecycler
            if (rv != null) {
                if (initialFocusIdx > 0) {
                    (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(initialFocusIdx, dp(48))
                }
                rv.post {
                    if (!dismissed && dialog.isShowing && rv.isAttachedToWindow) {
                        val target = rv.findViewHolderForAdapterPosition(initialFocusIdx)?.itemView
                            ?: rv.findViewHolderForAdapterPosition(0)?.itemView
                        (target ?: backBtn).requestFocus()
                    }
                }
            } else {
                backBtn.requestFocus()
            }
        }

        dialog = object : Dialog(context, R.style.Theme_AuraTV_Dialog), AuraDismissibleDialog {
            override fun dismissImmediately(invokeCallerOnDismiss: Boolean) {
                if (!invokeCallerOnDismiss) suppressCallerOnDismiss = true
                finishExit(invokeCaller = invokeCallerOnDismiss, animate = false)
            }

            private var backPressedDown = false
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) backPressedDown = true
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_UP && backPressedDown) {
                        backPressedDown = false
                        if (activeAppPickSlot != null) {
                            AuraSoundFeedback.playBack(context)
                            renderSlotsMode()
                        } else {
                            finishExit(invokeCaller = true, animate = true, playBackSound = true)
                        }
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        renderSlotsMode()
        dialog.setContentView(card, ViewGroup.LayoutParams(modalW, ViewGroup.LayoutParams.WRAP_CONTENT))
        AuraDesignSystem.configureTvDialogWindow(dialog.window, modalW)
        AuraDesignSystem.prepareModalEntrance(card)
        dialog.setOnCancelListener { finishExit(invokeCaller = !suppressCallerOnDismiss, animate = false) }
        dialog.setOnDismissListener { finishExit(invokeCaller = !suppressCallerOnDismiss, animate = false) }

        if (hostActivity?.let { it.isFinishing || it.isDestroyed } == true) {
            finishExit(invokeCaller = false, animate = false)
            return dialog
        }
        runCatching { dialog.show() }.onFailure {
            finishExit(invokeCaller = false, animate = false)
            return dialog
        }
        AuraDesignSystem.runModalEntrance(card)
        card.post {
            if (!dismissed && dialog.isShowing && card.isAttachedToWindow && dialog.currentFocus == null) {
                (firstSlotFocusable ?: contentHost).requestFocus()
            }
        }
        return dialog
    }

    private class AppPickerAdapter(
        private val context: Context,
        private val apps: List<AppItem>,
        private val currentBoundPkg: String?,
        private val dp: (Int) -> Int,
        private val backBtnId: Int,
        private val onSelect: (AppItem) -> Unit
    ) : RecyclerView.Adapter<AppPickerAdapter.AppRowVH>() {

        class AppRowVH(
            val pill: LiquidGlassView,
            val tv: TextView,
            val checkTv: TextView
        ) : RecyclerView.ViewHolder(pill)

        override fun getItemCount(): Int = apps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppRowVH {
            val pill = LiquidGlassView(context).apply {
                id = View.generateViewId()
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isNestedPill = true
                overrideCornerRadiusDp = 12f
                focusScale = 1.02f
                focusLiftDp = 0f
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")
            val rowInner = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tv = TextView(context).apply {
                setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = AuraDesignSystem.TYPE_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val checkTv = TextView(context).apply {
                setTextColor(AuraDesignSystem.ACCENT_GOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = AuraDesignSystem.TYPE_BOLD
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            rowInner.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            rowInner.addView(checkTv)
            pill.addView(
                rowInner,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            )
            return AppRowVH(pill, tv, checkTv)
        }

        override fun onBindViewHolder(holder: AppRowVH, position: Int) {
            val app = apps[position]
            val isCurrentlyBound = app.packageName == currentBoundPkg
            holder.tv.text = app.label
            holder.checkTv.text = if (isCurrentlyBound) "✓ Assigned" else ""
            holder.checkTv.visibility = if (isCurrentlyBound) View.VISIBLE else View.GONE
            holder.pill.contentDescription = if (isCurrentlyBound) "${app.label}, currently assigned" else app.label

            val focused = holder.pill.isFocused
            holder.pill.isLuminousPill = focused
            holder.tv.setTextColor(if (focused) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
            holder.checkTv.setTextColor(if (focused) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.ACCENT_GOLD)
            holder.pill.invalidate()

            holder.pill.nextFocusLeftId = holder.pill.id
            holder.pill.nextFocusRightId = holder.pill.id
            holder.pill.nextFocusUpId = if (position == 0) holder.pill.id else View.NO_ID
            holder.pill.nextFocusDownId = if (position == apps.lastIndex) backBtnId else View.NO_ID

            holder.pill.setOnFocusChangeListener { _, hasFocus ->
                holder.pill.isLuminousPill = hasFocus
                holder.tv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                holder.checkTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.ACCENT_GOLD)
                holder.pill.invalidate()
            }
            holder.pill.setOnClickListener {
                onSelect(app)
            }
        }
    }
}
