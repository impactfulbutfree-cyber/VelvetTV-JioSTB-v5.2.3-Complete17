package com.auratv.launcher.model

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight switchable household profile (max 3 profiles per device).
 * Stores visual GlassConfig, dock pins, hidden apps, dock capacity,
 * Zen mode, and optional Kids-Safe lock flag without duplicating APK assets.
 */
data class LauncherProfile(
    val id: String,
    val name: String,
    val glassConfig: GlassConfig = GlassConfig(),
    val pinnedPackages: List<String> = emptyList(),
    val hiddenPackages: Set<String> = emptySet(),
    val dockCapacity: Int = 12,
    val oneLineMode: Boolean = false,
    val isKidsSafe: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("glassConfig", glassConfig.toJson())
        put("pinnedPackages", JSONArray(pinnedPackages))
        put("hiddenPackages", JSONArray(hiddenPackages.toList()))
        put("dockCapacity", dockCapacity)
        put("oneLineMode", oneLineMode)
        put("isKidsSafe", isKidsSafe)
    }

    companion object {
        const val MAX_PROFILES = 3
        const val DEFAULT_PROFILE_ID = "default"
        const val DEFAULT_PROFILE_NAME = "Default"

        fun fromJson(obj: JSONObject?): LauncherProfile? {
            if (obj == null) return null
            val id = if (obj.isNull("id")) "" else obj.optString("id", "").trim()
            val name = if (obj.isNull("name")) "" else obj.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val glass = GlassConfig.fromJson(obj.optJSONObject("glassConfig"))
            val pinned = obj.optJSONArray("pinnedPackages")?.let { arr ->
                (0 until minOf(arr.length(), 500)).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i, "").trim().take(128).takeIf { it.isNotEmpty() }
                }.distinct()
            } ?: emptyList()
            val hidden = obj.optJSONArray("hiddenPackages")?.let { arr ->
                (0 until minOf(arr.length(), 500)).mapNotNull { i ->
                    if (arr.isNull(i)) null else arr.optString(i, "").trim().take(128).takeIf { it.isNotEmpty() }
                }.toSet()
            } ?: emptySet()
            val rawCap = obj.optInt("dockCapacity", 12)
            val safeCap = if (rawCap in listOf(6, 12, 18)) rawCap else 12
            val oneLine = obj.optBoolean("oneLineMode", glass.oneLineMode)
            val kidsSafe = obj.optBoolean("isKidsSafe", false)
            return LauncherProfile(
                id = id,
                name = name.take(24),
                glassConfig = glass.copy(oneLineMode = oneLine),
                pinnedPackages = pinned,
                hiddenPackages = hidden,
                dockCapacity = safeCap,
                oneLineMode = oneLine,
                isKidsSafe = kidsSafe
            )
        }

        fun enforceProfileCap(profiles: List<LauncherProfile>): List<LauncherProfile> {
            val seen = LinkedHashMap<String, LauncherProfile>()
            for (p in profiles) {
                val cleanId = p.id.trim()
                val cleanName = p.name.trim()
                if (cleanId.isNotEmpty() && cleanName.isNotEmpty() && !seen.containsKey(cleanId)) {
                    seen[cleanId] = p.copy(id = cleanId, name = cleanName.take(24))
                    if (seen.size >= MAX_PROFILES) break
                }
            }
            return seen.values.toList()
        }

        fun requiresPinToSwitchAway(
            activeProfile: LauncherProfile?,
            targetProfileId: String,
            parentalPinEnabled: Boolean
        ): Boolean {
            if (!parentalPinEnabled || activeProfile == null) return false
            return activeProfile.isKidsSafe && activeProfile.id != targetProfileId
        }
    }
}

/**
 * Lightweight cold-start descriptor for top dock apps so the dock hydrates immediately
 * on Frame 0 while PackageManager verification completes on Dispatchers.IO.
 */
data class DockSnapshotItem(
    val packageName: String,
    val label: String,
    val componentName: String? = null,
    val category: AppCategory = AppCategory.TOOLS,
    val isTvApp: Boolean = true,
    val hasBanner: Boolean = false,
    val intentAction: String? = null,
    val intentData: String? = null,
    val targetPackage: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("label", label)
        put("componentName", componentName ?: JSONObject.NULL)
        put("category", category.name)
        put("isTvApp", isTvApp)
        put("hasBanner", hasBanner)
        put("intentAction", intentAction ?: JSONObject.NULL)
        put("intentData", intentData ?: JSONObject.NULL)
        put("targetPackage", targetPackage ?: JSONObject.NULL)
    }

    fun toAppItem(): AppItem {
        val intent = if (!intentAction.isNullOrBlank() && intentAction != Intent.ACTION_MAIN) {
            val uri = intentData?.trim()?.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
            Intent(intentAction, uri).apply {
                targetPackage?.trim()?.takeIf { it.isNotEmpty() }?.let { setPackage(it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(if (isTvApp) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER)
                setPackage(targetPackage?.trim()?.takeIf { it.isNotEmpty() } ?: packageName)
                componentName?.let { ComponentName.unflattenFromString(it) }
                    ?.takeIf { it.packageName == packageName }
                    ?.let { setComponent(it) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return AppItem(
            packageName = packageName,
            label = label,
            isTvApp = isTvApp,
            hasBanner = hasBanner,
            launchIntent = intent,
            category = category
        )
    }

    companion object {
        const val MAX_SNAPSHOT_ITEMS = 18

        fun fromAppItem(item: AppItem): DockSnapshotItem {
            val action = item.launchIntent.action?.trim()?.takeIf { it.isNotEmpty() && it != Intent.ACTION_MAIN }
            val data = item.launchIntent.dataString?.trim()?.takeIf { it.isNotEmpty() }
            val targetPkg = item.launchIntent.`package`?.trim()?.takeIf {
                it.isNotEmpty() && (action != null || it != item.packageName)
            }
            return DockSnapshotItem(
                packageName = item.packageName,
                label = item.label,
                componentName = item.launchIntent.component?.flattenToShortString(),
                category = item.category,
                isTvApp = item.isTvApp,
                hasBanner = item.hasBanner,
                intentAction = action,
                intentData = data,
                targetPackage = targetPkg
            )
        }

        private val VALID_TARGET_PACKAGE_REGEX = Regex("^[a-zA-Z0-9._]{3,128}$")

        fun fromJson(obj: JSONObject?): DockSnapshotItem? {
            if (obj == null) return null
            val pkg = if (obj.isNull("packageName")) "" else obj.optString("packageName", "").trim()
            val label = if (obj.isNull("label")) "" else obj.optString("label", "").trim()
            if (pkg.isEmpty() || label.isEmpty()) return null
            val comp = if (obj.isNull("componentName")) {
                null
            } else {
                obj.optString("componentName", "").trim().ifEmpty { null }
            }
            val intentAction = if (obj.isNull("intentAction")) {
                null
            } else {
                obj.optString("intentAction", "").trim().ifEmpty { null }
            }
            if (intentAction != null && intentAction != Intent.ACTION_MAIN && intentAction != Intent.ACTION_VIEW) {
                return null
            }
            val rawIntentData = if (obj.isNull("intentData")) {
                null
            } else {
                obj.optString("intentData", "").trim().ifEmpty { null }
            }
            val targetPackage = if (obj.isNull("targetPackage")) {
                null
            } else {
                obj.optString("targetPackage", "").trim().ifEmpty { null }
            }
            if (targetPackage != null && !VALID_TARGET_PACKAGE_REGEX.matches(targetPackage)) {
                return null
            }
            val validatedData = if (intentAction == Intent.ACTION_VIEW) {
                if (rawIntentData == null || !CustomShortcutTile.isAllowedUri(rawIntentData, targetPackage)) {
                    return null
                }
                rawIntentData
            } else {
                null
            }
            return DockSnapshotItem(
                packageName = pkg,
                label = label,
                componentName = comp,
                category = AppCategory.fromName(obj.optString("category", AppCategory.TOOLS.name)),
                isTvApp = obj.optBoolean("isTvApp", true),
                hasBanner = obj.optBoolean("hasBanner", false),
                intentAction = intentAction,
                intentData = validatedData,
                targetPackage = targetPackage
            )
        }

        fun serializeList(items: List<DockSnapshotItem>): String {
            val arr = JSONArray()
            items.take(MAX_SNAPSHOT_ITEMS).forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun deserializeList(raw: String?): List<DockSnapshotItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                val out = ArrayList<DockSnapshotItem>(arr.length())
                for (i in 0 until arr.length()) {
                    fromJson(arr.optJSONObject(i))?.let { out.add(it) }
                }
                out.take(MAX_SNAPSHOT_ITEMS)
            }.getOrDefault(emptyList())
        }

        fun reconcileWithInstalled(
            snapshot: List<DockSnapshotItem>,
            installedPackages: Set<String>
        ): List<DockSnapshotItem> {
            if (installedPackages.isEmpty()) return emptyList()
            val seen = HashSet<String>()
            return snapshot.filter { item ->
                val isValid = installedPackages.contains(item.packageName) ||
                    (CustomShortcutTile.isShortcutPackage(item.packageName) &&
                        (item.targetPackage == null || installedPackages.contains(item.targetPackage)))
                isValid && seen.add(item.packageName)
            }
        }
    }
}
