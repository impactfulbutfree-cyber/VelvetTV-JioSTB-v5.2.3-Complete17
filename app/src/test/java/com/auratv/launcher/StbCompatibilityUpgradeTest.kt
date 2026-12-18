package com.auratv.launcher

import android.content.pm.ApplicationInfo
import android.os.Build
import com.auratv.launcher.data.AppRepository
import com.auratv.launcher.data.PrefsStore
import com.auratv.launcher.glass.ThermalGuard
import com.auratv.launcher.model.CustomShortcutTile
import com.auratv.launcher.ui.AppOptionsDialog
import com.auratv.launcher.ui.TvDisplayMotion
import com.auratv.launcher.ui.UpdateDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StbCompatibilityUpgradeTest {

    @Test
    fun overscanClampingAndPixelPaddingMathAcrossTvResolutions() {
        // Default 0% and negative values clamp cleanly to 0px
        assertEquals(0 to 0, PrefsStore.computeOverscanPx(1920, 1080, 0))
        assertEquals(0 to 0, PrefsStore.computeOverscanPx(1920, 1080, -5))

        // 720p (1280x720) at 5% -> 64px horizontal, 36px vertical
        assertEquals(64 to 36, PrefsStore.computeOverscanPx(1280, 720, 5))

        // 1080p (1920x1080) at 4% -> 76px horizontal, 43px vertical
        assertEquals(76 to 43, PrefsStore.computeOverscanPx(1920, 1080, 4))

        // 4K (3840x2160) at max 8% -> 307px horizontal, 172px vertical
        assertEquals(307 to 172, PrefsStore.computeOverscanPx(3840, 2160, 8))

        // Values above MAX_OVERSCAN_PERCENT (8%) clamp to 8%
        assertEquals(
            PrefsStore.computeOverscanPx(1920, 1080, PrefsStore.MAX_OVERSCAN_PERCENT),
            PrefsStore.computeOverscanPx(1920, 1080, 25)
        )

        // Zero or negative display bounds never produce negative padding
        assertEquals(0 to 0, PrefsStore.computeOverscanPx(0, 1080, 4))
        assertEquals(0 to 0, PrefsStore.computeOverscanPx(1920, -10, 4))
    }

    @Test
    fun appOptionsDialogShowsUninstallOnlyForNonSystemUserApps() {
        // User-installed sideloaded or Play Store app (FLAG_SYSTEM == 0)
        assertTrue(AppOptionsDialog.canUninstallApp("org.videolan.vlc", 0))
        assertTrue(
            AppOptionsDialog.canUninstallApp(
                "com.netflix.ninja",
                ApplicationInfo.FLAG_HAS_CODE or ApplicationInfo.FLAG_SUPPORTS_LARGE_SCREENS
            )
        )

        // System-partition app (FLAG_SYSTEM set) must NOT show Uninstall
        assertFalse(
            AppOptionsDialog.canUninstallApp(
                "com.android.tv.settings",
                ApplicationInfo.FLAG_SYSTEM
            )
        )
        assertFalse(
            AppOptionsDialog.canUninstallApp(
                "com.google.android.youtube.tv",
                ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            )
        )

        // Custom shortcut virtual packages and blank packages must NOT show Uninstall
        assertFalse(
            AppOptionsDialog.canUninstallApp(
                "${CustomShortcutTile.PACKAGE_PREFIX}plex_web",
                0
            )
        )
        assertFalse(AppOptionsDialog.canUninstallApp("", 0))
        assertFalse(AppOptionsDialog.canUninstallApp("   ", 0))
    }

    @Test
    fun api24To29FallbackSafetyGuardsMatchPlatformVersionFloors() {
        // Bitmap.Config.HARDWARE requires API 26 (Android 8.0 Oreo)
        assertFalse(AppRepository.isHardwareConfigSupported(Build.VERSION_CODES.N))      // 24
        assertFalse(AppRepository.isHardwareConfigSupported(Build.VERSION_CODES.N_MR1))  // 25
        assertTrue(AppRepository.isHardwareConfigSupported(Build.VERSION_CODES.O))       // 26
        assertTrue(AppRepository.isHardwareConfigSupported(Build.VERSION_CODES.P))       // 28

        // PackageManager.canRequestPackageInstalls() requires API 26
        assertFalse(UpdateDialog.requiresUnknownSourcesPermissionCheck(Build.VERSION_CODES.N))     // 24
        assertFalse(UpdateDialog.requiresUnknownSourcesPermissionCheck(Build.VERSION_CODES.N_MR1)) // 25
        assertTrue(UpdateDialog.requiresUnknownSourcesPermissionCheck(Build.VERSION_CODES.O))      // 26

        // ValueAnimator.areAnimatorsEnabled() requires API 26
        assertFalse(TvDisplayMotion.areSystemAnimatorsQuerySupported(Build.VERSION_CODES.N))     // 24
        assertFalse(TvDisplayMotion.areSystemAnimatorsQuerySupported(Build.VERSION_CODES.N_MR1)) // 25
        assertTrue(TvDisplayMotion.areSystemAnimatorsQuerySupported(Build.VERSION_CODES.O))      // 26

        // ThermalGuard (PowerManager.currentThermalStatus) requires API 29 (Android 10 Q)
        assertFalse(ThermalGuard.isThermalMonitoringSupported(Build.VERSION_CODES.N))  // 24
        assertFalse(ThermalGuard.isThermalMonitoringSupported(Build.VERSION_CODES.O))  // 26
        assertFalse(ThermalGuard.isThermalMonitoringSupported(Build.VERSION_CODES.P))  // 28
        assertTrue(ThermalGuard.isThermalMonitoringSupported(Build.VERSION_CODES.Q))   // 29

        // WindowMetrics / Context.display requires API 30 (Android 11 R)
        assertFalse(TvDisplayMotion.areWindowMetricsSupported(Build.VERSION_CODES.N))  // 24
        assertFalse(TvDisplayMotion.areWindowMetricsSupported(Build.VERSION_CODES.P))  // 28
        assertFalse(TvDisplayMotion.areWindowMetricsSupported(Build.VERSION_CODES.Q))  // 29
        assertTrue(TvDisplayMotion.areWindowMetricsSupported(Build.VERSION_CODES.R))   // 30
    }

}
