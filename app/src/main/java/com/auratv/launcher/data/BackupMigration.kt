package com.auratv.launcher.data

import com.auratv.launcher.model.GlassConfig
import org.json.JSONObject

/**
 * Thrown when a backup JSON payload is malformed or targets a newer schema version
 * than this launcher build supports.
 */
class UnsupportedBackupSchemaException(message: String) : IllegalArgumentException(message)

/**
 * Pure, testable backup schema migration layer for AuraTVLauncher Wi-Fi Drop backups.
 *
 * Schema versions:
 *  - v1 (or missing schemaVersion / v5.1.0 legacy backups with `"version": 5` or no schemaVersion):
 *    flat fields without profiles, customShortcuts, appFolders, overscanInsetPercent,
 *    uiSoundMode, or ambientWeatherEffects.
 *  - v2 (v5.1.0+): includes schemaVersion=2, appVersionCode, profiles, activeProfileId,
 *    customShortcuts, appFolders, overscanInsetPercent, uiSoundMode, ambientWeatherEffects,
 *    homeShelfMode, useFahrenheit, livingRoomNote, and glass.highContrastFocus.
 */
object BackupMigration {
    const val CURRENT_SCHEMA_VERSION = 2
    const val MAX_BACKUP_BYTES = 256 * 1024
    const val MAX_JSON_NESTING_DEPTH = 16

    internal fun exceedsMaxNestingDepth(raw: String, maxDepth: Int = MAX_JSON_NESTING_DEPTH): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in 0 until raw.length) {
            val ch = raw[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    if (depth > maxDepth) return true
                }
                '}', ']' -> if (depth > 0) depth--
            }
        }
        return false
    }

    private val RECOGNIZED_KEYS = setOf(
        "schemaVersion", "version", "glass", "glassConfig", "pinned", "dockOrder",
        "favoriteApps", "hidden", "hiddenApps", "watchlist", "manualCity", "weatherCity",
        "profiles", "customShortcuts", "appFolders", "remoteShortcuts",
        "appCategoryOverrides", "appLabelOverrides", "dockCapacity",
        "homeShelfMode", "overscanInsetPercent", "tmdbRegionCode"
    )

    @JvmStatic
    fun migrateToLatest(rawJson: JSONObject): JSONObject {
        val rawVersion = when {
            !rawJson.has("schemaVersion") -> 1
            else -> {
                val parsed = rawJson.optInt("schemaVersion", -1)
                if (parsed <= 0) {
                    throw UnsupportedBackupSchemaException("Invalid backup schemaVersion")
                }
                parsed
            }
        }
        if (rawVersion > CURRENT_SCHEMA_VERSION) {
            throw UnsupportedBackupSchemaException(
                "Backup requires newer launcher (schemaVersion=$rawVersion, supported=$CURRENT_SCHEMA_VERSION)"
            )
        }

        val migrated = JSONObject(rawJson.toString())

        if (rawVersion == 1) {
            upgradeV1ToV2(migrated)
        }

        normalizeV2(migrated)
        migrated.put("schemaVersion", CURRENT_SCHEMA_VERSION)
        return migrated
    }

    @JvmStatic
    fun parseAndMigrate(rawText: String): JSONObject {
        if (rawText.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            throw UnsupportedBackupSchemaException("Backup payload exceeds 256 KB limit")
        }
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            throw UnsupportedBackupSchemaException("Empty backup payload")
        }
        if (exceedsMaxNestingDepth(trimmed)) {
            throw UnsupportedBackupSchemaException("Backup JSON nesting exceeds maximum allowed depth ($MAX_JSON_NESTING_DEPTH)")
        }
        val parsed = try {
            JSONObject(trimmed)
        } catch (e: Exception) {
            throw UnsupportedBackupSchemaException("Corrupt backup JSON: ${e.message}")
        } catch (_: StackOverflowError) {
            throw UnsupportedBackupSchemaException("Backup JSON nesting is too deep")
        }
        if (RECOGNIZED_KEYS.none { parsed.has(it) }) {
            throw UnsupportedBackupSchemaException("Unrecognized backup format")
        }
        return migrateToLatest(parsed)
    }

    private fun upgradeV1ToV2(obj: JSONObject) {
        // Normalize legacy key aliases without clobbering canonical keys or existing device v2 settings
        if (obj.isNull("glass") && !obj.isNull("glassConfig")) {
            obj.optJSONObject("glassConfig")?.let { obj.put("glass", it) }
        }
        if (obj.optJSONObject("glass") == null && RECOGNIZED_KEYS.any { obj.has(it) }) {
            obj.put("glass", GlassConfig().toJson())
        }
        val glassObj = obj.optJSONObject("glass")
        if (glassObj != null && glassObj.isNull("highContrastFocus")) {
            glassObj.put("highContrastFocus", false)
        }
        if (obj.isNull("pinned") && !obj.isNull("dockOrder")) {
            obj.optJSONArray("dockOrder")?.let { obj.put("pinned", it) }
        }
        if (obj.isNull("pinned") && !obj.isNull("favoriteApps")) {
            obj.optJSONArray("favoriteApps")?.let { obj.put("pinned", it) }
        }
        if (obj.isNull("hidden") && !obj.isNull("hiddenApps")) {
            obj.optJSONArray("hiddenApps")?.let { obj.put("hidden", it) }
        }
        if (obj.isNull("manualCity") && !obj.isNull("weatherCity")) {
            val city = obj.optString("weatherCity", "").trim()
            if (city.isNotEmpty()) obj.put("manualCity", city)
        }
    }

    private fun normalizeV2(obj: JSONObject) {
        if (obj.has("overscanInsetPercent") && !obj.isNull("overscanInsetPercent")) {
            obj.put("overscanInsetPercent", obj.optInt("overscanInsetPercent", 0).coerceIn(0, 8))
        }
        if (obj.has("dockCapacity") && !obj.isNull("dockCapacity")) {
            val cap = obj.optInt("dockCapacity", 12)
            val safeCap = when {
                cap <= 6 -> 6
                cap <= 12 -> 12
                else -> 18
            }
            obj.put("dockCapacity", safeCap)
        }
        // Strip legacy removed movie/TMDB keys and never allow backup payloads to inject PIN secrets
        obj.remove("tmdbApiKey")
        obj.remove("tmdb_api_key")
        obj.remove("tmdbRegionCode")
        obj.remove("homeShelfMode")
        obj.remove("watchlist")
        obj.remove("watchlistTitles")
        obj.remove("dynamicBackdrop")
        obj.remove("parentalPinHash")
        obj.remove("parental_pin_hash")
        obj.remove("parentalPinSalt")
    }
}
