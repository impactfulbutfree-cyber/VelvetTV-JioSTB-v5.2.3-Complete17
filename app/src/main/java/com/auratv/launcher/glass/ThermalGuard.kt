package com.auratv.launcher.glass

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Thermal & resource pressure guard for fanless 2 GB RAM Android TV boxes.
 *
 * - API 29+: subscribes to PowerManager.OnThermalStatusChangedListener with 25-second cooldown
 *   hysteresis so borderline temperatures never oscillate blur/motion pipelines.
 * - API 24–28 & STBs without thermal HAL: supports memory-pressure, frame-jank, and best-effort
 *   sysfs thermal_zone fallback signals.
 * - Uses owner-token registration so Activity/Dream handoffs never leak or corrupt ref counts.
 */
object ThermalGuard {

    enum class ThermalTier(val label: String) {
        NORMAL("Normal"),
        WARM("Warm"),
        THROTTLED("Throttled")
    }

    const val HYSTERESIS_COOLDOWN_MS = 25_000L
    private const val SYSFS_POLL_INTERVAL_MS = 30_000L
    private const val MEMORY_PRESSURE_RECOVERY_MS = 45_000L

    private val tierRef = AtomicReference(ThermalTier.NORMAL)

    val currentTier: ThermalTier
        get() = tierRef.get()

    val shouldPauseAmbientMotion: Boolean
        get() = currentTier != ThermalTier.NORMAL

    val shouldForceReduceBlur: Boolean
        get() = currentTier == ThermalTier.THROTTLED

    private val listeners = CopyOnWriteArrayList<(ThermalTier) -> Unit>()
    private val registrationLock = Any()
    private val registeredOwners = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    private var legacyRegistrations = 0
    private var registeredManager: PowerManager? = null
    private var platformListener: Any? = null
    private var activeCallbackGuard: AtomicBoolean? = null
    private var lastEscalationMs: Long = 0L
    private var sysfsPollingScheduled: Boolean = false
    private var hardwareTier: ThermalTier = ThermalTier.NORMAL
    private var hardwareSourceLabel: String = "PowerManager"
    private var memoryTier: ThermalTier = ThermalTier.NORMAL
    private var jankTier: ThermalTier = ThermalTier.NORMAL
    @Volatile
    private var lastThermalSource: String = "PowerManager"
    private val sysfsExecutor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ThermalGuard-Sysfs").apply { isDaemon = true }
        }
    }

    fun currentDiagnosticSummary(): String =
        "${currentTier.label} ($lastThermalSource)"

    fun addListener(listener: (ThermalTier) -> Unit) {
        val added = listeners.addIfAbsent(listener)
        val current = tierRef.get()
        if (added && current != ThermalTier.NORMAL) {
            notifySingleListener(listener, current)
        }
    }

    fun removeListener(listener: (ThermalTier) -> Unit) {
        listeners.remove(listener)
    }

    fun isThermalMonitoringSupported(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.Q

    fun register(context: Context) {
        registerInternal(context, owner = null)
    }

    fun register(context: Context, owner: Any) {
        registerInternal(context, owner = owner)
    }

    private val sysfsPollRunnable: Runnable = object : Runnable {
        override fun run() {
            val shouldContinue = synchronized(registrationLock) {
                val active = registeredOwners.isNotEmpty() || legacyRegistrations > 0
                if (!active) sysfsPollingScheduled = false
                active
            }
            if (!shouldContinue) return
            sysfsExecutor.execute { pollSysfsThermalFallback() }
            mainHandler?.postDelayed(this, SYSFS_POLL_INTERVAL_MS)
        }
    }

    private var memoryRecoveryDeadlineMs: Long = 0L

    private val memoryRecoveryRunnable = Runnable {
        updateSourceTierWithHysteresis(
            timestampMs = nowMs(),
            updateSource = {
                memoryTier = ThermalTier.NORMAL
                memoryRecoveryDeadlineMs = 0L
            }
        )
    }

    private fun reconcileMemoryRecoveryLocked(now: Long): Long {
        if (memoryTier == ThermalTier.NORMAL) {
            memoryRecoveryDeadlineMs = 0L
            return -1L
        }
        if (memoryRecoveryDeadlineMs <= 0L || now >= memoryRecoveryDeadlineMs) {
            memoryTier = ThermalTier.NORMAL
            memoryRecoveryDeadlineMs = 0L
            return -1L
        }
        return (memoryRecoveryDeadlineMs - now).coerceAtLeast(50L)
    }

    private fun registerInternal(context: Context, owner: Any?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val now = nowMs()
            synchronized(registrationLock) {
                if (owner != null) registeredOwners.add(owner) else legacyRegistrations++
                val memoryRecoveryDelayMs = reconcileMemoryRecoveryLocked(now)
                if (memoryRecoveryDelayMs > 0L) {
                    mainHandler?.removeCallbacks(memoryRecoveryRunnable)
                    mainHandler?.postDelayed(memoryRecoveryRunnable, memoryRecoveryDelayMs)
                }
                if (!sysfsPollingScheduled) {
                    sysfsPollingScheduled = true
                    mainHandler?.removeCallbacks(sysfsPollRunnable)
                    mainHandler?.postDelayed(sysfsPollRunnable, SYSFS_POLL_INTERVAL_MS)
                }
            }
            updateSourceTierWithHysteresis(timestampMs = now, updateSource = {})
            sysfsExecutor.execute { pollSysfsThermalFallback() }
            return
        }
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        var changedTier: ThermalTier? = null
        var existingListenerInitialTier: ThermalTier? = null
        var needsHysteresisReconcile = false
        val now = nowMs()
        synchronized(registrationLock) {
            val isNewOwner = if (owner != null) registeredOwners.add(owner) else {
                legacyRegistrations++
                true
            }
            if (!isNewOwner && platformListener != null) return
            val memoryRecoveryDelayMs = reconcileMemoryRecoveryLocked(now)
            if (memoryRecoveryDelayMs > 0L) {
                mainHandler?.removeCallbacks(memoryRecoveryRunnable)
                mainHandler?.postDelayed(memoryRecoveryRunnable, memoryRecoveryDelayMs)
            }
            if (platformListener != null) {
                existingListenerInitialTier = runCatching { classifyThermalStatus(Api29Impl.currentThermalStatus(pm)) }.getOrNull()
                if (existingListenerInitialTier == null) {
                    needsHysteresisReconcile = true
                }
            } else {
                val guard = AtomicBoolean(true)
                runCatching {
                    val cb = Api29Impl.addListener(pm, guard) { status ->
                        updateSourceTierWithHysteresis(
                            timestampMs = nowMs(),
                            updateSource = {
                                hardwareTier = classifyThermalStatus(status)
                                hardwareSourceLabel = "PowerManager"
                            }
                        )
                    }
                    registeredManager = pm
                    platformListener = cb
                    activeCallbackGuard = guard
                    hardwareSourceLabel = "PowerManager"
                    val initialTier = runCatching { classifyThermalStatus(Api29Impl.currentThermalStatus(pm)) }.getOrNull()
                    if (initialTier != null) {
                        hardwareTier = initialTier
                        val (combined, source) = resolveCombinedLocked()
                        lastThermalSource = source
                        changedTier = applyTierLocked(combined, now, bypassCooldown = true)
                    } else {
                        needsHysteresisReconcile = true
                    }
                    Unit
                }.onFailure {
                    guard.set(false)
                    if (owner != null) registeredOwners.remove(owner)
                    else legacyRegistrations = (legacyRegistrations - 1).coerceAtLeast(0)
                }
            }
            Unit
        }
        existingListenerInitialTier?.let { initialTier ->
            updateSourceTierWithHysteresis(
                timestampMs = now,
                updateSource = {
                    hardwareTier = initialTier
                    hardwareSourceLabel = "PowerManager"
                }
            )
        }
        if (needsHysteresisReconcile) {
            updateSourceTierWithHysteresis(timestampMs = now, updateSource = {})
        }
        changedTier?.let { next -> notifyListeners(next) }
    }

    fun unregister() {
        unregisterInternal(owner = null)
    }

    fun unregister(owner: Any) {
        unregisterInternal(owner = owner)
    }

    private fun unregisterInternal(owner: Any?) {
        synchronized(registrationLock) {
            if (owner != null) {
                registeredOwners.remove(owner)
            } else if (legacyRegistrations > 0) {
                legacyRegistrations--
            }
            if (registeredOwners.isEmpty() && legacyRegistrations == 0) {
                unregisterLocked()
                // Do NOT force-reset tierRef to NORMAL so Activity/Dream handoffs preserve active throttling state.
            }
        }
    }

    private fun unregisterLocked() {
        activeCallbackGuard?.set(false)
        activeCallbackGuard = null
        pendingCooldownTier = null
        sysfsPollingScheduled = false
        mainHandler?.removeCallbacks(cooldownRunnable)
        mainHandler?.removeCallbacks(sysfsPollRunnable)
        mainHandler?.removeCallbacks(memoryRecoveryRunnable)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = registeredManager
            val cb = platformListener
            if (pm != null && cb != null) {
                runCatching { Api29Impl.removeListener(pm, cb) }
            }
        }
        registeredManager = null
        platformListener = null
    }

    /**
     * Fallback signal for API 24–28 or fanless STBs lacking a working thermal HAL.
     */
    fun reportMemoryPressure(trimLevel: Int) {
        val candidate = when (trimLevel) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> ThermalTier.THROTTLED
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> ThermalTier.WARM
            else -> return
        }
        val now = nowMs()
        updateSourceTierWithHysteresis(
            timestampMs = now,
            updateSource = {
                memoryTier = candidate
                memoryRecoveryDeadlineMs = now + MEMORY_PRESSURE_RECOVERY_MS
                mainHandler?.removeCallbacks(memoryRecoveryRunnable)
                mainHandler?.postDelayed(memoryRecoveryRunnable, MEMORY_PRESSURE_RECOVERY_MS)
            }
        )
    }

    /**
     * Fallback signal when sustained frame jank is observed on low-end STB GPUs.
     */
    fun reportFrameJank(consecutiveJankyFrames: Int) {
        val candidate = when {
            consecutiveJankyFrames >= 12 -> ThermalTier.THROTTLED
            consecutiveJankyFrames >= 5 -> ThermalTier.WARM
            else -> ThermalTier.NORMAL
        }
        updateSourceTierWithHysteresis(
            timestampMs = nowMs(),
            updateSource = { jankTier = candidate }
        )
    }

    /**
     * Best-effort sysfs thermal zone probe for Android 7–9 STBs where PowerManager thermal APIs don't exist.
     */
    fun pollSysfsThermalFallback() {
        val maxTempC = readSysfsMaxTempC() ?: return
        updateSourceTierWithHysteresis(
            timestampMs = nowMs(),
            updateSource = {
                hardwareTier = classifyTemperatureCelsius(maxTempC)
                hardwareSourceLabel = "Sysfs(${maxTempC.toInt()}C)"
            }
        )
    }

    private fun readSysfsMaxTempC(): Float? {
        return runCatching {
            val dir = File("/sys/class/thermal")
            if (!dir.isDirectory) return@runCatching null
            var maxTemp: Float? = null
            dir.listFiles { f -> f.isDirectory && f.name.startsWith("thermal_zone") }?.forEach { zone ->
                val raw = runCatching { File(zone, "temp").readText().trim().toFloatOrNull() }.getOrNull()
                    ?: return@forEach
                val tempC = if (raw > 200f) raw / 1000f else raw
                val prev = maxTemp
                if (tempC in 15f..120f && (prev == null || tempC > prev)) {
                    maxTemp = tempC
                }
            }
            maxTemp
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Api29Impl {
        fun addListener(
            pm: PowerManager,
            activeGuard: AtomicBoolean,
            onStatus: (Int) -> Unit
        ): Any {
            val cb = PowerManager.OnThermalStatusChangedListener { status ->
                if (activeGuard.get()) {
                    onStatus(status)
                }
            }
            pm.addThermalStatusListener(cb)
            return cb
        }

        fun removeListener(pm: PowerManager, listener: Any) {
            (listener as? PowerManager.OnThermalStatusChangedListener)?.let {
                pm.removeThermalStatusListener(it)
            }
        }

        fun currentThermalStatus(pm: PowerManager): Int = pm.currentThermalStatus
    }

    fun classifyThermalStatus(status: Int): ThermalTier = when {
        status <= 1 -> ThermalTier.NORMAL      // THERMAL_STATUS_NONE (0) / LIGHT (1)
        status == 2 -> ThermalTier.WARM        // THERMAL_STATUS_MODERATE (2)
        else -> ThermalTier.THROTTLED          // THERMAL_STATUS_SEVERE (3) and higher
    }

    fun classifyTemperatureCelsius(tempC: Float): ThermalTier = when {
        tempC >= 80f -> ThermalTier.THROTTLED
        tempC >= 68f -> ThermalTier.WARM
        else -> ThermalTier.NORMAL
    }

    /**
     * Pure hysteresis helper: escalations apply immediately; cooling down waits [HYSTERESIS_COOLDOWN_MS].
     */
    internal fun computeNextTierWithHysteresis(
        current: ThermalTier,
        candidate: ThermalTier,
        lastEscalationMs: Long,
        nowMs: Long
    ): Pair<ThermalTier, Long> {
        return when {
            candidate.ordinal > current.ordinal -> candidate to nowMs
            candidate.ordinal < current.ordinal -> {
                if (nowMs - lastEscalationMs >= HYSTERESIS_COOLDOWN_MS) {
                    candidate to lastEscalationMs
                } else {
                    current to lastEscalationMs
                }
            }
            else -> current to lastEscalationMs
        }
    }

    /**
     * Preserved immediate simulation hook for existing unit tests.
     */
    internal fun applySimulatedStatusForTest(status: Int): ThermalTier {
        val tier = classifyThermalStatus(status)
        val changed = synchronized(registrationLock) {
            hardwareTier = tier
            hardwareSourceLabel = "PowerManager"
            memoryTier = ThermalTier.NORMAL
            memoryRecoveryDeadlineMs = 0L
            jankTier = ThermalTier.NORMAL
            lastThermalSource = "PowerManager"
            applyTierLocked(tier, nowMs(), bypassCooldown = true)
        }
        changed?.let { notifyListeners(it) }
        return tierRef.get()
    }

    /**
     * Deterministic hysteresis simulation hook for unit testing cooldown behavior.
     */
    internal fun applySimulatedStatusWithHysteresisForTest(status: Int, nowMs: Long): ThermalTier {
        val candidate = classifyThermalStatus(status)
        updateSourceTierWithHysteresis(
            timestampMs = nowMs,
            updateSource = {
                hardwareTier = candidate
                hardwareSourceLabel = "PowerManager"
                memoryTier = ThermalTier.NORMAL
                memoryRecoveryDeadlineMs = 0L
                jankTier = ThermalTier.NORMAL
            }
        )
        return tierRef.get()
    }

    private var pendingCooldownTier: ThermalTier? = null
    private val cooldownRunnable: Runnable = object : Runnable {
        override fun run() {
            val changed = synchronized(registrationLock) {
                val pending = pendingCooldownTier ?: return@synchronized null
                val now = nowMs()
                val current = tierRef.get()
                val res = applyTierLocked(pending, now, bypassCooldown = false)
                if (res == null && pending.ordinal < current.ordinal) {
                    val remaining = HYSTERESIS_COOLDOWN_MS - (now - lastEscalationMs)
                    if (remaining > 0L) {
                        mainHandler?.removeCallbacks(this)
                        mainHandler?.postDelayed(this, remaining.coerceAtLeast(50L))
                    } else {
                        pendingCooldownTier = null
                    }
                } else {
                    pendingCooldownTier = null
                }
                res
            }
            changed?.let { notifyListeners(it) }
        }
    }

    private fun resolveCombinedLocked(): Pair<ThermalTier, String> {
        var bestTier = hardwareTier
        var bestSource = hardwareSourceLabel
        if (memoryTier.ordinal > bestTier.ordinal) {
            bestTier = memoryTier
            bestSource = "MemoryPressure"
        }
        if (jankTier.ordinal > bestTier.ordinal) {
            bestTier = jankTier
            bestSource = "FrameJank"
        }
        return bestTier to bestSource
    }

    private fun updateSourceTierWithHysteresis(
        timestampMs: Long,
        updateSource: () -> Unit
    ) {
        val changed = synchronized(registrationLock) {
            updateSource()
            val (candidate, source) = resolveCombinedLocked()
            lastThermalSource = source
            val current = tierRef.get()
            val res = applyTierLocked(candidate, timestampMs, bypassCooldown = false)
            mainHandler?.removeCallbacks(cooldownRunnable)
            if (res == null && candidate.ordinal < current.ordinal) {
                pendingCooldownTier = candidate
                val delayMs = (HYSTERESIS_COOLDOWN_MS - (timestampMs - lastEscalationMs)).coerceAtLeast(50L)
                mainHandler?.postDelayed(cooldownRunnable, delayMs)
            } else {
                pendingCooldownTier = null
            }
            res
        }
        changed?.let { notifyListeners(it) }
    }

    private fun applyTierLocked(
        candidate: ThermalTier,
        timestampMs: Long,
        bypassCooldown: Boolean
    ): ThermalTier? {
        val current = tierRef.get()
        val next = if (bypassCooldown) {
            pendingCooldownTier = null
            mainHandler?.removeCallbacks(cooldownRunnable)
            if (candidate.ordinal > current.ordinal) lastEscalationMs = timestampMs
            if (candidate == ThermalTier.NORMAL) lastEscalationMs = 0L
            candidate
        } else {
            val (resolved, updatedEscMs) = computeNextTierWithHysteresis(
                current = current,
                candidate = candidate,
                lastEscalationMs = lastEscalationMs,
                nowMs = timestampMs
            )
            lastEscalationMs = updatedEscMs
            resolved
        }
        return if (tierRef.getAndSet(next) != next) next else null
    }

    private fun nowMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }

    private val mainHandler: Handler? by lazy {
        runCatching { Looper.getMainLooper() }.getOrNull()?.let { Handler(it) }
    }

    private fun notifySingleListener(listener: (ThermalTier) -> Unit, tier: ThermalTier) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        val myLooper = runCatching { Looper.myLooper() }.getOrNull()
        val handler = mainHandler
        if (mainLooper != null && handler != null && myLooper != mainLooper) {
            handler.post {
                if (tierRef.get() == tier) listener(tier)
            }
        } else {
            listener(tier)
        }
    }

    private fun notifyListeners(next: ThermalTier) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        val myLooper = runCatching { Looper.myLooper() }.getOrNull()
        val handler = mainHandler
        if (mainLooper != null && handler != null && myLooper != mainLooper) {
            handler.post {
                if (tierRef.get() == next) {
                    listeners.forEach { it(next) }
                }
            }
        } else {
            listeners.forEach { it(next) }
        }
    }
}
