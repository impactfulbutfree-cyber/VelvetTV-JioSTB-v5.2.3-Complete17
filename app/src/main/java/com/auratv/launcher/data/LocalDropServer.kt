package com.auratv.launcher.data

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import com.auratv.launcher.model.AppItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

class LocalDropServer(
    context: Context,
    private val apps: List<AppItem> = emptyList(),
    private val onStatus: (String) -> Unit,
    private val onWallpaperUploaded: (File) -> Unit,
    private val onBannerUploaded: (packageName: String, File) -> Unit,
    private val store: PrefsStore? = null,
    private val onBackupRestored: (() -> Unit)? = null,
    private val onThemeRestored: (() -> Unit)? = null,
    private val onShortcutChanged: (() -> Unit)? = null,
    private val onNoteUpdated: ((String) -> Unit)? = null,
    private val diagnosticsProvider: (() -> String)? = null,
    private val appsProvider: (() -> List<AppItem>)? = null,
    private val onPinRotated: ((String) -> Unit)? = null
) {
    private data class PinRateState(
        var failedAttempts: Int = 0,
        var lockoutUntilMs: Long = 0L,
        var lockoutStrikes: Int = 0
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AuraLocalDropServer").apply { isDaemon = true }
    }
    private val serverDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + serverDispatcher)

    private val clientSemaphore = Semaphore(MAX_CONCURRENT_CLIENTS)
    private val uploadSemaphore = Semaphore(1)
    private val perIpConnLock = Any()
    private val activeConnectionsByIp = HashMap<String, Int>()
    private val activeClientSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activeTempFiles = ConcurrentHashMap.newKeySet<String>()
    private val sessionGen = AtomicInteger(0)
    private val lastActivityElapsedMs = AtomicLong(0L)
    private val lifecycleLock = Any()
    private val uploadDecodeLock = Any()
    @Volatile
    private var isShutdown = false
    private val pinLock = Any()
    private val pinRateByIp = LruCache<String, PinRateState>(MAX_TRACKED_PIN_CLIENTS)
    private var globalPinFailedAttempts: Int = 0
    private var globalPinLockoutUntilMs: Long = 0L
    private var globalPinLockoutStrikes: Int = 0

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var inactivityJob: Job? = null

    @Volatile
    var listeningPort: Int = -1
        private set

    @Volatile
    var listeningHostIp: String = ""
        private set

    @Volatile
    var allowedHostIps: Set<String> = emptySet()
        private set

    @Volatile
    var sessionPin: String = ""
        private set

    private val apiRouter = LocalDropApiRouter(
        apps = apps,
        appsProvider = appsProvider,
        store = store,
        diagnosticsProvider = diagnosticsProvider,
        onBackupRestored = onBackupRestored,
        onThemeRestored = onThemeRestored,
        onShortcutChanged = onShortcutChanged,
        onNoteUpdated = onNoteUpdated,
        mainHandler = mainHandler,
        isSessionActive = { gen -> sessionGen.get() == gen },
        postStatus = { msg, gen -> postStatus(msg, gen) },
        requirePin = { sock, out, hdrs, gen, action -> requireValidPinBeforeBody(sock, out, hdrs, gen, action) },
        sendContinueIfExpected = { hdrs, out -> sendContinueIfExpected(hdrs, out) },
        readFixedBytes = { inp, len, sock, deadline -> readFixedBytes(inp, len, sock, deadline) },
        writeResponse = { out, code, reason, ct, body, extra ->
            writeHttpResponse(out, code, reason, ct, body, extra)
        },
        clientTimeoutMs = CLIENT_TIMEOUT_MS
    )

    private fun bindServerSocket(port: Int): ServerSocket? {
        var candidate: ServerSocket? = null
        return try {
            ServerSocket().also { sock ->
                candidate = sock
                sock.reuseAddress = true
                sock.bind(InetSocketAddress(port))
            }
        } catch (_: Throwable) {
            runCatching { candidate?.close() }
            null
        }
    }

    suspend fun startAsync(): String? = withContext(Dispatchers.IO) { start() }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun start(): String? = synchronized(lifecycleLock) {
        if (isShutdown) return null
        stopLocked()
        sweepStaleTempFiles()
        val socket = (bindServerSocket(DEFAULT_PORT) ?: bindServerSocket(0)) ?: return null
        if (isShutdown) {
            runCatching { socket.close() }
            return null
        }

        serverSocket = socket
        listeningPort = socket.localPort
        val activeGen = sessionGen.incrementAndGet()
        synchronized(pinLock) {
            sessionPin = generateSessionPin(SESSION_PIN_LENGTH)
            pinRateByIp.evictAll()
            globalPinFailedAttempts = 0
            globalPinLockoutUntilMs = 0L
            globalPinLockoutStrikes = 0
        }
        lastActivityElapsedMs.set(SystemClock.elapsedRealtime())
        val hostIp = resolveLocalIpv4Address() ?: "127.0.0.1"
        listeningHostIp = hostIp
        allowedHostIps = collectLocalLanAddresses() + hostIp
        val url = "http://$hostIp:$listeningPort"

        inactivityJob = scope.launch(Dispatchers.Default) {
            while (isActive && sessionGen.get() == activeGen && !isShutdown) {
                delay(30_000L)
                val idleMs = SystemClock.elapsedRealtime() - lastActivityElapsedMs.get()
                if (idleMs >= INACTIVITY_TIMEOUT_MS) {
                    val stoppedByTimeout = synchronized(lifecycleLock) {
                        if (sessionGen.get() == activeGen && !isShutdown) {
                            stopLocked()
                            true
                        } else {
                            false
                        }
                    }
                    if (stoppedByTimeout) {
                        mainHandler.post {
                            if (!isShutdown) {
                                onStatus("Wi-Fi Drop auto-stopped after 15 minutes of inactivity")
                            }
                        }
                        break
                    }
                }
            }
        }

        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    break
                }
                if (!isActive || isShutdown || sessionGen.get() != activeGen) {
                    runCatching { client.close() }
                    break
                }

                val clientIp = client.inetAddress?.hostAddress?.takeIf { it.isNotBlank() } ?: "unknown"
                if (!tryAcquirePerIpSlot(clientIp)) {
                    runCatching { client.close() }
                    continue
                }

                // Acquire concurrency permit BEFORE spawning a coroutine to prevent unbounded coroutine churn
                if (!clientSemaphore.tryAcquire()) {
                    releasePerIpSlot(clientIp)
                    runCatching { client.close() }
                    continue
                }

                activeClientSockets.add(client)
                // Re-check session generation immediately after tracking socket so stopLocked() can't miss it
                if (isShutdown || sessionGen.get() != activeGen || serverSocket == null) {
                    activeClientSockets.remove(client)
                    runCatching { client.close() }
                    clientSemaphore.release()
                    releasePerIpSlot(clientIp)
                    break
                }

                val cJob = scope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) clientJob@{
                    try {
                        if (isShutdown || sessionGen.get() != activeGen || serverSocket == null) return@clientJob
                        handleClient(client, activeGen)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    } finally {
                        activeClientSockets.remove(client)
                        runCatching { client.close() }
                        clientSemaphore.release()
                        releasePerIpSlot(clientIp)
                    }
                }
                cJob.invokeOnCompletion { cause ->
                    if (cause != null) {
                        activeClientSockets.remove(client)
                        runCatching { client.close() }
                    }
                }
            }
        }
        return url
    }

    fun stop() = synchronized(lifecycleLock) {
        stopLocked()
    }

    private fun stopLocked() {
        sessionGen.incrementAndGet()
        inactivityJob?.cancel()
        inactivityJob = null
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        serverSocket = null
        val snapshot = activeClientSockets.toList()
        activeClientSockets.clear()
        snapshot.forEach { runCatching { it.close() } }
        listeningPort = -1
        listeningHostIp = ""
        allowedHostIps = emptySet()
        mainHandler.removeCallbacksAndMessages(null)
        synchronized(pinLock) {
            sessionPin = ""
            pinRateByIp.evictAll()
            globalPinFailedAttempts = 0
            globalPinLockoutUntilMs = 0L
            globalPinLockoutStrikes = 0
        }
    }

    fun shutdown() {
        synchronized(lifecycleLock) {
            isShutdown = true
            stopLocked()
        }
        scope.cancel()
        executor.shutdownNow()
    }

    private fun tryAcquirePerIpSlot(ipKey: String): Boolean = synchronized(perIpConnLock) {
        val current = activeConnectionsByIp[ipKey] ?: 0
        if (current >= MAX_CONCURRENT_PER_IP) return false
        activeConnectionsByIp[ipKey] = current + 1
        true
    }

    private fun releasePerIpSlot(ipKey: String) {
        synchronized(perIpConnLock) {
            val current = activeConnectionsByIp[ipKey] ?: return
            if (current <= 1) {
                activeConnectionsByIp.remove(ipKey)
            } else {
                activeConnectionsByIp[ipKey] = current - 1
            }
        }
    }

    private fun sweepStaleTempFiles() {
        if (uploadSemaphore.availablePermits == 0) return
        runCatching {
            val cache = appContext.cacheDir ?: return
            cache.listFiles { f ->
                f.isFile &&
                    f.absolutePath !in activeTempFiles &&
                    (
                        (f.name.startsWith("drop_body_") && f.name.endsWith(".tmp")) ||
                            (f.name.startsWith("drop_upload_") && f.name.endsWith(".img"))
                        )
            }?.forEach { runCatching { it.delete() } }
        }
    }

    private fun handleClient(client: Socket, activeGen: Int) {
        client.use { socket ->
            socket.soTimeout = CLIENT_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            if (!isAllowedLanAddress(socket.inetAddress)) {
                writeHttpResponse(output, 403, "Forbidden", "text/plain", "Local LAN clients only".toByteArray())
                return
            }

            val headerDeadlineMs = SystemClock.elapsedRealtime() + CLIENT_TIMEOUT_MS
            val requestLineResult = readLineCrlfStrict(input, socket, headerDeadlineMs)
            if (requestLineResult is LineReadResult.TooLong) {
                writeHttpResponse(output, 414, "URI Too Long", "text/plain", "Request line too long".toByteArray())
                return
            }
            val requestLine = (requestLineResult as? LineReadResult.Line)?.text ?: return
            val parts = requestLine.split(" ")
            if (parts.size != 3) {
                writeHttpResponse(output, 400, "Bad Request", "text/plain", "Malformed HTTP request line".toByteArray())
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val fullTarget = parts[1]
            val httpVersion = parts[2].trim().uppercase(Locale.US)
            if (httpVersion != "HTTP/1.0" && httpVersion != "HTTP/1.1") {
                writeHttpResponse(output, 400, "Bad Request", "text/plain", "Unsupported HTTP version".toByteArray())
                return
            }
            val qIdx = fullTarget.indexOf('?')
            val path = if (qIdx >= 0) fullTarget.substring(0, qIdx) else fullTarget
            val queryStr = if (qIdx >= 0) fullTarget.substring(qIdx + 1) else ""

            val queryParams = parseQueryParamsStrict(queryStr)
            if (queryParams == null) {
                writeHttpResponse(
                    output,
                    400,
                    "Bad Request",
                    "text/plain",
                    "Malformed query string encoding".toByteArray()
                )
                return
            }

            val headers = HashMap<String, String>()
            var headerCount = 0
            while (true) {
                when (val lineRes = readLineCrlfStrict(input, socket, headerDeadlineMs)) {
                    is LineReadResult.TooLong -> {
                        writeHttpResponse(output, 431, "Request Header Fields Too Large", "text/plain", "Header line too long".toByteArray())
                        return
                    }
                    is LineReadResult.Timeout -> {
                        writeHttpResponse(output, 408, "Request Timeout", "text/plain", "Header read timed out".toByteArray())
                        return
                    }
                    is LineReadResult.Eof -> {
                        writeHttpResponse(output, 400, "Bad Request", "text/plain", "Unexpected EOF in headers".toByteArray())
                        return
                    }
                    is LineReadResult.Line -> {
                        val line = lineRes.text
                        if (line.isEmpty()) break
                        headerCount++
                        if (headerCount > MAX_HEADERS) {
                            writeHttpResponse(output, 431, "Request Header Fields Too Large", "text/plain", "Too many headers".toByteArray())
                            return
                        }
                        val colon = line.indexOf(':')
                        if (colon <= 0) {
                            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Malformed HTTP header".toByteArray())
                            return
                        }
                        val rawName = line.substring(0, colon)
                        if (rawName.isEmpty() || rawName.any { it.isWhitespace() }) {
                            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Malformed HTTP header name".toByteArray())
                            return
                        }
                        val k = rawName.lowercase(Locale.US)
                        val v = line.substring(colon + 1).trim()
                        if (k in SINGLETON_SECURITY_HEADERS && headers.containsKey(k)) {
                            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Duplicate $k header".toByteArray())
                            return
                        }
                        if (k == "content-length" && !STRICT_CONTENT_LENGTH_REGEX.matches(v)) {
                            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Invalid Content-Length header".toByteArray())
                            return
                        }
                        headers[k] = v
                    }
                }
            }

            if (headers.containsKey("transfer-encoding")) {
                val status = if (headers.containsKey("content-length")) 400 else 501
                val reason = if (status == 400) "Bad Request" else "Not Implemented"
                writeHttpResponse(output, status, reason, "text/plain", "Transfer-Encoding is not supported".toByteArray())
                return
            }

            // Always require a valid pinned Host header, even on HTTP/1.0, to prevent LAN DNS-rebinding
            val isLoopbackClient = socket.inetAddress?.isLoopbackAddress == true
            if (!isAllowedHostHeader(
                    headers["host"],
                    requireNonBlank = true,
                    expectedHost = listeningHostIp.takeIf { it.isNotBlank() },
                    expectedPort = listeningPort.takeIf { it > 0 },
                    allowedHosts = allowedHostIps,
                    isLoopbackClient = isLoopbackClient
                )
            ) {
                writeHttpResponse(output, 403, "Forbidden", "text/plain", "Forbidden Host header".toByteArray())
                return
            }

            if (method == "GET" && (path == "/" || path == "/index.html")) {
                val cspNonce = generateCspNonce()
                val html = buildPortalHtml(cspNonce = cspNonce).toByteArray(Charsets.UTF_8)
                writeHttpResponse(
                    output,
                    200,
                    "OK",
                    "text/html; charset=utf-8",
                    html,
                    cspNonce = cspNonce
                )
                return
            }

            val isMutatingMethod = method == "POST" || method == "DELETE"
            if (!isAllowedOriginAndFetchSite(
                    originHeader = headers["origin"],
                    secFetchSiteHeader = headers["sec-fetch-site"],
                    hostHeader = headers["host"],
                    requireOriginOrFetchSite = isMutatingMethod
                )
            ) {
                writeHttpResponse(output, 403, "Forbidden", "text/plain", "Cross-origin request blocked".toByteArray())
                return
            }

            if (sessionGen.get() != activeGen) {
                writeHttpResponse(output, 503, "Service Unavailable", "text/plain", "Drop session closed".toByteArray())
                return
            }

            val bodyConsumed = if (method == "POST" && path == "/upload") {
                handleUpload(socket, input, output, headers, queryParams, activeGen)
            } else {
                apiRouter.dispatch(method, path, socket, input, output, headers, queryParams, activeGen)
            }

            // Drain bounded unread POST body ONLY when a POST handler rejected early without consuming it
            val declaredLen = parseStrictContentLength(headers["content-length"]).coerceAtLeast(0L)
            if (method == "POST" && !bodyConsumed && declaredLen > 0L) {
                runCatching {
                    socket.shutdownOutput()
                    socket.soTimeout = 250
                    val drainBuf = ByteArray(4096)
                    var drained = 0L
                    val maxDrain = min(declaredLen, 64L * 1024L)
                    while (drained < maxDrain) {
                        val n = input.read(drainBuf, 0, min(drainBuf.size.toLong(), maxDrain - drained).toInt())
                        if (n <= 0) break
                        drained += n
                    }
                }
            }
        }
    }

    /**
     * Enforces per-remote-IP exponential PIN lockout and validates the session PIN
     * BEFORE reading request body bytes.
     */
    private fun requireValidPinBeforeBody(
        socket: Socket,
        output: OutputStream,
        headers: Map<String, String>,
        activeGen: Int,
        actionLabel: String
    ): Boolean {
        val providedPin = headers["x-aura-pin"].orEmpty().trim()
        val clientKey = socket.inetAddress?.hostAddress?.takeIf { it.isNotBlank() } ?: "unknown"
        var remainingLockSec = 0L
        var lockedNowSec = 0L
        var rotatedPin = false
        var newRotatedPin: String? = null
        val authed = synchronized(pinLock) {
            if (isShutdown || sessionGen.get() != activeGen || sessionPin.isEmpty()) {
                return@synchronized false
            }
            val nowMs = SystemClock.elapsedRealtime()
            val state = pinRateByIp.get(clientKey) ?: PinRateState().also { pinRateByIp.put(clientKey, it) }
            val effectiveLockUntil = maxOf(state.lockoutUntilMs, globalPinLockoutUntilMs)
            if (isPinLockedOut(nowMs, effectiveLockUntil)) {
                remainingLockSec = ((effectiveLockUntil - nowMs + 999L) / 1000L).coerceAtLeast(1L)
                return@synchronized false
            }
            if (!isPinValid(providedPin, sessionPin)) {
                state.failedAttempts++
                globalPinFailedAttempts++
                if (state.failedAttempts >= MAX_PIN_ATTEMPTS) {
                    state.lockoutStrikes = (state.lockoutStrikes + 1).coerceAtMost(6)
                    val durationMs = computeBackoffLockoutMs(state.lockoutStrikes)
                    state.lockoutUntilMs = nowMs + durationMs
                    state.failedAttempts = 0
                    lockedNowSec = maxOf(lockedNowSec, (durationMs / 1000L).coerceAtLeast(1L))
                }
                if (globalPinFailedAttempts >= GLOBAL_PIN_ROTATE_THRESHOLD) {
                    val rotated = generateSessionPin(SESSION_PIN_LENGTH)
                    sessionPin = rotated
                    newRotatedPin = rotated
                    globalPinLockoutStrikes = (globalPinLockoutStrikes + 1).coerceAtMost(6)
                    val globalDurationMs = computeBackoffLockoutMs(globalPinLockoutStrikes)
                    globalPinLockoutUntilMs = nowMs + globalDurationMs
                    globalPinFailedAttempts = 0
                    lockedNowSec = maxOf(lockedNowSec, (globalDurationMs / 1000L).coerceAtLeast(1L))
                    rotatedPin = true
                } else if (globalPinFailedAttempts >= GLOBAL_PIN_LOCKOUT_THRESHOLD &&
                    globalPinFailedAttempts % MAX_PIN_ATTEMPTS == 0
                ) {
                    globalPinLockoutStrikes = (globalPinLockoutStrikes + 1).coerceAtMost(6)
                    val globalDurationMs = computeBackoffLockoutMs(globalPinLockoutStrikes)
                    globalPinLockoutUntilMs = nowMs + globalDurationMs
                    lockedNowSec = maxOf(lockedNowSec, (globalDurationMs / 1000L).coerceAtLeast(1L))
                }
                return@synchronized false
            }
            state.failedAttempts = 0
            state.lockoutUntilMs = 0L
            state.lockoutStrikes = 0
            globalPinFailedAttempts = 0
            globalPinLockoutUntilMs = 0L
            globalPinLockoutStrikes = 0
            true
        }

        if (authed) {
            lastActivityElapsedMs.set(SystemClock.elapsedRealtime())
            return true
        }

        if (remainingLockSec > 0L) {
            writeHttpResponse(
                output,
                429,
                "Too Many Requests",
                "text/plain",
                "Too many wrong PIN attempts. Retry in ${remainingLockSec}s.".toByteArray()
            )
            postStatus("PIN locked for ${remainingLockSec}s after failed attempts", activeGen)
        } else if (lockedNowSec > 0L) {
            val msg = if (rotatedPin) {
                "Too many wrong PIN attempts. Session PIN rotated; retry in ${lockedNowSec}s."
            } else {
                "Too many wrong PIN attempts. Locked for ${lockedNowSec}s."
            }
            writeHttpResponse(
                output,
                429,
                "Too Many Requests",
                "text/plain",
                msg.toByteArray()
            )
            val statusMsg = if (rotatedPin) {
                "Session PIN rotated and locked for ${lockedNowSec}s after repeated failed attempts"
            } else {
                "Rejected $actionLabel: PIN locked for ${lockedNowSec}s"
            }
            postStatus(statusMsg, activeGen)
            if (rotatedPin) {
                val updatedPin = newRotatedPin
                if (!updatedPin.isNullOrEmpty()) {
                    mainHandler.post {
                        if (!isShutdown && sessionGen.get() == activeGen) {
                            onPinRotated?.invoke(updatedPin)
                        }
                    }
                }
            }
        } else {
            val pinDigits = sessionPin.length.coerceAtLeast(4)
            writeHttpResponse(
                output,
                403,
                "Forbidden",
                "text/plain",
                "Invalid TV PIN. Check the $pinDigits-digit code on your TV.".toByteArray()
            )
            postStatus("Rejected $actionLabel: invalid PIN", activeGen)
        }
        return false
    }

    /**
     * Returns `true` if request body bytes were read from [input], `false` if rejected pre-body.
     */
    private fun handleUpload(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, String>,
        queryParams: Map<String, String>,
        activeGen: Int
    ): Boolean {
        val rawContentLength = parseStrictContentLength(headers["content-length"])
        if (rawContentLength <= 0L) {
            writeHttpResponse(output, 400, "Bad Request", "text/plain", "Missing Content-Length".toByteArray())
            return false
        }
        val isMultipartRequest = headers["content-type"].orEmpty().lowercase(Locale.US).contains("multipart/form-data")
        val maxRequestBytes = MAX_UPLOAD_BYTES.toLong() + if (isMultipartRequest) MAX_MULTIPART_OVERHEAD_BYTES.toLong() else 0L
        if (rawContentLength > maxRequestBytes) {
            writeHttpResponse(output, 413, "Payload Too Large", "text/plain", "Max file size is 8 MB".toByteArray())
            postStatus("Rejected: file exceeds 8 MB limit", activeGen)
            return false
        }
        val contentLength = rawContentLength.toInt()

        if (!requireValidPinBeforeBody(socket, output, headers, activeGen, "upload")) {
            return false
        }
        val prefs = store
        if (prefs != null && (prefs.isParentalPinEnabled() || prefs.getActiveProfile().isKidsSafe)) {
            val err = "Media uploads over Wi-Fi are blocked while Parental PIN or Kids-Safe mode is active."
            writeHttpResponse(output, 403, "Forbidden", "text/plain; charset=utf-8", err.toByteArray())
            postStatus("Upload blocked: Parental PIN / Kids-Safe active", activeGen)
            return false
        }

        if (!uploadSemaphore.tryAcquire()) {
            writeHttpResponse(output, 503, "Service Unavailable", "text/plain", "Another upload is in progress, please retry".toByteArray())
            postStatus("Upload busy: waiting for current transfer", activeGen)
            return false
        }
        var rawBodyFile: File? = null
        var extractedImageFile: File? = null
        try {
            rawBodyFile = runCatching {
                File.createTempFile("drop_body_", ".tmp", appContext.cacheDir)
            }.getOrNull()
            if (rawBodyFile == null) {
                writeHttpResponse(output, 500, "Internal Server Error", "text/plain", "Storage unavailable".toByteArray())
                return false
            }
            activeTempFiles.add(rawBodyFile.absolutePath)
            sendContinueIfExpected(headers, output)
            val uploadDeadlineMs = SystemClock.elapsedRealtime() + MAX_UPLOAD_DURATION_MS
            val uploadReadOk = readFixedToFile(input, contentLength, rawBodyFile, socket, uploadDeadlineMs)
            if (uploadReadOk == BodyReadStatus.TIMEOUT) {
                writeHttpResponse(output, 408, "Request Timeout", "text/plain", "Upload timed out".toByteArray())
                postStatus("Upload timed out", activeGen)
                return true
            }
            if (uploadReadOk != BodyReadStatus.OK) {
                writeHttpResponse(output, 400, "Bad Request", "text/plain", "Incomplete upload".toByteArray())
                return true
            }

            val contentType = headers["content-type"].orEmpty()
            var target = (headers["x-aura-target"] ?: queryParams["target"] ?: "wallpaper").lowercase(Locale.US)
            var pkg = headers["x-aura-package"] ?: queryParams["pkg"].orEmpty()
            var imageFile: File = rawBodyFile

            if (contentType.lowercase(Locale.US).contains("multipart/form-data")) {
                val boundary = extractMultipartBoundary(contentType)
                if (boundary == null || !isValidMultipartBoundary(boundary)) {
                    writeHttpResponse(output, 400, "Bad Request", "text/plain", "Invalid or short multipart boundary".toByteArray())
                    postStatus("Upload failed: invalid multipart header", activeGen)
                    return true
                }
                val outImg = runCatching {
                    File.createTempFile("drop_upload_", ".img", appContext.cacheDir)
                }.getOrNull()
                if (outImg == null) {
                    writeHttpResponse(output, 500, "Internal Server Error", "text/plain", "Unable to allocate temp upload file".toByteArray())
                    postStatus("Upload failed: temp storage error", activeGen)
                    return true
                }
                activeTempFiles.add(outImg.absolutePath)
                extractedImageFile = outImg
                val parsed = try {
                    parseMultipartUploadFromFile(rawBodyFile, boundary, outImg)
                } catch (_: Throwable) {
                    writeHttpResponse(output, 500, "Internal Server Error", "text/plain", "Failed reading uploaded file".toByteArray())
                    postStatus("Upload failed: I/O error", activeGen)
                    return true
                }
                if (parsed == null) {
                    writeHttpResponse(output, 400, "Bad Request", "text/plain", "Too many multipart sections".toByteArray())
                    postStatus("Upload rejected: excessive multipart sections", activeGen)
                    return true
                }
                if (parsed.target != null) target = parsed.target.lowercase(Locale.US)
                if (parsed.pkg != null) pkg = parsed.pkg
                if (!parsed.hasImage) {
                    writeHttpResponse(output, 400, "Bad Request", "text/plain", "Missing image part in multipart upload".toByteArray())
                    postStatus("Upload failed: missing image data", activeGen)
                    return true
                }
                if (outImg.length() > MAX_UPLOAD_BYTES.toLong()) {
                    writeHttpResponse(output, 413, "Payload Too Large", "text/plain", "Max file size is 8 MB".toByteArray())
                    postStatus("Rejected: file exceeds 8 MB limit", activeGen)
                    return true
                }
                imageFile = outImg
            }

            if (target != "wallpaper" && target != "banner") {
                writeHttpResponse(output, 400, "Bad Request", "text/plain", "Invalid upload target (expected wallpaper or banner)".toByteArray())
                postStatus("Upload rejected: invalid target", activeGen)
                return true
            }

            if (target == "banner") {
                val safePkg = sanitizePackageName(pkg)
                if (safePkg.isEmpty()) {
                    writeHttpResponse(output, 400, "Bad Request", "text/plain", "Missing or invalid target app package for banner upload".toByteArray())
                    postStatus("Upload failed: missing target app package", activeGen)
                    return true
                }
                val installedApps = appsProvider?.invoke() ?: apps
                val isKnownApp = installedApps.any { sanitizePackageName(it.packageName) == safePkg }
                if (!isKnownApp) {
                    writeHttpResponse(output, 404, "Not Found", "text/plain", "Target app package is not installed".toByteArray())
                    postStatus("Upload rejected: unknown app package", activeGen)
                    return true
                }
                val bannerDir = File(appContext.filesDir, "custom_banners")
                val destBanner = File(bannerDir, "$safePkg.png")
                if (!destBanner.exists()) {
                    val existingCount = bannerDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.size ?: 0
                    if (existingCount >= MAX_STORED_BANNERS) {
                        writeHttpResponse(output, 507, "Insufficient Storage", "text/plain", "Maximum custom banner limit reached ($MAX_STORED_BANNERS)".toByteArray())
                        postStatus("Upload rejected: custom banner limit reached", activeGen)
                        return true
                    }
                }
            }

            if (!hasValidImageMagic(imageFile)) {
                writeHttpResponse(output, 415, "Unsupported Media Type", "text/plain", "Only JPEG, PNG, or WebP images are supported".toByteArray())
                postStatus("Rejected: invalid image format", activeGen)
                return true
            }

            val saved = synchronized(uploadDecodeLock) {
                processAndSaveImageFile(target, pkg, imageFile, activeGen)
            }
            if (saved == null) {
                writeHttpResponse(output, 400, "Bad Request", "text/plain", "Could not decode or save image (check dimensions <= 64MP)".toByteArray())
                postStatus("Upload failed: unable to process image", activeGen)
            } else {
                val msg = if (target == "banner") {
                    "Updated banner for ${sanitizePackageName(pkg)}"
                } else {
                    "Applied uploaded Cinema wallpaper"
                }
                writeHttpResponse(output, 200, "OK", "text/plain; charset=utf-8", msg.toByteArray())
                postStatus(msg, activeGen)
            }
            return true
        } finally {
            extractedImageFile?.let {
                runCatching { it.delete() }
                activeTempFiles.remove(it.absolutePath)
            }
            rawBodyFile?.let {
                runCatching { it.delete() }
                activeTempFiles.remove(it.absolutePath)
            }
            uploadSemaphore.release()
        }
    }

    private fun processAndSaveImageFile(target: String, rawPkg: String, imageFile: File, activeGen: Int): File? {
        if (sessionGen.get() != activeGen) return null
        val isBanner = target == "banner"
        val maxW = if (isBanner) 640 else 1920
        val maxH = if (isBanner) 360 else 1080
        val decoded = decodeDownscaledBitmapFromFile(imageFile, maxW, maxH, Bitmap.Config.ARGB_8888) ?: return null
        return saveDecodedImageBitmap(decoded, isBanner, rawPkg, activeGen)
    }

    private fun saveDecodedImageBitmap(decoded: Bitmap, isBanner: Boolean, rawPkg: String, activeGen: Int): File? {
        return try {
            if (sessionGen.get() != activeGen) return null
            if (isBanner) {
                val safePkg = sanitizePackageName(rawPkg)
                if (safePkg.isEmpty()) return null
                val dir = File(appContext.filesDir, "custom_banners").apply { mkdirs() }
                val dest = File(dir, "$safePkg.png")
                if (!dest.exists()) {
                    val existingCount = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.size ?: 0
                    if (existingCount >= MAX_STORED_BANNERS) return null
                }
                val tmp = File.createTempFile("bn_${safePkg}_", ".tmp", dir)
                var moved = false
                try {
                    if (!isStrictlyInside(dir, dest) || !isStrictlyInside(dir, tmp)) return null
                    val ok = FileOutputStream(tmp).use { out ->
                        decoded.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                    if (!ok) return null
                    if (!tmp.renameTo(dest)) {
                        if (dest.exists()) runCatching { dest.delete() }
                        if (!tmp.renameTo(dest)) return null
                    }
                    moved = true
                } finally {
                    if (!moved && tmp.exists()) runCatching { tmp.delete() }
                }
                mainHandler.post {
                    if (sessionGen.get() == activeGen) onBannerUploaded(safePkg, dest)
                }
                dest
            } else {
                val dir = File(appContext.filesDir, "custom_wallpapers").apply { mkdirs() }
                val filename = "wallpaper_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.png"
                val dest = File(dir, filename)
                val tmp = File(dir, "$filename.tmp")
                var moved = false
                try {
                    if (!isStrictlyInside(dir, dest) || !isStrictlyInside(dir, tmp)) return null
                    val ok = FileOutputStream(tmp).use { out ->
                        decoded.compress(Bitmap.CompressFormat.PNG, 92, out)
                    }
                    if (!ok) return null
                    if (!tmp.renameTo(dest)) {
                        if (dest.exists()) runCatching { dest.delete() }
                        if (!tmp.renameTo(dest)) return null
                    }
                    moved = true
                } finally {
                    if (!moved && tmp.exists()) runCatching { tmp.delete() }
                }
                pruneOldWallpapers(dir, keepCount = MAX_STORED_WALLPAPERS, excludeFile = dest)
                mainHandler.post {
                    if (sessionGen.get() == activeGen) onWallpaperUploaded(dest)
                }
                dest
            }
        } catch (_: Throwable) {
            null
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    private fun extractWallpaperFileName(uri: String?): String? {
        val raw = uri?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val path = runCatching { android.net.Uri.parse(raw).path }.getOrNull() ?: raw
        return File(path).name.takeIf { it.isNotBlank() }
    }

    private fun pruneOldWallpapers(dir: File, keepCount: Int, excludeFile: File? = null) {
        runCatching {
            val protectedNames = HashSet<String>()
            excludeFile?.name?.let { protectedNames.add(it) }
            store?.let { prefs ->
                extractWallpaperFileName(prefs.loadGlassConfig().customWallpaperUri)?.let { protectedNames.add(it) }
                prefs.loadProfiles().forEach { profile ->
                    extractWallpaperFileName(profile.glassConfig.customWallpaperUri)?.let { protectedNames.add(it) }
                }
            }
            val files = dir.listFiles { f ->
                f.isFile && f.name.startsWith("wallpaper_") && f.name.endsWith(".png") &&
                    f.name !in protectedNames
            } ?: return
            val keepOther = if (excludeFile != null) (keepCount - 1).coerceAtLeast(0) else keepCount
            if (files.size <= keepOther) return
            files.sortedByDescending { it.lastModified() }
                .drop(keepOther)
                .forEach { old -> runCatching { old.delete() } }
        }
    }

    @SuppressLint("ExifInterface")
    private fun decodeDownscaledBitmapFromFile(
        file: File,
        maxW: Int,
        maxH: Int,
        preferredConfig: Bitmap.Config
    ): Bitmap? {
        return try {
            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (!isAllowedImageDimensions(bounds.outWidth, bounds.outHeight)) return null

            val rotated90 = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            val orientedW = if (rotated90) bounds.outHeight else bounds.outWidth
            val orientedH = if (rotated90) bounds.outWidth else bounds.outHeight

            val sample = computeSafeSampleSize(orientedW, orientedH, maxW, maxH)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = preferredConfig
            }
            val decoded = try {
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: OutOfMemoryError) {
                val fallbackOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, fallbackOpts)
            } ?: return null
            val raw = applyExifOrientation(decoded, orientation)
            if (raw.width <= maxW && raw.height <= maxH) {
                return raw
            }
            val ratio = min(maxW.toFloat() / raw.width, maxH.toFloat() / raw.height)
            val targetW = (raw.width * ratio).roundToInt().coerceAtLeast(1)
            val targetH = (raw.height * ratio).roundToInt().coerceAtLeast(1)
            val scaled = try {
                Bitmap.createScaledBitmap(raw, targetW, targetH, true)
            } catch (t: Throwable) {
                if (!raw.isRecycled) raw.recycle()
                throw t
            }
            if (scaled !== raw && !raw.isRecycled) raw.recycle()
            scaled
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("ExifInterface")
    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) {
            return src
        }
        val matrix = Matrix().apply {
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
                    postRotate(270f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                else -> return src
            }
        }
        val transformed = try {
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        } catch (_: Throwable) {
            return src
        }
        if (transformed !== src && !src.isRecycled) src.recycle()
        return transformed
    }

    private fun postStatus(msg: String, activeGen: Int) {
        mainHandler.post {
            if (sessionGen.get() == activeGen) onStatus(msg)
        }
    }

    private sealed class LineReadResult {
        data class Line(val text: String) : LineReadResult()
        object Eof : LineReadResult()
        object TooLong : LineReadResult()
        object Timeout : LineReadResult()
    }

    private enum class BodyReadStatus {
        OK,
        INCOMPLETE,
        TIMEOUT
    }

    private fun readLineCrlfStrict(input: InputStream, socket: Socket, deadlineMs: Long): LineReadResult {
        val out = ByteArrayOutputStream()
        var prevCr = false
        var bytesSinceTimeoutSync = 0
        val initialRemaining = (deadlineMs - SystemClock.elapsedRealtime()).toInt()
        if (initialRemaining <= 0) return LineReadResult.Timeout
        runCatching { socket.soTimeout = initialRemaining.coerceAtMost(CLIENT_TIMEOUT_MS) }

        while (true) {
            if (bytesSinceTimeoutSync >= 256) {
                bytesSinceTimeoutSync = 0
                val remaining = (deadlineMs - SystemClock.elapsedRealtime()).toInt()
                if (remaining <= 0) return LineReadResult.Timeout
                runCatching { socket.soTimeout = remaining.coerceAtMost(CLIENT_TIMEOUT_MS) }
            }
            val b = try {
                input.read()
            } catch (_: java.net.SocketTimeoutException) {
                return LineReadResult.Timeout
            }
            if (b == -1) {
                return if (out.size() == 0) LineReadResult.Eof else LineReadResult.Line(out.toString("UTF-8"))
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (prevCr && bytes.isNotEmpty() && bytes[bytes.lastIndex] == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return LineReadResult.Line(String(bytes, 0, len, Charsets.UTF_8))
            }
            prevCr = b == '\r'.code
            out.write(b)
            bytesSinceTimeoutSync++
            if (out.size() > 16 * 1024) return LineReadResult.TooLong
        }
    }

    private fun readFixedBytes(input: InputStream, length: Int, socket: Socket, deadlineMs: Long): ByteArray? {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val remainingMs = (deadlineMs - SystemClock.elapsedRealtime()).toInt()
            if (remainingMs <= 0) return null
            runCatching { socket.soTimeout = remainingMs.coerceAtMost(CLIENT_TIMEOUT_MS) }
            val read = try {
                input.read(buf, offset, length - offset)
            } catch (_: java.net.SocketTimeoutException) {
                return null
            }
            if (read <= 0) return null
            offset += read
        }
        return buf
    }

    private fun readFixedToFile(
        input: InputStream,
        length: Int,
        dest: File,
        socket: Socket,
        deadlineMs: Long
    ): BodyReadStatus {
        val buf = ByteArray(16 * 1024)
        var remaining = length
        return try {
            FileOutputStream(dest).use { out ->
                while (remaining > 0) {
                    val remainingMs = (deadlineMs - SystemClock.elapsedRealtime()).toInt()
                    if (remainingMs <= 0) return BodyReadStatus.TIMEOUT
                    runCatching { socket.soTimeout = remainingMs.coerceAtMost(CLIENT_TIMEOUT_MS) }
                    val toRead = min(buf.size, remaining)
                    val read = try {
                        input.read(buf, 0, toRead)
                    } catch (_: java.net.SocketTimeoutException) {
                        return BodyReadStatus.TIMEOUT
                    }
                    if (read <= 0) return BodyReadStatus.INCOMPLETE
                    out.write(buf, 0, read)
                    remaining -= read
                }
                out.flush()
            }
            BodyReadStatus.OK
        } catch (_: Throwable) {
            BodyReadStatus.INCOMPLETE
        }
    }

    private fun hasValidImageMagic(file: File): Boolean {
        val header = ByteArray(12)
        val read = runCatching {
            FileInputStream(file).use { fis ->
                var total = 0
                while (total < header.size) {
                    val r = fis.read(header, total, header.size - total)
                    if (r <= 0) break
                    total += r
                }
                total
            }
        }.getOrDefault(0)
        return read > 0 && hasValidImageMagic(if (read == header.size) header else header.copyOf(read))
    }

    private fun writeHttpResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: List<String> = emptyList(),
        cspNonce: String? = null
    ) {
        val isHtml = contentType.startsWith("text/html", ignoreCase = true)
        val headerBuilder = StringBuilder()
        headerBuilder.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        headerBuilder.append("Content-Type: ").append(contentType).append("\r\n")
        headerBuilder.append("Content-Length: ").append(body.size).append("\r\n")
        headerBuilder.append("Cache-Control: no-store\r\n")
        headerBuilder.append("Pragma: no-cache\r\n")
        buildSecurityHeaders(isHtml, cspNonce).forEach { headerBuilder.append(it).append("\r\n") }
        extraHeaders.forEach { headerBuilder.append(it).append("\r\n") }
        headerBuilder.append("Connection: close\r\n\r\n")
        output.write(headerBuilder.toString().toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private data class StreamingMultipartResult(
        val target: String?,
        val pkg: String?,
        val hasImage: Boolean
    )

    private fun isValidRfc7578BoundaryAt(raf: RandomAccessFile, fileLen: Long, pos: Long, markerLen: Int): Pair<Boolean, Boolean> {
        val validPrefix = if (pos == 0L) {
            true
        } else if (pos >= 2L) {
            val prev = ByteArray(2)
            raf.seek(pos - 2L)
            raf.readFully(prev)
            prev[0] == '\r'.code.toByte() && prev[1] == '\n'.code.toByte()
        } else {
            false
        }
        if (!validPrefix) return false to false
        val afterPos = pos + markerLen
        if (afterPos + 2L > fileLen) return false to false
        val next = ByteArray(2)
        raf.seek(afterPos)
        raf.readFully(next)
        val isCrlf = next[0] == '\r'.code.toByte() && next[1] == '\n'.code.toByte()
        val isClosing = next[0] == '-'.code.toByte() && next[1] == '-'.code.toByte()
        return (isCrlf || isClosing) to isClosing
    }

    private fun findMarkerOffsetsInFile(file: File, marker: ByteArray): List<Long>? {
        val offsets = mutableListOf<Long>()
        if (marker.isEmpty()) return offsets
        val maxMarkers = MAX_MULTIPART_PARTS + 2
        val chunkSize = 64 * 1024
        val overlap = (marker.size - 1).coerceAtLeast(0)
        val buf = ByteArray(chunkSize + overlap)
        var carried = 0
        var fileOffset = 0L
        val fileLen = file.length()
        RandomAccessFile(file, "r").use { verifier ->
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buf, carried, chunkSize)
                    if (read <= 0) break
                    val total = carried + read
                    val limit = total - marker.size
                    var i = 0
                    while (i <= limit) {
                        var j = 0
                        while (j < marker.size && buf[i + j] == marker[j]) j++
                        if (j == marker.size) {
                            val candidatePos = fileOffset - carried + i
                            val (valid, isClosing) = isValidRfc7578BoundaryAt(verifier, fileLen, candidatePos, marker.size)
                            if (valid) {
                                offsets.add(candidatePos)
                                if (offsets.size > maxMarkers) return null
                                if (isClosing) return offsets
                                i += marker.size
                            } else {
                                i += 1
                            }
                        } else {
                            i++
                        }
                    }
                    fileOffset += read
                    if (overlap > 0 && total >= overlap) {
                        System.arraycopy(buf, total - overlap, buf, 0, overlap)
                        carried = overlap
                    } else if (overlap > 0) {
                        carried = total
                    } else {
                        carried = 0
                    }
                }
            }
        }
        return offsets
    }

    private fun sendContinueIfExpected(headers: Map<String, String>, output: OutputStream) {
        if (headers["expect"].equals("100-continue", ignoreCase = true)) {
            runCatching {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }
        }
    }

    private fun parseMultipartUploadFromFile(
        rawFile: File,
        boundary: String,
        outImageFile: File
    ): StreamingMultipartResult? {
        val marker = "--$boundary".toByteArray(Charsets.ISO_8859_1)
        val headerSep = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        val offsets = findMarkerOffsetsInFile(rawFile, marker) ?: return null
        var target: String? = null
        var pkg: String? = null
        var hasImage = false

        RandomAccessFile(rawFile, "r").use { raf ->
            val maxHeaderWindow = 8 * 1024
            val copyBuf = ByteArray(16 * 1024)
            for (idx in 0 until offsets.size - 1) {
                val partStart = offsets[idx] + marker.size
                val nextPos = offsets[idx + 1]
                if (nextPos <= partStart) continue
                val probeLen = min(maxHeaderWindow.toLong(), nextPos - partStart).toInt()
                val headerBuf = ByteArray(probeLen)
                raf.seek(partStart)
                raf.readFully(headerBuf)
                val relHeaderEnd = indexOfBytes(headerBuf, headerSep, 0)
                if (relHeaderEnd < 0) continue
                val hdr = String(headerBuf, 0, relHeaderEnd, Charsets.ISO_8859_1)
                val bodyStart = partStart + relHeaderEnd + 4L
                var bodyEnd = nextPos
                if (bodyEnd >= bodyStart + 2L) {
                    val tail = ByteArray(2)
                    raf.seek(bodyEnd - 2L)
                    raf.readFully(tail)
                    if (tail[0] == '\r'.code.toByte() && tail[1] == '\n'.code.toByte()) {
                        bodyEnd -= 2L
                    }
                }
                if (bodyEnd <= bodyStart) continue
                val bodyLen = bodyEnd - bodyStart
                when (extractContentDispositionName(hdr)) {
                    "target" -> if (bodyLen <= 128L) {
                        val b = ByteArray(bodyLen.toInt())
                        raf.seek(bodyStart)
                        raf.readFully(b)
                        target = String(b, Charsets.UTF_8).trim()
                    }
                    "pkg" -> if (bodyLen <= 512L) {
                        val b = ByteArray(bodyLen.toInt())
                        raf.seek(bodyStart)
                        raf.readFully(b)
                        pkg = String(b, Charsets.UTF_8).trim()
                    }
                    "file", "image" -> {
                        raf.seek(bodyStart)
                        var remaining = bodyLen
                        FileOutputStream(outImageFile).use { out ->
                            while (remaining > 0L) {
                                val step = min(copyBuf.size.toLong(), remaining).toInt()
                                val r = raf.read(copyBuf, 0, step)
                                if (r <= 0) break
                                out.write(copyBuf, 0, r)
                                remaining -= r
                            }
                            out.flush()
                        }
                        hasImage = remaining == 0L
                    }
                }
            }
        }
        return StreamingMultipartResult(target, pkg, hasImage)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, fromIndex: Int): Int {
        if (needle.isEmpty() || fromIndex < 0) return -1
        val limit = haystack.size - needle.size
        var i = fromIndex
        while (i <= limit) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    private fun extractMultipartBoundary(contentType: String): String? {
        val match = Regex("""boundary=(?:"([^"]+)"|([^;\s]+))""", RegexOption.IGNORE_CASE)
            .find(contentType) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }.trim().ifEmpty { null }
    }

    companion object {
        const val DEFAULT_PORT = 8472
        const val SESSION_PIN_LENGTH = 6
        const val MAX_UPLOAD_BYTES = 8 * 1024 * 1024
        const val MAX_MULTIPART_OVERHEAD_BYTES = 64 * 1024
        const val MAX_BACKUP_BYTES = 256 * 1024
        const val MAX_PIN_ATTEMPTS = 5
        const val PIN_LOCKOUT_MS = 60_000L
        const val MAX_PIN_LOCKOUT_MS = 15 * 60_000L
        const val MAX_STORED_WALLPAPERS = 3
        const val MAX_STORED_BANNERS = 120
        const val MAX_MULTIPART_PARTS = 16
        const val MAX_IMAGE_DIMENSION = 16_384
        const val MAX_IMAGE_PIXELS = 64_000_000L
        const val INACTIVITY_TIMEOUT_MS = 15L * 60_000L
        private const val MAX_TRACKED_PIN_CLIENTS = 64
        private const val GLOBAL_PIN_LOCKOUT_THRESHOLD = 10
        private const val GLOBAL_PIN_ROTATE_THRESHOLD = 15
        private const val MAX_HEADERS = 64
        private val STRICT_CONTENT_LENGTH_REGEX = Regex("^[0-9]+$")
        private val SINGLETON_SECURITY_HEADERS = setOf(
            "host", "origin", "sec-fetch-site", "x-aura-pin", "content-length", "content-type"
        )

        internal fun parseStrictContentLength(raw: String?): Long {
            val trimmed = raw?.trim() ?: return -1L
            if (!STRICT_CONTENT_LENGTH_REGEX.matches(trimmed)) return -1L
            return trimmed.toLongOrNull() ?: -1L
        }

        internal fun extractContentDispositionName(partHeaders: String): String? {
            val dispositionLine = partHeaders.lineSequence()
                .firstOrNull { it.trimStart().startsWith("content-disposition:", ignoreCase = true) }
                ?: return null
            val colonIdx = dispositionLine.indexOf(':')
            if (colonIdx < 0) return null
            val value = dispositionLine.substring(colonIdx + 1)
            var i = 0
            val n = value.length
            while (i < n && value[i] != ';') i++
            while (i < n) {
                if (value[i] == ';') i++
                while (i < n && value[i].isWhitespace()) i++
                if (i >= n) break
                val keyStart = i
                while (i < n && value[i] != '=' && value[i] != ';') i++
                val key = value.substring(keyStart, i).trim().lowercase(Locale.US)
                if (i >= n || value[i] == ';') continue
                i++
                while (i < n && value[i].isWhitespace()) i++
                val paramVal = if (i < n && value[i] == '"') {
                    i++
                    val sb = StringBuilder()
                    while (i < n && value[i] != '"') {
                        if (value[i] == '\\' && i + 1 < n) {
                            i++
                        }
                        sb.append(value[i])
                        i++
                    }
                    if (i < n && value[i] == '"') i++
                    sb.toString()
                } else {
                    val valStart = i
                    while (i < n && value[i] != ';') i++
                    value.substring(valStart, i).trim()
                }
                if (key == "name") return paramVal
                while (i < n && value[i] != ';') i++
            }
            return null
        }
        private const val MAX_CONCURRENT_CLIENTS = 4
        private const val MAX_CONCURRENT_PER_IP = 2
        private const val CLIENT_TIMEOUT_MS = 10_000
        private const val MAX_UPLOAD_DURATION_MS = 30_000L
        private const val STATIC_CSP_HEADER =
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src blob: data:; connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
        private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        internal fun encodeBase64NoWrap(bytes: ByteArray): String {
            val out = StringBuilder(((bytes.size + 2) / 3) * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i++].toInt() and 0xFF
                val hasB1 = i < bytes.size
                val b1 = if (hasB1) bytes[i++].toInt() and 0xFF else 0
                val hasB2 = i < bytes.size
                val b2 = if (hasB2) bytes[i++].toInt() and 0xFF else 0
                out.append(BASE64_ALPHABET[b0 ushr 2])
                out.append(BASE64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                out.append(if (hasB1) BASE64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
                out.append(if (hasB2) BASE64_ALPHABET[b2 and 0x3F] else '=')
            }
            return out.toString()
        }

        internal fun generateCspNonce(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return encodeBase64NoWrap(bytes)
        }

        internal fun buildSecurityHeaders(isHtml: Boolean, cspNonce: String? = null): List<String> {
            val base = mutableListOf(
                "X-Content-Type-Options: nosniff",
                "X-Frame-Options: DENY",
                "Referrer-Policy: no-referrer"
            )
            if (isHtml) {
                val safeNonce = cspNonce?.trim()?.takeIf { it.isNotEmpty() }
                if (safeNonce != null) {
                    base.add(
                        "Content-Security-Policy: default-src 'none'; script-src 'nonce-$safeNonce'; style-src 'nonce-$safeNonce'; img-src blob: data:; connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"
                    )
                } else {
                    base.add(STATIC_CSP_HEADER)
                }
            }
            return base
        }

        internal fun isValidMultipartBoundary(boundary: String?): Boolean {
            if (boundary.isNullOrBlank()) return false
            if (boundary.length !in 8..70) return false
            return boundary.none { it == '\r' || it == '\n' }
        }

        internal fun isAllowedImageDimensions(width: Int, height: Int): Boolean {
            if (width <= 0 || height <= 0) return false
            if (width > MAX_IMAGE_DIMENSION || height > MAX_IMAGE_DIMENSION) return false
            return width.toLong() * height.toLong() <= MAX_IMAGE_PIXELS
        }

        internal fun computeSafeSampleSize(orientedW: Int, orientedH: Int, maxW: Int, maxH: Int): Int {
            if (orientedW <= 0 || orientedH <= 0 || maxW <= 0 || maxH <= 0) return 1
            var sample = 1L
            val w = orientedW.toLong()
            val h = orientedH.toLong()
            val mw = maxW.toLong()
            val mh = maxH.toLong()
            while (sample < 64L && (w / (sample * 2L) >= mw || h / (sample * 2L) >= mh)) {
                sample *= 2L
            }
            val limW = (mw * 3L) / 2L
            val limH = (mh * 3L) / 2L
            while (sample < 64L && w / sample > limW && h / sample > limH) {
                sample *= 2L
            }
            return sample.toInt().coerceIn(1, 64)
        }

        internal fun computeBackoffLockoutMs(lockoutStrikes: Int): Long {
            val shift = (lockoutStrikes - 1).coerceIn(0, 4)
            return (PIN_LOCKOUT_MS shl shift).coerceAtMost(MAX_PIN_LOCKOUT_MS)
        }

        internal fun isAllowedOriginAndFetchSite(
            originHeader: String?,
            secFetchSiteHeader: String?,
            hostHeader: String?,
            requireOriginOrFetchSite: Boolean = false
        ): Boolean {
            val fetchSite = secFetchSiteHeader?.trim()?.lowercase(Locale.US)
            val origin = originHeader?.trim()
            if (requireOriginOrFetchSite && fetchSite.isNullOrEmpty() && origin.isNullOrEmpty()) {
                return false
            }
            if (!fetchSite.isNullOrEmpty() && fetchSite != "same-origin") {
                return false
            }
            if (!origin.isNullOrEmpty()) {
                val uri = runCatching { java.net.URI(origin) }.getOrNull() ?: return false
                val scheme = uri.scheme?.lowercase(Locale.US)
                if (scheme != "http" && scheme != "https") return false
                val originAuthority = uri.rawAuthority?.lowercase(Locale.US) ?: return false
                val host = hostHeader?.trim()?.lowercase(Locale.US)
                if (!host.isNullOrEmpty()) {
                    if (originAuthority != host) return false
                } else {
                    if (!isAllowedHostHeader(originAuthority, requireNonBlank = true)) return false
                    if (!isPrivateOrLocalAuthority(originAuthority)) return false
                }
            }
            return true
        }

        private fun isPrivateOrLocalAuthority(authority: String): Boolean {
            val hostOnly = if (authority.startsWith("[")) {
                authority.substringBefore(']') + "]"
            } else {
                authority.substringBefore(':')
            }.lowercase(Locale.US)
            if (hostOnly == "localhost" || hostOnly == "127.0.0.1" || hostOnly == "[::1]") return true
            if (LOCAL_MDNS_HOST_REGEX.matches(hostOnly)) return true
            if (IPV4_HOST_REGEX.matches(hostOnly)) {
                val octets = hostOnly.split('.').mapNotNull { it.toIntOrNull() }
                if (octets.size != 4) return false
                return octets[0] == 10 ||
                    (octets[0] == 172 && octets[1] in 16..31) ||
                    (octets[0] == 192 && octets[1] == 168) ||
                    (octets[0] == 169 && octets[1] == 254)
            }
            if (IPV6_HOST_REGEX.matches(hostOnly)) {
                val bare = hostOnly.removePrefix("[").removeSuffix("]").substringBefore("%25")
                if (!isStrictIpv6Literal(bare)) return false
                val addr = runCatching { InetAddress.getByName(bare) }.getOrNull() ?: return false
                return isAllowedLanAddress(addr)
            }
            return false
        }

        private val secureRandom = SecureRandom()

        fun generateSessionPin(digits: Int = 4): String {
            val safeDigits = digits.coerceIn(4, 8)
            var bound = 1
            repeat(safeDigits) { bound *= 10 }
            return String.format(Locale.US, "%0${safeDigits}d", secureRandom.nextInt(bound))
        }

        private val IPV4_HOST_REGEX = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")
        private val IPV6_HOST_REGEX = Regex("""^\[[0-9a-fA-F:]+(?:%25[0-9a-zA-Z._~-]+)?\]$""")
        private val PORT_SUFFIX_REGEX = Regex("""^:\d{1,5}$""")
        private val LOCAL_MDNS_HOST_REGEX = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.local$""")

        /**
         * Guards against LAN DNS-rebinding attacks by rejecting arbitrary external domain Host headers
         * while allowing direct IPv4/IPv6 LAN addresses, localhost, and .local mDNS names.
         */
        internal fun isStrictIpv6Literal(addr: String): Boolean {
            if (addr.isEmpty() || !addr.contains(':') || addr.contains(":::")) return false
            if (addr.startsWith(":") && !addr.startsWith("::")) return false
            if (addr.endsWith(":") && !addr.endsWith("::")) return false
            val doubleColonParts = addr.split("::")
            if (doubleColonParts.size > 2) return false
            fun isValidHexGroup(g: String): Boolean =
                g.length in 1..4 && g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            return if (doubleColonParts.size == 1) {
                val groups = addr.split(':')
                groups.size == 8 && groups.all(::isValidHexGroup)
            } else {
                val left = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
                val right = if (doubleColonParts[1].isEmpty()) emptyList() else doubleColonParts[1].split(':')
                (left.size + right.size) <= 7 && left.all(::isValidHexGroup) && right.all(::isValidHexGroup)
            }
        }

        internal fun canonicalizeIpHost(host: String): String? {
            val trimmed = host.trim().lowercase(Locale.US)
            if (IPV4_HOST_REGEX.matches(trimmed)) return trimmed
            if (IPV6_HOST_REGEX.matches(trimmed)) {
                val inner = trimmed.removePrefix("[").removeSuffix("]")
                val addrPart = inner.substringBefore("%25")
                if (!isStrictIpv6Literal(addrPart)) return null
                val bytes = runCatching { InetAddress.getByName(addrPart).address }.getOrNull() ?: return null
                val canonical = runCatching {
                    InetAddress.getByAddress(bytes).hostAddress?.lowercase(Locale.US)
                }.getOrNull() ?: return null
                return "[$canonical]"
            }
            return null
        }

        fun isAllowedHostHeader(
            rawHost: String?,
            requireNonBlank: Boolean = false,
            expectedHost: String? = null,
            expectedPort: Int? = null,
            allowedHosts: Set<String> = emptySet(),
            isLoopbackClient: Boolean = true
        ): Boolean {
            val trimmed = rawHost?.trim().orEmpty()
            if (trimmed.isEmpty()) return !requireNonBlank
            var explicitPort: Int? = null
            val hostOnly = if (trimmed.startsWith("[")) {
                val closeIdx = trimmed.indexOf(']')
                if (closeIdx < 0) return false
                val trailing = trimmed.substring(closeIdx + 1)
                if (trailing.isNotEmpty()) {
                    if (!PORT_SUFFIX_REGEX.matches(trailing)) return false
                    explicitPort = trailing.substring(1).toIntOrNull() ?: return false
                    if (explicitPort !in 1..65535) return false
                }
                trimmed.substring(0, closeIdx + 1)
            } else {
                val colonIdx = trimmed.indexOf(':')
                if (colonIdx >= 0) {
                    val trailing = trimmed.substring(colonIdx)
                    if (!PORT_SUFFIX_REGEX.matches(trailing)) return false
                    explicitPort = trailing.substring(1).toIntOrNull() ?: return false
                    if (explicitPort !in 1..65535) return false
                    trimmed.substring(0, colonIdx)
                } else {
                    trimmed
                }
            }.lowercase(Locale.US)

            if (expectedPort != null && expectedPort > 0) {
                if (expectedPort != 80) {
                    if (explicitPort != expectedPort) return false
                } else if (explicitPort != null && explicitPort != 80) {
                    return false
                }
            }

            val isLocalOrMdns = hostOnly == "localhost" || LOCAL_MDNS_HOST_REGEX.matches(hostOnly)
            val isValidIpv6 = IPV6_HOST_REGEX.matches(hostOnly) &&
                isStrictIpv6Literal(hostOnly.removePrefix("[").removeSuffix("]").substringBefore("%25"))
            val isIpLiteral = IPV4_HOST_REGEX.matches(hostOnly) || isValidIpv6
            if (!isLocalOrMdns && !isIpLiteral) return false

            val canonicalIncoming = canonicalizeIpHost(hostOnly)
            val canonicalLoopbackV6 = canonicalizeIpHost("[::1]")
            val isLoopbackLiteral = hostOnly == "localhost" ||
                hostOnly == "127.0.0.1" ||
                (canonicalIncoming != null && canonicalIncoming == canonicalLoopbackV6)
            if (isLoopbackLiteral && !isLoopbackClient) {
                return false
            }

            val pinnedHosts = LinkedHashSet<String>()
            expectedHost?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }?.let { pinnedHosts.add(it) }
            allowedHosts.forEach { h ->
                h.trim().lowercase(Locale.US).takeIf { it.isNotEmpty() }?.let { pinnedHosts.add(it) }
            }
            if (pinnedHosts.isNotEmpty()) {
                // Reject arbitrary .local mDNS hostnames when pinned to device hosts
                if (!isIpLiteral && hostOnly != "localhost" && hostOnly !in pinnedHosts) {
                    return false
                }
                if (!isLoopbackLiteral) {
                    val matched = pinnedHosts.any { allowed ->
                        hostOnly == allowed ||
                            (canonicalIncoming != null && canonicalIncoming == canonicalizeIpHost(allowed))
                    }
                    if (!matched) return false
                }
            }
            return true
        }

        fun isPinValid(provided: String, expected: String): Boolean {
            if (expected.isEmpty() || provided.length != expected.length) return false
            return MessageDigest.isEqual(
                provided.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
        }

        fun isPinLockedOut(nowMs: Long, lockoutUntilMs: Long): Boolean {
            return lockoutUntilMs > 0L && nowMs < lockoutUntilMs
        }

        fun computeNextPinLockout(failedAttempts: Int, nowMs: Long): Long {
            return if (failedAttempts >= MAX_PIN_ATTEMPTS) nowMs + PIN_LOCKOUT_MS else 0L
        }

        fun parseQueryParamsStrict(query: String): Map<String, String>? {
            if (query.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (pair in query.split("&")) {
                if (pair.isEmpty()) continue
                val eq = pair.indexOf('=')
                val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
                val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
                if (rawKey.isEmpty()) continue
                val decodedKey = try {
                    URLDecoder.decode(rawKey, "UTF-8")
                } catch (_: IllegalArgumentException) {
                    return null
                }
                val decodedVal = try {
                    URLDecoder.decode(rawVal, "UTF-8")
                } catch (_: IllegalArgumentException) {
                    return null
                }
                out[decodedKey] = decodedVal
            }
            return out
        }

        fun isStrictlyInside(baseDir: File, target: File): Boolean {
            return try {
                val basePath = baseDir.canonicalFile.path
                val targetPath = target.canonicalFile.path
                targetPath.startsWith(basePath + File.separator)
            } catch (_: Throwable) {
                false
            }
        }

        fun sanitizePackageName(raw: String): String {
            val cleaned = raw.trim()
                .replace("..", "")
                .replace("[^a-zA-Z0-9._-]".toRegex(), "_")
                .trim('_', '.')
                .take(128)
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "" else cleaned
        }

        fun hasValidImageMagic(bytes: ByteArray): Boolean {
            if (bytes.size < 12) return false
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
                return true
            }
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte() && bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
            ) {
                return true
            }
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
            ) {
                return true
            }
            return false
        }

        internal fun isAllowedLanAddress(addr: InetAddress?): Boolean {
            if (addr == null) return false
            if (addr.isLoopbackAddress) return true
            if (addr.isMulticastAddress || addr.isAnyLocalAddress) return false
            if (addr is Inet4Address) {
                val b = addr.address
                if (b.size != 4) return false
                val o0 = b[0].toInt() and 0xFF
                val o1 = b[1].toInt() and 0xFF
                return o0 == 10 ||
                    (o0 == 172 && o1 in 16..31) ||
                    (o0 == 192 && o1 == 168) ||
                    (o0 == 169 && o1 == 254)
            }
            if (addr is Inet6Address) {
                val b = addr.address
                if (b.size != 16) return false
                val first = b[0].toInt() and 0xFF
                // ULA fc00::/7 or link-local fe80::/10
                val isUla = (first and 0xFE) == 0xFC
                return isUla || addr.isLinkLocalAddress
            }
            return false
        }

        internal fun collectLocalLanAddresses(): Set<String> {
            val out = LinkedHashSet<String>()
            out.add("127.0.0.1")
            out.add("[::1]")
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                for (iface in ifaces) {
                    val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
                    if (!up) continue
                    for (addr in runCatching { iface.inetAddresses.toList() }.getOrDefault(emptyList())) {
                        if (addr.isLoopbackAddress || addr.isMulticastAddress || !isAllowedLanAddress(addr)) continue
                        if (addr is Inet4Address) {
                            addr.hostAddress?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                        } else if (addr is Inet6Address) {
                            val raw = addr.hostAddress?.substringBefore('%')?.trim()
                            if (!raw.isNullOrBlank()) {
                                out.add("[$raw]")
                            }
                        }
                    }
                }
            }
            return out
        }

        fun resolveLocalIpv4Address(): String? {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                val preferred = ifaces.sortedBy { iface ->
                    val name = runCatching { iface.name.lowercase(Locale.US) }.getOrDefault("")
                    when {
                        name.startsWith("eth") -> 0
                        name.startsWith("wlan") -> 1
                        else -> 2
                    }
                }
                var fallbackIpv6: String? = null
                for (iface in preferred) {
                    val up = runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)
                    if (!up) continue
                    for (addr in runCatching { iface.inetAddresses.toList() }.getOrDefault(emptyList())) {
                        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) continue
                        if (!isAllowedLanAddress(addr)) continue
                        if (addr is Inet4Address) {
                            return addr.hostAddress
                        } else if (addr is Inet6Address && fallbackIpv6 == null) {
                            val raw = addr.hostAddress?.substringBefore('%')
                            if (!raw.isNullOrBlank()) {
                                fallbackIpv6 = "[$raw]"
                            }
                        }
                    }
                }
                fallbackIpv6
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * 100% self-contained, offline-LAN safe mobile-first dark frosted-glass companion web portal.
         * Delegates to [LocalDropPortalHtml] and never embeds installed apps before PIN auth.
         */
        fun buildPortalHtml(apps: List<AppItem> = emptyList(), cspNonce: String = ""): String =
            LocalDropPortalHtml.build(apps, cspNonce)
    }
}
