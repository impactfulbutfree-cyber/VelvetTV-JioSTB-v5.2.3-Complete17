package com.auratv.launcher.data

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.auratv.launcher.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256Hex: String? = null,
    val sha256AssetUrl: String? = null
)

sealed class UpdateCheckResult {
    data class Available(val release: AppReleaseInfo) : UpdateCheckResult()
    object UpToDate : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

class UpdateRepository(
    context: Context,
    private val prefs: PrefsStore
) {
    private val appContext = context.applicationContext
    private val updatesDir = File(appContext.cacheDir, "updates")
    private val checkMutex = Mutex()
    private val downloadMutex = Mutex()
    private val mainProgressHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun isUpdateSourceConfigured(): Boolean {
        val owner = BuildConfig.UPDATE_REPO_OWNER.trim()
        val repo = BuildConfig.UPDATE_REPO_NAME.trim().ifEmpty { DEFAULT_REPO }
        return owner.isNotEmpty() &&
            SAFE_REPO_SEGMENT_REGEX.matches(owner) &&
            SAFE_REPO_SEGMENT_REGEX.matches(repo)
    }

    fun getCachedAvailableUpdate(): AppReleaseInfo? {
        val cached = prefs.getCachedUpdateRelease() ?: return null
        return if (isNewerVersion(cached.versionName, BuildConfig.VERSION_NAME)) cached else null
    }

    fun pruneStaleUpdateFiles(
        maxAgeMs: Long = STALE_UPDATE_MAX_AGE_MS,
        pruneTempFiles: Boolean = !downloadMutex.isLocked,
        holdsDownloadLock: Boolean = false
    ) {
        runCatching {
            if (!updatesDir.exists()) return
            val acquiredDownloadLock = pruneTempFiles && !holdsDownloadLock && downloadMutex.tryLock()
            val canPruneTemp = pruneTempFiles && (holdsDownloadLock || acquiredDownloadLock)
            try {
                val cutoff = System.currentTimeMillis() - maxAgeMs
                updatesDir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val isTemp = file.name.endsWith(".tmp", ignoreCase = true)
                    if ((isTemp && canPruneTemp) || (!isTemp && file.lastModified() < cutoff)) {
                        runCatching { file.delete() }
                    }
                }
            } finally {
                if (acquiredDownloadLock) {
                    downloadMutex.unlock()
                }
            }
        }
    }

    suspend fun checkForUpdate(force: Boolean = false): AppReleaseInfo? =
        (checkForUpdateResult(force) as? UpdateCheckResult.Available)?.release

    suspend fun checkForUpdateResult(force: Boolean = false): UpdateCheckResult = withContext(Dispatchers.IO) {
        checkMutex.withLock {
            pruneStaleUpdateFiles()
            val now = System.currentTimeMillis()
            val lastCheck = prefs.getUpdateLastCheckTs()
            if (!force && (now - lastCheck) in 0L until CHECK_COOLDOWN_MS) {
                val cached = getCachedAvailableUpdate()
                return@withLock if (cached != null) {
                    UpdateCheckResult.Available(cached)
                } else {
                    UpdateCheckResult.UpToDate
                }
            }
            if (!isNetworkConnected()) {
                return@withLock UpdateCheckResult.Error("No network connection")
            }

            val owner = BuildConfig.UPDATE_REPO_OWNER.trim()
            val repo = BuildConfig.UPDATE_REPO_NAME.trim().ifEmpty { DEFAULT_REPO }
            if (owner.isEmpty() ||
                !SAFE_REPO_SEGMENT_REGEX.matches(owner) ||
                !SAFE_REPO_SEGMENT_REGEX.matches(repo)
            ) {
                return@withLock UpdateCheckResult.Error("Update repository is not configured")
            }
            val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
            val fetchResult = httpGetGitHubJsonResult(url)
            val json = when (fetchResult) {
                is GitHubJsonFetchResult.Success -> fetchResult.json
                is GitHubJsonFetchResult.Failure -> return@withLock UpdateCheckResult.Error(fetchResult.message)
            }
            val release = parseReleaseJson(json)
                ?: return@withLock UpdateCheckResult.Error("Invalid or incompatible release metadata")
            prefs.saveUpdateLastCheckTs(now)
            prefs.saveCachedUpdateRelease(release)
            if (isNewerVersion(release.versionName, BuildConfig.VERSION_NAME)) {
                UpdateCheckResult.Available(release)
            } else {
                UpdateCheckResult.UpToDate
            }
        }
    }

    suspend fun downloadApk(
        release: AppReleaseInfo,
        onProgressPercent: (Int) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
        if (release.apkSizeBytes > MAX_APK_BYTES) return@withLock null
        if (!isTrustedReleaseHost(release.apkDownloadUrl)) return@withLock null
        if (!release.sha256Hex.isNullOrBlank() && !isValidSha256Hex(release.sha256Hex.trim())) return@withLock null
        if (!updatesDir.exists()) updatesDir.mkdirs()
        pruneStaleUpdateFiles(pruneTempFiles = true, holdsDownloadLock = true)
        val target = File(updatesDir, "velvettv-update.apk")
        val tmp = runCatching { File.createTempFile("velvettv-update-", ".tmp", updatesDir) }.getOrNull() ?: return@withLock null
        var moved = false
        val activeConnRef = AtomicReference<HttpURLConnection?>(null)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { activeConnRef.get()?.disconnect() }
            }
        }
        var conn: HttpURLConnection? = null
        try {
            var currentUrl = release.apkDownloadUrl
            var hops = 0
            while (hops <= MAX_REDIRECTS) {
                coroutineContext.ensureActive()
                if (!isTrustedReleaseHost(currentUrl)) return@withLock null
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "application/octet-stream")
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("User-Agent", userAgent())
                }
                activeConnRef.set(conn)
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    runCatching { conn.inputStream?.close() }
                    runCatching { conn.errorStream?.close() }
                    if (location.isEmpty()) return@withLock null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    hops++
                    continue
                }
                if (code !in 200..299) {
                    runCatching { conn.errorStream?.close() }
                    return@withLock null
                }
                break
            }
            val activeConn = conn ?: return@withLock null
            if (hops > MAX_REDIRECTS) return@withLock null

            val total = activeConn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (total > MAX_APK_BYTES) return@withLock null

            var downloaded = 0L
            val downloadDeadlineMs = SystemClock.elapsedRealtime() + MAX_DOWNLOAD_DURATION_MS
            activeConn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val lastPct = intArrayOf(-1)
                    val buf = ByteArray(16 * 1024)
                    while (coroutineContext.isActive) {
                        if (SystemClock.elapsedRealtime() > downloadDeadlineMs) {
                            tmp.delete()
                            return@withLock null
                        }
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        if (SystemClock.elapsedRealtime() > downloadDeadlineMs) {
                            tmp.delete()
                            return@withLock null
                        }
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            tmp.delete()
                            return@withLock null
                        }
                        output.write(buf, 0, read)
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct[0]) {
                                lastPct[0] = pct
                                mainProgressHandler.post { onProgressPercent(pct) }
                            }
                        }
                    }
                }
            }
            if (!coroutineContext.isActive) {
                tmp.delete()
                coroutineContext.ensureActive()
            }
            if (tmp.length() < 4L ||
                (total > 0L && downloaded != total) ||
                (release.apkSizeBytes > 0L && downloaded != release.apkSizeBytes) ||
                !hasValidApkFileHeader(tmp)
            ) {
                tmp.delete()
                return@withLock null
            }

            // SHA-256 verification: fail closed on invalid hash, missing asset hash, or missing release checksum
            if (!release.sha256Hex.isNullOrBlank() && !isValidSha256Hex(release.sha256Hex.trim())) {
                tmp.delete()
                return@withLock null
            }
            val expectedFileName = release.apkDownloadUrl.substringAfterLast('/').substringBefore('?').substringBefore('#')
            val expectedSha = release.sha256Hex?.trim()?.takeIf { isValidSha256Hex(it) }
                ?: release.sha256AssetUrl?.let { fetchSha256FromAsset(it, expectedFileName) }
            if ((release.sha256AssetUrl != null || !BuildConfig.DEBUG) && expectedSha == null) {
                tmp.delete()
                return@withLock null
            }
            if (expectedSha != null && !verifyFileSha256(tmp, expectedSha)) {
                tmp.delete()
                return@withLock null
            }
            if (!verifyApkSignatureMatchesInstalled(appContext, tmp)) {
                tmp.delete()
                return@withLock null
            }

            if (tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))) {
                moved = true
                target
            } else {
                tmp.delete()
                null
            }
        } catch (ce: CancellationException) {
            tmp.delete()
            throw ce
        } catch (_: Exception) {
            tmp.delete()
            coroutineContext.ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
            activeConnRef.set(null)
            if (!moved && tmp.exists()) runCatching { tmp.delete() }
            conn?.disconnect()
        }
        }
    }

    private suspend fun fetchSha256FromAsset(assetUrl: String, expectedFileName: String? = null): String? {
        if (!isTrustedReleaseHost(assetUrl)) return null
        val activeConnRef = AtomicReference<HttpURLConnection?>(null)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { activeConnRef.get()?.disconnect() }
            }
        }
        var conn: HttpURLConnection? = null
        return try {
            var currentUrl = assetUrl
            var hops = 0
            while (hops <= MAX_REDIRECTS) {
                coroutineContext.ensureActive()
                if (!isTrustedReleaseHost(currentUrl)) return null
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("User-Agent", userAgent())
                }
                activeConnRef.set(conn)
                val code = conn.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    runCatching { conn.inputStream?.close() }
                    runCatching { conn.errorStream?.close() }
                    if (location.isEmpty()) return null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    hops++
                    continue
                }
                if (code !in 200..299) {
                    runCatching { conn.errorStream?.close() }
                    return null
                }
                break
            }
            val activeConn = conn ?: return null
            if (hops > MAX_REDIRECTS) return null
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            activeConn.inputStream.use { input ->
                while (coroutineContext.isActive) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    if (out.size() + n > MAX_SHA256_ASSET_BYTES) return null
                    out.write(buf, 0, n)
                }
            }
            if (!coroutineContext.isActive) {
                coroutineContext.ensureActive()
            }
            extractSha256FromText(out.toString("UTF-8"), expectedFileName)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
            activeConnRef.set(null)
            conn?.disconnect()
        }
    }

    private fun isNetworkConnected(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    private sealed class GitHubJsonFetchResult {
        data class Success(val json: JSONObject) : GitHubJsonFetchResult()
        data class Failure(val message: String) : GitHubJsonFetchResult()
    }

    private suspend fun httpGetGitHubJsonResult(urlStr: String): GitHubJsonFetchResult {
        var currentUrl = urlStr
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            coroutineContext.ensureActive()
            if (!isTrustedApiHost(currentUrl)) {
                return GitHubJsonFetchResult.Failure("Blocked untrusted GitHub API host")
            }
            val activeConnRef = AtomicReference<HttpURLConnection?>(null)
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    runCatching { activeConnRef.get()?.disconnect() }
                }
            }
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", userAgent())
                }
                activeConnRef.set(conn)
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim()
                    runCatching { conn.inputStream?.close() }
                    runCatching { conn.errorStream?.close() }
                    if (location.isNullOrEmpty()) {
                        return GitHubJsonFetchResult.Failure("GitHub API returned redirect without Location")
                    }
                    currentUrl = try {
                        URL(URL(currentUrl), location).toString()
                    } catch (_: Exception) {
                        return GitHubJsonFetchResult.Failure("Invalid GitHub API redirect URL")
                    }
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    runCatching { conn.errorStream?.close() }
                    return GitHubJsonFetchResult.Failure("GitHub API returned HTTP $code")
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                conn.inputStream.use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        if (out.size() + read > MAX_RESPONSE_BYTES) {
                            return GitHubJsonFetchResult.Failure("GitHub response exceeded size limit")
                        }
                        out.write(buf, 0, read)
                    }
                }
                return GitHubJsonFetchResult.Success(JSONObject(out.toString("UTF-8")))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                return GitHubJsonFetchResult.Failure(e.message?.takeIf { it.isNotBlank() } ?: "Failed to fetch update metadata")
            } finally {
                cancelHandle?.dispose()
                activeConnRef.set(null)
                conn?.disconnect()
            }
        }
        return GitHubJsonFetchResult.Failure("Too many GitHub API redirects")
    }

    private fun userAgent(): String = "VelvetTV/${BuildConfig.VERSION_NAME} (AndroidTV)"

    companion object {
        const val DEFAULT_OWNER = "auratv"
        const val DEFAULT_REPO = "VelvetTV"
        const val CHECK_COOLDOWN_MS = 86_400_000L
        const val MAX_RESPONSE_BYTES = 256 * 1024
        const val MAX_APK_BYTES = 50L * 1024L * 1024L
        private const val MAX_SHA256_ASSET_BYTES = 32 * 1024
        private const val STALE_UPDATE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_REDIRECTS = 5
        private const val TIMEOUT_MS = 5000
        private const val MAX_DOWNLOAD_DURATION_MS = 180_000L
        private const val HOME_OVERRIDE_SERVICE_CLASS =
            "com.auratv.launcher.service.AuraHomeAccessibilityService"

        private val SHA256_LABELED_REGEX = Regex("""(?i)\bSHA-?256(?:\s*\([^)]+\))?\s*[:=]\s*([0-9a-fA-F]{64})\b""")
        private val SHA256_STANDALONE_REGEX = Regex("""(?m)^\s*([0-9a-fA-F]{64})(?:\s+.*)?$""")

        private val TRUSTED_RELEASE_HOSTS = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com"
        )

        private val TRUSTED_API_HOSTS = setOf("api.github.com")
        private val SAFE_REPO_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

        fun isTrustedReleaseHost(urlStr: String): Boolean {
            return try {
                val parsed = URL(urlStr.trim())
                if (!parsed.protocol.equals("https", ignoreCase = true)) return false
                if (parsed.port !in setOf(-1, 443)) return false
                if (parsed.userInfo != null) return false
                val host = parsed.host.lowercase(Locale.ROOT)
                host in TRUSTED_RELEASE_HOSTS
            } catch (_: Throwable) {
                false
            }
        }

        fun isTrustedApiHost(urlStr: String): Boolean {
            return try {
                val parsed = URL(urlStr.trim())
                if (!parsed.protocol.equals("https", ignoreCase = true)) return false
                if (parsed.port !in setOf(-1, 443)) return false
                if (parsed.userInfo != null) return false
                val host = parsed.host.lowercase(Locale.ROOT)
                host in TRUSTED_API_HOSTS
            } catch (_: Throwable) {
                false
            }
        }

        fun isValidSha256Hex(candidate: String?): Boolean {
            if (candidate == null || candidate.length != 64) return false
            return candidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }

        private fun normalizeChecksumFileToken(token: String): String {
            var t = token.trim()
                .trim('(', ')', '"', '\'', ',', ';', ':')
                .removePrefix("*")
            while (t.startsWith("./") || t.startsWith(".\\")) {
                t = t.substring(2)
            }
            val lastSlash = maxOf(t.lastIndexOf('/'), t.lastIndexOf('\\'))
            if (lastSlash >= 0 && lastSlash + 1 < t.length) {
                t = t.substring(lastSlash + 1)
            }
            return t
        }

        private fun lineMatchesChecksumTarget(line: String, targetBaseName: String): Boolean {
            val standaloneMatch = SHA256_STANDALONE_REGEX.find(line)
            val hashGroup = standaloneMatch?.groups?.get(1)
            if (hashGroup != null) {
                val afterHash = line.substring(hashGroup.range.last + 1).trim()
                if (afterHash.isNotEmpty() && normalizeChecksumFileToken(afterHash).equals(targetBaseName, ignoreCase = true)) {
                    return true
                }
            }
            return line.split(Regex("\\s+")).any { tok ->
                tok.isNotEmpty() && normalizeChecksumFileToken(tok).equals(targetBaseName, ignoreCase = true)
            }
        }

        fun extractSha256FromText(text: String?, expectedFileName: String? = null): String? {
            if (text.isNullOrBlank()) return null
            val targetName = expectedFileName?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
            }?.let { normalizeChecksumFileToken(it) }?.takeIf { it.isNotEmpty() }
            if (targetName != null) {
                for (rawLine in text.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.isEmpty() || !lineMatchesChecksumTarget(line, targetName)) continue
                    SHA256_LABELED_REGEX.find(line)?.groupValues?.getOrNull(1)?.let {
                        return it.lowercase(Locale.ROOT)
                    }
                    SHA256_STANDALONE_REGEX.find(line)?.groupValues?.getOrNull(1)?.let {
                        return it.lowercase(Locale.ROOT)
                    }
                }
            }
            val labeledMatches = SHA256_LABELED_REGEX.findAll(text)
                .mapNotNull { it.groupValues.getOrNull(1)?.lowercase(Locale.ROOT) }
                .distinct()
                .toList()
            if (labeledMatches.isNotEmpty() && targetName == null) {
                return labeledMatches.first()
            }
            val standaloneMatches = SHA256_STANDALONE_REGEX.findAll(text)
                .mapNotNull { it.groupValues.getOrNull(1)?.lowercase(Locale.ROOT) }
                .distinct()
                .toList()
            val allUnique = (labeledMatches + standaloneMatches).distinct()
            if (allUnique.size == 1) {
                if (targetName == null) return allUnique.first()
                // Allow single-entry hash file only if no conflicting other filename is referenced
                val mentionsOtherApk = Regex("""\b[^\s/\\]+\.apk\b""", RegexOption.IGNORE_CASE)
                    .findAll(text)
                    .any { !it.value.equals(targetName, ignoreCase = true) }
                if (!mentionsOtherApk) return allUnique.first()
            }
            if (targetName == null && standaloneMatches.isNotEmpty()) {
                return standaloneMatches.first()
            }
            return null
        }

        fun computeSha256Hex(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            return md.digest(bytes).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        }

        fun verifyFileSha256(file: File, expectedHex: String): Boolean {
            val expected = expectedHex.trim().lowercase(Locale.ROOT)
            if (!isValidSha256Hex(expected) || !file.exists()) return false
            return runCatching {
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(16 * 1024)
                FileInputStream(file).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) md.update(buf, 0, n)
                    }
                }
                val actual = md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                MessageDigest.isEqual(
                    actual.toByteArray(Charsets.US_ASCII),
                    expected.toByteArray(Charsets.US_ASCII)
                )
            }.getOrDefault(false)
        }

        /**
         * Pure validation helper for downloaded APK metadata and signing certificates.
         * Fails closed on empty digest sets, package mismatch, version downgrade, or cert mismatch.
         */
        internal fun isArchiveMetadataAndSignatureValid(
            installedPackageName: String,
            installedVersionCode: Long,
            installedDigests: Set<String>,
            archivePackageName: String?,
            archiveVersionCode: Long,
            archiveDigests: Set<String>
        ): Boolean {
            if (installedDigests.isEmpty() || archiveDigests.isEmpty()) return false
            if (archivePackageName.isNullOrBlank() || archivePackageName != installedPackageName) return false
            if (archiveVersionCode <= installedVersionCode) return false
            return installedDigests == archiveDigests
        }

        /**
         * Pre-install signing-certificate, package-name, and anti-downgrade check.
         * Fails closed on any error, empty digest set, mismatched package, or version downgrade.
         */
        fun verifyApkSignatureMatchesInstalled(context: Context, apkFile: File): Boolean {
            if (!apkFile.exists() || !apkFile.isFile) return false
            return runCatching {
                val pm = context.applicationContext.packageManager
                val pkgName = context.applicationContext.packageName
                val installedDigests = extractSigningDigests(pm, pkgName = pkgName, apkPath = null)
                val archiveInfo = extractArchivePackageInfo(pm, apkFile.absolutePath) ?: return@runCatching false
                val archiveHasHomeOverride = archiveInfo.services?.any {
                    it.name == HOME_OVERRIDE_SERVICE_CLASS
                } == true
                if (archiveHasHomeOverride != BuildConfig.HAS_HOME_OVERRIDE) {
                    return@runCatching false
                }
                val archiveDigests = extractDigestsFromPackageInfo(archiveInfo)
                val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    archiveInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    archiveInfo.versionCode.toLong()
                }
                isArchiveMetadataAndSignatureValid(
                    installedPackageName = pkgName,
                    installedVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    installedDigests = installedDigests,
                    archivePackageName = archiveInfo.packageName,
                    archiveVersionCode = archiveVersionCode,
                    archiveDigests = archiveDigests
                )
            }.getOrDefault(false)
        }

        private fun extractArchivePackageInfo(
            pm: PackageManager,
            apkPath: String
        ): android.content.pm.PackageInfo? {
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    pm.getPackageArchiveInfo(
                        apkPath,
                        PackageManager.PackageInfoFlags.of(
                            (PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SERVICES).toLong()
                        )
                    )
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(
                        apkPath,
                        PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SERVICES
                    )
                }
                else -> {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(
                        apkPath,
                        PackageManager.GET_SIGNATURES or PackageManager.GET_SERVICES
                    )
                }
            }
        }

        private fun extractDigestsFromPackageInfo(info: android.content.pm.PackageInfo): Set<String> {
            val md = MessageDigest.getInstance("SHA-256")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = info.signingInfo ?: return emptySet()
                val signers = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory?.lastOrNull()?.let { arrayOf(it) }
                        ?: signingInfo.apkContentsSigners
                } ?: return emptySet()
                return signers.map { sig ->
                    md.reset()
                    md.digest(sig.toByteArray()).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                }.toSet()
            } else {
                @Suppress("DEPRECATION")
                val sigs = info.signatures ?: return emptySet()
                return sigs.map { sig ->
                    md.reset()
                    md.digest(sig.toByteArray()).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                }.toSet()
            }
        }

        private fun extractSigningDigests(
            pm: PackageManager,
            pkgName: String?,
            apkPath: String?
        ): Set<String> {
            val md = MessageDigest.getInstance("SHA-256")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = when {
                    pkgName != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                        pm.getPackageInfo(
                            pkgName,
                            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                        )
                    }
                    pkgName != null -> {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
                    }
                    apkPath != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                        pm.getPackageArchiveInfo(
                            apkPath,
                            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                        )
                    }
                    apkPath != null -> {
                        @Suppress("DEPRECATION")
                        pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
                    }
                    else -> null
                } ?: return emptySet()
                val signingInfo = info.signingInfo ?: return emptySet()
                val signers = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory?.lastOrNull()?.let { arrayOf(it) }
                        ?: signingInfo.apkContentsSigners
                } ?: return emptySet()
                return signers.map { sig ->
                    md.reset()
                    md.digest(sig.toByteArray()).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                }.toSet()
            } else {
                @Suppress("DEPRECATION")
                val info = when {
                    pkgName != null -> pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
                    apkPath != null -> pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
                    else -> null
                } ?: return emptySet()
                @Suppress("DEPRECATION")
                val sigs = info.signatures ?: return emptySet()
                return sigs.map { sig ->
                    md.reset()
                    md.digest(sig.toByteArray()).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
                }.toSet()
            }
        }

        fun hasValidApkMagic(header: ByteArray): Boolean {
            return header.size >= 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }

        private fun hasValidApkFileHeader(file: File): Boolean {
            return runCatching {
                val header = ByteArray(4)
                FileInputStream(file).use { input ->
                    var read = 0
                    while (read < 4) {
                        val n = input.read(header, read, 4 - read)
                        if (n <= 0) break
                        read += n
                    }
                    read == 4 && hasValidApkMagic(header)
                }
            }.getOrDefault(false)
        }

        private val NON_PRERELEASE_EDITION_SUFFIXES = setOf(
            "cinema-ultimate",
            "cinema-50hz",
            "cinema-edition",
            "jiostb",
            "jiostb-clean",
            "jio-stb",
            "release",
            "final"
        )

        private fun extractPreReleaseTag(raw: String): String? {
            val withoutBuild = raw.trim().substringBefore('+')
            val dashIdx = withoutBuild.indexOf('-')
            if (dashIdx < 0 || dashIdx + 1 >= withoutBuild.length) return null
            val suffix = withoutBuild.substring(dashIdx + 1).trim().lowercase(Locale.ROOT)
            if (suffix.isEmpty() || suffix in NON_PRERELEASE_EDITION_SUFFIXES) return null
            return suffix
        }

        private fun preReleaseStageRank(token: String): Int? = when (token.lowercase(Locale.ROOT)) {
            "dev", "snapshot" -> 0
            "alpha" -> 1
            "beta" -> 2
            "pre" -> 3
            "rc" -> 4
            else -> null
        }

        private fun comparePreReleaseTags(a: String, b: String): Int {
            val tokenSplit = Regex("""(?<=\D)(?=\d)|(?<=\d)(?=\D)|[.\-_]+""")
            val aParts = a.split(tokenSplit).filter { it.isNotEmpty() }
            val bParts = b.split(tokenSplit).filter { it.isNotEmpty() }
            val limit = minOf(aParts.size, bParts.size)
            for (i in 0 until limit) {
                val ap = aParts[i]
                val bp = bParts[i]
                if (ap == bp) continue
                val an = ap.toBigIntegerOrNull()
                val bn = bp.toBigIntegerOrNull()
                val cmp = when {
                    an != null && bn != null -> an.compareTo(bn)
                    an != null -> -1
                    bn != null -> 1
                    else -> {
                        val aRank = preReleaseStageRank(ap)
                        val bRank = preReleaseStageRank(bp)
                        if (aRank != null && bRank != null) {
                            aRank.compareTo(bRank)
                        } else {
                            ap.compareTo(bp)
                        }
                    }
                }
                if (cmp != 0) return cmp
            }
            return aParts.size.compareTo(bParts.size)
        }

        fun normalizeSemVer(raw: String): Triple<Int, Int, Int>? {
            val cleaned = raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
                .trim()
            if (cleaned.isEmpty()) return null
            val parts = cleaned.split(".")
            if (parts.isEmpty() || parts.size > 3) return null
            val major = parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val minor = if (parts.size >= 2) {
                parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            } else 0
            val patch = if (parts.size >= 3) {
                parts[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            } else 0
            return Triple(major, minor, patch)
        }

        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val r = normalizeSemVer(remoteTag) ?: return false
            val c = normalizeSemVer(currentVersion) ?: return false
            if (r.first != c.first) return r.first > c.first
            if (r.second != c.second) return r.second > c.second
            if (r.third != c.third) return r.third > c.third
            val rPre = extractPreReleaseTag(remoteTag)
            val cPre = extractPreReleaseTag(currentVersion)
            if (rPre == null && cPre != null) return true
            if (rPre != null && cPre == null) return false
            if (rPre != null && cPre != null) return comparePreReleaseTags(rPre, cPre) > 0
            return false
        }

        private data class ReleaseApkCandidate(
            val name: String,
            val url: String,
            val size: Long
        )

        private fun assetFileTokens(name: String, url: String): String {
            val urlFile = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
            return "${name.lowercase(Locale.ROOT)} ${urlFile.lowercase(Locale.ROOT)}"
        }

        private fun isStbOverrideAsset(name: String, url: String): Boolean {
            if (isStandardAsset(name, url)) return false
            val tokens = assetFileTokens(name, url)
            return tokens.contains("stboverride") ||
                tokens.contains("homeoverride") ||
                tokens.contains("home-override") ||
                tokens.contains("jiostb") ||
                tokens.contains("jio-stb")
        }

        private fun isStandardAsset(name: String, url: String): Boolean {
            val tokens = assetFileTokens(name, url)
            return tokens.contains("playprotectsafe") ||
                tokens.contains("play-protect-safe") ||
                tokens.contains("standard")
        }

        fun parseReleaseJson(
            json: JSONObject?,
            preferStbOverride: Boolean = BuildConfig.HAS_HOME_OVERRIDE
        ): AppReleaseInfo? {
            if (json == null) return null
            val tagName = if (json.isNull("tag_name")) "" else json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) return null
            val assets = json.optJSONArray("assets") ?: return null
            val apkCandidates = ArrayList<ReleaseApkCandidate>()
            val shaCandidates = ArrayList<Pair<String, String>>()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val url = if (asset.isNull("browser_download_url")) "" else asset.optString("browser_download_url", "").trim()
                val name = if (asset.isNull("name")) "" else asset.optString("name", "").trim()
                if (!isTrustedReleaseHost(url)) continue
                if (name.endsWith(".apk", ignoreCase = true) || url.endsWith(".apk", ignoreCase = true)) {
                    apkCandidates.add(ReleaseApkCandidate(name = name, url = url, size = asset.optLong("size", 0L)))
                } else if (name.endsWith(".sha256", ignoreCase = true) || name.endsWith(".sha256.txt", ignoreCase = true)) {
                    shaCandidates.add(name to url)
                }
            }
            if (apkCandidates.isEmpty()) return null
            val selectedApk = if (preferStbOverride) {
                apkCandidates.firstOrNull { isStbOverrideAsset(it.name, it.url) }
                    ?: apkCandidates.firstOrNull { !isStandardAsset(it.name, it.url) }
                    ?: return null
            } else {
                apkCandidates.firstOrNull { isStandardAsset(it.name, it.url) }
                    ?: apkCandidates.firstOrNull { !isStbOverrideAsset(it.name, it.url) }
                    ?: return null
            }
            val selectedApkBase = if (selectedApk.name.endsWith(".apk", ignoreCase = true)) {
                selectedApk.name.dropLast(4)
            } else {
                selectedApk.name
            }
            val shaAssetUrl = shaCandidates.firstOrNull { (shaName, _) ->
                shaName.equals("${selectedApk.name}.sha256", ignoreCase = true) ||
                    shaName.equals("${selectedApk.name}.sha256.txt", ignoreCase = true) ||
                    (selectedApkBase.isNotEmpty() && (
                        shaName.equals("$selectedApkBase.sha256", ignoreCase = true) ||
                            shaName.equals("$selectedApkBase.sha256.txt", ignoreCase = true)
                        ))
            }?.second ?: if (shaCandidates.size == 1) {
                shaCandidates.first().second
            } else if (preferStbOverride) {
                shaCandidates.firstOrNull { (shaName, shaUrl) -> isStbOverrideAsset(shaName, shaUrl) }?.second
            } else {
                shaCandidates.firstOrNull { (shaName, shaUrl) -> isStandardAsset(shaName, shaUrl) }?.second
            }
            val body = (if (json.isNull("body")) "" else json.optString("body", "")).trim()
                .ifEmpty { "Includes performance improvements, glass polish, and TV bug fixes." }
            val versionName = if (extractPreReleaseTag(tagName) != null) {
                tagName.removePrefix("v").removePrefix("V").substringBefore('+').trim()
            } else {
                tagName.removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+').trim()
            }
            val shaFromBody = extractSha256FromText(body, selectedApk.name.ifBlank { null })
            return AppReleaseInfo(
                tagName = tagName,
                versionName = versionName,
                releaseNotes = body,
                apkDownloadUrl = selectedApk.url,
                apkSizeBytes = selectedApk.size,
                sha256Hex = shaFromBody,
                sha256AssetUrl = shaAssetUrl
            )
        }
    }
}
