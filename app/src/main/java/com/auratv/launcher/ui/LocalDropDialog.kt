package com.auratv.launcher.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.auratv.launcher.R
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.model.AppItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Spatial Cinema modal hosting the local Wi-Fi Drop HTTP companion server.
 * Serializes start/shutdown on one dedicated executor so rapid Back presses during bind
 * can never orphan a listening socket, encodes QR PINs in the URL fragment (`#pin=`),
 * and enforces 10-foot TV overscan, typography (>=12sp), and >=44dp button hit targets.
 */
object LocalDropDialog {

    private val lifecycleExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AuraLocalDropLifecycle").apply { isDaemon = true }
    }
    private val lifecycleDispatcher = lifecycleExecutor.asCoroutineDispatcher()

    fun show(
        context: Context,
        apps: List<AppItem>,
        onWallpaperUploaded: (File) -> Unit,
        onBannerUploaded: (packageName: String, File) -> Unit,
        onDismiss: () -> Unit,
        store: PrefsStore? = null,
        onBackupRestored: (() -> Unit)? = null,
        onThemeRestored: (() -> Unit)? = null,
        onShortcutChanged: (() -> Unit)? = null,
        onNoteUpdated: ((String) -> Unit)? = null,
        diagnosticsProvider: (() -> String)? = null,
        appsProvider: (() -> List<AppItem>)? = null
    ): Dialog {
        fun dp(v: Int): Int = AuraDesignSystem.dp(context, v)
        fun dpf(v: Float): Float = AuraDesignSystem.dpf(context, v)

        val overscanPct = store?.getOverscanInsetPercent() ?: PrefsStore(context).getOverscanInsetPercent()
        val modalW = AuraDesignSystem.computeOverscanClampedWidth(
            context,
            maxWidthDp = 640,
            widthFraction = 0.88f,
            overscanPercent = overscanPct
        )
        val maxScrollH = AuraDesignSystem.computeOverscanClampedHeight(
            context,
            maxHeightDp = 660,
            heightFraction = 0.88f,
            overscanPercent = overscanPct
        )

        var baseCtx: Context? = context
        while (baseCtx is ContextWrapper && baseCtx !is Activity) {
            baseCtx = baseCtx.baseContext
        }
        val hostActivity = baseCtx as? Activity

        lateinit var dialog: Dialog
        val dismissed = AtomicBoolean(false)
        var suppressCallerOnDismiss = false
        lateinit var dropServer: LocalDropServer
        val dialogExceptionHandler = CoroutineExceptionHandler { _, _ -> }
        val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + dialogExceptionHandler)
        var qrImageView: ImageView? = null
        var activeQrBitmap: android.graphics.Bitmap? = null
        var qrRenderJob: Job? = null
        var activeServerUrl: String? = null
        var pinRefreshHandler: ((String) -> Unit)? = null
        var cancelModalExit: (() -> Unit)? = null
        var callerDismissInvoked = false

        val card = AuraDesignSystem.createModalCard(context, cornerRadiusDp = 24f, padHDp = 28, padVDp = 24)

        fun releaseQrBitmap() {
            qrImageView?.setImageDrawable(null)
            val prev = activeQrBitmap
            activeQrBitmap = null
            if (prev != null && !prev.isRecycled) {
                runCatching { prev.recycle() }
            }
        }

        fun finishExit(invokeCaller: Boolean, animate: Boolean = false, playBackSound: Boolean = false) {
            if (!dismissed.compareAndSet(false, true)) {
                if (!animate) {
                    cancelModalExit?.invoke()
                    cancelModalExit = null
                    releaseQrBitmap()
                    if (dialog.isShowing) runCatching { dialog.dismiss() }
                    if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                        callerDismissInvoked = true
                        onDismiss()
                    }
                }
                return
            }
            dialogScope.cancel()
            lifecycleExecutor.execute { runCatching { dropServer.shutdown() } }
            if (playBackSound) {
                AuraSoundFeedback.playBack(context)
            }
            val completeDismiss = {
                cancelModalExit = null
                releaseQrBitmap()
                if (dialog.isShowing) runCatching { dialog.dismiss() }
                if (invokeCaller && !suppressCallerOnDismiss && !callerDismissInvoked) {
                    callerDismissInvoked = true
                    onDismiss()
                }
            }
            val hostFinishing = hostActivity?.let { it.isFinishing || it.isDestroyed } == true
            if (animate && !hostFinishing && dialog.isShowing) {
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
        val scroll = AuraDesignSystem.createMaxHeightScrollView(
            context,
            (maxScrollH - dp(62)).coerceAtLeast(dp(160)),
            showScrollBar = false
        )
        val rootCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        scroll.addView(
            rootCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        outerCol.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        card.addView(
            outerCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        rootCol.addView(AuraDesignSystem.createSectionKicker(context, "WI-FI COMPANION", topMarginDp = 0, bottomMarginDp = 6))
        rootCol.addView(AuraDesignSystem.createModalTitle(context, "Send from Phone or Computer"))
        rootCol.addView(
            AuraDesignSystem.createModalSubtitle(
                context,
                "On any device on the same Wi-Fi, scan the QR code or open the address below with the 6-digit PIN to send wallpapers, banners, backups, or custom shortcuts. Auto-stops after 15 min idle.",
                topMarginDp = 6,
                bottomMarginDp = 16
            )
        )

        val connectionWell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(16f)
                setColor(AuraDesignSystem.SURFACE_WELL)
                setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_WELL)
            }
        }

        val qrContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpf(14f)
                setColor(0xFFF8F6F0.toInt())
            }
        }
        val qrSizePx = dp(176)
        val qrIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Scan QR code to open Wi-Fi Drop with 6-digit PIN pre-filled"
        }
        qrImageView = qrIv
        qrContainer.addView(qrIv, LinearLayout.LayoutParams(qrSizePx, qrSizePx))

        val detailsCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val urlCaption = TextView(context).apply {
            text = "BROWSER ADDRESS"
            setTextColor(AuraDesignSystem.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = AuraDesignSystem.TYPE_BOLD
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }
        val urlValueTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(2))
        }
        val pinCaption = TextView(context).apply {
            text = "6-DIGIT SESSION PIN"
            setTextColor(AuraDesignSystem.TEXT_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = AuraDesignSystem.TYPE_BOLD
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
        }
        val pinValueTv = TextView(context).apply {
            setTextColor(AuraDesignSystem.ACCENT_GOLD_BRIGHT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.20f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }

        detailsCol.addView(urlCaption)
        detailsCol.addView(urlValueTv)
        detailsCol.addView(AuraDesignSystem.createHairlineDivider(context, topMarginDp = 10, bottomMarginDp = 10))
        detailsCol.addView(pinCaption)
        detailsCol.addView(pinValueTv)

        connectionWell.addView(
            qrContainer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(18)
            }
        )
        connectionWell.addView(
            detailsCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        rootCol.addView(
            connectionWell,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        )

        val lanNoticeTv = TextView(context).apply {
            text = "Local HTTP transfer (unencrypted) — use only on your trusted home Wi-Fi or LAN."
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = AuraDesignSystem.TYPE_REGULAR
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        rootCol.addView(lanNoticeTv)

        val statusBanner = AuraDesignSystem.createStatusBanner(context)
        statusBanner.update("Ready · Accepts JPEG, PNG, or WebP up to 8 MB", AuraDesignSystem.StatusTone.INFO)
        rootCol.addView(
            statusBanner.container,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(14)
            }
        )

        dropServer = LocalDropServer(
            context = context,
            apps = apps,
            onStatus = { msg ->
                if (!dismissed.get()) {
                    val lower = msg.lowercase(Locale.ROOT)
                    val tone = when {
                        lower.contains("applied") || lower.contains("updated") || lower.contains("saved") || lower.contains("restored") -> AuraDesignSystem.StatusTone.SUCCESS
                        lower.contains("failed") || lower.contains("rejected") || lower.contains("error") || lower.contains("invalid") || lower.contains("locked") -> AuraDesignSystem.StatusTone.ERROR
                        else -> AuraDesignSystem.StatusTone.INFO
                    }
                    statusBanner.update(msg, tone)
                }
            },
            onWallpaperUploaded = { file ->
                if (!dismissed.get()) onWallpaperUploaded(file)
            },
            onBannerUploaded = { pkg, file ->
                if (!dismissed.get()) onBannerUploaded(pkg, file)
            },
            store = store,
            onBackupRestored = onBackupRestored?.let { cb ->
                { if (!dismissed.get()) cb() }
            },
            onThemeRestored = onThemeRestored?.let { cb ->
                { if (!dismissed.get()) cb() }
            },
            onShortcutChanged = onShortcutChanged?.let { cb ->
                { if (!dismissed.get()) cb() }
            },
            onNoteUpdated = onNoteUpdated?.let { cb ->
                { note -> if (!dismissed.get()) cb(note) }
            },
            diagnosticsProvider = diagnosticsProvider,
            appsProvider = appsProvider,
            onPinRotated = { newPin ->
                if (!dismissed.get()) {
                    pinRefreshHandler?.invoke(newPin)
                }
            }
        )
        urlValueTv.text = "Starting server…"
        pinValueTv.text = "• • • • • •"

        val stopRefs = AuraDesignSystem.createActionButton(
            context,
            "Stop Server & Close",
            AuraDesignSystem.ButtonVariant.PRIMARY,
            playConfirmSound = false
        ) {
            finishExit(invokeCaller = true, animate = true, playBackSound = true)
        }
        val stopBtn = stopRefs.container
        stopBtn.nextFocusUpId = stopBtn.id
        stopBtn.nextFocusDownId = stopBtn.id
        stopBtn.nextFocusLeftId = stopBtn.id
        stopBtn.nextFocusRightId = stopBtn.id
        stopBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && scroll.canScrollVertically(-1)) {
                    scroll.smoothScrollBy(0, -dp(72))
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && scroll.canScrollVertically(1)) {
                    scroll.smoothScrollBy(0, dp(72))
                    return@setOnKeyListener true
                }
            }
            false
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(12), dp(4), dp(2))
        }
        footer.addView(stopBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        outerCol.addView(
            footer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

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
        stopBtn.requestFocus()
        fun renderPinAndQr(liveUrl: String, pin: String) {
            if (dismissed.get() || pin.isEmpty()) return
            urlValueTv.text = liveUrl
            pinValueTv.text = pin.toCharArray().joinToString(" ")
            connectionWell.contentDescription = "Scan QR code or open $liveUrl in your browser and enter 6-digit PIN ${pin.toCharArray().joinToString(", ")}"
            qrRenderJob?.cancel()
            qrRenderJob = dialogScope.launch {
                val renderedQr = withContext(Dispatchers.Default) {
                    val bmp = try {
                        QrCodeEncoder.renderBitmap("$liveUrl/#pin=$pin", targetSizePx = qrSizePx.coerceAtLeast(240))
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (dismissed.get()) {
                        bmp?.let { if (!it.isRecycled) runCatching { it.recycle() } }
                        null
                    } else {
                        bmp
                    }
                }
                if (dismissed.get()) {
                    renderedQr?.let { if (!it.isRecycled) runCatching { it.recycle() } }
                    return@launch
                }
                if (renderedQr != null) {
                    val prev = activeQrBitmap
                    qrIv.setImageDrawable(null)
                    activeQrBitmap = renderedQr
                    qrIv.setImageBitmap(renderedQr)
                    if (prev != null && prev !== renderedQr && !prev.isRecycled) {
                        runCatching { prev.recycle() }
                    }
                    qrContainer.visibility = View.VISIBLE
                } else {
                    releaseQrBitmap()
                    qrContainer.visibility = View.GONE
                }
            }
        }

        pinRefreshHandler = { newPin ->
            val currentUrl = activeServerUrl
            if (!dismissed.get() && !currentUrl.isNullOrBlank()) {
                renderPinAndQr(currentUrl, newPin)
            }
        }

        dialogScope.launch {
            val liveUrl = withContext(lifecycleDispatcher) {
                if (dismissed.get()) {
                    null
                } else {
                    try {
                        dropServer.start()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            if (dismissed.get()) return@launch
            val pin = dropServer.sessionPin
            val isLoopback = liveUrl == null || liveUrl.contains("://127.0.0.1") || liveUrl.contains("://localhost")
            if (!isLoopback && liveUrl != null && pin.isNotEmpty()) {
                activeServerUrl = liveUrl
                renderPinAndQr(liveUrl, pin)
            } else {
                withContext(lifecycleDispatcher) { runCatching { dropServer.stop() } }
                if (dismissed.get()) return@launch
                qrContainer.visibility = View.GONE
                urlValueTv.text = "No LAN / Wi-Fi IP"
                pinValueTv.text = "— — — — — —"
                pinValueTv.setTextColor(AuraDesignSystem.TEXT_MUTED)
                statusBanner.update("Connect your TV to Wi-Fi or Ethernet, then reopen Wi-Fi Drop.", AuraDesignSystem.StatusTone.ERROR)
            }
        }
        return dialog
    }
}
