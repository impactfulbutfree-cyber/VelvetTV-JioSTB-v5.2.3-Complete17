package com.auratv.launcher.media

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager

/**
 * Zero-crash, zero-sensitive-permission bridge for Now Playing status on Android TV boxes.
 * Uses AudioManager.isMusicActive without requiring NotificationListenerService
 * (BIND_NOTIFICATION_LISTENER_SERVICE), avoiding Google Play Protect Enhanced Fraud Protection blocks.
 */
object AuraMediaBridge {

    data class NowPlayingState(
        val isPlaying: Boolean,
        val title: String,
        val subtitle: String,
        val albumArt: Bitmap?,
        val isFallbackAudioOnly: Boolean = true
    )

    fun queryNowPlaying(
        context: Context,
        ignoreLocalAmbientAudio: Boolean = false
    ): NowPlayingState? {
        if (ignoreLocalAmbientAudio) return null
        val appContext = context.applicationContext
        val audioPlaying = runCatching {
            (appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.isMusicActive == true
        }.getOrDefault(false)

        return if (audioPlaying) {
            NowPlayingState(
                isPlaying = true,
                title = "Now Playing",
                subtitle = "Audio Active",
                albumArt = null,
                isFallbackAudioOnly = true
            )
        } else {
            null
        }
    }
}
