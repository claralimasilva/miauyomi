package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.track.TrackerManager
import java.io.Serializable
import java.net.URI
import java.net.URISyntaxException

// KMK -->
internal sealed interface MiauboxdSearchRequest : Serializable {
    val value: String

    data class Title(override val value: String) : MiauboxdSearchRequest

    /** One-use local capability from the signed presence provider, never a work ID. */
    data class OpenLink(override val value: String) : MiauboxdSearchRequest

    data class CatalogId(override val value: String, val trackerId: Long, val remoteId: Long) : MiauboxdSearchRequest

    companion object {
        const val ACTION = "app.clarals.mangaswipe.action.SEARCH_FROM_MIAUBOXD"
        private const val MAX_URI_LENGTH = 2_048
        private const val MAX_TITLE_LENGTH = 200
        private val queryPattern = Regex("(title|id|open)=([A-Za-z0-9_.!~*'()-]|%[0-9a-fA-F]{2})+")
        private val catalogIdPattern = Regex("(anilist|mal|kitsu):manga:([1-9][0-9]{0,8})")
        private val invalidTitleCharacters = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}\\uFFFD]")

        fun parse(action: String?, data: String?): MiauboxdSearchRequest? {
            if (action != ACTION || data == null || data.length > MAX_URI_LENGTH) return null
            val uri = try {
                URI(data)
            } catch (_: URISyntaxException) {
                return null
            }
            if (uri.scheme != "miauyomi" || uri.rawAuthority != "miauboxd" ||
                uri.rawPath != "/v1/search" || uri.rawFragment != null
            ) {
                return null
            }

            val parameter = queryPattern.matchEntire(uri.rawQuery.orEmpty())?.groupValues?.get(1) ?: return null
            val value = uri.query.substringAfter('=')
            return when (parameter) {
                "title" -> title(value)
                "id" -> catalogId(value)
                "open" -> value.takeIf(::canonicalMiauboxdUuid)?.let(::OpenLink)
                else -> null
            }
        }

        fun title(value: String): Title? {
            if (value.length > MAX_TITLE_LENGTH || invalidTitleCharacters.containsMatchIn(value) || !validUtf16(value)) return null
            return value.trim().takeIf { it.isNotEmpty() }?.let(::Title)
        }

        private fun validUtf16(value: String): Boolean {
            var i = 0
            while (i < value.length) {
                val unit = value[i++]
                if (unit.isHighSurrogate()) {
                    if (i >= value.length || !value[i++].isLowSurrogate()) return false
                } else if (unit.isLowSurrogate()) {
                    return false
                }
            }
            return true
        }

        fun restore(kind: String?, value: String?): MiauboxdSearchRequest? = when (kind) {
            "title" -> value?.let(::title)
            "id" -> value?.let(::catalogId)
            else -> null
        }

        private fun catalogId(value: String): CatalogId? {
            val (namespace, id) = catalogIdPattern.matchEntire(value)?.destructured ?: return null
            val trackerId = when (namespace) {
                "anilist" -> TrackerManager.ANILIST
                "mal" -> TrackerManager.MYANIMELIST
                "kitsu" -> TrackerManager.KITSU
                else -> return null
            }
            return CatalogId(value, trackerId, id.toLong())
        }
    }
}

/** The private handoff must not yield an unlocked UI or source query before the app permits access. */
internal fun miauboxdSearchAccessAllowed(
    onboarded: Boolean,
    authenticatorEnabled: Boolean,
    requiresUnlock: Boolean,
    authenticationSupported: () -> Boolean,
): Boolean = onboarded && (!authenticatorEnabled || (!requiresUnlock && authenticationSupported()))

/**
 * A source search is allowed only on the manual title screen, after the local
 * lookup. This function has no side effects: the actual source search must
 * be launched by a user click, not by an externally supplied Intent.
 */
internal fun miauboxdSourceSearchTitle(
    request: MiauboxdSearchRequest,
    localLookupFinished: Boolean,
    interactionAllowed: Boolean,
): String? {
    if (!localLookupFinished || !interactionAllowed || request !is MiauboxdSearchRequest.Title) return null
    return MiauboxdSearchRequest.title(request.value)?.value
}

/** Only one validated, not-yet-consumed request is retained across recreation. */
internal class MiauboxdSearchInbox {
    private var pending: MiauboxdSearchRequest? = null

    fun receive(action: String?, data: String?): Boolean {
        val request = MiauboxdSearchRequest.parse(action, data) ?: return false
        // The capability may enter only through the private secure Activity.
        if (request is MiauboxdSearchRequest.OpenLink) return false
        pending = request
        return true
    }

    fun restore(kind: String?, value: String?) {
        pending = MiauboxdSearchRequest.restore(kind, value)
    }

    fun savedRequest(): Pair<String, String>? = when (val request = pending) {
        is MiauboxdSearchRequest.Title -> "title" to request.value
        is MiauboxdSearchRequest.CatalogId -> "id" to request.value
        is MiauboxdSearchRequest.OpenLink, null -> null
    }

    fun consume(): MiauboxdSearchRequest? = pending.also { pending = null }
}

internal fun canonicalMiauboxdUuid(value: String): Boolean =
    Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(value)

internal const val MIAUBOXD_SEARCH_RESULT_LIMIT = 50

internal data class MiauboxdSearchPage<T>(val items: List<T>, val hasMore: Boolean)

internal fun <T> boundedMiauboxdSearchPage(items: List<T>): MiauboxdSearchPage<T> =
    MiauboxdSearchPage(items.take(MIAUBOXD_SEARCH_RESULT_LIMIT), items.size > MIAUBOXD_SEARCH_RESULT_LIMIT)
/** Exact local queries return at most two distinct favorite IDs. Never
 * auto-navigate based on the separate substring search or its first result.
 */
internal fun uniqueMiauboxdFavoriteId(matches: List<Long>): Long? =
    matches.singleOrNull()?.takeIf { it > 0L }
// KMK <--
