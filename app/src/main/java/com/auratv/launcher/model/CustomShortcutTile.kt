package com.auratv.launcher.model

import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * User-created 1-click 16:9 glass tile pinned to Dock or All Apps for deep links
 * (YouTube channels/playlists, Live streams, Kodi/Stremio URIs, Web dashboards).
 */
data class CustomShortcutTile(
    val id: String = "sc_${UUID.randomUUID().toString().take(8)}",
    val label: String,
    val uri: String,
    val targetPackage: String? = null,
    val accentHex: String? = null,
    val iconGlyph: String = "★"
) {
    val syntheticPackageName: String
        get() = "$PACKAGE_PREFIX$id"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("uri", uri)
        put("targetPackage", targetPackage ?: JSONObject.NULL)
        put("accentHex", accentHex ?: JSONObject.NULL)
        put("iconGlyph", iconGlyph)
    }

    fun toAppItem(): AppItem {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri.trim())).apply {
            targetPackage?.trim()?.takeIf { it.isNotEmpty() }?.let { setPackage(it) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return AppItem(
            packageName = syntheticPackageName,
            label = label,
            isTvApp = true,
            hasBanner = false,
            launchIntent = intent,
            category = AppCategory.STREAMING
        )
    }

    companion object {
        const val PACKAGE_PREFIX = "auratv.shortcut."
        const val MAX_SHORTCUTS = 24
        const val MAX_CUSTOM_TILES = MAX_SHORTCUTS

        private val BLOCKED_SCHEMES = setOf(
            "file", "javascript", "data", "content", "vbscript", "about", "blob", "wol",
            "intent", "android-app", "package", "tel", "sms", "smsto", "mailto", "market"
        )
        private val ALLOWED_OPEN_SCHEMES = setOf(
            "https", "http", "vnd.youtube", "stremio", "kodi", "plex"
        )
        private val SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]{0,31}):(.*)$")
        private val HEX_COLOR_REGEX = Regex("^#?[0-9a-fA-F]{6}$")
        private val SAFE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,48}$")
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

        fun isValidId(raw: String?): Boolean {
            val trimmed = raw?.trim().orEmpty()
            return SAFE_ID_REGEX.matches(trimmed)
        }

        fun sanitizeGlyph(raw: String?, fallback: String = "★"): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return fallback
            var capped = trimmed.take(2)
            if (capped.isNotEmpty() && Character.isHighSurrogate(capped.last())) {
                capped = capped.dropLast(1)
            }
            return capped.ifEmpty { fallback }
        }

        fun isShortcutPackage(packageName: String?): Boolean =
            packageName?.startsWith(PACKAGE_PREFIX) == true

        fun shortcutIdFromPackage(packageName: String?): String? =
            packageName?.takeIf { it.startsWith(PACKAGE_PREFIX) }
                ?.removePrefix(PACKAGE_PREFIX)
                ?.takeIf { it.isNotBlank() }

        /**
         * Strictly validates URIs:
         * - Allows https://, http://, vnd.youtube:, stremio:, kodi:, plex:
         * - Allows custom app deep-link schemes ONLY when targetPackage is explicitly provided
         * - Always rejects file://, javascript:, content://, data:, wol://, empty/malformed strings.
         */
        fun isAllowedUri(rawUri: String?, targetPackage: String? = null): Boolean {
            val trimmed = rawUri?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.length > 2048) return false
            if (trimmed.any { it.isISOControl() }) return false
            val match = SCHEME_REGEX.matchEntire(trimmed) ?: return false
            val scheme = match.groupValues[1].lowercase(Locale.ROOT)
            val rest = match.groupValues[2].trim()
            if (rest.isEmpty()) return false
            if (scheme in BLOCKED_SCHEMES) return false
            val trimmedPkg = targetPackage?.trim().orEmpty()
            if (trimmedPkg.isNotEmpty() &&
                (trimmedPkg.length > 128 || !PACKAGE_NAME_REGEX.matches(trimmedPkg))
            ) {
                return false
            }
            if (scheme == "http" || scheme == "https") {
                if (!rest.startsWith("//") || rest.length <= 2) return false
                val hostPart = rest.removePrefix("//").substringBefore('/').substringBefore('?').substringBefore('#')
                return hostPart.isNotBlank() && !hostPart.any { it.isWhitespace() }
            }
            if (scheme in ALLOWED_OPEN_SCHEMES) return true
            return trimmedPkg.isNotEmpty()
        }

        fun normalizeAccentHex(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (!HEX_COLOR_REGEX.matches(trimmed)) return null
            return if (trimmed.startsWith("#")) trimmed.uppercase(Locale.ROOT) else "#${trimmed.uppercase(Locale.ROOT)}"
        }

        fun fromJson(obj: JSONObject?): CustomShortcutTile? {
            if (obj == null) return null
            val id = if (obj.isNull("id")) "" else obj.optString("id", "").trim()
            val label = (if (obj.isNull("label")) "" else obj.optString("label", "")).trim().take(32)
            val uri = if (obj.isNull("uri")) "" else obj.optString("uri", "").trim()
            val targetPkg = if (obj.isNull("targetPackage")) {
                null
            } else {
                obj.optString("targetPackage", "").trim().ifEmpty { null }
            }
            if (!isValidId(id) || label.isEmpty() || !isAllowedUri(uri, targetPkg)) return null
            val accent = if (obj.isNull("accentHex")) null else normalizeAccentHex(obj.optString("accentHex", ""))
            val rawGlyph = if (obj.isNull("iconGlyph")) "" else obj.optString("iconGlyph", "★")
            val glyph = sanitizeGlyph(rawGlyph, "★")
            return CustomShortcutTile(
                id = id,
                label = label,
                uri = uri,
                targetPackage = targetPkg,
                accentHex = accent,
                iconGlyph = glyph
            )
        }

        fun serializeList(list: List<CustomShortcutTile>): JSONArray = JSONArray().apply {
            list.take(MAX_SHORTCUTS).forEach { put(it.toJson()) }
        }

        fun deserializeList(arr: JSONArray?): List<CustomShortcutTile> {
            if (arr == null) return emptyList()
            val seen = LinkedHashMap<String, CustomShortcutTile>()
            for (i in 0 until arr.length()) {
                val parsed = fromJson(arr.optJSONObject(i)) ?: continue
                seen[parsed.id] = parsed
                if (seen.size >= MAX_SHORTCUTS) break
            }
            return seen.values.toList()
        }

        fun toJsonArray(list: List<CustomShortcutTile>): String = serializeList(list).toString()

        fun fromJsonArray(raw: String?): List<CustomShortcutTile> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching { deserializeList(JSONArray(raw)) }.getOrDefault(emptyList())
        }
    }
}
