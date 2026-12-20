package eu.kanade.tachiyomi.data.backup.create.creators

import android.app.Application
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.restore.readBackupExtensionReference
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SourcesBackupCreator(
    private val sourceManager: SourceManager = Injekt.get(),
) {

    private val context by lazy { Injekt.get<Application>() }
    private val extensionManager by lazy { Injekt.get<ExtensionManager>() }

    operator fun invoke(mangas: List<BackupManga>): List<BackupSource> {
        return mangas
            .asSequence()
            .map(BackupManga::source)
            .distinct()
            .map(sourceManager::getOrStub)
            .map { it.toBackupSource() }
            .toList()
    }

    private fun Source.toBackupSource(): BackupSource {
        val installed = extensionManager.installedExtensionsFlow.value
            .filter { extension -> extension.sources.any { it.id == id } }
            .distinctBy { it.pkgName }
            .singleOrNull()
        val saved = readBackupExtensionReference(context, id)
        return BackupSource(
            name = name,
            sourceId = id,
            lang = lang,
            extensionName = installed?.name ?: saved.name,
            extensionPackage = installed?.pkgName ?: saved.packageName,
        )
    }
}
