package com.auratv.launcher.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.auratv.launcher.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Lightweight zero-key, zero-Play-Services live weather repository using pure HttpURLConnection
 * and Open-Meteo. Supports °C / °F units, WMO weather condition labels, exponential failure
 * backoff with jitter (5m -> 15m -> 30m cap), and 6-hour staleness expiry on persisted weather.
 */
class WeatherRepository(private val store: PrefsStore) {

    data class WeatherSnapshot(
        val tempC: Int,
        val weatherCode: Int?,
        val timestampMs: Long
    )

    companion object {
        const val REFRESH_INTERVAL_MS = 30L * 60L * 1000L  // 30 minutes
        const val STALE_EXPIRY_MS = 6L * 60L * 60L * 1000L // 6 hours
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000
        private const val MAX_TRANSFER_DURATION_MS = 15_000L
        private const val MAX_RESPONSE_CHARS = 65_536
        private const val MAX_CITY_CHARS = 80
        private const val MAX_REDIRECTS = 3
        private val ALLOWED_WEATHER_HOSTS = setOf(
            "api.open-meteo.com",
            "geocoding-api.open-meteo.com",
            "ipwho.is",
            "get.geojs.io",
            "ipapi.co"
        )

        internal fun isAllowedWeatherUrl(urlStr: String): Boolean {
            return try {
                val parsed = URL(urlStr.trim())
                if (!parsed.protocol.equals("https", ignoreCase = true)) return false
                if (parsed.port !in setOf(-1, 443)) return false
                if (parsed.userInfo != null) return false
                val host = parsed.host.lowercase(Locale.ROOT)
                host in ALLOWED_WEATHER_HOSTS
            } catch (_: Throwable) {
                false
            }
        }

        private val BACKOFF_STEPS_MS = longArrayOf(
            5L * 60L * 1000L,   // 5 min
            15L * 60L * 1000L,  // 15 min
            30L * 60L * 1000L   // 30 min cap
        )
        private val USER_AGENT: String get() = "VelvetTV/${BuildConfig.VERSION_NAME} (AndroidTV)"

        fun celsiusToFahrenheit(tempC: Int): Int = ((tempC * 9.0 / 5.0) + 32.0).roundToInt()

        fun formatTemp(tempC: Int?, useFahrenheit: Boolean): String? {
            if (tempC == null) return null
            return if (useFahrenheit) "${celsiusToFahrenheit(tempC)}°F" else "${tempC}°C"
        }

        fun describeWmoCode(code: Int?): String? = when (code) {
            null -> null
            0 -> "Clear"
            1, 2 -> "Partly Cloudy"
            3 -> "Cloudy"
            45, 48 -> "Fog"
            51, 53, 55, 56, 57 -> "Drizzle"
            61, 63, 65, 66, 67 -> "Rain"
            71, 73, 75, 77, 85, 86 -> "Snow"
            80, 81, 82 -> "Showers"
            95, 96, 99 -> "Storm"
            else -> null
        }

        fun formatIdleWeather(
            tempC: Int?,
            weatherCode: Int?,
            city: String?,
            useFahrenheit: Boolean
        ): String? {
            val tempStr = formatTemp(tempC, useFahrenheit) ?: return null
            val parts = ArrayList<String>(3)
            parts.add(tempStr)
            describeWmoCode(weatherCode)?.let { parts.add(it) }
            city?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            return parts.joinToString(" · ")
        }

        fun computeBackoffMs(consecutiveFailures: Int, jitterFraction: Float = 0f): Long {
            if (consecutiveFailures <= 0) return 0L
            val idx = (consecutiveFailures - 1).coerceIn(0, BACKOFF_STEPS_MS.lastIndex)
            val base = BACKOFF_STEPS_MS[idx]
            val clampedJitter = jitterFraction.coerceIn(-0.15f, 0.15f)
            val maxCap = BACKOFF_STEPS_MS.last()
            return (base + (base * clampedJitter).toLong()).coerceIn(60_000L, maxCap)
        }

        fun isCacheFresh(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
            if (timestampMs <= 0L) return false
            val age = nowMs - timestampMs
            return age in 0L until STALE_EXPIRY_MS
        }
    }

    private val refreshMutex = Mutex()
    private val backoffLock = Any()

    private var lastFailedAttemptMs: Long = 0L
    private var consecutiveFailures: Int = 0
    private var activeBackoffMs: Long = 0L

    fun resetRetryBackoff() {
        synchronized(backoffLock) {
            lastFailedAttemptMs = 0L
            consecutiveFailures = 0
            activeBackoffMs = 0L
        }
    }

    fun getCachedTempC(nowMs: Long = System.currentTimeMillis()): Int? {
        val ts = store.loadCachedTempTimestamp()
        if (!isCacheFresh(ts, nowMs)) return null
        return store.loadCachedTempC()
    }

    fun getCachedWeatherCode(nowMs: Long = System.currentTimeMillis()): Int? {
        val ts = store.loadCachedTempTimestamp()
        if (!isCacheFresh(ts, nowMs)) return null
        return store.loadCachedWeatherCode()
    }

    fun getDisplayCity(): String? {
        if (store.loadManualCoordinates() != null) return null
        return store.loadManualCity() ?: store.loadSavedCity()
    }

    fun formatTempC(tempC: Int?): String? = formatTemp(tempC, store.isFahrenheitEnabled())

    fun formatIdleWeatherLabel(tempC: Int? = getCachedTempC()): String? =
        formatIdleWeather(
            tempC = tempC,
            weatherCode = getCachedWeatherCode(),
            city = getDisplayCity(),
            useFahrenheit = store.isFahrenheitEnabled()
        )

    private fun recordFailure() {
        synchronized(backoffLock) {
            consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(10)
            val jitter = (Random.nextFloat() * 0.2f) - 0.1f // ±10% jitter
            activeBackoffMs = computeBackoffMs(consecutiveFailures, jitter)
            lastFailedAttemptMs = SystemClock.elapsedRealtime()
        }
    }

    suspend fun refreshIfNeeded(context: Context, force: Boolean = false): Int? = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val now = System.currentTimeMillis()
            val cached = getCachedTempC(now)
            val lastTs = store.loadCachedTempTimestamp()
            val ageMs = now - lastTs
            if (!force && cached != null && lastTs > 0L && ageMs in 0L until REFRESH_INTERVAL_MS) {
                return@withLock cached
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            val (lastFailed, currentBackoff) = synchronized(backoffLock) {
                lastFailedAttemptMs to activeBackoffMs
            }
            val failedAgeMs = nowElapsed - lastFailed
            if (!force && lastFailed > 0L && currentBackoff > 0L && failedAgeMs in 0L until currentBackoff) {
                return@withLock cached
            }
            if (!isNetworkConnected(context.applicationContext)) {
                return@withLock cached
            }

            val startLocationKey = currentLocationKey()
            val coords = resolveCoordinates()
            if (coords == null) {
                recordFailure()
                return@withLock cached
            }
            val fresh = fetchOpenMeteoWeather(coords.first, coords.second)
            if (fresh != null) {
                resetRetryBackoff()
                if (currentLocationKey() == startLocationKey) {
                    store.saveCachedWeather(fresh.first, fresh.second, System.currentTimeMillis())
                }
                fresh.first
            } else {
                recordFailure()
                cached
            }
        }
    }

    private fun currentLocationKey(): String {
        val manualCoords = store.loadManualCoordinates()
        val manualCity = store.loadManualCity().orEmpty().trim().lowercase(Locale.ROOT)
        return "${manualCoords?.first}:${manualCoords?.second}|$manualCity"
    }

    private fun isNetworkConnected(appContext: Context): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

    private suspend fun resolveCoordinates(): Pair<Double, Double>? {
        store.loadManualCoordinates()?.let { return it }

        store.loadManualCity()?.let { city ->
            store.loadManualCityCoordinates(city)?.let { return it }
            currentCoroutineContext().ensureActive()
            val geocoded = geocodeCity(city) ?: return null
            store.saveManualCityCoordinates(geocoded.first, geocoded.second, city)
            return geocoded
        }

        store.loadSavedCoordinates()?.let { return it }

        currentCoroutineContext().ensureActive()
        val geo = fetchCoordsFromIpWhoIs()
            ?: run {
                currentCoroutineContext().ensureActive()
                fetchCoordsFromGeoJs()
            }
            ?: run {
                currentCoroutineContext().ensureActive()
                fetchCoordsFromIpApi()
            }
        if (geo != null) {
            store.saveCoordinates(geo.first, geo.second, geo.third)
            return geo.first to geo.second
        }
        return null
    }

    private inline fun <T> runCancellable(block: () -> T?): T? = try {
        block()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private suspend fun geocodeCity(city: String): Pair<Double, Double>? = runCancellable {
        val encoded = URLEncoder.encode(city, "UTF-8")
        val body = httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json")
            ?: return@runCancellable null
        val results = JSONObject(body).optJSONArray("results") ?: return@runCancellable null
        if (results.length() == 0) return@runCancellable null
        val first = results.optJSONObject(0) ?: return@runCancellable null
        val lat = first.optDouble("latitude", Double.NaN)
        val lon = first.optDouble("longitude", Double.NaN)
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
            lat to lon
        } else {
            null
        }
    }

    private fun JSONObject.optCleanString(key: String): String =
        if (isNull(key)) "" else optString(key, "").trim()

    private fun sanitizeCity(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = buildString(minOf(raw.length, MAX_CITY_CHARS)) {
            for (ch in raw) {
                if (!ch.isISOControl()) append(ch)
            }
        }.trim()
        val clamped = if (cleaned.length <= MAX_CITY_CHARS) cleaned else cleaned.substring(0, MAX_CITY_CHARS).trim()
        return clamped.ifEmpty { null }
    }

    private suspend fun fetchCoordsFromIpWhoIs(): Triple<Double, Double, String?>? = runCancellable {
        val body = httpGet("https://ipwho.is/") ?: return@runCancellable null
        val obj = JSONObject(body)
        if (obj.has("success") && !obj.optBoolean("success", true)) return@runCancellable null
        val lat = obj.optDouble("latitude", Double.NaN)
        val lon = obj.optDouble("longitude", Double.NaN)
        val city = sanitizeCity(obj.optCleanString("city"))
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
            Triple(lat, lon, city)
        } else {
            null
        }
    }

    private suspend fun fetchCoordsFromGeoJs(): Triple<Double, Double, String?>? = runCancellable {
        val body = httpGet("https://get.geojs.io/v1/ip/geo.json") ?: return@runCancellable null
        val obj = JSONObject(body)
        val lat = obj.optCleanString("latitude").toDoubleOrNull() ?: return@runCancellable null
        val lon = obj.optCleanString("longitude").toDoubleOrNull() ?: return@runCancellable null
        val city = sanitizeCity(obj.optCleanString("city"))
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
            Triple(lat, lon, city)
        } else {
            null
        }
    }

    private suspend fun fetchCoordsFromIpApi(): Triple<Double, Double, String?>? = runCancellable {
        val body = httpGet("https://ipapi.co/json/") ?: return@runCancellable null
        val obj = JSONObject(body)
        val lat = obj.optDouble("latitude", Double.NaN)
        val lon = obj.optDouble("longitude", Double.NaN)
        val city = sanitizeCity(obj.optCleanString("city"))
        if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
            Triple(lat, lon, city)
        } else {
            null
        }
    }

    private suspend fun fetchOpenMeteoWeather(lat: Double, lon: Double): Pair<Int, Int?>? = runCancellable {
        val latStr = String.format(Locale.US, "%.4f", lat)
        val lonStr = String.format(Locale.US, "%.4f", lon)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$latStr&longitude=$lonStr&current=temperature_2m,weather_code"
        val body = httpGet(url) ?: return@runCancellable null
        val current = JSONObject(body).optJSONObject("current") ?: return@runCancellable null
        val temp = current.optDouble("temperature_2m", Double.NaN)
        if (!temp.isFinite()) return@runCancellable null
        val rounded = temp.roundToInt()
        if (rounded !in -60..65) return@runCancellable null
        val code = if (current.has("weather_code") && !current.isNull("weather_code")) {
            current.optInt("weather_code", -1).takeIf { it >= 0 }
        } else {
            null
        }
        rounded to code
    }

    private suspend fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        var cancelHandle: DisposableHandle? = null
        return try {
            val ctx = currentCoroutineContext()
            var currentUrl = urlStr
            var hops = 0
            while (hops <= MAX_REDIRECTS) {
                ctx.ensureActive()
                if (!isAllowedWeatherUrl(currentUrl)) return null
                runCatching { cancelHandle?.dispose() }
                runCatching { conn?.disconnect() }
                val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/json")
                }
                conn = connection
                cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
                    if (cause is CancellationException) {
                        runCatching { connection.disconnect() }
                    }
                }
                ctx.ensureActive()
                val code = connection.responseCode
                if (code in 301..303 || code == 307 || code == 308) {
                    val location = connection.getHeaderField("Location")?.trim().orEmpty()
                    runCatching { connection.inputStream?.close() }
                    runCatching { connection.errorStream?.close() }
                    if (location.isEmpty()) return null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    hops++
                    continue
                }
                if (code !in 200..299) {
                    runCatching { connection.errorStream?.close() }
                    return null
                }
                val transferDeadlineMs = SystemClock.elapsedRealtime() + MAX_TRANSFER_DURATION_MS
                return BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                    val sb = StringBuilder(256)
                    val buf = CharArray(4096)
                    while (true) {
                        ctx.ensureActive()
                        if (SystemClock.elapsedRealtime() > transferDeadlineMs) return null
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (SystemClock.elapsedRealtime() > transferDeadlineMs) return null
                        if (sb.length + n > MAX_RESPONSE_CHARS) return null
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                }
            }
            null
        } catch (ce: CancellationException) {
            runCatching { conn?.disconnect() }
            throw ce
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            runCatching { cancelHandle?.dispose() }
            runCatching { conn?.disconnect() }
        }
    }
}
