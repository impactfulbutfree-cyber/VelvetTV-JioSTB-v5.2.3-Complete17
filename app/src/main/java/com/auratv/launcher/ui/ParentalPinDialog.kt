package com.auratv.launcher.ui

import android.animation.ObjectAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.auratv.launcher.R
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 10-foot Spatial Cinema Parental PIN modal (v5.2.0).
 * Supports both VERIFY mode (unlocking settings, locked apps, or exiting Kids-Safe profile)
 * and CONFIGURE mode (setting, changing, or clearing the 4-digit PBKDF2 PIN).
 * Accepts both D-pad keypad navigation and direct remote hardware digit keys (0–9).
 */
object ParentalPinDialog {

    enum class Mode {
        VERIFY,
        CONFIGURE
    }

    fun show(
        context: Context,
        store: PrefsStore,
        mode: Mode,
        reasonSubtitle: String = if (mode == Mode.VERIFY) {
            "Enter your 4-digit Parental PIN to continue."
        } else {
            "Protect Glass Lab, locked apps, and Kids-Safe mode with a 4-digit PIN."
        },
        onVerified: (() -> Unit)? = null,
        onPinChanged: ((enabled: Boolean) -> Unit)? = null,
        onDismiss: () -> Unit
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)
        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 468, widthFraction = 0.84f)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var lockoutTickerJob: Job? = null
        var shakeAnimator: ObjectAnimator? = null
        var dotsRowRef: LinearLayout? = null
        var clearErrorFlashRef: Runnable? = null
        var busy = false
        var dismissed = false
        var suppressCallerOnDismiss = false
        lateinit var dialog: Dialog

        // Configure flow stages: if PIN already exists -> VERIFY_OLD -> ENTER_NEW -> CONFIRM_NEW; else ENTER_NEW -> CONFIRM_NEW
        var stage = when {
            mode == Mode.VERIFY -> 0 // verify
            store.isParentalPinEnabled() -> 1 // verify existing before change/clear
            else -> 2 // enter new
        }
        var pendingNewPin = ""
        val entered = StringBuilder(4)

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 26, padVDp = 22)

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
            entered.clear()
            pendingNewPin = ""
            lockoutTickerJob?.cancel()
            lockoutTickerJob = null
            shakeAnimator?.cancel()
            shakeAnimator = null
            clearErrorFlashRef?.let { r -> dotsRowRef?.removeCallbacks(r) }
            dialogScope.cancel()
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

        val outerCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(6), dp(2), dp(6), dp(4))
        }
        val totalMaxH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 580, heightFraction = 0.88f)
        val modalScroll = AuraDesignSystem.createMaxHeightScrollView(
            context,
            (totalMaxH - dp(185)).coerceAtLeast(dp(180))
        ).apply {
            addView(
                rootCol,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        val kickerTv = AuraDesignSystem.createSectionKicker(context, "PARENTAL CONTROLS", topMarginDp = 0, bottomMarginDp = 6)
        val titleTv = AuraDesignSystem.createModalTitle(
            context,
            if (mode == Mode.VERIFY) "Enter Parental PIN" else "Parental PIN"
        )
        val subtitleTv = AuraDesignSystem.createModalSubtitle(context, reasonSubtitle, topMarginDp = 6, bottomMarginDp = 12)
        outerCol.addView(kickerTv)
        outerCol.addView(titleTv)
        outerCol.addView(subtitleTv)

        val statusBanner = AuraDesignSystem.createStatusBanner(context)
        statusBanner.container.visibility = View.GONE
        outerCol.addView(
            statusBanner.container,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        )

        // 4 Masked PIN Dots (fixed above scrollable keypad so status and dots are never clipped)
        val dotsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16)
            }
        }
        val dotDrawables = ArrayList<GradientDrawable>(4)
        val dotViews = ArrayList<View>(4)
        for (i in 0 until 4) {
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(2).coerceAtLeast(2), AuraDesignSystem.BORDER_WELL)
            }
            dotDrawables.add(bg)
            val dotView = View(context).apply {
                background = bg
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            }
            dotViews.add(dotView)
            dotsRow.addView(dotView)
        }
        outerCol.addView(dotsRow)
        outerCol.addView(
            modalScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        card.addView(
            outerCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        fun refreshDots(popIndex: Int = -1) {
            val len = entered.length
            for (i in 0 until 4) {
                val filled = i < len
                dotDrawables[i].setColor(if (filled) AuraDesignSystem.ACCENT_GOLD else Color.TRANSPARENT)
                dotDrawables[i].setStroke(
                    dp(2).coerceAtLeast(2),
                    if (filled) AuraDesignSystem.ACCENT_GOLD_BRIGHT else AuraDesignSystem.BORDER_WELL
                )
            }
            if (popIndex in 0 until 4 && TvDisplayMotion.areAnimationsEnabled()) {
                val dv = dotViews[popIndex]
                dv.animate().cancel()
                dv.scaleX = 1.38f
                dv.scaleY = 1.38f
                dv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO))
                    .setInterpolator(TvDisplayMotion.SPRING_SETTLE)
                    .start()
            }
            dotsRow.contentDescription = "$len of 4 digits entered"
        }

        dotsRowRef = dotsRow
        val clearErrorFlashRunnable = Runnable {
            if (!dismissed) refreshDots()
        }
        clearErrorFlashRef = clearErrorFlashRunnable

        fun triggerPinErrorFeedback() {
            AuraSoundFeedback.playBoundaryBump(context)
            dotsRow.removeCallbacks(clearErrorFlashRunnable)
            shakeAnimator?.cancel()
            for (i in 0 until 4) {
                dotDrawables[i].setColor(AuraDesignSystem.SEMANTIC_ERROR)
                dotDrawables[i].setStroke(dp(2).coerceAtLeast(2), 0xFFFCA5A5.toInt())
            }
            if (TvDisplayMotion.areAnimationsEnabled()) {
                val dx = dpf(10f)
                shakeAnimator = ObjectAnimator.ofFloat(dotsRow, View.TRANSLATION_X, 0f, -dx, dx, -dx * 0.7f, dx * 0.7f, -dx * 0.35f, 0f).apply {
                    duration = TvDisplayMotion.effectiveDuration(280L)
                    start()
                }
            }
            dotsRow.postDelayed(clearErrorFlashRunnable, 340L)
        }

        fun refreshStagePrompt() {
            when (stage) {
                0 -> {
                    titleTv.text = "Enter Parental PIN"
                    subtitleTv.text = reasonSubtitle
                }
                1 -> {
                    titleTv.text = "Verify Current PIN"
                    subtitleTv.text = "Enter your current 4-digit PIN to change or disable Parental Controls."
                }
                2 -> {
                    titleTv.text = "Set New 4-Digit PIN"
                    subtitleTv.text = "Choose a 4-digit PIN for Glass Lab, locked apps, and Kids-Safe exit."
                }
                3 -> {
                    titleTv.text = "Confirm New PIN"
                    subtitleTv.text = "Re-enter the same 4-digit PIN to save."
                }
            }
        }

        fun startLockoutTickerIfNeeded() {
            lockoutTickerJob?.cancel()
            val rem = store.getParentalPinLockoutRemainingSec()
            if (rem <= 0) return
            lockoutTickerJob = dialogScope.launch {
                while (!dismissed) {
                    val left = store.getParentalPinLockoutRemainingSec()
                    if (left <= 0) {
                        statusBanner.update("Lockout expired · You may enter your PIN now", AuraDesignSystem.StatusTone.INFO)
                        break
                    }
                    statusBanner.update("Too many wrong PIN attempts · Try again in ${left}s", AuraDesignSystem.StatusTone.ERROR)
                    delay(1_000L)
                }
            }
        }

        var removePinBtnRef: View? = null
        var syncFocusGraph: (() -> Unit)? = null

        fun submitPinIfComplete() {
            if (entered.length < 4 || busy || dismissed) return
            val candidate = entered.toString()
            if (stage == 0 || stage == 1) {
                val lockoutSec = store.getParentalPinLockoutRemainingSec()
                if (lockoutSec > 0) {
                    entered.clear()
                    refreshDots()
                    startLockoutTickerIfNeeded()
                    return
                }
                busy = true
                statusBanner.update("Verifying PIN…", AuraDesignSystem.StatusTone.INFO)
                dialogScope.launch {
                    val ok = try {
                        store.verifyParentalPinAsync(candidate)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (!dismissed) {
                            entered.clear()
                            refreshDots()
                            statusBanner.update("Unable to verify PIN · Please try again", AuraDesignSystem.StatusTone.ERROR)
                        }
                        return@launch
                    } finally {
                        busy = false
                    }
                    if (dismissed) return@launch
                    entered.clear()
                    if (ok) {
                        refreshDots()
                        if (stage == 0) {
                            suppressCallerOnDismiss = true
                            finishExit(invokeCaller = false, animate = false)
                            onDismiss()
                            onVerified?.invoke()
                        } else {
                            stage = 2
                            removePinBtnRef?.visibility = View.VISIBLE
                            syncFocusGraph?.invoke()
                            statusBanner.update("PIN verified · Enter a new PIN or select Disable PIN", AuraDesignSystem.StatusTone.SUCCESS)
                            refreshStagePrompt()
                        }
                    } else {
                        triggerPinErrorFeedback()
                        val rem = store.getParentalPinLockoutRemainingSec()
                        if (rem > 0) {
                            startLockoutTickerIfNeeded()
                        } else {
                            statusBanner.update("Incorrect PIN · Please try again", AuraDesignSystem.StatusTone.ERROR)
                        }
                    }
                }
            } else if (stage == 2) {
                pendingNewPin = candidate
                entered.clear()
                refreshDots()
                stage = 3
                statusBanner.update("Confirm your new 4-digit PIN", AuraDesignSystem.StatusTone.INFO)
                refreshStagePrompt()
            } else if (stage == 3) {
                if (candidate != pendingNewPin) {
                    pendingNewPin = ""
                    entered.clear()
                    stage = 2
                    triggerPinErrorFeedback()
                    statusBanner.update("PINs did not match · Enter a new 4-digit PIN", AuraDesignSystem.StatusTone.ERROR)
                    refreshStagePrompt()
                    return
                }
                busy = true
                statusBanner.update("Saving PIN securely…", AuraDesignSystem.StatusTone.INFO)
                dialogScope.launch {
                    try {
                        store.setParentalPinAsync(candidate)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (!dismissed) {
                            entered.clear()
                            refreshDots()
                            statusBanner.update("Unable to save PIN · Please try again", AuraDesignSystem.StatusTone.ERROR)
                        }
                        return@launch
                    } finally {
                        busy = false
                    }
                    if (dismissed) return@launch
                    suppressCallerOnDismiss = true
                    finishExit(invokeCaller = false, animate = false)
                    onDismiss()
                    onPinChanged?.invoke(true)
                }
            }
        }

        fun appendDigit(d: Char) {
            if (busy || dismissed) return
            if (entered.length >= 4) return
            if ((stage == 0 || stage == 1) && store.getParentalPinLockoutRemainingSec() > 0) {
                startLockoutTickerIfNeeded()
                return
            }
            dotsRow.removeCallbacks(clearErrorFlashRunnable)
            val newIdx = entered.length
            entered.append(d)
            refreshDots(popIndex = newIdx)
            if (entered.length == 4) submitPinIfComplete()
        }

        fun backspaceDigit() {
            if (busy || dismissed || entered.isEmpty()) return
            dotsRow.removeCallbacks(clearErrorFlashRunnable)
            entered.deleteCharAt(entered.length - 1)
            refreshDots()
        }

        // 4x3 D-pad Keypad Grid: [1,2,3], [4,5,6], [7,8,9], [Clear,0,⌫]
        val keypadRows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("Clear", "0", "⌫")
        )
        val gridViews = ArrayList<List<View>>(5)

        keypadRows.forEach { labels ->
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(48)
                ).apply { bottomMargin = dp(8) }
            }
            val rowViews = ArrayList<View>(3)
            labels.forEachIndexed { idx, label ->
                val keyPill = LiquidGlassView(context).apply {
                    id = View.generateViewId()
                    overrideCornerRadiusDp = 14f
                    focusScale = 1.04f
                    focusLiftDp = 1.5f
                    isNestedPill = true
                    showTopSpecularGlint = false
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isClickable = true
                    contentDescription = when (label) {
                        "⌫" -> "Delete last digit"
                        "Clear" -> "Clear entered digits"
                        else -> "Digit $label"
                    }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx < labels.lastIndex) marginEnd = dp(8)
                    }
                }
                AuraDesignSystem.applyRoleDelegate(keyPill, "android.widget.Button")
                val keyTv = TextView(context).apply {
                    text = label
                    setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length == 1) 18f else 13.5f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                keyPill.addView(keyTv)
                keyPill.setOnFocusChangeListener { _, hasFocus ->
                    keyPill.isLuminousPill = hasFocus
                    keyTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                    keyPill.invalidate()
                }
                keyPill.setOnClickListener {
                    if (busy || dismissed) return@setOnClickListener
                    AuraSoundFeedback.playConfirm(context)
                    when (label) {
                        "Clear" -> {
                            dotsRow.removeCallbacks(clearErrorFlashRunnable)
                            entered.clear()
                            refreshDots()
                        }
                        "⌫" -> backspaceDigit()
                        else -> appendDigit(label[0])
                    }
                }
                rowLayout.addView(keyPill)
                rowViews.add(keyPill)
            }
            rootCol.addView(rowLayout)
            gridViews.add(rowViews)
        }

        // Footer actions (Disable PIN when configuring existing PIN + Cancel)
        val footerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val footerViews = ArrayList<View>(2)
        if (mode == Mode.CONFIGURE && store.isParentalPinEnabled()) {
            val disableBtn = AuraDesignSystem.createActionButton(
                context,
                "Disable PIN",
                AuraDesignSystem.ButtonVariant.DESTRUCTIVE
            ) {
                if (busy || dismissed) return@createActionButton
                busy = true
                dialogScope.launch {
                    try {
                        store.setParentalPinAsync(null)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (!dismissed) {
                            statusBanner.update("Unable to disable PIN · Please try again", AuraDesignSystem.StatusTone.ERROR)
                        }
                        return@launch
                    } finally {
                        busy = false
                    }
                    if (dismissed) return@launch
                    suppressCallerOnDismiss = true
                    finishExit(invokeCaller = false, animate = false)
                    onDismiss()
                    onPinChanged?.invoke(false)
                }
            }.container.apply {
                visibility = View.GONE // Revealed only after verifying current PIN
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                    marginEnd = dp(8)
                }
            }
            removePinBtnRef = disableBtn
            footerRow.addView(disableBtn)
            footerViews.add(disableBtn)
        }
        val cancelBtn = AuraDesignSystem.createActionButton(
            context,
            "Cancel",
            AuraDesignSystem.ButtonVariant.SECONDARY
        ) {
            finishExit(invokeCaller = true, animate = true, playBackSound = true)
        }.container.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        }
        footerRow.addView(cancelBtn)
        footerViews.add(cancelBtn)
        rootCol.addView(footerRow)

        val tipCaption = TextView(context).apply {
            text = "Tip: Use remote 0–9 number keys or D-pad"
            setTextColor(AuraDesignSystem.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = AuraDesignSystem.TYPE_REGULAR
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        rootCol.addView(tipCaption)

        val wireFocusGraph: () -> Unit = {
            val effectiveRows = ArrayList<List<View>>(gridViews.size + 1)
            effectiveRows.addAll(gridViews)
            val visibleFooter = footerViews.filter { it.visibility == View.VISIBLE }
            if (visibleFooter.isNotEmpty()) effectiveRows.add(visibleFooter)
            for (r in effectiveRows.indices) {
                val row = effectiveRows[r]
                val upRow = effectiveRows.getOrNull(r - 1)
                val downRow = effectiveRows.getOrNull(r + 1)
                for (c in row.indices) {
                    val v = row[c]
                    v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                    v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                    v.nextFocusUpId = if (upRow != null) upRow[c.coerceAtMost(upRow.lastIndex)].id else v.id
                    v.nextFocusDownId = if (downRow != null) downRow[c.coerceAtMost(downRow.lastIndex)].id else v.id
                }
            }
        }
        syncFocusGraph = wireFocusGraph
        wireFocusGraph()

        refreshStagePrompt()
        refreshDots()

        dialog = object : Dialog(context, R.style.Theme_AuraTV_Dialog), AuraDismissibleDialog {
            override fun dismissImmediately(invokeCallerOnDismiss: Boolean) {
                if (!invokeCallerOnDismiss) suppressCallerOnDismiss = true
                finishExit(invokeCaller = invokeCallerOnDismiss, animate = false)
            }

            private var backPressedDown = false
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val digitChar = when (event.keyCode) {
                        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> '0'
                        KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> '1'
                        KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> '2'
                        KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> '3'
                        KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> '4'
                        KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> '5'
                        KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> '6'
                        KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> '7'
                        KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> '8'
                        KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> '9'
                        else -> null
                    }
                    if (digitChar != null) {
                        appendDigit(digitChar)
                        return true
                    }
                    if (event.keyCode == KeyEvent.KEYCODE_DEL) {
                        backspaceDigit()
                        return true
                    }
                }
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (event.repeatCount == 0) backPressedDown = true
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_UP && backPressedDown) {
                        backPressedDown = false
                        finishExit(invokeCaller = true, animate = true, playBackSound = true)
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        dialog.setContentView(card, ViewGroup.LayoutParams(modalW, ViewGroup.LayoutParams.WRAP_CONTENT))
        AuraDesignSystem.configureTvDialogWindow(dialog.window, modalW)
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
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
        startLockoutTickerIfNeeded()
        gridViews.firstOrNull()?.firstOrNull()?.requestFocus()
        return dialog
    }
}
