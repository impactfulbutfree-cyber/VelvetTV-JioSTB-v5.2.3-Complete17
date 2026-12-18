package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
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
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.AppItem
import java.util.UUID

/**
 * 10-foot Spatial Cinema App Folder modal (v5.2.3).
 * Shows folder apps respecting Kids-Safe/hidden/locked rules, styled empty-state callout,
 * 2-tap DESTRUCTIVE Delete Folder confirmation, smooth modal exit + sound feedback,
 * and [showAddToFolderPicker] for AppOptionsDialog.
 */
object FolderOverlayDialog {

    private const val DELETE_CONFIRM_TIMEOUT_MS = 4_000L
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun showFolder(
        context: Context,
        store: PrefsStore,
        folder: AppFolder,
        installedApps: List<AppItem>,
        isKidsSafe: Boolean,
        onLaunchApp: (AppItem) -> Unit,
        onFoldersUpdated: () -> Unit,
        onDismiss: () -> Unit
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)
        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 580, widthFraction = 0.86f)
        val modalBudgetH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 560, heightFraction = 0.88f)
        val listMaxH = (modalBudgetH - dp(210)).coerceIn(dp(120), dp(320))

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        var dismissed = false
        var suppressCallerOnDismiss = false
        var currentFolder = folder
        var inRenameMode = false
        var activeInputRef: EditText? = null
        var deleteResetRunnable: Runnable? = null
        lateinit var dialog: Dialog

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 26, padVDp = 22)

        fun hideIme() {
            val target = activeInputRef ?: dialog.currentFocus ?: return
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(target.windowToken, 0)
        }

        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false

        fun finishExit(invokeCaller: Boolean, animate: Boolean = true) {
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
            deleteResetRunnable?.let { mainHandler.removeCallbacks(it) }
            deleteResetRunnable = null
            hideIme()
            val hostFinishing = hostActivity?.let { it.isFinishing || it.isDestroyed } == true
            val completeDismiss = {
                cancelModalExit = null
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                    callerDismissInvoked = true
                    onDismiss()
                }
            }
            if (animate && !hostFinishing && dialog.isShowing) {
                if (invokeCaller) AuraSoundFeedback.playBack(context)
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
        }
        card.addView(
            rootCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val kickerTv = AuraDesignSystem.createSectionKicker(context, "APP FOLDER", topMarginDp = 0, bottomMarginDp = 6)
        val titleTv = AuraDesignSystem.createModalTitle(context, currentFolder.name)
        val subtitleTv = AuraDesignSystem.createModalSubtitle(context, "", topMarginDp = 4, bottomMarginDp = 12)
        rootCol.addView(kickerTv)
        rootCol.addView(titleTv)
        rootCol.addView(subtitleTv)

        val contentHost = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        rootCol.addView(contentHost)

        val appMap = installedApps.associateBy { it.packageName }
        lateinit var renderFolderView: () -> Unit
        lateinit var renderRenameView: () -> Unit

        renderFolderView = {
            inRenameMode = false
            deleteResetRunnable?.let { mainHandler.removeCallbacks(it) }
            deleteResetRunnable = null
            hideIme()
            activeInputRef = null
            titleTv.text = currentFolder.name
            contentHost.removeAllViews()

            val visiblePkgs = currentFolder.visiblePackages(
                hiddenPackages = if (store.isShowHidden() && !isKidsSafe) emptySet() else store.loadHidden(),
                lockedPackages = store.loadLockedPackages(),
                isKidsSafe = isKidsSafe
            )
            val visibleApps = visiblePkgs.mapNotNull { appMap[it] }
            subtitleTv.text = if (visibleApps.isEmpty()) {
                "0 apps in this folder"
            } else {
                "${visibleApps.size} app${if (visibleApps.size == 1) "" else "s"} · Press OK to launch"
            }

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }

            val focusRows = ArrayList<List<View>>()

            if (visibleApps.isEmpty()) {
                val emptyCallout = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(18), dp(22), dp(18), dp(22))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dpf(14f)
                        setColor(AuraDesignSystem.SURFACE_WELL)
                        setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_WELL)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(14) }
                }
                emptyCallout.addView(TextView(context).apply {
                    text = "This folder is empty — long-press any app and choose Add to Folder"
                    setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = AuraDesignSystem.TYPE_MEDIUM
                    gravity = Gravity.CENTER
                    setLineSpacing(dpf(3f), 1f)
                })
                col.addView(emptyCallout)
            } else {
                val scroll = AuraDesignSystem.createMaxHeightScrollView(context, listMaxH).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(12)
                    }
                }
                val listCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                }

                visibleApps.forEach { app ->
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        clipChildren = false
                        clipToPadding = false
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                    }

                    val openPill = LiquidGlassView(context).apply {
                        id = View.generateViewId()
                        overrideCornerRadiusDp = 12f
                        focusScale = 1.02f
                        focusLiftDp = 1.5f
                        isNestedPill = true
                        showTopSpecularGlint = false
                        isFocusable = true
                        isFocusableInTouchMode = true
                        isClickable = true
                        contentDescription = "Open ${app.label}"
                        setPadding(dp(14), dp(10), dp(14), dp(10))
                        layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) }
                    }
                    AuraDesignSystem.applyRoleDelegate(openPill, "android.widget.Button")
                    val labelTv = TextView(context).apply {
                        text = app.label
                        setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        typeface = AuraDesignSystem.TYPE_BOLD
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.CENTER_VERTICAL
                        )
                    }
                    openPill.addView(labelTv)
                    openPill.setOnFocusChangeListener { _, hasFocus ->
                        openPill.isLuminousPill = hasFocus
                        labelTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                        openPill.invalidate()
                    }
                    openPill.setOnClickListener {
                        if (dismissed) return@setOnClickListener
                        AuraSoundFeedback.playConfirm(context)
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        onLaunchApp(app)
                    }

                    val rowViews = ArrayList<View>(2)
                    row.addView(openPill)
                    rowViews.add(openPill)

                    if (!isKidsSafe) {
                        val removeBtn = AuraDesignSystem.createActionButton(
                            context,
                            "Remove",
                            AuraDesignSystem.ButtonVariant.SUBTLE,
                            contentDescriptionOverride = "Remove ${app.label} from ${currentFolder.name}"
                        ) {
                            val updated = currentFolder.copy(packages = currentFolder.packages.filterNot { it == app.packageName })
                            currentFolder = updated
                            val all = store.loadAppFolders().map { if (it.id == updated.id) updated else it }
                            store.saveAppFolders(all)
                            onFoldersUpdated()
                            renderFolderView()
                        }.container.apply {
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46))
                        }
                        row.addView(removeBtn)
                        rowViews.add(removeBtn)
                    }
                    listCol.addView(row)
                    focusRows.add(rowViews)
                }
                scroll.addView(listCol)
                col.addView(scroll)
            }

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
            }
            val footerViews = ArrayList<View>(3)
            if (!isKidsSafe) {
                val renameBtn = AuraDesignSystem.createActionButton(context, "Rename", AuraDesignSystem.ButtonVariant.SECONDARY) {
                    renderRenameView()
                }.container.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) }
                }
                var deleteArmed = false
                lateinit var deleteRefs: AuraDesignSystem.ActionButtonRefs
                deleteRefs = AuraDesignSystem.createActionButton(context, "Delete Folder", AuraDesignSystem.ButtonVariant.DESTRUCTIVE) {
                    if (dismissed) return@createActionButton
                    if (!deleteArmed) {
                        deleteArmed = true
                        deleteRefs.labelView.text = "Confirm Delete?"
                        deleteRefs.container.contentDescription = "Confirm Delete Folder ${currentFolder.name}"
                        deleteResetRunnable?.let { mainHandler.removeCallbacks(it) }
                        val resetTask = Runnable {
                            deleteArmed = false
                            deleteResetRunnable = null
                            if (!dismissed) {
                                deleteRefs.labelView.text = "Delete Folder"
                                deleteRefs.container.contentDescription = "Delete Folder"
                            }
                        }
                        deleteResetRunnable = resetTask
                        mainHandler.postDelayed(resetTask, DELETE_CONFIRM_TIMEOUT_MS)
                    } else {
                        deleteArmed = false
                        deleteResetRunnable?.let { mainHandler.removeCallbacks(it) }
                        deleteResetRunnable = null
                        val remaining = store.loadAppFolders().filterNot { it.id == currentFolder.id }
                        store.saveAppFolders(remaining)
                        onFoldersUpdated()
                        finishExit(invokeCaller = true, animate = true)
                    }
                }
                val deleteBtn = deleteRefs.container.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) }
                }
                footer.addView(renameBtn)
                footer.addView(deleteBtn)
                footerViews.add(renameBtn)
                footerViews.add(deleteBtn)
            }
            val closeBtn = AuraDesignSystem.createActionButton(context, "Close", AuraDesignSystem.ButtonVariant.PRIMARY) {
                finishExit(invokeCaller = true, animate = true)
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            }
            footer.addView(closeBtn)
            footerViews.add(closeBtn)
            col.addView(footer)
            focusRows.add(footerViews)

            for (r in focusRows.indices) {
                val row = focusRows[r]
                val upRow = focusRows.getOrNull(r - 1)
                val downRow = focusRows.getOrNull(r + 1)
                for (c in row.indices) {
                    val v = row[c]
                    v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                    v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                    v.nextFocusUpId = if (upRow != null) upRow[c.coerceAtMost(upRow.lastIndex)].id else v.id
                    v.nextFocusDownId = if (downRow != null) downRow[c.coerceAtMost(downRow.lastIndex)].id else v.id
                }
            }

            contentHost.addView(col)
            val firstTarget = if (visibleApps.isEmpty()) closeBtn else focusRows.firstOrNull()?.firstOrNull()
            firstTarget?.requestFocus()
            firstTarget?.post { if (!dismissed && dialog.isShowing && firstTarget.isAttachedToWindow) firstTarget.requestFocus() }
        }

        renderRenameView = {
            inRenameMode = true
            deleteResetRunnable?.let { mainHandler.removeCallbacks(it) }
            deleteResetRunnable = null
            titleTv.text = "Rename Folder"
            subtitleTv.text = "Enter a new name for this folder."
            contentHost.removeAllViews()

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val statusBanner = AuraDesignSystem.createStatusBanner(context).apply {
                container.visibility = View.GONE
            }
            col.addView(
                statusBanner.container,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            )

            val input = AuraDesignSystem.createTextInput(
                context = context,
                hint = "Folder name…",
                initialText = currentFolder.name,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }
            activeInputRef = input
            col.addView(input)

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
            }
            val cancelBtn = AuraDesignSystem.createActionButton(context, "Cancel", AuraDesignSystem.ButtonVariant.SECONDARY) {
                renderFolderView()
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) }
            }
            val saveBtn = AuraDesignSystem.createActionButton(context, "Save", AuraDesignSystem.ButtonVariant.PRIMARY) {
                val clean = input.text?.toString()?.trim()?.take(24).orEmpty()
                if (clean.isEmpty()) {
                    statusBanner.update("Please enter a folder name.", AuraDesignSystem.StatusTone.ERROR)
                    input.requestFocus()
                    return@createActionButton
                }
                val updated = currentFolder.copy(name = clean)
                currentFolder = updated
                store.saveAppFolders(store.loadAppFolders().map { if (it.id == updated.id) updated else it })
                onFoldersUpdated()
                renderFolderView()
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            }
            footer.addView(cancelBtn)
            footer.addView(saveBtn)
            col.addView(footer)

            input.setOnEditorActionListener { _, actionId, event ->
                val isEnter = actionId == EditorInfo.IME_ACTION_DONE ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isEnter) {
                    hideIme()
                    saveBtn.performClick()
                    true
                } else {
                    false
                }
            }

            input.nextFocusDownId = saveBtn.id
            input.nextFocusUpId = input.id
            input.nextFocusLeftId = input.id
            input.nextFocusRightId = input.id
            cancelBtn.nextFocusUpId = input.id
            cancelBtn.nextFocusDownId = cancelBtn.id
            cancelBtn.nextFocusLeftId = cancelBtn.id
            cancelBtn.nextFocusRightId = saveBtn.id
            saveBtn.nextFocusUpId = input.id
            saveBtn.nextFocusDownId = saveBtn.id
            saveBtn.nextFocusLeftId = cancelBtn.id
            saveBtn.nextFocusRightId = saveBtn.id

            contentHost.addView(col)
            input.requestFocus()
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
                        if (inRenameMode) {
                            AuraSoundFeedback.playBack(context)
                            renderFolderView()
                        } else {
                            finishExit(invokeCaller = true, animate = true)
                        }
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        renderFolderView()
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
        return dialog
    }

    /**
     * Quick picker invoked from AppOptionsDialog -> "Add to Folder…".
     * Allows adding [item] to any existing folder or creating a new folder in one step.
     */
    fun showAddToFolderPicker(
        context: Context,
        store: PrefsStore,
        item: AppItem,
        onFoldersUpdated: () -> Unit,
        onDismiss: () -> Unit
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 520, widthFraction = 0.84f)
        val modalBudgetH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 560, heightFraction = 0.88f)
        val listMaxH = (modalBudgetH - dp(250)).coerceIn(dp(110), dp(260))

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        var dismissed = false
        var suppressCallerOnDismiss = false
        var newNameInputRef: EditText? = null
        lateinit var dialog: Dialog

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 26, padVDp = 22)

        fun hideIme() {
            val target = newNameInputRef ?: dialog.currentFocus ?: return
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(target.windowToken, 0)
        }

        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false

        fun finishExit(invokeCaller: Boolean, animate: Boolean = true) {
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
            hideIme()
            val hostFinishing = hostActivity?.let { it.isFinishing || it.isDestroyed } == true
            val completeDismiss = {
                cancelModalExit = null
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                    callerDismissInvoked = true
                    onDismiss()
                }
            }
            if (animate && !hostFinishing && dialog.isShowing) {
                if (invokeCaller) AuraSoundFeedback.playBack(context)
                cancelModalExit = AuraDesignSystem.runModalExit(card, completeDismiss)
            } else {
                card.animate().cancel()
                completeDismiss()
            }
        }

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        card.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(AuraDesignSystem.createSectionKicker(context, "APP FOLDERS", topMarginDp = 0, bottomMarginDp = 6))
        col.addView(AuraDesignSystem.createModalTitle(context, "Add \"${item.label}\" to Folder"))
        col.addView(
            AuraDesignSystem.createModalSubtitle(
                context,
                "Choose an existing folder below or create a new folder.",
                topMarginDp = 4,
                bottomMarginDp = 12
            )
        )

        val folders = store.loadAppFolders()
        val focusables = ArrayList<View>()

        if (folders.isNotEmpty()) {
            val listScroll = AuraDesignSystem.createMaxHeightScrollView(context, listMaxH).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val listCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            folders.forEach { folder ->
                val alreadyIn = item.packageName in folder.packages
                val pill = LiquidGlassView(context).apply {
                    id = View.generateViewId()
                    overrideCornerRadiusDp = 12f
                    focusScale = 1.02f
                    focusLiftDp = 1.5f
                    isNestedPill = true
                    showTopSpecularGlint = false
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isClickable = true
                    contentDescription = "${folder.name}, ${if (alreadyIn) "already added" else "add app"}"
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                        bottomMargin = dp(8)
                    }
                }
                AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")
                val tv = TextView(context).apply {
                    text = if (alreadyIn) "${folder.name}  ·  ✓ Added" else "${folder.name}  (${folder.packages.size})"
                    setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_VERTICAL
                    )
                }
                pill.addView(tv)
                pill.setOnFocusChangeListener { _, hasFocus ->
                    pill.isLuminousPill = hasFocus
                    tv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                    pill.invalidate()
                }
                pill.setOnClickListener {
                    if (dismissed) return@setOnClickListener
                    AuraSoundFeedback.playConfirm(context)
                    val latestFolders = store.loadAppFolders()
                    val latestTarget = latestFolders.firstOrNull { it.id == folder.id } ?: folder
                    val updated = if (alreadyIn) {
                        latestTarget.copy(packages = latestTarget.packages.filterNot { it == item.packageName })
                    } else {
                        latestTarget.copy(packages = (latestTarget.packages + item.packageName).distinct())
                    }
                    store.saveAppFolders(latestFolders.map { if (it.id == updated.id) updated else it })
                    onFoldersUpdated()
                    finishExit(invokeCaller = true, animate = true)
                }
                listCol.addView(pill)
                focusables.add(pill)
            }
            listScroll.addView(listCol)
            col.addView(listScroll)
        }

        val statusBanner = AuraDesignSystem.createStatusBanner(context).apply {
            container.visibility = View.GONE
        }
        col.addView(
            statusBanner.container,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )

        val newNameInput = AuraDesignSystem.createTextInput(
            context = context,
            hint = "New folder name (e.g. Kids, Sports, Music)…",
            initialText = "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        ).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(14)
            }
        }
        if (folders.size < AppFolder.MAX_FOLDERS) {
            newNameInputRef = newNameInput
            col.addView(newNameInput)
            focusables.add(newNameInput)
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
        }
        val cancelBtn = AuraDesignSystem.createActionButton(context, "Cancel", AuraDesignSystem.ButtonVariant.SECONDARY) {
            finishExit(invokeCaller = true, animate = true)
        }.container.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) }
        }
        val createBtn = AuraDesignSystem.createActionButton(context, "Create Folder", AuraDesignSystem.ButtonVariant.PRIMARY) {
            if (dismissed) return@createActionButton
            val clean = newNameInput.text?.toString()?.trim()?.take(24).orEmpty()
            if (clean.isEmpty()) {
                statusBanner.update("Please enter a folder name.", AuraDesignSystem.StatusTone.ERROR)
                newNameInput.requestFocus()
                return@createActionButton
            }
            val latestFolders = store.loadAppFolders()
            if (latestFolders.size < AppFolder.MAX_FOLDERS) {
                val created = AppFolder(
                    id = "folder_${UUID.randomUUID().toString().take(8)}",
                    name = clean,
                    packages = listOf(item.packageName)
                )
                store.saveAppFolders(latestFolders + created)
                onFoldersUpdated()
                finishExit(invokeCaller = true, animate = true)
            }
        }.container.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        }
        newNameInput.setOnEditorActionListener { _, actionId, event ->
            val isEnter = actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isEnter) {
                hideIme()
                createBtn.performClick()
                true
            } else {
                false
            }
        }

        footer.addView(cancelBtn)
        if (folders.size < AppFolder.MAX_FOLDERS) footer.addView(createBtn)
        col.addView(footer)

        for (i in focusables.indices) {
            val v = focusables[i]
            v.nextFocusLeftId = v.id
            v.nextFocusRightId = v.id
            v.nextFocusUpId = if (i > 0) focusables[i - 1].id else v.id
            v.nextFocusDownId = if (i < focusables.lastIndex) focusables[i + 1].id else (if (folders.size < AppFolder.MAX_FOLDERS) createBtn.id else cancelBtn.id)
        }
        cancelBtn.nextFocusUpId = focusables.lastOrNull()?.id ?: cancelBtn.id
        cancelBtn.nextFocusDownId = cancelBtn.id
        cancelBtn.nextFocusLeftId = cancelBtn.id
        cancelBtn.nextFocusRightId = if (folders.size < AppFolder.MAX_FOLDERS) createBtn.id else cancelBtn.id
        createBtn.nextFocusUpId = focusables.lastOrNull()?.id ?: createBtn.id
        createBtn.nextFocusDownId = createBtn.id
        createBtn.nextFocusLeftId = cancelBtn.id
        createBtn.nextFocusRightId = createBtn.id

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
                        finishExit(invokeCaller = true, animate = true)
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
        (focusables.firstOrNull() ?: cancelBtn).requestFocus()
        return dialog
    }
}
