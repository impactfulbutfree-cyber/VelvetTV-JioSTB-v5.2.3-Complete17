package com.auratv.launcher.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight app folder grouping packages under a user-defined label.
 * Supports Kids-Safe profile filtering so PIN-locked apps are never exposed inside folders.
 */
data class AppFolder(
    val id: String,
    val name: String,
    val packages: List<String> = emptyList()
) {
    /**
     * Returns only packages visible under the active profile/parental rules.
     * In Kids-Safe mode, PIN-locked packages are strictly hidden alongside hiddenPackages.
     */
    fun visiblePackages(
        hiddenPackages: Set<String>,
        lockedPackages: Set<String>,
        isKidsSafe: Boolean
    ): List<String> {
        return packages.filter { pkg ->
            if (pkg in hiddenPackages) return@filter false
            if (isKidsSafe && pkg in lockedPackages) return@filter false
            true
        }
    }

    /**
     * A folder should be hidden when all of its apps are filtered out in Kids-Safe mode.
     */
    fun isVisible(
        hiddenPackages: Set<String>,
        lockedPackages: Set<String>,
        isKidsSafe: Boolean
    ): Boolean {
        if (packages.isEmpty()) return !isKidsSafe
        return visiblePackages(hiddenPackages, lockedPackages, isKidsSafe).isNotEmpty()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("packages", JSONArray().apply {
            packages.distinct().forEach { put(it) }
        })
    }

    companion object {
        const val MAX_FOLDERS = 12

        fun fromJson(obj: JSONObject): AppFolder? {
            val id = if (obj.isNull("id")) "" else obj.optString("id", "").trim().take(64)
            val name = if (obj.isNull("name")) "" else obj.optString("name", "").trim().take(32)
            if (id.isEmpty() || name.isEmpty()) return null
            val arr = obj.optJSONArray("packages")
            val pkgs = buildList {
                if (arr != null) {
                    val cap = minOf(arr.length(), 64)
                    for (i in 0 until cap) {
                        if (arr.isNull(i)) continue
                        val pkg = arr.optString(i, "").trim().take(128)
                        if (pkg.isNotEmpty()) add(pkg)
                    }
                }
            }.distinct()
            return AppFolder(id = id, name = name, packages = pkgs)
        }

        fun toJsonArray(folders: List<AppFolder>): JSONArray = JSONArray().apply {
            folders.take(MAX_FOLDERS).forEach { put(it.toJson()) }
        }

        fun fromJsonArray(arr: JSONArray?): List<AppFolder> {
            if (arr == null) return emptyList()
            val seen = mutableSetOf<String>()
            val result = mutableListOf<AppFolder>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val folder = fromJson(obj) ?: continue
                if (seen.add(folder.id)) {
                    result.add(folder)
                    if (result.size >= MAX_FOLDERS) break
                }
            }
            return result
        }
    }
}
