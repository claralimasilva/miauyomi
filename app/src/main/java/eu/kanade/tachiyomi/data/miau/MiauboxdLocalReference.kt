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
    enum class Provider(val label: String) {
        ANILIST("AniList"),
        MYANIMELIST("MyAnimeList"),
        KITSU("Kitsu"),
    }

    fun handoffId(): String {
        if (id !in 1..999_999_999L) return "miauyomi:lookup"
        val namespace = when (provider) {
            Provider.ANILIST -> "anilist"
            Provider.MYANIMELIST -> "mal"
            Provider.KITSU -> "kitsu"
        }
        return "$namespace:manga:$id"
    }

    companion object {
        fun candidates(
            tracks: List<Track>,
            mangaTitle: String,
        ): List<MiauboxdLocalReference> = tracks.mapNotNull { track ->
            if (track.remoteId <= 0) return@mapNotNull null
            val provider = when (track.trackerId) {
                TrackerManager.ANILIST -> Provider.ANILIST
                TrackerManager.MYANIMELIST -> Provider.MYANIMELIST
                TrackerManager.KITSU -> Provider.KITSU
                else -> return@mapNotNull null
            }
            MiauboxdLocalReference(provider, track.remoteId, track.title.ifBlank { mangaTitle })
        }.distinctBy { it.provider to it.id }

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
