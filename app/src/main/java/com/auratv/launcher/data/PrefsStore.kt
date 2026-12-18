package com.auratv.launcher.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.auratv.launcher.BuildConfig
import com.auratv.launcher.model.AppCategory
import com.auratv.launcher.model.AppFolder
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.model.DockSnapshotItem
import com.auratv.launcher.model.GlassConfig
import com.auratv.launcher.model.LauncherProfile
import com.auratv.launcher.model.RemoteShortcutSlot
import com.auratv.launcher.model.SortMode
import com.auratv.launcher.model.UiSoundMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.util.Locale
import java.util.UUID

class PrefsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("auratv_prefs", Context.MODE_PRIVATE)

    // Process-wide caches live in companion object so multiple PrefsStore instances stay coherent.


    fun loadGlassConfig(): GlassConfig {
        val raw = prefs.getString("glass_config", null) ?: return GlassConfig()
        return try {
            GlassConfig.fromJson(JSONObject(raw))
        } catch (_: Exception) {
            GlassConfig()
        }
    }

    fun saveGlassConfig(config: GlassConfig) = synchronized(profileLock) {
        prefs.edit().putString("glass_config", config.toJson().toString()).apply()
        syncActiveProfileSnapshot()
    }

    fun loadPinned(): MutableList<String> {
        val raw = prefs.getString("pinned_apps", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                if (!arr.isNull(i)) {
                    val value = arr.optString(i, "")
                    if (value.isNotBlank()) list.add(value)
                }
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun savePinned(list: List<String>) = synchronized(profileLock) {
        val arr = JSONArray()
        list.filter { it.isNotBlank() }.distinct().forEach { arr.put(it) }
        prefs.edit().putString("pinned_apps", arr.toString()).apply()
        syncActiveProfileSnapshot()
    }

    fun loadHidden(): MutableSet<String> {
        val raw = prefs.getString("hidden_apps", null) ?: return mutableSetOf()
        return try {
            val arr = JSONArray(raw)
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                if (!arr.isNull(i)) {
                    val value = arr.optString(i, "")
                    if (value.isNotBlank()) set.add(value)
                }
            }
            set
        } catch (_: Exception) {
            mutableSetOf()
        }
    }

    fun saveHidden(set: Set<String>) = synchronized(profileLock) {
        val arr = JSONArray()
        set.filter { it.isNotBlank() }.forEach { arr.put(it) }
        prefs.edit().putString("hidden_apps", arr.toString()).apply()
        syncActiveProfileSnapshot()
    }

    fun recordLaunch(pkg: String) = synchronized(prefsWriteLock) {
        val map = loadRecentMap()
        map[pkg] = System.currentTimeMillis()
        val obj = JSONObject()
        map.entries.sortedByDescending { it.value }.take(30).forEach { (k, v) ->
            obj.put(k, v)
        }
        prefs.edit().putString("recent_map", obj.toString()).apply()
    }

    fun loadRecentMap(): MutableMap<String, Long> {
        val raw = prefs.getString("recent_map", null) ?: return mutableMapOf()
        return try {
            val obj = JSONObject(raw)
            val map = mutableMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optLong(k, 0L)
            }
            map
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    fun getSortMode(): SortMode = SortMode.fromName(prefs.getString("sort_mode", SortMode.CUSTOM.name))
    fun setSortMode(mode: SortMode) = prefs.edit().putString("sort_mode", mode.name).apply()

    fun isShowHidden(): Boolean = prefs.getBoolean("show_hidden", false)
    fun setShowHidden(show: Boolean) = prefs.edit().putBoolean("show_hidden", show).apply()

    fun isIdleDimEnabled(): Boolean = prefs.getBoolean("idle_dim", true)
    fun setIdleDimEnabled(enabled: Boolean) = prefs.edit().putBoolean("idle_dim", enabled).apply()

    fun isSlideshowEnabled(): Boolean = prefs.getBoolean("screensaver_slideshow", false)
    fun setSlideshowEnabled(enabled: Boolean) = prefs.edit().putBoolean("screensaver_slideshow", enabled).apply()

    // --- Display, Motion, Shelf, Onboarding & Dock Preferences ---
    fun isForce50HzEnabled(): Boolean = prefs.getBoolean("force_50hz_display", false)
    fun setForce50HzEnabled(enabled: Boolean) = prefs.edit().putBoolean("force_50hz_display", enabled).apply()

    fun isReduceMotionEnabled(): Boolean = prefs.getBoolean("reduce_motion", false)
    fun setReduceMotionEnabled(enabled: Boolean) = prefs.edit().putBoolean("reduce_motion", enabled).apply()

    fun isFahrenheitEnabled(): Boolean = prefs.getBoolean("weather_use_fahrenheit", false)
    fun setFahrenheitEnabled(enabled: Boolean) = prefs.edit().putBoolean("weather_use_fahrenheit", enabled).apply()

    fun isOnboardingCompleted(): Boolean {
        if (prefs.getBoolean("onboarding_completed_v1", false)) return true
        // Existing v5.1.0 users upgrading in-place already have glass_config or pinned_apps persisted
        return hasLegacyV510Prefs()
    }

    fun hasLegacyV510Prefs(): Boolean =
        prefs.contains("glass_config") || prefs.contains("pinned_apps")

    fun setOnboardingCompleted(done: Boolean) = prefs.edit().putBoolean("onboarding_completed_v1", done).apply()

    fun getDockCapacity(): Int {
        val raw = prefs.getInt("dock_capacity", DEFAULT_DOCK_CAPACITY)
        return if (raw in DOCK_CAPACITY_OPTIONS) raw else DEFAULT_DOCK_CAPACITY
    }

    fun setDockCapacity(count: Int) = synchronized(profileLock) {
        val safe = if (count in DOCK_CAPACITY_OPTIONS) count else DEFAULT_DOCK_CAPACITY
        prefs.edit().putInt("dock_capacity", safe).apply()
        syncActiveProfileSnapshot()
    }

    // --- Phase 10–14 Preferences (Audio, Custom Tiles, Folders, Auto-Launch, Overscan, Weather FX, Region, Note) ---
    fun getUiSoundMode(): UiSoundMode =
        UiSoundMode.fromName(prefs.getString("ui_sound_mode", UiSoundMode.SYSTEM.name))

    fun setUiSoundMode(mode: UiSoundMode) {
        prefs.edit().putString("ui_sound_mode", mode.name).apply()
    }

    fun getOverscanInsetPercent(): Int =
        prefs.getInt("overscan_inset_pct", 0).coerceIn(0, MAX_OVERSCAN_PERCENT)

    fun setOverscanInsetPercent(percent: Int) {
        prefs.edit().putInt("overscan_inset_pct", percent.coerceIn(0, MAX_OVERSCAN_PERCENT)).apply()
    }

    fun isHomeButtonOverrideEnabled(): Boolean =
        prefs.getBoolean("home_button_override_enabled", false)

    fun setHomeButtonOverrideEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("home_button_override_enabled", enabled).apply()
    }

    fun isAutoStartOnBootEnabled(): Boolean =
        prefs.getBoolean("auto_start_on_boot_enabled", false)

    fun setAutoStartOnBootEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_start_on_boot_enabled", enabled).apply()
    }

    fun isAmbientWeatherEffectsEnabled(): Boolean =
        prefs.getBoolean("ambient_weather_effects", true)

    fun setAmbientWeatherEffectsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("ambient_weather_effects", enabled).apply()
    }

    fun getLastSeenVersionCode(): Int = prefs.getInt("last_seen_version_code", 0)

    fun setLastSeenVersionCode(versionCode: Int) {
        prefs.edit().putInt("last_seen_version_code", versionCode.coerceAtLeast(0)).apply()
    }

    fun getBootAutoLaunchPackage(): String? =
        sanitizeSingleLine(prefs.getString("boot_auto_launch_pkg", null), MAX_PACKAGE_OR_SHORTCUT_CHARS)
            .takeIf { it.isNotEmpty() }

    fun setBootAutoLaunchPackage(packageName: String?) {
        val clean = sanitizeSingleLine(packageName, MAX_PACKAGE_OR_SHORTCUT_CHARS)
        if (clean.isEmpty()) {
            prefs.edit().remove("boot_auto_launch_pkg").apply()
        } else {
            prefs.edit().putString("boot_auto_launch_pkg", clean).apply()
        }
    }

    fun getLivingRoomNote(): String =
        prefs.getString("living_room_note", "")?.trim().orEmpty().take(MAX_LIVING_ROOM_NOTE_CHARS)

    fun setLivingRoomNote(note: String?) {
        val clean = note?.trim().orEmpty().take(MAX_LIVING_ROOM_NOTE_CHARS)
        if (clean.isEmpty()) {
            prefs.edit().remove("living_room_note").apply()
        } else {
            prefs.edit().putString("living_room_note", clean).apply()
        }
    }

    fun loadCustomShortcuts(): List<CustomShortcutTile> {
        cachedCustomShortcuts?.let { return it }
        return synchronized(shortcutsLock) {
            cachedCustomShortcuts?.let { return@synchronized it }
            val raw = prefs.getString("custom_shortcut_tiles_v1", null)
            val parsed = if (raw == null) emptyList() else CustomShortcutTile.fromJsonArray(raw)
            cachedCustomShortcuts = parsed
            parsed
        }
    }

    fun saveCustomShortcuts(tiles: List<CustomShortcutTile>) = synchronized(shortcutsLock) {
        val snapshot = tiles.toList()
        prefs.edit().putString("custom_shortcut_tiles_v1", CustomShortcutTile.toJsonArray(snapshot)).apply()
        cachedCustomShortcuts = snapshot
    }



    fun upsertCustomShortcut(tile: CustomShortcutTile): List<CustomShortcutTile> = synchronized(shortcutsLock) {
        val current = loadCustomShortcuts().filterNot { it.id == tile.id }.toMutableList()
        current.add(0, tile)
        val capped = current.take(CustomShortcutTile.MAX_CUSTOM_TILES)
        saveCustomShortcuts(capped)
        capped
    }

    fun deleteCustomShortcut(tileId: String): List<CustomShortcutTile> = synchronized(profileLock) {
        synchronized(prefsWriteLock) {
            synchronized(shortcutsLock) {
                val cleanId = tileId.trim()
                val updated = loadCustomShortcuts().filterNot { it.id == tileId || it.id == cleanId }
                saveCustomShortcuts(updated)
                if (cleanId.isNotEmpty()) {
                    val pkg = "${CustomShortcutTile.PACKAGE_PREFIX}$cleanId"
                    val pinned = loadPinned()
                    if (pinned.removeAll { it == pkg }) {
                        savePinned(pinned)
                    }
                    val hidden = loadHidden()
                    if (hidden.remove(pkg)) {
                        saveHidden(hidden)
                    }
                    val locked = loadLockedPackages()
                    if (locked.remove(pkg)) {
                        saveLockedPackages(locked)
                    }
                    val folders = loadAppFolders()
                    val prunedFolders = folders.map { folder ->
                        if (pkg in folder.packages) {
                            folder.copy(packages = folder.packages.filterNot { it == pkg })
                        } else {
                            folder
                        }
                    }
                    if (prunedFolders != folders) {
                        saveAppFolders(prunedFolders)
                    }
                    if (prefs.contains("launcher_profiles_v1") && !profilesCorruptOnDisk) {
                        val profiles = loadProfiles()
                        val prunedProfiles = profiles.map { profile ->
                            if (pkg in profile.pinnedPackages || pkg in profile.hiddenPackages) {
                                profile.copy(
                                    pinnedPackages = profile.pinnedPackages.filterNot { it == pkg },
                                    hiddenPackages = profile.hiddenPackages.filterNot { it == pkg }.toSet()
                                )
                            } else {
                                profile
                            }
                        }
                        if (prunedProfiles != profiles) {
                            saveProfilesInternal(prunedProfiles, getActiveProfileId())
                        }
                    }
                }
                updated
            }
        }
    }

    fun loadAppFolders(): List<AppFolder> {
        val raw = prefs.getString("app_folders_v1", null) ?: return emptyList()
        return runCatching {
            AppFolder.fromJsonArray(JSONArray(raw))
        }.getOrDefault(emptyList())
    }

    fun saveAppFolders(folders: List<AppFolder>) = synchronized(prefsWriteLock) {
        prefs.edit().putString("app_folders_v1", AppFolder.toJsonArray(folders).toString()).apply()
    }

    fun exportGlassThemeJsonString(): String {
        val obj = JSONObject().apply {
            put("format", "auratheme")
            put("schemaVersion", BackupMigration.CURRENT_SCHEMA_VERSION)
            put("appVersionCode", BuildConfig.VERSION_CODE)
            put("glass", loadGlassConfig().toJson())
        }
        return obj.toString(2)
    }

    fun importGlassThemeJsonString(rawJson: String): Result<GlassConfig> = runCatching {
        require(rawJson.toByteArray(Charsets.UTF_8).size <= 32 * 1024) {
            "Theme file is too large"
        }
        require(!BackupMigration.exceedsMaxNestingDepth(rawJson)) {
            "Theme JSON exceeds maximum nesting depth"
        }
        val root = try {
            JSONObject(rawJson)
        } catch (_: StackOverflowError) {
            throw IllegalArgumentException("Theme JSON exceeds maximum nesting depth")
        }
        val glassObj = root.optJSONObject("glass") ?: root
        val recognizedKeys = setOf(
            "blur", "opacity", "saturation", "borderAlpha", "cornerRadius",
            "tintR", "tintG", "tintB", "material", "focusGlow",
            "wallpaperId", "reduceBlur", "oneLineMode", "highContrastFocus"
        )
        val hasFormatHeader = root.optString("format", "").equals("auratheme", ignoreCase = true) &&
            root.optJSONObject("glass") != null
        val hasGlassKey = recognizedKeys.any { glassObj.has(it) }
        require(hasFormatHeader || hasGlassKey) {
            "Not a valid .auratheme preset"
        }
        // Preserve this device's local custom wallpaper rather than trusting an arbitrary URI from an imported theme
        val currentWallpaperUri = loadGlassConfig().customWallpaperUri
        val config = GlassConfig.fromJson(glassObj).copy(customWallpaperUri = currentWallpaperUri)
        saveGlassConfig(config)
        config
    }

    // --- Custom Per-App Category Overrides ---
    fun loadAppCategoryOverrides(): MutableMap<String, AppCategory> {
        cachedCategoryOverrides?.let { return LinkedHashMap(it) }
        return synchronized(prefsWriteLock) {
            cachedCategoryOverrides?.let { return@synchronized LinkedHashMap(it) }
            val raw = prefs.getString("app_category_overrides", null)
            val parsed = if (raw == null) {
                emptyMap()
            } else {
                runCatching {
                    val obj = JSONObject(raw)
                    val map = LinkedHashMap<String, AppCategory>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val rawKey = keys.next()
                        val pkg = rawKey.trim()
                        if (pkg.isEmpty() || obj.isNull(rawKey)) continue
                        val cat = AppCategory.fromName(obj.optString(rawKey))
                        if (cat != AppCategory.ALL) {
                            map[pkg] = cat
                        }
                    }
                    map
                }.getOrDefault(emptyMap())
            }
            cachedCategoryOverrides = parsed
            LinkedHashMap(parsed)
        }
    }

    fun getAppCategoryOverride(packageName: String): AppCategory? =
        (cachedCategoryOverrides ?: loadAppCategoryOverrides())[packageName.trim()]

    fun setAppCategoryOverride(packageName: String, category: AppCategory?) = synchronized(prefsWriteLock) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val map = loadAppCategoryOverrides()
        if (category == null || category == AppCategory.ALL) {
            map.remove(cleanPkg)
        } else {
            map[cleanPkg] = category
        }
        saveAppCategoryOverrides(map)
    }

    fun saveAppCategoryOverrides(overrides: Map<String, AppCategory>) = synchronized(prefsWriteLock) {
        val cleanMap = LinkedHashMap<String, AppCategory>()
        val obj = JSONObject()
        overrides.forEach { (pkg, cat) ->
            val clean = pkg.trim()
            if (clean.isNotEmpty() && cat != AppCategory.ALL) {
                cleanMap[clean] = cat
                obj.put(clean, cat.name)
            }
        }
        cachedCategoryOverrides = cleanMap
        prefs.edit().putString("app_category_overrides", obj.toString()).apply()
    }

    // --- Custom Per-App Display Label Aliases ---
    fun loadAppLabelOverrides(): MutableMap<String, String> {
        cachedLabelOverrides?.let { return LinkedHashMap(it) }
        return synchronized(prefsWriteLock) {
            cachedLabelOverrides?.let { return@synchronized LinkedHashMap(it) }
            val raw = prefs.getString("app_label_overrides", null)
            val parsed = if (raw == null) {
                emptyMap()
            } else {
                runCatching {
                    val obj = JSONObject(raw)
                    val map = LinkedHashMap<String, String>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val rawKey = keys.next()
                        val pkg = rawKey.trim()
                        if (pkg.isEmpty() || obj.isNull(rawKey)) continue
                        val label = obj.optString(rawKey, "").trim().take(32)
                        if (label.isNotEmpty()) map[pkg] = label
                    }
                    map
                }.getOrDefault(emptyMap())
            }
            cachedLabelOverrides = parsed
            LinkedHashMap(parsed)
        }
    }

    fun getAppLabelOverride(packageName: String): String? =
        (cachedLabelOverrides ?: loadAppLabelOverrides())[packageName.trim()]

    fun setAppLabelOverride(packageName: String, customLabel: String?) = synchronized(prefsWriteLock) {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return
        val map = loadAppLabelOverrides()
        val cleanLabel = customLabel?.trim()?.take(32).orEmpty()
        if (cleanLabel.isEmpty()) {
            map.remove(cleanPkg)
        } else {
            map[cleanPkg] = cleanLabel
        }
        saveAppLabelOverrides(map)
    }

    fun saveAppLabelOverrides(overrides: Map<String, String>) = synchronized(prefsWriteLock) {
        val cleanMap = LinkedHashMap<String, String>()
        val obj = JSONObject()
        overrides.forEach { (pkg, label) ->
            val cleanPkg = pkg.trim()
            val cleanLabel = label.trim().take(32)
            if (cleanPkg.isNotEmpty() && cleanLabel.isNotEmpty()) {
                cleanMap[cleanPkg] = cleanLabel
                obj.put(cleanPkg, cleanLabel)
            }
        }
        cachedLabelOverrides = cleanMap
        prefs.edit().putString("app_label_overrides", obj.toString()).apply()
    }

    // --- Parental PIN Lock (Salted PBKDF2-HMAC-SHA256 + Persistent Failed-Attempt Lockout) ---
    fun isParentalPinEnabled(): Boolean = !prefs.getString("parental_pin_hash", null).isNullOrBlank()

    internal fun computeRemainingLockoutSec(lockUntilMs: Long, nowMs: Long): Int {
        if (lockUntilMs <= nowMs) return 0
        val remainingWallMs = (lockUntilMs - nowMs).coerceAtMost(300_000L)
        return ((remainingWallMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    private fun currentElapsedMs(): Long =
        runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)

    private fun currentBootCount(): Int {
        cachedBootCount?.let { return it }
        val resolved = runCatching {
            Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        cachedBootCount = resolved
        return resolved
    }

    private fun currentBootId(): String {
        cachedBootId?.let { return it }
        val bootCount = currentBootCount()
        val resolved = if (bootCount >= 0) {
            "bc:$bootCount"
        } else {
            runCatching {
                File("/proc/sys/kernel/random/boot_id").readText(Charsets.US_ASCII).trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { "bid:$it" } ?: ""
        }
        cachedBootId = resolved
        return resolved
    }

    fun getParentalPinLockoutRemainingSec(nowMs: Long = System.currentTimeMillis()): Int = synchronized(pinLock) {
        val lockUntilElapsed = prefs.getLong("parental_pin_lock_until_elapsed_ms", 0L)
        val persistedRemainingMs = prefs.getLong("parental_pin_lock_remaining_ms", 0L)
        val nowElapsed = currentElapsedMs()
        if (nowElapsed > 0L && (lockUntilElapsed > 0L || persistedRemainingMs > 0L)) {
            val savedBootId = prefs.getString("parental_pin_lock_boot_id", null).orEmpty()
            val nowBootId = currentBootId()
            val savedBoot = prefs.getInt("parental_pin_lock_boot_count", -1)
            val nowBoot = currentBootCount()
            val bootIdentifiable =
                (savedBootId.isNotEmpty() && nowBootId.isNotEmpty()) ||
                (savedBoot >= 0 && nowBoot >= 0)
            val sameBoot = when {
                savedBootId.isNotEmpty() && nowBootId.isNotEmpty() -> savedBootId == nowBootId
                savedBoot >= 0 && nowBoot >= 0 -> savedBoot == nowBoot
                else -> true
            }
            if (sameBoot && lockUntilElapsed > 0L) {
                val remainingElapsed = (lockUntilElapsed - nowElapsed).coerceAtMost(300_000L)
                if (remainingElapsed <= 0L) {
                    prefs.edit()
                        .remove("parental_pin_lock_until_ms")
                        .remove("parental_pin_lock_until_elapsed_ms")
                        .remove("parental_pin_lock_boot_count")
                        .remove("parental_pin_lock_boot_id")
                        .remove("parental_pin_lock_remaining_ms")
                        .apply()
                    return@synchronized 0
                }
                return@synchronized ((remainingElapsed + 999L) / 1000L).toInt().coerceAtLeast(1)
            }
            if (bootIdentifiable && !sameBoot && persistedRemainingMs > 0L) {
                val carryMs = persistedRemainingMs.coerceIn(1L, 300_000L)
                val editor = prefs.edit()
                    .putLong("parental_pin_lock_until_elapsed_ms", nowElapsed + carryMs)
                    .putLong("parental_pin_lock_until_ms", nowMs + carryMs)
                    .putLong("parental_pin_lock_remaining_ms", carryMs)
                    .putInt("parental_pin_lock_boot_count", nowBoot)
                if (nowBootId.isNotEmpty()) {
                    editor.putString("parental_pin_lock_boot_id", nowBootId)
                } else {
                    editor.remove("parental_pin_lock_boot_id")
                }
                editor.apply()
                return@synchronized ((carryMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            }
        }
        val lockUntil = prefs.getLong("parental_pin_lock_until_ms", 0L)
        computeRemainingLockoutSec(lockUntil, nowMs)
    }

    @SuppressLint("ApplySharedPref")
    fun setParentalPin(pin4Digits: String?) {
        synchronized(pinLock) {
        val clean = pin4Digits?.trim().orEmpty()
        if (clean.isEmpty()) {
            prefs.edit()
                .remove("parental_pin_hash")
                .remove("parental_pin_fails")
                .remove("parental_pin_lock_until_ms")
                .remove("parental_pin_lock_until_elapsed_ms")
                .remove("parental_pin_lock_boot_count")
                .remove("parental_pin_lock_boot_id")
                .remove("parental_pin_lock_remaining_ms")
                .commit()
            return
        }
        require(clean.length == 4 && clean.all { it.isDigit() }) { "PIN must be 4 digits" }
        prefs.edit()
            .putString("parental_pin_hash", hashPin(clean))
            .remove("parental_pin_fails")
            .remove("parental_pin_lock_until_ms")
            .remove("parental_pin_lock_until_elapsed_ms")
            .remove("parental_pin_lock_boot_count")
            .remove("parental_pin_lock_boot_id")
            .remove("parental_pin_lock_remaining_ms")
            .commit()
        }
    }

    @SuppressLint("ApplySharedPref")
    fun verifyParentalPin(candidate: String): Boolean = synchronized(pinLock) {
        val savedHash = prefs.getString("parental_pin_hash", null)?.takeIf { it.isNotBlank() } ?: return true
        val nowMs = System.currentTimeMillis()
        if (getParentalPinLockoutRemainingSec(nowMs) > 0) return false
        val ok = verifyPinHashConstantTime(candidate, savedHash)
        if (ok) {
            val editor = prefs.edit()
                .remove("parental_pin_fails")
                .remove("parental_pin_lock_until_ms")
                .remove("parental_pin_lock_until_elapsed_ms")
                .remove("parental_pin_lock_boot_count")
                .remove("parental_pin_lock_boot_id")
                .remove("parental_pin_lock_remaining_ms")
            if (!savedHash.startsWith(PIN_V2_PREFIX)) {
                editor.putString("parental_pin_hash", hashPin(candidate.trim()))
            }
            editor.commit()
            return true
        }
        val fails = prefs.getInt("parental_pin_fails", 0) + 1
        val lockoutMs = computePinLockoutDurationMs(fails)
        val editor = prefs.edit().putInt("parental_pin_fails", fails)
        if (lockoutMs > 0L) {
            editor.putLong("parental_pin_lock_until_ms", nowMs + lockoutMs)
            editor.putLong("parental_pin_lock_remaining_ms", lockoutMs)
            val nowElapsed = currentElapsedMs()
            if (nowElapsed > 0L) {
                editor.putLong("parental_pin_lock_until_elapsed_ms", nowElapsed + lockoutMs)
                editor.putInt("parental_pin_lock_boot_count", currentBootCount())
                val bootId = currentBootId()
                if (bootId.isNotEmpty()) {
                    editor.putString("parental_pin_lock_boot_id", bootId)
                }
            }
        }
        editor.commit()
        return false
    }

    suspend fun setParentalPinAsync(pin4Digits: String?) = withContext(Dispatchers.Default) {
        setParentalPin(pin4Digits)
    }

    suspend fun verifyParentalPinAsync(candidate: String): Boolean = withContext(Dispatchers.Default) {
        verifyParentalPin(candidate)
    }

    fun loadLockedPackages(): MutableSet<String> {
        cachedLockedPackages?.let { return LinkedHashSet(it) }
        return synchronized(prefsWriteLock) {
            cachedLockedPackages?.let { return@synchronized LinkedHashSet(it) }
            val raw = prefs.getString("locked_apps", null)
            val parsed = if (raw == null) {
                emptySet()
            } else {
                runCatching {
                    val arr = JSONArray(raw)
                    val out = LinkedHashSet<String>()
                    for (i in 0 until arr.length()) {
                        if (!arr.isNull(i)) {
                            val v = arr.optString(i, "").trim()
                            if (v.isNotEmpty()) out.add(v)
                        }
                    }
                    out
                }.getOrDefault(emptySet())
            }
            cachedLockedPackages = parsed
            LinkedHashSet(parsed)
        }
    }

    fun saveLockedPackages(packages: Set<String>) = synchronized(prefsWriteLock) {
        val cleanSet = LinkedHashSet<String>()
        val arr = JSONArray()
        packages.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && cleanSet.add(trimmed)) {
                arr.put(trimmed)
            }
        }
        cachedLockedPackages = cleanSet
        prefs.edit().putString("locked_apps", arr.toString()).apply()
    }

    fun isPackageLocked(packageName: String): Boolean =
        (cachedLockedPackages ?: loadLockedPackages()).contains(packageName.trim())

    fun setPackageLocked(packageName: String, locked: Boolean) = synchronized(prefsWriteLock) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        val set = loadLockedPackages()
        if (locked) set.add(clean) else set.remove(clean)
        saveLockedPackages(set)
    }

    // --- Multi-Profile Switcher (Up to 3 Household Profiles) ---

    fun loadProfiles(): List<LauncherProfile> = synchronized(profileLock) {
        cachedProfiles?.let { return@synchronized it }
        val raw = prefs.getString("launcher_profiles_v1", null)
        val parsed = if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                val out = ArrayList<LauncherProfile>(arr.length())
                for (i in 0 until arr.length()) {
                    LauncherProfile.fromJson(arr.optJSONObject(i))?.let { out.add(it) }
                }
                LauncherProfile.enforceProfileCap(out)
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty()) {
            profilesCorruptOnDisk = false
            cachedProfiles = parsed
            return@synchronized parsed
        }

        // Build default profile from current prefs; only persist if never previously created
        // so corrupt profile JSON is never silently overwritten on disk.
        profilesCorruptOnDisk = raw != null
        val currentGlass = loadGlassConfig()
        val migrated = listOf(
            LauncherProfile(
                id = LauncherProfile.DEFAULT_PROFILE_ID,
                name = LauncherProfile.DEFAULT_PROFILE_NAME,
                glassConfig = currentGlass,
                pinnedPackages = loadPinned(),
                hiddenPackages = loadHidden(),
                dockCapacity = getDockCapacity(),
                oneLineMode = currentGlass.oneLineMode,
                isKidsSafe = false
            )
        )
        if (raw == null) {
            saveProfilesInternal(migrated, LauncherProfile.DEFAULT_PROFILE_ID)
        }
        migrated
    }

    fun getActiveProfileId(): String = synchronized(profileLock) {
        val profiles = loadProfiles()
        val saved = prefs.getString("active_profile_id", null)
        profiles.firstOrNull { it.id == saved }?.id ?: profiles.first().id
    }

    fun getActiveProfile(): LauncherProfile = synchronized(profileLock) {
        val profiles = loadProfiles()
        val saved = prefs.getString("active_profile_id", null)
        profiles.firstOrNull { it.id == saved } ?: profiles.first()
    }

    fun saveProfiles(profiles: List<LauncherProfile>, activeId: String? = null) = synchronized(profileLock) {
        val safe = LauncherProfile.enforceProfileCap(profiles)
        if (safe.isEmpty()) return
        val resolvedActive = activeId?.takeIf { id -> safe.any { it.id == id } }
            ?: getActiveProfileId().takeIf { id -> safe.any { it.id == id } }
            ?: safe.first().id
        saveProfilesInternal(safe, resolvedActive)
    }

    private fun saveProfilesInternal(profiles: List<LauncherProfile>, activeId: String) {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        profilesCorruptOnDisk = false
        cachedProfiles = profiles.toList()
        prefs.edit()
            .putString("launcher_profiles_v1", arr.toString())
            .putString("active_profile_id", activeId)
            .apply()
    }

    private fun syncActiveProfileSnapshot() = synchronized(profileLock) {
        if (syncingProfile || profilesCorruptOnDisk || !prefs.contains("launcher_profiles_v1")) return
        val profiles = loadProfiles().toMutableList()
        val activeId = getActiveProfileId()
        val idx = profiles.indexOfFirst { it.id == activeId }
        if (idx < 0) return
        val glass = loadGlassConfig()
        profiles[idx] = profiles[idx].copy(
            glassConfig = glass,
            pinnedPackages = loadPinned(),
            hiddenPackages = loadHidden(),
            dockCapacity = getDockCapacity(),
            oneLineMode = glass.oneLineMode
        )
        saveProfilesInternal(profiles, activeId)
    }

    fun createProfileFromCurrent(name: String, isKidsSafe: Boolean = false): LauncherProfile? = synchronized(profileLock) {
        val profiles = loadProfiles().toMutableList()
        if (profiles.size >= LauncherProfile.MAX_PROFILES) return null
        val cleanName = name.trim().take(24).ifEmpty { "Profile ${profiles.size + 1}" }
        val glass = loadGlassConfig()
        val created = LauncherProfile(
            id = "profile_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            glassConfig = glass,
            pinnedPackages = loadPinned(),
            hiddenPackages = loadHidden(),
            dockCapacity = getDockCapacity(),
            oneLineMode = glass.oneLineMode,
            isKidsSafe = isKidsSafe
        )
        profiles.add(created)
        saveProfilesInternal(profiles, created.id)
        created
    }

    fun renameProfile(profileId: String, newName: String): Boolean = synchronized(profileLock) {
        val clean = newName.trim().take(24)
        if (clean.isEmpty()) return false
        val profiles = loadProfiles().toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return false
        profiles[idx] = profiles[idx].copy(name = clean)
        saveProfilesInternal(profiles, getActiveProfileId())
        true
    }

    fun setProfileKidsSafe(profileId: String, kidsSafe: Boolean): Boolean = synchronized(profileLock) {
        val profiles = loadProfiles().toMutableList()
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return false
        profiles[idx] = profiles[idx].copy(isKidsSafe = kidsSafe)
        saveProfilesInternal(profiles, getActiveProfileId())
        true
    }

    fun deleteProfile(profileId: String): Boolean = synchronized(profileLock) {
        val profiles = loadProfiles().toMutableList()
        if (profiles.size <= 1) return false
        val wasActive = getActiveProfileId() == profileId
        val removed = profiles.removeAll { it.id == profileId }
        if (!removed) return false
        val nextActive = if (wasActive) profiles.first().id else getActiveProfileId()
        saveProfilesInternal(profiles, nextActive)
        if (wasActive) {
            switchToProfile(nextActive)
        }
        true
    }

    fun switchToProfile(profileId: String): LauncherProfile? = synchronized(profileLock) {
        val profiles = loadProfiles()
        val target = profiles.firstOrNull { it.id == profileId } ?: return null
        syncingProfile = true
        try {
            prefs.edit()
                .putString("active_profile_id", target.id)
                .putString("glass_config", target.glassConfig.copy(oneLineMode = target.oneLineMode).toJson().toString())
                .putString("pinned_apps", JSONArray(target.pinnedPackages).toString())
                .putString("hidden_apps", JSONArray(target.hiddenPackages.toList()).toString())
                .putInt("dock_capacity", target.dockCapacity)
                .apply()
        } finally {
            syncingProfile = false
        }
        target
    }

    // --- Two-Stage Cold-Start Dock Snapshot Cache ---
    fun saveDockSnapshot(items: List<AppItem>) {
        val descriptors = items.take(DockSnapshotItem.MAX_SNAPSHOT_ITEMS).map { DockSnapshotItem.fromAppItem(it) }
        prefs.edit().putString("dock_snapshot_v1", DockSnapshotItem.serializeList(descriptors)).apply()
    }

    fun loadDockSnapshot(): List<DockSnapshotItem> =
        DockSnapshotItem.deserializeList(prefs.getString("dock_snapshot_v1", null))

    // --- Live Weather Cache & Optional Override ---
    fun loadCachedTempC(): Int? {
        if (!prefs.contains("weather_temp_c")) return null
        val t = prefs.getInt("weather_temp_c", Int.MIN_VALUE)
        return if (t in -60..65) t else null
    }

    fun loadCachedWeatherCode(): Int? {
        if (!prefs.contains("weather_code")) return null
        val code = prefs.getInt("weather_code", -1)
        return if (code >= 0) code else null
    }

    fun loadCachedTempTimestamp(): Long = prefs.getLong("weather_temp_ts", 0L)

    fun saveCachedTempC(tempC: Int, timestampMs: Long = System.currentTimeMillis()) {
        saveCachedWeather(tempC, loadCachedWeatherCode(), timestampMs)
    }

    fun saveCachedWeather(tempC: Int, weatherCode: Int?, timestampMs: Long = System.currentTimeMillis()) {
        if (tempC !in -60..65) return
        val editor = prefs.edit()
            .putInt("weather_temp_c", tempC)
            .putLong("weather_temp_ts", timestampMs)
        if (weatherCode != null && weatherCode >= 0) {
            editor.putInt("weather_code", weatherCode)
        } else {
            editor.remove("weather_code")
        }
        editor.apply()
    }

    fun clearWeatherCache() {
        prefs.edit()
            .remove("weather_temp_c")
            .remove("weather_code")
            .remove("weather_temp_ts")
            .apply()
    }

    fun loadSavedCity(): String? =
        sanitizeSingleLine(prefs.getString("weather_city", null), MAX_CITY_CHARS).takeIf { it.isNotEmpty() }

    fun loadSavedCoordinates(): Pair<Double, Double>? {
        val latStr = prefs.getString("weather_lat", null) ?: return null
        val lonStr = prefs.getString("weather_lon", null) ?: return null
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    fun saveCoordinates(lat: Double, lon: Double, city: String? = null) {
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        val editor = prefs.edit()
            .putString("weather_lat", lat.toString())
            .putString("weather_lon", lon.toString())
        val cleanCity = sanitizeSingleLine(city, MAX_CITY_CHARS)
        if (cleanCity.isNotEmpty()) {
            editor.putString("weather_city", cleanCity)
        } else {
            editor.remove("weather_city")
        }
        editor.apply()
    }

    fun loadManualCoordinates(): Pair<Double, Double>? {
        val latStr = prefs.getString("weather_manual_lat", null) ?: return null
        val lonStr = prefs.getString("weather_manual_lon", null) ?: return null
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    fun saveManualCoordinates(lat: Double?, lon: Double?) {
        val editor = prefs.edit()
            .remove("weather_temp_ts")
            .remove("weather_temp_c")
            .remove("weather_code")
        if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
            editor.putString("weather_manual_lat", lat.toString())
                .putString("weather_manual_lon", lon.toString())
                .remove("weather_manual_city")
                .remove("weather_manual_city_lat")
                .remove("weather_manual_city_lon")
                .remove("weather_manual_city_resolved")
        } else {
            editor.remove("weather_manual_lat").remove("weather_manual_lon")
        }
        editor.apply()
    }

    fun loadManualCity(): String? =
        sanitizeSingleLine(prefs.getString("weather_manual_city", null), MAX_CITY_CHARS).takeIf { it.isNotEmpty() }

    fun saveManualCity(city: String?) {
        val editor = prefs.edit()
            .remove("weather_temp_ts")
            .remove("weather_temp_c")
            .remove("weather_code")
            .remove("weather_manual_city_lat")
            .remove("weather_manual_city_lon")
            .remove("weather_manual_city_resolved")
        val cleanCity = sanitizeSingleLine(city, MAX_CITY_CHARS)
        if (cleanCity.isEmpty()) {
            editor.remove("weather_manual_city")
        } else {
            editor.putString("weather_manual_city", cleanCity)
                .remove("weather_manual_lat")
                .remove("weather_manual_lon")
        }
        editor.apply()
    }

    fun loadManualCityCoordinates(city: String): Pair<Double, Double>? {
        val resolved = prefs.getString("weather_manual_city_resolved", null) ?: return null
        if (!resolved.equals(city.trim(), ignoreCase = true)) return null
        val lat = prefs.getString("weather_manual_city_lat", null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString("weather_manual_city_lon", null)?.toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    fun saveManualCityCoordinates(lat: Double, lon: Double, city: String) {
        val cleanCity = sanitizeSingleLine(city, MAX_CITY_CHARS)
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || cleanCity.isEmpty()) return
        prefs.edit()
            .putString("weather_manual_city_lat", lat.toString())
            .putString("weather_manual_city_lon", lon.toString())
            .putString("weather_manual_city_resolved", cleanCity)
            .apply()
    }

    fun getBackupFile(): File = File(appContext.filesDir, "auratv_backup.json")

    fun exportBackupJsonString(): String {
        val snapshot = synchronized(profileLock) {
            synchronized(prefsWriteLock) {
                synchronized(shortcutsLock) {
            BackupSnapshot(
            glass = loadGlassConfig(),
            pinned = loadPinned(),
            hidden = loadHidden(),
            sortMode = getSortMode(),
            showHidden = isShowHidden(),
            idleDim = isIdleDimEnabled(),
            slideshow = isSlideshowEnabled(),
            force50Hz = isForce50HzEnabled(),
            reduceMotion = isReduceMotionEnabled(),
            useFahrenheit = isFahrenheitEnabled(),
            dockCapacity = getDockCapacity(),
            manualCity = loadManualCity(),
            manualCoordinates = loadManualCoordinates(),
            lastAppCategory = loadLastAppCategory(),
            appCategoryOverrides = loadAppCategoryOverrides(),
            appLabelOverrides = loadAppLabelOverrides(),
            remoteShortcuts = getRemoteShortcuts(),
            profiles = loadProfiles(),
            activeProfileId = getActiveProfileId(),
            lockedPackages = loadLockedPackages(),
            uiSoundMode = getUiSoundMode(),
            overscanInsetPercent = getOverscanInsetPercent(),
            ambientWeatherEffects = isAmbientWeatherEffectsEnabled(),
            bootAutoLaunchPackage = getBootAutoLaunchPackage(),
            livingRoomNote = getLivingRoomNote(),
            customShortcuts = loadCustomShortcuts(),
            appFolders = loadAppFolders(),
            autoStartOnBoot = isAutoStartOnBootEnabled(),
            homeButtonOverride = isHomeButtonOverrideEnabled()
        )
                }
            }
        }
        return serializeBackup(snapshot, BuildConfig.VERSION_CODE).toString(2)
    }

    fun exportBackupJson(): Result<File> = synchronized(backupExportLock) {
        runCatching {
            val file = getBackupFile()
            file.parentFile?.mkdirs()
            val payload = exportBackupJsonString()
            val tmp = File(file.parentFile, "auratv_backup_${System.nanoTime()}.json.tmp")
            try {
                tmp.writeText(payload, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(payload, Charsets.UTF_8)
                    tmp.delete()
                }
                file
            } finally {
                if (tmp.exists()) runCatching { tmp.delete() }
            }
        }
    }

    private fun sanitizeImportedWallpaperUri(rawUri: String?): String? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val parsed = android.net.Uri.parse(trimmed)
            if (!"file".equals(parsed.scheme, ignoreCase = true)) return@runCatching null
            val path = parsed.path ?: return@runCatching null
            val wpDir = File(appContext.filesDir, "custom_wallpapers").canonicalFile
            val target = File(path).canonicalFile
            val basePrefix = wpDir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
            if (target.path.startsWith(basePrefix) && target.isFile) {
                android.net.Uri.fromFile(target).toString()
            } else {
                null
            }
        }.getOrNull()
    }

    fun importBackupJsonFromString(
        rawJson: String,
        parentalPinVerified: Boolean = false
    ): Result<GlassConfig> = runCatching {
        val migrated = BackupMigration.parseAndMigrate(rawJson)
        val parsed = deserializeMigratedBackup(migrated)
        synchronized(profileLock) {
            synchronized(prefsWriteLock) {
                synchronized(shortcutsLock) {
            val pinProtected = isParentalPinEnabled() && !parentalPinVerified
            if (pinProtected && getActiveProfile().isKidsSafe) {
                throw SecurityException("Parental PIN verification required to restore backup while Kids-Safe profile is active.")
            }
            val currentProfiles = loadProfiles()
            val currentActiveProfileId = getActiveProfileId()
            val currentWallpaperUri = loadGlassConfig().customWallpaperUri
            val importedUri = parsed.glass.customWallpaperUri
            val safeGlass = parsed.glass.copy(
                customWallpaperUri = if (importedUri.isNullOrBlank()) {
                    null
                } else {
                    sanitizeImportedWallpaperUri(importedUri) ?: sanitizeImportedWallpaperUri(currentWallpaperUri)
                }
            )

            // Single atomic SharedPreferences.Editor transaction so partial restores are impossible
            val editor = prefs.edit()
            editor.putString("glass_config", safeGlass.toJson().toString())

            parsed.pinned?.let { list ->
                val arr = JSONArray()
                list.filter { it.isNotBlank() }.distinct().forEach { arr.put(it) }
                editor.putString("pinned_apps", arr.toString())
            }
            parsed.hidden?.let { set ->
                val arr = JSONArray()
                set.filter { it.isNotBlank() }.forEach { arr.put(it) }
                editor.putString("hidden_apps", arr.toString())
            }
            parsed.sortMode?.let { editor.putString("sort_mode", it.name) }
            parsed.showHidden?.let { editor.putBoolean("show_hidden", it) }
            parsed.idleDim?.let { editor.putBoolean("idle_dim", it) }
            parsed.slideshow?.let { editor.putBoolean("screensaver_slideshow", it) }
            parsed.force50Hz?.let { editor.putBoolean("force_50hz_display", it) }
            parsed.reduceMotion?.let { editor.putBoolean("reduce_motion", it) }
            parsed.useFahrenheit?.let { editor.putBoolean("weather_use_fahrenheit", it) }
            parsed.dockCapacity?.let { count ->
                val safeCap = if (count in DOCK_CAPACITY_OPTIONS) count else DEFAULT_DOCK_CAPACITY
                editor.putInt("dock_capacity", safeCap)
            }

            if (parsed.hasManualCity) {
                editor.remove("weather_temp_ts")
                    .remove("weather_temp_c")
                    .remove("weather_code")
                    .remove("weather_manual_city_lat")
                    .remove("weather_manual_city_lon")
                    .remove("weather_manual_city_resolved")
                val cleanCity = sanitizeSingleLine(parsed.manualCity, MAX_CITY_CHARS)
                if (cleanCity.isEmpty()) {
                    editor.remove("weather_manual_city")
                } else {
                    editor.putString("weather_manual_city", cleanCity)
                        .remove("weather_manual_lat")
                        .remove("weather_manual_lon")
                }
            }
            if (parsed.hasManualCoordinates) {
                editor.remove("weather_temp_ts")
                    .remove("weather_temp_c")
                    .remove("weather_code")
                val coords = parsed.manualCoordinates
                if (coords != null && coords.first in -90.0..90.0 && coords.second in -180.0..180.0) {
                    editor.putString("weather_manual_lat", coords.first.toString())
                        .putString("weather_manual_lon", coords.second.toString())
                        .remove("weather_manual_city")
                        .remove("weather_manual_city_lat")
                        .remove("weather_manual_city_lon")
                        .remove("weather_manual_city_resolved")
                } else {
                    editor.remove("weather_manual_lat").remove("weather_manual_lon")
                }
            }
            parsed.lastAppCategory?.let { editor.putString("last_app_category", it.name) }
            parsed.appCategoryOverrides?.let { overrides ->
                val obj = JSONObject()
                overrides.forEach { (pkg, cat) ->
                    val clean = pkg.trim()
                    if (clean.isNotEmpty() && cat != AppCategory.ALL) obj.put(clean, cat.name)
                }
                editor.putString("app_category_overrides", obj.toString())
            }
            parsed.appLabelOverrides?.let { overrides ->
                val obj = JSONObject()
                overrides.forEach { (pkg, label) ->
                    val cleanPkg = pkg.trim()
                    val cleanLabel = label.trim().take(32)
                    if (cleanPkg.isNotEmpty() && cleanLabel.isNotEmpty()) obj.put(cleanPkg, cleanLabel)
                }
                editor.putString("app_label_overrides", obj.toString())
            }
            if (!pinProtected) {
                parsed.lockedPackages?.let { pkgs ->
                    val arr = JSONArray()
                    pkgs.filter { it.isNotBlank() }.distinct().forEach { arr.put(it.trim()) }
                    editor.putString("locked_apps", arr.toString())
                }
            }
            parsed.uiSoundMode?.let { editor.putString("ui_sound_mode", it.name) }
            parsed.overscanInsetPercent?.let {
                editor.putInt("overscan_inset_pct", it.coerceIn(0, MAX_OVERSCAN_PERCENT))
            }
            parsed.ambientWeatherEffects?.let { editor.putBoolean("ambient_weather_effects", it) }
            if (!pinProtected && parsed.hasBootAutoLaunchPackage) {
                val cleanBoot = sanitizeSingleLine(parsed.bootAutoLaunchPackage, MAX_PACKAGE_OR_SHORTCUT_CHARS)
                if (cleanBoot.isEmpty()) editor.remove("boot_auto_launch_pkg")
                else editor.putString("boot_auto_launch_pkg", cleanBoot)
            }
            if (parsed.hasLivingRoomNote) {
                val cleanNote = parsed.livingRoomNote?.trim().orEmpty().take(MAX_LIVING_ROOM_NOTE_CHARS)
                if (cleanNote.isEmpty()) editor.remove("living_room_note")
                else editor.putString("living_room_note", cleanNote)
            }
            if (!pinProtected) {
                parsed.customShortcuts?.let {
                    editor.putString("custom_shortcut_tiles_v1", CustomShortcutTile.toJsonArray(it))
                }
            }
            parsed.appFolders?.let {
                editor.putString("app_folders_v1", AppFolder.toJsonArray(it).toString())
            }
            if (!pinProtected) {
                parsed.autoStartOnBoot?.let { editor.putBoolean("auto_start_on_boot_enabled", it) }
                parsed.homeButtonOverride?.let { editor.putBoolean("home_button_override_enabled", it) }
                parsed.remoteShortcuts.forEach { (slot, target) ->
                    val clean = sanitizeSingleLine(target, MAX_PACKAGE_OR_SHORTCUT_CHARS).ifEmpty { SHORTCUT_NONE }
                    editor.putString("remote_shortcut_${slot.name.lowercase(Locale.ROOT)}", clean)
                }
            }

            if (!parsed.profiles.isNullOrEmpty()) {
                val (restoredRaw, targetActiveId) = resolveRestoredProfiles(
                    currentProfiles = currentProfiles,
                    currentActiveProfileId = currentActiveProfileId,
                    importedProfiles = parsed.profiles,
                    importedActiveProfileId = parsed.activeProfileId,
                    pinProtected = pinProtected,
                    sanitizeWallpaper = ::sanitizeImportedWallpaperUri,
                    currentWallpaperUri = currentWallpaperUri
                )
                val safeProfiles = LauncherProfile.enforceProfileCap(restoredRaw)
                if (safeProfiles.isNotEmpty()) {
                    val resolvedActive = targetActiveId?.takeIf { id -> safeProfiles.any { it.id == id } }
                        ?: safeProfiles.first().id
                    val arr = JSONArray()
                    safeProfiles.forEach { arr.put(it.toJson()) }
                    editor.putString("launcher_profiles_v1", arr.toString())
                    editor.putString("active_profile_id", resolvedActive)
                    val activeProfile = safeProfiles.first { it.id == resolvedActive }
                    editor.putString(
                        "glass_config",
                        activeProfile.glassConfig.copy(oneLineMode = activeProfile.oneLineMode).toJson().toString()
                    )
                    editor.putString("pinned_apps", JSONArray(activeProfile.pinnedPackages).toString())
                    editor.putString("hidden_apps", JSONArray(activeProfile.hiddenPackages.toList()).toString())
                    editor.putInt("dock_capacity", activeProfile.dockCapacity)
                }
            }

            editor.apply()

            // Invalidate all in-memory caches after atomic commit
            cachedCategoryOverrides = null
            cachedLabelOverrides = null
            cachedLockedPackages = null
            cachedCustomShortcuts = null
            profilesCorruptOnDisk = false
            cachedProfiles = null

            if (parsed.profiles.isNullOrEmpty()) {
                syncActiveProfileSnapshot()
            }
            loadGlassConfig()
                }
            }
        }
    }

    fun importBackupJson(parentalPinVerified: Boolean = false): Result<GlassConfig> = runCatching {
        val file = getBackupFile()
        require(file.exists() && file.isFile) { "Backup file not found at ${file.absolutePath}" }
        val rawBytes = file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                total += n
                require(total <= MAX_BACKUP_BYTES) { "Backup file is too large to restore safely" }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        importBackupJsonFromString(String(rawBytes, Charsets.UTF_8), parentalPinVerified = parentalPinVerified).getOrThrow()
    }

    // --- All Apps Category Filter ---
    fun loadLastAppCategory(): AppCategory =
        AppCategory.fromName(prefs.getString("last_app_category", AppCategory.ALL.name))

    fun saveLastAppCategory(category: AppCategory) {
        prefs.edit().putString("last_app_category", category.name).apply()
    }

    // --- Programmable Remote Shortcuts (Red / Green / Yellow / Blue) ---
    fun getRemoteShortcut(slot: RemoteShortcutSlot): String {
        val raw = prefs.getString("remote_shortcut_${slot.name.lowercase(Locale.ROOT)}", null)
        return sanitizeSingleLine(raw, MAX_PACKAGE_OR_SHORTCUT_CHARS).takeIf { it.isNotEmpty() }
            ?: defaultShortcutFor(slot)
    }

    fun setRemoteShortcut(slot: RemoteShortcutSlot, target: String) {
        val clean = sanitizeSingleLine(target, MAX_PACKAGE_OR_SHORTCUT_CHARS).ifEmpty { SHORTCUT_NONE }
        prefs.edit().putString("remote_shortcut_${slot.name.lowercase(Locale.ROOT)}", clean).apply()
    }

    fun saveRemoteShortcut(slot: RemoteShortcutSlot, target: String) = setRemoteShortcut(slot, target)

    fun resetRemoteShortcuts() {
        val editor = prefs.edit()
        RemoteShortcutSlot.entries.forEach { slot ->
            editor.remove("remote_shortcut_${slot.name.lowercase(Locale.ROOT)}")
        }
        editor.apply()
    }

    fun getRemoteShortcuts(): Map<RemoteShortcutSlot, String> =
        RemoteShortcutSlot.entries.associateWith { getRemoteShortcut(it) }

    // --- GitHub Release OTA Update Cache ---
    fun getUpdateLastCheckTs(): Long = prefs.getLong("update_last_check_ts", 0L)

    fun saveUpdateLastCheckTs(tsMs: Long) {
        prefs.edit().putLong("update_last_check_ts", tsMs).apply()
    }

    fun getCachedUpdateRelease(): AppReleaseInfo? {
        val raw = prefs.getString("update_cached_release", null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val tag = if (obj.isNull("tagName")) "" else obj.optString("tagName", "").trim()
            val ver = if (obj.isNull("versionName")) "" else obj.optString("versionName", "").trim()
            val notes = if (obj.isNull("releaseNotes")) "" else obj.optString("releaseNotes", "")
            val url = if (obj.isNull("apkDownloadUrl")) "" else obj.optString("apkDownloadUrl", "").trim()
            val size = obj.optLong("apkSizeBytes", 0L)
            val sha = if (obj.isNull("sha256Hex")) null else obj.optString("sha256Hex", "").trim().ifEmpty { null }
            val shaUrl = if (obj.isNull("sha256AssetUrl")) null else obj.optString("sha256AssetUrl", "").trim().ifEmpty { null }
            if (tag.isNotEmpty() && ver.isNotEmpty() && url.isNotEmpty()) {
                AppReleaseInfo(tag, ver, notes, url, size, sha, shaUrl)
            } else {
                null
            }
        }.getOrNull()
    }

    fun saveCachedUpdateRelease(info: AppReleaseInfo?) {
        if (info == null) {
            prefs.edit().remove("update_cached_release").apply()
            return
        }
        val obj = JSONObject().apply {
            put("tagName", info.tagName)
            put("versionName", info.versionName)
            put("releaseNotes", info.releaseNotes)
            put("apkDownloadUrl", info.apkDownloadUrl)
            put("apkSizeBytes", info.apkSizeBytes)
            info.sha256Hex?.let { put("sha256Hex", it) }
            info.sha256AssetUrl?.let { put("sha256AssetUrl", it) }
        }
        prefs.edit().putString("update_cached_release", obj.toString()).apply()
    }

    data class BackupSnapshot(
        val glass: GlassConfig,
        val pinned: List<String>,
        val hidden: Set<String>,
        val sortMode: SortMode,
        val showHidden: Boolean,
        val idleDim: Boolean,
        val slideshow: Boolean,
        val force50Hz: Boolean = false,
        val reduceMotion: Boolean = false,
        val useFahrenheit: Boolean = false,
        val dockCapacity: Int = DEFAULT_DOCK_CAPACITY,
        val manualCity: String? = null,
        val manualCoordinates: Pair<Double, Double>? = null,
        val lastAppCategory: AppCategory = AppCategory.ALL,
        val appCategoryOverrides: Map<String, AppCategory> = emptyMap(),
        val appLabelOverrides: Map<String, String> = emptyMap(),
        val remoteShortcuts: Map<RemoteShortcutSlot, String> = RemoteShortcutSlot.entries.associateWith { defaultShortcutFor(it) },
        val profiles: List<LauncherProfile> = emptyList(),
        val activeProfileId: String? = null,
        val lockedPackages: Set<String> = emptySet(),
        val uiSoundMode: UiSoundMode = UiSoundMode.SYSTEM,
        val overscanInsetPercent: Int = 0,
        val ambientWeatherEffects: Boolean = true,
        val bootAutoLaunchPackage: String? = null,
        val livingRoomNote: String = "",
        val customShortcuts: List<CustomShortcutTile> = emptyList(),
        val appFolders: List<AppFolder> = emptyList(),
        val autoStartOnBoot: Boolean = false,
        val homeButtonOverride: Boolean = false
    )

    data class ParsedBackup(
        val glass: GlassConfig,
        val pinned: List<String>?,
        val hidden: Set<String>?,
        val sortMode: SortMode?,
        val showHidden: Boolean?,
        val idleDim: Boolean?,
        val slideshow: Boolean?,
        val force50Hz: Boolean?,
        val reduceMotion: Boolean?,
        val useFahrenheit: Boolean?,
        val dockCapacity: Int?,
        val hasManualCity: Boolean,
        val manualCity: String?,
        val hasManualCoordinates: Boolean,
        val manualCoordinates: Pair<Double, Double>?,
        val lastAppCategory: AppCategory?,
        val appCategoryOverrides: Map<String, AppCategory>?,
        val appLabelOverrides: Map<String, String>?,
        val remoteShortcuts: Map<RemoteShortcutSlot, String>,
        val profiles: List<LauncherProfile>?,
        val activeProfileId: String?,
        val lockedPackages: Set<String>?,
        val uiSoundMode: UiSoundMode? = null,
        val overscanInsetPercent: Int? = null,
        val ambientWeatherEffects: Boolean? = null,
        val hasBootAutoLaunchPackage: Boolean = false,
        val bootAutoLaunchPackage: String? = null,
        val hasLivingRoomNote: Boolean = false,
        val livingRoomNote: String? = null,
        val customShortcuts: List<CustomShortcutTile>? = null,
        val appFolders: List<AppFolder>? = null,
        val autoStartOnBoot: Boolean? = null,
        val homeButtonOverride: Boolean? = null
    )

    companion object {
        private val prefsWriteLock = Any()
        private val shortcutsLock = Any()
        private val profileLock = Any()
        private val backupExportLock = Any()

        @Volatile private var cachedCategoryOverrides: Map<String, AppCategory>? = null
        @Volatile private var cachedLabelOverrides: Map<String, String>? = null
        @Volatile private var cachedLockedPackages: Set<String>? = null
        @Volatile private var cachedCustomShortcuts: List<CustomShortcutTile>? = null
        @Volatile private var cachedProfiles: List<LauncherProfile>? = null
        @Volatile private var profilesCorruptOnDisk: Boolean = false
        @Volatile private var cachedBootCount: Int? = null
        @Volatile private var cachedBootId: String? = null
        private val pinLock = Any()
        @Volatile
        private var syncingProfile = false
        private const val MAX_BACKUP_BYTES = 256L * 1024L
        private const val PIN_SALT = "auratv_pin_v1:"
        private const val PIN_V2_PREFIX = "v2:"
        private const val PIN_PBKDF2_ITERATIONS = 100_000
        private const val PIN_PBKDF2_KEY_BITS = 256
        private val pinRandom = SecureRandom()
        const val MAX_OVERSCAN_PERCENT = 8
        const val MAX_LIVING_ROOM_NOTE_CHARS = 120
        internal const val MAX_CITY_CHARS = 80
        internal const val MAX_PACKAGE_OR_SHORTCUT_CHARS = 128

        internal fun sanitizeSingleLine(raw: String?, maxLen: Int): String {
            if (raw.isNullOrEmpty()) return ""
            val cleaned = buildString(minOf(raw.length, maxLen)) {
                for (ch in raw) {
                    if (!ch.isISOControl()) append(ch)
                }
            }.trim()
            return if (cleaned.length <= maxLen) cleaned else cleaned.substring(0, maxLen).trim()
        }

        fun computePinLockoutDurationMs(failedAttempts: Int): Long = when {
            failedAttempts < 5 -> 0L
            failedAttempts == 5 -> 60_000L
            failedAttempts == 6 -> 120_000L
            else -> 300_000L
        }

        const val DEFAULT_DOCK_CAPACITY = 12
        val DOCK_CAPACITY_OPTIONS = listOf(6, 12, 18)

        const val SHORTCUT_NONE = "none"
        const val SHORTCUT_GLASS_LAB = "action:glass_lab"
        const val SHORTCUT_ALL_APPS = "action:all_apps"
        const val SHORTCUT_SEARCH = "action:search"
        const val SHORTCUT_ZEN_MODE = "action:zen_mode"
        const val SHORTCUT_IDLE_NOW = "action:idle_now"
        const val SHORTCUT_QUICK_CONTROLS = "action:quick_controls"
        const val SHORTCUT_BLUETOOTH = "action:bluetooth"

        fun defaultShortcutFor(slot: RemoteShortcutSlot): String = when (slot) {
            RemoteShortcutSlot.RED -> SHORTCUT_SEARCH
            RemoteShortcutSlot.GREEN -> SHORTCUT_ZEN_MODE
            RemoteShortcutSlot.YELLOW -> SHORTCUT_ALL_APPS
            RemoteShortcutSlot.BLUE -> SHORTCUT_GLASS_LAB
        }

        /**
         * Pure helper computing horizontal & vertical safe-area inset pixels for any TV resolution
         * (720p, 1080p, 4K) given an overscan percentage clamped to 0..8%.
         */
        fun computeOverscanPx(screenWidthPx: Int, screenHeightPx: Int, insetPercent: Int): Pair<Int, Int> {
            val clamped = insetPercent.coerceIn(0, MAX_OVERSCAN_PERCENT)
            if (clamped == 0 || screenWidthPx <= 0 || screenHeightPx <= 0) return 0 to 0
            val padX = ((screenWidthPx * clamped) / 100f).toInt().coerceAtLeast(0)
            val padY = ((screenHeightPx * clamped) / 100f).toInt().coerceAtLeast(0)
            return padX to padY
        }

        /**
         * Pure helper deciding whether the post-update What's New card should be shown once.
         */
        fun shouldShowWhatsNew(
            lastSeenVersionCode: Int,
            currentVersionCode: Int,
            onboardingCompleted: Boolean
        ): Boolean {
            return onboardingCompleted && currentVersionCode > lastSeenVersionCode && currentVersionCode > 0
        }

        fun hashPin(pin: String): String {
            val salt = ByteArray(16)
            pinRandom.nextBytes(salt)
            val derived = derivePbkdf2(pin, salt)
            val saltHex = salt.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            val hashHex = derived.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            return "$PIN_V2_PREFIX$saltHex:$hashHex"
        }

        private fun hashPinLegacyV1(pin: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest((PIN_SALT + pin).toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        }

        private fun derivePbkdf2(pin: String, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(pin.toCharArray(), salt, PIN_PBKDF2_ITERATIONS, PIN_PBKDF2_KEY_BITS)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } catch (_: NoSuchAlgorithmException) {
                // Android API 24-25 does not ship PBKDF2WithHmacSHA256 in SecretKeyFactory;
                // fall back to RFC 2898 PBKDF2-HMAC-SHA256 using Mac("HmacSHA256") (API 1+).
                val pwBytes = pin.toByteArray(Charsets.UTF_8)
                try {
                    derivePbkdf2HmacSha256Fallback(
                        password = pwBytes,
                        salt = salt,
                        iterations = PIN_PBKDF2_ITERATIONS,
                        keyBytes = PIN_PBKDF2_KEY_BITS / 8
                    )
                } finally {
                    pwBytes.fill(0)
                }
            } finally {
                spec.clearPassword()
            }
        }

        internal fun derivePbkdf2HmacSha256Fallback(
            password: ByteArray,
            salt: ByteArray,
            iterations: Int,
            keyBytes: Int
        ): ByteArray {
            require(iterations > 0) { "PBKDF2 iterations must be positive" }
            require(keyBytes > 0) { "PBKDF2 key length must be positive" }
            val mac = Mac.getInstance("HmacSHA256")
            // SecretKeySpec rejects an empty byte array; a single 0x00 byte produces the exact
            // same HMAC-SHA256 key block (zero-padded to 64 bytes) as an empty key.
            val hmacKey = if (password.isEmpty()) ByteArray(1) else password
            mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
            val hLen = mac.macLength
            val blockCount = (keyBytes + hLen - 1) / hLen
            val out = ByteArray(keyBytes)
            val intBlock = ByteArray(4)
            var outOffset = 0
            for (blockIndex in 1..blockCount) {
                intBlock[0] = (blockIndex ushr 24).toByte()
                intBlock[1] = (blockIndex ushr 16).toByte()
                intBlock[2] = (blockIndex ushr 8).toByte()
                intBlock[3] = blockIndex.toByte()
                mac.update(salt)
                var u = mac.doFinal(intBlock)
                val t = u.copyOf()
                for (iter in 2..iterations) {
                    u = mac.doFinal(u)
                    for (j in t.indices) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }
                val copyLen = minOf(hLen, keyBytes - outOffset)
                System.arraycopy(t, 0, out, outOffset, copyLen)
                outOffset += copyLen
            }
            return out
        }

        internal fun resolveRestoredProfiles(
            currentProfiles: List<LauncherProfile>,
            currentActiveProfileId: String,
            importedProfiles: List<LauncherProfile>,
            importedActiveProfileId: String?,
            pinProtected: Boolean,
            sanitizeWallpaper: (String?) -> String? = { it },
            currentWallpaperUri: String? = null
        ): Pair<List<LauncherProfile>, String?> {
            val existingById = currentProfiles.associateBy { it.id }
            val activeExisting = existingById[currentActiveProfileId]
            val wasKidsSafeActive = activeExisting?.isKidsSafe == true
            val sanitizedProfiles = importedProfiles.map { profile ->
                val existing = existingById[profile.id]
                val importedProfileUri = profile.glassConfig.customWallpaperUri
                val resolvedProfileUri = if (importedProfileUri.isNullOrBlank()) {
                    null
                } else {
                    sanitizeWallpaper(importedProfileUri)
                        ?: existing?.glassConfig?.customWallpaperUri
                        ?: currentWallpaperUri
                }
                val safeProfileGlass = profile.glassConfig.copy(
                    customWallpaperUri = resolvedProfileUri
                )
                val protectKidsProfile = pinProtected && existing?.isKidsSafe == true
                profile.copy(
                    glassConfig = safeProfileGlass,
                    pinnedPackages = if (protectKidsProfile) existing?.pinnedPackages ?: profile.pinnedPackages else profile.pinnedPackages,
                    hiddenPackages = if (protectKidsProfile) existing?.hiddenPackages ?: profile.hiddenPackages else profile.hiddenPackages,
                    isKidsSafe = if (protectKidsProfile) true else profile.isKidsSafe
                )
            }.toMutableList()
            if (pinProtected) {
                // Retain any existing Kids-Safe profiles omitted from the backup so inactive
                // Kids-Safe profiles cannot be silently deleted without Parental PIN verification.
                val presentIds = sanitizedProfiles.map { it.id }.toMutableSet()
                val missingKidsProfiles = currentProfiles.filter { it.isKidsSafe && it.id !in presentIds }
                if (missingKidsProfiles.isNotEmpty()) {
                    sanitizedProfiles.addAll(0, missingKidsProfiles)
                }
            }
            if (pinProtected && wasKidsSafeActive && activeExisting != null) {
                if (sanitizedProfiles.none { it.id == currentActiveProfileId }) {
                    sanitizedProfiles.add(0, activeExisting)
                }
                return sanitizedProfiles to currentActiveProfileId
            }
            if (pinProtected && !wasKidsSafeActive) {
                val targetActive = sanitizedProfiles.firstOrNull { it.id == importedActiveProfileId && !it.isKidsSafe }
                    ?: activeExisting?.takeIf { !it.isKidsSafe }
                    ?: sanitizedProfiles.firstOrNull { !it.isKidsSafe }
                if (targetActive != null) {
                    val idx = sanitizedProfiles.indexOfFirst { it.id == targetActive.id }
                    if (idx < 0) {
                        sanitizedProfiles.add(0, targetActive)
                    } else if (idx >= LauncherProfile.MAX_PROFILES) {
                        sanitizedProfiles.removeAt(idx)
                        sanitizedProfiles.add(0, targetActive)
                    }
                    return sanitizedProfiles to targetActive.id
                }
            }
            return sanitizedProfiles to importedActiveProfileId
        }

        private fun hexToBytesOrNull(hex: String): ByteArray? {
            if (hex.length % 2 != 0 || hex.isEmpty()) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
                val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        fun verifyPinHashConstantTime(candidate: String, savedHash: String?): Boolean {
            val expected = savedHash?.takeIf { it.isNotBlank() } ?: return true
            val cleanCandidate = candidate.trim()
            if (expected.startsWith(PIN_V2_PREFIX)) {
                val parts = expected.removePrefix(PIN_V2_PREFIX).split(':')
                if (parts.size != 2) return false
                val salt = hexToBytesOrNull(parts[0]) ?: return false
                val expectedBytes = hexToBytesOrNull(parts[1]) ?: return false
                val actualBytes = derivePbkdf2(cleanCandidate, salt)
                return MessageDigest.isEqual(actualBytes, expectedBytes)
            }
            val actual = hashPinLegacyV1(cleanCandidate)
            return MessageDigest.isEqual(
                actual.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
        }

        fun serializeBackup(snapshot: BackupSnapshot, appVersionCode: Int = BuildConfig.VERSION_CODE): JSONObject = JSONObject().apply {
            put("schemaVersion", BackupMigration.CURRENT_SCHEMA_VERSION)
            put("version", 6)
            put("appVersionCode", appVersionCode)
            put("glass", snapshot.glass.toJson())
            put("pinned", JSONArray(snapshot.pinned))
            put("hidden", JSONArray(snapshot.hidden.toList()))
            put("sortMode", snapshot.sortMode.name)
            put("showHidden", snapshot.showHidden)
            put("idleDim", snapshot.idleDim)
            put("slideshow", snapshot.slideshow)
            put("force50Hz", snapshot.force50Hz)
            put("reduceMotion", snapshot.reduceMotion)
            put("useFahrenheit", snapshot.useFahrenheit)
            put("dockCapacity", if (snapshot.dockCapacity in DOCK_CAPACITY_OPTIONS) snapshot.dockCapacity else DEFAULT_DOCK_CAPACITY)
            put("lastAppCategory", snapshot.lastAppCategory.name)
            put("uiSoundMode", snapshot.uiSoundMode.name)
            put("overscanInsetPercent", snapshot.overscanInsetPercent.coerceIn(0, MAX_OVERSCAN_PERCENT))
            put("ambientWeatherEffects", snapshot.ambientWeatherEffects)
            put("bootAutoLaunchPackage", snapshot.bootAutoLaunchPackage?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            put("livingRoomNote", snapshot.livingRoomNote.take(MAX_LIVING_ROOM_NOTE_CHARS))
            put("appCategoryOverrides", JSONObject().apply {
                snapshot.appCategoryOverrides.forEach { (pkg, cat) ->
                    if (pkg.isNotBlank() && cat != AppCategory.ALL) put(pkg.trim(), cat.name)
                }
            })
            put("appLabelOverrides", JSONObject().apply {
                snapshot.appLabelOverrides.forEach { (pkg, label) ->
                    if (pkg.isNotBlank() && label.isNotBlank()) put(pkg.trim(), label.trim().take(32))
                }
            })
            put("manualCity", snapshot.manualCity?.takeIf { it.isNotBlank() } ?: JSONObject.NULL)
            val validCoords = snapshot.manualCoordinates?.takeIf { (lat, lon) ->
                lat in -90.0..90.0 && lon in -180.0..180.0
            }
            if (validCoords != null) {
                put("manualCoordinates", JSONObject().apply {
                    put("lat", validCoords.first)
                    put("lon", validCoords.second)
                })
            } else {
                put("manualCoordinates", JSONObject.NULL)
            }
            put("remoteShortcuts", JSONObject().apply {
                RemoteShortcutSlot.entries.forEach { slot ->
                    put(slot.name, snapshot.remoteShortcuts[slot] ?: defaultShortcutFor(slot))
                }
            })
            if (snapshot.profiles.isNotEmpty()) {
                put("profiles", JSONArray().apply {
                    LauncherProfile.enforceProfileCap(snapshot.profiles).forEach { put(it.toJson()) }
                })
                snapshot.activeProfileId?.takeIf { it.isNotBlank() }?.let { put("activeProfileId", it) }
            }
            put("lockedPackages", JSONArray(snapshot.lockedPackages.toList()))
            put("customShortcuts", JSONArray(CustomShortcutTile.toJsonArray(snapshot.customShortcuts)))
            put("appFolders", AppFolder.toJsonArray(snapshot.appFolders))
            put("autoStartOnBoot", snapshot.autoStartOnBoot)
            put("homeButtonOverride", snapshot.homeButtonOverride)
        }

        fun deserializeBackup(rawRoot: JSONObject): ParsedBackup {
            val root = BackupMigration.migrateToLatest(rawRoot)
            return deserializeMigratedBackup(root)
        }

        internal fun deserializeMigratedBackup(root: JSONObject): ParsedBackup {
            val glassObj = root.optJSONObject("glass")
                ?: throw IllegalArgumentException("Invalid backup file: missing glass config")
            val glass = GlassConfig.fromJson(glassObj)

            val maxEntries = 500
            val pinned = root.optJSONArray("pinned")?.let { arr ->
                (0 until minOf(arr.length(), maxEntries)).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i, "").trim().take(128).takeIf { it.isNotBlank() }
                }
            }
            val hidden = root.optJSONArray("hidden")?.let { arr ->
                (0 until minOf(arr.length(), maxEntries)).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i, "").trim().take(128).takeIf { it.isNotBlank() }
                }.toSet()
            }
            val sortMode = if (root.has("sortMode") && !root.isNull("sortMode")) {
                SortMode.fromName(root.optString("sortMode", ""))
            } else null
            val showHidden = if (root.has("showHidden") && !root.isNull("showHidden")) root.optBoolean("showHidden", false) else null
            val idleDim = if (root.has("idleDim") && !root.isNull("idleDim")) root.optBoolean("idleDim", true) else null
            val slideshow = if (root.has("slideshow") && !root.isNull("slideshow")) root.optBoolean("slideshow", false) else null
            val force50Hz = if (root.has("force50Hz") && !root.isNull("force50Hz")) root.optBoolean("force50Hz", false) else null
            val reduceMotion = if (root.has("reduceMotion") && !root.isNull("reduceMotion")) root.optBoolean("reduceMotion", false) else null
            val useFahrenheit = if (root.has("useFahrenheit") && !root.isNull("useFahrenheit")) root.optBoolean("useFahrenheit", false) else null
            val dockCapacity = if (root.has("dockCapacity") && !root.isNull("dockCapacity")) {
                val raw = root.optInt("dockCapacity", DEFAULT_DOCK_CAPACITY)
                if (raw in DOCK_CAPACITY_OPTIONS) raw else DEFAULT_DOCK_CAPACITY
            } else null

            val hasManualCity = root.has("manualCity")
            val manualCity = if (hasManualCity && !root.isNull("manualCity")) {
                sanitizeSingleLine(root.optString("manualCity", ""), MAX_CITY_CHARS).ifEmpty { null }
            } else null

            val hasManualCoords = root.has("manualCoordinates")
            val manualCoords = if (hasManualCoords && !root.isNull("manualCoordinates")) {
                root.optJSONObject("manualCoordinates")?.let { cObj ->
                    val lat = cObj.optDouble("lat", Double.NaN)
                    val lon = cObj.optDouble("lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        lat to lon
                    } else null
                }
            } else null

            val lastAppCategory = if (root.has("lastAppCategory") && !root.isNull("lastAppCategory")) {
                AppCategory.fromName(root.optString("lastAppCategory", ""))
            } else null

            val appCategoryOverrides = root.optJSONObject("appCategoryOverrides")?.let { obj ->
                val map = LinkedHashMap<String, AppCategory>()
                val keys = obj.keys()
                while (keys.hasNext() && map.size < maxEntries) {
                    val rawKey = keys.next()
                    val pkg = rawKey.trim().take(128)
                    if (pkg.isEmpty() || obj.isNull(rawKey)) continue
                    val cat = AppCategory.fromName(obj.optString(rawKey))
                    if (cat != AppCategory.ALL) map[pkg] = cat
                }
                map
            }

            val appLabelOverrides = root.optJSONObject("appLabelOverrides")?.let { obj ->
                val map = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext() && map.size < maxEntries) {
                    val rawKey = keys.next()
                    val pkg = rawKey.trim().take(128)
                    if (pkg.isEmpty() || obj.isNull(rawKey)) continue
                    val label = obj.optString(rawKey, "").trim().take(32)
                    if (label.isNotEmpty()) map[pkg] = label
                }
                map
            }

            val shortcuts = LinkedHashMap<RemoteShortcutSlot, String>()
            root.optJSONObject("remoteShortcuts")?.let { scObj ->
                RemoteShortcutSlot.entries.forEach { slot ->
                    if (scObj.has(slot.name) && !scObj.isNull(slot.name)) {
                        shortcuts[slot] = sanitizeSingleLine(
                            scObj.optString(slot.name, defaultShortcutFor(slot)),
                            MAX_PACKAGE_OR_SHORTCUT_CHARS
                        ).ifEmpty { SHORTCUT_NONE }
                    }
                }
            }

            val profiles = root.optJSONArray("profiles")?.let { arr ->
                val parsed = (0 until arr.length()).mapNotNull { i ->
                    LauncherProfile.fromJson(arr.optJSONObject(i))
                }
                LauncherProfile.enforceProfileCap(parsed).takeIf { it.isNotEmpty() }
            }
            val activeProfileId = if (root.has("activeProfileId") && !root.isNull("activeProfileId")) {
                root.optString("activeProfileId", "").trim().ifEmpty { null }
            } else null

            val lockedPackages = root.optJSONArray("lockedPackages")?.let { arr ->
                (0 until minOf(arr.length(), maxEntries)).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i, "").trim().take(128).takeIf { it.isNotEmpty() }
                }.toSet()
            }

            val uiSoundMode = if (root.has("uiSoundMode") && !root.isNull("uiSoundMode")) {
                UiSoundMode.fromName(root.optString("uiSoundMode", ""))
            } else null

            val overscanInsetPercent = if (root.has("overscanInsetPercent") && !root.isNull("overscanInsetPercent")) {
                root.optInt("overscanInsetPercent", 0).coerceIn(0, MAX_OVERSCAN_PERCENT)
            } else null

            val ambientWeatherEffects = if (root.has("ambientWeatherEffects") && !root.isNull("ambientWeatherEffects")) {
                root.optBoolean("ambientWeatherEffects", true)
            } else null

            val hasBootAutoLaunchPackage = root.has("bootAutoLaunchPackage")
            val bootAutoLaunchPackage = if (hasBootAutoLaunchPackage && !root.isNull("bootAutoLaunchPackage")) {
                sanitizeSingleLine(root.optString("bootAutoLaunchPackage", ""), MAX_PACKAGE_OR_SHORTCUT_CHARS)
                    .ifEmpty { null }
            } else null

            val hasLivingRoomNote = root.has("livingRoomNote")
            val livingRoomNote = if (hasLivingRoomNote && !root.isNull("livingRoomNote")) {
                root.optString("livingRoomNote", "").trim().take(MAX_LIVING_ROOM_NOTE_CHARS)
            } else null

            val customShortcuts = root.optJSONArray("customShortcuts")?.let { arr ->
                CustomShortcutTile.fromJsonArray(arr.toString())
            }

            val appFolders = root.optJSONArray("appFolders")?.let { arr ->
                AppFolder.fromJsonArray(arr)
            }

            val autoStartOnBoot = if (root.has("autoStartOnBoot") && !root.isNull("autoStartOnBoot")) {
                root.optBoolean("autoStartOnBoot", false)
            } else null

            val homeButtonOverride = if (root.has("homeButtonOverride") && !root.isNull("homeButtonOverride")) {
                root.optBoolean("homeButtonOverride", false)
            } else null

            return ParsedBackup(
                glass = glass,
                pinned = pinned,
                hidden = hidden,
                sortMode = sortMode,
                showHidden = showHidden,
                idleDim = idleDim,
                slideshow = slideshow,
                force50Hz = force50Hz,
                reduceMotion = reduceMotion,
                useFahrenheit = useFahrenheit,
                dockCapacity = dockCapacity,
                hasManualCity = hasManualCity,
                manualCity = manualCity,
                hasManualCoordinates = hasManualCoords,
                manualCoordinates = manualCoords,
                lastAppCategory = lastAppCategory,
                appCategoryOverrides = appCategoryOverrides,
                appLabelOverrides = appLabelOverrides,
                remoteShortcuts = shortcuts,
                profiles = profiles,
                activeProfileId = activeProfileId,
                lockedPackages = lockedPackages,
                uiSoundMode = uiSoundMode,
                overscanInsetPercent = overscanInsetPercent,
                ambientWeatherEffects = ambientWeatherEffects,
                hasBootAutoLaunchPackage = hasBootAutoLaunchPackage,
                bootAutoLaunchPackage = bootAutoLaunchPackage,
                hasLivingRoomNote = hasLivingRoomNote,
                livingRoomNote = livingRoomNote,
                customShortcuts = customShortcuts,
                appFolders = appFolders,
                autoStartOnBoot = autoStartOnBoot,
                homeButtonOverride = homeButtonOverride
            )
        }
    }
}
