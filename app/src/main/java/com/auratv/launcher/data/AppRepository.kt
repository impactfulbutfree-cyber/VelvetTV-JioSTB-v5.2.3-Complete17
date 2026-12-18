package com.auratv.launcher.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.glass.WallpaperGenerator
import com.auratv.launcher.ui.BrandBannerFactory
import com.auratv.launcher.ui.PrismIcons
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Queries both Leanback (TV) and standard Launcher (sideloaded) apps, deduplicates by normalized
 * package name, primary launch component, and TV/mobile companion pairs (e.g., YouTube TV + mobile),
 * and caches downscaled icon/banner bitmaps within a strict 12 MB LruCache for 2 GB RAM TV boxes.
 */
class AppRepository(context: Context, private val store: PrefsStore = PrefsStore(context.applicationContext)) {

    private val appContext: Context = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val versionCounter = AtomicInteger(0)
    private val packageVersions = ConcurrentHashMap<String, Int>()

    val cacheVersion: Int
        get() = versionCounter.get()

    fun getCacheVersion(packageName: String): Int =
        versionCounter.get() * 31 + (packageVersions[packageName] ?: 0)

    private val bitmapCacheMaxKb: Int = if (WallpaperGenerator.isLowRamEnvironment(appContext)) 6 * 1024 else 12 * 1024
    private val bitmapCache = object : LruCache<String, Bitmap>(bitmapCacheMaxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            if (value.isRecycled) 1 else (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun currentCacheSizeKb(): Int = bitmapCache.size()

    fun clearCache() {
        versionCounter.incrementAndGet()
        packageVersions.clear()
        bitmapCache.evictAll()
        BrandBannerFactory.clearCache()
        BrandBannerFactory.evictDominantColor(null)
    }

    fun evictPackage(packageName: String?) {
        if (packageName.isNullOrBlank()) {
            clearCache()
            return
        }
        bitmapCache.remove("${packageName}_b")
        bitmapCache.remove("${packageName}_i")
        BrandBannerFactory.evictBanner(packageName)
        BrandBannerFactory.evictDominantColor(packageName)
        packageVersions.compute(packageName) { _, cur -> (cur ?: 0) + 1 }
    }

    fun evictCustomShortcuts() {
        val keys = bitmapCache.snapshot().keys.filter { it.startsWith(CustomShortcutTile.PACKAGE_PREFIX) }
        val touchedPkgs = HashSet<String>()
        for (key in keys) {
            bitmapCache.remove(key)
            val pkg = key.removeSuffix("_i").removeSuffix("_b")
            if (pkg.startsWith(CustomShortcutTile.PACKAGE_PREFIX)) {
                touchedPkgs.add(pkg)
            }
        }
        for (pkg in touchedPkgs) {
            BrandBannerFactory.evictBanner(pkg)
            BrandBannerFactory.evictDominantColor(pkg)
            packageVersions.compute(pkg) { _, cur -> (cur ?: 0) + 1 }
        }
        versionCounter.incrementAndGet()
    }

    fun loadAllApps(): List<AppItem> {
        val selfPkg = appContext.packageName.trim().lowercase(Locale.ROOT)
        val map = LinkedHashMap<String, AppItem>()
        val seenComponents = HashSet<String>()
        val seenCanonicalLabelKeys = HashSet<String>()

        fun canonicalPackageBase(pkgLower: String): String {
            return when {
                pkgLower.endsWith(".leanback") -> pkgLower.removeSuffix(".leanback")
                pkgLower.endsWith(".tv") -> pkgLower.removeSuffix(".tv")
                pkgLower.endsWith(".atv") -> pkgLower.removeSuffix(".atv")
                else -> pkgLower
            }
        }

        fun tryAddApp(
            rawPkg: String,
            activityName: String,
            label: String,
            isTvApp: Boolean,
            hasBanner: Boolean,
            launch: Intent
        ) {
            val pkg = rawPkg.trim()
            if (pkg.isEmpty()) return
            val pkgKey = pkg.lowercase(Locale.ROOT)
            if (pkgKey == selfPkg || map.containsKey(pkgKey)) return

            val compKey = (launch.component?.flattenToShortString() ?: "$pkg/$activityName")
                .lowercase(Locale.ROOT)
            if (!seenComponents.add(compKey)) return

            // Deduplicate TV/mobile companion packages sharing the same canonical base & label
            // (e.g. com.google.android.youtube.tv and com.google.android.youtube both titled "YouTube")
            val normLabel = label.trim().lowercase(Locale.ROOT)
            val canonicalKey = "${canonicalPackageBase(pkgKey)}|$normLabel"
            if (!seenCanonicalLabelKeys.add(canonicalKey)) return

            map[pkgKey] = AppItem(
                packageName = pkg,
                label = label,
                isTvApp = isTvApp,
                hasBanner = hasBanner,
                launchIntent = launch,
                category = classifyApp(rawPkg, label)
            )
        }

        fun queryActivitiesCompat(intent: Intent) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

        // 1. Leanback TV apps (preferred when an app provides both TV and mobile activities)
        val tvIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val tvActivities = runCatching { queryActivitiesCompat(tvIntent) }.getOrDefault(emptyList())
        for (ri in tvActivities) {
            runCatching {
                val pkg = ri.activityInfo.packageName
                val launch = (pm.getLeanbackLaunchIntentForPackage(pkg)
                    ?: pm.getLaunchIntentForPackage(pkg)
                    ?: Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                        .setClassName(pkg, ri.activityInfo.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                val hasBanner = ri.activityInfo.banner != 0 || ri.activityInfo.applicationInfo.banner != 0
                tryAddApp(
                    rawPkg = pkg,
                    activityName = ri.activityInfo.name,
                    label = label,
                    isTvApp = true,
                    hasBanner = hasBanner,
                    launch = launch
                )
            }
        }

        // 2. Standard / Sideloaded mobile & tablet apps
        val mobileIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val mobileActivities = runCatching { queryActivitiesCompat(mobileIntent) }.getOrDefault(emptyList())
        for (ri in mobileActivities) {
            runCatching {
                val pkg = ri.activityInfo.packageName
                val launch = (pm.getLaunchIntentForPackage(pkg)
                    ?: Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(pkg, ri.activityInfo.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                val hasBanner = ri.activityInfo.banner != 0 || ri.activityInfo.applicationInfo.banner != 0
                tryAddApp(
                    rawPkg = pkg,
                    activityName = ri.activityInfo.name,
                    label = label,
                    isTvApp = false,
                    hasBanner = hasBanner,
                    launch = launch
                )
            }
        }

        return map.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun peekCachedBanner(packageName: String): Drawable? {
        if (CustomShortcutTile.isShortcutPackage(packageName)) return null
        val cached = bitmapCache.get("${packageName}_b") ?: return null
        return if (!cached.isRecycled) BitmapDrawable(appContext.resources, cached) else null
    }

    fun loadBanner(packageName: String, component: ComponentName? = null): Drawable? {
        if (CustomShortcutTile.isShortcutPackage(packageName)) return null
        val key = "${packageName}_b"
        bitmapCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return BitmapDrawable(appContext.resources, cached)
        }

        // Prefer Leanback activity banner first (Android TV standard), then application banner, then launcher/explicit component banner
        val drawable = runCatching {
            pm.getLeanbackLaunchIntentForPackage(packageName)?.component?.let {
                pm.getActivityBanner(it)
            }
        }.getOrNull()
            ?: runCatching { pm.getApplicationBanner(packageName) }.getOrNull()
            ?: runCatching {
                pm.getLaunchIntentForPackage(packageName)?.component?.let {
                    pm.getActivityBanner(it)
                }
            }.getOrNull()
            ?: runCatching { component?.let { pm.getActivityBanner(it) } }.getOrNull()
            ?: return null

        // Guard against misconfigured square/portrait drawables declared as android:banner
        val iw = drawable.intrinsicWidth
        val ih = drawable.intrinsicHeight
        if (iw > 0 && ih > 0 && (iw.toFloat() / ih.toFloat()) < 1.25f) {
            return null
        }

        val bmp = runCatching { drawableToDownscaledBitmap(drawable, 320, 180) }.getOrNull() ?: return null
        bitmapCache.put(key, bmp)
        return BitmapDrawable(appContext.resources, bmp)
    }

    fun peekCachedIcon(packageName: String): Drawable? {
        val cached = bitmapCache.get("${packageName}_i") ?: return null
        return if (!cached.isRecycled) BitmapDrawable(appContext.resources, cached) else null
    }

    fun loadIcon(packageName: String, component: ComponentName? = null, store: PrefsStore? = null): Drawable? {
        val key = "${packageName}_i"
        bitmapCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return BitmapDrawable(appContext.resources, cached)
        }

        if (CustomShortcutTile.isShortcutPackage(packageName)) {
            val shortcut = runCatching {
                (store ?: this.store).loadCustomShortcuts()
                    .firstOrNull { it.syntheticPackageName == packageName }
            }.getOrNull()
            val glyph = shortcut?.iconGlyph?.trim().orEmpty()
            val bmp = if (glyph.isNotEmpty() && glyph != "★") {
                renderShortcutGlyphBitmap(glyph, shortcut?.accentHex, 128)
            } else {
                val tint = parseShortcutAccent(shortcut?.accentHex) ?: Color.WHITE
                runCatching {
                    drawableToDownscaledBitmap(PrismIcons.drawable(PrismIcons.Type.PRISM, tint, 128), 128, 128)
                }.getOrNull()
            } ?: return null
            bitmapCache.put(key, bmp)
            return BitmapDrawable(appContext.resources, bmp)
        }

        val drawable = runCatching { component?.let { pm.getActivityIcon(it) } }.getOrNull()
            ?: runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
            ?: return null

        val bmp = runCatching { drawableToDownscaledBitmap(drawable, 128, 128) }.getOrNull() ?: return null
        bitmapCache.put(key, bmp)
        return BitmapDrawable(appContext.resources, bmp)
    }

    private fun parseShortcutAccent(hex: String?): Int? {
        val clean = hex?.trim()?.removePrefix("#").orEmpty()
        if (clean.length != 6) return null
        return runCatching { Color.parseColor("#$clean") }.getOrNull()
    }

    private fun renderShortcutGlyphBitmap(glyph: String, accentHex: String?, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = parseShortcutAccent(accentHex) ?: Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = sizePx * 0.56f
        }
        val fm = paint.fontMetrics
        val baseline = (sizePx * 0.5f) - ((fm.ascent + fm.descent) * 0.5f)
        canvas.drawText(glyph, sizePx * 0.5f, baseline, paint)
        return bmp
    }

    fun loadAppGraphic(item: AppItem): Pair<Bitmap?, Boolean> {
        val iconDrawable = loadIcon(item.packageName, item.launchIntent.component) as? BitmapDrawable
        val iconBmp = iconDrawable?.bitmap?.takeIf { !it.isRecycled }
        return iconBmp to false
    }

    private fun drawableToDownscaledBitmap(drawable: Drawable, maxW: Int, maxH: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val raw = drawable.bitmap
            if (raw != null && !raw.isRecycled && raw.width > 0 && raw.height > 0) {
                val src = if (isHardwareBitmap(raw)) {
                    raw.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IllegalStateException("Unable to copy hardware bitmap")
                } else {
                    raw
                }
                if (!isHardwareBitmap(src)) {
                    var handedOff = false
                    try {
                        if (src.width <= maxW && src.height <= maxH) {
                            val result = if (src === raw) (src.copy(Bitmap.Config.ARGB_8888, false) ?: src) else src
                            handedOff = (result === src)
                            return result
                        }
                        val scale = minOf(maxW.toFloat() / src.width, maxH.toFloat() / src.height)
                        val tw = (src.width * scale).toInt().coerceAtLeast(1)
                        val th = (src.height * scale).toInt().coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(src, tw, th, true)
                        handedOff = (scaled === src)
                        return scaled
                    } finally {
                        if (src !== raw && !handedOff && !src.isRecycled) src.recycle()
                    }
                }
            }
        }
        val iw = drawable.intrinsicWidth.takeIf { it > 0 } ?: maxW
        val ih = drawable.intrinsicHeight.takeIf { it > 0 } ?: maxH
        val scale = if (iw > maxW || ih > maxH) {
            minOf(maxW.toFloat() / iw, maxH.toFloat() / ih)
        } else {
            1f
        }
        val w = (iw * scale).toInt().coerceAtLeast(1)
        val h = (ih * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val target = drawable.constantState?.newDrawable(appContext.resources)?.mutate() ?: drawable.mutate()
        val prevBounds = Rect(target.bounds)
        try {
            target.setBounds(0, 0, bmp.width, bmp.height)
            target.draw(canvas)
            return bmp
        } catch (t: Throwable) {
            if (!bmp.isRecycled) bmp.recycle()
            throw t
        } finally {
            target.bounds = prevBounds
        }
    }

    fun getCustomBannerFile(packageName: String): File? {
        val safe = LocalDropServer.sanitizePackageName(packageName).takeIf { it.isNotEmpty() } ?: return null
        val file = File(File(appContext.filesDir, "custom_banners"), "$safe.png")
        return if (file.exists() && file.length() > 0L) file else null
    }

    fun hasCustomBanner(packageName: String): Boolean = getCustomBannerFile(packageName) != null

    fun deleteCustomBanner(packageName: String): Boolean {
        val file = getCustomBannerFile(packageName) ?: return false
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        if (deleted) evictPackage(packageName)
        return deleted
    }

    companion object {
        fun isHardwareConfigSupported(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.O

        fun isHardwareBitmap(bitmap: Bitmap): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE

        private val STREAMING_KEYWORDS = listOf(
            "netflix", "prime", "amazon.avod", "hotstar", "jiocinema", "jiohotstar", "jiotv", "jiosaavn", "jio.media", "youtube", "smarttube",
            "sonyliv", "zee5", "voot", "sunnxt", "airtel", "xstream", "mxtech", "mxplayer",
            "plex", "jellyfin", "kodi", "stremio", "tivimate", "vlc", "crunchyroll",
            "disney", "hulu", "hbo", "hbomax", "wbd.stream", "paramount", "discovery", "twitch", "spotify",
            "saavn", "music", "video", "media", "iptv", "player", "cinema", "tvplus", "ottplay"
        )
        private val GAME_KEYWORDS = listOf(
            "game", "games", "gaming", "retroarch", "ppsspp", "dolphin", "moonlight",
            "steamlink", "geforce", "nvidia", "xbox", "playstation", "play.games",
            "minecraft", "roblox", "asphalt", "beachbuggy", "arcade", "emulator"
        )

        fun classifyApp(packageName: String, label: String): AppCategory {
            val normalizedLabel = label.trim().lowercase(Locale.US)
            val haystack = "${packageName.lowercase(Locale.US)} $normalizedLabel"
            if (GAME_KEYWORDS.any { haystack.contains(it) }) return AppCategory.GAMES
            if (normalizedLabel == "max" || STREAMING_KEYWORDS.any { haystack.contains(it) }) {
                return AppCategory.STREAMING
            }
            return AppCategory.TOOLS
        }
    }
}
