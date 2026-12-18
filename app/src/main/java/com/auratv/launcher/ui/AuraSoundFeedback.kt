package com.auratv.launcher.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.provider.Settings
import android.view.SoundEffectConstants
import android.view.View
import com.auratv.launcher.model.UiSoundMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Zero-latency, opt-in tactile TV audio feedback powered by synthesized in-memory PCM WAV buffers
 * loaded into SoundPool with USAGE_ASSISTANCE_SONIFICATION (zero audio-focus interruption or ducking
 * of active streaming/TV playback, zero binary assets added to the APK).
 */
class AuraSoundFeedback(context: Context) {

    private val appContext = context.applicationContext
    @Volatile
    var mode: UiSoundMode = UiSoundMode.SYSTEM

    @Volatile
    private var soundPool: SoundPool? = null
    @Volatile
    private var focusTickSoundId: Int = 0
    @Volatile
    private var clickPopSoundId: Int = 0
    @Volatile
    private var boundaryBumpSoundId: Int = 0
    @Volatile
    private var backClickSoundId: Int = 0
    private val loadedSampleIds = ConcurrentHashMap.newKeySet<Int>()

    init {
        activeInstance = this
    }

    private fun writeWavAtomically(target: File, bytes: ByteArray) {
        if (target.exists() && target.length() == bytes.size.toLong()) return
        val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }
    @Volatile
    private var prepared: Boolean = false
    private val poolLock = Any()
    @Volatile
    private var released: Boolean = false
    @Volatile
    private var lastFocusTickMs: Long = 0L
    @Volatile
    private var lastConfirmMs: Long = 0L
    @Volatile
    private var lastBoundaryBumpMs: Long = 0L
    @Volatile
    private var lastBackClickMs: Long = 0L
    @Volatile
    private var cachedSystemSoundsEnabled: Boolean = true
    @Volatile
    private var lastSystemSoundsCheckMs: Long = 0L

    fun prepareAsync(scope: CoroutineScope) {
        if (!scope.isActive) return
        synchronized(poolLock) {
            if (prepared || released) return
            prepared = true
        }
        val job = scope.launch(Dispatchers.IO) {
            if (released) return@launch
            var builtPool: SoundPool? = null
            try {
                val soundsDir = File(appContext.filesDir, "ui_sounds").apply { mkdirs() }
                val tickFile = File(soundsDir, "aura_soft_tick.wav")
                val popFile = File(soundsDir, "aura_warm_pop.wav")
                val bumpFile = File(soundsDir, "aura_boundary_bump.wav")
                val backFile = File(soundsDir, "aura_back_click.wav")
                writeWavAtomically(tickFile, synthesizePcmWavBytes(durationMs = 12, freqHz = 920.0, decayRate = 260.0, gain = 0.24))
                writeWavAtomically(popFile, synthesizePcmWavBytes(durationMs = 22, freqHz = 540.0, decayRate = 145.0, gain = 0.30))
                writeWavAtomically(bumpFile, synthesizePcmWavBytes(durationMs = 18, freqHz = 240.0, decayRate = 185.0, gain = 0.26))
                writeWavAtomically(backFile, synthesizeDescendingPcmWavBytes(durationMs = 20, startFreqHz = 520.0, endFreqHz = 290.0, decayRate = 160.0, gain = 0.26))
                if (released) return@launch

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val pool = SoundPool.Builder()
                    .setMaxStreams(3)
                    .setAudioAttributes(attrs)
                    .build()
                    .also { builtPool = it }

                if (released) {
                    builtPool = null
                    pool.release()
                    return@launch
                }
                loadedSampleIds.clear()
                pool.setOnLoadCompleteListener { _, sampleId, status ->
                    if (status == 0 && sampleId > 0) {
                        loadedSampleIds.add(sampleId)
                    }
                }
                val tid = pool.load(tickFile.absolutePath, 1)
                val pid = pool.load(popFile.absolutePath, 1)
                val bid = pool.load(bumpFile.absolutePath, 1)
                val bkid = pool.load(backFile.absolutePath, 1)
                var leakPool: SoundPool? = null
                synchronized(poolLock) {
                    if (released) {
                        leakPool = pool
                    } else {
                        soundPool = pool
                        focusTickSoundId = tid
                        clickPopSoundId = pid
                        boundaryBumpSoundId = bid
                        backClickSoundId = bkid
                    }
                }
                builtPool = null
                leakPool?.let { runCatching { it.release() } }
            } catch (ce: CancellationException) {
                builtPool?.let { runCatching { it.release() } }
                synchronized(poolLock) {
                    if (!released && soundPool == null) {
                        prepared = false
                    }
                }
                throw ce
            } catch (_: Throwable) {
                builtPool?.let { runCatching { it.release() } }
                synchronized(poolLock) {
                    if (!released && soundPool == null) {
                        prepared = false
                    }
                }
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) {
                synchronized(poolLock) {
                    if (!released && soundPool == null) {
                        prepared = false
                    }
                }
            }
        }
    }

    fun playFocusMove(view: View? = null) {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        if (!shouldEmitFocusTick(lastFocusTickMs, now)) return
        when (mode) {
            UiSoundMode.OFF -> return
            UiSoundMode.SYSTEM -> {
                if (view != null && isSystemSoundEffectsEnabled()) {
                    lastFocusTickMs = now
                    view.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT)
                }
            }
            UiSoundMode.SOFT_TICK -> {
                val streamId = synchronized(poolLock) {
                    val pool = soundPool
                    val sid = focusTickSoundId
                    if (!released && pool != null && sid > 0 && loadedSampleIds.contains(sid)) {
                        runCatching { pool.play(sid, 0.22f, 0.22f, 1, 0, 1.0f) }.getOrDefault(0)
                    } else {
                        0
                    }
                }
                if (streamId != 0) {
                    lastFocusTickMs = now
                }
            }
        }
    }

    fun playConfirm(view: View? = null) {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        if (lastConfirmMs > 0L && (now - lastConfirmMs) in 0L until CONFIRM_MIN_INTERVAL_MS) return
        when (mode) {
            UiSoundMode.OFF -> return
            UiSoundMode.SYSTEM -> {
                if (isSystemSoundEffectsEnabled()) {
                    lastConfirmMs = now
                    if (view != null) {
                        view.playSoundEffect(SoundEffectConstants.CLICK)
                    } else {
                        runCatching {
                            (appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                                ?.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK)
                        }
                    }
                }
            }
            UiSoundMode.SOFT_TICK -> {
                val streamId = synchronized(poolLock) {
                    val pool = soundPool
                    val sid = clickPopSoundId
                    if (!released && pool != null && sid > 0 && loadedSampleIds.contains(sid)) {
                        runCatching { pool.play(sid, 0.32f, 0.32f, 1, 0, 1.0f) }.getOrDefault(0)
                    } else {
                        0
                    }
                }
                if (streamId != 0) {
                    lastConfirmMs = now
                }
            }
        }
    }

    fun playBoundaryBump(view: View? = null) {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        if (lastBoundaryBumpMs > 0L && (now - lastBoundaryBumpMs) in 0L until BOUNDARY_MIN_INTERVAL_MS) return
        when (mode) {
            UiSoundMode.OFF -> return
            UiSoundMode.SYSTEM -> {
                if (isSystemSoundEffectsEnabled()) {
                    lastBoundaryBumpMs = now
                    if (view != null) {
                        view.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT)
                    } else {
                        runCatching {
                            (appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                                ?.playSoundEffect(android.media.AudioManager.FX_FOCUS_NAVIGATION_LEFT)
                        }
                    }
                }
            }
            UiSoundMode.SOFT_TICK -> {
                val streamId = synchronized(poolLock) {
                    val pool = soundPool
                    val sid = boundaryBumpSoundId
                    if (!released && pool != null && sid > 0 && loadedSampleIds.contains(sid)) {
                        runCatching { pool.play(sid, 0.24f, 0.24f, 1, 0, 1.0f) }.getOrDefault(0)
                    } else {
                        0
                    }
                }
                if (streamId != 0) {
                    lastBoundaryBumpMs = now
                }
            }
        }
    }

    fun playBack(view: View? = null) {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        if (lastBackClickMs > 0L && (now - lastBackClickMs) in 0L until CONFIRM_MIN_INTERVAL_MS) return
        when (mode) {
            UiSoundMode.OFF -> return
            UiSoundMode.SYSTEM -> {
                if (isSystemSoundEffectsEnabled()) {
                    lastBackClickMs = now
                    if (view != null) {
                        view.playSoundEffect(SoundEffectConstants.CLICK)
                    } else {
                        runCatching {
                            (appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                                ?.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK)
                        }
                    }
                }
            }
            UiSoundMode.SOFT_TICK -> {
                val streamId = synchronized(poolLock) {
                    val pool = soundPool
                    val sid = backClickSoundId
                    if (!released && pool != null && sid > 0 && loadedSampleIds.contains(sid)) {
                        runCatching { pool.play(sid, 0.26f, 0.26f, 1, 0, 1.0f) }.getOrDefault(0)
                    } else {
                        0
                    }
                }
                if (streamId != 0) {
                    lastBackClickMs = now
                }
            }
        }
    }

    fun release() {
        val toRelease: SoundPool?
        synchronized(poolLock) {
            released = true
            toRelease = soundPool
            soundPool = null
            focusTickSoundId = 0
            clickPopSoundId = 0
            boundaryBumpSoundId = 0
            backClickSoundId = 0
            loadedSampleIds.clear()
        }
        if (activeInstance === this) {
            activeInstance = null
        }
        toRelease?.let { runCatching { it.release() } }
    }

    private fun isSystemSoundEffectsEnabled(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastSystemSoundsCheckMs > 0L && (now - lastSystemSoundsCheckMs) in 0L until SYSTEM_SOUND_SETTING_CACHE_MS) {
            return cachedSystemSoundsEnabled
        }
        val enabled = runCatching {
            Settings.System.getInt(appContext.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0
        }.getOrDefault(true)
        cachedSystemSoundsEnabled = enabled
        lastSystemSoundsCheckMs = now
        return enabled
    }

    companion object {
        const val FOCUS_TICK_MIN_INTERVAL_MS = 55L
        private const val CONFIRM_MIN_INTERVAL_MS = 60L
        private const val BOUNDARY_MIN_INTERVAL_MS = 90L
        private const val SYSTEM_SOUND_SETTING_CACHE_MS = 5_000L
        private const val SAMPLE_RATE = 22_050

        @Volatile
        private var activeInstance: AuraSoundFeedback? = null

        @Suppress("UNUSED_PARAMETER")
        fun playConfirm(context: Context) {
            activeInstance?.playConfirm()
        }

        @Suppress("UNUSED_PARAMETER")
        fun playBoundaryBump(context: Context) {
            activeInstance?.playBoundaryBump()
        }

        @Suppress("UNUSED_PARAMETER")
        fun playBack(context: Context) {
            activeInstance?.playBack()
        }

        fun shouldEmitFocusTick(lastTickMs: Long, nowMs: Long): Boolean {
            if (lastTickMs <= 0L) return true
            val delta = nowMs - lastTickMs
            return delta < 0L || delta >= FOCUS_TICK_MIN_INTERVAL_MS
        }

        fun synthesizePcmWavBytes(
            durationMs: Int,
            freqHz: Double,
            decayRate: Double,
            gain: Double = 0.28
        ): ByteArray {
            val safeMs = durationMs.coerceIn(4, 120)
            val numSamples = ((SAMPLE_RATE * safeMs) / 1000).coerceAtLeast(32)
            val dataBytes = numSamples * 2
            val out = ByteArrayOutputStream(44 + dataBytes)
            writeWavHeader(out, dataBytes)

            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            val clampedGain = gain.coerceIn(0.05, 0.9)
            for (i in 0 until numSamples) {
                val t = i.toDouble() / SAMPLE_RATE.toDouble()
                val attack = (i / 18.0).coerceAtMost(1.0)
                val env = attack * exp(-decayRate * t)
                val wave = sin(2.0 * PI * freqHz * t) + 0.30 * sin(2.0 * PI * (freqHz * 1.5) * t)
                val sample = (wave * env * clampedGain * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                pcm.putShort(sample)
            }
            out.write(pcm.array())
            return out.toByteArray()
        }

        fun synthesizeDescendingPcmWavBytes(
            durationMs: Int,
            startFreqHz: Double,
            endFreqHz: Double,
            decayRate: Double,
            gain: Double = 0.26
        ): ByteArray {
            val safeMs = durationMs.coerceIn(4, 120)
            val numSamples = ((SAMPLE_RATE * safeMs) / 1000).coerceAtLeast(32)
            val dataBytes = numSamples * 2
            val out = ByteArrayOutputStream(44 + dataBytes)
            writeWavHeader(out, dataBytes)

            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            val clampedGain = gain.coerceIn(0.05, 0.9)
            var phase = 0.0
            for (i in 0 until numSamples) {
                val frac = i.toDouble() / numSamples.toDouble()
                val freq = startFreqHz + (endFreqHz - startFreqHz) * frac
                phase += 2.0 * PI * freq / SAMPLE_RATE.toDouble()
                val t = i.toDouble() / SAMPLE_RATE.toDouble()
                val attack = (i / 14.0).coerceAtMost(1.0)
                val env = attack * exp(-decayRate * t)
                val wave = sin(phase) + 0.20 * sin(phase * 1.5)
                val sample = (wave * env * clampedGain * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                pcm.putShort(sample)
            }
            out.write(pcm.array())
            return out.toByteArray()
        }

        private fun writeWavHeader(out: ByteArrayOutputStream, dataBytes: Int) {
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + dataBytes)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM chunk size
                putShort(1) // PCM format
                putShort(1) // Mono
                putInt(SAMPLE_RATE)
                putInt(SAMPLE_RATE * 2)
                putShort(2) // Block align
                putShort(16) // Bits per sample
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes)
            }
            out.write(header.array())
        }
    }
}
