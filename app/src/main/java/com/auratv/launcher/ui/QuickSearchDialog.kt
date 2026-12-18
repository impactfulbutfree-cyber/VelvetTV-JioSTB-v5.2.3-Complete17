package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.auratv.launcher.R
import com.auratv.launcher.data.AppSearchMatcher
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.CustomShortcutTile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Spatial Quick App Search dialog.
 * Uses a DiffUtil-backed RecyclerView with LiquidGlassView nested pills, clean category subtitles,
 * focusable Clear (✕) pill, smooth modal exit + sound feedback, and a subtle remote hint footer.
 */
object QuickSearchDialog {

    private sealed class SearchRow(val stableKey: String) {
        data class Kicker(
            val id: String,
            val text: String,
            val topMarginDp: Int
        ) : SearchRow("kicker:$id")

        data class AppHit(
            val app: AppItem,
            val kindLabel: String,
            val subtitle: String
        ) : SearchRow("app:${app.packageName}")

        data class EmptyState(
            val query: String
        ) : SearchRow("empty:$query")
    }

    fun show(
        context: Context,
        apps: List<AppItem>,
        hasSystemSearch: Boolean,
        onLaunchApp: (AppItem) -> Unit,
        onSystemSearch: () -> Unit,
        onDismiss: () -> Unit,
        searchScope: CoroutineScope? = null
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        val pinnedPackages = runCatching { PrefsStore(context).loadPinned() }.getOrDefault(emptySet())

        var suppressCallerOnDismiss = false
        var dismissed = false
        var searchInputRef: View? = null
        var renderJob: Job? = null
        var searchRequestId = 0L
        var rowSubmissionGen = 0L
        var pendingFocusRunnable: Runnable? = null
        var pendingScrollFocusRunnable: Runnable? = null
        lateinit var dialog: Dialog

        val widthPx = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 620, widthFraction = 0.86f)
        val totalModalBudget = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 560, heightFraction = 0.88f)
        val maxResultsH = (totalModalBudget - dp(200)).coerceIn(dp(150), dp(340))

        val shell = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 26, padVDp = 22).apply {
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        fun hideIme() {
            val token = searchInputRef?.windowToken ?: return
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(token, 0)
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
            renderJob?.cancel()
            renderJob = null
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
                cancelModalExit = AuraDesignSystem.runModalExit(shell, completeDismiss)
            } else {
                shell.animate().cancel()
                completeDismiss()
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
                        finishExit(invokeCaller = true, animate = true)
                        return true
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Header row
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val titleWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleWrap.addView(ImageView(context).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.SEARCH, AuraDesignSystem.ACCENT_GOLD, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(10)
            }
        })
        titleWrap.addView(AuraDesignSystem.createModalTitle(context, "Search Apps"))
        headerRow.addView(titleWrap)

        val voiceBtn = if (hasSystemSearch) {
            AuraDesignSystem.createActionButton(
                context,
                "System Search",
                AuraDesignSystem.ButtonVariant.SECONDARY
            ) {
                if (dismissed) return@createActionButton
                suppressCallerOnDismiss = true
                finishExit(invokeCaller = false, animate = false)
                onDismiss()
                onSystemSearch()
            }.container.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    dp(44)
                ).apply {
                    marginEnd = dp(8)
                }
            }
        } else {
            null
        }
        if (voiceBtn != null) headerRow.addView(voiceBtn)

        val closeBtn = AuraDesignSystem.createActionButton(
            context,
            "Close",
            AuraDesignSystem.ButtonVariant.SUBTLE
        ) {
            finishExit(invokeCaller = true, animate = true)
        }.container.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        }
        headerRow.addView(closeBtn)
        col.addView(headerRow)

        // Search input + focusable Clear (✕) pill
        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val searchInput = AuraDesignSystem.createTextInput(
            context = context,
            hint = "Search installed apps…",
            initialText = "",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchInputRef = searchInput

        val clearBtn = AuraDesignSystem.createActionButton(
            context = context,
            label = "✕",
            variant = AuraDesignSystem.ButtonVariant.SECONDARY,
            contentDescriptionOverride = "Clear search query"
        ) {
            searchInput.setText("")
            searchInput.requestFocus()
        }.container.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
                marginStart = dp(8)
            }
        }

        searchRow.addView(searchInput)
        searchRow.addView(clearBtn)
        col.addView(searchRow)

        fun dispatchRowAction(action: () -> Unit) {
            if (dismissed) return
            suppressCallerOnDismiss = true
            finishExit(invokeCaller = false, animate = false)
            onDismiss()
            action()
        }

        val resultsRecycler = RecyclerView(context).apply {
            id = View.generateViewId()
            layoutManager = LinearLayoutManager(context, RecyclerView.VERTICAL, false)
            itemAnimator = null
            setHasFixedSize(false)
            isVerticalScrollBarEnabled = true
            clipChildren = false
            clipToPadding = false
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = true
            setPadding(dp(6), dp(4), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxResultsH
            )
        }

        val adapter = SearchResultsAdapter(
            context = context,
            dp = ::dp,
            searchInputId = searchInput.id,
            onFocusSearchInput = { searchInput.requestFocus() },
            onRowClicked = { row ->
                if (row is SearchRow.AppHit) {
                    AuraSoundFeedback.playConfirm(context)
                    dispatchRowAction { onLaunchApp(row.app) }
                }
            }
        )
        resultsRecycler.adapter = adapter
        col.addView(resultsRecycler)

        // Subtle remote footer hint
        val footerHint = TextView(context).apply {
            text = "OK Launch · Back Close"
            setTextColor(AuraDesignSystem.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = AuraDesignSystem.TYPE_MEDIUM
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        col.addView(footerHint)

        fun buildSearchRows(rawQuery: String): List<SearchRow> {
            val trimmedDisplay = rawQuery.trim()
            val matchedApps = if (trimmedDisplay.isEmpty()) {
                apps.take(8)
            } else {
                AppSearchMatcher.rankApps(apps, trimmedDisplay, limit = 12)
            }

            val rows = ArrayList<SearchRow>(16)
            if (matchedApps.isNotEmpty()) {
                rows.add(
                    SearchRow.Kicker(
                        id = "apps",
                        text = if (trimmedDisplay.isEmpty()) "QUICK APPS" else "INSTALLED APPS (${matchedApps.size})",
                        topMarginDp = 2
                    )
                )
                matchedApps.forEach { app ->
                    val isShortcut = CustomShortcutTile.isShortcutPackage(app.packageName)
                    val isPinned = app.packageName in pinnedPackages
                    val kind = when {
                        isShortcut -> "SHORTCUT"
                        app.isTvApp -> "TV APP"
                        else -> "SIDELOADED"
                    }
                    val baseCategory = when {
                        isShortcut -> "Shortcut"
                        app.isTvApp -> "TV App"
                        else -> "Sideloaded"
                    }
                    val subtitle = if (isPinned) "Pinned · $baseCategory" else baseCategory
                    rows.add(SearchRow.AppHit(app, kind, subtitle))
                }
            }
            if (rows.none { it is SearchRow.AppHit }) {
                rows.add(SearchRow.EmptyState(trimmedDisplay))
            }
            return rows
        }

        fun cancelPendingFocusRunnables() {
            pendingFocusRunnable?.let { resultsRecycler.removeCallbacks(it) }
            pendingFocusRunnable = null
            pendingScrollFocusRunnable?.let { resultsRecycler.removeCallbacks(it) }
            pendingScrollFocusRunnable = null
        }

        fun syncSearchRowFocus(hasFocusable: Boolean) {
            val showClear = !searchInput.text.isNullOrEmpty()
            clearBtn.visibility = if (showClear) View.VISIBLE else View.GONE
            searchInput.nextFocusLeftId = searchInput.id
            searchInput.nextFocusRightId = if (showClear) clearBtn.id else searchInput.id
            searchInput.nextFocusDownId = if (hasFocusable) resultsRecycler.id else searchInput.id
            clearBtn.nextFocusLeftId = searchInput.id
            clearBtn.nextFocusRightId = clearBtn.id
            clearBtn.nextFocusUpId = closeBtn.id
            clearBtn.nextFocusDownId = if (hasFocusable) resultsRecycler.id else clearBtn.id
        }

        fun applyRowsOnMain(rows: List<SearchRow>) {
            val submissionGen = ++rowSubmissionGen
            cancelPendingFocusRunnables()

            val hadResultFocus = resultsRecycler.hasFocus()
            val focusedChild = if (hadResultFocus) resultsRecycler.focusedChild else null
            val focusedKey = focusedChild?.tag as? String
            val focusedAdapterPos = focusedChild?.let { resultsRecycler.getChildAdapterPosition(it) } ?: -1

            adapter.submitRows(rows)
            val hasFocusable = rows.any { it is SearchRow.AppHit }
            syncSearchRowFocus(hasFocusable)

            if (hadResultFocus) {
                if (!hasFocusable) {
                    searchInput.requestFocus()
                } else {
                    val focusRunnable = Runnable {
                        pendingFocusRunnable = null
                        if (dismissed || !dialog.isShowing || submissionGen != rowSubmissionGen) return@Runnable
                        val targetPos = rows.indexOfFirst { it.stableKey == focusedKey }
                            .takeIf { it >= 0 }
                            ?: focusedAdapterPos.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
                        val vh = resultsRecycler.findViewHolderForAdapterPosition(targetPos)
                        if (vh != null && vh.itemView.isFocusable) {
                            vh.itemView.requestFocus()
                        } else {
                            val fallbackPos = if (targetPos in rows.indices && rows[targetPos] is SearchRow.AppHit) {
                                targetPos
                            } else {
                                rows.indexOfFirst { it is SearchRow.AppHit }
                            }
                            if (fallbackPos >= 0) {
                                resultsRecycler.scrollToPosition(fallbackPos)
                                val scrollRunnable = object : Runnable {
                                    override fun run() {
                                        pendingScrollFocusRunnable = null
                                        if (dismissed || !dialog.isShowing || submissionGen != rowSubmissionGen) return
                                        val bound = resultsRecycler.findViewHolderForAdapterPosition(fallbackPos)?.itemView
                                        if (bound != null && bound.isFocusable) {
                                            bound.requestFocus()
                                        } else {
                                            searchInput.requestFocus()
                                        }
                                    }
                                }
                                pendingScrollFocusRunnable = scrollRunnable
                                resultsRecycler.post(scrollRunnable)
                            } else {
                                searchInput.requestFocus()
                            }
                        }
                    }
                    pendingFocusRunnable = focusRunnable
                    resultsRecycler.post(focusRunnable)
                }
            }
        }

        fun renderResults(rawQuery: String) {
            val reqId = ++searchRequestId
            if (searchScope != null) {
                renderJob?.cancel()
                renderJob = searchScope.launch {
                    val rows = withContext(Dispatchers.Default) {
                        buildSearchRows(rawQuery)
                    }
                    if (!dismissed && reqId == searchRequestId) {
                        applyRowsOnMain(rows)
                    }
                }
            } else {
                applyRowsOnMain(buildSearchRows(rawQuery))
            }
        }

        if (voiceBtn != null) {
            voiceBtn.nextFocusLeftId = voiceBtn.id
            voiceBtn.nextFocusRightId = closeBtn.id
            voiceBtn.nextFocusUpId = voiceBtn.id
            voiceBtn.nextFocusDownId = searchInput.id
            closeBtn.nextFocusLeftId = voiceBtn.id
        } else {
            closeBtn.nextFocusLeftId = closeBtn.id
        }
        closeBtn.nextFocusRightId = closeBtn.id
        closeBtn.nextFocusUpId = closeBtn.id
        closeBtn.nextFocusDownId = searchInput.id
        searchInput.nextFocusUpId = voiceBtn?.id ?: closeBtn.id

        fun focusFirstResultRow(): Boolean {
            val firstIdx = adapter.firstFocusableIndex()
            if (firstIdx < 0) return false
            resultsRecycler.scrollToPosition(firstIdx)
            val existing = resultsRecycler.findViewHolderForAdapterPosition(firstIdx)?.itemView
            if (existing != null && existing.isFocusable) {
                return existing.requestFocus()
            }
            val gen = rowSubmissionGen
            cancelPendingFocusRunnables()
            val runnable = Runnable {
                pendingFocusRunnable = null
                if (!dismissed && dialog.isShowing && gen == rowSubmissionGen) {
                    val target = resultsRecycler.findViewHolderForLayoutPosition(firstIdx)?.itemView
                    if (target != null && target.isFocusable) target.requestFocus()
                }
            }
            pendingFocusRunnable = runnable
            resultsRecycler.post(runnable)
            return true
        }

        searchInput.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                if (focusFirstResultRow()) return@setOnKeyListener true
            }
            false
        }
        clearBtn.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                if (focusFirstResultRow()) return@setOnKeyListener true
            }
            false
        }

        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                hideIme()
                focusFirstResultRow()
                true
            } else {
                false
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                syncSearchRowFocus(adapter.firstFocusableIndex() >= 0)
                renderResults(query)
            }
        })

        applyRowsOnMain(buildSearchRows(""))

        shell.addView(col)
        dialog.setContentView(shell)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setCancelable(true)

        AuraDesignSystem.configureTvDialogWindow(
            dialog.window,
            widthPx,
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        )
        AuraDesignSystem.prepareModalEntrance(shell)

        dialog.setOnCancelListener { finishExit(invokeCaller = !suppressCallerOnDismiss, animate = false) }
        dialog.setOnDismissListener {
            dismissed = true
            cancelPendingFocusRunnables()
            hideIme()
            renderJob?.cancel()
            renderJob = null
            if (!suppressCallerOnDismiss) {
                onDismiss()
            }
        }

        if (hostActivity == null || (!hostActivity.isFinishing && !hostActivity.isDestroyed)) {
            runCatching { dialog.show() }
            if (dialog.isShowing) {
                AuraDesignSystem.runModalEntrance(shell)
                searchInput.requestFocus()
            } else {
                dismissed = true
                renderJob?.cancel()
                renderJob = null
            }
        } else {
            dismissed = true
            renderJob?.cancel()
            renderJob = null
        }
        return dialog
    }

    private class SearchResultsAdapter(
        private val context: Context,
        private val dp: (Int) -> Int,
        private val searchInputId: Int,
        private val onFocusSearchInput: () -> Unit,
        private val onRowClicked: (SearchRow) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        companion object {
            private const val TYPE_KICKER = 0
            private const val TYPE_RESULT = 1
            private const val TYPE_EMPTY = 2
        }

        private var items: List<SearchRow> = emptyList()
        private var firstFocusablePos: Int = -1
        private var lastFocusablePos: Int = -1

        fun firstFocusableIndex(): Int = firstFocusablePos

        fun submitRows(next: List<SearchRow>) {
            val old = items
            val oldFirstFocusable = firstFocusablePos
            val oldLastFocusable = lastFocusablePos
            val newFirstFocusable = next.indexOfFirst { isFocusableRow(it) }
            val newLastFocusable = next.indexOfLast { isFocusableRow(it) }
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = old.size
                override fun getNewListSize(): Int = next.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    old[oldItemPosition].stableKey == next[newItemPosition].stableKey
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    if (old[oldItemPosition] != next[newItemPosition]) return false
                    val wasFirst = oldItemPosition == oldFirstFocusable
                    val isFirst = newItemPosition == newFirstFocusable
                    val wasLast = oldItemPosition == oldLastFocusable
                    val isLast = newItemPosition == newLastFocusable
                    return wasFirst == isFirst && wasLast == isLast
                }
            }, false)
            items = next
            firstFocusablePos = newFirstFocusable
            lastFocusablePos = newLastFocusable
            diff.dispatchUpdatesTo(this)
        }

        private fun isFocusableRow(row: SearchRow): Boolean = row is SearchRow.AppHit

        private fun findAdjacentFocusable(fromPos: Int, delta: Int): Int {
            var pos = fromPos + delta
            while (pos in items.indices) {
                if (isFocusableRow(items[pos])) return pos
                pos += delta
            }
            return -1
        }

        private fun focusRowAt(rv: RecyclerView?, targetPos: Int) {
            if (rv == null || targetPos !in items.indices) return
            val existing = rv.findViewHolderForAdapterPosition(targetPos)?.itemView
            if (existing != null && existing.isFocusable) {
                existing.requestFocus()
                return
            }
            rv.scrollToPosition(targetPos)
            rv.post {
                if (!rv.isAttachedToWindow || targetPos !in items.indices) return@post
                val vh = rv.findViewHolderForAdapterPosition(targetPos)?.itemView
                if (vh != null && vh.isFocusable) {
                    vh.requestFocus()
                }
            }
        }

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is SearchRow.Kicker -> TYPE_KICKER
            is SearchRow.EmptyState -> TYPE_EMPTY
            else -> TYPE_RESULT
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_KICKER -> {
                    val tv = AuraDesignSystem.createSectionKicker(context, "", topMarginDp = 2, bottomMarginDp = 7)
                    tv.layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    KickerVH(tv)
                }
                TYPE_EMPTY -> {
                    val box = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(dp(16), dp(28), dp(16), dp(28))
                        layoutParams = RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    }
                    val title = TextView(context).apply {
                        setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                        typeface = AuraDesignSystem.TYPE_BOLD
                        gravity = Gravity.CENTER
                    }
                    val sub = TextView(context).apply {
                        text = "Try searching by app name or category."
                        setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                        typeface = AuraDesignSystem.TYPE_REGULAR
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) }
                    }
                    box.addView(title)
                    box.addView(sub)
                    EmptyVH(box, title)
                }
                else -> {
                    val titleTv = TextView(context).apply {
                        setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = AuraDesignSystem.TYPE_BOLD
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    val subTv = TextView(context).apply {
                        setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        typeface = AuraDesignSystem.TYPE_REGULAR
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = dp(2)
                        }
                    }
                    val kindTv = TextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = AuraDesignSystem.TYPE_BOLD
                        letterSpacing = 0.08f
                        gravity = Gravity.END
                        includeFontPadding = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            marginStart = dp(12)
                        }
                    }
                    val innerRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        val textCol = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        textCol.addView(titleTv)
                        textCol.addView(subTv)
                        addView(textCol)
                        addView(kindTv)
                    }
                    val container = LiquidGlassView(context).apply {
                        id = View.generateViewId()
                        overrideCornerRadiusDp = 13f
                        focusScale = 1.015f
                        focusLiftDp = 1.5f
                        isNestedPill = true
                        showTopSpecularGlint = false
                        isFocusable = true
                        isFocusableInTouchMode = true
                        isClickable = true
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        setPadding(dp(14), dp(11), dp(14), dp(11))
                        layoutParams = RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(7)
                        }
                        addView(
                            innerRow,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT
                            )
                        )
                    }
                    AuraDesignSystem.applyRoleDelegate(container, "android.widget.Button")
                    ResultVH(container, titleTv, subTv, kindTv)
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = items[position]) {
                is SearchRow.Kicker -> {
                    val vh = holder as KickerVH
                    vh.tv.text = row.text
                    (vh.tv.layoutParams as? RecyclerView.LayoutParams)?.let { lp ->
                        val targetTop = dp(row.topMarginDp)
                        val targetBottom = dp(7)
                        if (lp.topMargin != targetTop || lp.bottomMargin != targetBottom) {
                            lp.topMargin = targetTop
                            lp.bottomMargin = targetBottom
                            vh.tv.layoutParams = lp
                        }
                    }
                }
                is SearchRow.EmptyState -> {
                    val vh = holder as EmptyVH
                    vh.titleTv.text = "No results for \"${row.query}\""
                }
                else -> {
                    val vh = holder as ResultVH
                    if (row !is SearchRow.AppHit) return
                    val kindLabel = row.kindLabel
                    val primaryText = row.app.label
                    val secondaryText = row.subtitle
                    vh.boundRow = row
                    vh.container.tag = row.stableKey
                    vh.titleTv.text = primaryText
                    vh.subTv.text = secondaryText
                    vh.subTv.visibility = if (secondaryText.isNotBlank()) View.VISIBLE else View.GONE
                    vh.kindTv.text = kindLabel
                    vh.container.contentDescription = "$primaryText, $secondaryText"
                    vh.container.nextFocusLeftId = vh.container.id
                    vh.container.nextFocusRightId = vh.container.id
                    vh.container.nextFocusUpId = if (position == firstFocusablePos) searchInputId else View.NO_ID
                    vh.container.nextFocusDownId = if (position == lastFocusablePos) vh.container.id else View.NO_ID
                    vh.applyVisualState(vh.container.hasFocus())
                    vh.container.setOnFocusChangeListener { _, hasFocus ->
                        vh.applyVisualState(hasFocus)
                    }
                    vh.container.setOnClickListener {
                        vh.boundRow?.let(onRowClicked)
                    }
                    vh.container.setOnKeyListener { view, keyCode, event ->
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                                    view.performClick()
                                }
                                return@setOnKeyListener true
                            }
                        }
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        val pos = vh.bindingAdapterPosition
                        if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                val prevPos = findAdjacentFocusable(pos, -1)
                                if (prevPos < 0) {
                                    onFocusSearchInput()
                                } else {
                                    focusRowAt(view.parent as? RecyclerView, prevPos)
                                }
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                val nextPos = findAdjacentFocusable(pos, 1)
                                if (nextPos >= 0) {
                                    focusRowAt(view.parent as? RecyclerView, nextPos)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                }
            }
        }

        private class KickerVH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        private class EmptyVH(view: View, val titleTv: TextView) : RecyclerView.ViewHolder(view)

        private class ResultVH(
            val container: LiquidGlassView,
            val titleTv: TextView,
            val subTv: TextView,
            val kindTv: TextView
        ) : RecyclerView.ViewHolder(container) {
            var boundRow: SearchRow? = null

            fun applyVisualState(hasFocus: Boolean) {
                container.isLuminousPill = hasFocus
                if (hasFocus) {
                    titleTv.setTextColor(AuraDesignSystem.TEXT_ON_LIGHT)
                    subTv.setTextColor(AuraDesignSystem.TEXT_ON_LIGHT_SECONDARY)
                    kindTv.setTextColor(AuraDesignSystem.TEXT_ON_LIGHT)
                } else {
                    titleTv.setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                    subTv.setTextColor(AuraDesignSystem.TEXT_SECONDARY)
                    kindTv.setTextColor(AuraDesignSystem.ACCENT_GOLD)
                }
                container.invalidate()
            }
        }
    }
}
