package eu.kanade.tachiyomi.data.backup.create

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class LocalBackupFilename(legacyApplicationId: String) {
    private val prefix = when (legacyApplicationId) {
        "app.clarals.mangaswipe" -> "Miauyomi"
        "app.clarals.mangaswipe.dev" -> "Miauyomi_dev"
        "app.clarals.mangaswipe.rt" -> "Miauyomi_rt"
        "app.clarals.mangaswipe.foss" -> "Miauyomi_foss"
        "app.clarals.mangaswipe.beta" -> "Miauyomi_beta"
        "app.clarals.mangaswipe.benchmark" -> "Miauyomi_benchmark"
        else -> legacyApplicationId
    }
    private val pattern =
        """(?:${Regex.escape(prefix)}|${Regex.escape(legacyApplicationId)})_(\d{4}-\d{2}-\d{2}_\d{2}-\d{2})\.tachibk""".toRegex()

    fun create(date: Date = Date()): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(date)
        return "${prefix}_$timestamp.tachibk"
    }

    // Keep automatic rotation chronological across this variant's own old and new names.
    // A backup imported from another application is never a rotation candidate.
    fun timestamp(filename: String?): String? = filename?.let { pattern.matchEntire(it)?.groupValues?.get(1) }

    fun <T> olderBackups(
        files: Iterable<T>,
        keep: Int,
        name: (T) -> String?,
        eligible: (T) -> Boolean,
    ): List<T> = files.mapNotNull { file ->
        if (!eligible(file)) return@mapNotNull null
        val filename = name(file) ?: return@mapNotNull null
        val timestamp = timestamp(filename) ?: return@mapNotNull null
        Triple(file, filename, timestamp)
    }
        .sortedWith(compareByDescending<Triple<T, String, String>> { it.third }.thenByDescending { it.second })
        .drop(keep)
        .map { it.first }
}
