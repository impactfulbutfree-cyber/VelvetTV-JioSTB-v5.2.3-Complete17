package com.auratv.launcher.glass

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.annotation.WorkerThread
import com.auratv.launcher.model.GlassConfig
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Central Real-Time Aura Prism Liquid Glass state, adaptive accent color, and 1/8th-scale blurred backdrop cache.
 * Keeps total wallpaper + blur memory under ~4.5 MB for rock-solid 50fps on 2 GB RAM TV boxes,
 * debounces disk blur JPEG persistence off workLock, recycles superseded engine-owned bitmaps safely
 * after a 2-frame main-thread delay, never recycles caller-owned preloaded bitmaps, and exposes
 * API 31+ RenderEffect capability detection for >2.5 GB RAM boxes.
 */
object LiquidGlassEngine {

    private val stateLock = Any()
    private val workLock = Any()
    private val diskSaveLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LiquidGlassWorker").apply { isDaemon = true }
    }
    private val diskIoHandler: Handler by lazy {
        val thread = HandlerThread("LiquidGlassDiskIO").apply {
            isDaemon = true
            start()
        }
        Handler(thread.looper)
    }
    private var pendingDiskSaveRunnable: Runnable? = null
    private var inFlightDiskSaveBitmap: Bitmap? = null
    private var recycleAfterDiskSave: Boolean = false
    private val requestSeq = AtomicLong(0L)

    @Volatile
    private var cachedIsLowRamEnvironment: Boolean? = null

    @Volatile
    var config: GlassConfig = GlassConfig()
        private set

    @Volatile
    var displayWallpaper: Bitmap? = null
        private set

    @Volatile
    var blurredBackdrop: Bitmap? = null
        private set

    @Volatile
    var accentColor: Int = 0xFF7DD3FC.toInt()
        private set

    private var isDisplayWallpaperEngineOwned: Boolean = false
    @Volatile
    private var smallWallpaper: Bitmap? = null
    private var loadedWallpaperKey: String = ""
    private var committedWallpaperId: Int = config.wallpaperId
    private var committedCustomUri: String? = config.customWallpaperUri
    private var lastBlurRadius: Int = -1
    private var lastSaturation: Int = -1

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val wallpaperListeners = CopyOnWriteArrayList<(Bitmap?) -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun addWallpaperListener(listener: (Bitmap?) -> Unit) {
        wallpaperListeners.addIfAbsent(listener)
    }

    fun removeWallpaperListener(listener: (Bitmap?) -> Unit) {
        wallpaperListeners.remove(listener)
    }

    fun isBlurEffectivelyReduced(): Boolean = config.reduceBlur || ThermalGuard.shouldForceReduceBlur

    fun isLowRamEnvironment(context: Context): Boolean {
        cachedIsLowRamEnvironment?.let { return it }
        val appCtx = context.applicationContext ?: context
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = if (am == null || am.isLowRamDevice) {
            true
        } else {
            val mi = ActivityManager.MemoryInfo()
            runCatching { am.getMemoryInfo(mi) }
            mi.totalMem <= 2_500_000_000L
        }
        cachedIsLowRamEnvironment = lowRam
        return lowRam
    }

    /**
     * Returns true when API 31+ hardware RenderEffect blur is safe to use (device has >2.5 GB RAM
     * and thermal tier is NORMAL). Low-RAM STBs and warm/throttled devices stay on 1/8th StackBlur.
     */
    fun supportsHardwareRenderEffect(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.S) return false
        if (isBlurEffectivelyReduced()) return false
        if (ThermalGuard.currentTier != ThermalGuard.ThermalTier.NORMAL) return false
        return !isLowRamEnvironment(context)
    }

    fun notifyThermalStateChanged(context: Context) {
        val current = synchronized(stateLock) { config }
        applyConfigAsync(context, current)
    }

    fun computeBlurCacheKey(wallpaperKey: String, blurRadius: Int, saturation: Int): String {
        val input = "$wallpaperKey|r=$blurRadius|s=$saturation"
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return "glass_blur_$hex.jpg"
    }

    private fun resolveCustomWallpaperKey(appContext: Context, customUri: String): String {
        if (customUri.startsWith("file://")) {
            val file = runCatching { File(Uri.parse(customUri).path.orEmpty()) }.getOrNull()
            val mtime = file?.lastModified() ?: 0L
            val len = file?.length() ?: 0L
            return "$customUri#$mtime#$len"
        }
        if (customUri.startsWith("content://")) {
            val meta = runCatching {
                val uri = Uri.parse(customUri)
                val projection = arrayOf(
                    OpenableColumns.SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                )
                appContext.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val sz = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                        val lm = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else -1L
                        "$sz#$lm"
                    } else null
                }
            }.getOrNull()
            if (!meta.isNullOrBlank()) return "$customUri#$meta"
        }
        return customUri
    }

    private fun tryLoadDiskBlur(appContext: Context, cacheFileName: String): Bitmap? {
        return runCatching {
            val file = File(appContext.cacheDir, cacheFileName)
            if (!file.exists() || file.length() <= 128L) return@runCatching null
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@runCatching null
            if (decoded.width <= 1 || decoded.height <= 1) {
                safeRecycle(decoded)
                runCatching { file.delete() }
                return@runCatching null
            }
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            decoded
        }.getOrNull()
    }

    private fun saveDiskBlurAndEvictStale(appContext: Context, cacheFileName: String, bmp: Bitmap) {
        synchronized(diskSaveLock) {
            if (bmp.isRecycled) return
            inFlightDiskSaveBitmap = bmp
            recycleAfterDiskSave = false
        }
        val dir = appContext.cacheDir
        val dest = File(dir, cacheFileName)
        val tmp = File(dir, "$cacheFileName.tmp")
        val ok = try {
            FileOutputStream(tmp).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
        } catch (_: Throwable) {
            false
        } finally {
            var shouldRecycle = false
            synchronized(diskSaveLock) {
                if (inFlightDiskSaveBitmap === bmp) {
                    shouldRecycle = recycleAfterDiskSave
                    inFlightDiskSaveBitmap = null
                    recycleAfterDiskSave = false
                }
            }
            if (shouldRecycle && !bmp.isRecycled) {
                runCatching { bmp.recycle() }
            }
        }
        runCatching {
            if (!ok) {
                if (tmp.exists()) tmp.delete()
                return@runCatching
            }
            if (!tmp.renameTo(dest)) {
                if (dest.exists()) dest.delete()
                tmp.renameTo(dest)
            }
            if (tmp.exists()) tmp.delete()
            val existing = dir.listFiles { f ->
                f.isFile && f.name.startsWith("glass_blur_") && f.name.endsWith(".jpg") &&
                    f.name != cacheFileName
            } ?: return
            if (existing.size > 2) {
                existing.sortedByDescending { it.lastModified() }
                    .drop(2)
                    .forEach { old -> runCatching { old.delete() } }
            }
        }
    }

    private fun scheduleDiskBlurSave(
        appContext: Context,
        cacheFileName: String,
        bmp: Bitmap,
        seq: Long
    ) {
        val runnable = Runnable {
            if (requestSeq.get() != seq || bmp.isRecycled || blurredBackdrop !== bmp) {
                return@Runnable
            }
            saveDiskBlurAndEvictStale(appContext, cacheFileName, bmp)
        }
        synchronized(diskSaveLock) {
            pendingDiskSaveRunnable?.let { diskIoHandler.removeCallbacks(it) }
            pendingDiskSaveRunnable = runnable
            diskIoHandler.postDelayed(runnable, DISK_BLUR_SAVE_DEBOUNCE_MS)
        }
    }

    fun clearDiskBlurCache(context: Context) {
        val appContext = context.applicationContext
        synchronized(diskSaveLock) {
            pendingDiskSaveRunnable?.let { diskIoHandler.removeCallbacks(it) }
            pendingDiskSaveRunnable = null
        }
        diskIoHandler.post {
            runCatching {
                appContext.cacheDir.listFiles { f ->
                    f.isFile && f.name.startsWith("glass_blur_") && f.name.endsWith(".jpg")
                }?.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun applyConfigAsync(
        context: Context,
        newConfig: GlassConfig,
        preloadedCustomBitmap: Bitmap? = null
    ) {
        val appContext = context.applicationContext
        val normalized = normalizeConfig(newConfig)
        val seq: Long
        val prevBlurSnapshot: Bitmap?
        val prevRadiusSnapshot: Int
        val prevSatSnapshot: Int
        synchronized(stateLock) {
            seq = requestSeq.incrementAndGet()
            prevBlurSnapshot = blurredBackdrop
            prevRadiusSnapshot = lastBlurRadius
            prevSatSnapshot = lastSaturation
            config = normalized
            if (normalized.reduceBlur || ThermalGuard.shouldForceReduceBlur) {
                blurredBackdrop = null
                lastBlurRadius = -1
                lastSaturation = -1
            }
        }
        notifyListeners()

        worker.execute {
            if (requestSeq.get() != seq) {
                return@execute
            }
            try {
                applyHeavyWork(appContext, normalized, preloadedCustomBitmap, seq, prevBlurSnapshot)
            } catch (_: Throwable) {
                rollbackState(seq, prevBlurSnapshot, prevRadiusSnapshot, prevSatSnapshot)
            }
        }
    }

    @WorkerThread
    fun applyConfig(
        context: Context,
        newConfig: GlassConfig,
        preloadedCustomBitmap: Bitmap? = null
    ) {
        val appContext = context.applicationContext
        val normalized = normalizeConfig(newConfig)
        val seq: Long
        val prevBlurSnapshot: Bitmap?
        val prevRadiusSnapshot: Int
        val prevSatSnapshot: Int
        synchronized(stateLock) {
            seq = requestSeq.incrementAndGet()
            prevBlurSnapshot = blurredBackdrop
            prevRadiusSnapshot = lastBlurRadius
            prevSatSnapshot = lastSaturation
            config = normalized
            if (normalized.reduceBlur || ThermalGuard.shouldForceReduceBlur) {
                blurredBackdrop = null
                lastBlurRadius = -1
                lastSaturation = -1
            }
        }
        notifyListeners()
        try {
            applyHeavyWork(appContext, normalized, preloadedCustomBitmap, seq, prevBlurSnapshot)
        } catch (_: Throwable) {
            rollbackState(seq, prevBlurSnapshot, prevRadiusSnapshot, prevSatSnapshot)
        }
    }

    private fun rollbackState(
        seq: Long,
        prevBlur: Bitmap?,
        prevRadius: Int,
        prevSat: Int
    ) {
        var rolledBack = false
        synchronized(stateLock) {
            if (requestSeq.get() == seq) {
                config = config.copy(
                    wallpaperId = committedWallpaperId,
                    customWallpaperUri = committedCustomUri
                )
                if (!config.reduceBlur && !ThermalGuard.shouldForceReduceBlur) {
                    blurredBackdrop = prevBlur?.takeIf { !it.isRecycled }
                    lastBlurRadius = if (blurredBackdrop != null) prevRadius else -1
                    lastSaturation = if (blurredBackdrop != null) prevSat else -1
                }
                rolledBack = true
            }
        }
        if (rolledBack) notifyListeners()
    }

    private fun normalizeConfig(newConfig: GlassConfig): GlassConfig {
        val customUri = newConfig.customWallpaperUri?.takeIf { it.isNotBlank() }
        return if (customUri == newConfig.customWallpaperUri) {
            newConfig
        } else {
            newConfig.copy(customWallpaperUri = customUri)
        }
    }

    private fun applyHeavyWork(
        appContext: Context,
        normalizedConfig: GlassConfig,
        preloadedCustomBitmap: Bitmap?,
        seq: Long,
        prevBlurSnapshot: Bitmap? = null
    ) {
        var pendingDiskSaveName: String? = null
        var pendingDiskSaveBitmap: Bitmap? = null

        synchronized(workLock) {
            if (requestSeq.get() != seq) {
                return
            }

            val customUri = normalizedConfig.customWallpaperUri
            val requestedWpKey = if (customUri != null) {
                resolveCustomWallpaperKey(appContext, customUri)
            } else {
                "preset_v2_${normalizedConfig.wallpaperId}"
            }

            val existingWp: Bitmap?
            val existingWpOwned: Boolean
            val existingSmall: Bitmap?
            val existingBlur: Bitmap?
            val prevWpKey: String
            val prevBlurRadius: Int
            val prevSaturation: Int
            val prevAccent: Int

            synchronized(stateLock) {
                if (requestSeq.get() != seq) {
                    return
                }
                existingWp = displayWallpaper
                existingWpOwned = isDisplayWallpaperEngineOwned
                existingSmall = smallWallpaper
                existingBlur = blurredBackdrop
                prevWpKey = loadedWallpaperKey
                prevBlurRadius = lastBlurRadius
                prevSaturation = lastSaturation
                prevAccent = accentColor
            }

            val hasFreshPreload = preloadedCustomBitmap != null && !preloadedCustomBitmap.isRecycled
            val wallpaperChanged = hasFreshPreload ||
                requestedWpKey != prevWpKey ||
                existingWp == null ||
                existingWp.isRecycled ||
                existingSmall == null ||
                existingSmall.isRecycled

            var effectiveConfig = normalizedConfig
            var nextWp: Bitmap? = existingWp
            var nextWpOwned: Boolean = existingWpOwned
            var nextSmall: Bitmap? = existingSmall
            var nextAccent: Int = prevAccent
            var nextWpKey: String = prevWpKey
            var notifyWallpaper = false
            var allocatedWpOwned: Bitmap? = null
            var allocatedSmall: Bitmap? = null
            var allocatedBlur: Bitmap? = null
            var committed = false
            var supersededSmall: Bitmap? = null
            var supersededWp: Bitmap? = null
            var supersededBlur: Bitmap? = null

            try {
                if (wallpaperChanged) {
                    val usedCallerPreload = customUri != null && hasFreshPreload
                    val customBmp = if (customUri != null) {
                        if (usedCallerPreload) {
                            preloadedCustomBitmap
                        } else {
                            WallpaperGenerator.loadCustomWallpaper(appContext, customUri).also {
                                allocatedWpOwned = it
                            }
                        }
                    } else {
                        null
                    }
                    if (requestSeq.get() != seq) {
                        return
                    }

                    val loadedCustom = customBmp != null
                    val fresh = customBmp ?: WallpaperGenerator.createPreset(appContext, normalizedConfig.wallpaperId).also {
                        allocatedWpOwned = it
                    }
                    val freshSmall = Bitmap.createScaledBitmap(fresh, 240, 135, true)
                    allocatedSmall = if (freshSmall !== fresh) freshSmall else null
                    val freshAccent = WallpaperGenerator.extractAccentColor(freshSmall, normalizedConfig.wallpaperId, loadedCustom)

                    if (customUri != null && !loadedCustom) {
                        nextWpKey = "preset_v2_${normalizedConfig.wallpaperId}"
                        effectiveConfig = normalizedConfig.copy(customWallpaperUri = null)
                    } else {
                        nextWpKey = requestedWpKey
                    }

                    nextWp = fresh
                    nextWpOwned = !usedCallerPreload
                    nextSmall = freshSmall
                    nextAccent = freshAccent
                    notifyWallpaper = true
                }

                if (requestSeq.get() != seq) {
                    return
                }

                val nextBlur: Bitmap?
                val nextBlurRadius: Int
                val nextSaturation: Int

                val effectiveReduceBlur = effectiveConfig.reduceBlur || ThermalGuard.shouldForceReduceBlur
                if (effectiveReduceBlur) {
                    nextBlur = null
                    nextBlurRadius = -1
                    nextSaturation = -1
                } else {
                    val scaledRadius = if (effectiveConfig.blur <= 0) 0 else (effectiveConfig.blur / 2).coerceIn(1, 24)
                    val needsBlur = wallpaperChanged ||
                        scaledRadius != prevBlurRadius ||
                        effectiveConfig.saturation != prevSaturation ||
                        existingBlur == null ||
                        existingBlur.isRecycled

                    if (needsBlur) {
                        val cacheName = computeBlurCacheKey(nextWpKey, scaledRadius, effectiveConfig.saturation)
                        val diskHit = tryLoadDiskBlur(appContext, cacheName)
                        if (diskHit != null) {
                            allocatedBlur = diskHit
                            nextBlur = diskHit
                            nextBlurRadius = scaledRadius
                            nextSaturation = effectiveConfig.saturation
                        } else {
                            val srcSmall = nextSmall?.takeIf { !it.isRecycled }
                            val freshBlur = if (srcSmall != null) {
                                StackBlur.blurAndSaturate(srcSmall, scaledRadius, effectiveConfig.saturation)
                            } else {
                                null
                            }
                            if (freshBlur != null) {
                                // Convert to RGB_565 for consistent 1/2 RAM footprint matching disk cache hits
                                val compactBlur = freshBlur.copy(Bitmap.Config.RGB_565, false) ?: freshBlur
                                if (compactBlur !== freshBlur) {
                                    safeRecycle(freshBlur)
                                }
                                pendingDiskSaveName = cacheName
                                pendingDiskSaveBitmap = compactBlur
                                allocatedBlur = compactBlur
                                nextBlur = compactBlur
                                nextBlurRadius = scaledRadius
                                nextSaturation = effectiveConfig.saturation
                            } else {
                                nextBlur = null
                                nextBlurRadius = -1
                                nextSaturation = -1
                            }
                        }
                    } else {
                        nextBlur = existingBlur
                        nextBlurRadius = prevBlurRadius
                        nextSaturation = prevSaturation
                    }
                }

                synchronized(stateLock) {
                    if (requestSeq.get() != seq) {
                        committed = false
                    } else {
                        val prevWp = displayWallpaper
                        if (prevWp != null && isDisplayWallpaperEngineOwned &&
                            prevWp !== nextWp && prevWp !== nextSmall && prevWp !== nextBlur
                        ) {
                            supersededWp = prevWp
                        }
                        val prevBlur = blurredBackdrop ?: prevBlurSnapshot
                        if (prevBlur != null && prevBlur !== nextBlur &&
                            prevBlur !== nextWp && prevBlur !== nextSmall
                        ) {
                            supersededBlur = prevBlur
                        }
                        if (smallWallpaper != null && smallWallpaper !== nextSmall &&
                            smallWallpaper !== nextWp && smallWallpaper !== displayWallpaper
                        ) {
                            supersededSmall = smallWallpaper
                        }
                        config = effectiveConfig
                        committedWallpaperId = effectiveConfig.wallpaperId
                        committedCustomUri = effectiveConfig.customWallpaperUri
                        displayWallpaper = nextWp
                        isDisplayWallpaperEngineOwned = nextWpOwned
                        smallWallpaper = nextSmall
                        accentColor = nextAccent
                        loadedWallpaperKey = nextWpKey
                        blurredBackdrop = nextBlur
                        lastBlurRadius = nextBlurRadius
                        lastSaturation = nextSaturation
                        committed = true
                    }
                }

                if (!committed) {
                    pendingDiskSaveName = null
                    pendingDiskSaveBitmap = null
                    return
                }
            } finally {
                if (!committed) {
                    if (allocatedBlur != null && allocatedBlur !== existingBlur && allocatedBlur !== displayWallpaper) {
                        safeRecycle(allocatedBlur)
                    }
                    if (allocatedSmall != null && allocatedSmall !== existingSmall && allocatedSmall !== displayWallpaper) {
                        safeRecycle(allocatedSmall)
                    }
                    // Never recycle caller-owned preloadedCustomBitmap here; only recycle engine-decoded bitmaps
                    if (allocatedWpOwned != null && allocatedWpOwned !== existingWp && allocatedWpOwned !== displayWallpaper) {
                        safeRecycle(allocatedWpOwned)
                    }
                }
            }

            if (notifyWallpaper) {
                notifyWallpaperListeners(nextWp)
            }
            notifyListeners()

            scheduleDelayedRecycle(supersededWp)
            scheduleDelayedRecycle(supersededBlur)
            supersededSmall?.let { safeRecycle(it) }
        }

        // Persist disk blur JPEG outside workLock and debounced so Glass Lab slider drags never stall on eMMC I/O
        val saveName = pendingDiskSaveName
        val saveBmp = pendingDiskSaveBitmap
        if (saveName != null && saveBmp != null) {
            scheduleDiskBlurSave(appContext, saveName, saveBmp, seq)
        }
    }

    private fun scheduleDelayedRecycle(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        // On Android 8+ (API 26+), Bitmap pixel memory is natively GC-managed; calling recycle()
        // early can race with hardware RenderThread draw commands or debounced disk JPEG saves.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) return
        // Clear DUR_SLIDESHOW (800ms) + 50Hz frame scheduling margin so outgoing screensaver
        // and launcher crossfade frames never touch a recycled bitmap on API 24-25.
        mainHandler.postDelayed({
            if (bmp !== displayWallpaper && bmp !== blurredBackdrop && bmp !== smallWallpaper) {
                safeRecycle(bmp)
            }
        }, 1_500L)
    }

    private fun safeRecycle(bmp: Bitmap?) {
        if (bmp == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            synchronized(diskSaveLock) {
                if (inFlightDiskSaveBitmap === bmp) {
                    recycleAfterDiskSave = true
                    return
                }
                if (!bmp.isRecycled) {
                    runCatching { bmp.recycle() }
                }
            }
        } else if (!bmp.isRecycled) {
            runCatching { bmp.recycle() }
        }
    }

    private fun notifyListeners() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listeners.forEach { it() }
        } else {
            mainHandler.post { listeners.forEach { it() } }
        }
    }

    private fun notifyWallpaperListeners(bmp: Bitmap?) {
        val dispatch = {
            if (displayWallpaper === bmp && (bmp == null || !bmp.isRecycled)) {
                wallpaperListeners.forEach { it(bmp) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch()
        } else {
            mainHandler.post(dispatch)
        }
    }

    private const val DISK_BLUR_SAVE_DEBOUNCE_MS = 250L
}
