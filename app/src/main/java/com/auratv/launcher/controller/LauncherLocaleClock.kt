package com.auratv.launcher.controller

import android.content.Context
import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Locale-aware clock and date formatter for VelvetTV status pills and Ambient Idle mode.
 * Uses [DateFormat.getBestDateTimePattern] so non-US locales (e.g., IN, DE, JP, FR) render
 * idiomatic day/month ordering and time separators without hardcoding US date strings.
 */
class LauncherLocaleClock {

    private var cachedLocale: Locale? = null
    private var clock12Format: SimpleDateFormat? = null
    private var clock24Format: SimpleDateFormat? = null
    private var dateFormat: SimpleDateFormat? = null
    @Volatile
    private var cachedIs24Hour: Boolean? = null

    fun invalidateTimeFormatCache() {
        cachedIs24Hour = null
    }

    companion object {
        fun isLatinScript(locale: Locale = Locale.getDefault()): Boolean {
            val lang = locale.language.lowercase(Locale.ROOT)
            // Avoid letter-spacing on Indic / Arabic / CJK scripts where it breaks ligatures/conjuncts
            return lang !in setOf("hi", "bn", "ta", "te", "mr", "gu", "kn", "ml", "pa", "or", "ur", "ar", "fa", "he", "th", "my", "km", "lo")
        }
    }

    data class FormattedClock(
        val timeText: String,
        val dateText: String
    )

    private fun ensureFormatters(locale: Locale) {
        if (cachedLocale == locale && clock12Format != null && clock24Format != null && dateFormat != null) {
            return
        }
        cachedLocale = locale
        val pattern12 = runCatching { DateFormat.getBestDateTimePattern(locale, "hm") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "h:mm a"
        val pattern24 = runCatching { DateFormat.getBestDateTimePattern(locale, "Hm") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "HH:mm"
        val patternDate = runCatching { DateFormat.getBestDateTimePattern(locale, "EEEMMMd") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "EEE, MMM d"

        clock12Format = runCatching { SimpleDateFormat(pattern12, locale) }
            .getOrElse { SimpleDateFormat("h:mm a", locale) }
        clock24Format = runCatching { SimpleDateFormat(pattern24, locale) }
            .getOrElse { SimpleDateFormat("HH:mm", locale) }
        dateFormat = runCatching { SimpleDateFormat(patternDate, locale) }
            .getOrElse { SimpleDateFormat("EEE, MMM d", locale) }
    }

    @Synchronized
    fun formatNow(
        context: Context,
        now: Date = Date(),
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): FormattedClock {
        ensureFormatters(locale)
        val use24Hour = cachedIs24Hour ?: DateFormat.is24HourFormat(context).also { cachedIs24Hour = it }
        val tf = (if (use24Hour) clock24Format else clock12Format)
            ?: SimpleDateFormat(if (use24Hour) "HH:mm" else "h:mm a", locale)
        val df = dateFormat ?: SimpleDateFormat("EEE, MMM d", locale)
        tf.timeZone = timeZone
        df.timeZone = timeZone
        val rawTime = tf.format(now)
        val timeText = if (use24Hour) rawTime else rawTime.uppercase(locale)
        val dateText = df.format(now).uppercase(locale)
        return FormattedClock(timeText = timeText, dateText = dateText)
    }
}
