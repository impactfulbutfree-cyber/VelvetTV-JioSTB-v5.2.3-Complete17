package com.auratv.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Looper
import android.util.LruCache
import com.auratv.launcher.R
import com.auratv.launcher.data.LocalDropServer
import com.auratv.launcher.glass.WallpaperGenerator
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Provides full-bleed 16:9 HD (640x360) Aura Prism Liquid Glass brand banners for 42 popular
 * TV, streaming, Jio STB, and sideloaded utility apps (from bundled HD drawable-nodpi assets
 * with procedural Canvas fallback), plus a sculpted LiquidGlassWaveDrawable card backdrop,
 * contrast-aware squircle icon backings, and color-matched ambient glow hues so every app on
 * the device shares one cohesive high-definition Liquid Glass icon pack.
 */
object BrandBannerFactory {

    // Bounded 16 MB LruCache (~17 decoded 640x360 ARGB_8888 HD banners) — covers a full grid + dock
    // smoothly while staying safely within 2 GB Jio STB RAM budgets (evicted in onTrimMemory; lazy for JVM unit tests).
    private val cache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(16 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                if (value.isRecycled) 1 else (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }
    private val cacheSizedForDevice = AtomicBoolean(false)
    private val dominantColorCache = ConcurrentHashMap<String, Int>()
    private val darkIconCache = ConcurrentHashMap<String, Boolean>()
    private val customBannerPresenceCache = ConcurrentHashMap<String, Boolean>()
    private val brandKeyCache = ConcurrentHashMap<String, String>()
    private val waveBackdropCache: LruCache<Int, Bitmap> by lazy {
        LruCache<Int, Bitmap>(24)
    }

    private fun ensureCacheSized(context: Context) {
        if (cacheSizedForDevice.compareAndSet(false, true)) {
            if (WallpaperGenerator.isLowRamEnvironment(context.applicationContext)) {
                cache.resize(8 * 1024)
            }
        }
    }

    fun currentCacheSizeKb(): Int = cache.size()

    fun clearCache() {
        cache.evictAll()
        waveBackdropCache.evictAll()
        customBannerPresenceCache.clear()
        dominantColorCache.clear()
        darkIconCache.clear()
        brandKeyCache.clear()
    }

    fun evictBanner(packageName: String?) {
        if (packageName.isNullOrBlank()) return
        cache.remove("custom_$packageName")
        customBannerPresenceCache.remove(packageName)
        evictDominantColor(packageName)
    }

    fun peekCachedBrandBanner(context: Context, packageName: String, label: String): Drawable? {
        ensureCacheSized(context)
        val customKey = "custom_$packageName"
        cache.get(customKey)?.let { bmp ->
            if (!bmp.isRecycled) return BitmapDrawable(context.resources, bmp)
        }
        val safePkg = LocalDropServer.sanitizePackageName(packageName)
        if (safePkg.isNotEmpty() && customBannerPresenceCache[packageName] != false) {
            return null
        }
        val key = detectBrandKey(packageName, label) ?: return null
        val cached = cache.get(key) ?: return null
        return if (!cached.isRecycled) BitmapDrawable(context.resources, cached) else null
    }

    fun hasCustomBannerOnDisk(@Suppress("UNUSED_PARAMETER") context: Context, packageName: String): Boolean {
        val safePkg = LocalDropServer.sanitizePackageName(packageName)
        if (safePkg.isEmpty()) return false
        return customBannerPresenceCache[packageName] == true
    }

    fun isKnownNoCustomBannerOnDisk(packageName: String): Boolean =
        LocalDropServer.sanitizePackageName(packageName).isEmpty() || customBannerPresenceCache[packageName] == false

    fun isGenericCategoryBanner(packageName: String, label: String): Boolean =
        when (detectBrandKey(packageName, label)) {
            "vpn", "files", "browser", "settings" -> true
            else -> false
        }

    fun peekDominantColor(packageName: String): Int? = dominantColorCache[packageName]

    fun peekDarkIcon(packageName: String): Boolean? = darkIconCache[packageName]

    fun getBrandBanner(context: Context, packageName: String, label: String): Drawable? {
        ensureCacheSized(context)
        // 1. User-uploaded custom banner via Wi-Fi Drop takes highest priority
        val safePkg = LocalDropServer.sanitizePackageName(packageName)
        if (safePkg.isNotEmpty()) {
            val customKey = "custom_$packageName"
            val customFile = File(File(context.applicationContext.filesDir, "custom_banners"), "$safePkg.png")
            if (customFile.exists() && customFile.length() > 0L) {
                val cachedCustom = cache.get(customKey)
                if (cachedCustom != null && !cachedCustom.isRecycled) {
                    customBannerPresenceCache[packageName] = true
                    return BitmapDrawable(context.resources, cachedCustom)
                }
                val decoded = runCatching {
                    val lowRam = WallpaperGenerator.isLowRamEnvironment(context.applicationContext)
                    val targetW = if (lowRam) 320 else 640
                    val targetH = if (lowRam) 180 else 360
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(customFile.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply {
                        inScaled = false
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    BitmapFactory.decodeFile(customFile.absolutePath, opts)
                }.getOrNull()
                if (decoded != null && !decoded.isRecycled) {
                    customBannerPresenceCache[packageName] = true
                    cache.put(customKey, decoded)
                    return BitmapDrawable(context.resources, decoded)
                } else {
                    customBannerPresenceCache[packageName] = false
                    cache.remove(customKey)
                }
            } else {
                customBannerPresenceCache[packageName] = false
                cache.remove(customKey)
            }
        }

        // 2. Bundled studio brand artwork or vector fallback
        val key = detectBrandKey(packageName, label) ?: return null
        val cached = cache.get(key)
        if (cached != null && !cached.isRecycled) {
            return BitmapDrawable(context.resources, cached)
        }
        val appCtx = context.applicationContext
        val bmp = decodeBundledBanner(appCtx, key) ?: renderBannerBitmap(key)
        cache.put(key, bmp)
        return BitmapDrawable(context.resources, bmp)
    }

    private fun getBrandBannerResId(key: String): Int? = when (key) {
        "netflix" -> R.drawable.banner_netflix
        "youtube" -> R.drawable.banner_youtube
        "smarttube" -> R.drawable.banner_smarttube
        "ytmusic" -> R.drawable.banner_ytmusic
        "ytkids" -> R.drawable.banner_ytkids
        "prime" -> R.drawable.banner_prime
        "jiohotstar" -> R.drawable.banner_jiohotstar
        "disneyplus" -> R.drawable.banner_disneyplus
        "jiocinema" -> R.drawable.banner_jiocinema
        "jiotvplus" -> R.drawable.banner_jiotvplus
        "jiosaavn" -> R.drawable.banner_jiosaavn
        "jiogames" -> R.drawable.banner_jiogames
        "jiosphere" -> R.drawable.banner_jiosphere
        "sonyliv" -> R.drawable.banner_sonyliv
        "zee5" -> R.drawable.banner_zee5
        "mxplayer" -> R.drawable.banner_mxplayer
        "airtelxstream" -> R.drawable.banner_airtelxstream
        "sunnxt" -> R.drawable.banner_sunnxt
        "discoveryplus" -> R.drawable.banner_discoveryplus
        "max" -> R.drawable.banner_max
        "hulu" -> R.drawable.banner_hulu
        "paramountplus" -> R.drawable.banner_paramountplus
        "spotify" -> R.drawable.banner_spotify
        "plex" -> R.drawable.banner_plex
        "stremio" -> R.drawable.banner_stremio
        "jellyfin" -> R.drawable.banner_jellyfin
        "tivimate" -> R.drawable.banner_tivimate
        "crunchyroll" -> R.drawable.banner_crunchyroll
        "twitch" -> R.drawable.banner_twitch
        "kodi" -> R.drawable.banner_kodi
        "vlc" -> R.drawable.banner_vlc
        "aurorastore" -> R.drawable.banner_aurorastore
        "playstore" -> R.drawable.banner_playstore
        "localsend" -> R.drawable.banner_localsend
        "tvbro" -> R.drawable.banner_tvbro
        "micbridge" -> R.drawable.banner_micbridge
        "shevery" -> R.drawable.banner_shevery
        "telegram" -> R.drawable.banner_telegram
        "vpn" -> R.drawable.banner_vpn
        "settings" -> R.drawable.banner_settings
        "files" -> R.drawable.banner_files
        "browser" -> R.drawable.banner_browser
        else -> null
    }

    private fun decodeBundledBanner(context: Context, key: String): Bitmap? {
        val resId = getBrandBannerResId(key) ?: return null
        val lowRam = WallpaperGenerator.isLowRamEnvironment(context.applicationContext)
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inMutable = false
                inSampleSize = if (lowRam) 2 else 1
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeResource(context.resources, resId, opts)
        }.getOrNull()
    }

    fun getBrandGlowColor(packageName: String, label: String): Int? = when (detectBrandKey(packageName, label)) {
        "netflix" -> 0xFFEF4444.toInt()
        "youtube", "smarttube", "ytmusic", "ytkids" -> 0xFFFF3B30.toInt()
        "prime" -> 0xFF38BDF8.toInt()
        "jiohotstar" -> 0xFFD946EF.toInt()
        "disneyplus" -> 0xFF38BDF8.toInt()
        "jiotvplus" -> 0xFFEF4444.toInt()
        "jiosaavn" -> 0xFF14B8A6.toInt()
        "jiogames" -> 0xFF8B5CF6.toInt()
        "jiosphere" -> 0xFF38BDF8.toInt()
        "sonyliv" -> 0xFFF59E0B.toInt()
        "zee5" -> 0xFFA855F7.toInt()
        "mxplayer" -> 0xFF3B82F6.toInt()
        "airtelxstream" -> 0xFFE11D48.toInt()
        "sunnxt" -> 0xFFF59E0B.toInt()
        "discoveryplus" -> 0xFF0EA5E9.toInt()
        "max" -> 0xFF3B82F6.toInt()
        "hulu" -> 0xFF1CE783.toInt()
        "paramountplus" -> 0xFF60A5FA.toInt()
        "spotify" -> 0xFF22C55E.toInt()
        "plex" -> 0xFFF59E0B.toInt()
        "stremio" -> 0xFF8B5CF6.toInt()
        "jellyfin" -> 0xFFA855F7.toInt()
        "tivimate" -> 0xFF14B8A6.toInt()
        "jiocinema" -> 0xFFEC4899.toInt()
        "crunchyroll" -> 0xFFF97316.toInt()
        "twitch" -> 0xFFA855F7.toInt()
        "kodi" -> 0xFF38BDF8.toInt()
        "vlc" -> 0xFFFB923C.toInt()
        "aurorastore" -> 0xFF60A5FA.toInt()
        "playstore" -> 0xFF34D399.toInt()
        "localsend" -> 0xFF14B8A6.toInt()
        "tvbro" -> 0xFF60A5FA.toInt()
        "micbridge" -> 0xFFF59E0B.toInt()
        "shevery" -> 0xFF8B5CF6.toInt()
        "telegram" -> 0xFF38BDF8.toInt()
        "vpn" -> 0xFF10B981.toInt()
        "settings", "files", "browser" -> 0xFF94A3B8.toInt()
        else -> dominantColorCache[packageName]
    }

    fun evictDominantColor(packageName: String?) {
        if (packageName.isNullOrBlank()) {
            dominantColorCache.clear()
            darkIconCache.clear()
        } else {
            dominantColorCache.remove(packageName)
            darkIconCache.remove(packageName)
        }
    }

    /**
     * Single-pass icon analysis extracting both the balanced luminous dominant color and
     * whether the icon is predominantly dark from a single 16x16 bitmap sample.
     */
    fun analyzeIcon(
        packageName: String,
        icon: Drawable?,
        fallback: Int = 0xFF60A5FA.toInt()
    ): Pair<Int, Boolean> {
        val cachedColor = dominantColorCache[packageName]
        val cachedDark = darkIconCache[packageName]
        if (cachedColor != null && cachedDark != null) {
            return cachedColor to cachedDark
        }
        if (icon == null) return (cachedColor ?: fallback) to (cachedDark ?: false)

        val result = runCatching {
            val sampleSize = 16
            val bmp = sampleDrawableToBitmap(icon, sampleSize) ?: return fallback to false
            try {
                val hsv = FloatArray(3)
                var bestScore = -1f
                var bestColor = fallback
                var rSum = 0L
                var gSum = 0L
                var bSum = 0L
                var colorOpaqueCount = 0L
                var lumSum = 0.0
                var lumOpaqueCount = 0

                val pixels = IntArray(sampleSize * sampleSize)
                bmp.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
                for (px in pixels) {
                    val alpha = Color.alpha(px)
                    if (alpha < 120) continue
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                    lumSum += lum
                    lumOpaqueCount++

                    if (alpha < 140) continue
                    rSum += r
                    gSum += g
                    bSum += b
                    colorOpaqueCount++

                    Color.colorToHSV(px, hsv)
                    val sat = hsv[1]
                    val v = hsv[2]
                    if (v < 0.16f || (sat < 0.10f && v > 0.90f)) continue
                    val score = sat * 0.72f + v * 0.28f
                    if (score > bestScore) {
                        bestScore = score
                        bestColor = px
                    }
                }

                val isDark = lumOpaqueCount > 0 && (lumSum / lumOpaqueCount) < 0.34
                val chosen = if (bestScore > 0f) {
                    bestColor
                } else if (colorOpaqueCount > 0L) {
                    Color.rgb(
                        (rSum / colorOpaqueCount).toInt(),
                        (gSum / colorOpaqueCount).toInt(),
                        (bSum / colorOpaqueCount).toInt()
                    )
                } else {
                    fallback
                }

                Color.colorToHSV(chosen, hsv)
                if (hsv[1] > 0.08f) {
                    hsv[1] = hsv[1].coerceIn(0.42f, 0.85f)
                }
                hsv[2] = hsv[2].coerceIn(0.72f, 0.96f)
                Color.HSVToColor(hsv) to isDark
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }.getOrDefault(fallback to false)

        dominantColorCache[packageName] = result.first
        darkIconCache[packageName] = result.second
        return result
    }

    /**
     * Detects whether an app icon is predominantly dark so it receives a higher-contrast
     * frosted squircle backing on dark glass cards (e.g., dark monochrome logos).
     */
    fun isDarkIcon(packageName: String, icon: Drawable?): Boolean {
        darkIconCache[packageName]?.let { return it }
        if (icon == null) return false
        return analyzeIcon(packageName, icon).second
    }

    /**
     * Extracts and caches a balanced luminous dominant hue from an app icon for
     * dark-glass card tinting and ambient focus halos.
     */
    fun extractDominantColor(packageName: String, icon: Drawable?, fallback: Int = 0xFF60A5FA.toInt()): Int {
        dominantColorCache[packageName]?.let { return it }
        if (icon == null) return fallback
        return analyzeIcon(packageName, icon, fallback).first
    }

    private fun sampleDrawableToBitmap(icon: Drawable, sampleSize: Int): Bitmap? {
        val rawBmp = (icon as? BitmapDrawable)?.bitmap
        if (rawBmp != null && !rawBmp.isRecycled && rawBmp.width > 0 && rawBmp.height > 0) {
            val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                rawBmp.config == Bitmap.Config.HARDWARE
            val softBmp = if (isHardware) {
                rawBmp.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                rawBmp
            }
            if (softBmp != null && !softBmp.isRecycled) {
                try {
                    val scaled = Bitmap.createScaledBitmap(softBmp, sampleSize, sampleSize, true)
                    if (scaled !== softBmp) {
                        return scaled
                    }
                    val copy = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888)
                    Canvas(copy).drawBitmap(softBmp, 0f, 0f, null)
                    return copy
                } finally {
                    if (softBmp !== rawBmp && !softBmp.isRecycled) {
                        softBmp.recycle()
                    }
                }
            }
        }
        val constantState = icon.constantState
        if (constantState == null && Looper.myLooper() != Looper.getMainLooper()) {
            return null
        }
        val bmp = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val clone = constantState?.newDrawable()?.mutate() ?: icon
        val prevBounds = Rect(clone.bounds)
        try {
            clone.setBounds(0, 0, sampleSize, sampleSize)
            clone.draw(c)
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        } finally {
            clone.bounds = prevBounds
        }
        return bmp
    }

    /**
     * Sculpted obsidian Liquid Glass card background tinted from the app's dominant color,
     * with flowing specular silk-glass waves matching the bundled HD Aura Prism icon pack
     * so every installed or sideloaded app blends seamlessly into the grid and dock.
     */
    fun peekWaveBackdrop(dominantColor: Int): Bitmap? =
        waveBackdropCache.get(quantizeWaveColor(dominantColor))?.takeIf { !it.isRecycled }

    fun prebakeWaveBackdrop(dominantColor: Int): Bitmap? =
        getOrBakeWaveBackdrop(dominantColor)

    fun createUnifiedCardBackground(dominantColor: Int, prebakedBitmap: Bitmap? = null): Drawable =
        LiquidGlassWaveDrawable(dominantColor, prebakedBitmap)

    private fun quantizeWaveColor(dominantColor: Int): Int {
        val r = Color.red(dominantColor) and 0xF0
        val g = Color.green(dominantColor) and 0xF0
        val b = Color.blue(dominantColor) and 0xF0
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun getOrBakeWaveBackdrop(dominantColor: Int): Bitmap? {
        val key = quantizeWaveColor(dominantColor)
        waveBackdropCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val bw = 160
        val bh = 90
        val bmp = runCatching {
            Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
        }.getOrNull() ?: return null

        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(10, 12, 18))

        val wf = bw.toFloat()
        val hf = bh.toFloat()
        val r = Color.red(key)
        val g = Color.green(key)
        val b = Color.blue(key)

        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val topLeft = Color.argb(
            238,
            (14 + r * 0.24f).toInt().coerceIn(0, 255),
            (16 + g * 0.24f).toInt().coerceIn(0, 255),
            (24 + b * 0.24f).toInt().coerceIn(0, 255)
        )
        val mid = Color.argb(
            244,
            (10 + r * 0.09f).toInt().coerceIn(0, 255),
            (12 + g * 0.09f).toInt().coerceIn(0, 255),
            (18 + b * 0.09f).toInt().coerceIn(0, 255)
        )
        val bottomRight = Color.argb(
            242,
            (14 + r * 0.28f).toInt().coerceIn(0, 255),
            (16 + g * 0.28f).toInt().coerceIn(0, 255),
            (24 + b * 0.28f).toInt().coerceIn(0, 255)
        )
        basePaint.shader = LinearGradient(
            0f, 0f, wf, hf,
            intArrayOf(topLeft, mid, bottomRight),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, wf, hf, basePaint)

        // Soft luminous ambient pool behind bottom-right sculpted wave
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        glowPaint.shader = RadialGradient(
            wf * 0.82f, hf * 0.86f, wf * 0.58f,
            intArrayOf(Color.argb(120, r, g, b), Color.argb(38, r, g, b), Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, wf, hf, glowPaint)

        // Primary sweeping liquid-glass ribbon (lower-right)
        val wave1Path = Path().apply {
            moveTo(wf * 0.28f, hf * 1.05f)
            cubicTo(wf * 0.52f, hf * 0.78f, wf * 0.72f, hf * 0.58f, wf * 1.04f, hf * 0.44f)
            lineTo(wf * 1.04f, hf * 1.05f)
            close()
        }
        // Secondary glossy highlight fold
        val wave2Path = Path().apply {
            moveTo(wf * 0.42f, hf * 1.02f)
            cubicTo(wf * 0.62f, hf * 0.80f, wf * 0.78f, hf * 0.66f, wf * 1.02f, hf * 0.58f)
        }
        // Subtle upper-left specular glass sweep
        val topWavePath = Path().apply {
            moveTo(-wf * 0.04f, hf * 0.26f)
            cubicTo(wf * 0.18f, hf * 0.08f, wf * 0.44f, hf * 0.04f, wf * 0.68f, -hf * 0.04f)
        }

        val specR = (r * 0.55f + 255f * 0.45f).toInt().coerceIn(0, 255)
        val specG = (g * 0.55f + 255f * 0.45f).toInt().coerceIn(0, 255)
        val specB = (b * 0.55f + 255f * 0.45f).toInt().coerceIn(0, 255)

        val waveFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                wf * 0.35f, hf, wf, hf * 0.45f,
                intArrayOf(
                    Color.argb(26, r, g, b),
                    Color.argb(72, specR, specG, specB),
                    Color.argb(34, r, g, b)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(wave1Path, waveFillPaint)

        val waveStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (hf * 0.018f).coerceAtLeast(1.25f)
            shader = LinearGradient(
                wf * 0.30f, hf, wf, hf * 0.40f,
                intArrayOf(Color.TRANSPARENT, Color.argb(128, specR, specG, specB), Color.argb(40, 255, 255, 255)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(wave2Path, waveStrokePaint)
        canvas.drawPath(topWavePath, waveStrokePaint)

        // Top specular bevel edge
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f, 0f, 0f, hf * 0.16f,
                intArrayOf(Color.argb(54, 255, 255, 255), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, wf, hf * 0.16f, rimPaint)

        waveBackdropCache.put(key, bmp)
        return bmp
    }

    /**
     * Single-blit pre-baked 160x90 RGB_565 sculpted liquid-glass backdrop for fallback app tiles.
     */
    private class LiquidGlassWaveDrawable(
        private val dominantColor: Int,
        prebakedBitmap: Bitmap? = null
    ) : Drawable() {
        private val blitPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private var currentAlpha = 255
        private var bakedBitmap: Bitmap? = prebakedBitmap?.takeIf { !it.isRecycled }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            var bmp = bakedBitmap
            if (bmp == null || bmp.isRecycled) {
                bmp = synchronized(waveBackdropCache) { waveBackdropCache.get(dominantColor) }
                    ?.takeIf { !it.isRecycled }
                bakedBitmap = bmp
            }
            if (bmp != null && !bmp.isRecycled) {
                canvas.drawBitmap(bmp, null, b, blitPaint)
            } else {
                // Lightweight zero-allocation fallback if cache was evicted under memory pressure
                val prevColor = blitPaint.color
                blitPaint.color = Color.argb(
                    currentAlpha,
                    (Color.red(dominantColor) * 0.24f).toInt(),
                    (Color.green(dominantColor) * 0.24f).toInt(),
                    (Color.blue(dominantColor) * 0.28f).toInt()
                )
                canvas.drawRect(b, blitPaint)
                blitPaint.color = prevColor
            }
        }

        override fun setAlpha(alpha: Int) {
            val clamped = alpha.coerceIn(0, 255)
            currentAlpha = clamped
            blitPaint.alpha = clamped
            invalidateSelf()
        }

        override fun getAlpha(): Int = currentAlpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            blitPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * Glossy 3D-lit squircle glass backing behind fallback app icons, with an automatic soft
     * luminous lift for dark icons so they remain crisp and legible on dark liquid-glass cards.
     */
    fun createIconBackingDrawable(dominantColor: Int, isDarkIcon: Boolean, density: Float): Drawable {
        val strokePx = (1.1f * density).toInt().coerceAtLeast(1)
        val radiusPx = 12f * density
        return if (isDarkIcon) {
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.argb(156, 244, 248, 255),
                    Color.argb(108, 210, 224, 244)
                )
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setStroke(strokePx, Color.argb(145, 255, 255, 255))
            }
        } else {
            val r = (196 + Color.red(dominantColor) * 0.22f).toInt().coerceIn(0, 255)
            val g = (206 + Color.green(dominantColor) * 0.22f).toInt().coerceIn(0, 255)
            val b = (224 + Color.blue(dominantColor) * 0.22f).toInt().coerceIn(0, 255)
            GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.argb(66, r, g, b),
                    Color.argb(26, 255, 255, 255)
                )
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setStroke(strokePx, Color.argb(88, 255, 255, 255))
            }
        }
    }

    /**
     * Backward-compatible alias for translucent dark-tinted card background.
     */
    fun createSideloadCardBackground(dominantColor: Int): Drawable =
        createUnifiedCardBackground(dominantColor)

    /**
     * Renders a crisp 16:9 sculpted liquid-glass card thumbnail for App Options.
     */
    fun createSideloadThumbnailBanner(
        context: Context,
        icon: Drawable?,
        dominantColor: Int,
        isDarkIcon: Boolean = false
    ): Drawable {
        val w = 400
        val h = 225
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        try {
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(12, 15, 24))
            val bg = createUnifiedCardBackground(dominantColor)
            bg.setBounds(0, 0, w, h)
            bg.draw(c)

            val r = Color.red(dominantColor)
            val g = Color.green(dominantColor)
            val b = Color.blue(dominantColor)
            drawAmbientBlob(c, w * 0.5f, h * 0.5f, 150f, Color.argb(72, r, g, b))

            val badgeSize = 124
            val badgeLeft = (w - badgeSize) / 2
            val badgeTop = (h - badgeSize) / 2
            val badge = createIconBackingDrawable(dominantColor, isDarkIcon, 2.5f)
            badge.setBounds(badgeLeft, badgeTop, badgeLeft + badgeSize, badgeTop + badgeSize)
            badge.draw(c)

            if (icon != null) {
                val iconSize = 90
                val left = (w - iconSize) / 2
                val top = (h - iconSize) / 2
                val rawBmp = (icon as? BitmapDrawable)?.bitmap
                if (rawBmp != null && !rawBmp.isRecycled && rawBmp.width > 0 && rawBmp.height > 0) {
                    val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        rawBmp.config == Bitmap.Config.HARDWARE
                    val softBmp = if (isHardware) {
                        rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        rawBmp
                    }
                    if (softBmp != null && !softBmp.isRecycled) {
                        try {
                            val dst = Rect(left, top, left + iconSize, top + iconSize)
                            c.drawBitmap(softBmp, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        } finally {
                            if (softBmp !== rawBmp && !softBmp.isRecycled) {
                                softBmp.recycle()
                            }
                        }
                    }
                } else {
                    val clone = icon.constantState?.newDrawable()?.mutate() ?: icon
                    val prevBounds = Rect(clone.bounds)
                    try {
                        clone.setBounds(left, top, left + iconSize, top + iconSize)
                        clone.draw(c)
                    } finally {
                        clone.bounds = prevBounds
                    }
                }
            }
            return BitmapDrawable(context.resources, bmp)
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        }
    }

    private fun renderBannerBitmap(key: String): Bitmap {
        val w = 320
        val h = 180
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        when (key) {
            "netflix" -> {
                c.drawColor(Color.parseColor("#0B0C10"))
                drawAmbientBlob(c, w * 0.25f, h * 0.72f, 140f, Color.argb(120, 229, 9, 20))
                drawAmbientBlob(c, w * 0.80f, h * 0.28f, 110f, Color.argb(65, 185, 28, 28))
                p.color = Color.parseColor("#E50914")
                p.textSize = 54f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                p.letterSpacing = 0.06f
                c.drawText("NETFLIX", w * 0.5f, 108f, p)
            }
            "youtube" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#18181C"), Color.parseColor("#101116"), Color.parseColor("#241418")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.78f, h * 0.25f, 120f, Color.argb(85, 239, 68, 68))

                p.textSize = 40f
                p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                val textW = p.measureText("YouTube")
                val iconW = 66f
                val gap = 12f
                val startX = ((w - (iconW + gap + textW)) * 0.5f).coerceAtLeast(16f)

                p.color = Color.parseColor("#FF0000")
                c.drawRoundRect(RectF(startX, 66f, startX + iconW, 114f), 13f, 13f, p)
                p.color = Color.WHITE
                val tri = Path().apply {
                    moveTo(startX + 26f, 78f)
                    lineTo(startX + 46f, 90f)
                    lineTo(startX + 26f, 102f)
                    close()
                }
                c.drawPath(tri, p)
                p.color = Color.WHITE
                c.drawText("YouTube", startX + iconW + gap, 104f, p)
            }
            "prime" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#081B4B"), Color.parseColor("#073B8C"), Color.parseColor("#0EA5E9")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.82f, h * 0.82f, 135f, Color.argb(120, 56, 189, 248))

                p.color = Color.WHITE
                p.textSize = 38f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("prime video", w * 0.5f, 94f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 5.5f
                p.strokeCap = Paint.Cap.ROUND
                val arc = Path().apply {
                    moveTo(100f, 112f)
                    quadTo(160f, 134f, 218f, 112f)
                }
                c.drawPath(arc, p)
            }
            "spotify" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#0A1610"), Color.parseColor("#0E2216"), Color.parseColor("#0A140F")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.30f, h * 0.50f, 125f, Color.argb(75, 30, 215, 96))

                p.textSize = 39f
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                val textW = p.measureText("Spotify")
                val circleD = 56f
                val gap = 14f
                val startX = ((w - (circleD + gap + textW)) * 0.5f).coerceAtLeast(16f)
                val cx = startX + 28f

                p.color = Color.parseColor("#1ED760")
                c.drawCircle(cx, 90f, 28f, p)
                p.color = Color.parseColor("#0B1610")
                p.style = Paint.Style.STROKE
                p.strokeWidth = 4.5f
                p.strokeCap = Paint.Cap.ROUND
                c.drawArc(RectF(cx - 18f, 75f, cx + 18f, 95f), 205f, 130f, false, p)
                c.drawArc(RectF(cx - 14f, 84f, cx + 14f, 102f), 205f, 130f, false, p)
                c.drawArc(RectF(cx - 10f, 93f, cx + 10f, 108f), 205f, 130f, false, p)
                p.style = Paint.Style.FILL
                p.color = Color.parseColor("#1ED760")
                c.drawText("Spotify", startX + circleD + gap, 103f, p)
            }
            "plex" -> {
                p.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(Color.parseColor("#1C140C"), Color.parseColor("#0E0C0A")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.50f, h * 0.45f, 130f, Color.argb(75, 229, 160, 13))

                p.textSize = 60f
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                val pleW = p.measureText("ple")
                val chevW = 48f
                val gap = 6f
                val startX = ((w - (pleW + gap + chevW)) * 0.5f).coerceAtLeast(16f)
                p.color = Color.WHITE
                c.drawText("ple", startX, 110f, p)

                val chevX = startX + pleW + gap
                p.color = Color.parseColor("#E5A00D")
                val chev = Path().apply {
                    moveTo(chevX, 64f)
                    lineTo(chevX + 26f, 64f)
                    lineTo(chevX + chevW, 90f)
                    lineTo(chevX + 26f, 116f)
                    lineTo(chevX, 116f)
                    lineTo(chevX + 22f, 90f)
                    close()
                }
                c.drawPath(chev, p)
            }
            "jiohotstar" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#0B163D"), Color.parseColor("#1D1446"), Color.parseColor("#8A1458")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.26f, h * 0.30f, 125f, Color.argb(95, 14, 165, 233))
                drawAmbientBlob(c, w * 0.78f, h * 0.72f, 120f, Color.argb(105, 236, 72, 153))
                p.color = Color.WHITE
                p.textSize = 40f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("JioHotstar", w * 0.5f, 104f, p)
            }
            "jiotvplus" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#3B0A10"), Color.parseColor("#5C1018"), Color.parseColor("#1C070A")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.72f, h * 0.32f, 125f, Color.argb(95, 239, 68, 68))
                p.color = Color.WHITE
                p.textSize = 44f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("Jio TV+", w * 0.5f, 106f, p)
            }
            "jiocinema" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#7A0D48"), Color.parseColor("#4A0E36")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                drawAmbientBlob(c, w * 0.25f, h * 0.35f, 120f, Color.argb(90, 236, 72, 153))
                p.color = Color.WHITE
                p.textSize = 40f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("JioCinema", w * 0.5f, 104f, p)
            }
            "crunchyroll" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#7C3A06"), Color.parseColor("#3B1904")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                p.color = Color.parseColor("#F97316")
                p.textSize = 36f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("Crunchyroll", w * 0.5f, 102f, p)
            }
            "twitch" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#4C1D95"), Color.parseColor("#2E1065")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                p.color = Color.WHITE
                p.textSize = 44f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("twitch", w * 0.5f, 106f, p)
            }
            "kodi" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#1E3A4C"), Color.parseColor("#11212D")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                p.color = Color.parseColor("#E2E8F0")
                p.textSize = 44f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif-light", Typeface.BOLD)
                p.letterSpacing = 0.10f
                c.drawText("KODI", w * 0.5f, 106f, p)
            }
            "vlc" -> {
                p.shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.parseColor("#472C16"), Color.parseColor("#24180F")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
                p.shader = null
                p.color = Color.parseColor("#FB923C")
                p.textSize = 46f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText("VLC", w * 0.5f, 106f, p)
            }
            else -> {
                val bg = LiquidGlassWaveDrawable(0xFF60A5FA.toInt())
                bg.setBounds(0, 0, w, h)
                bg.draw(c)
                p.color = Color.WHITE
                p.textSize = 36f
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                c.drawText(key.uppercase(Locale.ROOT), w * 0.5f, 102f, p)
            }
        }

        return bmp
    }

    private fun drawAmbientBlob(c: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        val bp = Paint(Paint.ANTI_ALIAS_FLAG)
        bp.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(color, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, radius, bp)
    }

    internal fun detectBrandKey(pkg: String, label: String): String? {
        val cacheKey = "$pkg\u0000$label"
        brandKeyCache[cacheKey]?.let { cached ->
            return cached.ifEmpty { null }
        }
        val result = detectBrandKeyUncached(pkg, label)
        if (brandKeyCache.size > 512) {
            brandKeyCache.clear()
        }
        brandKeyCache[cacheKey] = result ?: ""
        return result
    }

    private fun detectBrandKeyUncached(pkg: String, label: String): String? {
        val p = pkg.lowercase(Locale.ROOT)
        val l = label.lowercase(Locale.ROOT).trim()
        val isYoutubeSibling = p.contains("music") || p.contains("kids") || p.contains("studio") || p.contains("creator") ||
            p.contains("unplugged") || l.contains("music") || l.contains("kids") || l.contains("studio") || l.contains("youtube tv")
        val isPlexSibling = p.contains("plexamp") || p.contains("dash") || l.contains("plexamp") || l.contains("dash")
        return when {
            p.contains("teamsmart") || p.contains("smarttube") || l.contains("smarttube") -> "smarttube"
            (p.contains("youtube") && (p.contains("music") || p.contains("tvmusic"))) || l == "youtube music" || l == "yt music" -> "ytmusic"
            (p.contains("youtube") && (p.contains("kids") || p.contains("tvkids"))) || l == "youtube kids" || l == "yt kids" -> "ytkids"
            !isYoutubeSibling && (p.contains("youtube") || l == "youtube") -> "youtube"
            p.contains("netflix") || l.contains("netflix") -> "netflix"
            !isPlexSibling && (p.startsWith("com.plexapp.") || p == "com.plexapp.android" || l == "plex") -> "plex"
            p.contains("amazonvideo") || p.contains("amazon.avod") || l.contains("prime video") -> "prime"
            p.contains("hotstar") || l.contains("hotstar") -> "jiohotstar"
            p.contains("disney.disneyplus") || l == "disney+" || l == "disney plus" -> "disneyplus"
            p.contains("sonyliv") || l.contains("sonyliv") || l == "sony liv" -> "sonyliv"
            p == "com.graymatrix.did" || p.contains("zee5") || l == "zee5" -> "zee5"
            p.contains("jiobeats") || p.contains("jiosaavn") || p.contains("saavn") || l.contains("jiosaavn") || l.contains("saavn") -> "jiosaavn"
            p.contains("jiogames") || p.contains("jiogame") || l.contains("jiogames") || l == "jio games" -> "jiogames"
            p == "com.jio.web" || p.startsWith("com.jio.web.") || p.contains("jiosphere") || p.contains("jiopages") ||
                l.contains("jiosphere") || l.contains("jiopages") || l == "jio sphere" -> "jiosphere"
            (p.contains("jio") && (l.contains("cinema") || p.contains("cinema") || p == "com.jio.media.ondemand" || p == "com.jio.media.stb.ondemand")) -> "jiocinema"
            p.contains("jiotv") || p.contains("jioplay") || l.contains("jiotv") || l.contains("jio tv") -> "jiotvplus"
            p.contains("mxtech.videoplayer") || l.contains("mx player") -> "mxplayer"
            p == "com.airtel.tv" || p.contains("airtel.xstream") || l.contains("xstream") -> "airtelxstream"
            p.contains("sunnxt") || l.contains("sun nxt") || l == "sunnxt" -> "sunnxt"
            p.contains("discoveryplus") || p.contains("discovery.discoveryplus") || l.contains("discovery+") || l == "discovery plus" -> "discoveryplus"
            p == "com.wbd.stream" || p.contains("hbo.") || l == "max" || l == "hbo max" -> "max"
            p.contains("hulu") || l == "hulu" -> "hulu"
            p == "com.cbs.ott" || p == "com.cbs.app" || p.contains("paramountplus") || l.contains("paramount+") || l == "paramount plus" -> "paramountplus"
            p.contains("spotify") || l.contains("spotify") -> "spotify"
            p.contains("stremio") || l == "stremio" -> "stremio"
            p.contains("jellyfin") || l == "jellyfin" -> "jellyfin"
            p == "ar.tvplayer.tv" || p.contains("tivimate") || l.contains("tivimate") -> "tivimate"
            p.contains("crunchyroll") || l.contains("crunchyroll") -> "crunchyroll"
            p.contains("twitch") || l.contains("twitch") -> "twitch"
            p.contains("xbmc.kodi") || l == "kodi" -> "kodi"
            p.contains("videolan.vlc") || l == "vlc" -> "vlc"
            p.contains("aurora.store") || p.contains("aurorastore") || l.contains("aurora store") || l == "aurora" -> "aurorastore"
            p == "com.android.vending" || l == "play store" || l == "google play store" -> "playstore"
            p.contains("localsend") || l.contains("localsend") || l == "local send" -> "localsend"
            p.contains("tvbro") || p.contains("tvwebbrowser") || l == "tv bro" || l == "tvbro" || l.contains("tv bro") -> "tvbro"
            p.contains("micbridge") || p.contains("mic_bridge") || p.contains("mic.bridge") || l.contains("micbridge") || l == "mic bridge" -> "micbridge"
            p.contains("shevery") || p.contains("shivery") || l.contains("shevery") || l.contains("shivery") -> "shevery"
            p.contains("telegram") || l == "telegram" -> "telegram"
            p.contains("vpn") || p.contains("wireguard") || p.contains("cloudflare.onedot") || l.contains("vpn") -> "vpn"
            p == "com.android.tv.settings" || p == "com.android.settings" || l == "settings" || l == "tv settings" -> "settings"
            p.contains("documentsui") || p.contains("filemanager") || p.contains("fileexplorer") || p.contains("xplore") ||
                p.contains("fxfile") || p.contains("solidexplorer") || p.contains("mixplorer") || p.contains("anexplorer") ||
                l == "files" || l == "file manager" || l == "my files" -> "files"
            p.contains("browsehere") || p.contains("puffin") || p.contains("android.chrome") ||
                p.contains("mozilla.firefox") || p.contains("com.opera.") || p.contains("brave") || p.contains("browser") ||
                l == "browser" || l == "chrome" || l == "opera" || l.startsWith("opera ") -> "browser"
            else -> null
        }
    }
}
