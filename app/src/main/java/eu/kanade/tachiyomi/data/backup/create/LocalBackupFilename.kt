package eu.kanade.tachiyomi.data.backup.create

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class LocalBackupFilename(legacyApplicationId: String) {
    private val pattern = """(?:Miauyomi|${Regex.escape(legacyApplicationId)})_(\d{4}-\d{2}-\d{2}_\d{2}-\d{2})\.tachibk""".toRegex()

    fun create(date: Date = Date()): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(date)
        return "Miauyomi_$timestamp.tachibk"
    }

    // Keep automatic rotation chronological across the app's own old and new names.
    // A backup imported from another application is never a rotation candidate.
    fun timestamp(filename: String?): String? = filename?.let { pattern.matchEntire(it)?.groupValues?.get(1) }
}
