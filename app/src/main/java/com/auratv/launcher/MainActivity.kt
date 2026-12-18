package com.auratv.launcher

import com.auratv.launcher.service.BootCompletedReceiver
import com.auratv.launcher.service.HomeOverrideBridge

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import com.auratv.launcher.data.WeatherRepository
import com.auratv.launcher.media.AuraMediaBridge
import com.auratv.launcher.ui.TvDisplayMotion
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.content.ComponentCallbacks2
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.FrameMetrics
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import android.hardware.display.DisplayManager
import com.auratv.launcher.controller.LauncherLocaleClock
import com.auratv.launcher.data.AppRepository
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.DiagnosticsReportBuilder
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.data.UpdateRepository
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.model.LauncherProfile
import com.auratv.launcher.glass.CinematicScrimView
import com.auratv.launcher.glass.LiquidGlassEngine
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.glass.StackBlur
import com.auratv.launcher.glass.ThermalGuard
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.RemoteShortcutSlot
import com.auratv.launcher.model.SortMode
import com.auratv.launcher.ui.AppOptionsDialog
import com.auratv.launcher.ui.AuraDesignSystem
import com.auratv.launcher.ui.AuraDismissibleDialog
import com.auratv.launcher.ui.AuraSoundFeedback
import com.auratv.launcher.ui.AppTileAdapter
import com.auratv.launcher.ui.AudioWaveformView
import com.auratv.launcher.ui.BrandBannerFactory
import com.auratv.launcher.ui.FolderOverlayDialog
import com.auratv.launcher.ui.GlassLabDialog
import com.auratv.launcher.ui.OverscanGuideOverlayView
import com.auratv.launcher.ui.LocalDropDialog
import com.auratv.launcher.ui.ParentalPinDialog
import com.auratv.launcher.ui.ProfileSwitcherDialog
import com.auratv.launcher.ui.QuickSearchDialog
import com.auratv.launcher.ui.PrismIcons
import com.auratv.launcher.ui.RemoteShortcutsDialog
import com.auratv.launcher.ui.UpdateDialog
import com.auratv.launcher.ui.WeatherCityDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var store: PrefsStore
    private lateinit var repo: AppRepository
    private lateinit var weatherRepo: WeatherRepository
    private lateinit var updateRepo: UpdateRepository
    private var healthyResetRunnable: Runnable? = null
    private var activeAppCategory: AppCategory = AppCategory.ALL
    private lateinit var allAppsCategoryPill: LiquidGlassView
    private lateinit var allAppsCategoryLabel: TextView

    private lateinit var wpStack: FrameLayout
    private lateinit var wallpaperBack: ImageView
    private lateinit var wallpaperFront: ImageView
    private var showingFrontWp = true

    private lateinit var scrimView: CinematicScrimView
    private lateinit var nightDimView: View

    // Screen 1: Home Chrome
    private lateinit var mainChrome: FrameLayout
    private lateinit var topNavCapsule: LiquidGlassView
    private lateinit var topHomeTab: FrameLayout
    private lateinit var topHomeLabel: TextView
    private lateinit var topHomeBg: GradientDrawable
    private lateinit var topAppsPill: FrameLayout
    private lateinit var topAppsLabel: TextView
    private lateinit var topAppsBg: GradientDrawable
    private lateinit var topSearchBtn: FrameLayout
    private lateinit var topStatusCapsule: LiquidGlassView
    private lateinit var topProfilePill: FrameLayout
    private lateinit var topProfileLabel: TextView
    private lateinit var topWifiPill: FrameLayout
    private lateinit var topBtPill: FrameLayout
    private lateinit var topLabBtn: FrameLayout
    private lateinit var topGearBtn: FrameLayout
    private lateinit var statusLineTv: TextView
    private lateinit var topWifiIcon: ImageView
    private lateinit var dockFooterBox: LinearLayout
    private lateinit var dockFocusTitlePill: LiquidGlassView
    private lateinit var dockFocusDot: View
    private lateinit var dockFocusTitleTv: TextView
    private lateinit var dockFocusHintTv: TextView
    private lateinit var reorderBanner: LiquidGlassView
    private lateinit var dockContainer: LiquidGlassView
    private lateinit var dockClipHost: FrameLayout
    private lateinit var dockRv: RecyclerView
    private lateinit var dockPageIndicatorPill: LinearLayout
    private lateinit var dockAdapter: AppTileAdapter
    private lateinit var hudToastPill: LiquidGlassView
    private lateinit var hudToastGlyph: TextView
    private lateinit var hudToastMessage: TextView
    private lateinit var remoteKeyHintStrip: TextView

    // Screen 2: All Apps Grid
    private lateinit var allAppsOverlay: FrameLayout
    private lateinit var allAppsBackdrop: BlurredBackdropOverlayView
    private lateinit var allAppsHeader: LinearLayout
    private lateinit var allAppsFoldersScroll: HorizontalScrollView
    private lateinit var allAppsFoldersRow: LinearLayout
    private lateinit var allAppsGridHost: FrameLayout
    private lateinit var allAppsSortPill: LiquidGlassView
    private lateinit var allAppsSortIcon: ImageView
    private lateinit var allAppsSortLabel: TextView
    private lateinit var allAppsLabPill: LiquidGlassView
    private lateinit var allAppsLabLabel: TextView
    private lateinit var allAppsWifiPill: LiquidGlassView
    private lateinit var allAppsSettingsBtn: LiquidGlassView
    private lateinit var allAppsSettingsIcon: ImageView
    private lateinit var allAppsStatusTv: TextView
    private lateinit var allAppsWifiIcon: ImageView
    private lateinit var allAppsGrid: RecyclerView
    private lateinit var allAppsEmptyView: LiquidGlassView
    private lateinit var allAppsEmptyLabel: TextView
    private lateinit var allAppsEmptySubtitle: TextView
    private lateinit var allAppsEmptyResetBtn: FrameLayout
    private var lastDockPaginationCount: Int = -1
    private var lastDockPaginationPage: Int = -1
    private lateinit var allAppsAdapter: AppTileAdapter

    private var systemInsetLeft = 0
    private var systemInsetTop = 0
    private var systemInsetRight = 0
    private var systemInsetBottom = 0
    private var overscanPadX = 0
    private var overscanPadY = 0
    private lateinit var overscanGuideOverlay: OverscanGuideOverlayView

    // Screen 5: Ambient Idle Showcase
    private lateinit var idleOverlay: FrameLayout
    private lateinit var idleClockPill: LiquidGlassView
    private lateinit var idleClockTv: TextView
    private lateinit var idleDateTv: TextView
    private lateinit var idleMetaTv: TextView
    private lateinit var idleMusicPill: LiquidGlassView
    private lateinit var idleAlbumArt: ImageView
    private lateinit var idleTrackTv: TextView
    private lateinit var idleArtistTv: TextView
    private lateinit var idleWaveform: AudioWaveformView
    private lateinit var idleCaptionPill: LiquidGlassView
    private lateinit var idleAmbientCaption: TextView
    private lateinit var idleWakeHint: TextView

    private data class ResolvedShortcutInfo(
        val candidatePackages: Set<String>,
        val hasAmbiguousChooser: Boolean
    )

    private val shortcutResolutionCache = ConcurrentHashMap<String, ResolvedShortcutInfo>()

    @Volatile
    private var allApps: List<AppItem> = emptyList()
    private var hasLoadedInstalledApps: Boolean = false
    private var coldStartDockSnapshotItems: List<AppItem> = emptyList()
    private var currentVisibleApps: List<AppItem> = emptyList()
    private var currentAllAppsGridItems: List<AppItem> = emptyList()
    private var cachedPinnedSet: Set<String> = emptySet()
    private var focusedApp: AppItem? = null
    private var lastFocusedDockPosition: Int = 0
    private var lastFocusedViewBeforeDialog: WeakReference<View>? = null
    private var lastFocusedAllAppsPackage: String? = null
    private var showingAllAppsGrid = false
    private var isActivityResumed = false
    private var pendingAppsReload = false
    private var lastRenderedFoldersSig: List<Triple<String, String, Int>>? = null
    private var isIdleMode = false
    private var isDialogOpen = false
    private var isSafeModeSession = false

    private fun clearSafeModeSession() {
        if (isSafeModeSession) {
            isSafeModeSession = false
            CrashSafeGuard.markHealthy(this)
        }
    }
    private var activeDialog: Dialog? = null
    private var activeDialogIsLocalDrop: Boolean = false
    private var reorderingPackage: String? = null
    private var preReorderPinnedSnapshot: List<String>? = null
    private var workingReorderPinned: MutableList<String>? = null
    private var preReorderSortMode: SortMode? = null
    private var frameMetricsListener: Any? = null
    private var frameMetricsThread: android.os.HandlerThread? = null
    private var frameMetricsHandler: Handler? = null
    @Volatile
    private var consecutiveJankyFrames: Int = 0
    private var pendingHudToast: Triple<String, Boolean, Boolean>? = null
    private var reloadJob: Job? = null
    private var hasInitialFocus = false
    private val swallowedKeyCodes = HashSet<Int>()
    private var netLabel = "Wi-Fi"
    private var lastAppliedAccent = LiquidGlassEngine.accentColor
    private var packageReceiverRegistered = false
    private var timeReceiverRegistered = false
    private var networkCallbackRegistered = false

    private var kenBurnsAnimator: ValueAnimator? = null
    private var burnInStep = 0
    private var burnInOffsetX = 0f
    private var burnInOffsetY = 0f
    private var cachedTempC: Int? = null
    private var weatherJob: Job? = null
    private var mediaJob: Job? = null
    private var appOptionsThumbJob: Job? = null
    private var wallpaperLoadJob: Job? = null
    private var dockSnapshotSaveJob: Job? = null
    private lateinit var soundFeedback: AuraSoundFeedback
    private var displayListenerRegistered = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            handler.post {
                if (!isFinishing && !isDestroyed && isActivityResumed && ::store.isInitialized) {
                    val activityDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching { display?.displayId }.getOrNull()
                    } else {
                        @Suppress("DEPRECATION")
                        runCatching { windowManager.defaultDisplay?.displayId }.getOrNull()
                    }
                    if (activityDisplayId == null || activityDisplayId == displayId) {
                        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            runCatching { display }.getOrNull()
                        } else {
                            @Suppress("DEPRECATION")
                            runCatching { windowManager.defaultDisplay }.getOrNull()
                        }
                        TvDisplayMotion.syncDisplayRefreshRate(activeDisplay)
                        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
                    }
                }
            }
        }
    }

    private val thermalListener: (ThermalGuard.ThermalTier) -> Unit = {
        handler.post {
            if (!isFinishing && !isDestroyed) {
                LiquidGlassEngine.notifyThermalStateChanged(applicationContext)
                if (isIdleMode) {
                    if (ThermalGuard.shouldPauseAmbientMotion) {
                        stopKenBurns(animateReset = false)
                    } else if (isActivityResumed && kenBurnsAnimator?.isRunning != true) {
                        startKenBurns()
                    }
                }
            }
        }
    }
    private var currentAlbumArtBitmap: Bitmap? = null
    private var slideshowWallpaperId: Int? = null
    private var nextWallpaperCrossfadeDurationMs: Long = 400L

    private val handler = Handler(Looper.getMainLooper())
    private val localeClock = LauncherLocaleClock()
    private val hideHudToastRunnable = Runnable { dismissGlassHudToast() }
    private val dimRemoteHintRunnable = Runnable { dimRemoteKeyHintStrip() }

    private fun resolveIdleAmbientCaption(wallpaperId: Int, isCustom: Boolean): String {
        val note = if (::store.isInitialized) store.getLivingRoomNote().trim() else ""
        return if (note.isNotEmpty()) note else WallpaperGenerator.ambientCaptionFor(wallpaperId, isCustom)
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || !isActivityResumed) return
            updateClock()
            if (isIdleMode) {
                updateNightDim()
                updateNowPlaying()
                refreshWeatherAsync()
            }
            val nowMs = System.currentTimeMillis()
            val msToNextMinute = (60_000L - (nowMs % 60_000L)) + 80L
            val nextDelay = if (isIdleMode) minOf(msToNextMinute, 15_000L) else msToNextMinute
            handler.postDelayed(this, nextDelay)
        }
    }

    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (!isIdleMode || isSafeModeSession || !store.isSlideshowEnabled()) return
            val baseId = slideshowWallpaperId ?: LiquidGlassEngine.config.wallpaperId
            val nextId = if (baseId in 0 until WallpaperGenerator.CINEMA_WALLPAPER_COUNT) {
                (baseId + 1) % WallpaperGenerator.CINEMA_WALLPAPER_COUNT
            } else {
                0
            }
            slideshowWallpaperId = nextId
            nextWallpaperCrossfadeDurationMs = TvDisplayMotion.DUR_SLIDESHOW // 800ms = 40 frames @ 50fps
            val nextCfg = LiquidGlassEngine.config.copy(wallpaperId = nextId, customWallpaperUri = null)
            LiquidGlassEngine.applyConfigAsync(applicationContext, nextCfg)
            idleAmbientCaption.text = resolveIdleAmbientCaption(nextId, false)
            handler.postDelayed(this, 180_000L) // 3 minutes
        }
    }

    private val idleRunnable = Runnable {
        if (isActivityResumed && !isFinishing && !isDestroyed && store.isIdleDimEnabled() &&
            !showingAllAppsGrid && !isIdleMode && !isDialogOpen && reorderingPackage == null
        ) {
            enterIdleMode()
        }
    }

    private val burnInOrbitRunnable = object : Runnable {
        override fun run() {
            if (!isIdleMode) return
            burnInStep = (burnInStep + 1) % 8
            val angle = burnInStep * (2.0 * PI / 8.0)
            val dx = (cos(angle) * dpf(12f)).toFloat()
            val dy = (sin(angle) * dpf(12f)).toFloat()
            burnInOffsetX = dx
            burnInOffsetY = dy
            idleClockPill.animate().setStartDelay(0L).translationX(dx).translationY(dy)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_ORBIT)).setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction { idleClockPill.refreshBackdropPosition() }.start()
            idleMusicPill.animate().setStartDelay(0L).translationX(-dx).translationY(dy)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_ORBIT)).setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction { idleMusicPill.refreshBackdropPosition() }.start()
            idleCaptionPill.animate().setStartDelay(0L).translationX(-dx).translationY(dy)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_ORBIT)).setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction { idleCaptionPill.refreshBackdropPosition() }.start()
            handler.postDelayed(this, 60_000L)
        }
    }

    private val hideWakeHintRunnable = Runnable {
        if (isIdleMode) {
            idleWakeHint.animate().cancel()
            idleWakeHint.animate().setStartDelay(0L).alpha(0f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    if (isIdleMode) idleWakeHint.visibility = View.GONE
                }.start()
        }
    }

    private val debouncedReloadRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            reloadApps()
        }
    }

    private val wallpaperPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val uriStr = uri.toString()
            wallpaperLoadJob?.cancel()
            wallpaperLoadJob = lifecycleScope.launch {
                val currentJob = coroutineContext[Job]
                var decoded: Bitmap? = null
                var handedOff = false
                try {
                    withContext(Dispatchers.IO) {
                        decoded = WallpaperGenerator.loadCustomWallpaper(applicationContext, uriStr)
                    }
                    if (isFinishing || isDestroyed) {
                        return@launch
                    }
                    val bmp = decoded
                    if (bmp != null) {
                        clearSafeModeSession()
                        val updated = store.loadGlassConfig().copy(customWallpaperUri = uriStr)
                        store.saveGlassConfig(updated)
                        handedOff = true
                        LiquidGlassEngine.applyConfigAsync(applicationContext, updated, preloadedCustomBitmap = bmp)
                        applyLayoutConfig(updated)
                        showGlassHudToast("Custom wallpaper applied", isError = false, isSuccess = true)
                    } else {
                        showGlassHudToast("Unable to load selected wallpaper", isError = true, isSuccess = false)
                    }
                } finally {
                    if (wallpaperLoadJob === currentJob) {
                        wallpaperLoadJob = null
                    }
                    if (!handedOff) {
                        decoded?.let { if (!it.isRecycled) runCatching { it.recycle() } }
                    }
                }
            }
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            if (replacing && (action == Intent.ACTION_PACKAGE_REMOVED || action == Intent.ACTION_PACKAGE_ADDED)) {
                return
            }
            val pkg = intent.data?.schemeSpecificPart
            repo.evictPackage(pkg)
            BrandBannerFactory.evictBanner(pkg)
            if (!isActivityResumed) {
                pendingAppsReload = true
                return
            }
            handler.removeCallbacks(debouncedReloadRunnable)
            handler.postDelayed(debouncedReloadRunnable, 300L)
        }
    }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isFinishing || isDestroyed) return
            localeClock.invalidateTimeFormatCache()
            updateClock()
            if (isIdleMode) {
                updateNightDim()
            }
            if (isActivityResumed) {
                handler.removeCallbacks(clockRunnable)
                val nowMs = System.currentTimeMillis()
                val msToNextMinute = (60_000L - (nowMs % 60_000L)) + 80L
                val nextDelay = if (isIdleMode) minOf(msToNextMinute, 15_000L) else msToNextMinute
                handler.postDelayed(clockRunnable, nextDelay)
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                updateNetworkStatus()
                weatherRepo.resetRetryBackoff()
                if (isActivityResumed) {
                    refreshWeatherAsync()
                }
            }
        }
        override fun onLost(network: Network) = runOnUiThread {
            if (!isFinishing && !isDestroyed) updateNetworkStatus(lostNetwork = network)
        }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                val wasOffline = netLabel == "Offline"
                updateNetworkStatus(providedCaps = caps)
                if (wasOffline && netLabel != "Offline") {
                    weatherRepo.resetRetryBackoff()
                    if (isActivityResumed) {
                        refreshWeatherAsync()
                    }
                }
            }
        }
    }

    private val wallpaperListener: (Bitmap?) -> Unit = { bmp ->
        runOnUiThread {
            if (!isFinishing && !isDestroyed && isActivityResumed && bmp != null && !bmp.isRecycled &&
                ::wallpaperFront.isInitialized && ::wallpaperBack.isInitialized
            ) {
                if (::allAppsBackdrop.isInitialized) allAppsBackdrop.invalidate()
                crossfadeWallpaper(bmp)
            }
        }
    }

    private val engineListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                if (::allAppsBackdrop.isInitialized) allAppsBackdrop.invalidate()
                if (::dockClipHost.isInitialized) dockClipHost.invalidateOutline()
                val liveCfg = LiquidGlassEngine.config
                if (::scrimView.isInitialized) {
                    scrimView.oneLineZenMode = liveCfg.oneLineMode
                }
                if (::idleAmbientCaption.isInitialized && slideshowWallpaperId == null) {
                    idleAmbientCaption.text = resolveIdleAmbientCaption(
                        liveCfg.wallpaperId,
                        !liveCfg.customWallpaperUri.isNullOrBlank()
                    )
                }
                val newAccent = LiquidGlassEngine.accentColor
                if (newAccent != lastAppliedAccent) {
                    lastAppliedAccent = newAccent
                    if (::dockAdapter.isInitialized) dockAdapter.refreshAccentColors()
                    if (::allAppsAdapter.isInitialized) allAppsAdapter.refreshAccentColors()
                    if (::dockRv.isInitialized && ::dockContainer.isInitialized) {
                        updateDockFloorGlow()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val safeModeTriggered = CrashSafeGuard.install(this)
        store = PrefsStore(this)
        repo = AppRepository(this, store)
        weatherRepo = WeatherRepository(store)
        updateRepo = UpdateRepository(this, store)
        activeAppCategory = store.loadLastAppCategory()
        if (safeModeTriggered) {
            isSafeModeSession = true
            showGlassHudToast(
                "Safe Mode active — recovered from repeated startup crashes",
                isError = true,
                isSuccess = false
            )
        }
        cachedTempC = weatherRepo.getCachedTempC()
        cachedPinnedSet = store.loadPinned().toSet()

        TvDisplayMotion.reduceMotionPreference = store.isReduceMotionEnabled()
        configureEdgeToEdge()
        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
        lifecycleScope.launch(Dispatchers.IO) {
            BootCompletedReceiver.markAutoLaunchedForCurrentBoot(applicationContext)
        }
        ThermalGuard.register(this, this)
        ThermalGuard.addListener(thermalListener)
        soundFeedback = AuraSoundFeedback(this).apply {
            mode = store.getUiSoundMode()
        }
        soundFeedback.prepareAsync(lifecycleScope)
        buildUi()
        applyOverscanPadding(store.getOverscanInsetPercent())
        pendingHudToast?.let { (msg, isErr, isOk) ->
            pendingHudToast = null
            showGlassHudToast(msg, isError = isErr, isSuccess = isOk)
        }

        // Frame-0 Cold-Start Dock Snapshot hydration while PackageManager scans on Dispatchers.IO
        val coldSnapshot = store.loadDockSnapshot()
        if (coldSnapshot.isNotEmpty()) {
            val activeProfile = store.getActiveProfile()
            val hiddenSet = store.loadHidden()
            val lockedSet = if (activeProfile.isKidsSafe) store.loadLockedPackages() else emptySet()
            val showHidden = store.isShowHidden() && !activeProfile.isKidsSafe
            val hydratedDock = coldSnapshot
                .map { it.toAppItem() }
                .filterNot { item ->
                    isAppBlockedForCurrentVisibility(item, hiddenSet, lockedSet, showHidden, activeProfile.isKidsSafe)
                }
                .take(store.getDockCapacity())
            if (hydratedDock.isNotEmpty()) {
                coldStartDockSnapshotItems = hydratedDock
                dockAdapter.submitList(hydratedDock, cachedPinnedSet, hiddenSet)
                updateDockPaginationIndicator(hydratedDock.size, 0)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (reorderingPackage != null) {
                    exitReorderMode()
                    return
                }
                if (isIdleMode) {
                    wakeFromIdle()
                    return
                }
                if (showingAllAppsGrid) {
                    toggleAllAppsGrid(false)
                    return
                }
                if (::dockRv.isInitialized && !dockRv.hasFocus()) {
                    focusLastDockTile()
                }
            }
        })

        val initialConfig = if (safeModeTriggered) CrashSafeGuard.safeModeConfig() else store.loadGlassConfig()
        LiquidGlassEngine.addWallpaperListener(wallpaperListener)
        LiquidGlassEngine.addListener(engineListener)
        LiquidGlassEngine.displayWallpaper?.takeIf { !it.isRecycled }?.let { bmp ->
            wallpaperFront.setImageBitmap(bmp)
            wallpaperFront.alpha = 1f
            wallpaperBack.alpha = 0f
            showingFrontWp = true
        }
        LiquidGlassEngine.applyConfigAsync(this, initialConfig)
        applyLayoutConfig(initialConfig)

        registerReceivers()
        runCatching {
            (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?.registerDisplayListener(displayListener, handler)
            displayListenerRegistered = true
        }
        updateProfileBadge()
        updateNetworkStatus()
        updateClock()
        refreshWeatherAsync()
        updateCategoryPillLabel()
        updateSortPillLabel()
        reloadApps()
        resetIdleTimer()
        if (!safeModeTriggered) {
            healthyResetRunnable = CrashSafeGuard.scheduleHealthyReset(this, handler)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
        applyOverscanPadding(store.getOverscanInsetPercent(), forceResize = true)
    }

    private fun configureEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        applyImmersiveFullscreen()
    }

    private fun applyImmersiveFullscreen() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
            updateClock()
        }
    }

    private fun updateDockAndGridDimensions() {
        val usableW = (resources.displayMetrics.widthPixels - systemInsetLeft - systemInsetRight - overscanPadX * 2).coerceAtLeast(dp(320))
        val dockAvailW = (usableW - dp(56) - dp(28)).coerceAtLeast(dp(240))
        val dockTileMarginH = dp(12)
        val dockTileW = ((dockAvailW / 6f) - dockTileMarginH).toInt().coerceAtLeast(dp(80))
        val dockTileH = (dockTileW * 9f / 16f).toInt().coerceAtLeast(dp(58))
        dockAdapter.setTileDimensions(dockTileW, dockTileH, 6)
        dockRv.layoutParams?.let { lp ->
            val targetH = dockTileH + dp(36)
            if (lp.height != targetH) {
                lp.height = targetH
                dockRv.layoutParams = lp
            }
        }

        val newSpan = computeGridSpanCount()
        val lm = allAppsGrid.layoutManager as? GridLayoutManager
        if (lm != null && lm.spanCount != newSpan) {
            lm.spanCount = newSpan
        }
        val gridAvailW = (usableW - dp(96)).coerceAtLeast(dp(240))
        val gridTileMarginH = dp(18)
        val gridTileW = ((gridAvailW / newSpan) - gridTileMarginH).coerceAtLeast(dp(96))
        val gridTileH = (gridTileW * 9f / 16f).toInt().coerceAtLeast(dp(68))
        allAppsAdapter.setTileDimensions(gridTileW, gridTileH, newSpan)

    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        swallowedKeyCodes.clear()
        if (reorderingPackage != null) exitReorderMode()
        dismissActiveDialog()
        if (isIdleMode) wakeFromIdle()
        if (showingAllAppsGrid) toggleAllAppsGrid(false)
        val curFocus = currentFocus
        if (!isIdleMode && !showingAllAppsGrid && (curFocus == null || !curFocus.isShown)) {
            dockRv.post {
                if (!isFinishing && !isDestroyed && !isDialogOpen && !isIdleMode && !showingAllAppsGrid) {
                    val postedFocus = currentFocus
                    if (postedFocus == null || !postedFocus.isShown) {
                        focusActiveMainContent()
                    }
                }
            }
        }
        resetIdleTimer()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        applyImmersiveFullscreen()
        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
        if (!isIdleMode && slideshowWallpaperId == null) {
            val expectedCfg = if (isSafeModeSession) CrashSafeGuard.safeModeConfig() else store.loadGlassConfig()
            val liveCfg = LiquidGlassEngine.config
            if (expectedCfg.wallpaperId != liveCfg.wallpaperId ||
                expectedCfg.customWallpaperUri != liveCfg.customWallpaperUri
            ) {
                LiquidGlassEngine.applyConfigAsync(applicationContext, expectedCfg)
            }
        }
        val activeWpView = if (showingFrontWp) wallpaperFront else wallpaperBack
        val inactiveWpView = if (showingFrontWp) wallpaperBack else wallpaperFront
        val activeWpBmp = (activeWpView.drawable as? BitmapDrawable)?.bitmap
        val latestEngineWp = LiquidGlassEngine.displayWallpaper?.takeIf { !it.isRecycled }
        val needsWallpaperSync = activeWpBmp == null || activeWpBmp.isRecycled ||
            (latestEngineWp != null && activeWpBmp !== latestEngineWp)
        if (needsWallpaperSync) {
            activeWpView.animate().cancel()
            inactiveWpView.animate().cancel()
            inactiveWpView.setImageDrawable(null)
            inactiveWpView.alpha = 0f
            activeWpView.setImageDrawable(null)
            latestEngineWp?.let { wp ->
                activeWpView.setImageBitmap(wp)
                activeWpView.alpha = 1f
                activeWpView.bringToFront()
            }
            if (::allAppsBackdrop.isInitialized) allAppsBackdrop.invalidate()
        }
        if (isIdleMode) wakeFromIdle()
        localeClock.invalidateTimeFormatCache()
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
        updateNetworkStatus()
        refreshWeatherAsync()
        if (pendingAppsReload) {
            pendingAppsReload = false
            reloadApps()
        } else if (store.getSortMode() == SortMode.RECENT && allApps.isNotEmpty()) {
            renderApps()
        }
        val curFocus = currentFocus
        if (!isDialogOpen && !isIdleMode && reorderingPackage == null && (curFocus == null || !curFocus.isShown)) {
            val host = if (showingAllAppsGrid) allAppsGrid else dockRv
            host.post {
                val postedFocus = currentFocus
                if (!isFinishing && !isDestroyed && !isDialogOpen && !isIdleMode &&
                    reorderingPackage == null && (postedFocus == null || !postedFocus.isShown)
                ) {
                    focusActiveMainContent()
                }
            }
        }
        attachFrameMetricsListener()
        updateRemoteKeyHintStrip(wake = true)
        resetIdleTimer()
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        detachFrameMetricsListener()
        swallowedKeyCodes.clear()
        if (reorderingPackage != null) exitReorderMode(commit = false)
        handler.removeCallbacks(clockRunnable)
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(burnInOrbitRunnable)
        handler.removeCallbacks(hideWakeHintRunnable)
        handler.removeCallbacks(slideshowRunnable)
        handler.removeCallbacks(hideHudToastRunnable)
        handler.removeCallbacks(dimRemoteHintRunnable)
        if (::dockFocusTitlePill.isInitialized) {
            dockFocusTitlePill.animate().cancel()
            if (dockFocusTitlePill.visibility == View.VISIBLE) {
                dockFocusTitlePill.alpha = 1f
            }
        }
        if (::hudToastPill.isInitialized) {
            hudToastPill.animate().cancel()
            hudToastPill.visibility = View.GONE
            hudToastPill.alpha = 0f
        }
        if (::remoteKeyHintStrip.isInitialized) {
            remoteKeyHintStrip.animate().cancel()
        }
        mediaJob?.cancel()
        mediaJob = null
        appOptionsThumbJob?.cancel()
        appOptionsThumbJob = null
        if (activeDialogIsLocalDrop) {
            dismissActiveDialog()
        }
        if (activeDialog == null) isDialogOpen = false
        wallpaperFront.animate().cancel()
        wallpaperBack.animate().cancel()
        val activeWpView = if (showingFrontWp) wallpaperFront else wallpaperBack
        val inactiveWpView = if (showingFrontWp) wallpaperBack else wallpaperFront
        if (activeWpView.drawable != null) activeWpView.alpha = 1f
        inactiveWpView.setImageDrawable(null)
        inactiveWpView.alpha = 0f
        stopKenBurns(animateReset = false)
        idleWaveform.setAnimating(false)
        allAppsOverlay.animate().cancel()
        allAppsOverlay.scaleX = 1f
        allAppsOverlay.scaleY = 1f
        if (!showingAllAppsGrid) {
            allAppsOverlay.alpha = 0f
            allAppsOverlay.visibility = View.GONE
        } else {
            allAppsOverlay.alpha = 1f
        }
        idleOverlay.animate().cancel()
        idleClockPill.animate().cancel()
        idleMusicPill.animate().cancel()
        idleCaptionPill.animate().cancel()
        idleWakeHint.animate().cancel()
        mainChrome.animate().cancel()
        scrimView.animate().cancel()
        nightDimView.animate().cancel()
        if (!isIdleMode) {
            if (currentAlbumArtBitmap != null) {
                idleAlbumArt.scaleType = ImageView.ScaleType.CENTER
                idleAlbumArt.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.MUSIC, Color.WHITE, dp(22)))
                currentAlbumArtBitmap = null
            }
            idleOverlay.alpha = 0f
            idleOverlay.visibility = View.GONE
            idleWakeHint.alpha = 0f
            idleWakeHint.visibility = View.GONE
            nightDimView.alpha = 0f
            nightDimView.visibility = View.GONE
            mainChrome.visibility = View.VISIBLE
            mainChrome.alpha = 1f
            mainChrome.scaleX = 1f
            mainChrome.scaleY = 1f
            scrimView.alpha = 1f
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ThermalGuard.reportMemoryPressure(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            StackBlur.clearScratch()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            if (::repo.isInitialized) {
                repo.clearCache()
            }
            BrandBannerFactory.clearCache()
            if (::dockRv.isInitialized) dockRv.recycledViewPool.clear()
            if (::allAppsGrid.isInitialized) allAppsGrid.recycledViewPool.clear()
        }
    }

    override fun onDestroy() {
        reloadJob?.cancel()
        reloadJob = null
        weatherJob?.cancel()
        weatherJob = null
        mediaJob?.cancel()
        mediaJob = null
        appOptionsThumbJob?.cancel()
        appOptionsThumbJob = null
        wallpaperLoadJob?.cancel()
        wallpaperLoadJob = null
        dockSnapshotSaveJob?.cancel()
        dockSnapshotSaveJob = null
        detachFrameMetricsListener()
        dismissActiveDialog()
        stopKenBurns(animateReset = false)
        if (::idleWaveform.isInitialized) idleWaveform.setAnimating(false)
        if (::soundFeedback.isInitialized) soundFeedback.release()
        handler.removeCallbacksAndMessages(null)
        if (::topNavCapsule.isInitialized) topNavCapsule.removeCallbacks(reconcileTopBarRunnable)
        if (::wpStack.isInitialized) wpStack.animate().cancel()
        if (::wallpaperFront.isInitialized) {
            wallpaperFront.animate().cancel()
            wallpaperFront.setImageDrawable(null)
        }
        if (::wallpaperBack.isInitialized) {
            wallpaperBack.animate().cancel()
            wallpaperBack.setImageDrawable(null)
        }
        if (::idleAlbumArt.isInitialized) idleAlbumArt.setImageDrawable(null)
        currentAlbumArtBitmap = null
        if (::mainChrome.isInitialized) mainChrome.animate().cancel()
        if (::scrimView.isInitialized) scrimView.animate().cancel()
        if (::nightDimView.isInitialized) nightDimView.animate().cancel()
        if (::allAppsOverlay.isInitialized) allAppsOverlay.animate().cancel()
        if (::idleOverlay.isInitialized) idleOverlay.animate().cancel()
        if (::idleClockPill.isInitialized) idleClockPill.animate().cancel()
        if (::idleMusicPill.isInitialized) idleMusicPill.animate().cancel()
        if (::idleCaptionPill.isInitialized) idleCaptionPill.animate().cancel()
        if (::idleWakeHint.isInitialized) idleWakeHint.animate().cancel()
        if (::dockFocusTitlePill.isInitialized) dockFocusTitlePill.animate().cancel()
        if (::hudToastPill.isInitialized) hudToastPill.animate().cancel()
        if (::remoteKeyHintStrip.isInitialized) remoteKeyHintStrip.animate().cancel()
        frameMetricsThread?.quitSafely()
        frameMetricsThread = null
        frameMetricsHandler = null
        if (::dockRv.isInitialized) dockRv.adapter = null
        if (::allAppsGrid.isInitialized) allAppsGrid.adapter = null
        if (::repo.isInitialized) repo.clearCache()
        LiquidGlassEngine.removeWallpaperListener(wallpaperListener)
        healthyResetRunnable?.let { handler.removeCallbacks(it) }
        healthyResetRunnable = null
        LiquidGlassEngine.removeListener(engineListener)
        ThermalGuard.removeListener(thermalListener)
        ThermalGuard.unregister(this)
        if (displayListenerRegistered) {
            runCatching {
                (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                    ?.unregisterDisplayListener(displayListener)
            }
            displayListenerRegistered = false
        }
        if (packageReceiverRegistered) {
            runCatching { unregisterReceiver(packageReceiver) }
            packageReceiverRegistered = false
        }
        if (timeReceiverRegistered) {
            runCatching { unregisterReceiver(timeReceiver) }
            timeReceiverRegistered = false
        }
        if (networkCallbackRegistered) {
            runCatching {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!isIdleMode) resetIdleTimer()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isPassthroughSystemKey = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_SLEEP,
            KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_RECORD,
            KeyEvent.KEYCODE_TV_INPUT,
            KeyEvent.KEYCODE_TV,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_SEARCH -> true
            else -> false
        }
        if (isPassthroughSystemKey) {
            if (isIdleMode && event.action == KeyEvent.ACTION_DOWN) {
                wakeFromIdle()
            }
            return super.dispatchKeyEvent(event)
        }

        if (swallowedKeyCodes.contains(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                swallowedKeyCodes.remove(event.keyCode)
            } else {
                if (event.action == KeyEvent.ACTION_UP) swallowedKeyCodes.remove(event.keyCode)
                return true
            }
        }

        // Handle active Dock "Move Position" reorder mode with D-Pad Left / Right / OK / Back
        val reorderPkg = reorderingPackage
        if (reorderPkg != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        movePinnedPosition(reorderPkg, -1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        movePinnedPosition(reorderPkg, 1)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        swallowedKeyCodes.add(event.keyCode)
                        exitReorderMode(commit = true)
                        return true
                    }
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_ESCAPE -> {
                        swallowedKeyCodes.add(event.keyCode)
                        exitReorderMode(commit = false)
                        return true
                    }
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (isIdleMode) {
                swallowedKeyCodes.add(event.keyCode)
                wakeFromIdle()
                return true
            }
            if (event.repeatCount == 0 && ::soundFeedback.isInitialized) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> soundFeedback.playFocusMove(currentFocus)
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> soundFeedback.playConfirm(currentFocus)
                }
            }
            if (!isDialogOpen) wakeRemoteKeyHintStrip()
            resetIdleTimer()
        }

        val handled = super.dispatchKeyEvent(event)
        if (!handled && !isDialogOpen && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val shortcutSlot = RemoteShortcutSlot.fromKeyCode(event.keyCode)
            if (shortcutSlot != null) {
                val wasIdle = isIdleMode
                if (executeRemoteShortcut(store.getRemoteShortcut(shortcutSlot))) {
                    if (!wasIdle && isIdleMode) {
                        swallowedKeyCodes.add(event.keyCode)
                    }
                    return true
                }
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_SETTINGS -> {
                    openSystemSettings()
                    return true
                }
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_HELP -> {
                    openGlassLab()
                    return true
                }
                KeyEvent.KEYCODE_INFO -> {
                    val target = focusedApp
                    val appAreaFocused = if (showingAllAppsGrid) allAppsGrid.hasFocus() else dockRv.hasFocus()
                    if (target != null && appAreaFocused) {
                        showAppOptions(target)
                    } else {
                        openGlassLab()
                    }
                    return true
                }
            }
        }
        return handled
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpf(v: Float): Float = v * resources.displayMetrics.density

    private fun computeGridSpanCount(): Int {
        val wDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return when {
            wDp >= 820f -> 5
            wDp >= 640f -> 4
            else -> 3
        }
    }

    private fun updateClock() {
        val formatted = localeClock.formatNow(this)
        val formattedTime = formatted.timeText
        val tempLabel = weatherRepo.formatTempC(cachedTempC)
        statusLineTv.text = if (tempLabel != null) "$formattedTime  ·  $tempLabel" else formattedTime
        allAppsStatusTv.text = if (tempLabel != null) {
            "$formattedTime  ·  $tempLabel  ·  $netLabel"
        } else {
            "$formattedTime  ·  $netLabel"
        }
        idleClockTv.text = formattedTime
        idleDateTv.text = formatted.dateText
        when {
            tempLabel != null -> {
                idleMetaTv.text = tempLabel
                idleMetaTv.visibility = View.VISIBLE
            }
            netLabel != "Offline" -> {
                idleMetaTv.text = netLabel
                idleMetaTv.visibility = View.VISIBLE
            }
            else -> {
                idleMetaTv.visibility = View.GONE
            }
        }
    }

    private fun refreshWeatherAsync(force: Boolean = false) {
        if (force) {
            weatherJob?.cancel()
            weatherRepo.resetRetryBackoff()
        } else if (weatherJob?.isActive == true) {
            return
        }
        weatherJob = lifecycleScope.launch {
            val fresh = weatherRepo.refreshIfNeeded(applicationContext, force = force)
            if (!isFinishing && !isDestroyed && (force || fresh != cachedTempC)) {
                cachedTempC = fresh
                updateClock()
            }
        }
    }

    private fun updateCategoryPillLabel() {
        if (::allAppsCategoryLabel.isInitialized) {
            allAppsCategoryLabel.text = "Filter: ${activeAppCategory.label}"
        }
    }

    private fun updateSortPillLabel() {
        allAppsSortLabel.text = "Sort: ${store.getSortMode().label}"
    }

    private fun crossfadeWallpaper(bmp: Bitmap) {
        if (bmp.isRecycled) return
        val incoming = if (showingFrontWp) wallpaperBack else wallpaperFront
        val outgoing = if (showingFrontWp) wallpaperFront else wallpaperBack
        if ((outgoing.drawable as? BitmapDrawable)?.bitmap === bmp) {
            outgoing.animate().cancel()
            incoming.animate().cancel()
            outgoing.alpha = 1f
            incoming.setImageDrawable(null)
            incoming.alpha = 0f
            nextWallpaperCrossfadeDurationMs = 400L
            return
        }
        incoming.animate().cancel()
        outgoing.animate().cancel()
        val durationMs = TvDisplayMotion.effectiveDuration(nextWallpaperCrossfadeDurationMs)
        nextWallpaperCrossfadeDurationMs = 400L
        if (!isActivityResumed || durationMs == 0L) {
            incoming.setImageBitmap(bmp)
            incoming.alpha = 1f
            incoming.bringToFront()
            outgoing.setImageDrawable(null)
            outgoing.alpha = 0f
            showingFrontWp = !showingFrontWp
            return
        }
        incoming.setImageDrawable(null)
        val outgoingBmp = (outgoing.drawable as? BitmapDrawable)?.bitmap
        if (outgoingBmp != null && outgoingBmp.isRecycled) {
            outgoing.setImageDrawable(null)
            outgoing.alpha = 0f
        } else if (outgoing.drawable != null) {
            outgoing.alpha = 1f
        }
        incoming.setImageBitmap(bmp)
        incoming.alpha = 0f
        incoming.bringToFront()
        val expectedShowingFront = !showingFrontWp
        showingFrontWp = expectedShowingFront
        incoming.animate().alpha(1f).setDuration(durationMs).withEndAction {
            if (!isFinishing && !isDestroyed && showingFrontWp == expectedShowingFront) {
                incoming.alpha = 1f
                outgoing.setImageDrawable(null)
                outgoing.alpha = 0f
            }
        }.start()
    }

    private fun applyLayoutConfig(cfg: GlassConfig) {
        scrimView.oneLineZenMode = cfg.oneLineMode
        topAppsPill.visibility = View.VISIBLE

        val wpCaption = resolveIdleAmbientCaption(cfg.wallpaperId, !cfg.customWallpaperUri.isNullOrBlank())
        idleAmbientCaption.text = wpCaption

        val focusMissing = currentFocus == null || currentFocus?.isShown != true
        if (focusMissing && !showingAllAppsGrid && !isIdleMode && !isDialogOpen) {
            dockRv.post {
                if (!isFinishing && !isDestroyed && !showingAllAppsGrid && !isIdleMode && !isDialogOpen) {
                    focusLastDockTile()
                }
            }
        }
    }

    private fun buildUi() {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#06070A"))
            clipChildren = false
            clipToPadding = false
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Wallpaper Stack (animated with GPU Ken Burns in Screen 5 Idle Mode)
        wpStack = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        wallpaperBack = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        wallpaperFront = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        wpStack.addView(wallpaperBack)
        wpStack.addView(wallpaperFront)
        root.addView(wpStack)

        // Adaptive Cinematic Scrim (whisper-soft bottom edge in Zen Mode; left editorial in Billboard Hero Mode)
        scrimView = CinematicScrimView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        root.addView(scrimView)

        // Night Cinema Dim overlay (22:00–06:00, 18% warm dark tint in Idle Mode)
        nightDimView = View(this).apply {
            setBackgroundColor(Color.argb(46, 18, 12, 8))
            alpha = 0f
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        root.addView(nightDimView)

        // =========================================================================
        // SCREEN 1: LUXURY HOME THEATER HOME SCREEN (Dual Frosted Pills + In-Screen Hero + Dock)
        // =========================================================================
        mainChrome = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        fun createNavTabBg(active: Boolean, focused: Boolean): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(999f)
            updateNavTabBg(this, active, focused)
        }

        fun updateIconBtnBg(bg: GradientDrawable, focused: Boolean) {
            if (focused) {
                bg.setColor(Color.argb(175, 76, 61, 40))
                bg.setStroke(dpf(1.5f).toInt().coerceAtLeast(2), Color.parseColor("#F2D492"))
            } else {
                bg.setColor(Color.TRANSPARENT)
                bg.setStroke(0, Color.TRANSPARENT)
            }
        }

        fun createIconBtnBg(): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            updateIconBtnBg(this, false)
        }

        fun buildNavTab(label: String, isActiveTab: Boolean, onClick: () -> Unit): Triple<FrameLayout, TextView, GradientDrawable> {
            val bg = createNavTabBg(active = isActiveTab, focused = false)
            val tv = TextView(this).apply {
                text = label
                setTextColor(if (isActiveTab) Color.parseColor("#1A140B") else Color.parseColor("#D6CFC2"))
                textSize = 13.5f
                typeface = if (isActiveTab) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
                includeFontPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            }
            val pill = FrameLayout(this).apply {
                id = View.generateViewId()
                background = bg
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isSelected = isActiveTab
                contentDescription = if (isActiveTab) "$label tab" else "Open All Apps"
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = dp(4)
                }
                setOnFocusChangeListener { v, hasFocus ->
                    updateNavTabBg(bg, isActiveTab, hasFocus)
                    tv.setTextColor(
                        when {
                            isActiveTab -> Color.parseColor("#1A140B")
                            hasFocus -> Color.parseColor("#FFF4DC")
                            else -> Color.parseColor("#D6CFC2")
                        }
                    )
                    v.animate().cancel()
                    val scale = if (hasFocus) 1.06f else 1f
                    val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                    if (dur == 0L) {
                        v.scaleX = scale
                        v.scaleY = scale
                    } else {
                        v.animate()
                            .scaleX(scale)
                            .scaleY(scale)
                            .setDuration(dur)
                            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                            .start()
                    }
                }
                setOnClickListener { onClick() }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        focusHomeDownTarget()
                        true
                    } else false
                }
            }
            pill.addView(tv)
            return Triple(pill, tv, bg)
        }

        // --- TOP-CENTER FROSTED NAVIGATION PILL (Home | Apps | Search) ---
        topNavCapsule = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            elevation = dpf(20f)
            setPadding(dp(7), dp(5), dp(9), dp(5))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(50),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(22)
            }
        }
        val navInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val (homePill, homeTv, homeBg) = buildNavTab("Home", true) {
            focusActiveMainContent()
        }
        topHomeTab = homePill
        topHomeLabel = homeTv
        topHomeBg = homeBg

        val (appsPill, appsTv, appsBg) = buildNavTab("Apps", false) { toggleAllAppsGrid(true) }
        topAppsPill = appsPill
        topAppsLabel = appsTv
        topAppsBg = appsBg

        val navDivider = View(this).apply {
            setBackgroundColor(Color.argb(62, 232, 222, 204))
            layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(18)).apply {
                marginStart = dp(4)
                marginEnd = dp(6)
            }
        }

        val searchBtnBg = createIconBtnBg()
        topSearchBtn = FrameLayout(this).apply {
            id = View.generateViewId()
            background = searchBtnBg
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            contentDescription = "Search"
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            setOnFocusChangeListener { v, hasFocus ->
                updateIconBtnBg(searchBtnBg, hasFocus)
                v.animate().cancel()
                val scale = if (hasFocus) 1.09f else 1f
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                if (dur == 0L) {
                    v.scaleX = scale
                    v.scaleY = scale
                } else {
                    v.animate()
                        .scaleX(scale)
                        .scaleY(scale)
                        .setDuration(dur)
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                        .start()
                }
            }
            setOnClickListener { openTvSearch() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusHomeDownTarget()
                    true
                } else false
            }
        }
        topSearchBtn.addView(ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.SEARCH, AuraDesignSystem.TEXT_PRIMARY, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })

        navInner.addView(topHomeTab)
        navInner.addView(topAppsPill)
        navInner.addView(navDivider)
        navInner.addView(topSearchBtn)
        topNavCapsule.addView(navInner)

        // --- TOP-RIGHT FROSTED STATUS PILL (Clock | Profile | Wi-Fi | BT | Settings | Glass Lab) ---
        topStatusCapsule = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            elevation = dpf(20f)
            setPadding(dp(18), dp(5), dp(7), dp(5))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(50),
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(22)
                marginEnd = dp(28)
            }
        }
        val statusInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        statusLineTv = TextView(this).apply {
            text = ""
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(10)
            }
        }

        fun buildStatusIconBtn(desc: String, marginEndDp: Int, onClick: () -> Unit): FrameLayout {
            val iconBg = createIconBtnBg()
            return FrameLayout(this).apply {
                id = View.generateViewId()
                background = iconBg
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                contentDescription = desc
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = dp(marginEndDp)
                }
                setOnFocusChangeListener { v, hasFocus ->
                    updateIconBtnBg(iconBg, hasFocus)
                    v.animate().cancel()
                    val scale = if (hasFocus) 1.08f else 1f
                    val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                    if (dur == 0L) {
                        v.scaleX = scale
                        v.scaleY = scale
                    } else {
                        v.animate()
                            .scaleX(scale)
                            .scaleY(scale)
                            .setDuration(dur)
                            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                            .start()
                    }
                }
                setOnClickListener { onClick() }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        focusHomeDownTarget()
                        true
                    } else false
                }
            }
        }

        val profileBg = GradientDrawable().apply {
            cornerRadius = dpf(999f)
            setColor(Color.argb(38, 255, 255, 255))
            setStroke(dp(1).coerceAtLeast(1), Color.argb(72, 232, 222, 204))
        }
        topProfilePill = FrameLayout(this).apply {
            id = View.generateViewId()
            background = profileBg
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            contentDescription = "Switch Household Profile"
            setPadding(dp(12), dp(0), dp(12), dp(0))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(6)
            }
            setOnFocusChangeListener { v, hasFocus ->
                profileBg.setColor(if (hasFocus) Color.argb(205, 86, 68, 40) else Color.argb(38, 255, 255, 255))
                profileBg.setStroke(
                    if (hasFocus) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1),
                    if (hasFocus) Color.parseColor("#F5DFAD") else Color.argb(72, 232, 222, 204)
                )
                v.animate().cancel()
                val scale = if (hasFocus) 1.07f else 1f
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                if (dur == 0L) {
                    v.scaleX = scale
                    v.scaleY = scale
                } else {
                    v.animate().scaleX(scale).scaleY(scale).setDuration(dur)
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT).start()
                }
            }
            setOnClickListener { openProfileSwitcherDialog() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusHomeDownTarget()
                    true
                } else false
            }
        }
        val profileInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        profileInner.addView(ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.USER, AuraDesignSystem.ACCENT_GOLD_SOFT, dp(15)))
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) }
        })
        topProfileLabel = TextView(this).apply {
            text = LauncherProfile.DEFAULT_PROFILE_NAME
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(116)
            includeFontPadding = false
        }
        profileInner.addView(topProfileLabel)
        topProfilePill.addView(profileInner)
        AuraDesignSystem.applyRoleDelegate(topProfilePill, "android.widget.Button")

        topWifiPill = buildStatusIconBtn("Wi-Fi Settings", 5) { openWifiSettings() }
        topWifiIcon = ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.WIFI, AuraDesignSystem.TEXT_PRIMARY, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        topWifiPill.addView(topWifiIcon)

        topBtPill = buildStatusIconBtn("Bluetooth Settings", 5) { openBluetoothSettings() }
        topBtPill.addView(ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.BLUETOOTH, AuraDesignSystem.TEXT_PRIMARY, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })

        topGearBtn = buildStatusIconBtn("Android Settings", 5) { openSystemSettings() }
        topGearBtn.addView(ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.GEAR, AuraDesignSystem.TEXT_PRIMARY, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })

        topLabBtn = buildStatusIconBtn("Glass Lab", 0) { openGlassLab() }
        val labRingBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(120, 42, 34, 22))
            setStroke(dp(1).coerceAtLeast(1), Color.argb(175, 240, 212, 146))
        }
        topLabBtn.background = labRingBg
        topLabBtn.setOnFocusChangeListener { v, hasFocus ->
            labRingBg.setColor(if (hasFocus) Color.argb(215, 86, 68, 40) else Color.argb(120, 42, 34, 22))
            labRingBg.setStroke(
                if (hasFocus) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1),
                if (hasFocus) Color.parseColor("#FFF4DC") else Color.argb(175, 240, 212, 146)
            )
            v.animate().cancel()
            val scale = if (hasFocus) 1.08f else 1f
            val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
            if (dur == 0L) {
                v.scaleX = scale
                v.scaleY = scale
            } else {
                v.animate().scaleX(scale).scaleY(scale).setDuration(dur)
                    .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT).start()
            }
        }
        topLabBtn.addView(ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.PRISM, AuraDesignSystem.ACCENT_GOLD_SOFT, dp(19)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })

        // Deterministic left/right/up routing across both top pills
        topHomeTab.nextFocusLeftId = topHomeTab.id
        topHomeTab.nextFocusRightId = topAppsPill.id
        topHomeTab.nextFocusUpId = topHomeTab.id

        topAppsPill.nextFocusLeftId = topHomeTab.id
        topAppsPill.nextFocusRightId = topSearchBtn.id
        topAppsPill.nextFocusUpId = topAppsPill.id

        topSearchBtn.nextFocusLeftId = topAppsPill.id
        topSearchBtn.nextFocusUpId = topSearchBtn.id

        topProfilePill.nextFocusUpId = topProfilePill.id
        topWifiPill.nextFocusUpId = topWifiPill.id
        topBtPill.nextFocusUpId = topBtPill.id
        topGearBtn.nextFocusUpId = topGearBtn.id
        topLabBtn.nextFocusUpId = topLabBtn.id

        statusInner.addView(statusLineTv)
        statusInner.addView(topProfilePill)
        statusInner.addView(topWifiPill)
        statusInner.addView(topBtPill)
        statusInner.addView(topGearBtn)
        statusInner.addView(topLabBtn)
        topStatusCapsule.addView(statusInner)
        topNavCapsule.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleReconcileTopBarOverlap() }
        topStatusCapsule.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleReconcileTopBarOverlap() }
        updateTopStatusFocusChain()

        // --- BOTTOM FLOATING CURVED LIQUID GLASS DOCK (6 visible 16:9 glossy brand cards) ---
        dockFooterBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                marginStart = dp(28)
                marginEnd = dp(28)
                bottomMargin = dp(20)
            }
        }

        reorderBanner = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(20), dp(8), dp(20), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        }
        reorderBanner.addView(TextView(this).apply {
            text = "◀ ▶  Move Position  ·  OK Confirm  ·  Back Cancel"
            setTextColor(AuraDesignSystem.ACCENT_GOLD_SOFT)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_BOLD
        })
        dockFooterBox.addView(reorderBanner)

        // Floating tvOS-style Focused App Title Pill right above the spatial dock
        dockFocusTitlePill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            elevation = dpf(14f)
            visibility = View.INVISIBLE
            alpha = 0f
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPadding(dp(16), dp(7), dp(18), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        }
        val focusTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dockFocusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AuraDesignSystem.ACCENT_GOLD)
            }
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(9)
            }
        }
        dockFocusTitleTv = TextView(this).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = AuraDesignSystem.TYPE_BOLD
            maxLines = 1
            maxWidth = dp(320)
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        dockFocusHintTv = TextView(this).apply {
            text = "  ·  OK Open  ·  Hold Options"
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            textSize = 12.5f
            typeface = AuraDesignSystem.TYPE_REGULAR
            maxLines = 1
            includeFontPadding = false
        }
        focusTitleRow.addView(dockFocusDot)
        focusTitleRow.addView(dockFocusTitleTv)
        focusTitleRow.addView(dockFocusHintTv)
        dockFocusTitlePill.addView(focusTitleRow)
        dockFooterBox.addView(dockFocusTitlePill)

        val dockAvailW = (screenW - dp(56) - dp(28)).coerceAtLeast(dp(240))
        val dockTileMarginH = dp(12)
        val dockTileW = ((dockAvailW / 6f) - dockTileMarginH).toInt().coerceAtLeast(dp(80))
        val dockTileH = (dockTileW * 9f / 16f).toInt().coerceAtLeast(dp(58))

        dockContainer = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 28f
            enableFocusScale = false
            showTopSpecularGlint = true
            elevation = dpf(24f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        dockClipHost = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width <= 0 || view.height <= 0) return
                    val r = dpf(26f).coerceAtMost(min(view.width, view.height) * 0.5f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        dockAdapter = AppTileAdapter(
            repo = repo,
            scope = lifecycleScope,
            isDockMode = true,
            onLaunch = { launchApp(it) },
            onLongPress = { showAppOptions(it) },
            onFocused = { item, pos ->
                lastFocusedDockPosition = pos
                updateHeroForApp(item)
                updateDockPaginationIndicator(dockAdapter.itemCount, pos)
            },
            onFocusCleared = {
                dockRv.post {
                    if (!isFinishing && !isDestroyed) updateDockFloorGlow()
                }
            },
            onNavigateUpFromTop = {
                val dockCount = dockAdapter.itemCount
                val isRightHalf = dockCount > 1 && lastFocusedDockPosition >= (dockCount + 1) / 2
                if (isRightHalf && ::topProfilePill.isInitialized && topProfilePill.isShown) {
                    topProfilePill.requestFocus()
                } else {
                    topHomeTab.requestFocus()
                }
                true
            },
            onCardGlowReady = { item, _ ->
                if (focusedApp?.packageName == item.packageName) {
                    updateDockFloorGlow()
                }
            }
        )
        dockAdapter.setTileDimensions(dockTileW, dockTileH, 6)

        dockRv = RecyclerView(this).apply {
            layoutManager = CenteredDockLayoutManager(this@MainActivity).apply {
                isItemPrefetchEnabled = true
                initialPrefetchItemCount = 6
            }
            adapter = dockAdapter
            setItemViewCacheSize(10)
            clipChildren = false
            clipToPadding = false
            setPadding(dp(14), dp(18), dp(14), dp(18))
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(32))
            overScrollMode = View.OVER_SCROLL_NEVER
            setHasFixedSize(true)
            (itemAnimator as? SimpleItemAnimator)?.apply {
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
                supportsChangeAnimations = false
                moveDuration = dur
                addDuration = dur
                removeDuration = dur
            }
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    updateDockFloorGlow()
                }
            })
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dockTileH + dp(36)
            )
        }
        dockClipHost.addView(dockRv)
        dockContainer.addView(dockClipHost)
        dockFooterBox.addView(dockContainer)

        dockPageIndicatorPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = GradientDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(Color.argb(128, 16, 14, 12))
                setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_SUBTLE)
            }
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        }
        dockFooterBox.addView(dockPageIndicatorPill)

        mainChrome.addView(dockFooterBox)
        mainChrome.addView(topNavCapsule)
        mainChrome.addView(topStatusCapsule)
        mainChrome.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            scheduleReconcileTopBarOverlap()
        }
        reconcileTopBarOverlap()

        root.addView(mainChrome)

        // =========================================================================
        // SCREEN 2: ALL APPS GRID (Blurred Wallpaper Backdrop + 3 Header Pills + 5-Col Grid)
        // =========================================================================
        allAppsOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        allAppsBackdrop = BlurredBackdropOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsOverlay.addView(allAppsBackdrop)

        val allAppsContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // Dedicated elevated header container so scrolling grid cards never collide with header pills/title
        allAppsHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            elevation = dpf(16f)
            translationZ = dpf(16f)
            setPadding(dp(48), dp(32), dp(48), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Top-right floating capsule pills wrapped in HorizontalScrollView so compact 720p + overscan never clips
        val allTopBarScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            isFocusable = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val allTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Pill 1: Sort: Custom
        allAppsSortPill = LiquidGlassView(this).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.06f
            showTopSpecularGlint = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(16), dp(0), dp(16), dp(0))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(12)
            }
            setOnClickListener {
                val nextMode = store.getSortMode().next()
                store.setSortMode(nextMode)
                updateSortPillLabel()
                renderApps()
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusAllAppsDownFromHeader()
                    true
                } else false
            }
        }
        val sortInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsSortIcon = ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.SORT, AuraDesignSystem.TEXT_PRIMARY, dp(16)))
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) }
        }
        sortInner.addView(allAppsSortIcon)
        allAppsSortLabel = TextView(this).apply {
            text = "Sort: Custom"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        sortInner.addView(allAppsSortLabel)
        allAppsSortPill.addView(sortInner)

        // Pill 2: Glass Lab
        allAppsLabPill = LiquidGlassView(this).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.06f
            showTopSpecularGlint = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(18), dp(0), dp(18), dp(0))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(12)
            }
            setOnClickListener { openGlassLab() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusAllAppsDownFromHeader()
                    true
                } else false
            }
        }
        allAppsLabLabel = TextView(this).apply {
            text = "Glass Lab"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsLabPill.addView(allAppsLabLabel)

        // Pill 3: Focusable "9:53 PM · Wi-Fi" -> opens Android Wi-Fi Settings
        allAppsWifiPill = LiquidGlassView(this).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.05f
            focusLiftDp = 2f
            showTopSpecularGlint = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = "Wi-Fi Settings"
            setPadding(dp(16), dp(0), dp(16), dp(0))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(12)
            }
            setOnClickListener { openWifiSettings() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusAllAppsDownFromHeader()
                    true
                } else false
            }
        }
        val allStatusInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsStatusTv = TextView(this).apply {
            text = ""
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        }
        allStatusInner.addView(allAppsStatusTv)
        allAppsWifiIcon = ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.WIFI, AuraDesignSystem.TEXT_PRIMARY, dp(16)))
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        }
        allStatusInner.addView(allAppsWifiIcon)
        allAppsWifiPill.addView(allStatusInner)

        // Pill 4: Circular Android System Settings button
        allAppsSettingsBtn = LiquidGlassView(this).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.07f
            focusLiftDp = 2f
            showTopSpecularGlint = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            contentDescription = "Android Settings"
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { openSystemSettings() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusAllAppsDownFromHeader()
                    true
                } else false
            }
        }
        allAppsSettingsIcon = ImageView(this).apply {
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.GEAR, AuraDesignSystem.TEXT_PRIMARY, dp(18)))
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsSettingsBtn.addView(allAppsSettingsIcon)

        // Pill 0: Category Filter (All / Streaming / Games / Tools)
        allAppsCategoryPill = LiquidGlassView(this).apply {
            id = View.generateViewId()
            overrideCornerRadiusDp = 999f
            focusScale = 1.06f
            focusLiftDp = 2f
            showTopSpecularGlint = true
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            setPadding(dp(16), dp(0), dp(16), dp(0))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                marginEnd = dp(12)
            }
            setOnClickListener {
                val entries = AppCategory.entries
                activeAppCategory = entries[(activeAppCategory.ordinal + 1) % entries.size]
                store.saveLastAppCategory(activeAppCategory)
                updateCategoryPillLabel()
                renderApps(onAllAppsCommitted = {
                    if (::allAppsGrid.isInitialized) allAppsGrid.scrollToPosition(0)
                })
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusAllAppsDownFromHeader()
                    true
                } else false
            }
        }
        allAppsCategoryLabel = TextView(this).apply {
            text = "Filter: ${activeAppCategory.label}"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        allAppsCategoryPill.addView(allAppsCategoryLabel)

        allAppsSortPill.focusLiftDp = 2f
        allAppsLabPill.focusLiftDp = 2f
        allAppsCategoryPill.nextFocusLeftId = allAppsCategoryPill.id
        allAppsCategoryPill.nextFocusRightId = allAppsSortPill.id
        allAppsCategoryPill.nextFocusUpId = allAppsCategoryPill.id
        allAppsSortPill.nextFocusRightId = allAppsLabPill.id
        allAppsSortPill.nextFocusLeftId = allAppsCategoryPill.id
        allAppsSortPill.nextFocusUpId = allAppsSortPill.id
        allAppsLabPill.nextFocusLeftId = allAppsSortPill.id
        allAppsLabPill.nextFocusRightId = allAppsWifiPill.id
        allAppsLabPill.nextFocusUpId = allAppsLabPill.id
        allAppsWifiPill.nextFocusLeftId = allAppsLabPill.id
        allAppsWifiPill.nextFocusRightId = allAppsSettingsBtn.id
        allAppsWifiPill.nextFocusUpId = allAppsWifiPill.id
        allAppsSettingsBtn.nextFocusLeftId = allAppsWifiPill.id
        allAppsSettingsBtn.nextFocusRightId = allAppsSettingsBtn.id
        allAppsSettingsBtn.nextFocusUpId = allAppsSettingsBtn.id

        allTopBar.addView(allAppsCategoryPill)
        allTopBar.addView(allAppsSortPill)
        allTopBar.addView(allAppsLabPill)
        allTopBar.addView(allAppsWifiPill)
        allTopBar.addView(allAppsSettingsBtn)
        val headerPills = listOf(allAppsCategoryPill, allAppsSortPill, allAppsLabPill, allAppsWifiPill, allAppsSettingsBtn)
        headerPills.forEach { pill ->
            pill.setOnFocusChangeListener { v, hasFocus ->
                pill.isLuminousPill = hasFocus
                pill.invalidate()
                val fg = if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY
                when (pill) {
                    allAppsCategoryPill -> allAppsCategoryLabel.setTextColor(fg)
                    allAppsSortPill -> {
                        allAppsSortLabel.setTextColor(fg)
                        allAppsSortIcon.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.SORT, fg, dp(16)))
                    }
                    allAppsLabPill -> allAppsLabLabel.setTextColor(fg)
                    allAppsWifiPill -> {
                        allAppsStatusTv.setTextColor(fg)
                        allAppsWifiIcon.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.WIFI, fg, dp(16)))
                    }
                    allAppsSettingsBtn -> {
                        allAppsSettingsIcon.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.GEAR, fg, dp(18)))
                    }
                }
                if (hasFocus) {
                    val targetX = (v.left - dp(24)).coerceAtLeast(0)
                    allTopBarScroll.smoothScrollTo(targetX, 0)
                }
            }
        }
        allTopBarScroll.addView(allTopBar)
        allAppsHeader.addView(allTopBarScroll)

        // Left Bold "All Apps" title (30sp warm ivory)
        allAppsHeader.addView(TextView(this).apply {
            text = "All Apps"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(4)
            }
        })

        // v5.2.0 App Folders horizontal strip (collapsed when no visible folders)
        allAppsFoldersRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        allAppsFoldersScroll = HorizontalScrollView(this).apply {
            visibility = View.GONE
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            addView(allAppsFoldersRow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        allAppsHeader.addView(
            allAppsFoldersScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        allAppsContent.addView(allAppsHeader)

        // 5-Column Spacious Grid
        val gridSpan = computeGridSpanCount()
        val gridAvailW = (screenW - dp(96)).coerceAtLeast(dp(240))
        val gridTileMarginH = dp(18) // 9dp left + 9dp right = 18dp spacing
        val gridTileW = ((gridAvailW / gridSpan) - gridTileMarginH).coerceAtLeast(dp(96))
        val gridTileH = (gridTileW * 9f / 16f).toInt().coerceAtLeast(dp(68))

        allAppsAdapter = AppTileAdapter(
            repo = repo,
            scope = lifecycleScope,
            isDockMode = false,
            onLaunch = { launchApp(it) },
            onLongPress = { showAppOptions(it) },
            onFocused = { item, _ ->
                focusedApp = item
                lastFocusedAllAppsPackage = item.packageName
            },
            onNavigateUpFromTop = {
                if (::allAppsFoldersScroll.isInitialized &&
                    allAppsFoldersScroll.visibility == View.VISIBLE &&
                    allAppsFoldersRow.childCount > 0 &&
                    allAppsFoldersRow.getChildAt(0).requestFocus()
                ) {
                    true
                } else {
                    allAppsSortPill.requestFocus()
                    true
                }
            }
        )
        allAppsAdapter.setTileDimensions(gridTileW, gridTileH, gridSpan)

        allAppsGridHost = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
            elevation = dpf(0f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                marginStart = dp(36)
                marginEnd = dp(36)
            }
        }

        allAppsGrid = RecyclerView(this).apply {
            layoutManager = SmoothTvGridLayoutManager(this@MainActivity, gridSpan).apply {
                isItemPrefetchEnabled = true
                initialPrefetchItemCount = gridSpan * 2
            }
            adapter = allAppsAdapter
            setHasFixedSize(true)
            setItemViewCacheSize(8)
            clipChildren = false
            clipToPadding = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(20))
            setPadding(dp(12), dp(18), dp(12), dp(32))
            overScrollMode = View.OVER_SCROLL_NEVER
            (itemAnimator as? SimpleItemAnimator)?.apply {
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
                supportsChangeAnimations = false
                moveDuration = dur
                addDuration = dur
                removeDuration = dur
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        allAppsGridHost.addView(allAppsGrid)

        allAppsEmptyView = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 24f
            enableFocusScale = false
            showTopSpecularGlint = true
            visibility = View.GONE
            setPadding(dp(34), dp(24), dp(34), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        val emptyCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        allAppsEmptyLabel = TextView(this).apply {
            text = "No apps in this category"
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 17f
            typeface = AuraDesignSystem.TYPE_BOLD
            gravity = Gravity.CENTER
        }
        emptyCol.addView(allAppsEmptyLabel)
        allAppsEmptySubtitle = TextView(this).apply {
            text = "Choose Filter above to switch categories or view All apps."
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            textSize = 13.5f
            typeface = AuraDesignSystem.TYPE_REGULAR
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        emptyCol.addView(allAppsEmptySubtitle)
        allAppsEmptyResetBtn = AuraDesignSystem.createActionButton(
            this,
            "Show All Apps",
            AuraDesignSystem.ButtonVariant.PRIMARY
        ) {
            activeAppCategory = AppCategory.ALL
            store.saveLastAppCategory(AppCategory.ALL)
            updateCategoryPillLabel()
            renderApps()
            allAppsGrid.scrollToPosition(0)
            allAppsGrid.post {
                if (!isFinishing && !isDestroyed && showingAllAppsGrid) {
                    focusAllAppsFirstTile()
                }
            }
        }.container.apply {
            visibility = View.GONE
            nextFocusLeftId = id
            nextFocusRightId = id
            nextFocusDownId = id
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (::allAppsFoldersScroll.isInitialized &&
                        allAppsFoldersScroll.visibility == View.VISIBLE &&
                        allAppsFoldersRow.childCount > 0 &&
                        allAppsFoldersRow.getChildAt(0).requestFocus()
                    ) {
                        true
                    } else {
                        allAppsCategoryPill.requestFocus()
                        true
                    }
                } else {
                    false
                }
            }
        }
        emptyCol.addView(
            allAppsEmptyResetBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply {
                topMargin = dp(16)
            }
        )
        allAppsEmptyView.addView(emptyCol)
        allAppsGridHost.addView(allAppsEmptyView)
        allAppsContent.addView(allAppsGridHost)
        allAppsOverlay.addView(allAppsContent)
        root.addView(allAppsOverlay)

        // =========================================================================
        // SCREEN 5: AMBIENT IDLE SHOWCASE — DUAL ULTRA-SLIM SPATIAL GLASS PILLS
        // =========================================================================
        idleOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { wakeFromIdle() }
            setPadding(dp(48), dp(32), dp(48), dp(36))
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // Bottom-Right Ultra-Slim Spatial Glass Clock Pill (68dp height, 999dp radius)
        idleClockPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            minimumHeight = dp(68)
            setPadding(dp(24), dp(8), dp(24), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            )
        }
        val clockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL
            )
        }
        idleClockTv = TextView(this).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 40f
            letterSpacing = -0.02f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setShadowLayer(8f, 0f, 2f, Color.argb(140, 0, 0, 0))
        }
        val clockDivider = View(this).apply {
            setBackgroundColor(Color.argb(120, 243, 206, 122)) // champagne-gold 1dp hairline
            layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(30)).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            }
        }
        val dateCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        idleDateTv = TextView(this).apply {
            text = ""
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = if (LauncherLocaleClock.isLatinScript()) 0.06f else 0f
        }
        idleMetaTv = TextView(this).apply {
            text = "Wi-Fi"
            setTextColor(AuraDesignSystem.TEXT_SECONDARY)
            textSize = 13f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        }
        dateCol.addView(idleDateTv)
        dateCol.addView(idleMetaTv)
        clockRow.addView(idleClockTv)
        clockRow.addView(clockDivider)
        clockRow.addView(dateCol)
        idleClockPill.addView(clockRow)

        // Bottom-Left Matching Ultra-Slim "Now Playing" Music Pill (68dp height, 20dp radius)
        idleMusicPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = null
            cornerRadiusScale = 20f / 28f
            enableFocusScale = false
            showTopSpecularGlint = true
            visibility = View.GONE
            setPadding(dp(12), dp(0), dp(16), dp(0))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(68),
                Gravity.BOTTOM or Gravity.START
            )
        }
        val musicRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val albumWrap = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(95, 20, 26, 38))
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    if (view.width <= 0 || view.height <= 0) return
                    outline.setRoundRect(0, 0, view.width, view.height, dpf(10f))
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginEnd = dp(12)
            }
        }
        idleAlbumArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(PrismIcons.drawable(PrismIcons.Type.MUSIC, Color.WHITE, dp(22)))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        albumWrap.addView(idleAlbumArt)

        val trackCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(18)
            }
        }
        idleTrackTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            maxWidth = dp(190)
            ellipsize = TextUtils.TruncateAt.END
        }
        idleArtistTv = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 1
            maxWidth = dp(190)
            ellipsize = TextUtils.TruncateAt.END
        }
        trackCol.addView(idleTrackTv)
        trackCol.addView(idleArtistTv)

        idleWaveform = AudioWaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(22))
        }
        musicRow.addView(albumWrap)
        musicRow.addView(trackCol)
        musicRow.addView(idleWaveform)
        idleMusicPill.addView(musicRow)

        // Matching ultra-slim spatial glass Scene Caption Pill when silent
        idleCaptionPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            setPadding(dp(20), dp(0), dp(20), dp(0))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48),
                Gravity.BOTTOM or Gravity.START
            ).apply {
                bottomMargin = dp(10)
            }
        }
        idleAmbientCaption = TextView(this).apply {
            text = WallpaperGenerator.ambientCaptionFor(0, false)
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.04f
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        idleCaptionPill.addView(idleAmbientCaption)

        // Transient 4-second fade-out wake hint on idle entry only
        idleWakeHint = TextView(this).apply {
            text = "Press any key to wake"
            setTextColor(Color.argb(190, 247, 244, 238))
            textSize = 13f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setShadowLayer(6f, 0f, 2f, Color.argb(140, 0, 0, 0))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(24)
            }
        }

        idleOverlay.addView(idleClockPill)
        idleOverlay.addView(idleMusicPill)
        idleOverlay.addView(idleCaptionPill)
        idleOverlay.addView(idleWakeHint)
        root.addView(idleOverlay)

        hudToastPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 999f
            enableFocusScale = false
            showTopSpecularGlint = true
            isFocusable = false
            isClickable = false
            elevation = dpf(24f)
            translationZ = dpf(24f)
            visibility = View.GONE
            alpha = 0f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(18), dp(11), dp(22), dp(11))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(164)
            }
        }
        val hudToastRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        hudToastGlyph = TextView(this).apply {
            text = "✓"
            textSize = 14f
            typeface = AuraDesignSystem.TYPE_BOLD
            gravity = Gravity.CENTER
            setTextColor(AuraDesignSystem.SEMANTIC_SUCCESS)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(10)
            }
        }
        hudToastMessage = TextView(this).apply {
            text = ""
            textSize = 14f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            setTextColor(AuraDesignSystem.TEXT_PRIMARY)
            maxLines = 2
            maxWidth = dp(520)
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        hudToastRow.addView(hudToastGlyph)
        hudToastRow.addView(hudToastMessage)
        hudToastPill.addView(hudToastRow)
        root.addView(hudToastPill)

        remoteKeyHintStrip = TextView(this).apply {
            text = "OK Open · Hold / Menu Options · ▲ Top Bar"
            textSize = 12.5f
            typeface = AuraDesignSystem.TYPE_MEDIUM
            setTextColor(Color.argb(205, 247, 244, 238))
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            includeFontPadding = false
            elevation = dpf(14f)
            background = GradientDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(Color.argb(120, 16, 14, 12))
                setStroke(dp(1).coerceAtLeast(1), AuraDesignSystem.BORDER_SUBTLE)
            }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            alpha = 0.85f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                marginEnd = dp(28)
                bottomMargin = dp(4)
            }
        }
        root.addView(remoteKeyHintStrip)

        overscanGuideOverlay = OverscanGuideOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(overscanGuideOverlay)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val insetsChanged = systemInsetLeft != bars.left ||
                systemInsetRight != bars.right ||
                systemInsetTop != bars.top ||
                systemInsetBottom != bars.bottom
            systemInsetLeft = bars.left
            systemInsetTop = bars.top
            systemInsetRight = bars.right
            systemInsetBottom = bars.bottom
            applySafeAreaMargins(forceResize = insetsChanged)
            windowInsets
        }

        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun focusAllAppsDownFromHeader() {
        if (::allAppsFoldersScroll.isInitialized &&
            allAppsFoldersScroll.visibility == View.VISIBLE &&
            allAppsFoldersRow.childCount > 0 &&
            allAppsFoldersRow.getChildAt(0).requestFocus()
        ) {
            return
        }
        focusAllAppsFirstTile()
    }

    private fun focusHomeDownTarget() {
        focusLastDockTile()
    }

    private fun focusLastDockTile() {
        val count = dockAdapter.itemCount
        if (count <= 0) {
            topAppsPill.requestFocus()
            return
        }
        val targetPos = lastFocusedDockPosition.coerceIn(0, count - 1)
        val existing = dockRv.findViewHolderForAdapterPosition(targetPos)?.itemView
        if (existing != null && existing.requestFocus()) {
            return
        } else {
            dockRv.scrollToPosition(targetPos)
            dockRv.post {
                if (isFinishing || isDestroyed || showingAllAppsGrid || isIdleMode || isDialogOpen || reorderingPackage != null) return@post
                if (dockAdapter.itemCount <= 0) {
                    topAppsPill.requestFocus()
                    return@post
                }
                val vh = dockRv.findViewHolderForAdapterPosition(targetPos)?.itemView
                    ?: dockRv.findViewHolderForAdapterPosition(0)?.itemView
                    ?: dockRv.getChildAt(0)?.takeIf {
                        dockRv.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
                    }
                if (vh == null || !vh.requestFocus()) {
                    topAppsPill.requestFocus()
                }
            }
        }
    }

    private fun focusAllAppsFirstTile() {
        if (allAppsAdapter.itemCount <= 0) {
            if (::allAppsEmptyResetBtn.isInitialized && allAppsEmptyResetBtn.visibility == View.VISIBLE) {
                allAppsEmptyResetBtn.requestFocus()
            } else if (!allAppsHeader.hasFocus()) {
                allAppsSortPill.requestFocus()
            }
            return
        }
        val first = allAppsGrid.findViewHolderForAdapterPosition(0)?.itemView
            ?: allAppsGrid.getChildAt(0)?.takeIf {
                allAppsGrid.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
            }
        if (first != null && first.requestFocus()) return
        allAppsGrid.scrollToPosition(0)
        allAppsGrid.post {
            if (isFinishing || isDestroyed || !showingAllAppsGrid || isDialogOpen || isIdleMode) return@post
            val retry = allAppsGrid.findViewHolderForAdapterPosition(0)?.itemView
                ?: allAppsGrid.getChildAt(0)?.takeIf {
                    allAppsGrid.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
                }
            if (retry == null || !retry.requestFocus()) {
                allAppsSortPill.requestFocus()
            }
        }
    }

    private fun syncRecyclerViewMotion() {
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
        if (::dockRv.isInitialized) {
            (dockRv.itemAnimator as? SimpleItemAnimator)?.apply {
                moveDuration = dur
                addDuration = dur
                removeDuration = dur
            }
        }
        if (::allAppsGrid.isInitialized) {
            (allAppsGrid.itemAnimator as? SimpleItemAnimator)?.apply {
                moveDuration = dur
                addDuration = dur
                removeDuration = dur
            }
        }
    }

    private val reconcileTopBarRunnable = Runnable {
        if (!isFinishing && !isDestroyed) reconcileTopBarOverlap()
    }

    private fun scheduleReconcileTopBarOverlap() {
        if (!::topNavCapsule.isInitialized) return
        topNavCapsule.removeCallbacks(reconcileTopBarRunnable)
        topNavCapsule.post(reconcileTopBarRunnable)
    }

    private fun reconcileTopBarOverlap() {
        if (!::mainChrome.isInitialized || !::topNavCapsule.isInitialized || !::topStatusCapsule.isInitialized) return
        val w = mainChrome.width
        val navW = topNavCapsule.width
        val statusW = topStatusCapsule.width
        if (w <= 0 || navW <= 0 || statusW <= 0) return

        val effLeft = systemInsetLeft + overscanPadX
        val effRight = systemInsetRight + overscanPadX
        val isRtl = mainChrome.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val effStart = if (isRtl) effRight else effLeft
        val effEnd = if (isRtl) effLeft else effRight
        val statusLp = topStatusCapsule.layoutParams as? FrameLayout.LayoutParams
        val statusEndMargin = statusLp?.marginEnd ?: (dp(28) + effEnd)
        val statusStartEdge = (w - statusEndMargin - statusW).coerceAtLeast(effStart)
        val maxNavEnd = statusStartEdge - dp(12)
        val centeredStart = (w - navW) / 2
        val minNavStart = dp(28) + effStart

        val navLp = topNavCapsule.layoutParams as? FrameLayout.LayoutParams ?: return
        if (centeredStart + navW > maxNavEnd) {
            val shiftedStart = (maxNavEnd - navW).coerceAtLeast(minNavStart)
            if (navLp.gravity != (Gravity.TOP or Gravity.START) || navLp.marginStart != shiftedStart) {
                navLp.gravity = Gravity.TOP or Gravity.START
                navLp.marginStart = shiftedStart
                topNavCapsule.layoutParams = navLp
            }
        } else {
            if (navLp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL) || navLp.marginStart != 0) {
                navLp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                navLp.marginStart = 0
                topNavCapsule.layoutParams = navLp
            }
        }
    }

    private fun updateNavTabBg(bg: GradientDrawable, active: Boolean, focused: Boolean) {
        when {
            active -> {
                bg.orientation = GradientDrawable.Orientation.TOP_BOTTOM
                bg.colors = intArrayOf(Color.parseColor("#F8E1A2"), Color.parseColor("#DFB664"))
                bg.setStroke(
                    if (focused) dp(2).coerceAtLeast(2) else 0,
                    if (focused) Color.WHITE else Color.TRANSPARENT
                )
            }
            focused -> {
                bg.setColor(Color.argb(205, 86, 68, 40))
                bg.setStroke(dpf(1.5f).toInt().coerceAtLeast(2), Color.parseColor("#F4D692"))
            }
            else -> {
                bg.setColor(Color.TRANSPARENT)
                bg.setStroke(0, Color.TRANSPARENT)
            }
        }
    }

    private fun launchSystemSearchIntent(): Boolean {
        val assistIntent = Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val assistLaunched = runCatching {
            if (assistIntent.resolveActivity(packageManager) != null) {
                startActivity(assistIntent)
                true
            } else false
        }.getOrDefault(false)
        if (assistLaunched) return true

        val webSearch = Intent(Intent.ACTION_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            if (webSearch.resolveActivity(packageManager) != null) {
                startActivity(webSearch)
                true
            } else false
        }.getOrDefault(false)
    }

    private fun hasSystemSearchHandler(): Boolean {
        val assistIntent = Intent(Intent.ACTION_ASSIST)
        val searchIntent = Intent(Intent.ACTION_SEARCH)
        return runCatching {
            assistIntent.resolveActivity(packageManager) != null ||
                searchIntent.resolveActivity(packageManager) != null
        }.getOrDefault(false)
    }

    private fun openTvSearch() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)

        val searchApps = if (hasLoadedInstalledApps) currentVisibleApps else coldStartDockSnapshotItems

        var createdDialog: Dialog? = null
        createdDialog = QuickSearchDialog.show(
            context = this,
            apps = searchApps,
            hasSystemSearch = !store.getActiveProfile().isKidsSafe && hasSystemSearchHandler(),
            onLaunchApp = { app -> launchApp(app) },
            onSystemSearch = {
                if (store.getActiveProfile().isKidsSafe) return@show
                if (!launchSystemSearchIntent()) {
                    showGlassHudToast("No system search service found on this TV", isError = true, isSuccess = false)
                }
            },
            searchScope = lifecycleScope,
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog {
                        if (showingAllAppsGrid) focusAllAppsFirstTile() else topSearchBtn.requestFocus()
                    }
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun isSystemResolverComponent(component: ComponentName?): Boolean {
        if (component == null) return false
        val pkg = component.packageName
        val cls = component.className
        return pkg == "android" ||
            cls.endsWith("ResolverActivity") ||
            cls.endsWith("ChooserActivity")
    }

    private fun queryIntentActivitiesCompat(intent: Intent, flags: Int) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, flags)
        }

    private fun resolveShortcutInfoUncached(intent: Intent): ResolvedShortcutInfo {
        val explicitPkg = intent.`package`?.takeIf { it.isNotBlank() }
            ?: intent.component?.packageName?.takeIf { it.isNotBlank() }
        if (explicitPkg != null) {
            return ResolvedShortcutInfo(candidatePackages = setOf(explicitPkg), hasAmbiguousChooser = false)
        }

        val resolved = runCatching { intent.resolveActivity(packageManager) }.getOrNull()
        val ambiguous = isSystemResolverComponent(resolved)
        if (resolved != null && !ambiguous && resolved.packageName.isNotBlank()) {
            return ResolvedShortcutInfo(candidatePackages = setOf(resolved.packageName), hasAmbiguousChooser = false)
        }

        val queriedDefault = runCatching {
            queryIntentActivitiesCompat(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .mapNotNull { it.activityInfo?.packageName?.takeIf(String::isNotBlank) }
                .filterNot { it == "android" }
                .toSet()
        }.getOrDefault(emptySet())
        if (queriedDefault.isNotEmpty()) {
            return ResolvedShortcutInfo(candidatePackages = queriedDefault, hasAmbiguousChooser = ambiguous)
        }

        val queriedAll = runCatching {
            queryIntentActivitiesCompat(intent, 0)
                .mapNotNull { it.activityInfo?.packageName?.takeIf(String::isNotBlank) }
                .filterNot { it == "android" }
                .toSet()
        }.getOrDefault(emptySet())
        return ResolvedShortcutInfo(candidatePackages = queriedAll, hasAmbiguousChooser = ambiguous)
    }

    private fun getOrResolveShortcutInfo(item: AppItem): ResolvedShortcutInfo {
        return shortcutResolutionCache[item.packageName]
            ?: resolveShortcutInfoUncached(item.launchIntent).also {
                shortcutResolutionCache[item.packageName] = it
            }
    }

    private fun hasAmbiguousSystemChooser(intent: Intent, shortcutPackageName: String? = null): Boolean {
        if (!intent.`package`.isNullOrBlank() || intent.component != null) return false
        if (shortcutPackageName != null) {
            shortcutResolutionCache[shortcutPackageName]?.let { return it.hasAmbiguousChooser }
        }
        return resolveShortcutInfoUncached(intent).also {
            if (shortcutPackageName != null) shortcutResolutionCache[shortcutPackageName] = it
        }.hasAmbiguousChooser
    }

    private fun resolveCandidateTargetPackages(intent: Intent, shortcutPackageName: String? = null): Set<String> {
        if (shortcutPackageName != null) {
            shortcutResolutionCache[shortcutPackageName]?.let { return it.candidatePackages }
        }
        return resolveShortcutInfoUncached(intent).also {
            if (shortcutPackageName != null) shortcutResolutionCache[shortcutPackageName] = it
        }.candidatePackages
    }

    private fun resolveEffectiveTargetPackages(item: AppItem): Set<String> {
        if (!CustomShortcutTile.isShortcutPackage(item.packageName)) return emptySet()
        return resolveCandidateTargetPackages(item.launchIntent, item.packageName)
    }

    private fun isUntargetedShortcutBlockedInKidsSafe(item: AppItem): Boolean {
        if (!CustomShortcutTile.isShortcutPackage(item.packageName)) return false
        if (!item.launchIntent.`package`.isNullOrBlank() || item.launchIntent.component != null) return false
        val resolved = getOrResolveShortcutInfo(item)
        return resolved.candidatePackages.isEmpty() || resolved.hasAmbiguousChooser
    }

    private fun isAppBlockedForCurrentVisibility(
        item: AppItem,
        hiddenSet: Set<String>,
        lockedSet: Set<String>,
        showHidden: Boolean,
        isKidsSafe: Boolean
    ): Boolean {
        val targetPkgs = resolveEffectiveTargetPackages(item)
        if (!showHidden && (item.packageName in hiddenSet || targetPkgs.any { it in hiddenSet })) {
            return true
        }
        if (isKidsSafe) {
            if (item.packageName in lockedSet || targetPkgs.any { it in lockedSet }) {
                return true
            }
            if ((hiddenSet.isNotEmpty() || lockedSet.isNotEmpty()) && isUntargetedShortcutBlockedInKidsSafe(item)) {
                return true
            }
        }
        return false
    }

    private fun filterAppsForActiveProfile(apps: List<AppItem>): List<AppItem> {
        val activeProfile = store.getActiveProfile()
        if (!activeProfile.isKidsSafe) return apps
        val hiddenSet = store.loadHidden()
        val lockedSet = store.loadLockedPackages()
        return apps.filterNot { item ->
            isAppBlockedForCurrentVisibility(item, hiddenSet, lockedSet, showHidden = false, isKidsSafe = true)
        }
    }

    private fun updateHeroForApp(item: AppItem) {
        focusedApp = item
        dockRv.post {
            if (!isFinishing && !isDestroyed) updateDockFloorGlow()
        }
    }

    private fun updateDockFloorGlow() {
        val item = focusedApp
        val focusedChild = dockRv.focusedChild
        if (item != null && focusedChild != null) {
            val cx = dockClipHost.left + dockRv.left + focusedChild.left + focusedChild.translationX + focusedChild.width * 0.5f
            val glow = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                ?: LiquidGlassEngine.accentColor
            dockContainer.setFloorGlow(cx, glow)
            if (::dockFocusTitlePill.isInitialized) {
                if (reorderingPackage != null) {
                    dockFocusTitlePill.animate().cancel()
                    dockFocusTitlePill.visibility = View.GONE
                    dockFocusTitlePill.alpha = 0f
                } else {
                    dockFocusTitleTv.text = item.label
                    (dockFocusDot.background as? GradientDrawable)?.setColor(glow)
                    if (dockFocusTitlePill.visibility != View.VISIBLE || dockFocusTitlePill.alpha < 0.99f) {
                        dockFocusTitlePill.visibility = View.VISIBLE
                        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                        dockFocusTitlePill.animate().cancel()
                        if (dur == 0L) {
                            dockFocusTitlePill.alpha = 1f
                        } else {
                            dockFocusTitlePill.animate()
                                .alpha(1f)
                                .setDuration(dur)
                                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                                .start()
                        }
                    }
                }
            }
        } else {
            dockContainer.setFloorGlow(-1f, Color.TRANSPARENT)
            if (::dockFocusTitlePill.isInitialized && dockFocusTitlePill.visibility == View.VISIBLE) {
                val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_MICRO)
                dockFocusTitlePill.animate().cancel()
                if (dur == 0L) {
                    dockFocusTitlePill.alpha = 0f
                    dockFocusTitlePill.visibility = View.INVISIBLE
                } else {
                    dockFocusTitlePill.animate()
                        .alpha(0f)
                        .setDuration(dur)
                        .withEndAction {
                            if (dockRv.focusedChild == null) {
                                dockFocusTitlePill.visibility = View.INVISIBLE
                            }
                        }
                        .start()
                }
            }
        }
    }

    // --- SCREEN 5: IDLE SHOWCASE LOGIC ---
    private fun enterIdleMode() {
        if (reorderingPackage != null) exitReorderMode(commit = false)
        dismissActiveDialog()
        if (::remoteKeyHintStrip.isInitialized) {
            handler.removeCallbacks(dimRemoteHintRunnable)
            remoteKeyHintStrip.animate().cancel()
            remoteKeyHintStrip.visibility = View.GONE
        }
        if (showingAllAppsGrid) {
            showingAllAppsGrid = false
            allAppsOverlay.animate().cancel()
            allAppsOverlay.clearFocus()
            allAppsOverlay.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            allAppsOverlay.alpha = 0f
            allAppsOverlay.scaleX = 1f
            allAppsOverlay.scaleY = 1f
            allAppsOverlay.visibility = View.GONE
        }
        isIdleMode = true
        mainChrome.clearFocus()
        mainChrome.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        burnInStep = 0
        burnInOffsetX = 0f
        burnInOffsetY = 0f
        idleMusicPill.visibility = View.GONE
        idleCaptionPill.visibility = View.VISIBLE
        idleMusicPill.translationX = 0f
        idleCaptionPill.translationX = 0f
        val liveCfg = LiquidGlassEngine.config
        idleAmbientCaption.text = resolveIdleAmbientCaption(liveCfg.wallpaperId, !liveCfg.customWallpaperUri.isNullOrBlank())
        updateClock()
        updateNightDim()
        updateNowPlaying()
        handler.removeCallbacks(idleRunnable)
        handler.removeCallbacks(burnInOrbitRunnable)
        handler.removeCallbacks(hideWakeHintRunnable)

        mainChrome.animate().cancel()
        scrimView.animate().cancel()
        idleOverlay.animate().cancel()
        idleClockPill.animate().cancel()
        idleMusicPill.animate().cancel()
        idleCaptionPill.animate().cancel()
        idleWakeHint.animate().cancel()

        // Choreographed 600ms crossfade: Home chrome & scrim fade out first (280ms), then idle pills glide in (200ms delay + 400ms)
        mainChrome.animate()
            .setStartDelay(0L)
            .alpha(0f)
            .scaleX(0.985f)
            .scaleY(0.985f)
            .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_HERO_CROSSFADE))
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .withEndAction {
                if (isIdleMode) mainChrome.visibility = View.INVISIBLE
            }
            .start()
        scrimView.animate().setStartDelay(0L).alpha(0f).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_HERO_CROSSFADE)).start()

        idleOverlay.visibility = View.VISIBLE
        idleOverlay.alpha = 0f
        idleOverlay.animate().setStartDelay(0L).alpha(1f).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_IDLE_ENTER)).start()

        val pillSlidePx = dpf(10f)
        idleClockPill.alpha = 0f
        idleClockPill.translationX = 0f
        idleClockPill.translationY = pillSlidePx
        idleClockPill.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE))
            .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE))
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .start()

        val activeLeftPill = if (idleMusicPill.visibility == View.VISIBLE) idleMusicPill else idleCaptionPill
        activeLeftPill.alpha = 0f
        activeLeftPill.translationX = 0f
        activeLeftPill.translationY = pillSlidePx
        activeLeftPill.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE))
            .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE))
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .start()

        // Transient 4-second wake hint (no permanent burn-in text)
        idleWakeHint.visibility = View.VISIBLE
        idleWakeHint.alpha = 0f
        idleWakeHint.animate().alpha(0.85f).setStartDelay(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE)).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE)).start()
        handler.postDelayed(hideWakeHintRunnable, 4_000L)

        // Start silky GPU Ken Burns drift (48s = 2400 frames @ 50fps) + 60s +-12dp orbital burn-in shift
        startKenBurns()
        handler.postDelayed(burnInOrbitRunnable, 60_000L)

        // Start 3-minute 800ms Ambient Cinema Slideshow if enabled in Glass Lab
        handler.removeCallbacks(slideshowRunnable)
        slideshowWallpaperId = null
        if (store.isSlideshowEnabled()) {
            slideshowWallpaperId = LiquidGlassEngine.config.wallpaperId
            handler.postDelayed(slideshowRunnable, 180_000L)
        }
        handler.removeCallbacks(clockRunnable)
        handler.postDelayed(clockRunnable, 15_000L)
        refreshWeatherAsync()
    }

    private fun wakeFromIdle() {
        if (!isIdleMode) return
        isIdleMode = false
        updateRemoteKeyHintStrip(wake = true)
        burnInStep = 0
        burnInOffsetX = 0f
        burnInOffsetY = 0f
        handler.removeCallbacks(burnInOrbitRunnable)
        handler.removeCallbacks(hideWakeHintRunnable)
        handler.removeCallbacks(slideshowRunnable)
        mediaJob?.cancel()
        mediaJob = null
        nextWallpaperCrossfadeDurationMs = 400L
        if (slideshowWallpaperId != null) {
            slideshowWallpaperId = null
            val savedCfg = if (isSafeModeSession) CrashSafeGuard.safeModeConfig() else store.loadGlassConfig()
            if (savedCfg.wallpaperId != LiquidGlassEngine.config.wallpaperId ||
                savedCfg.customWallpaperUri != LiquidGlassEngine.config.customWallpaperUri
            ) {
                LiquidGlassEngine.applyConfigAsync(applicationContext, savedCfg)
                applyLayoutConfig(savedCfg)
            }
        }
        stopKenBurns(animateReset = true)
        idleWaveform.setAnimating(false)

        idleOverlay.animate().cancel()
        idleClockPill.animate().cancel()
        idleMusicPill.animate().cancel()
        idleCaptionPill.animate().cancel()
        idleWakeHint.animate().cancel()
        mainChrome.animate().cancel()
        scrimView.animate().cancel()
        nightDimView.animate().cancel()

        nightDimView.animate().setStartDelay(0L).alpha(0f).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WAKE)).withEndAction {
            if (!isIdleMode) nightDimView.visibility = View.GONE
        }.start()

        if (!showingAllAppsGrid) {
            mainChrome.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        mainChrome.visibility = View.VISIBLE
        scrimView.animate().setStartDelay(0L).alpha(1f).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WAKE)).start()
        idleOverlay.animate().setStartDelay(0L).alpha(0f).setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION)).withEndAction {
            if (!isIdleMode) {
                idleOverlay.visibility = View.GONE
                idleWakeHint.visibility = View.GONE
                idleWakeHint.alpha = 0f
                idleClockPill.alpha = 1f
                idleClockPill.translationX = 0f
                idleClockPill.translationY = 0f
                idleMusicPill.visibility = View.GONE
                idleMusicPill.alpha = 1f
                idleMusicPill.translationX = 0f
                idleMusicPill.translationY = 0f
                idleCaptionPill.visibility = View.VISIBLE
                idleCaptionPill.alpha = 1f
                idleCaptionPill.translationX = 0f
                idleCaptionPill.translationY = 0f
                if (currentAlbumArtBitmap != null) {
                    idleAlbumArt.scaleType = ImageView.ScaleType.CENTER
                    idleAlbumArt.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.MUSIC, Color.WHITE, dp(22)))
                    currentAlbumArtBitmap = null
                }
            }
        }.start()
        mainChrome.animate()
            .setStartDelay(0L)
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WAKE))
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .start()
        dockRv.post {
            if (!isFinishing && !isDestroyed && !isIdleMode && !showingAllAppsGrid && !isDialogOpen && reorderingPackage == null) {
                focusActiveMainContent()
            }
        }
        handler.removeCallbacks(clockRunnable)
        handler.post(clockRunnable)
        resetIdleTimer()
    }

    private fun startKenBurns() {
        stopKenBurns(animateReset = false)
        if (!TvDisplayMotion.areAnimationsEnabled() || ThermalGuard.shouldPauseAmbientMotion) return
        wpStack.setLayerType(View.LAYER_TYPE_NONE, null)
        kenBurnsAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 48_000L // 48s = exact 2400 frames @ 50fps
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = TvDisplayMotion.SINE_IN_OUT
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val scale = 1.035f + t * 0.055f
                wpStack.scaleX = scale
                wpStack.scaleY = scale
                wpStack.translationX = (t - 0.5f) * dpf(24f)
                wpStack.translationY = (t - 0.5f) * dpf(12f)
            }
            start()
        }
    }

    private fun stopKenBurns(animateReset: Boolean = true) {
        kenBurnsAnimator?.cancel()
        kenBurnsAnimator = null
        if (!::wpStack.isInitialized) return
        wpStack.animate().cancel()
        if (animateReset) {
            wpStack.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_HERO_CROSSFADE))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    wpStack.setLayerType(View.LAYER_TYPE_NONE, null)
                }
                .start()
        } else {
            wpStack.setLayerType(View.LAYER_TYPE_NONE, null)
            wpStack.scaleX = 1f
            wpStack.scaleY = 1f
            wpStack.translationX = 0f
            wpStack.translationY = 0f
        }
    }

    private fun updateNightDim() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isNight = hour >= 22 || hour < 6
        val dimDur = TvDisplayMotion.effectiveDuration(400L)
        if (isNight) {
            if (nightDimView.visibility == View.VISIBLE && nightDimView.alpha >= 0.99f) return
            nightDimView.animate().cancel()
            nightDimView.visibility = View.VISIBLE
            if (dimDur <= 0L) {
                nightDimView.alpha = 1f
            } else {
                nightDimView.animate().alpha(1f).setDuration(dimDur).start()
            }
        } else {
            if (nightDimView.visibility == View.GONE) return
            nightDimView.animate().cancel()
            if (dimDur <= 0L) {
                nightDimView.alpha = 0f
                nightDimView.visibility = View.GONE
            } else {
                nightDimView.animate().alpha(0f).setDuration(dimDur).withEndAction {
                    val curHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                    if (curHour in 6..21) nightDimView.visibility = View.GONE
                }.start()
            }
        }
    }

    /**
     * Queries AuraMediaBridge (zero-permission AudioManager.isMusicActive, Play Protect safe)
     * and smoothly transitions between
     * the Now Playing glass pill and the quiet scene caption pill.
     */
    private fun updateNowPlaying() {
        mediaJob?.cancel()
        mediaJob = lifecycleScope.launch {
            var decodedState: AuraMediaBridge.NowPlayingState? = null
            var handedOff = false
            try {
                withContext(Dispatchers.IO) {
                    decodedState = AuraMediaBridge.queryNowPlaying(applicationContext)
                }
                if (isFinishing || isDestroyed || !isIdleMode) {
                    return@launch
                }
                handedOff = true
                applyNowPlayingState(decodedState)
            } finally {
                if (!handedOff) {
                    decodedState?.albumArt?.let { if (!it.isRecycled) runCatching { it.recycle() } }
                }
            }
        }
    }

    private fun applyNowPlayingState(state: AuraMediaBridge.NowPlayingState?) {
        val wasMusicVisible = idleMusicPill.visibility == View.VISIBLE

        if (state != null && state.isPlaying) {
            idleTrackTv.text = state.title
            idleArtistTv.text = state.subtitle

            val nextArt = state.albumArt
            if (nextArt != null && !nextArt.isRecycled) {
                idleAlbumArt.scaleType = ImageView.ScaleType.CENTER_CROP
                idleAlbumArt.setImageBitmap(nextArt)
                currentAlbumArtBitmap = nextArt
            } else {
                idleAlbumArt.scaleType = ImageView.ScaleType.CENTER
                idleAlbumArt.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.MUSIC, Color.WHITE, dp(22)))
                currentAlbumArtBitmap = null
            }

            if (!wasMusicVisible) {
                idleCaptionPill.animate().cancel()
                idleMusicPill.animate().cancel()
                idleMusicPill.translationX = -burnInOffsetX
                val swapDur = TvDisplayMotion.effectiveDuration(240L)
                if (swapDur <= 0L) {
                    idleCaptionPill.alpha = 0f
                    idleCaptionPill.visibility = View.GONE
                    idleMusicPill.translationY = burnInOffsetY
                    idleMusicPill.visibility = View.VISIBLE
                    idleMusicPill.alpha = 1f
                } else if (idleOverlay.visibility == View.VISIBLE && idleOverlay.alpha > 0.5f) {
                    idleCaptionPill.animate().setStartDelay(0L).alpha(0f).setDuration(swapDur).withEndAction {
                        if (idleMusicPill.visibility == View.VISIBLE) idleCaptionPill.visibility = View.GONE
                    }.start()
                    idleMusicPill.translationY = burnInOffsetY
                    idleMusicPill.visibility = View.VISIBLE
                    idleMusicPill.alpha = 0f
                    idleMusicPill.animate().setStartDelay(0L).alpha(1f).setDuration(swapDur).start()
                } else {
                    idleCaptionPill.visibility = View.GONE
                    idleMusicPill.visibility = View.VISIBLE
                    idleMusicPill.alpha = 0f
                    idleMusicPill.translationY = burnInOffsetY + dpf(10f)
                    idleMusicPill.animate()
                        .alpha(1f)
                        .translationY(burnInOffsetY)
                        .setStartDelay(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE))
                        .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE))
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                        .start()
                }
            }
            idleWaveform.setAnimating(isIdleMode)
        } else {
            if (currentAlbumArtBitmap != null) {
                idleAlbumArt.scaleType = ImageView.ScaleType.CENTER
                idleAlbumArt.setImageDrawable(PrismIcons.drawable(PrismIcons.Type.MUSIC, Color.WHITE, dp(22)))
                currentAlbumArtBitmap = null
            }

            if (wasMusicVisible) {
                idleMusicPill.animate().cancel()
                idleCaptionPill.animate().cancel()
                idleCaptionPill.translationX = -burnInOffsetX
                val wakeDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WAKE)
                if (wakeDur <= 0L) {
                    idleMusicPill.alpha = 0f
                    idleMusicPill.visibility = View.GONE
                    idleCaptionPill.translationY = burnInOffsetY
                    idleCaptionPill.visibility = View.VISIBLE
                    idleCaptionPill.alpha = 1f
                } else if (idleOverlay.visibility == View.VISIBLE && idleOverlay.alpha > 0.5f) {
                    idleMusicPill.animate().setStartDelay(0L).alpha(0f).setDuration(wakeDur).withEndAction {
                        if (idleCaptionPill.visibility == View.VISIBLE) idleMusicPill.visibility = View.GONE
                    }.start()
                    idleCaptionPill.translationY = burnInOffsetY
                    idleCaptionPill.visibility = View.VISIBLE
                    idleCaptionPill.alpha = 0f
                    idleCaptionPill.animate().setStartDelay(0L).alpha(1f).setDuration(wakeDur).start()
                } else {
                    idleMusicPill.visibility = View.GONE
                    idleCaptionPill.visibility = View.VISIBLE
                    idleCaptionPill.alpha = 0f
                    idleCaptionPill.translationY = burnInOffsetY + dpf(10f)
                    idleCaptionPill.animate()
                        .alpha(1f)
                        .translationY(burnInOffsetY)
                        .setStartDelay(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE))
                        .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_WALLPAPER_CROSSFADE))
                        .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                        .start()
                }
            } else {
                idleMusicPill.visibility = View.GONE
                if (idleCaptionPill.visibility != View.VISIBLE) {
                    idleCaptionPill.alpha = 1f
                    idleCaptionPill.visibility = View.VISIBLE
                }
            }
            idleWaveform.setAnimating(false)
        }
    }

    private fun resetIdleTimer() {
        handler.removeCallbacks(idleRunnable)
        if (isActivityResumed && !isFinishing && !isDestroyed && store.isIdleDimEnabled() &&
            !isIdleMode && !isDialogOpen && !showingAllAppsGrid && reorderingPackage == null
        ) {
            handler.postDelayed(idleRunnable, 45_000L)
        }
    }

    private fun registerReceivers() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        runCatching {
            ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            packageReceiverRegistered = true
        }
        val timeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(this, timeReceiver, timeFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            timeReceiverRegistered = true
        }
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                cm.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }
        }
    }

    private fun updateNetworkStatus(
        lostNetwork: Network? = null,
        providedCaps: NetworkCapabilities? = null
    ) {
        runCatching {
            val prevLabel = netLabel
            val caps = providedCaps ?: run {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching
                val active = cm.activeNetwork
                if (active != null && active != lostNetwork) {
                    cm.getNetworkCapabilities(active)
                } else {
                    null
                }
            }
            var nextLabel = when {
                caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "Offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                else -> "Online"
            }
            val isOffline = nextLabel == "Offline"
            if (!isOffline && caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                nextLabel = "$nextLabel · VPN"
            }
            netLabel = nextLabel
            val wifiAlpha = if (isOffline) 0.35f else 1f
            topWifiIcon.alpha = wifiAlpha
            allAppsWifiIcon.alpha = wifiAlpha
            if (nextLabel != prevLabel) {
                updateClock()
            }
        }
    }

    private fun reloadApps() {
        reloadJob?.cancel()
        reloadJob = lifecycleScope.launch {
            val (loadedApps, resolvedShortcuts) = withContext(Dispatchers.IO) {
                val installed = repo.loadAllApps()
                val labelOverrides = store.loadAppLabelOverrides()
                val catOverrides = store.loadAppCategoryOverrides()
                val enriched = if (labelOverrides.isEmpty() && catOverrides.isEmpty()) {
                    installed
                } else {
                    installed.map { app ->
                        val customLabel = labelOverrides[app.packageName]
                        val customCat = catOverrides[app.packageName]
                        if (customLabel != null || customCat != null) {
                            app.copy(
                                label = customLabel ?: app.label,
                                category = customCat ?: app.category
                            )
                        } else {
                            app
                        }
                    }
                }
                val customTiles = store.loadCustomShortcuts().map { it.toAppItem() }
                val resolvedMap = HashMap<String, ResolvedShortcutInfo>(customTiles.size)
                for (tile in customTiles) {
                    resolvedMap[tile.packageName] = resolveShortcutInfoUncached(tile.launchIntent)
                }
                val combined = if (customTiles.isEmpty()) enriched else enriched + customTiles
                combined to resolvedMap
            }
            if (isFinishing || isDestroyed) return@launch
            shortcutResolutionCache.clear()
            shortcutResolutionCache.putAll(resolvedShortcuts)
            allApps = loadedApps
            hasLoadedInstalledApps = true
            coldStartDockSnapshotItems = emptyList()
            renderApps()
        }
    }

    private fun renderApps(
        onDockCommitted: (() -> Unit)? = null,
        onAllAppsCommitted: (() -> Unit)? = null
    ) {
        val pinnedOrder = workingReorderPinned ?: store.loadPinned()
        val pinnedSet = pinnedOrder.toSet()
        cachedPinnedSet = pinnedSet
        val hiddenSet = store.loadHidden()
        val activeProfile = store.getActiveProfile()
        val showHidden = store.isShowHidden() && !activeProfile.isKidsSafe
        val recentMap = store.loadRecentMap()
        val kidsLockedSet = if (activeProfile.isKidsSafe) store.loadLockedPackages() else emptySet()

        val visible = allApps.filterNot { app ->
            isAppBlockedForCurrentVisibility(app, hiddenSet, kidsLockedSet, showHidden, activeProfile.isKidsSafe)
        }
        val effectiveSortMode = if (reorderingPackage != null) SortMode.CUSTOM else store.getSortMode()
        val sorted = when (effectiveSortMode) {
            SortMode.ALPHA -> visible.sortedBy { it.label.lowercase(Locale.getDefault()) }
            SortMode.RECENT -> visible.sortedWith(
                compareByDescending<AppItem> { recentMap[it.packageName] ?: 0L }
                    .thenBy { it.label.lowercase(Locale.getDefault()) }
            )
            SortMode.CUSTOM -> {
                val idxMap = pinnedOrder.withIndex().associate { it.value to it.index }
                visible.sortedWith(
                    compareBy<AppItem> { idxMap[it.packageName] ?: Int.MAX_VALUE }
                        .thenBy { !it.isTvApp }
                        .thenBy { it.label.lowercase(Locale.getDefault()) }
                )
            }
        }

        currentVisibleApps = sorted
        if (reorderingPackage != null && sorted.none { it.packageName == reorderingPackage }) {
            exitReorderMode()
            return
        }
        val filteredAllApps = if (activeAppCategory == AppCategory.ALL) {
            sorted
        } else {
            sorted.filter { it.category == activeAppCategory }
        }
        currentAllAppsGridItems = filteredAllApps
        val dockCap = store.getDockCapacity()
        val dockItems = sorted.take(dockCap)
        val recoverFocus: () -> Unit = {
            if (!isFinishing && !isDestroyed && isActivityResumed && !isDialogOpen && !isIdleMode && reorderingPackage == null) {
                if (showingAllAppsGrid) {
                    if (allAppsAdapter.itemCount <= 0) {
                        if (!allAppsOverlay.hasFocus() || allAppsGrid.hasFocus()) {
                            if (::allAppsEmptyResetBtn.isInitialized && allAppsEmptyResetBtn.visibility == View.VISIBLE) {
                                allAppsEmptyResetBtn.requestFocus()
                            } else {
                                allAppsSortPill.requestFocus()
                            }
                        }
                    } else {
                        val focusedChild = allAppsGrid.focusedChild
                        val focusedChildRemoved = focusedChild != null &&
                            allAppsGrid.getChildAdapterPosition(focusedChild) == RecyclerView.NO_POSITION
                        if (!allAppsOverlay.hasFocus() || focusedChildRemoved) {
                            focusAllAppsFirstTile()
                        }
                    }
                } else {
                    if (dockAdapter.itemCount <= 0) {
                        val cur = currentFocus
                        if (cur == null || !cur.isShown || dockRv.hasFocus()) {
                            topAppsPill.requestFocus()
                        }
                    } else {
                        val cur = currentFocus
                        val focusedChild = dockRv.focusedChild
                        val focusedChildRemoved = focusedChild != null &&
                            dockRv.getChildAdapterPosition(focusedChild) == RecyclerView.NO_POSITION
                        if (cur == null || !cur.isShown || focusedChildRemoved) {
                            val first = dockRv.findViewHolderForLayoutPosition(0)?.itemView
                                ?: dockRv.getChildAt(0)?.takeIf {
                                    dockRv.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
                                }
                            if (first == null || !first.requestFocus()) {
                                topAppsPill.requestFocus()
                            }
                        }
                    }
                }
            }
        }
        fun schedulePostCommitFocusRecovery(targetHost: RecyclerView) {
            if (isDialogOpen || isIdleMode || reorderingPackage != null || !isActivityResumed) return
            targetHost.post {
                recoverFocus()
                val animator = targetHost.itemAnimator
                if (animator != null && animator.isRunning) {
                    animator.isRunning {
                        targetHost.post { recoverFocus() }
                    }
                }
            }
        }
        dockAdapter.submitList(dockItems, pinnedSet, hiddenSet) {
            onDockCommitted?.invoke()
            if (!showingAllAppsGrid) schedulePostCommitFocusRecovery(dockRv)
        }
        updateDockPaginationIndicator(dockItems.size, lastFocusedDockPosition)
        allAppsAdapter.submitList(filteredAllApps, pinnedSet, hiddenSet) {
            onAllAppsCommitted?.invoke()
            if (showingAllAppsGrid) schedulePostCommitFocusRecovery(allAppsGrid)
        }
        if (hasLoadedInstalledApps && dockItems.isNotEmpty() && reorderingPackage == null) {
            val snapshotCopy = dockItems.toList()
            dockSnapshotSaveJob?.cancel()
            dockSnapshotSaveJob = lifecycleScope.launch(Dispatchers.IO) {
                store.saveDockSnapshot(snapshotCopy)
            }
        }
        val visiblePackages = if (hasLoadedInstalledApps) {
            visible.mapTo(HashSet(visible.size)) { it.packageName }
        } else {
            null
        }
        renderAllAppsFolders(visiblePackages)
        if (::allAppsEmptyView.isInitialized) {
            val isEmpty = filteredAllApps.isEmpty()
            allAppsEmptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
            if (::allAppsEmptyResetBtn.isInitialized) {
                allAppsEmptyResetBtn.visibility = if (isEmpty && activeAppCategory != AppCategory.ALL) View.VISIBLE else View.GONE
            }
            if (isEmpty) {
                if (activeAppCategory == AppCategory.ALL) {
                    allAppsEmptyLabel.text = "No visible apps"
                    if (::allAppsEmptySubtitle.isInitialized) {
                        allAppsEmptySubtitle.text = "Check Hidden Apps or Kids-Safe settings in Glass Lab."
                    }
                } else {
                    allAppsEmptyLabel.text = "No ${activeAppCategory.label.lowercase(Locale.US)} apps installed"
                    if (::allAppsEmptySubtitle.isInitialized) {
                        allAppsEmptySubtitle.text = "Choose Filter above to switch categories or view All apps."
                    }
                }
            }
        }

        if (!hasInitialFocus && sorted.isNotEmpty() && !showingAllAppsGrid && !isDialogOpen && !isIdleMode) {
            if (currentFocus != null && currentFocus?.isShown == true) {
                hasInitialFocus = true
            } else {
                dockRv.post {
                    if (!isFinishing && !isDestroyed && !hasInitialFocus && !showingAllAppsGrid && !isDialogOpen && !isIdleMode) {
                        if (currentFocus != null && currentFocus?.isShown == true) {
                            hasInitialFocus = true
                            return@post
                        }
                        if (dockAdapter.itemCount > 0) {
                            val firstChild = dockRv.findViewHolderForAdapterPosition(0)?.itemView
                                ?: dockRv.getChildAt(0)?.takeIf {
                                    dockRv.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
                                }
                            if (firstChild != null && firstChild.requestFocus()) {
                                hasInitialFocus = true
                            }
                        }
                    }
                }
            }
        }

        val activeRv = if (showingAllAppsGrid) allAppsGrid else dockRv
        val focusedPos = activeRv.focusedChild?.let { activeRv.getChildAdapterPosition(it) }
            ?.takeIf { it != RecyclerView.NO_POSITION }
        val activeList = if (showingAllAppsGrid) filteredAllApps else sorted.take(dockCap)
        val refreshedFocused = focusedApp?.let { cur ->
            activeList.firstOrNull { it.packageName == cur.packageName }
        } ?: focusedPos?.let { activeList.getOrNull(it) } ?: activeList.firstOrNull()
        if (refreshedFocused != null) {
            updateHeroForApp(refreshedFocused)
        } else {
            focusedApp = null
            updateDockFloorGlow()
        }

        // Focus recovery is chained via dockAdapter / allAppsAdapter onCommitted callbacks above.
    }

    private fun launchApp(item: AppItem, showFailureToast: Boolean = true): Boolean {
        val effectiveTargetPkgs = resolveEffectiveTargetPackages(item)
        val hasAmbiguousLockedChooser = CustomShortcutTile.isShortcutPackage(item.packageName) &&
            hasAmbiguousSystemChooser(item.launchIntent, item.packageName) &&
            store.loadLockedPackages().isNotEmpty()
        val isLocked = store.isPackageLocked(item.packageName) ||
            effectiveTargetPkgs.any { store.isPackageLocked(it) } ||
            hasAmbiguousLockedChooser
        if (store.isParentalPinEnabled() && isLocked) {
            withParentalPinGate("Enter Parental PIN to open ${item.label}") {
                launchAppUnlocked(item, showFailureToast)
            }
            return true
        }
        return launchAppUnlocked(item, showFailureToast)
    }

    private fun launchAppUnlocked(item: AppItem, showFailureToast: Boolean = true): Boolean {
        val intent = Intent(item.launchIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { startActivity(intent) }
            .onSuccess {
                store.recordLaunch(item.packageName)
            }
            .onFailure {
                if (showFailureToast) {
                    showGlassHudToast("Cannot launch ${item.label}", isError = true, isSuccess = false)
                }
            }
            .isSuccess
    }

    private fun dismissActiveDialog() {
        appOptionsThumbJob?.cancel()
        appOptionsThumbJob = null
        val dlg = activeDialog
        if (dlg != null) {
            if (dlg is AuraDismissibleDialog) {
                runCatching { dlg.dismissImmediately(invokeCallerOnDismiss = false) }
            } else {
                dlg.setOnDismissListener(null)
                if (dlg.isShowing) {
                    runCatching { dlg.dismiss() }
                }
            }
        }
        activeDialog = null
        activeDialogIsLocalDrop = false
        isDialogOpen = false
        if (::overscanGuideOverlay.isInitialized) {
            overscanGuideOverlay.visibility = View.GONE
        }
    }

    // --- DOCK REORDER MODE ("Move Position") ---
    private fun startReorderMode(item: AppItem) {
        if (currentVisibleApps.none { it.packageName == item.packageName }) return
        preReorderPinnedSnapshot = store.loadPinned()
        preReorderSortMode = store.getSortMode()
        reorderingPackage = item.packageName
        dockAdapter.setReorderingPackage(item.packageName)
        handler.removeCallbacks(idleRunnable)
        if (showingAllAppsGrid) toggleAllAppsGrid(false)
        val installedPkgs = allApps.mapTo(HashSet()) { it.packageName }
        val visiblePkgs = currentVisibleApps.mapTo(HashSet()) { it.packageName }
        if (!visiblePkgs.contains(item.packageName)) {
            exitReorderMode(commit = false)
            return
        }
        val allPinned = (preReorderPinnedSnapshot ?: store.loadPinned()).filter { installedPkgs.contains(it) }
        val hiddenPinned = allPinned.filterNot { visiblePkgs.contains(it) }
        val dockCap = store.getDockCapacity()
        val pinned = allPinned.filter { visiblePkgs.contains(it) }.toMutableList()
        currentVisibleApps.take(dockCap).forEach { app ->
            if (!pinned.contains(app.packageName)) pinned.add(app.packageName)
        }
        val existingIdx = pinned.indexOf(item.packageName)
        if (existingIdx < 0) {
            pinned.add(0, item.packageName)
        } else if (existingIdx >= dockCap) {
            pinned.removeAt(existingIdx)
            pinned.add(0, item.packageName)
        }
        pinned.addAll(hiddenPinned)
        workingReorderPinned = pinned
        if (::dockFocusTitlePill.isInitialized) {
            dockFocusTitlePill.animate().cancel()
            dockFocusTitlePill.visibility = View.GONE
            dockFocusTitlePill.alpha = 0f
        }
        reorderBanner.visibility = View.VISIBLE
        updateRemoteKeyHintStrip(wake = false)
        renderApps(onDockCommitted = { focusDockPackage(item.packageName) })
    }

    private fun movePinnedPosition(pkg: String, delta: Int) {
        val installedPkgs = allApps.mapTo(HashSet()) { it.packageName }
        val visiblePkgs = currentVisibleApps.mapTo(HashSet()) { it.packageName }
        val allPinned = (workingReorderPinned ?: store.loadPinned()).filter { installedPkgs.contains(it) }
        val hiddenPinned = allPinned.filterNot { visiblePkgs.contains(it) }
        val pinned = allPinned.filter { visiblePkgs.contains(it) }.toMutableList()
        val idx = pinned.indexOf(pkg)
        if (idx < 0) return
        val maxIdx = minOf(pinned.lastIndex, (store.getDockCapacity() - 1).coerceAtLeast(0))
        val target = (idx + delta).coerceIn(0, maxIdx)
        if (target == idx) return
        val moved = pinned.removeAt(idx)
        pinned.add(target, moved)
        pinned.addAll(hiddenPinned)
        workingReorderPinned = pinned
        renderApps(onDockCommitted = { focusDockPackage(pkg) })
    }

    private fun focusDockPackage(pkg: String) {
        val pos = currentVisibleApps.take(store.getDockCapacity()).indexOfFirst { it.packageName == pkg }
        if (pos >= 0) {
            lastFocusedDockPosition = pos
            dockRv.scrollToPosition(pos)
            dockRv.post {
                if (isFinishing || isDestroyed || showingAllAppsGrid || isIdleMode) return@post
                val target = dockRv.findViewHolderForAdapterPosition(pos)?.itemView
                if (target != null) {
                    target.requestFocus()
                    updateDockFloorGlow()
                } else {
                    dockRv.post innerPost@{
                        if (isFinishing || isDestroyed || showingAllAppsGrid || isIdleMode) return@innerPost
                        dockRv.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                        updateDockFloorGlow()
                    }
                }
                dockRv.itemAnimator?.isRunning {
                    if (!isFinishing && !isDestroyed) updateDockFloorGlow()
                }
            }
        }
    }

    private fun exitReorderMode(commit: Boolean = false) {
        val movedPkg = reorderingPackage
        val staged = workingReorderPinned
        val snapshot = preReorderPinnedSnapshot
        val prevSort = preReorderSortMode
        reorderingPackage = null
        workingReorderPinned = null
        preReorderPinnedSnapshot = null
        preReorderSortMode = null
        dockAdapter.setReorderingPackage(null)
        reorderBanner.visibility = View.GONE
        if (commit && staged != null) {
            if (store.getSortMode() != SortMode.CUSTOM) {
                store.setSortMode(SortMode.CUSTOM)
                updateSortPillLabel()
            }
            store.savePinned(staged)
            renderApps(onDockCommitted = {
                if (movedPkg != null) focusDockPackage(movedPkg)
            })
            showGlassHudToast("Dock order saved", isError = false, isSuccess = true)
        } else if (snapshot != null) {
            if (prevSort != null && store.getSortMode() != prevSort) {
                store.setSortMode(prevSort)
                updateSortPillLabel()
            }
            store.savePinned(snapshot)
            renderApps(onDockCommitted = {
                if (movedPkg != null) focusDockPackage(movedPkg)
            })
        }
        updateRemoteKeyHintStrip(wake = true)
        resetIdleTimer()
    }

    // --- SCREEN 4: APP OPTIONS QUICK MENU ---
    private fun showAppOptions(item: AppItem) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
            withParentalPinGate("Enter Parental PIN to manage app options") {
                showAppOptionsUnlocked(item)
            }
            return
        }
        showAppOptionsUnlocked(item)
    }

    private fun showAppOptionsUnlocked(item: AppItem) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        val pinned = if (allApps.isEmpty()) {
            store.loadPinned().toMutableList()
        } else {
            val installedPkgs = allApps.mapTo(HashSet()) { it.packageName }
            store.loadPinned().filter { installedPkgs.contains(it) }.toMutableList()
        }
        val hidden = store.loadHidden()
        val isPinned = pinned.contains(item.packageName)
        val isHidden = hidden.contains(item.packageName)

        isDialogOpen = true
        handler.removeCallbacks(idleRunnable)
        val fallbackAccent = LiquidGlassEngine.accentColor
        appOptionsThumbJob = lifecycleScope.launch {
            val currentJob = coroutineContext[Job]
            var loadedThumb: android.graphics.drawable.Drawable? = null
            var ownsThumbBitmap = false
            var dialogShown = false
            try {
                withContext(Dispatchers.IO) {
                    try {
                        val brandBanner = BrandBannerFactory.getBrandBanner(applicationContext, item.packageName, item.label)
                            ?: repo.loadBanner(item.packageName, item.launchIntent.component)
                        if (brandBanner != null) {
                            loadedThumb = brandBanner
                            ownsThumbBitmap = false
                        } else {
                            val icon = repo.loadIcon(item.packageName, item.launchIntent.component)
                            val dom = BrandBannerFactory.getBrandGlowColor(item.packageName, item.label)
                                ?: BrandBannerFactory.extractDominantColor(item.packageName, icon, fallbackAccent)
                            val darkIcon = BrandBannerFactory.isDarkIcon(item.packageName, icon)
                            loadedThumb = BrandBannerFactory.createSideloadThumbnailBanner(applicationContext, icon, dom, darkIcon)
                            ownsThumbBitmap = true
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Fall back to empty thumbnail on decode failure
                    }
                }
                if (isFinishing || isDestroyed || !isActivityResumed || isIdleMode) {
                    return@launch
                }
                val thumb = loadedThumb
                var createdDialog: Dialog? = null
                createdDialog = AppOptionsDialog.show(
                context = this@MainActivity,
                item = item,
                thumbnail = thumb,
                isPinned = isPinned,
                isHidden = isHidden,
                onOpenApp = { launchApp(item) },
                onTogglePin = {
                    val curPinned = if (allApps.isEmpty()) {
                        store.loadPinned().toMutableList()
                    } else {
                        val curInstalled = allApps.mapTo(HashSet()) { it.packageName }
                        store.loadPinned().filter { curInstalled.contains(it) }.toMutableList()
                    }
                    val wasPinned = curPinned.contains(item.packageName)
                    if (wasPinned) {
                        curPinned.remove(item.packageName)
                    } else {
                        curPinned.add(0, item.packageName)
                        if (store.getSortMode() != SortMode.CUSTOM) {
                            store.setSortMode(SortMode.CUSTOM)
                            updateSortPillLabel()
                        }
                    }
                    store.savePinned(curPinned)
                    renderApps()
                },
                onMovePosition = { startReorderMode(item) },
                onToggleHide = {
                    val curHidden = store.loadHidden()
                    if (curHidden.contains(item.packageName)) {
                        curHidden.remove(item.packageName)
                    } else {
                        curHidden.add(item.packageName)
                    }
                    store.saveHidden(curHidden)
                    renderApps()
                },
                recycleThumbnailOnDismiss = ownsThumbBitmap,
                hasCustomBanner = repo.hasCustomBanner(item.packageName),
                onResetCustomBanner = {
                    repo.deleteCustomBanner(item.packageName)
                    BrandBannerFactory.evictBanner(item.packageName)
                    renderApps()
                    showGlassHudToast("Custom banner reset", isError = false, isSuccess = true)
                },
                onAddToFolder = {
                    openAddToFolderDialog(item)
                },
                isLocked = store.isPackageLocked(item.packageName),
                onToggleLock = {
                    toggleAppLockWithPin(item)
                },
                onDismiss = {
                    if (activeDialog === createdDialog) {
                        activeDialog = null
                        isDialogOpen = false
                        restoreFocusAfterDialog()
                        updateRemoteKeyHintStrip(wake = true)
                        resetIdleTimer()
                    }
                }
            )
                if (createdDialog.isShowing) {
                    activeDialog = createdDialog
                    dialogShown = true
                }
            } finally {
                val isCurrentJob = appOptionsThumbJob === currentJob
                if (isCurrentJob) {
                    appOptionsThumbJob = null
                }
                if (!dialogShown) {
                    if (ownsThumbBitmap) {
                        val bmp = (loadedThumb as? BitmapDrawable)?.bitmap
                        if (bmp != null && !bmp.isRecycled) runCatching { bmp.recycle() }
                    }
                    if (isCurrentJob && activeDialog == null) {
                        isDialogOpen = false
                        resetIdleTimer()
                    }
                }
            }
        }
    }

    // --- SCREEN 2: ALL APPS GRID TOGGLE (200ms fade) ---
    private fun toggleAllAppsGrid(show: Boolean) {
        if (showingAllAppsGrid == show && (show == (allAppsOverlay.visibility == View.VISIBLE))) return
        if (show && reorderingPackage != null) exitReorderMode()
        if (isDialogOpen) dismissActiveDialog()
        showingAllAppsGrid = show
        updateRemoteKeyHintStrip(wake = true)
        allAppsOverlay.animate().cancel()
        mainChrome.animate().cancel()
        if (show) {
            updateClock()
            handler.removeCallbacks(idleRunnable)
            mainChrome.clearFocus()
            mainChrome.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            allAppsOverlay.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            allAppsBackdrop.invalidate()
            mainChrome.animate()
                .scaleX(0.985f)
                .scaleY(0.985f)
                .alpha(0.76f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
            allAppsOverlay.visibility = View.VISIBLE
            allAppsOverlay.alpha = 0f
            allAppsOverlay.scaleX = 1.015f
            allAppsOverlay.scaleY = 1.015f
            allAppsOverlay.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
            allAppsGrid.scrollToPosition(0)
            allAppsGrid.post {
                if (isFinishing || isDestroyed || !showingAllAppsGrid) return@post
                val first = allAppsGrid.findViewHolderForAdapterPosition(0)?.itemView
                    ?: allAppsGrid.getChildAt(0)?.takeIf {
                        allAppsGrid.getChildAdapterPosition(it) != RecyclerView.NO_POSITION
                    }
                if (first == null || !first.requestFocus()) {
                    if (allAppsAdapter.itemCount <= 0 && ::allAppsEmptyResetBtn.isInitialized && allAppsEmptyResetBtn.visibility == View.VISIBLE) {
                        allAppsEmptyResetBtn.requestFocus()
                    } else {
                        allAppsSortPill.requestFocus()
                    }
                }
            }
        } else {
            allAppsOverlay.clearFocus()
            allAppsOverlay.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            mainChrome.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            mainChrome.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
            allAppsOverlay.animate()
                .alpha(0f)
                .scaleX(1.015f)
                .scaleY(1.015f)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    if (!showingAllAppsGrid) {
                        allAppsOverlay.visibility = View.GONE
                        allAppsOverlay.scaleX = 1f
                        allAppsOverlay.scaleY = 1f
                    }
                }.start()
            if (reorderingPackage == null) {
                dockRv.post {
                    if (isFinishing || isDestroyed || showingAllAppsGrid || isDialogOpen || isIdleMode || reorderingPackage != null) return@post
                    focusLastDockTile()
                }
            }
            resetIdleTimer()
        }
    }

    private fun focusActiveMainContent() {
        if (showingAllAppsGrid) {
            focusAllAppsFirstTile()
            return
        }
        focusLastDockTile()
    }

    // --- DIRECT ANDROID SYSTEM & WI-FI SETTINGS (JIO STB SAFETY) ---
    private fun openSystemSettings() {
        if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
            withParentalPinGate("Enter Parental PIN to open Android Settings") {
                openSystemSettingsUnlocked()
            }
            return
        }
        openSystemSettingsUnlocked()
    }

    private fun openSystemSettingsUnlocked() {
        val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }.onFailure {
            val tvFallback = packageManager.getLeanbackLaunchIntentForPackage("com.android.tv.settings")
                ?: packageManager.getLaunchIntentForPackage("com.android.tv.settings")
                ?: packageManager.getLeanbackLaunchIntentForPackage("com.jio.stb.settings")
                ?: packageManager.getLaunchIntentForPackage("com.jio.stb.settings")
                ?: packageManager.getLaunchIntentForPackage("com.iwedia.ui.rjio.settings")
                ?: packageManager.getLaunchIntentForPackage("com.android.settings")
            if (tvFallback != null) {
                tvFallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { startActivity(tvFallback) }.onFailure {
                    showGlassHudToast("Unable to open Android Settings", isError = true, isSuccess = false)
                }
            } else {
                showGlassHudToast("Unable to open Android Settings", isError = true, isSuccess = false)
            }
        }
    }

    private fun applyOverscanPadding(percent: Int, forceResize: Boolean = false) {
        val dm = resources.displayMetrics
        val (padX, padY) = PrefsStore.computeOverscanPx(dm.widthPixels, dm.heightPixels, percent)
        val changed = overscanPadX != padX || overscanPadY != padY
        overscanPadX = padX
        overscanPadY = padY
        if (::overscanGuideOverlay.isInitialized) {
            overscanGuideOverlay.setOverscanInsets(padX, padY, percent.coerceIn(0, PrefsStore.MAX_OVERSCAN_PERCENT))
        }
        if (::topNavCapsule.isInitialized) {
            applySafeAreaMargins(forceResize = forceResize || changed)
        }
    }

    private fun applySafeAreaMargins(forceResize: Boolean) {
        val effLeft = systemInsetLeft + overscanPadX
        val effTop = systemInsetTop + overscanPadY
        val effRight = systemInsetRight + overscanPadX
        val effBottom = systemInsetBottom + overscanPadY
        val isRtl = (if (::mainChrome.isInitialized) mainChrome.layoutDirection else resources.configuration.layoutDirection) == View.LAYOUT_DIRECTION_RTL
        val effStart = if (isRtl) effRight else effLeft
        val effEnd = if (isRtl) effLeft else effRight

        val topPad = if (effTop > 0) dp(16) + effTop else dp(24)
        val idleBottomPad = if (effBottom > 0) dp(20) + effBottom else dp(36)

        (topNavCapsule.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetTop = if (effTop > 0) dp(12) + effTop else dp(20)
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop
                topNavCapsule.layoutParams = lp
            }
        }
        (topStatusCapsule.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetTop = if (effTop > 0) dp(12) + effTop else dp(20)
            val targetEnd = dp(28) + effEnd
            if (lp.topMargin != targetTop || lp.marginEnd != targetEnd) {
                lp.topMargin = targetTop
                lp.marginEnd = targetEnd
                topStatusCapsule.layoutParams = lp
            }
        }
        (dockFooterBox.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val targetStart = dp(28) + effStart
            val targetEnd = dp(28) + effEnd
            val targetBottom = if (effBottom > 0) dp(24) + effBottom else dp(30)
            if (lp.marginStart != targetStart || lp.marginEnd != targetEnd || lp.bottomMargin != targetBottom) {
                lp.marginStart = targetStart
                lp.marginEnd = targetEnd
                lp.bottomMargin = targetBottom
                dockFooterBox.layoutParams = lp
            }
        }
        if (::hudToastPill.isInitialized) {
            (hudToastPill.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val targetBottom = dp(164) + effBottom
                if (lp.bottomMargin != targetBottom) {
                    lp.bottomMargin = targetBottom
                    hudToastPill.layoutParams = lp
                }
            }
        }
        if (::remoteKeyHintStrip.isInitialized) {
            (remoteKeyHintStrip.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val targetEnd = dp(28) + effEnd
                val targetBottom = if (effBottom > 0) dp(4) + effBottom else dp(6)
                if (lp.marginEnd != targetEnd || lp.bottomMargin != targetBottom) {
                    lp.marginEnd = targetEnd
                    lp.bottomMargin = targetBottom
                    remoteKeyHintStrip.layoutParams = lp
                }
            }
        }
        allAppsHeader.setPadding(
            dp(48) + effLeft,
            topPad,
            dp(48) + effRight,
            dp(12)
        )
        (allAppsGridHost.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            val targetStart = dp(36) + effStart
            val targetEnd = dp(36) + effEnd
            if (lp.marginStart != targetStart || lp.marginEnd != targetEnd) {
                lp.marginStart = targetStart
                lp.marginEnd = targetEnd
                allAppsGridHost.layoutParams = lp
            }
        }
        allAppsGrid.setPadding(
            dp(12),
            dp(18),
            dp(12),
            dp(32) + effBottom
        )
        idleOverlay.setPadding(
            dp(48) + effLeft,
            topPad,
            dp(48) + effRight,
            idleBottomPad
        )
        if (forceResize) {
            updateDockAndGridDimensions()
        }
    }

    private fun openWifiSettings() {
        if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
            withParentalPinGate("Enter Parental PIN to open Wi-Fi settings") {
                openWifiSettingsUnlocked()
            }
            return
        }
        openWifiSettingsUnlocked()
    }

    private fun openWifiSettingsUnlocked() {
        val wifiIntent = Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(wifiIntent) }.onFailure {
            openSystemSettingsUnlocked()
        }
    }

    private fun openBluetoothSettings() {
        if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
            withParentalPinGate("Enter Parental PIN to open Bluetooth settings") {
                openBluetoothSettingsUnlocked()
            }
            return
        }
        openBluetoothSettingsUnlocked()
    }

    private fun openBluetoothSettingsUnlocked() {
        val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(btIntent); true }.getOrDefault(false)) return
        val tvAccessoryIntent = Intent().apply {
            setClassName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { startActivity(tvAccessoryIntent); true }.getOrDefault(false)) return
        openSystemSettingsUnlocked()
    }

    private fun openAccessibilitySettingsUnlocked() {
        val a11yIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(a11yIntent) }.onFailure {
            openSystemSettingsUnlocked()
        }
    }

    private fun openHomeLauncherSwitcherUnlocked() {
        val homeSettings = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(homeSettings); true }.getOrDefault(false)) return
        if (HomeOverrideBridge.IS_SUPPORTED) {
            val a11yIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { startActivity(a11yIntent); true }.getOrDefault(false)) {
                showGlassHudToast(
                    "Enable 'VelvetTV Jio STB Home Override' in Accessibility",
                    isError = false,
                    isSuccess = false
                )
                return
            }
        } else {
            showGlassHudToast(
                "JioOS hides Default Home — use Jio STB Override build or ADB",
                isError = false,
                isSuccess = false
            )
        }
        openSystemSettingsUnlocked()
    }

    // --- SCREEN 3: GLASS LAB STUDIO ---
    private fun openGlassLab() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
            withParentalPinGate("Enter Parental PIN to open Glass Lab Studio") {
                openGlassLabUnlocked()
            }
            return
        }
        openGlassLabUnlocked()
    }

    private fun openGlassLabUnlocked() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = GlassLabDialog.show(
            context = this,
            store = store,
            onConfigChanged = { cfg ->
                clearSafeModeSession()
                applyLayoutConfig(cfg)
            },
            onPickCustomWallpaper = {
                runCatching { wallpaperPicker.launch(arrayOf("image/*")) }
                    .onFailure { showGlassHudToast("No file picker found on TV box", isError = true, isSuccess = false) }
            },
            onOpenSystemSettings = { openSystemSettingsUnlocked() },
            onOpenWifiSettings = { openWifiSettingsUnlocked() },
            onOpenBluetoothSettings = { openBluetoothSettingsUnlocked() },
            onOpenAccessibilitySettings = { openAccessibilitySettingsUnlocked() },
            onSwitchHomeLauncher = { openHomeLauncherSwitcherUnlocked() },
            onOverscanChanged = { pct -> applyOverscanPadding(pct) },
            onOverscanPreviewActive = { active ->
                if (::overscanGuideOverlay.isInitialized) {
                    overscanGuideOverlay.visibility = if (active) View.VISIBLE else View.GONE
                }
            },
            onShowHiddenChanged = { renderApps() },
            onOpenLocalDrop = { openLocalDropDialog() },
            onConfigureWeatherCity = { openWeatherCityDialog() },
            onConfigureRemoteShortcuts = { openRemoteShortcutsDialog() },
            onCheckUpdates = { openUpdateDialog() },
            onForce50HzChanged = { enabled ->
                TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = enabled)
            },
            onReduceMotionChanged = { enabled ->
                TvDisplayMotion.reduceMotionPreference = enabled
                syncRecyclerViewMotion()
            },
            onDockCapacityChanged = {
                renderApps()
            },
            onOpenProfiles = { openProfileSwitcherDialog() },
            onConfigureParentalPin = { openParentalPinConfigureDialog() },
            onUiSoundModeChanged = { mode ->
                if (::soundFeedback.isInitialized) {
                    soundFeedback.mode = mode
                    soundFeedback.prepareAsync(lifecycleScope)
                }
            },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }


    // --- POWER TOOLS: WI-FI DROP, WEATHER CITY, REMOTE SHORTCUTS, OTA UPDATES ---
    private fun executeRemoteShortcut(target: String): Boolean {
        val clean = target.trim()
        if (clean.isEmpty() || clean == PrefsStore.SHORTCUT_NONE) return false
        return when (clean) {
            PrefsStore.SHORTCUT_GLASS_LAB -> {
                openGlassLab()
                true
            }
            PrefsStore.SHORTCUT_ALL_APPS -> {
                toggleAllAppsGrid(!showingAllAppsGrid)
                true
            }
            PrefsStore.SHORTCUT_SEARCH -> {
                openTvSearch()
                true
            }
            PrefsStore.SHORTCUT_ZEN_MODE -> {
                val toggleZenMode = {
                    if (isSafeModeSession) {
                        val next = LiquidGlassEngine.config.copy(oneLineMode = !LiquidGlassEngine.config.oneLineMode)
                        LiquidGlassEngine.applyConfigAsync(this, next)
                        applyLayoutConfig(next)
                    } else {
                        val cur = store.loadGlassConfig()
                        val next = cur.copy(oneLineMode = !cur.oneLineMode)
                        store.saveGlassConfig(next)
                        LiquidGlassEngine.applyConfigAsync(this, next)
                        applyLayoutConfig(next)
                    }
                }
                if (store.isParentalPinEnabled() && store.getActiveProfile().isKidsSafe) {
                    withParentalPinGate("Enter Parental PIN to toggle Zen Mode", toggleZenMode)
                } else {
                    toggleZenMode()
                }
                true
            }
            PrefsStore.SHORTCUT_IDLE_NOW -> {
                if (!isIdleMode) enterIdleMode()
                true
            }
            PrefsStore.SHORTCUT_QUICK_CONTROLS -> {
                openGlassLab()
                true
            }
            PrefsStore.SHORTCUT_BLUETOOTH -> {
                openBluetoothSettings()
                true
            }
            else -> {
                val pkg = clean.removePrefix("app:").trim()
                val match = filterAppsForActiveProfile(allApps).firstOrNull { it.packageName == pkg }
                if (match != null) {
                    launchApp(match)
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun openLocalDropDialog() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = LocalDropDialog.show(
            context = this,
            apps = allApps,
            onWallpaperUploaded = { file ->
                if (isFinishing || isDestroyed) return@show
                clearSafeModeSession()
                val uriStr = Uri.fromFile(file).toString()
                val next = store.loadGlassConfig().copy(customWallpaperUri = uriStr)
                store.saveGlassConfig(next)
                LiquidGlassEngine.applyConfigAsync(applicationContext, next)
                applyLayoutConfig(next)
                showGlassHudToast("Wallpaper applied from Wi-Fi Drop", isError = false, isSuccess = true)
            },
            onBannerUploaded = { pkg, _ ->
                if (isFinishing || isDestroyed) return@show
                repo.evictPackage(pkg)
                BrandBannerFactory.evictBanner(pkg)
                renderApps()
                showGlassHudToast("Custom banner applied", isError = false, isSuccess = true)
            },
            store = store,
            onBackupRestored = {
                if (isFinishing || isDestroyed) return@show
                clearSafeModeSession()
                val restored = store.loadGlassConfig()
                cachedPinnedSet = store.loadPinned().toSet()
                activeAppCategory = store.loadLastAppCategory()
                TvDisplayMotion.reduceMotionPreference = store.isReduceMotionEnabled()
                syncRecyclerViewMotion()
                TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
                LiquidGlassEngine.applyConfigAsync(applicationContext, restored)
                applyLayoutConfig(restored)
                applyOverscanPadding(store.getOverscanInsetPercent())
                if (::soundFeedback.isInitialized) {
                    soundFeedback.mode = store.getUiSoundMode()
                    soundFeedback.prepareAsync(lifecycleScope)
                }
                updateProfileBadge()
                updateCategoryPillLabel()
                updateSortPillLabel()
                cachedTempC = weatherRepo.getCachedTempC()
                updateClock()
                refreshWeatherAsync(force = true)
                repo.evictCustomShortcuts()
                shortcutResolutionCache.clear()
                reloadApps()
                showGlassHudToast("Launcher backup restored", isError = false, isSuccess = true)
            },
            onThemeRestored = {
                if (isFinishing || isDestroyed) return@show
                clearSafeModeSession()
                val restored = store.loadGlassConfig()
                LiquidGlassEngine.applyConfigAsync(applicationContext, restored)
                applyLayoutConfig(restored)
                showGlassHudToast("Theme preset applied", isError = false, isSuccess = true)
            },
            onShortcutChanged = {
                if (isFinishing || isDestroyed) return@show
                repo.evictCustomShortcuts()
                shortcutResolutionCache.clear()
                reloadApps()
            },
            onNoteUpdated = {
                if (isFinishing || isDestroyed) return@show
                if (::idleAmbientCaption.isInitialized) {
                    val liveCfg = LiquidGlassEngine.config
                    idleAmbientCaption.text = resolveIdleAmbientCaption(
                        slideshowWallpaperId ?: liveCfg.wallpaperId,
                        slideshowWallpaperId == null && !liveCfg.customWallpaperUri.isNullOrBlank()
                    )
                }
                showGlassHudToast("Living-room note updated", isError = false, isSuccess = true)
            },
            diagnosticsProvider = {
                val appCtx = applicationContext
                val counts = allApps.toList().groupingBy { it.category }.eachCount()
                val dm = appCtx.resources.displayMetrics
                val liveCacheKb = (if (::repo.isInitialized) repo.currentCacheSizeKb() else 0) +
                    BrandBannerFactory.currentCacheSizeKb()
                val input = DiagnosticsReportBuilder.captureFromDevice(
                    context = appCtx,
                    store = store,
                    appCountsByCategory = counts,
                    iconCacheKb = liveCacheKb,
                    displayWidthPx = dm.widthPixels,
                    displayHeightPx = dm.heightPixels
                )
                DiagnosticsReportBuilder.buildAnonymizedJson(input).toString(2)
            },
            appsProvider = { allApps },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    activeDialogIsLocalDrop = false
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
            activeDialogIsLocalDrop = true
        } else {
            activeDialog = null
            activeDialogIsLocalDrop = false
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openWeatherCityDialog() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = WeatherCityDialog.show(
            context = this,
            currentManualCity = store.loadManualCity(),
            savedIpCity = store.loadSavedCity(),
            onSaveCity = { city ->
                store.saveManualCity(city)
                cachedTempC = null
                updateClock()
                refreshWeatherAsync(force = true)
                val msg = if (city.isNullOrBlank()) {
                    "Weather set to Auto (IP Location)"
                } else {
                    "Weather city set to $city"
                }
                showGlassHudToast(msg, isError = false, isSuccess = true)
            },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openRemoteShortcutsDialog() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = RemoteShortcutsDialog.show(
            context = this,
            store = store,
            apps = allApps,
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openUpdateDialog() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()

        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = UpdateDialog.show(
            context = this,
            release = updateRepo.getCachedAvailableUpdate(),
            updateRepo = updateRepo,
            coroutineScope = lifecycleScope,
            isHostResumed = { isActivityResumed && !isFinishing && !isDestroyed },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    // =========================================================================
    // JIO STB COORDINATORS: PROFILES, PARENTAL PIN, FOLDERS
    // =========================================================================

    private fun updateTopStatusFocusChain() {
        if (!::topSearchBtn.isInitialized || !::topLabBtn.isInitialized) return
        val statusViews = buildList<View> {
            add(topProfilePill)
            add(topWifiPill)
            add(topBtPill)
            add(topGearBtn)
            add(topLabBtn)
        }
        topSearchBtn.nextFocusRightId = statusViews.first().id
        statusViews.forEachIndexed { idx, view ->
            view.nextFocusLeftId = if (idx == 0) topSearchBtn.id else statusViews[idx - 1].id
            view.nextFocusRightId = if (idx == statusViews.lastIndex) view.id else statusViews[idx + 1].id
        }
    }

    private fun updateProfileBadge() {
        if (!::topProfileLabel.isInitialized || !::store.isInitialized) return
        val profile = store.getActiveProfile()
        topProfileLabel.text = if (profile.isKidsSafe) "${profile.name} · Kids" else profile.name
        topProfilePill.contentDescription = if (profile.isKidsSafe) {
            "Active profile ${profile.name}, Kids-Safe enabled. Press OK to switch profile."
        } else {
            "Active profile ${profile.name}. Press OK to switch profile."
        }
    }

    private fun withParentalPinGate(reason: String, onVerified: () -> Unit) {
        if (!store.isParentalPinEnabled()) {
            onVerified()
            return
        }
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = ParentalPinDialog.show(
            context = this,
            store = store,
            mode = ParentalPinDialog.Mode.VERIFY,
            reasonSubtitle = reason,
            onVerified = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                }
                resetIdleTimer()
                onVerified()
                if (activeDialog == null && !isDialogOpen && !isFinishing && !isDestroyed) {
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                }
            },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openParentalPinConfigureDialog() {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = ParentalPinDialog.show(
            context = this,
            store = store,
            mode = ParentalPinDialog.Mode.CONFIGURE,
            onPinChanged = { _ ->
                updateProfileBadge()
            },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openProfileSwitcherDialog(
        pinVerifiedForSession: Boolean = false,
        initialEditProfileId: String? = null,
        initialCreateNew: Boolean = false
    ) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = ProfileSwitcherDialog.show(
            context = this,
            store = store,
            onProfileChanged = { profile ->
                applyActiveProfileUi(profile)
            },
            onRequirePin = { reason, onVerified ->
                withParentalPinGate(reason, onVerified)
            },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            },
            pinVerifiedForSession = pinVerifiedForSession,
            initialEditProfileId = initialEditProfileId,
            initialCreateNew = initialCreateNew,
            onRequirePinForAction = { reason, editProfileId, createNew ->
                withParentalPinGate(reason) {
                    openProfileSwitcherDialog(
                        pinVerifiedForSession = true,
                        initialEditProfileId = editProfileId,
                        initialCreateNew = createNew
                    )
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun applyActiveProfileUi(profile: LauncherProfile) {
        clearSafeModeSession()
        val cfg = store.loadGlassConfig()
        cachedPinnedSet = store.loadPinned().toSet()
        LiquidGlassEngine.applyConfigAsync(applicationContext, cfg)
        applyLayoutConfig(cfg)
        updateProfileBadge()
        renderApps()
        showGlassHudToast(
            if (profile.isKidsSafe) "Switched to ${profile.name} (Kids-Safe)" else "Switched to ${profile.name}",
            isError = false,
            isSuccess = true
        )
    }

    private fun toggleAppLockWithPin(item: AppItem) {
        val currentlyLocked = store.isPackageLocked(item.packageName)
        if (!store.isParentalPinEnabled()) {
            showGlassHudToast("Set a 4-digit Parental PIN first", isError = false, isSuccess = false)
            openParentalPinConfigureDialog()
            return
        }
        val reason = if (currentlyLocked) {
            "Enter Parental PIN to unlock ${item.label}"
        } else {
            "Enter Parental PIN to lock ${item.label}"
        }
        withParentalPinGate(reason) {
            store.setPackageLocked(item.packageName, !currentlyLocked)
            renderApps()
            showGlassHudToast(
                if (currentlyLocked) "${item.label} unlocked" else "${item.label} locked with PIN",
                isError = false,
                isSuccess = true
            )
        }
    }

    private fun renderAllAppsFolders(visiblePackages: Set<String>? = null) {
        if (!::allAppsFoldersRow.isInitialized || !::allAppsFoldersScroll.isInitialized) return
        val activeProfile = store.getActiveProfile()
        val showHidden = store.isShowHidden() && !activeProfile.isKidsSafe
        val hiddenSet = if (showHidden) emptySet() else store.loadHidden()
        val lockedSet = if (activeProfile.isKidsSafe) store.loadLockedPackages() else emptySet()
        val visibleInstalledPkgs = visiblePackages ?: if (hasLoadedInstalledApps) {
            allApps.filterNot { app ->
                isAppBlockedForCurrentVisibility(app, hiddenSet, lockedSet, showHidden, activeProfile.isKidsSafe)
            }.mapTo(HashSet()) { it.packageName }
        } else {
            null
        }
        fun effectiveVisibleCount(folder: AppFolder): Int {
            val visible = folder.visiblePackages(hiddenSet, lockedSet, activeProfile.isKidsSafe)
            return if (visibleInstalledPkgs != null) visible.count { it in visibleInstalledPkgs } else visible.size
        }
        val visibleFolders = store.loadAppFolders().filter { folder ->
            if (folder.packages.isEmpty()) !activeProfile.isKidsSafe else effectiveVisibleCount(folder) > 0
        }
        val nextFoldersSig = visibleFolders.map { Triple(it.id, it.name, effectiveVisibleCount(it)) }
        if (nextFoldersSig == lastRenderedFoldersSig) {
            return
        }
        lastRenderedFoldersSig = nextFoldersSig
        val hadFolderFocus = allAppsFoldersRow.hasFocus() || allAppsFoldersScroll.hasFocus()
        var focusedIndex = -1
        var focusedFolderId: String? = null
        if (hadFolderFocus) {
            for (i in 0 until allAppsFoldersRow.childCount) {
                val child = allAppsFoldersRow.getChildAt(i)
                if (child.isFocused || child.hasFocus()) {
                    focusedIndex = i
                    focusedFolderId = child.tag as? String
                    break
                }
            }
        }
        allAppsFoldersRow.removeAllViews()
        if (visibleFolders.isEmpty()) {
            allAppsFoldersScroll.visibility = View.GONE
            if (hadFolderFocus && !isDialogOpen && !isIdleMode && showingAllAppsGrid) {
                allAppsSortPill.requestFocus()
            }
            return
        }
        allAppsFoldersScroll.visibility = View.VISIBLE
        val folderPills = mutableListOf<View>()
        visibleFolders.forEach { folder ->
            val count = effectiveVisibleCount(folder)
            val pill = LiquidGlassView(this).apply {
                id = View.generateViewId()
                tag = folder.id
                overrideCornerRadiusDp = 999f
                focusScale = 1.06f
                focusLiftDp = 2f
                showTopSpecularGlint = true
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                contentDescription = "${folder.name} folder, $count apps"
                setPadding(dp(14), dp(0), dp(14), dp(0))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply {
                    marginEnd = dp(10)
                }
                setOnClickListener { openFolderDialog(folder) }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                allAppsSortPill.requestFocus()
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                focusAllAppsFirstTile()
                                true
                            }
                            else -> false
                        }
                    } else false
                }
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val folderIconView = ImageView(this).apply {
                setImageDrawable(PrismIcons.drawable(PrismIcons.Type.FOLDER, AuraDesignSystem.ACCENT_GOLD_SOFT, dp(15)))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(7) }
            }
            val folderLabelView = TextView(this).apply {
                text = "${folder.name} ($count)"
                setTextColor(AuraDesignSystem.TEXT_PRIMARY)
                textSize = 13.5f
                typeface = AuraDesignSystem.TYPE_MEDIUM
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            pill.setOnFocusChangeListener { v, hasFocus ->
                pill.isLuminousPill = hasFocus
                folderLabelView.setTextColor(if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.TEXT_PRIMARY)
                folderLabelView.typeface = if (hasFocus) AuraDesignSystem.TYPE_BOLD else AuraDesignSystem.TYPE_MEDIUM
                folderIconView.drawable?.mutate()?.setTint(
                    if (hasFocus) AuraDesignSystem.TEXT_ON_LIGHT else AuraDesignSystem.ACCENT_GOLD_SOFT
                )
                if (hasFocus) {
                    val targetX = (v.left - dp(24)).coerceAtLeast(0)
                    allAppsFoldersScroll.smoothScrollTo(targetX, 0)
                }
            }
            inner.addView(folderIconView)
            inner.addView(folderLabelView)
            pill.addView(inner)
            AuraDesignSystem.applyRoleDelegate(pill, "android.widget.Button")
            allAppsFoldersRow.addView(pill)
            folderPills.add(pill)
        }
        folderPills.forEachIndexed { idx, view ->
            view.nextFocusLeftId = if (idx == 0) view.id else folderPills[idx - 1].id
            view.nextFocusRightId = if (idx == folderPills.lastIndex) view.id else folderPills[idx + 1].id
        }
        if (hadFolderFocus && folderPills.isNotEmpty() && !isDialogOpen && !isIdleMode && showingAllAppsGrid) {
            val matchedIndex = focusedFolderId?.let { id ->
                visibleFolders.indexOfFirst { it.id == id }
            }?.takeIf { it >= 0 }
            val restoreIndex = matchedIndex ?: focusedIndex.coerceIn(0, folderPills.lastIndex)
            folderPills[restoreIndex].requestFocus()
        }
    }

    private fun openFolderDialog(folder: AppFolder) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        val activeProfile = store.getActiveProfile()
        val showHidden = store.isShowHidden() && !activeProfile.isKidsSafe
        val hiddenSet = store.loadHidden()
        val lockedSet = if (activeProfile.isKidsSafe) store.loadLockedPackages() else emptySet()
        val visibleFolderApps = allApps.filterNot { app ->
            isAppBlockedForCurrentVisibility(app, hiddenSet, lockedSet, showHidden, activeProfile.isKidsSafe)
        }
        var createdDialog: Dialog? = null
        createdDialog = FolderOverlayDialog.showFolder(
            context = this,
            store = store,
            folder = folder,
            installedApps = visibleFolderApps,
            isKidsSafe = activeProfile.isKidsSafe,
            onLaunchApp = { app -> launchApp(app) },
            onFoldersUpdated = { renderAllAppsFolders() },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }

    private fun openAddToFolderDialog(item: AppItem) {
        if (isFinishing || isDestroyed || !isActivityResumed) return
        if (reorderingPackage != null) exitReorderMode(commit = false)
        captureFocusBeforeDialog()
        dismissActiveDialog()
        isDialogOpen = true
        updateRemoteKeyHintStrip(wake = false)
        handler.removeCallbacks(idleRunnable)
        var createdDialog: Dialog? = null
        createdDialog = FolderOverlayDialog.showAddToFolderPicker(
            context = this,
            store = store,
            item = item,
            onFoldersUpdated = { renderAllAppsFolders() },
            onDismiss = {
                if (activeDialog === createdDialog) {
                    activeDialog = null
                    isDialogOpen = false
                    restoreFocusAfterDialog()
                    updateRemoteKeyHintStrip(wake = true)
                    resetIdleTimer()
                }
            }
        )
        if (createdDialog.isShowing) {
            activeDialog = createdDialog
        } else {
            activeDialog = null
            isDialogOpen = false
            resetIdleTimer()
        }
    }


    // =========================================================================
    // TRACK D: HUD TOAST, EXACT FOCUS RESTORATION, FRAME METRICS & TV CHROME
    // =========================================================================

    private fun attachFrameMetricsListener() {
        if (frameMetricsListener != null) return
        val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, dropCount ->
            val totalMs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000f
            val thresholdMs = (TvDisplayMotion.activeFrameMs * 1.5f).coerceAtLeast(24f)
            if (totalMs > thresholdMs || dropCount > 0) {
                consecutiveJankyFrames = (consecutiveJankyFrames + 1).coerceAtMost(32)
                if (consecutiveJankyFrames >= 3) {
                    ThermalGuard.reportFrameJank(consecutiveJankyFrames)
                }
            } else if (consecutiveJankyFrames > 0) {
                consecutiveJankyFrames = 0
                ThermalGuard.reportFrameJank(0)
            }
        }
        runCatching {
            val metricsHandler = frameMetricsHandler ?: run {
                val thread = android.os.HandlerThread(
                    "AuraFrameMetrics",
                    android.os.Process.THREAD_PRIORITY_BACKGROUND
                ).apply { start() }
                frameMetricsThread = thread
                Handler(thread.looper).also { frameMetricsHandler = it }
            }
            window.addOnFrameMetricsAvailableListener(listener, metricsHandler)
            frameMetricsListener = listener
        }
    }

    private fun detachFrameMetricsListener() {
        val listener = frameMetricsListener as? Window.OnFrameMetricsAvailableListener ?: return
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
        frameMetricsListener = null
        consecutiveJankyFrames = 0
    }

    private fun showGlassHudToast(
        message: String,
        isError: Boolean = false,
        isSuccess: Boolean = true
    ) {
        if (isFinishing || isDestroyed) return
        if (!::hudToastPill.isInitialized) {
            pendingHudToast = Triple(message, isError, isSuccess)
            return
        }
        handler.removeCallbacks(hideHudToastRunnable)
        hudToastPill.animate().cancel()
        val (glyph, tintColor) = when {
            isError -> "!" to AuraDesignSystem.SEMANTIC_ERROR
            isSuccess -> "✓" to AuraDesignSystem.SEMANTIC_SUCCESS
            else -> "i" to AuraDesignSystem.SEMANTIC_INFO
        }
        hudToastGlyph.text = glyph
        hudToastGlyph.setTextColor(tintColor)
        hudToastGlyph.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(46, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor)))
            setStroke(dp(1).coerceAtLeast(1), Color.argb(120, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor)))
        }
        hudToastMessage.text = message
        hudToastPill.visibility = View.VISIBLE
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_GLIDE)
        if (dur == 0L) {
            hudToastPill.alpha = 1f
            hudToastPill.translationY = 0f
        } else {
            hudToastPill.alpha = 0f
            hudToastPill.translationY = dpf(18f)
            hudToastPill.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(dur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
        }
        handler.postDelayed(hideHudToastRunnable, 2600L)
    }

    private fun dismissGlassHudToast() {
        if (!::hudToastPill.isInitialized || hudToastPill.visibility != View.VISIBLE) return
        hudToastPill.animate().cancel()
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
        if (dur == 0L) {
            hudToastPill.alpha = 0f
            hudToastPill.visibility = View.GONE
            return
        }
        hudToastPill.animate()
            .alpha(0f)
            .translationY(dpf(12f))
            .setDuration(dur)
            .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
            .withEndAction {
                hudToastPill.visibility = View.GONE
                hudToastPill.translationY = 0f
            }
            .start()
    }

    private fun captureFocusBeforeDialog() {
        if (isDialogOpen) return
        val cur = currentFocus
        if (cur != null && cur.isShown) {
            lastFocusedViewBeforeDialog = WeakReference(cur)
        }
        if (showingAllAppsGrid && focusedApp != null) {
            lastFocusedAllAppsPackage = focusedApp?.packageName
        }
    }

    private fun isDescendantOf(view: View, ancestor: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun focusAllAppsPackage(pkg: String): Boolean {
        if (!::allAppsGrid.isInitialized) return false
        val idx = currentAllAppsGridItems.indexOfFirst { it.packageName == pkg }
        if (idx < 0) return false
        val existing = allAppsGrid.findViewHolderForAdapterPosition(idx)?.itemView
        if (existing != null && existing.requestFocus()) return true
        allAppsGrid.scrollToPosition(idx)
        allAppsGrid.post {
            if (isFinishing || isDestroyed || !showingAllAppsGrid || isDialogOpen || isIdleMode) return@post
            val vh = allAppsGrid.findViewHolderForAdapterPosition(idx)?.itemView
            if (vh == null || !vh.requestFocus()) {
                focusAllAppsFirstTile()
            }
        }
        return true
    }

    private fun restoreFocusAfterDialog(fallback: (() -> Unit)? = null) {
        if (isFinishing || isDestroyed || isIdleMode || reorderingPackage != null) return
        val savedView = lastFocusedViewBeforeDialog?.get()
        lastFocusedViewBeforeDialog = null
        val activeSurface: View = if (showingAllAppsGrid) allAppsOverlay else mainChrome
        val cur = currentFocus
        if (cur != null && cur.isShown && isDescendantOf(cur, activeSurface)) {
            val parentRv = cur.parent as? RecyclerView
            val stillBound = parentRv == null || parentRv.getChildAdapterPosition(cur) != RecyclerView.NO_POSITION
            if (stillBound) return
        }
        if (savedView != null && savedView.isAttachedToWindow && savedView.isShown && savedView.isFocusable) {
            val matchesActiveSurface = if (showingAllAppsGrid) {
                isDescendantOf(savedView, allAppsOverlay)
            } else {
                isDescendantOf(savedView, mainChrome)
            }
            if (matchesActiveSurface && savedView.requestFocus()) {
                return
            }
        }
        if (showingAllAppsGrid) {
            val targetPkg = lastFocusedAllAppsPackage
            if (targetPkg != null && focusAllAppsPackage(targetPkg)) {
                return
            }
        }
        if (fallback != null) {
            fallback()
        } else {
            focusActiveMainContent()
        }
    }

    private fun updateDockPaginationIndicator(itemCount: Int, activeItemPos: Int) {
        if (!::dockPageIndicatorPill.isInitialized) return
        if (itemCount <= 6) {
            lastDockPaginationCount = itemCount
            lastDockPaginationPage = -1
            dockPageIndicatorPill.visibility = View.GONE
            return
        }
        val pageCount = ((itemCount + 5) / 6).coerceAtLeast(2)
        val activePage = (activeItemPos.coerceIn(0, itemCount - 1) / 6).coerceIn(0, pageCount - 1)
        if (lastDockPaginationCount == itemCount && lastDockPaginationPage == activePage && dockPageIndicatorPill.childCount == pageCount) {
            return
        }
        lastDockPaginationCount = itemCount
        lastDockPaginationPage = activePage
        dockPageIndicatorPill.visibility = View.VISIBLE
        if (dockPageIndicatorPill.childCount != pageCount) {
            dockPageIndicatorPill.removeAllViews()
            repeat(pageCount) { idx ->
                val dot = View(this).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dpf(999f)
                        setColor(Color.argb(92, 247, 244, 238))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(5), dp(5)).apply {
                        if (idx > 0) marginStart = dp(6)
                    }
                }
                dockPageIndicatorPill.addView(dot)
            }
        }
        for (i in 0 until dockPageIndicatorPill.childCount) {
            val dot = dockPageIndicatorPill.getChildAt(i)
            val isActive = i == activePage
            val lp = dot.layoutParams as LinearLayout.LayoutParams
            val targetW = if (isActive) dp(18) else dp(5)
            if (lp.width != targetW) {
                lp.width = targetW
                dot.layoutParams = lp
            }
            (dot.background as? GradientDrawable)?.setColor(
                if (isActive) AuraDesignSystem.ACCENT_GOLD else Color.argb(92, 247, 244, 238)
            )
        }
    }

    private fun updateRemoteKeyHintStrip(wake: Boolean) {
        if (!::remoteKeyHintStrip.isInitialized) return
        val shouldShow = !isIdleMode && !isDialogOpen && reorderingPackage == null
        if (!shouldShow) {
            handler.removeCallbacks(dimRemoteHintRunnable)
            remoteKeyHintStrip.animate().cancel()
            remoteKeyHintStrip.visibility = View.GONE
            return
        }
        remoteKeyHintStrip.text = if (showingAllAppsGrid) {
            "OK Open · Menu Options · Back Home"
        } else {
            "OK Open · Hold / Menu Options · ▲ Top Bar"
        }
        remoteKeyHintStrip.visibility = View.VISIBLE
        if (wake) {
            wakeRemoteKeyHintStrip()
        }
    }

    private fun wakeRemoteKeyHintStrip() {
        if (!::remoteKeyHintStrip.isInitialized || isIdleMode || isDialogOpen || reorderingPackage != null) return
        if (remoteKeyHintStrip.visibility != View.VISIBLE) {
            remoteKeyHintStrip.visibility = View.VISIBLE
        }
        handler.removeCallbacks(dimRemoteHintRunnable)
        remoteKeyHintStrip.animate().cancel()
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_CARD_FADE)
        if (dur == 0L) {
            remoteKeyHintStrip.alpha = 0.86f
        } else {
            remoteKeyHintStrip.animate()
                .alpha(0.86f)
                .setDuration(dur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
        }
        handler.postDelayed(dimRemoteHintRunnable, 5500L)
    }

    private fun dimRemoteKeyHintStrip() {
        if (!::remoteKeyHintStrip.isInitialized || remoteKeyHintStrip.visibility != View.VISIBLE) return
        remoteKeyHintStrip.animate().cancel()
        val dur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_HERO_CROSSFADE)
        if (dur == 0L) {
            remoteKeyHintStrip.alpha = 0.28f
        } else {
            remoteKeyHintStrip.animate()
                .alpha(0.28f)
                .setDuration(dur)
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .start()
        }
    }

    /**
     * Horizontal dock layout manager that keeps whole 6-card pages cleanly aligned inside the
     * dock tray instead of mid-centering cards and slicing edge tiles in half.
     */
    private class CenteredDockLayoutManager(context: Context) :
        LinearLayoutManager(context, HORIZONTAL, false) {

        override fun requestChildRectangleOnScreen(
            parent: RecyclerView,
            child: View,
            rect: Rect,
            immediate: Boolean,
            focusedChildVisible: Boolean
        ): Boolean {
            val lp = child.layoutParams as? RecyclerView.LayoutParams
            val childLeft = child.left - (lp?.leftMargin ?: 0)
            val childRight = child.right + (lp?.rightMargin ?: 0)
            val viewportLeft = parent.paddingLeft
            val viewportRight = parent.width - parent.paddingRight

            val dx = when {
                childLeft < viewportLeft -> childLeft - viewportLeft
                childRight > viewportRight -> childRight - viewportRight
                else -> 0
            }
            if (dx == 0 || (dx > 0 && !parent.canScrollHorizontally(1)) || (dx < 0 && !parent.canScrollHorizontally(-1))) {
                return false
            }
            val scrollDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION).toInt()
            if (immediate || scrollDur <= 0) {
                parent.scrollBy(dx, 0)
            } else {
                parent.smoothScrollBy(dx, 0, TvDisplayMotion.EASE_OUT_EXPO, scrollDur)
            }
            return true
        }
    }

    /**
     * Vertical grid layout manager for Screen 2 (All Apps) that glides focused rows cleanly into
     * the comfortable visual center of a 32-inch 1080p @ 50Hz screen.
     */
    private class SmoothTvGridLayoutManager(context: Context, spanCount: Int) :
        GridLayoutManager(context, spanCount) {

        override fun requestChildRectangleOnScreen(
            parent: RecyclerView,
            child: View,
            rect: Rect,
            immediate: Boolean,
            focusedChildVisible: Boolean
        ): Boolean {
            val viewportH = parent.height - parent.paddingTop - parent.paddingBottom
            if (viewportH <= 0) return false
            val childCenter = (child.top + child.bottom) / 2
            val targetCenter = parent.paddingTop + (viewportH * 0.46f).toInt()
            val dy = childCenter - targetCenter
            if (kotlin.math.abs(dy) < 6) return false
            if ((dy > 0 && !parent.canScrollVertically(1)) || (dy < 0 && !parent.canScrollVertically(-1))) {
                return false
            }
            val scrollDur = TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_TRANSITION).toInt()
            if (immediate || scrollDur <= 0) {
                parent.scrollBy(0, dy)
            } else {
                parent.smoothScrollBy(0, dy, TvDisplayMotion.EASE_OUT_EXPO, scrollDur)
            }
            return true
        }
    }

    /**
     * Zero-extra-RAM deeply blurred backdrop overlay for Screen 2 (All Apps Grid),
     * reusing LiquidGlassEngine.blurredBackdrop with a soft atmospheric dark veil.
     */
    private class BlurredBackdropOverlayView(context: Context) : View(context) {
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val veilPaint = Paint().apply {
            color = Color.argb(148, 10, 14, 24)
            style = Paint.Style.FILL
        }
        private val srcRect = Rect()
        private val dstRect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val blurred = LiquidGlassEngine.blurredBackdrop
            if (blurred != null && !blurred.isRecycled && blurred.width > 0 && blurred.height > 0) {
                val bw = blurred.width.toFloat()
                val bh = blurred.height.toFloat()
                val cropScale = max(w / bw, h / bh)
                val drawnW = bw * cropScale
                val drawnH = bh * cropScale
                val offsetX = (w - drawnW) * 0.5f
                val offsetY = (h - drawnH) * 0.5f
                srcRect.set(0, 0, blurred.width, blurred.height)
                dstRect.set(offsetX, offsetY, offsetX + drawnW, offsetY + drawnH)
                canvas.drawBitmap(blurred, srcRect, dstRect, bmpPaint)
            } else {
                canvas.drawColor(Color.argb(232, 8, 12, 20))
            }
            canvas.drawRect(0f, 0f, w, h, veilPaint)
        }
    }
}
