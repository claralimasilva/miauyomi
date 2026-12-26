package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.track.TrackerManager
import java.io.Serializable
import java.net.URI
import java.net.URISyntaxException

// KMK -->
internal sealed interface MiauboxdSearchRequest : Serializable {
    val value: String

    data class Title(override val value: String) : MiauboxdSearchRequest

    data class CatalogId(override val value: String, val trackerId: Long, val remoteId: Long) : MiauboxdSearchRequest

    companion object {
        const val ACTION = "app.clarals.mangaswipe.action.SEARCH_FROM_MIAUBOXD"
        private const val MAX_URI_LENGTH = 2_048
        private const val MAX_TITLE_LENGTH = 200
        private val queryPattern = Regex("(title|id)=([A-Za-z0-9_.!~*'()-]|%[0-9a-fA-F]{2})+")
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
                else -> null
            }
        }

        fun title(value: String): Title? {
            if (value.length > MAX_TITLE_LENGTH || invalidTitleCharacters.containsMatchIn(value)) return null
            return value.trim().takeIf { it.isNotEmpty() }?.let(::Title)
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
// KMK <--
