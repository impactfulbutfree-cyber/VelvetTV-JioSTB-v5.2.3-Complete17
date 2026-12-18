package com.auratv.launcher.glass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.auratv.launcher.R
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cinema Wallpaper & Aurora Engine dedicated to 32-inch 1920×1080 @ 50Hz televisions on 2 GB RAM boxes.
 * Includes 12 full-bleed 1920×1080 Cinema backdrops + 5 native 1080p dithered Dark Aurora presets + Custom Storage picker.
 */
object WallpaperGenerator {

    val PRESET_NAMES = listOf(
        "Obsidian Gold",
        "Boreal Fjord",
        "Midnight Terrace",
        "Noir Courtyard",
        "Velvet Dunes",
        "Prism Violet",
        "Emerald Lagoon",
        "Solar Eclipse",
        "Alpine Hearth",
        "Liquid Sapphire",
        "Crimson Dusk",
        "Kyoto Rain",
        "Boreal Cyan",
        "Nebula Violet",
        "Emerald Mist",
        "Solar Ember",
        "Obsidian Silk"
    )

    val SHORT_NAMES = listOf(
        "Obsidian",
        "Fjord",
        "Terrace",
        "Courtyard",
        "Dunes",
        "Prism",
        "Lagoon",
        "Eclipse",
        "Alpine",
        "Sapphire",
        "Crimson",
        "Kyoto",
        "Boreal",
        "Nebula",
        "Emerald",
        "Ember",
        "Silk"
    )

    const val CINEMA_WALLPAPER_COUNT = 12

    val AMBIENT_CAPTIONS = listOf(
        "Spatial Glass · Obsidian Gold",
        "Nordic Cinema · Boreal Fjord",
        "Architectural Noir · Midnight Terrace",
        "Zen Cinema · Noir Courtyard",
        "Desert Noir · Velvet Dunes",
        "Spatial Glass · Prism Violet",
        "Coastal Mist · Emerald Lagoon",
        "Cosmic Cinema · Solar Eclipse",
        "Alpine Noir · Alpine Hearth",
        "Spatial Glass · Liquid Sapphire",
        "Basalt Coast · Crimson Dusk",
        "Nocturne · Kyoto Rain",
        "Spatial Aurora · Boreal Cyan",
        "Spatial Aurora · Nebula Violet",
        "Spatial Aurora · Emerald Mist",
        "Spatial Aurora · Solar Ember",
        "Spatial Aurora · Obsidian Silk"
    )

    private val PRESET_ACCENTS = intArrayOf(
        0xFFF3CE7A.toInt(), // 0: Obsidian Gold — Champagne Gold
        0xFF7DD3FC.toInt(), // 1: Boreal Fjord — Glacial Cyan
        0xFFF5C77E.toInt(), // 2: Midnight Terrace — Amber Skyline
        0xFFFBBF24.toInt(), // 3: Noir Courtyard — Lantern Gold
        0xFFEFC978.toInt(), // 4: Velvet Dunes — Desert Gold
        0xFFA78BFA.toInt(), // 5: Prism Violet — Amethyst Prism
        0xFF6EE7B7.toInt(), // 6: Emerald Lagoon — Velvet Emerald
        0xFFFB923C.toInt(), // 7: Solar Eclipse — Corona Amber
        0xFFFCD34D.toInt(), // 8: Alpine Hearth — Hearth Gold
        0xFF60A5FA.toInt(), // 9: Liquid Sapphire — Sapphire Glass
        0xFFF4B8C4.toInt(), // 10: Crimson Dusk — Rose Ember
        0xFFF5C77E.toInt(), // 11: Kyoto Rain — Amber Rain
        0xFF38BDF8.toInt(), // 12: Boreal Cyan — Spatial Aurora
        0xFFA78BFA.toInt(), // 13: Nebula Violet — Spatial Aurora
        0xFF34D399.toInt(), // 14: Emerald Mist — Spatial Aurora
        0xFFFB923C.toInt(), // 15: Solar Ember — Spatial Aurora
        0xFF94A3B8.toInt()  // 16: Obsidian Silk — Spatial Aurora
    )

    fun presetName(presetId: Int): String =
        PRESET_NAMES[presetId.coerceIn(0, PRESET_NAMES.lastIndex)]

    fun accentForPreset(presetId: Int): Int =
        PRESET_ACCENTS[presetId.coerceIn(0, PRESET_ACCENTS.lastIndex)]

    private const val MAX_CUSTOM_WALLPAPER_STREAM_BYTES = 16L * 1024L * 1024L

    fun ambientCaptionFor(presetId: Int, isCustom: Boolean): String {
        if (isCustom) return "Custom Cinema · Ambient"
        return AMBIENT_CAPTIONS[presetId.coerceIn(0, AMBIENT_CAPTIONS.lastIndex)]
    }

    fun createThumbnail(context: Context, id: Int, width: Int = 144, height: Int = 81): Bitmap {
        val safeId = id.coerceIn(0, PRESET_NAMES.lastIndex)
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val drawableRes = drawableForPreset(safeId)
        if (drawableRes != 0) {
            val decoded = runCatching {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                    inScaled = false
                }
                BitmapFactory.decodeResource(context.resources, drawableRes, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= safeW && bounds.outHeight / (sample * 2) >= safeH) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeResource(context.resources, drawableRes, opts)
            }.getOrNull()
            if (decoded != null) {
                var cropped: Bitmap? = null
                try {
                    cropped = centerCropToSize(decoded, safeW, safeH, Bitmap.Config.RGB_565)
                    return cropped
                } finally {
                    if (cropped !== decoded && !decoded.isRecycled) decoded.recycle()
                }
            }
        }
        return createPreset(context, safeId, safeW, safeH)
    }

    internal fun drawableForPreset(safeId: Int): Int = when (safeId) {
        0 -> R.drawable.wp_cinema_lounge
        1 -> R.drawable.wp_horizon
        2 -> R.drawable.wp_aetheria
        3 -> R.drawable.wp_nature
        4 -> R.drawable.wp_cyber
        5 -> R.drawable.wp_jjk_rain
        6 -> R.drawable.wp_jjk_tokyo
        7 -> R.drawable.wp_jjk_trio
        8 -> R.drawable.wp_dora_window
        9 -> R.drawable.wp_dora_flight
        10 -> R.drawable.wp_dora_door
        11 -> R.drawable.wp_dora_rain
        12 -> R.drawable.wp_aurora_boreal
        13 -> R.drawable.wp_aurora_nebula
        14 -> R.drawable.wp_aurora_emerald
        15 -> R.drawable.wp_aurora_ember
        16 -> R.drawable.wp_aurora_obsidian
        else -> 0
    }

    fun isLowRamEnvironment(context: Context): Boolean =
        LiquidGlassEngine.isLowRamEnvironment(context)

    fun computeDecodeSampleSize(srcW: Int, srcH: Int, targetW: Int, targetH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        while ((srcW / (sample * 2)) >= targetW && (srcH / (sample * 2)) >= targetH) {
            sample *= 2
        }
        val maxPixels = targetW.toLong() * targetH.toLong() * 2L
        while (sample < (1 shl 20) && (srcW / sample).toLong() * (srcH / sample).toLong() > maxPixels) {
            sample *= 2
        }
        return sample
    }

    fun clampCinemaAccentColor(argb: Int): Int {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        val hue = when {
            delta < 1e-5f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val sat = if (maxC <= 1e-5f) 0f else delta / maxC
        val clampedSat = sat.coerceIn(0.38f, 0.72f)
        val clampedVal = maxC.coerceIn(0.68f, 0.92f)

        val c = clampedVal * clampedSat
        val x = c * (1f - abs((hue / 60f) % 2f - 1f))
        val m = clampedVal - c
        val (rf, gf, bf) = when {
            hue < 60f -> Triple(c, x, 0f)
            hue < 120f -> Triple(x, c, 0f)
            hue < 180f -> Triple(0f, c, x)
            hue < 240f -> Triple(0f, x, c)
            hue < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val ri = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val gi = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val bi = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    const val NATIVE_WALLPAPER_WIDTH = 1920
    const val NATIVE_WALLPAPER_HEIGHT = 1080

    internal fun resolveWallpaperTargetSize(
        requestedW: Int = NATIVE_WALLPAPER_WIDTH,
        requestedH: Int = NATIVE_WALLPAPER_HEIGHT
    ): Pair<Int, Int> {
        val safeW = requestedW.coerceIn(1, NATIVE_WALLPAPER_WIDTH)
        val safeH = requestedH.coerceIn(1, NATIVE_WALLPAPER_HEIGHT)
        return safeW to safeH
    }

    fun createPreset(
        context: Context,
        id: Int,
        width: Int = NATIVE_WALLPAPER_WIDTH,
        height: Int = NATIVE_WALLPAPER_HEIGHT
    ): Bitmap {
        val safeId = id.coerceIn(0, PRESET_NAMES.lastIndex)
        val lowRam = isLowRamEnvironment(context)
        val (safeW, safeH) = resolveWallpaperTargetSize(width, height)
        val preferredConfig = if (lowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val drawableRes = drawableForPreset(safeId)
        if (drawableRes != 0) {
            val decoded = run {
                val bounds = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                    inScaled = false
                }
                runCatching { BitmapFactory.decodeResource(context.resources, drawableRes, bounds) }
                val sample = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    computeDecodeSampleSize(bounds.outWidth, bounds.outHeight, safeW, safeH)
                } else {
                    1
                }
                val primaryOpts = BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = sample
                    inPreferredConfig = preferredConfig
                }
                try {
                    BitmapFactory.decodeResource(context.resources, drawableRes, primaryOpts)
                } catch (_: OutOfMemoryError) {
                    try {
                        val rgb565Opts = BitmapFactory.Options().apply {
                            inScaled = false
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        BitmapFactory.decodeResource(context.resources, drawableRes, rgb565Opts)
                    } catch (_: OutOfMemoryError) {
                        runCatching {
                            val fallbackOpts = BitmapFactory.Options().apply {
                                inScaled = false
                                inSampleSize = max(2, sample * 2)
                                inPreferredConfig = Bitmap.Config.RGB_565
                            }
                            BitmapFactory.decodeResource(context.resources, drawableRes, fallbackOpts)
                        }.getOrNull()
                    } catch (_: Throwable) {
                        null
                    }
                } catch (_: Throwable) {
                    null
                }
            }
            if (decoded != null) {
                if (decoded.width == safeW && decoded.height == safeH) return decoded
                var fitted: Bitmap? = null
                try {
                    val outCfg = if (decoded.config == Bitmap.Config.RGB_565 || lowRam) {
                        Bitmap.Config.RGB_565
                    } else {
                        preferredConfig
                    }
                    fitted = centerCropToSize(decoded, safeW, safeH, outCfg)
                    return fitted
                } catch (_: OutOfMemoryError) {
                    return decoded
                } finally {
                    if (fitted != null && fitted !== decoded && !decoded.isRecycled) decoded.recycle()
                }
            }
        }

        val bmp = try {
            Bitmap.createBitmap(safeW, safeH, preferredConfig)
        } catch (_: OutOfMemoryError) {
            Bitmap.createBitmap(
                (safeW / 2).coerceIn(1, 960),
                (safeH / 2).coerceIn(1, 540),
                Bitmap.Config.RGB_565
            )
        }
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val canvas = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

        when (safeId) {
            12 -> {
                p.shader = LinearGradient(
                    0f, 0f, bw, bh,
                    intArrayOf(0xFF040B16.toInt(), 0xFF0B1830.toInt(), 0xFF06131E.toInt()),
                    floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, bw, bh, p)
                drawOrb(canvas, bw * 0.18f, bh * 0.22f, bw * 0.44f, 0xAA0EA5E9.toInt())
                drawOrb(canvas, bw * 0.80f, bh * 0.24f, bw * 0.48f, 0x997C3AED.toInt())
                drawOrb(canvas, bw * 0.48f, bh * 0.78f, bw * 0.46f, 0x8810B981.toInt())
                drawOrb(canvas, bw * 0.52f, bh * 0.36f, bw * 0.32f, 0x44BAE6FD.toInt())
            }
            13 -> {
                p.shader = LinearGradient(
                    0f, 0f, bw, bh,
                    intArrayOf(0xFF060814.toInt(), 0xFF131636.toInt(), 0xFF090B1A.toInt()),
                    floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, bw, bh, p)
                drawOrb(canvas, bw * 0.22f, bh * 0.28f, bw * 0.48f, 0xB04F46E5.toInt())
                drawOrb(canvas, bw * 0.78f, bh * 0.66f, bw * 0.50f, 0x90DB2777.toInt())
                drawOrb(canvas, bw * 0.60f, bh * 0.16f, bw * 0.34f, 0x7038BDF8.toInt())
                drawOrb(canvas, bw * 0.36f, bh * 0.78f, bw * 0.30f, 0x448B5CF6.toInt())
            }
            14 -> {
                p.shader = LinearGradient(
                    0f, 0f, bw, bh,
                    intArrayOf(0xFF040F0E.toInt(), 0xFF0A2422.toInt(), 0xFF050E13.toInt()),
                    floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, bw, bh, p)
                drawOrb(canvas, bw * 0.18f, bh * 0.72f, bw * 0.48f, 0xA8059669.toInt())
                drawOrb(canvas, bw * 0.78f, bh * 0.24f, bw * 0.46f, 0x940D9488.toInt())
                drawOrb(canvas, bw * 0.50f, bh * 0.44f, bw * 0.38f, 0x6222D3EE.toInt())
                drawOrb(canvas, bw * 0.35f, bh * 0.18f, bw * 0.28f, 0x38A7F3D0.toInt())
            }
            15 -> {
                p.shader = LinearGradient(
                    0f, 0f, bw, bh,
                    intArrayOf(0xFF100914.toInt(), 0xFF22111F.toInt(), 0xFF0B0912.toInt()),
                    floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, bw, bh, p)
                drawOrb(canvas, bw * 0.24f, bh * 0.26f, bw * 0.46f, 0xA8F97316.toInt())
                drawOrb(canvas, bw * 0.76f, bh * 0.34f, bw * 0.46f, 0x92E11D48.toInt())
                drawOrb(canvas, bw * 0.50f, bh * 0.84f, bw * 0.44f, 0x807C3AED.toInt())
                drawOrb(canvas, bw * 0.44f, bh * 0.38f, bw * 0.28f, 0x44FDE68A.toInt())
            }
            else -> {
                p.shader = LinearGradient(
                    0f, 0f, bw, bh,
                    intArrayOf(0xFF080A0F.toInt(), 0xFF141822.toInt(), 0xFF07090D.toInt()),
                    floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, bw, bh, p)
                drawOrb(canvas, bw * 0.28f, bh * 0.28f, bw * 0.44f, 0x5E38BDF8.toInt())
                drawOrb(canvas, bw * 0.74f, bh * 0.68f, bw * 0.42f, 0x4E94A3B8.toInt())
                drawOrb(canvas, bw * 0.54f, bh * 0.18f, bw * 0.30f, 0x2AE8CFA0.toInt())
            }
        }

        val vignette = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                bw * 0.5f, bh * 0.48f, max(bw, bh) * 0.65f,
                intArrayOf(Color.TRANSPARENT, Color.argb(92, 4, 5, 8)),
                floatArrayOf(0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, bw, bh, vignette)
        return bmp
    }

    fun extractAccentColor(bmp: Bitmap?, presetId: Int, isCustom: Boolean): Int {
        if (!isCustom) {
            return PRESET_ACCENTS[presetId.coerceIn(0, PRESET_ACCENTS.lastIndex)]
        }
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return 0xFF7DD3FC.toInt()
        return runCatching {
            val softwareBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.config == Bitmap.Config.HARDWARE) {
                bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@runCatching 0xFF7DD3FC.toInt()
            } else {
                bmp
            }
            var small: Bitmap? = null
            try {
                small = Bitmap.createScaledBitmap(softwareBmp, 24, 14, true)
                var bestScore = -1f
                var bestColor = 0xFF7DD3FC.toInt()
                val hsv = FloatArray(3)
                val sw = small.width
                val sh = small.height
                val pixels = IntArray(sw * sh)
                small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
                for (px in pixels) {
                    Color.colorToHSV(px, hsv)
                    val score = hsv[1] * 0.65f + hsv[2] * 0.35f
                    if (hsv[2] > 0.25f && score > bestScore) {
                        bestScore = score
                        bestColor = px
                    }
                }
                clampCinemaAccentColor(bestColor)
            } finally {
                if (small != null && small !== softwareBmp && !small.isRecycled) small.recycle()
                if (softwareBmp !== bmp && !softwareBmp.isRecycled) softwareBmp.recycle()
            }
        }.getOrDefault(0xFF7DD3FC.toInt())
    }

    private fun drawOrb(canvas: Canvas, cx: Float, cy: Float, radius: Float, centerColor: Int) {
        val midColor = Color.argb(
            (Color.alpha(centerColor) * 0.38f).toInt(),
            Color.red(centerColor),
            Color.green(centerColor),
            Color.blue(centerColor)
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        paint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(centerColor, midColor, Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, paint)
    }

    /**
     * Loads a custom wallpaper via a single URI stream open (preventing flaky content:// provider
     * failures on repeated opens) at native 1920×1080 resolution, falling back to 1280×720 only on OOM/failure.
     */
    fun loadCustomWallpaper(
        context: Context,
        uriString: String,
        maxW: Int = NATIVE_WALLPAPER_WIDTH,
        maxH: Int = NATIVE_WALLPAPER_HEIGHT
    ): Bitmap? {
        val (cappedW, cappedH) = resolveWallpaperTargetSize(maxW, maxH)

        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        val directFile = if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let { File(it) }?.takeIf { it.isFile && it.canRead() }
        } else null

        var tempCopy: File? = null
        val sourceFile = directFile ?: run {
            val tmp = runCatching { File.createTempFile("wp_src_", ".tmp", context.cacheDir) }.getOrNull()
                ?: return null
            val copied = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use outUse@{ out ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            total += r
                            if (total > MAX_CUSTOM_WALLPAPER_STREAM_BYTES) return@outUse false
                            out.write(buf, 0, r)
                        }
                        out.flush()
                        total > 0L
                    }
                } ?: false
            }.getOrDefault(false)
            if (!copied) {
                runCatching { tmp.delete() }
                return null
            }
            tempCopy = tmp
            tmp
        }

        return try {
            loadCustomWallpaperFromFile(context, sourceFile, cappedW, cappedH)
                ?: if (cappedW > 1280 || cappedH > 720) {
                    loadCustomWallpaperFromFile(context, sourceFile, 1280, 720)
                } else null
        } finally {
            tempCopy?.let { runCatching { it.delete() } }
        }
    }

    @SuppressLint("ExifInterface")
    private fun loadCustomWallpaperFromFile(context: Context, file: File, maxW: Int, maxH: Int): Bitmap? {
        val targetW = maxW.coerceAtLeast(1)
        val targetH = maxH.coerceAtLeast(1)
        return try {
            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val bounds = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
                inScaled = false
            }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            if (bounds.outWidth > 16_384 || bounds.outHeight > 16_384 ||
                bounds.outWidth.toLong() * bounds.outHeight.toLong() > 64_000_000L
            ) {
                return null
            }
            val preRotate90 = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            val srcW = if (preRotate90) bounds.outHeight else bounds.outWidth
            val srcH = if (preRotate90) bounds.outWidth else bounds.outHeight
            val lowRam = isLowRamEnvironment(context)
            val sample = computeDecodeSampleSize(srcW, srcH, targetW, targetH)
            val decodeOpts = BitmapFactory.Options().apply {
                inScaled = false
                inSampleSize = sample
                inPreferredConfig = if (lowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            val raw = try {
                BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            } catch (_: OutOfMemoryError) {
                val fallbackOpts = BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, fallbackOpts)
            } ?: return null
            val preferredConfig = if (raw.config == Bitmap.Config.RGB_565 || lowRam) {
                Bitmap.Config.RGB_565
            } else {
                Bitmap.Config.ARGB_8888
            }
            var out: Bitmap? = null
            try {
                if (raw.width <= 0 || raw.height <= 0) return null

                val needsTransform = orientation != ExifInterface.ORIENTATION_NORMAL &&
                    orientation != ExifInterface.ORIENTATION_UNDEFINED
                if (!needsTransform && raw.width == targetW && raw.height == targetH) {
                    out = raw
                    return raw
                }

                val orientedW = if (preRotate90) raw.height.toFloat() else raw.width.toFloat()
                val orientedH = if (preRotate90) raw.width.toFloat() else raw.height.toFloat()

                val canvasBmp = Bitmap.createBitmap(targetW, targetH, preferredConfig)
                val scale = max(targetW.toFloat() / orientedW, targetH.toFloat() / orientedH)
                val matrix = Matrix().apply {
                    postTranslate(-raw.width * 0.5f, -raw.height * 0.5f)
                    when (orientation) {
                        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                        ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                        ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                        ExifInterface.ORIENTATION_TRANSPOSE -> {
                            postRotate(90f)
                            postScale(-1f, 1f)
                        }
                        ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                        ExifInterface.ORIENTATION_TRANSVERSE -> {
                            postRotate(-90f)
                            postScale(-1f, 1f)
                        }
                        ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                    }
                    postScale(scale, scale)
                    postTranslate(targetW * 0.5f, targetH * 0.5f)
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                Canvas(canvasBmp).drawBitmap(raw, matrix, paint)
                out = canvasBmp
                canvasBmp
            } finally {
                if (out !== raw && !raw.isRecycled) raw.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun centerCropToSize(
        src: Bitmap,
        targetW: Int,
        targetH: Int,
        config: Bitmap.Config
    ): Bitmap {
        if (src.width == targetW && src.height == targetH) return src
        val out = Bitmap.createBitmap(targetW, targetH, config)
        val scale = max(targetW.toFloat() / src.width.toFloat(), targetH.toFloat() / src.height.toFloat())
        val dx = (targetW - src.width * scale) * 0.5f
        val dy = (targetH - src.height * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        Canvas(out).drawBitmap(src, matrix, paint)
        return out
    }
}
