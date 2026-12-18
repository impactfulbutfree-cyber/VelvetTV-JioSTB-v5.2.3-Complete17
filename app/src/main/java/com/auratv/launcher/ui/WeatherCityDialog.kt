package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.auratv.launcher.R
import com.auratv.launcher.glass.LiquidGlassView

/**
 * Spatial Cinema modal for setting a manual city override for Open-Meteo weather or resetting to Auto (IP).
 * Includes 1-click quick-pick chips for major Indian cities above the custom city input.
 */
object WeatherCityDialog {

    private val QUICK_PICK_CITIES = listOf(
        listOf("Mumbai", "Delhi", "Bengaluru"),
        listOf("Hyderabad", "Chennai", "Kolkata")
    )

    fun show(
        context: Context,
        currentManualCity: String?,
        savedIpCity: String?,
        onSaveCity: (String?) -> Unit,
        onDismiss: () -> Unit
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)

        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 540, widthFraction = 0.86f)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        lateinit var dialog: Dialog
        var inputRef: EditText? = null
        var suppressCallerOnDismiss = false
        var dismissed = false

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 28, padVDp = 24)
        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false

        fun finishExit(
            invokeCaller: Boolean,
            animate: Boolean = false,
            playBackSound: Boolean = false,
            afterDismiss: (() -> Unit)? = null
        ) {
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
            inputRef?.let { edit ->
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(edit.windowToken, 0)
            }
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
                if (!suppressCallerOnDismiss) {
                    afterDismiss?.invoke()
                }
            }
            if (animate && !AuraDesignSystem.isHostActivityFinishing(context) && dialog.isShowing) {
                cancelModalExit = AuraDesignSystem.runModalExit(card, completeDismiss)
            } else {
                card.animate().cancel()
                completeDismiss()
            }
        }

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        val modalScroll = AuraDesignSystem.createMaxHeightScrollView(
            context,
            AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 580, heightFraction = 0.88f)
        ).apply {
            addView(
                rootCol,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        card.addView(
            modalScroll,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        rootCol.addView(AuraDesignSystem.createSectionKicker(context, "AMBIENT WEATHER", topMarginDp = 0, bottomMarginDp = 6))
        rootCol.addView(AuraDesignSystem.createModalTitle(context, "Weather Location"))

        val currentLabel = currentManualCity ?: savedIpCity?.let { "$it (Auto IP)" } ?: "Auto (IP)"
        rootCol.addView(
            AuraDesignSystem.createModalSubtitle(
                context,
                "Active location: $currentLabel. Pick a city below for 1-click setup, enter any custom city, or switch back to Auto (IP).",
                topMarginDp = 6,
                bottomMarginDp = 12
            )
        )

        val statusBanner = AuraDesignSystem.createStatusBanner(context).apply {
            container.visibility = View.GONE
        }
        rootCol.addView(
            statusBanner.container,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )

        // 1-click quick-pick city chips (2 rows of 3)
        val chipRows = ArrayList<List<View>>(QUICK_PICK_CITIES.size)
        var matchingCityChip: View? = null
        QUICK_PICK_CITIES.forEachIndexed { rowIdx, cityRowList ->
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(42)
                ).apply {
                    bottomMargin = if (rowIdx == 0) dp(8) else dp(12)
                }
            }
            val rowViews = ArrayList<View>(cityRowList.size)
            cityRowList.forEachIndexed { colIdx, cityName ->
                val isCurrentCity = currentManualCity?.equals(cityName, ignoreCase = true) == true
                val chip = LiquidGlassView(context).apply {
                    id = View.generateViewId()
                    overrideCornerRadiusDp = 12f
                    focusScale = 1.04f
                    focusLiftDp = 1.5f
                    isNestedPill = true
                    showTopSpecularGlint = false
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isClickable = true
                    contentDescription = if (isCurrentCity) "$cityName, active weather city" else "Select $cityName"
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIdx < cityRowList.lastIndex) marginEnd = dp(8)
                    }
                }
                AuraDesignSystem.applyRoleDelegate(chip, "android.widget.Button")
                val chipTv = TextView(context).apply {
                    text = if (isCurrentCity) "✓ $cityName" else cityName
                    setTextColor(if (isCurrentCity) AuraDesignSystem.ACCENT_GOLD_BRIGHT else AuraDesignSystem.TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                chip.addView(chipTv)
                chip.setOnFocusChangeListener { _, hasFocus ->
                    chip.isLuminousPill = hasFocus
                    chipTv.setTextColor(
                        when {
                            hasFocus -> AuraDesignSystem.TEXT_ON_LIGHT
                            isCurrentCity -> AuraDesignSystem.ACCENT_GOLD_BRIGHT
                            else -> AuraDesignSystem.TEXT_PRIMARY
                        }
                    )
                    chip.invalidate()
                }
                chip.setOnClickListener {
                    if (dismissed) return@setOnClickListener
                    AuraSoundFeedback.playConfirm(context)
                    finishExit(invokeCaller = true, animate = true) { onSaveCity(cityName) }
                }
                if (isCurrentCity) matchingCityChip = chip
                rowLayout.addView(chip)
                rowViews.add(chip)
            }
            rootCol.addView(rowLayout)
            chipRows.add(rowViews)
        }

        val input = AuraDesignSystem.createTextInput(
            context = context,
            hint = "Or type any city (e.g. Pune, Jaipur, London)…",
            initialText = currentManualCity.orEmpty(),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        )
        inputRef = input
        rootCol.addView(
            input,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(18)
            }
        )

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
        }

        val autoRefs = AuraDesignSystem.createActionButton(
            context,
            "Auto (IP)",
            AuraDesignSystem.ButtonVariant.SUBTLE
        ) {
            if (dismissed) return@createActionButton
            finishExit(invokeCaller = true, animate = true) { onSaveCity(null) }
        }
        val cancelRefs = AuraDesignSystem.createActionButton(
            context,
            "Cancel",
            AuraDesignSystem.ButtonVariant.SECONDARY,
            playConfirmSound = false
        ) {
            if (dismissed) return@createActionButton
            finishExit(invokeCaller = true, animate = true, playBackSound = true)
        }
        val saveRefs = AuraDesignSystem.createActionButton(
            context,
            "Save & Refresh",
            AuraDesignSystem.ButtonVariant.PRIMARY
        ) {
            if (dismissed) return@createActionButton
            val city = input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (city == null) {
                statusBanner.update(
                    "Enter a city name, pick a quick city above, or choose Auto (IP).",
                    AuraDesignSystem.StatusTone.ERROR
                )
                input.requestFocus()
                return@createActionButton
            }
            finishExit(invokeCaller = true, animate = true) { onSaveCity(city) }
        }

        val autoBtn = autoRefs.container
        val cancelBtn = cancelRefs.container
        val saveBtn = saveRefs.container

        btnRow.addView(autoBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) })
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) })
        btnRow.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        rootCol.addView(btnRow)

        // Deterministic 2D focus graph: chipRows -> input -> footer buttons
        for (r in chipRows.indices) {
            val row = chipRows[r]
            val upRow = chipRows.getOrNull(r - 1)
            val downRow = chipRows.getOrNull(r + 1)
            for (c in row.indices) {
                val v = row[c]
                v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                v.nextFocusUpId = if (upRow != null) upRow[c.coerceAtMost(upRow.lastIndex)].id else v.id
                v.nextFocusDownId = if (downRow != null) downRow[c.coerceAtMost(downRow.lastIndex)].id else input.id
            }
        }

        val bottomChipRow = chipRows.lastOrNull()
        input.nextFocusUpId = bottomChipRow?.firstOrNull()?.id ?: input.id
        input.nextFocusDownId = saveBtn.id
        input.nextFocusLeftId = input.id
        input.nextFocusRightId = input.id

        autoBtn.nextFocusUpId = input.id
        autoBtn.nextFocusDownId = autoBtn.id
        autoBtn.nextFocusRightId = cancelBtn.id
        autoBtn.nextFocusLeftId = autoBtn.id
        cancelBtn.nextFocusUpId = input.id
        cancelBtn.nextFocusDownId = cancelBtn.id
        cancelBtn.nextFocusLeftId = autoBtn.id
        cancelBtn.nextFocusRightId = saveBtn.id
        saveBtn.nextFocusUpId = input.id
        saveBtn.nextFocusDownId = saveBtn.id
        saveBtn.nextFocusLeftId = cancelBtn.id
        saveBtn.nextFocusRightId = saveBtn.id

        input.setOnEditorActionListener { v, actionId, event ->
            val isEnter = actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isEnter) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                saveBtn.requestFocus()
                true
            } else {
                false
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
                        finishExit(invokeCaller = true, animate = true, playBackSound = true)
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        dialog.setContentView(card, ViewGroup.LayoutParams(modalW, ViewGroup.LayoutParams.WRAP_CONTENT))
        AuraDesignSystem.configureTvDialogWindow(
            dialog.window,
            modalW,
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        )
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
        val initialFocus = matchingCityChip ?: chipRows.firstOrNull()?.firstOrNull() ?: input
        initialFocus.requestFocus()
        return dialog
    }
}
