package com.auratv.launcher.model

import android.content.Intent
import android.view.KeyEvent
import org.json.JSONObject
import kotlin.math.roundToInt

enum class GlassMaterial(val label: String) {
    CLEAR("Clear"),
    REGULAR("Regular"),
    TINTED("Tinted");

    companion object {
        fun fromName(name: String?): GlassMaterial =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: REGULAR
    }
}

enum class FocusGlowMode(val label: String) {
    BREATH("Breath"),
    PULSE("Pulse"),
    SHINE("Shine"),
    PRISM("Prism"),
    NONE("None");

    companion object {
        val studioModes: List<FocusGlowMode> = listOf(BREATH, PULSE, SHINE, PRISM)

        fun fromName(name: String?): FocusGlowMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: PRISM
    }
}

enum class SortMode(val label: String) {
    CUSTOM("Custom"),
    ALPHA("A–Z"),
    RECENT("Recent");

    fun next(): SortMode = when (this) {
        CUSTOM -> ALPHA
        ALPHA -> RECENT
        RECENT -> CUSTOM
    }

    companion object {
        fun fromName(name: String?): SortMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CUSTOM
    }
}

enum class AppCategory(val label: String) {
    ALL("All"),
    STREAMING("Streaming"),
    GAMES("Games"),
    TOOLS("Tools");

    companion object {
        fun fromName(name: String?): AppCategory =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: ALL
    }
}

enum class UiSoundMode(val label: String) {
    OFF("Off"),
    SYSTEM("System Default"),
    SOFT_TICK("Soft Cinema Tick");

    fun next(): UiSoundMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromName(name: String?): UiSoundMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

enum class RemoteShortcutSlot(val keyCode: Int, val label: String, val badgeColor: Int) {
    RED(KeyEvent.KEYCODE_PROG_RED, "Red Key", 0xFFEF4444.toInt()),
    GREEN(KeyEvent.KEYCODE_PROG_GREEN, "Green Key", 0xFF22C55E.toInt()),
    YELLOW(KeyEvent.KEYCODE_PROG_YELLOW, "Yellow Key", 0xFFEAB308.toInt()),
    BLUE(KeyEvent.KEYCODE_PROG_BLUE, "Blue Key", 0xFF3B82F6.toInt());

    companion object {
        fun fromKeyCode(keyCode: Int): RemoteShortcutSlot? =
            entries.firstOrNull { it.keyCode == keyCode }

        fun fromName(name: String?): RemoteShortcutSlot? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

data class AppItem(
    val packageName: String,
    val label: String,
    val isTvApp: Boolean,
    val hasBanner: Boolean,
    val launchIntent: Intent,
    val category: AppCategory = AppCategory.TOOLS
)

data class GlassConfig(
    val blur: Int = 34,            // 0..44 (mapped to 0%..100% in Glass Lab; 33 ≈ 75%)
    val opacity: Int = 72,         // 0..100 (%)
    val saturation: Int = 170,     // 100..240 (%)
    val borderAlpha: Int = 26,     // 8..60 (%)
    val cornerRadius: Int = 26,    // 8..36 (dp/px)
    val tintR: Int = 12,
    val tintG: Int = 15,
    val tintB: Int = 22,
    val material: GlassMaterial = GlassMaterial.REGULAR,
    val focusGlow: FocusGlowMode = FocusGlowMode.PRISM,
    val reduceBlur: Boolean = false,
    val oneLineMode: Boolean = false,
    val wallpaperId: Int = 0,      // 0..11 Cinema Scenes, 12..16 Procedural Auroras
    val customWallpaperUri: String? = null,
    val highContrastFocus: Boolean = false
) {
    val isCinemaWallpaper: Boolean
        get() = wallpaperId == 0 && customWallpaperUri.isNullOrBlank()

    val blurPercent: Int
        get() = if (reduceBlur) 0 else ((((blur / 44f) * 100f) / 5f).roundToInt() * 5).coerceIn(0, 100)

    fun withBlurPercent(percent: Int): GlassConfig {
        val p = percent.coerceIn(0, 100)
        val radius = ((p / 100f) * 44f).roundToInt().coerceIn(0, 44)
        return copy(blur = radius, reduceBlur = false)
    }

    fun clamped(): GlassConfig = copy(
        blur = blur.coerceIn(0, 44),
        opacity = opacity.coerceIn(0, 100),
        saturation = saturation.coerceIn(100, 240),
        borderAlpha = borderAlpha.coerceIn(8, 60),
        cornerRadius = cornerRadius.coerceIn(8, 36),
        tintR = tintR.coerceIn(0, 255),
        tintG = tintG.coerceIn(0, 255),
        tintB = tintB.coerceIn(0, 255),
        wallpaperId = wallpaperId.coerceIn(0, MAX_WALLPAPER_ID),
        customWallpaperUri = customWallpaperUri?.takeIf { it.isNotBlank() }
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("blur", blur)
        put("opacity", opacity)
        put("saturation", saturation)
        put("borderAlpha", borderAlpha)
        put("cornerRadius", cornerRadius)
        put("tintR", tintR)
        put("tintG", tintG)
        put("tintB", tintB)
        put("material", material.name)
        put("focusGlow", focusGlow.name)
        put("reduceBlur", reduceBlur)
        put("oneLineMode", oneLineMode)
        put("wallpaperId", wallpaperId)
        put("customWallpaperUri", customWallpaperUri ?: JSONObject.NULL)
        put("highContrastFocus", highContrastFocus)
    }

    companion object {
        const val MAX_WALLPAPER_ID = 16

        fun fromJson(obj: JSONObject?): GlassConfig {
            if (obj == null) return GlassConfig()
            val uri = if (obj.isNull("customWallpaperUri")) {
                null
            } else {
                obj.optString("customWallpaperUri", "").ifBlank { null }
            }
            val parsedOpacity = obj.optInt("opacity", 74).coerceIn(0, 100)
            val parsedTintR = obj.optInt("tintR", 16).coerceIn(0, 255)
            val parsedMaterial = if (obj.has("material") && !obj.isNull("material")) {
                GlassMaterial.fromName(obj.optString("material"))
            } else {
                when {
                    parsedTintR > 180 -> GlassMaterial.CLEAR
                    parsedOpacity >= 75 || (parsedOpacity in 34..48 && parsedTintR < 16) -> GlassMaterial.TINTED
                    else -> GlassMaterial.REGULAR
                }
            }
            return GlassConfig(
                blur = obj.optInt("blur", 33).coerceIn(0, 44),
                opacity = parsedOpacity,
                saturation = obj.optInt("saturation", 165).coerceIn(100, 240),
                borderAlpha = obj.optInt("borderAlpha", 26).coerceIn(8, 60),
                cornerRadius = obj.optInt("cornerRadius", 26).coerceIn(8, 36),
                tintR = parsedTintR,
                tintG = obj.optInt("tintG", 17).coerceIn(0, 255),
                tintB = obj.optInt("tintB", 20).coerceIn(0, 255),
                material = parsedMaterial,
                focusGlow = FocusGlowMode.fromName(obj.optString("focusGlow")),
                reduceBlur = obj.optBoolean("reduceBlur", false),
                oneLineMode = obj.optBoolean("oneLineMode", false),
                wallpaperId = obj.optInt("wallpaperId", 0).coerceIn(0, MAX_WALLPAPER_ID),
                customWallpaperUri = uri,
                highContrastFocus = obj.optBoolean("highContrastFocus", false)
            )
        }

        fun applyMaterial(base: GlassConfig, material: GlassMaterial): GlassConfig = when (material) {
            GlassMaterial.CLEAR -> applyClearVariant(base)
            GlassMaterial.REGULAR -> applyRegularVariant(base)
            GlassMaterial.TINTED -> applyTintedVariant(base)
        }

        // Aura Prism Spatial Liquid Glass Materials
        fun applyClearVariant(base: GlassConfig) = base.copy(
            material = GlassMaterial.CLEAR,
            blur = 24,
            opacity = 35,
            saturation = 205,
            borderAlpha = 36,
            tintR = 235,
            tintG = 242,
            tintB = 255,
            reduceBlur = false
        )

        fun applyRegularVariant(base: GlassConfig) = base.copy(
            material = GlassMaterial.REGULAR,
            blur = 33,
            opacity = 74,
            saturation = 165,
            borderAlpha = 26,
            tintR = 16,
            tintG = 17,
            tintB = 20,
            reduceBlur = false
        )

        fun applyTintedVariant(base: GlassConfig) = base.copy(
            material = GlassMaterial.TINTED,
            blur = 38,
            opacity = 85,
            saturation = 145,
            borderAlpha = 34,
            tintR = 14,
            tintG = 18,
            tintB = 30,
            reduceBlur = false
        )

        // Curated One-Tap Look Presets for Glass Lab & Onboarding
        fun presetCinemaLounge(base: GlassConfig = GlassConfig()): GlassConfig = base.copy(
            material = GlassMaterial.REGULAR,
            blur = 33,
            opacity = 74,
            saturation = 165,
            borderAlpha = 26,
            cornerRadius = 26,
            tintR = 12,
            tintG = 15,
            tintB = 22,
            focusGlow = FocusGlowMode.BREATH,
            reduceBlur = false,
            wallpaperId = 0,
            customWallpaperUri = null
        )

        fun presetCrystalPrism(base: GlassConfig = GlassConfig()): GlassConfig = base.copy(
            material = GlassMaterial.CLEAR,
            blur = 26,
            opacity = 38,
            saturation = 205,
            borderAlpha = 38,
            cornerRadius = 28,
            tintR = 228,
            tintG = 238,
            tintB = 255,
            focusGlow = FocusGlowMode.PRISM,
            reduceBlur = false,
            wallpaperId = 5,
            customWallpaperUri = null
        )

        fun presetMidnightOled(base: GlassConfig = GlassConfig()): GlassConfig = base.copy(
            material = GlassMaterial.TINTED,
            blur = 36,
            opacity = 90,
            saturation = 130,
            borderAlpha = 22,
            cornerRadius = 22,
            tintR = 8,
            tintG = 10,
            tintB = 16,
            focusGlow = FocusGlowMode.SHINE,
            reduceBlur = false,
            wallpaperId = 9,
            customWallpaperUri = null
        )

        fun presetPerformanceLite(base: GlassConfig = GlassConfig()): GlassConfig = base.copy(
            material = GlassMaterial.TINTED,
            blur = 0,
            opacity = 84,
            saturation = 120,
            borderAlpha = 28,
            cornerRadius = 20,
            tintR = 14,
            tintG = 16,
            tintB = 22,
            focusGlow = FocusGlowMode.NONE,
            reduceBlur = true,
            wallpaperId = 9,
            customWallpaperUri = null
        )
    }
}
