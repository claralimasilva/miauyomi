package eu.kanade.domain.extension.interactor

import eu.kanade.domain.extension.model.Extensions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.AvailableExtensionVersionComparator
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import mihon.domain.extension.model.NO_SIGNING_KEY

class GetExtensionsByType(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {

    fun subscribe(missingSourceId: Long? = null): Flow<Extensions> {
        val showNsfwSources = preferences.showNsfwSource().get()

        return combine(
            preferences.enabledLanguages().changes(),
            extensionManager.installedExtensionsFlow,
            extensionManager.untrustedExtensionsFlow,
            extensionManager.availableExtensionsFlow,
        ) { enabledLanguages, _installed, _untrusted, _available ->
            val (updates, installed) = _installed
                .filter { (showNsfwSources || !it.isNsfw) }
                .sortedWith(
                    compareBy<Extension.Installed> {
                        !it.isObsolete /* SY --> */ && !it.isRedundant /* SY <-- */
                    }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
                .partition { it.hasUpdate }

            val untrusted = _untrusted
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            val permitted = permittedAvailableExtensions(
                _available,
                _installed,
                _untrusted,
                showNsfwSources,
                exactLookup = missingSourceId != null,
            )
            val missing = missingSourceId?.let { resolveMissingSource(it, updates + installed, permitted) }
            fun matchesMissing(extension: Extension): Boolean =
                missingSourceId == null || extension.packageIdentity() == missing?.identity

            val matchedAvailable = permitted.filter(::matchesMissing)
            val uniqueAvailable = if (missingSourceId == null) {
                matchedAvailable
            } else {
                matchedAvailable
                    .filter { extension -> extension.sources.any { it.id == missingSourceId } }
                    .groupBy { it.packageIdentity() }
                    .values
                    .map { it.maxWith(AvailableExtensionVersionComparator) }
            }
            val available = uniqueAvailable
                .flatMap { ext ->
                    val sources = ext.sources.filter {
                        shouldExposeExtensionSource(it.id, it.lang, enabledLanguages, missingSourceId)
                    }
                    val uniqueSources = if (missingSourceId == null) sources else sources.distinctBy { it.id }
                    uniqueSources.map {
                        ext.copy(
                            name = it.name,
                            lang = it.lang,
                            pkgName = "${ext.pkgName}-${it.id}",
                            sources = listOf(it),
                        )
                    }
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            Extensions(
                updates = updates.filter(::matchesMissing),
                installed = installed.filter(::matchesMissing),
                available = available,
                untrusted = untrusted,
                missingSourceLabel = missing?.label,
                missingSourceConflict = missing?.conflict == true,
            )
        }
    }
}

/**
 * An exact missing-source lookup is not restricted by the browse language filter.
 * All store, signature, blacklist and content restrictions are applied before this step.
 */
internal fun shouldExposeExtensionSource(
    sourceId: Long,
    lang: String,
    enabledLanguages: Set<String>,
    missingSourceId: Long?,
): Boolean = if (missingSourceId == null) lang in enabledLanguages else sourceId == missingSourceId

internal fun permittedAvailableExtensions(
    available: List<Extension.Available>,
    installed: List<Extension.Installed>,
    untrusted: List<Extension.Untrusted>,
    showNsfwSources: Boolean,
    exactLookup: Boolean = false,
): List<Extension.Available> = available.filter { extension ->
    installed.none {
        it.packageIdentity() == extension.packageIdentity() || (exactLookup && it.pkgName == extension.pkgName)
    } &&
        untrusted.none {
            it.packageIdentity() == extension.packageIdentity() || (exactLookup && it.pkgName == extension.pkgName)
        } &&
        (showNsfwSources || !extension.isNsfw)
}

/** Do not use a display name or the UI's package-with-source-ID suffix as identity. */
internal data class MissingExtensionIdentity(val pkgName: String, val signatureHash: String)

internal data class MissingSourceResolution(
    val identity: MissingExtensionIdentity? = null,
    val label: String? = null,
    val conflict: Boolean = false,
)

private fun Extension.packageIdentity() = MissingExtensionIdentity(pkgName, signatureHash)

internal fun resolveMissingSource(
    sourceId: Long,
    permittedInstalled: List<Extension.Installed>,
    permittedAvailable: List<Extension.Available>,
): MissingSourceResolution {
    fun label(name: String, fallback: String, lang: String): String? {
        val valid = sequenceOf(name, fallback)
            .firstOrNull { it.isNotBlank() && it != sourceId.toString() }
            ?: return null
        return if (lang.isBlank()) valid else "$valid (${lang.uppercase()})"
    }

    // A single APK must not describe the same ID as different sources.
    // Identical duplicate metadata is harmless; incompatible claims fail closed.
    val conflictingMetadata = permittedAvailable.any { extension ->
        extension.sources.filter { it.id == sourceId }.distinct().size > 1
    }
    if (conflictingMetadata) {
        return MissingSourceResolution(conflict = true)
    }

    val claims = buildList {
        permittedInstalled.forEach { extension ->
            extension.sources.filter { it.id == sourceId }.forEach { source ->
                add(extension.packageIdentity() to label(source.name, extension.name, source.lang))
            }
        }
        permittedAvailable.forEach { extension ->
            extension.sources.filter { it.id == sourceId }.forEach { source ->
                add(extension.packageIdentity() to label(source.name, extension.name, source.lang))
            }
        }
    }
    val identities = claims.map { it.first }.distinct()
    if (identities.any { it.pkgName.isBlank() || it.signatureHash.isBlank() || it.signatureHash == NO_SIGNING_KEY }) {
        return MissingSourceResolution(conflict = identities.size > 1)
    }
    if (identities.size > 1) return MissingSourceResolution(conflict = true)
    val identity = identities.singleOrNull() ?: return MissingSourceResolution()
    return MissingSourceResolution(
        identity = identity,
        label = claims.mapNotNull { it.second }.distinct().singleOrNull(),
    )
}
