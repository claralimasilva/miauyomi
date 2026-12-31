package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale
import java.util.concurrent.TimeUnit

// Public discovery is separate from the authenticated selection-receipt protocol.
internal data class MiauboxdPublicCandidate(
    val id: String,
    val title: String,
    val cover: String?,
    val provider: String,
    val aliases: Set<String> = emptySet(),
    val searchTitles: Set<String> = emptySet(),
)

internal object MiauboxdPublicCatalogCodec {
    fun normalize(raw: String) = raw.trim()
        .replace('’', '\'')
        .replace('‘', '\'')
        .replace('ʼ', '\'')
        .replace(Regex("\\s+"), " ")
        .lowercase(Locale.ROOT)

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.arr(key: String) = this[key] as? JsonArray
    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun String?.cleanTitle() = this?.trim()?.takeIf {
        it.length in 1..160 && it.none(Char::isISOControl)
    }

    private fun qualifiedId(prefix: String, value: String?): String? =
        value?.takeIf { Regex("[1-9][0-9]{0,8}").matches(it) }?.let { "$prefix:manga:$it" }

    private fun cover(raw: String?): String? {
        val url = runCatching { raw?.toHttpUrl() }.getOrNull() ?: return null
        return raw.takeIf {
            url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 &&
                url.query == null && url.fragment == null &&
                url.host in setOf("s4.anilist.co", "cdn.myanimelist.net", "media.kitsu.io")
        }
    }

    fun parse(provider: String, raw: String): List<MiauboxdPublicCandidate> {
        val root = Json.parseToJsonElement(raw) as? JsonObject ?: error("Invalid catalog")
        val rows = when (provider) {
            "AniList" -> root.obj("data")?.obj("Page")?.arr("media")
            else -> root.arr("data")
        } ?: error("Invalid catalog response")
        return rows.take(10).mapNotNull { value ->
            val row = value as? JsonObject ?: return@mapNotNull null
            when (provider) {
                "AniList" -> {
                    if (row.str("isAdult") != "false" || row.str("format") in setOf(null, "NOVEL")) return@mapNotNull null
                    val id = qualifiedId("anilist", row.str("id")) ?: return@mapNotNull null
                    val title = row.obj("title") ?: return@mapNotNull null
                    val name = title.str("english").cleanTitle() ?: title.str("romaji").cleanTitle()
                        ?: title.str("native").cleanTitle() ?: return@mapNotNull null
                    MiauboxdPublicCandidate(
                        id,
                        name,
                        cover(row.obj("coverImage")?.str("large")),
                        provider,
                        setOfNotNull(qualifiedId("mal", row.str("idMal"))),
                        setOfNotNull(title.str("english").cleanTitle(), title.str("romaji").cleanTitle(), title.str("native").cleanTitle()),
                    )
                }
                "Tenrai" -> {
                    if (row.str("type")?.lowercase(Locale.ROOT) in setOf(null, "novel", "light novel")) return@mapNotNull null
                    val id = qualifiedId("mal", row.str("mal_id")) ?: return@mapNotNull null
                    val name = row.str("title").cleanTitle() ?: row.str("title_english").cleanTitle() ?: return@mapNotNull null
                    val image = row.obj("images")?.obj("jpg")
                    MiauboxdPublicCandidate(
                        id,
                        name,
                        cover(image?.str("large_image_url") ?: image?.str("image_url")),
                        provider,
                        searchTitles = setOfNotNull(row.str("title").cleanTitle(), row.str("title_english").cleanTitle(), row.str("title_japanese").cleanTitle()),
                    )
                }
                "Kitsu" -> {
                    val attrs = row.obj("attributes") ?: return@mapNotNull null
                    if (attrs.str("nsfw") != "false" || attrs.str("subtype")?.lowercase(Locale.ROOT) in setOf(null, "novel", "lightnovel")) return@mapNotNull null
                    val id = qualifiedId("kitsu", row.str("id")) ?: return@mapNotNull null
                    val title = attrs.obj("titles")
                    val name = attrs.str("canonicalTitle").cleanTitle() ?: title?.str("en").cleanTitle()
                        ?: title?.str("en_jp").cleanTitle() ?: return@mapNotNull null
                    val image = attrs.obj("posterImage")
                    MiauboxdPublicCandidate(
                        id,
                        name,
                        cover(image?.str("large") ?: image?.str("medium")),
                        provider,
                        searchTitles = setOfNotNull(attrs.str("canonicalTitle").cleanTitle(), title?.str("en").cleanTitle(), title?.str("en_jp").cleanTitle(), title?.str("ja_jp").cleanTitle()),
                    )
                }
                else -> null
            }
        }.distinctBy { it.id }
    }

    // Public discovery is only a suggestion, never proof of identity.
    // Require the query words in one provider-supplied title variant. The
    // final word may be a prefix for incomplete input; no fuzzy substring.
    private fun words(value: String): List<String> =
        Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(normalize(value)).map { it.value }.toList()

    fun relevant(term: String, items: List<MiauboxdPublicCandidate>): List<MiauboxdPublicCandidate> {
        val requested = words(term)
        if (requested.isEmpty()) return emptyList()
        return items.filter { item ->
            (item.searchTitles + item.title).any { title ->
                val actual = words(title)
                requested.withIndex().all { (index, token) ->
                    actual.any { it == token || (index == requested.lastIndex && it.startsWith(token)) }
                }
            }
        }.sortedByDescending { item ->
            (item.searchTitles + item.title).any { words(it) == requested }
        }
    }

    // Do not silently merge titles or ambiguous provider identities; exact IDs only.
    fun combine(first: List<MiauboxdPublicCandidate>, second: List<MiauboxdPublicCandidate>) =
        (first + second).distinctBy { it.id }.take(20)

    fun request(provider: String, term: String): Request {
        val q = normalize(term)
        require(MiauboxdLookupQuery.parse(q) is MiauboxdLookupQuery.Title)
        return when (provider) {
            "AniList" -> Request.Builder().url("https://graphql.anilist.co/")
                .post(
                    buildJsonObject {
                        put("query", "query(\$search:String){Page(page:1,perPage:10){media(search:\$search,type:MANGA,isAdult:false){id idMal title{romaji english native} format isAdult coverImage{large}}}}")
                        putJsonObject("variables") { put("search", q) }
                    }.toString().toRequestBody("application/json".toMediaType()),
                ).build()
            "Tenrai" -> Request.Builder().url(
                "https://api.tenrai.org/v1/manga".toHttpUrl().newBuilder()
                    .addQueryParameter("q", q).addQueryParameter("page", "1")
                    .addQueryParameter("limit", "10").addQueryParameter("sfw", "true").build(),
            ).build()
            "Kitsu" -> Request.Builder().url(
                "https://kitsu.io/api/edge/manga".toHttpUrl().newBuilder()
                    .addQueryParameter("filter[text]", q).addQueryParameter("page[limit]", "8").build(),
            ).build()
            else -> error("Unknown provider")
        }
    }
}

internal class MiauboxdPublicCatalog {
    private val client = Injekt.get<NetworkHelper>().client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun search(term: String): List<MiauboxdPublicCandidate> {
        var failed = false
        suspend fun fetch(provider: String): List<MiauboxdPublicCandidate> {
            return try {
                withContext(Dispatchers.IO) {
                    client.newCall(MiauboxdPublicCatalogCodec.request(provider, term)).await().use { response ->
                        check(response.isSuccessful)
                        val raw = response.peekBody(1_048_577).bytes()
                        check(raw.size <= 1_048_576)
                        MiauboxdPublicCatalogCodec.relevant(term, MiauboxdPublicCatalogCodec.parse(provider, raw.decodeToString()))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
                emptyList()
            }
        }
        val first = fetch("AniList")
        val second = if (first.size < 3) fetch("Tenrai") else emptyList()
        val combined = MiauboxdPublicCatalogCodec.combine(first, second)
        val results = if (combined.isEmpty()) fetch("Kitsu") else combined
        if (results.isEmpty() && failed) error("Catalog unavailable")
        return results
    }
}

/**
 * Public fallback has its own result identity, not the private lookup's error state.
 * A terminal private result can schedule public search before a Compose effect runs.
 */
internal data class MiauboxdPublicFallbackKey(val query: String, val generation: Long)

internal data class MiauboxdPublicFallbackSnapshot(
    val key: MiauboxdPublicFallbackKey,
    val items: List<MiauboxdPublicCandidate>?,
)

internal sealed interface MiauboxdPublicFallbackView {
    data object Hidden : MiauboxdPublicFallbackView
    data object Pending : MiauboxdPublicFallbackView
    data object Empty : MiauboxdPublicFallbackView
    data object Failed : MiauboxdPublicFallbackView
    data class Found(val items: List<MiauboxdPublicCandidate>) : MiauboxdPublicFallbackView
}

internal fun miauboxdPublicFallbackAllowed(state: MiauboxdSearchState): Boolean =
    state == MiauboxdSearchState.Empty || state == MiauboxdSearchState.Unavailable ||
        state == MiauboxdSearchState.Failed || state == MiauboxdSearchState.Refine ||
        state == MiauboxdSearchState.ReceiptTimeUnavailable

internal fun miauboxdPublicFallbackKey(
    state: MiauboxdSearchState,
    query: String,
    generation: Long,
    privatePending: Boolean,
): MiauboxdPublicFallbackKey? =
    if (!privatePending && miauboxdPublicFallbackAllowed(state) &&
        MiauboxdLookupQuery.parse(query) is MiauboxdLookupQuery.Title
    ) {
        MiauboxdPublicFallbackKey(query, generation)
    } else {
        null
    }

internal fun miauboxdPublicFallbackView(
    key: MiauboxdPublicFallbackKey?,
    snapshot: MiauboxdPublicFallbackSnapshot?,
): MiauboxdPublicFallbackView = when {
    key == null -> MiauboxdPublicFallbackView.Hidden
    snapshot == null || snapshot.key != key -> MiauboxdPublicFallbackView.Pending
    snapshot.items == null -> MiauboxdPublicFallbackView.Failed
    snapshot.items.isEmpty() -> MiauboxdPublicFallbackView.Empty
    else -> MiauboxdPublicFallbackView.Found(snapshot.items)
}
