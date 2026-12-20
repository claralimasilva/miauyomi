package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import tachiyomi.domain.source.repository.StubSourceRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal data class BackupExtensionReference(val name: String?, val packageName: String?)

private fun Context.sourceMetadataPreferences() =
    applicationContext.getSharedPreferences("miauyomi_backup_source_metadata", Context.MODE_PRIVATE)

internal fun readBackupExtensionReference(context: Context, sourceId: Long): BackupExtensionReference {
    val preferences = context.sourceMetadataPreferences()
    return BackupExtensionReference(
        name = preferences.getString("$sourceId.name", null),
        packageName = preferences.getString("$sourceId.package", null),
    )
}

internal fun missingExtensionLabel(
    sourceId: Long,
    catalogNames: Iterable<String>,
    savedExtensionName: String?,
    savedSourceName: String?,
): String? {
    fun String?.label() = this?.trim()?.takeIf { it.isNotEmpty() && it != sourceId.toString() }
    return catalogNames.mapNotNull { it.label() }.distinct().singleOrNull()
        ?: savedExtensionName.label()
        ?: savedSourceName.label()
}

internal suspend fun restoreBackupSourceMetadata(
    context: Context,
    sources: List<BackupSource>,
    librarySourceIds: Set<Long>,
    stubSourceRepository: StubSourceRepository = Injekt.get(),
) {
    val preferences = context.sourceMetadataPreferences()
    val editor = preferences.edit()
    val sourcesById = sources.filter { it.sourceId in librarySourceIds }.groupBy { it.sourceId }
    for ((sourceId, records) in sourcesById) {
        val source = records.distinct().singleOrNull() ?: continue
        val existing = stubSourceRepository.getStubSource(sourceId)
        val sourceName = source.name.takeIf { it.isNotBlank() && it != sourceId.toString() }
        if (existing?.name.isNullOrBlank() && sourceName != null) {
            stubSourceRepository.upsertStubSource(sourceId, source.lang, sourceName)
        }
        val extensionName = source.extensionName?.trim()?.takeIf { it.length in 1..256 && it != sourceId.toString() }
        val extensionPackage = source.extensionPackage?.takeIf { it.length <= 255 && packagePattern.matches(it) }
        if (extensionName != null && preferences.getString("$sourceId.name", null) == null) {
            editor.putString("$sourceId.name", extensionName)
        }
        if (extensionPackage != null && preferences.getString("$sourceId.package", null) == null) {
            editor.putString("$sourceId.package", extensionPackage)
        }
    }
    editor.apply()
}

private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
