package eu.kanade.tachiyomi.data.miau

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** A local, explicitly requested draft. No work IDs, locator, cover or reading data. */
internal data class MiauboxdCustomDraft(
    val title: String,
    val author: String?,
    val artist: String?,
    val synopsis: String?,
    val genres: List<String>,
) {
    fun json(): String = buildJsonObject {
        author?.let { put("author", it) }
        artist?.let { put("artist", it) }
        synopsis?.let { put("synopsis", it) }
        if (genres.isNotEmpty()) {
            putJsonArray("genres") {
                genres.forEach { add(JsonPrimitive(it)) }
            }
        }
    }.toString()

    companion object {
        private val tags = Regex("<[^>]*>")
        private val links = Regex("(?i)(?:https?://|content://|file://|ftp://|www\\.)\\S+")

        private fun clean(value: String?, limit: Int): String? {
            val text = value.orEmpty().take(32_768)
                .replace(tags, " ")
                .replace(links, " ")
                .map { if (it.isISOControl() || it == '<' || it == '>') ' ' else it }
                .joinToString("")
                .replace(Regex("\\s+"), " ").trim()
            if (text.isEmpty()) return null
            val safe = StringBuilder()
            text.codePoints().forEach { point ->
                if (point !in 0xD800..0xDFFF && point !in 0x202A..0x202E && point !in 0x2066..0x2069 &&
                    point != 0x061C && point != 0x200E && point != 0x200F
                ) {
                    safe.appendCodePoint(point)
                }
            }
            val normalized = safe.toString()
            return normalized.substring(0, normalized.offsetByCodePoints(0, minOf(limit, normalized.codePointCount(0, normalized.length))))
                .trim().takeIf(String::isNotEmpty)
        }

        fun from(title: String, author: String?, artist: String?, synopsis: String?, genres: List<String>?): MiauboxdCustomDraft? {
            return MiauboxdCustomDraft(
                clean(title, 160) ?: return null,
                clean(author, 160),
                clean(artist, 160),
                clean(synopsis, 2400),
                genres.orEmpty().take(48).mapNotNull { clean(it, 60) }.distinct().take(12),
            )
        }
    }
}
