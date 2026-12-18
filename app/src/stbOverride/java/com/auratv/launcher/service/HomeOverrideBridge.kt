package com.auratv.launcher.service

import android.content.Context

/**
 * Jio STB Home Override bridge: delegates to [AuraHomeAccessibilityService]
 * to keep the Jio remote Home button locked to VelvetTV Launcher.
 */
object HomeOverrideBridge {
    const val IS_SUPPORTED: Boolean = true

    fun isServiceEnabledInSystem(context: Context): Boolean =
        AuraHomeAccessibilityService.isServiceEnabledInSystem(context)
}
