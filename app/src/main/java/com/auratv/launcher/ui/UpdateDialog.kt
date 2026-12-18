package com.auratv.launcher.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.auratv.launcher.BuildConfig
import com.auratv.launcher.R
import com.auratv.launcher.data.AppReleaseInfo
import com.auratv.launcher.data.UpdateCheckResult
import com.auratv.launcher.data.UpdateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Spatial Cinema software update dialog with release notes, horizontal download progress bar
 * (with indeterminate gold shimmer while checking), cached APK signature re-verification,
 * and unified AuraDesignSystem states.
 */
object UpdateDialog {

    fun requiresUnknownSourcesPermissionCheck(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.O

    fun show(
        context: Context,
        release: AppReleaseInfo?,
        updateRepo: UpdateRepository,
        coroutineScope: CoroutineScope,
        onDismiss: () -> Unit,
        isHostResumed: () -> Boolean = { true }
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)
        val appContext = context.applicationContext

        val modalW = AuraDesignSystem.computeOverscanClampedWidth(context, maxWidthDp = 560, widthFraction = 0.86f)
        val modalMaxH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 620, heightFraction = 0.86f)
        val notesMaxH = AuraDesignSystem.computeOverscanClampedHeight(context, maxHeightDp = 205, heightFraction = 0.34f)
            .coerceAtMost(dp(205))

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        lateinit var dialog: Dialog
        var dismissed = false
        var suppressCallerOnDismiss = false
        var checkJob: Job? = null
        var downloadJob: Job? = null
        var activeRelease: AppReleaseInfo? = release

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 28, padVDp = 24)
        var progressBarRef: HorizontalGoldProgressView? = null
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
            checkJob?.cancel()
            checkJob = null
            downloadJob?.cancel()
            downloadJob = null
            progressBarRef?.setIndeterminate(false)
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
                    MeasureSpec.makeMeasureSpec(modalMaxH, MeasureSpec.AT_MOST)
                } else {
                    val allowed = MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(modalMaxH)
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

        rootCol.addView(AuraDesignSystem.createSectionKicker(context, "SOFTWARE UPDATE", topMarginDp = 0, bottomMarginDp = 6))

        val titleTv = AuraDesignSystem.createModalTitle(
            context,
            if (activeRelease != null) "VelvetTV Update Available" else "Checking for Updates…"
        )
        rootCol.addView(titleTv)

        val versionTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.ACCENT_GOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = AuraDesignSystem.TYPE_BOLD
            setPadding(0, dp(6), 0, dp(14))
        }
        rootCol.addView(versionTv)

        val notesBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(14f)
            setColor(AuraDesignSystem.SURFACE_WELL)
            setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_WELL)
        }
        val notesScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(notesMaxH, MeasureSpec.AT_MOST)
                } else {
                    val allowed = MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(notesMaxH)
                    MeasureSpec.makeMeasureSpec(allowed, MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, cappedH)
            }
        }.apply {
            id = View.generateViewId()
            isFocusable = false
            isFocusableInTouchMode = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = notesBg
            setOnFocusChangeListener { _, hasFocus ->
                notesBg.setStroke(
                    if (hasFocus) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1),
                    if (hasFocus) AuraDesignSystem.BORDER_FOCUS else AuraDesignSystem.BORDER_WELL
                )
            }
        }
        val notesTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = AuraDesignSystem.TYPE_REGULAR
            setLineSpacing(dpf(3f), 1f)
        }
        notesScroll.addView(
            notesTv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        rootCol.addView(
            notesScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        )

        // Visual download progress section (track + percentage status banner)
        val progressSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }
        val progressBar = HorizontalGoldProgressView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply {
                bottomMargin = dp(8)
            }
        }
        progressBarRef = progressBar
        val statusBanner = AuraDesignSystem.createStatusBanner(context)
        progressSection.addView(progressBar)
        progressSection.addView(statusBanner.container)
        rootCol.addView(progressSection)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
        }
        rootCol.addView(btnRow)

        fun bindReleaseUi(current: AppReleaseInfo?, checking: Boolean, errorMessage: String? = null): View {
            activeRelease = current
            btnRow.removeAllViews()

            if (checking) {
                titleTv.text = "Checking for Updates…"
                versionTv.text = "Installed: v${BuildConfig.VERSION_NAME}"
                notesTv.text = "Contacting GitHub Releases for the latest VelvetTV build…"
                progressSection.visibility = View.VISIBLE
                progressBar.visibility = View.VISIBLE
                progressBar.setIndeterminate(true)
                statusBanner.update("Checking GitHub Releases…", AuraDesignSystem.StatusTone.INFO)
            } else if (current != null) {
                val sizeLabel = if (current.apkSizeBytes > 0L) {
                    String.format(Locale.US, " · %.1f MB", current.apkSizeBytes / (1024f * 1024f))
                } else {
                    ""
                }
                val latestLabel = if (current.tagName.startsWith("v", ignoreCase = true)) {
                    current.tagName
                } else {
                    "v${current.tagName}"
                }
                titleTv.text = "VelvetTV Update Available"
                versionTv.text = "Installed v${BuildConfig.VERSION_NAME}  →  Latest $latestLabel$sizeLabel"
                notesTv.text = current.releaseNotes
                progressBar.setIndeterminate(false)
                progressSection.visibility = View.GONE
            } else if (errorMessage != null) {
                titleTv.text = "Update Check Failed"
                versionTv.text = "Current build: v${BuildConfig.VERSION_NAME}"
                notesTv.text = "Could not verify the latest VelvetTV release right now. Check your network connection and try again."
                progressBar.setIndeterminate(false)
                progressSection.visibility = View.VISIBLE
                progressBar.visibility = View.GONE
                statusBanner.update(
                    errorMessage.ifBlank { "Unable to reach GitHub Releases." },
                    AuraDesignSystem.StatusTone.ERROR
                )
            } else if (!updateRepo.isUpdateSourceConfigured()) {
                titleTv.text = "OTA Updates Not Configured"
                versionTv.text = "Current build: v${BuildConfig.VERSION_NAME}"
                notesTv.text = "This local build has no GitHub Releases repository configured. Set UPDATE_REPO_OWNER in local.properties before compiling to enable automatic update checks."
                progressBar.setIndeterminate(false)
                progressSection.visibility = View.VISIBLE
                progressBar.visibility = View.GONE
                statusBanner.update("Local build — manual APK installation required for updates.", AuraDesignSystem.StatusTone.INFO)
            } else {
                titleTv.text = "VelvetTV Is Up To Date"
                versionTv.text = "Current build: v${BuildConfig.VERSION_NAME}"
                notesTv.text = "You are running the latest available version of VelvetTV."
                progressBar.setIndeterminate(false)
                progressSection.visibility = View.VISIBLE
                progressBar.visibility = View.GONE
                statusBanner.update("No newer release found on GitHub Releases.", AuraDesignSystem.StatusTone.SUCCESS)
            }

            val laterRefs = AuraDesignSystem.createActionButton(
                context,
                if (current != null) "Later" else "Close",
                if (current != null) AuraDesignSystem.ButtonVariant.SECONDARY else AuraDesignSystem.ButtonVariant.PRIMARY,
                playConfirmSound = false
            ) {
                finishExit(invokeCaller = true, animate = true, playBackSound = true)
            }
            val laterBtn = laterRefs.container

            var installBtn: View? = null
            if (current != null) {
                var readyApkFile: File? = null
                lateinit var dlRefs: AuraDesignSystem.ActionButtonRefs
                dlRefs = AuraDesignSystem.createActionButton(
                    context,
                    "Download & Install",
                    AuraDesignSystem.ButtonVariant.PRIMARY
                ) {
                    if (dismissed || downloadJob?.isActive == true) return@createActionButton
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                            Toast.makeText(
                                context,
                                "Enable Install Unknown Apps for VelvetTV, then retry.",
                                Toast.LENGTH_LONG
                            ).show()
                        } catch (_: Throwable) {
                            progressSection.visibility = View.VISIBLE
                            progressBar.visibility = View.GONE
                            statusBanner.update(
                                "Blocked by STB. Run via ADB: adb shell appops set ${context.packageName} REQUEST_INSTALL_PACKAGES allow",
                                AuraDesignSystem.StatusTone.ERROR
                            )
                            Toast.makeText(
                                context,
                                "Unable to open Install Unknown Apps settings.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return@createActionButton
                    }
                    val cachedApk = readyApkFile
                    if (cachedApk != null && cachedApk.exists()) {
                        progressSection.visibility = View.VISIBLE
                        progressBar.visibility = View.VISIBLE
                        progressBar.setIndeterminate(true)
                        statusBanner.update("Verifying cached package signature…", AuraDesignSystem.StatusTone.INFO)
                        downloadJob = coroutineScope.launch {
                            val signatureValid = try {
                                withContext(Dispatchers.IO) {
                                    val valid = UpdateRepository.verifyApkSignatureMatchesInstalled(appContext, cachedApk)
                                    if (!valid) runCatching { cachedApk.delete() }
                                    valid
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                false
                            }
                            if (dismissed) return@launch
                            progressBar.setIndeterminate(false)
                            if (!signatureValid) {
                                readyApkFile = null
                                dlRefs.labelView.text = "Retry Download"
                                dlRefs.container.contentDescription = "Retry Download"
                                progressBar.visibility = View.GONE
                                statusBanner.update(
                                    "Cached update signature verification failed. Untrusted APK removed.",
                                    AuraDesignSystem.StatusTone.ERROR
                                )
                            } else {
                                finishExit(invokeCaller = true, animate = false)
                                launchApkInstaller(context, cachedApk, hostActivity)
                            }
                        }
                        return@createActionButton
                    }

                    progressSection.visibility = View.VISIBLE
                    progressBar.visibility = View.VISIBLE
                    progressBar.setIndeterminate(false)
                    progressBar.setProgress(0f)
                    statusBanner.update("Downloading ${current.tagName}… 0%", AuraDesignSystem.StatusTone.INFO)
                    dlRefs.labelView.text = "Downloading…"
                    dlRefs.container.contentDescription = "Downloading…"
                    downloadJob = coroutineScope.launch {
                        try {
                            val apkFile = updateRepo.downloadApk(current) { pct ->
                                if (!dismissed) {
                                    progressBar.setProgress(pct / 100f)
                                    statusBanner.update("Downloading ${current.tagName}… $pct%", AuraDesignSystem.StatusTone.INFO)
                                }
                            }
                            if (dismissed) return@launch
                            if (apkFile == null) {
                                dlRefs.labelView.text = "Retry Download"
                                dlRefs.container.contentDescription = "Retry Download"
                                progressBar.visibility = View.GONE
                                statusBanner.update("Download failed, checksum mismatch, or exceeded the 50 MB package limit.", AuraDesignSystem.StatusTone.ERROR)
                            } else {
                                statusBanner.update("Verifying package signature…", AuraDesignSystem.StatusTone.INFO)
                                val signatureMatches = withContext(Dispatchers.IO) {
                                    val valid = UpdateRepository.verifyApkSignatureMatchesInstalled(appContext, apkFile)
                                    if (!valid) runCatching { apkFile.delete() }
                                    valid
                                }
                                if (dismissed) return@launch
                                if (!signatureMatches) {
                                    dlRefs.labelView.text = "Retry Download"
                                    dlRefs.container.contentDescription = "Retry Download"
                                    progressBar.visibility = View.GONE
                                    statusBanner.update(
                                        "Update signature, package ID, or version check failed. Untrusted APK removed.",
                                        AuraDesignSystem.StatusTone.ERROR
                                    )
                                    Toast.makeText(
                                        context,
                                        "Update signing key differs from installed build.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else if (!isHostResumed() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls())) {
                                    readyApkFile = apkFile
                                    progressBar.setProgress(1f)
                                    dlRefs.labelView.text = "Install Update"
                                    dlRefs.container.contentDescription = "Install Update"
                                    statusBanner.update(
                                        "Download complete · Select Install Update to launch installer",
                                        AuraDesignSystem.StatusTone.SUCCESS
                                    )
                                } else {
                                    progressBar.setProgress(1f)
                                    finishExit(invokeCaller = true, animate = false)
                                    launchApkInstaller(context, apkFile, hostActivity)
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            if (!dismissed) {
                                dlRefs.labelView.text = "Retry Download"
                                dlRefs.container.contentDescription = "Retry Download"
                                progressBar.visibility = View.GONE
                                statusBanner.update(
                                    t.message?.takeIf { it.isNotBlank() } ?: "Unexpected error while downloading update.",
                                    AuraDesignSystem.StatusTone.ERROR
                                )
                            }
                        }
                    }
                }
                installBtn = dlRefs.container
                btnRow.addView(laterBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(10) })
                btnRow.addView(installBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
            } else {
                btnRow.addView(laterBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
            }

            fun wireNotesFocusability() {
                val scrollable = notesScroll.canScrollVertically(1) || notesScroll.canScrollVertically(-1)
                notesScroll.isFocusable = scrollable
                notesScroll.isFocusableInTouchMode = scrollable
                notesScroll.nextFocusUpId = notesScroll.id
                notesScroll.nextFocusDownId = (installBtn ?: laterBtn).id
                notesScroll.nextFocusLeftId = notesScroll.id
                notesScroll.nextFocusRightId = notesScroll.id

                laterBtn.nextFocusUpId = if (scrollable) notesScroll.id else laterBtn.id
                laterBtn.nextFocusDownId = laterBtn.id
                laterBtn.nextFocusLeftId = laterBtn.id
                laterBtn.nextFocusRightId = installBtn?.id ?: laterBtn.id
                installBtn?.let { dl ->
                    dl.nextFocusUpId = if (scrollable) notesScroll.id else dl.id
                    dl.nextFocusDownId = dl.id
                    dl.nextFocusLeftId = laterBtn.id
                    dl.nextFocusRightId = dl.id
                }
            }

            wireNotesFocusability()
            notesScroll.post {
                if (!dismissed) wireNotesFocusability()
            }

            return installBtn ?: laterBtn
        }

        val shouldCheckNow = activeRelease == null && updateRepo.isUpdateSourceConfigured()
        val initialFocusView = bindReleaseUi(activeRelease, checking = shouldCheckNow)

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
        initialFocusView.requestFocus()

        if (shouldCheckNow) {
            checkJob = coroutineScope.launch {
                val result = try {
                    updateRepo.checkForUpdateResult(force = true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    UpdateCheckResult.Error(t.message?.takeIf { it.isNotBlank() } ?: "Unable to reach GitHub Releases.")
                }
                if (dismissed) return@launch
                val focusTarget = when (result) {
                    is UpdateCheckResult.Available ->
                        bindReleaseUi(result.release, checking = false)
                    UpdateCheckResult.UpToDate ->
                        bindReleaseUi(null, checking = false)
                    is UpdateCheckResult.Error ->
                        bindReleaseUi(null, checking = false, errorMessage = result.message)
                }
                focusTarget.requestFocus()
            }
        }

        return dialog
    }

    private fun launchApkInstaller(context: Context, apkFile: File, hostActivity: Activity? = null) {
        if (hostActivity != null && (hostActivity.isFinishing || hostActivity.isDestroyed)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            requiresUnknownSourcesPermissionCheck(Build.VERSION.SDK_INT) &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                Toast.makeText(
                    context,
                    "Enable Install Unknown Apps for VelvetTV, then retry.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Throwable) {
                Toast.makeText(
                    context,
                    "Install blocked by STB. Grant REQUEST_INSTALL_PACKAGES via ADB.",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(context, "Unable to open APK installer", Toast.LENGTH_SHORT).show()
        }
    }

    private class HorizontalGoldProgressView(context: Context) : View(context) {
        private var progress = 0f
        private var indeterminate = false
        private var shimmerFraction = 0f
        private var shimmerAnimator: ValueAnimator? = null

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AuraDesignSystem.ACCENT_GOLD
            style = Paint.Style.FILL
        }
        private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val shimmerMatrix = android.graphics.Matrix()
        private var cachedShimmerShader: LinearGradient? = null
        private var cachedShimmerSegW: Float = -1f
        private val rect = RectF()

        fun setProgress(value: Float) {
            if (indeterminate) setIndeterminate(false)
            progress = value.coerceIn(0f, 1f)
            invalidate()
        }

        fun setIndeterminate(enabled: Boolean) {
            if (indeterminate == enabled) return
            indeterminate = enabled
            shimmerAnimator?.cancel()
            shimmerAnimator = null
            if (enabled) {
                if (TvDisplayMotion.areAnimationsEnabled()) {
                    shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                        duration = 1200L
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        addUpdateListener { anim ->
                            shimmerFraction = anim.animatedValue as Float
                            invalidate()
                        }
                        start()
                    }
                } else {
                    shimmerFraction = 0.5f
                    invalidate()
                }
            } else {
                invalidate()
            }
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            if (!isVisible) {
                shimmerAnimator?.cancel()
                shimmerAnimator = null
            } else if (indeterminate && shimmerAnimator == null && TvDisplayMotion.areAnimationsEnabled()) {
                shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1200L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        shimmerFraction = anim.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val segW = (w.toFloat() * 0.36f).coerceAtLeast(h.toFloat() * 3f)
            if (segW > 0f && segW != cachedShimmerSegW) {
                cachedShimmerSegW = segW
                cachedShimmerShader = LinearGradient(
                    0f,
                    0f,
                    segW,
                    0f,
                    intArrayOf(0x00EFC978, AuraDesignSystem.ACCENT_GOLD_BRIGHT, 0xFFFFF3CC.toInt(), AuraDesignSystem.ACCENT_GOLD, 0x00EFC978),
                    floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun onDetachedFromWindow() {
            shimmerAnimator?.cancel()
            shimmerAnimator = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h * 0.5f
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, r, r, trackPaint)

            if (indeterminate) {
                val segW = (w * 0.36f).coerceAtLeast(h * 3f)
                val startX = -segW + (w + segW) * shimmerFraction
                val clampedLeft = startX.coerceIn(0f, w)
                val clampedRight = (startX + segW).coerceIn(0f, w)
                if (clampedRight > clampedLeft) {
                    val shader = cachedShimmerShader
                    if (shader != null) {
                        shimmerMatrix.setTranslate(startX, 0f)
                        shader.setLocalMatrix(shimmerMatrix)
                        shimmerPaint.shader = shader
                    } else {
                        shimmerPaint.shader = null
                        shimmerPaint.color = AuraDesignSystem.ACCENT_GOLD_BRIGHT
                    }
                    rect.set(clampedLeft, 0f, clampedRight, h)
                    canvas.drawRoundRect(rect, r, r, shimmerPaint)
                }
                return
            }

            val fillW = (w * progress).coerceAtLeast(if (progress > 0f) h else 0f)
            if (fillW > 0f) {
                rect.set(0f, 0f, fillW, h)
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }
        }
    }
}
