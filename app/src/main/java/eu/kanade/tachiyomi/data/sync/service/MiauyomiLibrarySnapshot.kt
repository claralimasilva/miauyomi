package eu.kanade.tachiyomi.data.sync.service

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
internal data class MiauyomiLibrarySnapshot(
    val schema: Int = 1,
    val manga: List<Work> = emptyList(),
    val categories: List<String> = emptyList(),
    val sources: List<Source> = emptyList(),
) {
    @Serializable
    data class Work(
        val sourceId: String,
        val locator: String,
        val title: String,
        val favorite: Boolean,
        val favoriteChangedAt: Long,
        val addedAt: Long,
        val categories: List<String> = emptyList(),
        val chapters: List<Progress> = emptyList(),
    ) {
        val key get() = sourceId to locator
    }

    @Serializable
    data class Progress(
        val locator: String,
        val title: String,
        val read: Boolean,
        val page: Long,
        val version: Long,
        val number: Double,
        val order: Long,
    )

    @Serializable
    data class Source(
        val id: String,
        val name: String,
        val language: String = "",
        val extensionName: String? = null,
        val extensionPackage: String? = null,
    )

    fun validate() {
        require(schema == 1)
        require(categories.all { it.isNotBlank() && it.length <= 256 })
        // KMK -->
        val categoryNames = categories.toHashSet()
        require(categories.size == categoryNames.size)
        // KMK <--
        require(manga.map { it.key }.distinct().size == manga.size)
        require(sources.map { it.id }.distinct().size == sources.size)
        require(
            sources.all {
                it.id.toLongOrNull()?.toString() == it.id && it.name.length <= 256 &&
                    it.language.length <= 32 && (it.extensionName?.length ?: 0) <= 256 &&
                    (it.extensionPackage == null || extensionPackagePattern.matches(it.extensionPackage))
            },
        )
        require(
            manga.all { work ->
                work.sourceId.toLongOrNull()?.toString() == work.sourceId && work.sourceId != "0" &&
                    isSafeLocator(work.locator) && work.title.isNotBlank() && work.title.length <= 512 &&
                    work.favoriteChangedAt >= 0 && work.addedAt >= 0 &&
                    // KMK -->
                    work.categories.all(categoryNames::contains) &&
                    // KMK <--
                    work.chapters.map { it.locator }.distinct().size == work.chapters.size &&
                    work.chapters.all {
                        isSafeLocator(it.locator) && it.title.length <= 512 && it.page >= 0 &&
                            it.version >= 0 && it.number.isFinite()
                    }
            },
        )
    }

    companion object {
        private val extensionPackagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        fun safeExtensionPackage(value: String?): String? =
            value?.takeIf { it.length <= 256 && extensionPackagePattern.matches(it) }

        // No local paths, private URL credentials, query parameters, fragments or inline data.
        fun isSafeLocator(value: String): Boolean {
            if (value.isBlank() || value.length > 2048 ||
                value.any { it.isISOControl() || it == '\\' } || '?' in value || '#' in value ||
                value.startsWith("//") || value.split('/').any { it == ".." } ||
                listOf("/storage/", "/sdcard/", "/data/", "/mnt/").any { value.startsWith(it, ignoreCase = true) }
            ) {
                return false
            }
            if (':' !in value) return true
            val url = value.toHttpUrlOrNull() ?: return false
            return url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        }

        private fun mergeProgress(local: Progress, remote: Progress): Progress = when {
            local.version > remote.version -> local
            remote.version > local.version -> remote
            local.read != remote.read -> if (local.read) local else remote
            local.page != remote.page -> if (local.page > remote.page) local else remote
            else -> local
        }

        fun merge(local: MiauyomiLibrarySnapshot, remote: MiauyomiLibrarySnapshot): MiauyomiLibrarySnapshot {
            local.validate()
            remote.validate()
            val localWorks = local.manga.associateBy { it.key }
            val remoteWorks = remote.manga.associateBy { it.key }
            val keptWorks = (localWorks.keys + remoteWorks.keys).map { id ->
                val l = localWorks[id]
                val r = remoteWorks[id]
                if (l == null) return@map checkNotNull(r)
                if (r == null) return@map l
                val chosen = when {
                    l.favoriteChangedAt > r.favoriteChangedAt -> l
                    r.favoriteChangedAt > l.favoriteChangedAt -> r
                    l.favorite != r.favorite -> if (l.favorite) l else r
                    else -> l
                }
                val lc = l.chapters.associateBy { it.locator }
                val rc = r.chapters.associateBy { it.locator }
                val chapters = (lc.keys + rc.keys).sorted().map { chapterId ->
                    val a = lc[chapterId]
                    val b = rc[chapterId]
                    when {
                        a == null -> checkNotNull(b)
                        b == null -> a
                        else -> mergeProgress(a, b)
                    }
                }
                val memberships = if (l.favorite && r.favorite) {
                    (l.categories + r.categories).distinct().sorted()
                } else {
                    chosen.categories
                }
                chosen.copy(chapters = chapters, categories = memberships)
            }.sortedWith(compareBy({ it.sourceId }, { it.locator }))
            val ls = local.sources.associateBy { it.id }
            val rs = remote.sources.associateBy { it.id }
            val keptSources = (ls.keys + rs.keys).sorted().map { id ->
                val l = ls[id]
                val r = rs[id]
                if (l == null) return@map checkNotNull(r)
                if (r == null) return@map l
                l.copy(
                    name = l.name.ifBlank { r.name },
                    language = l.language.ifBlank { r.language },
                    extensionName = l.extensionName ?: r.extensionName,
                    extensionPackage = l.extensionPackage ?: r.extensionPackage,
                )
            }
            return MiauyomiLibrarySnapshot(
                manga = keptWorks,
                categories = (remote.categories + local.categories).distinct(),
                sources = keptSources,
            )
        }
    }
}
