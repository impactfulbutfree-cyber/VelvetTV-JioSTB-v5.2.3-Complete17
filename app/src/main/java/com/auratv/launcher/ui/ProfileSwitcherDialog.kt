package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import com.auratv.launcher.model.LauncherProfile
import java.util.Locale

/**
 * 10-foot Spatial Cinema Multi-Profile Switcher modal (v5.2.0).
 * Supports up to 3 household profiles with tvOS-style frosted monogram avatar cards,
 * Kids-Safe filtering badges, Create, Rename, Kids-Safe toggle, and 2-tap confirmed Delete,
 * enforcing Parental PIN gating before exiting Kids-Safe mode.
 */
object ProfileSwitcherDialog {

    private const val DELETE_CONFIRM_TIMEOUT_MS = 4000L

    fun show(
        context: Context,
        store: PrefsStore,
        onProfileChanged: (LauncherProfile) -> Unit,
        onRequirePin: (reason: String, onVerified: () -> Unit) -> Unit,
        onDismiss: () -> Unit,
        pinVerifiedForSession: Boolean = false,
        initialEditProfileId: String? = null,
        initialCreateNew: Boolean = false,
        onRequirePinForAction: ((reason: String, editProfileId: String?, createNew: Boolean) -> Unit)? = null,
        onDialogCreated: ((Dialog) -> Unit)? = null
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)
        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 640, widthFraction = 0.88f)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        var dismissed = false
        var suppressCallerOnDismiss = false
        var activeInputRef: EditText? = null
        lateinit var dialog: Dialog

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 26, padVDp = 22)

        fun hideIme() {
            val target = activeInputRef ?: dialog.currentFocus ?: return
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(target.windowToken, 0)
        }

        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false
        var activeDeleteReset: Pair<View, Runnable>? = null

        fun cancelPendingDeleteReset() {
            activeDeleteReset?.let { (v, r) -> v.removeCallbacks(r) }
            activeDeleteReset = null
        }

        fun finishExit(invokeCaller: Boolean, animate: Boolean = false, playBackSound: Boolean = false) {
            if (dismissed) {
                if (!animate) {
                    cancelModalExit?.invoke()
                    cancelModalExit = null
                    cancelPendingDeleteReset()
                    if (dialog.isShowing) runCatching { dialog.dismiss() }
                    if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                        callerDismissInvoked = true
                        onDismiss()
                    }
                }
                return
            }
            dismissed = true
            cancelPendingDeleteReset()
            hideIme()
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

        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val modalScroll = AuraDesignSystem.createMaxHeightScrollView(
            context,
            AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 560, heightFraction = 0.88f)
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

        val kickerTv = AuraDesignSystem.createSectionKicker(context, "HOUSEHOLD PROFILES", topMarginDp = 0, bottomMarginDp = 6)
        val titleTv = AuraDesignSystem.createModalTitle(context, "Who's Watching?")
        val subtitleTv = AuraDesignSystem.createModalSubtitle(
            context,
            "Each profile keeps its own glass look, dock pins, hidden apps, and optional Kids-Safe protection (up to ${LauncherProfile.MAX_PROFILES} profiles).",
            topMarginDp = 6,
            bottomMarginDp = 16
        )
        rootCol.addView(kickerTv)
        rootCol.addView(titleTv)
        rootCol.addView(subtitleTv)

        val contentHost = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        rootCol.addView(contentHost)

        var inFormMode = false
        lateinit var renderListMode: () -> Unit
        lateinit var renderEditForm: (existing: LauncherProfile?) -> Unit

        renderListMode = {
            inFormMode = false
            hideIme()
            activeInputRef = null
            titleTv.text = "Who's Watching?"
            subtitleTv.text = "Select a profile to switch immediately, or manage Kids-Safe protection and names."
            contentHost.removeAllViews()

            val profiles = store.loadProfiles()
            val active = store.getActiveProfile()
            val pinEnabled = store.isParentalPinEnabled()

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                setPadding(dp(4), dp(4), dp(4), dp(2))
            }

            // Horizontal tvOS-style frosted avatar cards row
            val cardsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val editRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }

            val cardViews = ArrayList<View>(profiles.size)
            val editViews = ArrayList<View>(profiles.size)
            var activeCardView: View? = null

            profiles.forEachIndexed { idx, profile ->
                val isActive = profile.id == active.id
                val isGuest = !profile.isKidsSafe && profile.name.contains("guest", ignoreCase = true)
                val accentColor = when {
                    profile.isKidsSafe -> AuraDesignSystem.SEMANTIC_SUCCESS
                    isGuest -> AuraDesignSystem.SEMANTIC_INFO
                    else -> AuraDesignSystem.ACCENT_GOLD
                }
                val monogramBgColor = when {
                    profile.isKidsSafe -> 0x4034D399
                    isGuest -> 0x4060A5FA
                    else -> 0x40EFC978
                }
                val monogramLetter = profile.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"

                val selectCard = LiquidGlassView(context).apply {
                    id = View.generateViewId()
                    overrideCornerRadiusDp = 18f
                    focusScale = 1.045f
                    focusLiftDp = 3f
                    isNestedPill = true
                    showTopSpecularGlint = false
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isClickable = true
                    setPadding(dp(12), dp(16), dp(12), dp(14))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = dp(12)
                    }
                }
                AuraDesignSystem.applyRoleDelegate(selectCard, "android.widget.Button")

                val cardInner = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                }

                // Circular monogram avatar with active checkmark ring
                val avatarWrap = FrameLayout(context).apply {
                    clipChildren = false
                    clipToPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                        bottomMargin = dp(10)
                    }
                }
                val avatarCircle = TextView(context).apply {
                    text = monogramLetter
                    setTextColor(accentColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    gravity = Gravity.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(monogramBgColor)
                        setStroke(
                            if (isActive) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1),
                            if (isActive) accentColor else 0x55FFFFFF
                        )
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(58), dp(58), Gravity.CENTER)
                }
                avatarWrap.addView(avatarCircle)

                if (isActive) {
                    val checkBadge = TextView(context).apply {
                        text = "✓"
                        setTextColor(AuraDesignSystem.TEXT_ON_LIGHT)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = AuraDesignSystem.TYPE_BOLD
                        gravity = Gravity.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(accentColor)
                            setStroke(dp(2).coerceAtLeast(2), 0xFF14110D.toInt())
                        }
                        layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.BOTTOM or Gravity.END)
                    }
                    avatarWrap.addView(checkBadge)
                }

                val nameTv = TextView(context).apply {
                    text = profile.name
                    setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = AuraDesignSystem.TYPE_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val roleLabel = when {
                    profile.isKidsSafe -> "Kids-Safe"
                    isGuest -> "Guest"
                    else -> "Adult"
                }
                val metaText = if (isActive) "Active · $roleLabel" else roleLabel
                val metaTv = TextView(context).apply {
                    text = metaText
                    setTextColor(accentColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = AuraDesignSystem.TYPE_MEDIUM
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(3) }
                }

                cardInner.addView(avatarWrap)
                cardInner.addView(nameTv)
                cardInner.addView(metaTv)
                selectCard.addView(
                    cardInner,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
                selectCard.contentDescription = "${profile.name}, $metaText. Press OK to switch."

                selectCard.setOnFocusChangeListener { _, hasFocus ->
                    selectCard.isLuminousPill = hasFocus
                    nameTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                    metaTv.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT_SECONDARY else accentColor)
                    (avatarCircle.background as? GradientDrawable)?.let { gd ->
                        gd.setColor(if (hasFocus) accentColor else monogramBgColor)
                        gd.setStroke(
                            if (isActive || hasFocus) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1),
                            if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else if (isActive) accentColor else 0x55FFFFFF
                        )
                    }
                    avatarCircle.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else accentColor)
                    selectCard.invalidate()
                }

                selectCard.setOnClickListener {
                    if (dismissed) return@setOnClickListener
                    AuraSoundFeedback.playConfirm(context)
                    if (isActive) {
                        finishExit(invokeCaller = true, animate = true)
                        return@setOnClickListener
                    }
                    val needsPin = !pinVerifiedForSession && LauncherProfile.requiresPinToSwitchAway(active, profile.id, pinEnabled)
                    val doSwitch = {
                        val switched = store.switchToProfile(profile.id)
                        if (switched != null) {
                            onProfileChanged(switched)
                        }
                    }
                    if (needsPin) {
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        onRequirePin("Enter Parental PIN to switch out of Kids-Safe profile.", doSwitch)
                    } else {
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        doSwitch()
                    }
                }

                val editBtn = AuraDesignSystem.createActionButton(
                    context,
                    "Edit",
                    AuraDesignSystem.ButtonVariant.SUBTLE,
                    contentDescriptionOverride = "Edit ${profile.name}"
                ) {
                    if (dismissed) return@createActionButton
                    if (active.isKidsSafe && pinEnabled && !pinVerifiedForSession) {
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        if (onRequirePinForAction != null) {
                            onRequirePinForAction("Enter Parental PIN to edit household profiles.", profile.id, false)
                        } else {
                            onRequirePin("Enter Parental PIN to edit household profiles.") {
                                val reopened = show(
                                    context = context,
                                    store = store,
                                    onProfileChanged = onProfileChanged,
                                    onRequirePin = onRequirePin,
                                    onDismiss = onDismiss,
                                    pinVerifiedForSession = true,
                                    initialEditProfileId = profile.id,
                                    onDialogCreated = onDialogCreated
                                )
                                onDialogCreated?.invoke(reopened)
                            }
                        }
                    } else {
                        renderEditForm(profile)
                    }
                }.container.apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                        if (idx > 0) marginStart = dp(12)
                    }
                }

                cardsRow.addView(selectCard)
                editRow.addView(editBtn)
                cardViews.add(selectCard)
                editViews.add(editBtn)
                if (isActive) activeCardView = selectCard
            }

            col.addView(cardsRow)
            col.addView(editRow)

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            }
            val footerViews = ArrayList<View>(2)
            if (profiles.size < LauncherProfile.MAX_PROFILES) {
                val addBtn = AuraDesignSystem.createActionButton(
                    context,
                    "+ New Profile",
                    AuraDesignSystem.ButtonVariant.SECONDARY
                ) {
                    if (dismissed) return@createActionButton
                    if (active.isKidsSafe && pinEnabled && !pinVerifiedForSession) {
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        if (onRequirePinForAction != null) {
                            onRequirePinForAction("Enter Parental PIN to create a profile.", null, true)
                        } else {
                            onRequirePin("Enter Parental PIN to create a profile.") {
                                val reopened = show(
                                    context = context,
                                    store = store,
                                    onProfileChanged = onProfileChanged,
                                    onRequirePin = onRequirePin,
                                    onDismiss = onDismiss,
                                    pinVerifiedForSession = true,
                                    initialCreateNew = true,
                                    onDialogCreated = onDialogCreated
                                )
                                onDialogCreated?.invoke(reopened)
                            }
                        }
                    } else {
                        renderEditForm(null)
                    }
                }.container.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                        marginEnd = dp(8)
                    }
                }
                footer.addView(addBtn)
                footerViews.add(addBtn)
            }
            val doneBtn = AuraDesignSystem.createActionButton(
                context,
                "Done",
                AuraDesignSystem.ButtonVariant.PRIMARY,
                playConfirmSound = false
            ) {
                finishExit(invokeCaller = true, animate = true, playBackSound = true)
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            }
            footer.addView(doneBtn)
            footerViews.add(doneBtn)
            col.addView(footer)

            val rows = listOf(cardViews, editViews, footerViews).filter { it.isNotEmpty() }
            for (r in rows.indices) {
                val row = rows[r]
                val upRow = rows.getOrNull(r - 1)
                val downRow = rows.getOrNull(r + 1)
                for (c in row.indices) {
                    val v = row[c]
                    v.nextFocusLeftId = if (c > 0) row[c - 1].id else v.id
                    v.nextFocusRightId = if (c < row.lastIndex) row[c + 1].id else v.id
                    v.nextFocusUpId = if (upRow != null) upRow[c.coerceAtMost(upRow.lastIndex)].id else v.id
                    v.nextFocusDownId = if (downRow != null) downRow[c.coerceAtMost(downRow.lastIndex)].id else v.id
                }
            }

            contentHost.addView(col)
            val initialFocus = activeCardView ?: cardViews.firstOrNull() ?: doneBtn
            initialFocus.requestFocus()
            initialFocus.post {
                if (!dismissed && dialog.isShowing && initialFocus.isAttachedToWindow) {
                    initialFocus.requestFocus()
                }
            }
        }

        renderEditForm = { existing ->
            inFormMode = true
            titleTv.text = if (existing == null) "New Profile" else "Edit ${existing.name}"
            subtitleTv.text = "Kids-Safe hides locked apps and filters Cinema picks to family-friendly titles."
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

            val nameInput = AuraDesignSystem.createTextInput(
                context = context,
                hint = "Profile name (e.g. Kids, Cinema, Guest)…",
                initialText = existing?.name.orEmpty(),
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS,
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }
            activeInputRef = nameInput
            col.addView(nameInput)

            var kidsSafeChecked = existing?.isKidsSafe ?: false
            val formRefresh = mutableListOf<() -> Unit>()
            val kidsRow = GlassLabControls.createSwitchRow(
                context = context,
                label = "Kids-Safe Mode",
                subtitle = "Hides PIN-locked apps & restricts mature cinema picks",
                isChecked = { kidsSafeChecked },
                topMarginDp = 0,
                isDismissing = { dismissed },
                refreshCallbacks = formRefresh
            ) {
                kidsSafeChecked = !kidsSafeChecked
            }
            col.addView(kidsRow)

            val footer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
            }
            val footerViews = ArrayList<View>(3)
            val canDelete = existing != null && store.loadProfiles().size > 1
            if (canDelete && existing != null) {
                var awaitingDeleteConfirm = false
                lateinit var deleteRefs: AuraDesignSystem.ActionButtonRefs
                val resetDeleteConfirm = Runnable {
                    if (!dismissed && awaitingDeleteConfirm) {
                        awaitingDeleteConfirm = false
                        deleteRefs.labelView.text = "Delete"
                        deleteRefs.container.contentDescription = "Delete ${existing.name}"
                    }
                }
                deleteRefs = AuraDesignSystem.createActionButton(
                    context,
                    "Delete",
                    AuraDesignSystem.ButtonVariant.DESTRUCTIVE,
                    contentDescriptionOverride = "Delete ${existing.name}"
                ) {
                    if (dismissed) return@createActionButton
                    if (!awaitingDeleteConfirm) {
                        awaitingDeleteConfirm = true
                        deleteRefs.labelView.text = "Confirm Delete?"
                        deleteRefs.container.contentDescription = "Confirm delete ${existing.name}. Press OK again to delete."
                        cancelPendingDeleteReset()
                        activeDeleteReset = deleteRefs.container to resetDeleteConfirm
                        deleteRefs.container.postDelayed(resetDeleteConfirm, DELETE_CONFIRM_TIMEOUT_MS)
                        return@createActionButton
                    }
                    cancelPendingDeleteReset()
                    awaitingDeleteConfirm = false
                    val wasActive = store.getActiveProfileId() == existing.id
                    if (store.deleteProfile(existing.id) && wasActive) {
                        onProfileChanged(store.getActiveProfile())
                    }
                    renderListMode()
                }
                val deleteBtn = deleteRefs.container.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                        marginEnd = dp(8)
                    }
                }
                val baseDeleteFocus = deleteBtn.onFocusChangeListener
                deleteBtn.setOnFocusChangeListener { v, hasFocus ->
                    baseDeleteFocus?.onFocusChange(v, hasFocus)
                    if (!hasFocus && awaitingDeleteConfirm) {
                        v.removeCallbacks(resetDeleteConfirm)
                        resetDeleteConfirm.run()
                    }
                }
                footer.addView(deleteBtn)
                footerViews.add(deleteBtn)
            }
            val backBtn = AuraDesignSystem.createActionButton(
                context,
                "Back",
                AuraDesignSystem.ButtonVariant.SECONDARY,
                playConfirmSound = false
            ) {
                AuraSoundFeedback.playBack(context)
                renderListMode()
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                    marginEnd = dp(8)
                }
            }
            val saveBtn = AuraDesignSystem.createActionButton(
                context,
                if (existing == null) "Create & Switch" else "Save",
                AuraDesignSystem.ButtonVariant.PRIMARY
            ) {
                if (dismissed) return@createActionButton
                val cleanName = nameInput.text?.toString()?.trim().orEmpty()
                if (cleanName.isEmpty()) {
                    statusBanner.update("Please enter a profile name.", AuraDesignSystem.StatusTone.ERROR)
                    nameInput.requestFocus()
                    return@createActionButton
                }
                if (existing == null) {
                    val created = store.createProfileFromCurrent(cleanName, isKidsSafe = kidsSafeChecked)
                    if (created != null) {
                        suppressCallerOnDismiss = true
                        finishExit(invokeCaller = false, animate = false)
                        onDismiss()
                        onProfileChanged(created)
                    } else {
                        statusBanner.update("Profile limit reached or invalid name.", AuraDesignSystem.StatusTone.ERROR)
                        nameInput.requestFocus()
                    }
                } else {
                    store.renameProfile(existing.id, cleanName)
                    store.setProfileKidsSafe(existing.id, kidsSafeChecked)
                    if (store.getActiveProfileId() == existing.id) {
                        onProfileChanged(store.getActiveProfile())
                    }
                    renderListMode()
                }
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            }
            footer.addView(backBtn)
            footer.addView(saveBtn)
            footerViews.add(backBtn)
            footerViews.add(saveBtn)
            col.addView(footer)

            nameInput.setOnEditorActionListener { _, actionId, event ->
                val isEnter = actionId == EditorInfo.IME_ACTION_DONE ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isEnter) {
                    hideIme()
                    kidsRow.requestFocus()
                    true
                } else {
                    false
                }
            }
            nameInput.nextFocusDownId = kidsRow.id
            nameInput.nextFocusUpId = nameInput.id
            nameInput.nextFocusLeftId = nameInput.id
            nameInput.nextFocusRightId = nameInput.id
            kidsRow.nextFocusUpId = nameInput.id
            kidsRow.nextFocusDownId = saveBtn.id
            for (i in footerViews.indices) {
                val v = footerViews[i]
                v.nextFocusUpId = kidsRow.id
                v.nextFocusDownId = v.id
                v.nextFocusLeftId = if (i > 0) footerViews[i - 1].id else v.id
                v.nextFocusRightId = if (i < footerViews.lastIndex) footerViews[i + 1].id else v.id
            }

            contentHost.addView(col)
            nameInput.requestFocus()
            nameInput.post {
                if (!dismissed && dialog.isShowing && nameInput.isAttachedToWindow) {
                    nameInput.requestFocus()
                }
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
                        if (inFormMode) {
                            AuraSoundFeedback.playBack(context)
                            renderListMode()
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

        when {
            initialCreateNew -> renderEditForm(null)
            initialEditProfileId != null -> {
                val target = store.loadProfiles().firstOrNull { it.id == initialEditProfileId }
                if (target != null) renderEditForm(target) else renderListMode()
            }
            else -> renderListMode()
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
        if (inFormMode) {
            activeInputRef?.let { nameInput ->
                nameInput.post {
                    if (!dismissed && dialog.isShowing && nameInput.isAttachedToWindow) {
                        nameInput.requestFocus()
                    }
                }
            }
        }
        return dialog
    }
}
