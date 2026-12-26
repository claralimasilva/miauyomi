package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.serialization.Serializable
import tachiyomi.domain.track.model.Track
import java.security.MessageDigest

// KMK -->
/** A catalog hint saved on this device. It does not identify a Miauboxd library record. */
@Serializable
internal data class MiauboxdLocalReference(
    val provider: Provider,
    val id: Long,
    val title: String,
) {
    enum class Provider(val label: String, val namespace: String, val mangaUrl: String) {
        ANILIST("AniList", "anilist", "https://anilist.co/manga/"),
        MYANIMELIST("MyAnimeList", "mal", "https://myanimelist.net/manga/"),
        KITSU("Kitsu", "kitsu", "https://kitsu.app/manga/"),
    }

    fun handoffId(): String =
        if (id in 1..999_999_999L) "${provider.namespace}:manga:$id" else LOOKUP_ID

    companion object {
        const val LOOKUP_ID = "miauyomi:lookup"

        fun candidates(
            tracks: List<Track>,
            mangaTitle: String,
        ): List<MiauboxdLocalReference> = tracks.mapNotNull { it.catalogReference(mangaTitle) }
            .distinctBy { it.provider to it.id }

        /**
         * Suggest a catalog reference from the saved tracker responses for this work.
         * Compare full titles so volume, edition and format qualifiers are preserved.
         */
        fun suggestedCandidate(tracks: List<Track>, originalTitle: String): MiauboxdLocalReference? {
            val title = originalTitle.trim()
            if (title.isEmpty()) return null

            val references = tracks.mapNotNull { track ->
                track.catalogReference(title)?.let { it to track }
            }
            val candidate = references.map { it.first }.distinctBy { it.provider to it.id }.singleOrNull() ?: return null
            if (candidate.handoffId() == LOOKUP_ID) return null

            val officialUrl = candidate.provider.mangaUrl + candidate.id
            return candidate.takeIf {
                references.all { (_, track) ->
                    track.remoteUrl.removeSuffix("/") == officialUrl &&
                        track.title.trim().equals(title, ignoreCase = true)
                }
            }
        }

        private fun Track.catalogReference(fallbackTitle: String): MiauboxdLocalReference? {
            if (remoteId <= 0) return null
            val provider = when (trackerId) {
                TrackerManager.ANILIST -> Provider.ANILIST
                TrackerManager.MYANIMELIST -> Provider.MYANIMELIST
                TrackerManager.KITSU -> Provider.KITSU
                else -> return null
            }
            return MiauboxdLocalReference(provider, remoteId, title.ifBlank { fallbackTitle })
        }

        fun storageKey(
            ownerId: String,
            sourceId: Long,
            sourceUrl: String,
            project: String,
            clientId: String,
            redirect: String,
        ): String {
            // Length framing preserves the original URL and scopes every part.
            require(sourceUrl.isNotBlank())
            val identity = listOf(project, clientId, redirect, ownerId, sourceId.toString(), sourceUrl)
                .joinToString("") { "${it.length}:$it" }
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray()).toHexString()
            return "miauboxd-reference-v1-$digest"
        }
    }
}

internal data class MiauboxdLocalSelection(
    val ownerId: String,
    val storageKey: String,
    val sessionEpoch: Long,
    val generation: String?,
    val reference: MiauboxdLocalReference?,
)
// KMK <--
