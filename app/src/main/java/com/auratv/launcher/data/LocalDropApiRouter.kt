package com.auratv.launcher.data

import android.os.Handler
import android.os.SystemClock
import com.auratv.launcher.model.AppItem
import com.auratv.launcher.model.CustomShortcutTile
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.Locale
import java.util.UUID

/**
 * Cohesive API route handler extracted from [LocalDropServer] to keep HTTP transport,
 * security validation, and multipart streaming cleanly separated from JSON API endpoints.
 */
internal class LocalDropApiRouter(
    private val apps: List<AppItem>,
    private val appsProvider: (() -> List<AppItem>)?,
    private val store: PrefsStore?,
    private val diagnosticsProvider: (() -> String)?,
    private val onBackupRestored: (() -> Unit)?,
    private val onThemeRestored: (() -> Unit)?,
    private val onShortcutChanged: (() -> Unit)?,
    private val onNoteUpdated: ((String) -> Unit)?,
    private val mainHandler: Handler,
    private val isSessionActive: (Int) -> Boolean,
    private val postStatus: (String, Int) -> Unit,
    private val requirePin: (Socket, OutputStream, Map<String, String>, Int, String) -> Boolean,
    private val sendContinueIfExpected: (Map<String, String>, OutputStream) -> Unit,
    private val readFixedBytes: (InputStream, Int, Socket, Long) -> ByteArray?,
    private val writeResponse: (OutputStream, Int, String, String, ByteArray, List<String>) -> Unit,
    private val clientTimeoutMs: Int
) {
    private val strictDigitsRegex = Regex("^[0-9]+$")
    private val blockedShortcutTargetPackages = setOf(
        "com.auratv.launcher",
        "com.android.settings",
        "com.android.tv.settings"
    )

    private fun parseStrictContentLength(headers: Map<String, String>): Long {
        val raw = headers["content-length"]?.trim() ?: return -1L
        if (!strictDigitsRegex.matches(raw)) return -1L
        return raw.toLongOrNull() ?: -1L
    }
    /**
     * Dispatches non-upload API routes. Returns `true` if any request body bytes were fully consumed
     * (or if no body was expected).
     */
    fun dispatch(
        method: String,
        path: String,
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        activeGen: Int
    ): Boolean {
        return when {
            method == "GET" && path == "/api/backup" -> {
                handleGetBackup(socket, output, headers, activeGen)
                true
            }
            method == "POST" && path == "/api/restore" -> {
                handlePostRestore(socket, input, output, headers, activeGen)
            }
            method == "GET" && path == "/api/theme" -> {
                handleGetTheme(socket, output, headers, activeGen)
                true
            }
            method == "POST" && path == "/api/theme" -> {
                handlePostTheme(socket, input, output, headers, activeGen)
            }
            method == "GET" && path == "/api/diagnostics" -> {
                handleGetDiagnostics(socket, output, headers, activeGen)
                true
            }
            method == "GET" && path == "/api/shortcuts" -> {
                handleGetShortcuts(socket, output, headers, activeGen)
                true
            }
            method == "POST" && path == "/api/shortcuts" -> {
                handlePostShortcut(socket, input, output, headers, activeGen)
            }
            method == "DELETE" && path == "/api/shortcuts" -> {
                handleDeleteShortcut(socket, output, headers, queryParams, activeGen)
                true
            }
            method == "GET" && path == "/api/apps" -> {
                handleGetApps(socket, output, headers, activeGen)
                true
            }
            method == "GET" && path == "/api/note" -> {
                handleGetNote(socket, output, headers, activeGen)
                true
            }
            method == "POST" && path == "/api/note" -> {
                handlePostNote(socket, input, output, headers, activeGen)
            }
            else -> {
                writeResponse(output, 404, "Not Found", "text/plain", "Not Found".toByteArray(), emptyList())
                false
            }
        }
    }

    private fun handleGetApps(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "app list")) return
        val arr = JSONArray()
        val prefs = store
        val activeProfile = prefs?.getActiveProfile()
        val kidsSafe = activeProfile?.isKidsSafe == true
        val blockedPkgs = if (kidsSafe && prefs != null) {
            prefs.loadHidden() + prefs.loadLockedPackages()
        } else {
            emptySet()
        }
        val currentApps = (appsProvider?.invoke() ?: apps)
            .filterNot { kidsSafe && it.packageName in blockedPkgs }
        currentApps.sortedBy { it.label.lowercase(Locale.US) }.forEach { app ->
            arr.put(JSONObject().apply {
                put("packageName", app.packageName)
                put("label", app.label)
            })
        }
        writeResponse(output, 200, "OK", "application/json; charset=utf-8", arr.toString().toByteArray(Charsets.UTF_8), emptyList())
    }

    private fun handleGetBackup(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "backup")) return
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Backup unavailable".toByteArray(), emptyList())
            return
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            writeResponse(
                output,
                403,
                "Forbidden",
                "text/plain",
                "Backup export is locked while Parental PIN or Kids-Safe mode is active".toByteArray(),
                emptyList()
            )
            postStatus("Blocked backup export (Parental PIN / Kids-Safe active)", activeGen)
            return
        }
        val payload = prefs.exportBackupJsonString().toByteArray(Charsets.UTF_8)
        writeResponse(
            output,
            200,
            "OK",
            "application/json; charset=utf-8",
            payload,
            listOf("Content-Disposition: attachment; filename=\"velvettv-backup.json\"")
        )
        postStatus("Exported launcher backup over Wi-Fi", activeGen)
    }

    private fun handlePostRestore(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ): Boolean {
        val rawContentLength = parseStrictContentLength(headers)
        if (rawContentLength <= 0L) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Missing or empty backup payload".toByteArray(), emptyList())
            return false
        }
        if (rawContentLength > LocalDropServer.MAX_BACKUP_BYTES.toLong()) {
            writeResponse(output, 413, "Payload Too Large", "text/plain", "Backup JSON must be <= 256 KB".toByteArray(), emptyList())
            return false
        }
        val contentLength = rawContentLength.toInt()
        if (!requirePin(socket, output, headers, activeGen, "restore")) return false
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Restore unavailable".toByteArray(), emptyList())
            return false
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            val err = "Backup restore over Wi-Fi is blocked while Parental PIN or Kids-Safe mode is active."
            writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            postStatus("Restore blocked: Parental PIN / Kids-Safe active", activeGen)
            return false
        }
        sendContinueIfExpected(headers, output)
        val body = readFixedBytes(input, contentLength, socket, SystemClock.elapsedRealtime() + clientTimeoutMs) ?: run {
            writeResponse(output, 400, "Bad Request", "text/plain", "Incomplete or timed-out backup payload".toByteArray(), emptyList())
            return true
        }
        val rawJson = String(body, Charsets.UTF_8)
        val result = prefs.importBackupJsonFromString(rawJson)
        if (result.isSuccess) {
            writeResponse(output, 200, "OK", "text/plain; charset=utf-8", "Backup restored on TV".toByteArray(), emptyList())
            postStatus("Restored launcher backup over Wi-Fi", activeGen)
            mainHandler.post {
                if (isSessionActive(activeGen)) onBackupRestored?.invoke()
            }
        } else {
            val ex = result.exceptionOrNull()
            val err = ex?.message ?: "Invalid backup schema"
            if (ex is SecurityException) {
                writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            } else {
                writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            }
            postStatus("Restore failed: $err", activeGen)
        }
        return true
    }

    private fun handleGetTheme(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "theme export")) return
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Theme export unavailable".toByteArray(), emptyList())
            return
        }
        val payload = prefs.exportGlassThemeJsonString().toByteArray(Charsets.UTF_8)
        writeResponse(
            output,
            200,
            "OK",
            "application/json; charset=utf-8",
            payload,
            listOf("Content-Disposition: attachment; filename=\"preset.auratheme\"")
        )
        postStatus("Exported .auratheme preset", activeGen)
    }

    private fun handlePostTheme(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ): Boolean {
        val rawContentLength = parseStrictContentLength(headers)
        if (rawContentLength <= 0L) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Missing or empty theme payload".toByteArray(), emptyList())
            return false
        }
        if (rawContentLength > 32L * 1024L) {
            writeResponse(output, 413, "Payload Too Large", "text/plain", "Theme file must be <= 32 KB".toByteArray(), emptyList())
            return false
        }
        val contentLength = rawContentLength.toInt()
        if (!requirePin(socket, output, headers, activeGen, "theme import")) return false
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Theme import unavailable".toByteArray(), emptyList())
            return false
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            val err = "Theme changes over Wi-Fi are blocked while Parental PIN or Kids-Safe mode is active."
            writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            postStatus("Theme import blocked: Parental PIN / Kids-Safe active", activeGen)
            return false
        }
        sendContinueIfExpected(headers, output)
        val body = readFixedBytes(input, contentLength, socket, SystemClock.elapsedRealtime() + clientTimeoutMs) ?: run {
            writeResponse(output, 400, "Bad Request", "text/plain", "Incomplete or timed-out theme payload".toByteArray(), emptyList())
            return true
        }
        val res = prefs.importGlassThemeJsonString(String(body, Charsets.UTF_8))
        if (res.isSuccess) {
            writeResponse(output, 200, "OK", "text/plain; charset=utf-8", "Applied .auratheme preset on TV".toByteArray(), emptyList())
            postStatus("Applied .auratheme preset over Wi-Fi", activeGen)
            mainHandler.post {
                if (isSessionActive(activeGen)) (onThemeRestored ?: onBackupRestored)?.invoke()
            }
        } else {
            val err = res.exceptionOrNull()?.message ?: "Invalid theme file"
            writeResponse(output, 400, "Bad Request", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
        }
        return true
    }

    private fun handleGetDiagnostics(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "diagnostics")) return
        val provider = diagnosticsProvider ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Diagnostics unavailable".toByteArray(), emptyList())
            return
        }
        val jsonStr = runCatching { provider() }.getOrElse {
            writeResponse(output, 500, "Internal Server Error", "text/plain", "Diagnostics failed".toByteArray(), emptyList())
            return
        }
        val json = jsonStr.toByteArray(Charsets.UTF_8)
        writeResponse(
            output,
            200,
            "OK",
            "application/json; charset=utf-8",
            json,
            listOf("Content-Disposition: attachment; filename=\"velvettv-diagnostics.json\"")
        )
        postStatus("Exported anonymized diagnostics report", activeGen)
    }

    private fun handleGetShortcuts(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "shortcuts list")) return
        val prefs = store ?: run {
            writeResponse(output, 200, "OK", "application/json; charset=utf-8", "[]".toByteArray(), emptyList())
            return
        }
        val activeProfile = prefs.getActiveProfile()
        val shortcuts = if (activeProfile.isKidsSafe) {
            val blockedPkgs = prefs.loadHidden() + prefs.loadLockedPackages()
            prefs.loadCustomShortcuts().filterNot { sc ->
                sc.syntheticPackageName in blockedPkgs ||
                    (sc.targetPackage != null && sc.targetPackage in blockedPkgs)
            }
        } else {
            prefs.loadCustomShortcuts()
        }
        val payload = CustomShortcutTile.toJsonArray(shortcuts).toByteArray(Charsets.UTF_8)
        writeResponse(output, 200, "OK", "application/json; charset=utf-8", payload, emptyList())
    }

    private fun handlePostShortcut(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ): Boolean {
        val rawContentLength = parseStrictContentLength(headers)
        if (rawContentLength <= 0L) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Invalid shortcut payload size".toByteArray(), emptyList())
            return false
        }
        if (rawContentLength > 16L * 1024L) {
            writeResponse(output, 413, "Payload Too Large", "text/plain", "Shortcut payload must be <= 16 KB".toByteArray(), emptyList())
            return false
        }
        val contentLength = rawContentLength.toInt()
        if (!requirePin(socket, output, headers, activeGen, "add shortcut")) return false
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Shortcut store unavailable".toByteArray(), emptyList())
            return false
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            val err = "Shortcut changes over Wi-Fi are blocked while Parental PIN or Kids-Safe mode is active."
            writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            postStatus("Shortcut change blocked: Parental PIN / Kids-Safe active", activeGen)
            return false
        }
        sendContinueIfExpected(headers, output)
        val body = readFixedBytes(input, contentLength, socket, SystemClock.elapsedRealtime() + clientTimeoutMs) ?: run {
            writeResponse(output, 400, "Bad Request", "text/plain", "Incomplete or timed-out shortcut body".toByteArray(), emptyList())
            return true
        }
        val rawJson = String(body, Charsets.UTF_8)
        if (BackupMigration.exceedsMaxNestingDepth(rawJson)) {
            writeResponse(
                output,
                400,
                "Bad Request",
                "text/plain",
                "Shortcut JSON exceeds maximum nesting depth".toByteArray(),
                emptyList()
            )
            return true
        }
        val parsed = try {
            val obj = JSONObject(rawJson)
            val rawId = obj.optCleanString("id")
            val id = if (CustomShortcutTile.isValidId(rawId)) {
                rawId
            } else {
                "sc_${UUID.randomUUID().toString().take(8)}"
            }
            val label = obj.optCleanString("label").take(32)
            val uri = obj.optCleanString("uri")
            val targetPkg = obj.optCleanString("targetPackage").ifEmpty { null }
            val accent = CustomShortcutTile.normalizeAccentHex(obj.optCleanString("accentHex"))
            val glyph = CustomShortcutTile.sanitizeGlyph(obj.optCleanString("iconGlyph"), "★")
            if (label.isEmpty() || !CustomShortcutTile.isAllowedUri(uri, targetPkg)) {
                null
            } else if (targetPkg != null) {
                val installedApps = appsProvider?.invoke() ?: apps
                if (targetPkg.lowercase(Locale.ROOT) in blockedShortcutTargetPackages ||
                    installedApps.none { it.packageName == targetPkg }
                ) {
                    null
                } else {
                    CustomShortcutTile(
                        id = id,
                        label = label,
                        uri = uri,
                        targetPackage = targetPkg,
                        accentHex = accent,
                        iconGlyph = glyph
                    )
                }
            } else {
                CustomShortcutTile(
                    id = id,
                    label = label,
                    uri = uri,
                    targetPackage = null,
                    accentHex = accent,
                    iconGlyph = glyph
                )
            }
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            null
        }

        if (parsed == null) {
            writeResponse(
                output,
                400,
                "Bad Request",
                "text/plain",
                "Invalid shortcut label or URI".toByteArray(),
                emptyList()
            )
            return true
        }
        prefs.upsertCustomShortcut(parsed)
        writeResponse(output, 200, "OK", "application/json; charset=utf-8", parsed.toJson().toString().toByteArray(Charsets.UTF_8), emptyList())
        postStatus("Added custom tile: ${parsed.label}", activeGen)
        mainHandler.post {
            if (isSessionActive(activeGen)) onShortcutChanged?.invoke()
        }
        return true
    }

    private fun handleDeleteShortcut(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "delete shortcut")) return
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Shortcut store unavailable".toByteArray(), emptyList())
            return
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            val err = "Shortcut changes over Wi-Fi are blocked while Parental PIN or Kids-Safe mode is active."
            writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            postStatus("Shortcut removal blocked: Parental PIN / Kids-Safe active", activeGen)
            return
        }
        val id = queryParams["id"]?.trim().orEmpty()
        if (id.isEmpty()) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Missing shortcut id".toByteArray(), emptyList())
            return
        }
        prefs.deleteCustomShortcut(id)
        writeResponse(output, 200, "OK", "text/plain; charset=utf-8", "Removed shortcut".toByteArray(), emptyList())
        postStatus("Removed custom shortcut tile", activeGen)
        mainHandler.post {
            if (isSessionActive(activeGen)) onShortcutChanged?.invoke()
        }
    }

    private fun handleGetNote(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ) {
        if (!requirePin(socket, output, headers, activeGen, "note read")) return
        val note = store?.getLivingRoomNote().orEmpty()
        val json = JSONObject().put("note", note).toString().toByteArray(Charsets.UTF_8)
        writeResponse(output, 200, "OK", "application/json; charset=utf-8", json, emptyList())
    }

    private fun handlePostNote(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int
    ): Boolean {
        val rawContentLength = parseStrictContentLength(headers)
        if (rawContentLength <= 0L) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Invalid note size".toByteArray(), emptyList())
            return false
        }
        if (rawContentLength > 4096L) {
            writeResponse(output, 413, "Payload Too Large", "text/plain", "Note payload must be <= 4 KB".toByteArray(), emptyList())
            return false
        }
        val contentLength = rawContentLength.toInt()
        if (!requirePin(socket, output, headers, activeGen, "note update")) return false
        val prefs = store ?: run {
            writeResponse(output, 503, "Service Unavailable", "text/plain", "Note store unavailable".toByteArray(), emptyList())
            return false
        }
        if (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe) {
            val err = "Note updates over Wi-Fi are blocked while Parental PIN or Kids-Safe mode is active."
            writeResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray(), emptyList())
            postStatus("Note update blocked: Parental PIN / Kids-Safe active", activeGen)
            return false
        }
        sendContinueIfExpected(headers, output)
        val body = readFixedBytes(input, contentLength, socket, SystemClock.elapsedRealtime() + clientTimeoutMs) ?: run {
            writeResponse(output, 400, "Bad Request", "text/plain", "Incomplete or timed-out body".toByteArray(), emptyList())
            return true
        }
        val rawJson = String(body, Charsets.UTF_8)
        if (BackupMigration.exceedsMaxNestingDepth(rawJson)) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Note JSON exceeds maximum nesting depth".toByteArray(), emptyList())
            return true
        }
        val parsedObj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            null
        }
        if (parsedObj == null || !parsedObj.has("note")) {
            writeResponse(output, 400, "Bad Request", "text/plain", "Invalid note JSON".toByteArray(), emptyList())
            return true
        }
        val note = parsedObj.optCleanString("note").take(PrefsStore.MAX_LIVING_ROOM_NOTE_CHARS)
        prefs.setLivingRoomNote(note)
        writeResponse(output, 200, "OK", "text/plain; charset=utf-8", "Saved living-room note".toByteArray(), emptyList())
        postStatus(if (note.isEmpty()) "Cleared living-room note" else "Updated living-room note", activeGen)
        mainHandler.post {
            if (isSessionActive(activeGen)) onNoteUpdated?.invoke(note)
        }
        return true
    }

    private fun JSONObject.optCleanString(key: String): String =
        if (isNull(key)) "" else optString(key, "").trim()
}
