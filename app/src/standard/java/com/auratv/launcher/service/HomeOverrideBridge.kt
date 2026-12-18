package com.auratv.launcher.service

import android.content.Context

/**
 * Play Protect Safe build stub: excludes AccessibilityService / BIND_ACCESSIBILITY_SERVICE
 * so Google Play Protect Enhanced Fraud Protection does not block sideloaded installs.
 */
object HomeOverrideBridge {
    const val IS_SUPPORTED: Boolean = false

    fun isServiceEnabledInSystem(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = false
}
