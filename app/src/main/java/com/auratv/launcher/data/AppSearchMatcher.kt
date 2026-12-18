package com.auratv.launcher.data

import com.auratv.launcher.model.AppItem
import java.text.Normalizer
import java.util.Locale

/**
 * Diacritic-insensitive, punctuation-tolerant, relevance-ranked search matcher for
 * installed Android TV apps and custom shortcuts.
 */
object AppSearchMatcher {

    private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{M}\\p{Nd}]+")
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Strips accents/diacritics, replaces punctuation with spaces,
     * and lowercases using Locale.ROOT.
     */
    fun normalizeForSearch(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        val ascii = COMBINING_MARKS.replace(decomposed, "")
        return NON_ALNUM.replace(ascii.lowercase(Locale.ROOT), " ")
            .replace(MULTI_SPACE, " ")
            .trim()
    }

    /**
     * Filters and ranks installed apps by relevance to [rawQuery].
     */
    fun rankApps(
        apps: List<AppItem>,
        rawQuery: String,
        limit: Int = 8
    ): List<AppItem> {
        if (limit <= 0) return emptyList()
        val normQuery = normalizeForSearch(rawQuery)
        if (rawQuery.isNotBlank() && normQuery.isEmpty()) return emptyList()
        if (normQuery.isEmpty()) return apps.take(limit)
        val rawLower = rawQuery.trim().lowercase(Locale.ROOT)
        val wordBoundaryToken = " $normQuery"
        return apps
            .mapNotNull { app ->
                val normLabel = normalizeForSearch(app.label)
                val pkgLower = app.packageName.lowercase(Locale.ROOT)
                val score = when {
                    normLabel == normQuery -> 1_000
                    normLabel.startsWith(normQuery) -> 800
                    normLabel.contains(wordBoundaryToken) -> 700
                    normLabel.contains(normQuery) -> 600
                    pkgLower.contains(rawLower) -> 300
                    else -> 0
                }
                if (score > 0) app to score else null
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }
}
