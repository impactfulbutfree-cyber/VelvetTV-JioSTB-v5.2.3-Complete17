package com.auratv.launcher.dream

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.auratv.launcher.controller.LauncherLocaleClock
import com.auratv.launcher.data.CrashSafeGuard
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.data.WeatherRepository
import com.auratv.launcher.glass.LiquidGlassEngine
import com.auratv.launcher.glass.LiquidGlassView
import com.auratv.launcher.glass.ThermalGuard
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.media.AuraMediaBridge
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.ui.AudioWaveformView
import com.auratv.launcher.ui.TvDisplayMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Date
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class AuraDreamService : DreamService() {

    private val density by lazy { resources.displayMetrics.density }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val localeClock = LauncherLocaleClock()

    private lateinit var store: PrefsStore
    private lateinit var weatherRepo: WeatherRepository

    private lateinit var wpStack: FrameLayout
    private lateinit var wpBack: ImageView
    private lateinit var wpFront: ImageView
    private lateinit var nightDimView: View
    private lateinit var bottomBar: FrameLayout
    private lateinit var captionPill: LiquidGlassView
    private lateinit var captionTv: TextView
    private lateinit var musicPill: LiquidGlassView
    private lateinit var waveformView: AudioWaveformView
    private lateinit var musicTv: TextView
    private lateinit var clockPill: LiquidGlassView
    private lateinit var clockTv: TextView
    private lateinit var dateWeatherTv: TextView

    private val dreamExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Log.w(TAG, "Unhandled coroutine exception in AuraDreamService", throwable)
        }
    }
    private var dreamScope: CoroutineScope? = null
    private var weatherJob: Job? = null
    private var mediaJob: Job? = null
    private var slideshowJob: Job? = null
    private var thermalRegistered = false
    private var timeReceiverRegistered = false
    private var wpCrossfadeAnim: ValueAnimator? = null
    private var kenBurnsAnim: ValueAnimator? = null
    private var frontActive = true
    private var hasDisplayedWallpaper = false
    private var localSlideshowActive = false
    private val ownedSlideshowBitmaps = LinkedHashSet<Bitmap>()
    private var orbitStep = 0
    private var slideshowPresetIdx = 0
    private var currentTempText: String? = null

    private fun loadEffectiveGlassConfig(): GlassConfig =
        if (CrashSafeGuard.isSafeModeActive(this)) {
            CrashSafeGuard.safeModeConfig()
        } else {
            store.loadGlassConfig()
        }

    private val timeChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            localeClock.invalidateTimeFormatCache()
            updateClockText()
            scheduleNextMinuteClockTick()
        }
    }

    private val thermalListener: (ThermalGuard.ThermalTier) -> Unit = {
        mainHandler.post {
            if (thermalRegistered) {
                LiquidGlassEngine.notifyThermalStateChanged(applicationContext)
                startKenBurns()
            }
        }
    }

    private val wallpaperListener: (Bitmap?) -> Unit = { bmp ->
        if (!localSlideshowActive && bmp != null && !bmp.isRecycled && ::wpFront.isInitialized) {
            if (!hasDisplayedWallpaper) {
                wpFront.setImageBitmap(bmp)
                wpFront.alpha = 1f
                wpBack.setImageDrawable(null)
                wpBack.alpha = 0f
                frontActive = true
                hasDisplayedWallpaper = true
            } else {
                crossfadeWallpaper(bmp, TvDisplayMotion.DUR_SLIDESHOW, isLocalOwned = false)
            }
        }
    }

    private val clockTickRunnable = object : Runnable {
        override fun run() {
            updateClockText()
            scheduleNextMinuteClockTick()
        }
    }

    private val mediaTickRunnable = object : Runnable {
        override fun run() {
            updateNowPlaying()
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val weatherRefreshRunnable = object : Runnable {
        override fun run() {
            fetchWeather()
            mainHandler.postDelayed(this, 1_800_000L)
        }
    }

    private val orbitRunnable = object : Runnable {
        override fun run() {
            if (!::bottomBar.isInitialized) return
            orbitStep = (orbitStep + 1) % ORBIT_OFFSETS.size
            val (ox, oy) = ORBIT_OFFSETS[orbitStep]
            bottomBar.animate()
                .translationX(ox * density)
                .translationY(oy * density)
                .setDuration(TvDisplayMotion.effectiveDuration(TvDisplayMotion.DUR_ORBIT))
                .setInterpolator(TvDisplayMotion.EASE_OUT_QUINT)
                .withEndAction {
                    if (::clockPill.isInitialized) clockPill.refreshBackdropPosition()
                    if (::captionPill.isInitialized) captionPill.refreshBackdropPosition()
                    if (::musicPill.isInitialized) musicPill.refreshBackdropPosition()
                }
                .start()
            mainHandler.postDelayed(this, 60_000L)
        }
    }

    /**
     * Decodes slideshow presets locally on Dispatchers.IO without mutating [LiquidGlassEngine]
     * shared launcher wallpaper state.
     */
    private val slideshowRunnable = object : Runnable {
        override fun run() {
            if (!::store.isInitialized || !store.isSlideshowEnabled()) return
            if (CrashSafeGuard.isSafeModeActive(this@AuraDreamService)) return
            slideshowPresetIdx = (slideshowPresetIdx + 1) % WallpaperGenerator.CINEMA_WALLPAPER_COUNT
            val nextIdx = slideshowPresetIdx
            slideshowJob?.cancel()
            slideshowJob = dreamScope?.launch {
                val decodedRef = AtomicReference<Bitmap?>(null)
                var handedOff = false
                try {
                    val ready = withContext(Dispatchers.IO) {
                        val bmp = runCatching { WallpaperGenerator.createPreset(applicationContext, nextIdx) }.getOrNull()
                        decodedRef.set(bmp)
                        if (!isActive) {
                            val stray = decodedRef.getAndSet(null)
                            if (stray != null && !stray.isRecycled) runCatching { stray.recycle() }
                            null
                        } else {
                            bmp
                        }
                    }
                    if (ready != null && !ready.isRecycled && isActive && ::wpFront.isInitialized && dreamScope != null) {
                        localSlideshowActive = true
                        if (::captionTv.isInitialized) {
                            captionTv.text = resolveDreamCaption(nextIdx, false)
                        }
                        handedOff = crossfadeWallpaper(ready, TvDisplayMotion.DUR_SLIDESHOW, isLocalOwned = true)
                    }
                } finally {
                    if (!handedOff) {
                        val stray = decodedRef.getAndSet(null)
                        if (stray != null && !stray.isRecycled && !ownedSlideshowBitmaps.contains(stray)) {
                            runCatching { stray.recycle() }
                        }
                    }
                }
            }
            mainHandler.postDelayed(this, 180_000L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        store = PrefsStore(this)
        weatherRepo = WeatherRepository(store)
        TvDisplayMotion.reduceMotionPreference = store.isReduceMotionEnabled()
        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0A0D16.toInt())
        }

        wpStack = FrameLayout(this)
        wpBack = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        wpFront = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        wpStack.addView(wpBack, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        wpStack.addView(wpFront, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(wpStack, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        nightDimView = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }
        root.addView(nightDimView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        bottomBar = FrameLayout(this).apply {
            setPadding(dp(36), 0, dp(36), dp(28))
        }
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        bottomBar.addView(bottomRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))
        root.addView(bottomBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        val leftSlot = FrameLayout(this)
        captionPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 22f
            enableFocusScale = false
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        captionTv = TextView(this).apply {
            setTextColor(0xE6FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        captionPill.addView(captionTv)

        musicPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 22f
            enableFocusScale = false
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
        }
        val musicRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        waveformView = AudioWaveformView(this).apply { setAnimating(false) }
        musicTv = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(280)
            setPadding(dp(10), 0, 0, 0)
        }
        musicRow.addView(waveformView, LinearLayout.LayoutParams(dp(22), dp(18)))
        musicRow.addView(
            musicTv,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        musicPill.addView(musicRow)

        leftSlot.addView(captionPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM
        ))
        leftSlot.addView(musicPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.BOTTOM
        ))
        bottomRow.addView(leftSlot, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginEnd = dp(20) })

        clockPill = LiquidGlassView(this).apply {
            overrideCornerRadiusDp = 26f
            enableFocusScale = false
            minimumHeight = dp(68)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val clockRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        clockTv = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
        }
        val sep = View(this).apply {
            setBackgroundColor(0x38FFFFFF)
        }
        dateWeatherTv = TextView(this).apply {
            setTextColor(0xCCFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        clockRow.addView(clockTv)
        clockRow.addView(sep, LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(30)).apply {
            marginStart = dp(14)
            marginEnd = dp(14)
        })
        clockRow.addView(dateWeatherTv)
        clockPill.addView(clockRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL
        ))
        bottomRow.addView(clockPill, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        mainHandler.removeCallbacksAndMessages(null)
        TvDisplayMotion.reduceMotionPreference = store.isReduceMotionEnabled()
        TvDisplayMotion.apply50HzDisplayMode(window, force50Hz = store.isForce50HzEnabled())
        if (!thermalRegistered) {
            ThermalGuard.register(this, this)
            ThermalGuard.addListener(thermalListener)
            thermalRegistered = true
        }
        if (!timeReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                ContextCompat.registerReceiver(
                    this,
                    timeChangedReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                timeReceiverRegistered = true
            }
        }
        dreamScope?.cancel()
        dreamScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + dreamExceptionHandler)

        val cfg = loadEffectiveGlassConfig()
        val dm = resources.displayMetrics
        val (ovX, ovY) = PrefsStore.computeOverscanPx(dm.widthPixels, dm.heightPixels, store.getOverscanInsetPercent())
        bottomBar.setPadding(dp(36) + ovX, 0, dp(36) + ovX, dp(28) + ovY)
        hasDisplayedWallpaper = false
        localSlideshowActive = false
        LiquidGlassEngine.addWallpaperListener(wallpaperListener)
        LiquidGlassEngine.displayWallpaper?.takeIf { !it.isRecycled }?.let { cached ->
            wpFront.setImageBitmap(cached)
            wpFront.alpha = 1f
            wpBack.setImageDrawable(null)
            wpBack.alpha = 0f
            frontActive = true
            hasDisplayedWallpaper = true
        }
        LiquidGlassEngine.applyConfigAsync(this, cfg)
        slideshowPresetIdx = cfg.wallpaperId.coerceIn(0, WallpaperGenerator.CINEMA_WALLPAPER_COUNT - 1)
        captionTv.text = resolveDreamCaption(cfg.wallpaperId, !cfg.customWallpaperUri.isNullOrBlank())

        currentTempText = weatherRepo.formatTempC(weatherRepo.getCachedTempC())

        startKenBurns()
        localeClock.invalidateTimeFormatCache()
        updateClockText()
        updateNowPlaying()
        fetchWeather()

        scheduleNextMinuteClockTick()
        mainHandler.postDelayed(mediaTickRunnable, 15_000L)
        mainHandler.postDelayed(weatherRefreshRunnable, 1_800_000L)
        mainHandler.postDelayed(orbitRunnable, 60_000L)
        if (store.isSlideshowEnabled() && !CrashSafeGuard.isSafeModeActive(this)) {
            mainHandler.postDelayed(slideshowRunnable, 180_000L)
        }
    }

    override fun onDreamingStopped() {
        cleanupDreamResources()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        cleanupDreamResources()
        super.onDetachedFromWindow()
    }

    private fun cleanupDreamResources() {
        if (thermalRegistered) {
            ThermalGuard.removeListener(thermalListener)
            ThermalGuard.unregister(this)
            thermalRegistered = false
        }
        if (timeReceiverRegistered) {
            runCatching { unregisterReceiver(timeChangedReceiver) }
            timeReceiverRegistered = false
        }
        LiquidGlassEngine.removeWallpaperListener(wallpaperListener)
        localSlideshowActive = false
        hasDisplayedWallpaper = false
        mainHandler.removeCallbacksAndMessages(null)
        weatherJob?.cancel()
        weatherJob = null
        mediaJob?.cancel()
        mediaJob = null
        slideshowJob?.cancel()
        slideshowJob = null
        dreamScope?.cancel()
        dreamScope = null
        kenBurnsAnim?.cancel()
        kenBurnsAnim = null
        if (::wpStack.isInitialized) {
            wpStack.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        wpCrossfadeAnim?.cancel()
        wpCrossfadeAnim = null
        orbitStep = 0
        if (::bottomBar.isInitialized) {
            bottomBar.animate().cancel()
            bottomBar.translationX = 0f
            bottomBar.translationY = 0f
        }
        if (::waveformView.isInitialized) waveformView.setAnimating(false)
        if (::musicPill.isInitialized) musicPill.visibility = View.GONE
        if (::captionPill.isInitialized) captionPill.visibility = View.VISIBLE
        if (::wpFront.isInitialized) wpFront.setImageDrawable(null)
        if (::wpBack.isInitialized) wpBack.setImageDrawable(null)
        recycleUnusedSlideshowBitmaps(forceAll = true)
    }

    private fun recycleUnusedSlideshowBitmaps(forceAll: Boolean = false) {
        val frontBmp = if (!forceAll && ::wpFront.isInitialized) (wpFront.drawable as? BitmapDrawable)?.bitmap else null
        val backBmp = if (!forceAll && ::wpBack.isInitialized) (wpBack.drawable as? BitmapDrawable)?.bitmap else null
        val iter = ownedSlideshowBitmaps.iterator()
        while (iter.hasNext()) {
            val bmp = iter.next()
            if (forceAll || (bmp !== frontBmp && bmp !== backBmp)) {
                // Drop reference without synchronous recycle() so hardware RenderThread
                // can finish any in-flight DisplayList frame safely before GC reclaims it.
                iter.remove()
            }
        }
    }

    private fun scheduleNextMinuteClockTick() {
        mainHandler.removeCallbacks(clockTickRunnable)
        val nowMs = System.currentTimeMillis()
        val delayMs = (60_000L - (nowMs % 60_000L)).coerceIn(1_000L, 60_000L)
        mainHandler.postDelayed(clockTickRunnable, delayMs)
    }

    private fun fetchWeather() {
        weatherJob?.cancel()
        weatherJob = dreamScope?.launch {
            try {
                val tempC = weatherRepo.refreshIfNeeded(applicationContext, force = false)
                val formatted = weatherRepo.formatTempC(tempC)
                if (currentTempText != formatted) {
                    currentTempText = formatted
                    updateClockText()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to refresh weather in dream", t)
            }
        }
    }

    private fun updateClockText() {
        if (!::clockTv.isInitialized || !::store.isInitialized) return
        val formatted = localeClock.formatNow(this, Date())
        clockTv.text = formatted.timeText
        dateWeatherTv.text = if (!currentTempText.isNullOrBlank()) {
            "${formatted.dateText}\n$currentTempText"
        } else {
            formatted.dateText
        }

        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isNight = hour >= 22 || hour < 6
        if (isNight && store.isIdleDimEnabled()) {
            nightDimView.visibility = View.VISIBLE
            nightDimView.alpha = 0.22f
        } else {
            nightDimView.visibility = View.GONE
            nightDimView.alpha = 0f
        }
    }

    private fun updateNowPlaying() {
        if (!::musicPill.isInitialized || !::captionPill.isInitialized) return
        mediaJob?.cancel()
        mediaJob = dreamScope?.launch {
            try {
                val nowPlaying = withContext(Dispatchers.IO) {
                    AuraMediaBridge.queryNowPlaying(applicationContext)
                }
                if (!::musicPill.isInitialized || !::captionPill.isInitialized) return@launch
                if (nowPlaying != null && nowPlaying.isPlaying) {
                    captionPill.visibility = View.GONE
                    musicPill.visibility = View.VISIBLE
                    musicTv.text = listOf(nowPlaying.title, nowPlaying.subtitle)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    waveformView.setAnimating(true)
                } else {
                    waveformView.setAnimating(false)
                    musicPill.visibility = View.GONE
                    captionPill.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to update now playing in dream", t)
            }
        }
    }

    private fun startKenBurns() {
        kenBurnsAnim?.cancel()
        kenBurnsAnim = null
        if (!::wpStack.isInitialized) return
        wpStack.setLayerType(View.LAYER_TYPE_NONE, null)
        if (!TvDisplayMotion.areAnimationsEnabled() || ThermalGuard.shouldPauseAmbientMotion) {
            wpStack.scaleX = 1f
            wpStack.scaleY = 1f
            wpStack.translationX = 0f
            wpStack.translationY = 0f
            return
        }
        val lowRam = WallpaperGenerator.isLowRamEnvironment(applicationContext)
        var vsyncToggle = false
        kenBurnsAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 48_000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = TvDisplayMotion.SINE_IN_OUT
            addUpdateListener { anim ->
                if (lowRam) {
                    vsyncToggle = !vsyncToggle
                    if (!vsyncToggle) return@addUpdateListener
                }
                val t = anim.animatedValue as Float
                val s = 1.03f + 0.05f * t
                wpStack.scaleX = s
                wpStack.scaleY = s
                wpStack.translationX = (t - 0.5f) * dp(16)
                wpStack.translationY = (0.5f - t) * dp(10)
            }
            start()
        }
    }

    private fun crossfadeWallpaper(bmp: Bitmap, durationMs: Long, isLocalOwned: Boolean): Boolean {
        if (bmp.isRecycled || !::wpFront.isInitialized) return false
        wpCrossfadeAnim?.cancel()
        wpCrossfadeAnim = null
        val incoming = if (frontActive) wpBack else wpFront
        val outgoing = if (frontActive) wpFront else wpBack
        if ((outgoing.drawable as? BitmapDrawable)?.bitmap === bmp) {
            if (isLocalOwned) {
                ownedSlideshowBitmaps.add(bmp)
            }
            outgoing.alpha = 1f
            incoming.setImageDrawable(null)
            incoming.alpha = 0f
            recycleUnusedSlideshowBitmaps()
            return true
        }
        frontActive = !frontActive

        incoming.bringToFront()
        incoming.setImageBitmap(bmp)
        if (isLocalOwned) {
            ownedSlideshowBitmaps.add(bmp)
        }
        incoming.alpha = 0f
        recycleUnusedSlideshowBitmaps()
        val startOutAlpha = if (outgoing.drawable != null) outgoing.alpha.coerceIn(0f, 1f) else 0f
        val effDuration = TvDisplayMotion.effectiveDuration(durationMs)
        if (effDuration <= 0L) {
            incoming.alpha = 1f
            outgoing.setImageDrawable(null)
            outgoing.alpha = 0f
            recycleUnusedSlideshowBitmaps()
            return true
        }
        wpCrossfadeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = effDuration
            interpolator = TvDisplayMotion.CINEMA_CROSSFADE
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                incoming.alpha = t
                outgoing.alpha = startOutAlpha * (1f - t)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (wpCrossfadeAnim === animation) {
                        wpCrossfadeAnim = null
                    }
                    if (!cancelled) {
                        incoming.alpha = 1f
                        outgoing.setImageDrawable(null)
                        outgoing.alpha = 0f
                    }
                    recycleUnusedSlideshowBitmaps()
                }
            })
            start()
        }
        return true
    }

    private fun resolveDreamCaption(wallpaperId: Int, isCustom: Boolean): String {
        val note = if (::store.isInitialized) store.getLivingRoomNote() else ""
        return note.ifBlank { WallpaperGenerator.ambientCaptionFor(wallpaperId, isCustom) }
    }

    private fun dp(v: Int): Int = (v * density).roundToInt()

    companion object {
        private const val TAG = "AuraDreamService"
        private val ORBIT_OFFSETS = listOf(
            0f to 0f,
            8f to -6f,
            12f to 0f,
            8f to 6f,
            0f to 8f,
            -8f to 6f,
            -12f to 0f,
            -8f to -6f
        )
    }
}
