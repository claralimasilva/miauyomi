package eu.kanade.presentation.more.settings.screen.data

internal data class RestoreLibraryWork(val id: Long, val sourceId: Long, val title: String)

internal data class RestoreSourceHint(val label: String?, val verifiedPackage: String?)

internal data class RestoreExtensionGroup(
    val key: String,
    val sourceId: Long,
    val label: String?,
    val works: List<RestoreLibraryWork>,
)

internal fun restoreExtensionGroups(
    library: List<RestoreLibraryWork>,
    activeSources: Set<Long>,
    hints: Map<Long, RestoreSourceHint>,
): List<RestoreExtensionGroup> = library
    .asSequence()
    .filter { it.sourceId != 0L && it.sourceId !in activeSources }
    .distinctBy { it.id }
    .groupBy { work ->
        hints[work.sourceId]?.verifiedPackage?.let { "package:$it" } ?: "source:${work.sourceId}"
    }
    .map { (key, works) ->
        val preferred = works.sortedBy { it.sourceId }.firstOrNull { hints[it.sourceId]?.label != null }
            ?: works.minBy { it.sourceId }
        RestoreExtensionGroup(
            key = key,
            sourceId = preferred.sourceId,
            label = hints[preferred.sourceId]?.label,
            works = works.sortedBy { it.title.lowercase() },
        )
    }
    .sortedWith(compareBy<RestoreExtensionGroup> { it.label.orEmpty().lowercase() }.thenBy { it.key })
