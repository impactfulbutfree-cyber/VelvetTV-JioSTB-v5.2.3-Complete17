package com.auratv.launcher

import android.view.KeyEvent
import com.auratv.launcher.service.AuraHomeAccessibilityService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraHomeAccessibilityServiceTest {

    @Test
    fun accessibilityServiceNeverInterceptsVoiceSearchVolumeOrMediaKeys() {
        val passthroughKeys = listOf(
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        )
        for (keyCode in passthroughKeys) {
            assertTrue("Expected passthrough for keyCode=$keyCode", AuraHomeAccessibilityService.shouldPassThroughKey(keyCode))
        }
        assertFalse(AuraHomeAccessibilityService.shouldPassThroughKey(KeyEvent.KEYCODE_HOME))

        // Jio STB stock launchers + Amlogic/AOSP fallbacks
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.jio.stb.launcher"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.jio.media.stb.launcher"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.jio.media.stblauncher"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.iwedia.ui.rjio.launcher.reliance"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.jio.stb.home"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.jio.media.stb.home"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.reliance.jio.stb.launcher"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.droidlogic.launcher"))
        assertTrue(AuraHomeAccessibilityService.isBlockedOemLauncher("com.android.launcher3"))

        // Non-Jio ISP/OEM launchers & user apps are not hardcoded
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher("com.amazon.tv.launcher"))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher("com.airtel.xstream.launcher"))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher("com.tataplay.binge.launcher"))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher("com.auratv.launcher"))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher("org.videolan.vlc"))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher(null))
        assertFalse(AuraHomeAccessibilityService.isBlockedOemLauncher(""))

        // Jio STB system settings recognition
        assertTrue(AuraHomeAccessibilityService.isSystemSettingsPackage("com.android.tv.settings"))
        assertTrue(AuraHomeAccessibilityService.isSystemSettingsPackage("com.jio.stb.settings"))
        assertTrue(AuraHomeAccessibilityService.isSystemSettingsPackage("com.iwedia.ui.rjio.settings"))
        assertFalse(AuraHomeAccessibilityService.isSystemSettingsPackage("com.amazon.tv.settings"))

        // System overlays hosted inside Jio launcher must not be bounced
        assertTrue(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.jio.stb.launcher.BluetoothSettingsActivity"))
        assertTrue(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.jio.stb.launcher.JioVoiceActivity"))
        assertTrue(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.jio.stb.launcher.RemotePairingActivity"))
        assertTrue(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.iwedia.ui.rjio.launcher.PowerMenuDialog"))
        assertTrue(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("android.app.AlertDialog"))
        assertFalse(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.jio.stb.launcher.MainHomeActivity"))
        assertFalse(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("com.jio.stb.settings.launcher.MainHomeActivity"))
        assertFalse(AuraHomeAccessibilityService.isAllowedSystemOverlayClass(null))
        assertFalse(AuraHomeAccessibilityService.isAllowedSystemOverlayClass(""))
        assertFalse(AuraHomeAccessibilityService.isAllowedSystemOverlayClass("   "))
    }
}
