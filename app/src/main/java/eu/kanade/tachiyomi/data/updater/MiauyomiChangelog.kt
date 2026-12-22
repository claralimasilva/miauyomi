package eu.kanade.tachiyomi.data.updater

import android.content.Context

/** Notas próprias, empacotadas com o APK. O CHANGELOG upstream continua preservado no repositório. */
internal object MiauyomiChangelog {
    private const val ASSET = "miauyomi-changelog.md"
    private const val MAX_NOTES = 6000
    private val heading = Regex("^## Miauyomi (\\d{1,9}\\.\\d{1,9}\\.\\d{1,9})$")
    private val stableVersion = Regex("\\d{1,9}\\.\\d{1,9}\\.\\d{1,9}")

    internal fun localText(context: Context): String =
        runCatching { context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrDefault("")

    internal fun parseHistory(markdown: String): Map<String, String> {
        val sections = linkedMapOf<String, MutableList<String>>()
        var current: MutableList<String>? = null
        markdown.lineSequence().forEach { line ->
            val match = heading.matchEntire(line.trim())
            if (match != null) {
                val version = match.groupValues[1]
                require(!sections.containsKey(version))
                current = mutableListOf()
                sections[version] = checkNotNull(current)
            } else if (line.startsWith("## ")) {
                current = null
            } else {
                current?.add(line)
            }
        }
        return sections.mapValues { (_, body) -> body.joinToString("\n").trim() }
            .filterValues { it.isNotBlank() && it.length <= MAX_NOTES }
    }

    fun forVersion(context: Context, version: String): String? =
        parseHistory(localText(context))[version.removePrefix("v")]

    fun installedHistory(context: Context, installed: String): String {
        val version = installed.removePrefix("v")
        if (!stableVersion.matches(version)) return ""
        val parts = version.split('.').map(String::toInt)
        return parseHistory(localText(context)).filterKeys { candidate ->
            val other = candidate.split('.').map(String::toInt)
            val cmp = other.zip(parts).firstOrNull { (a, b) -> a != b }
            cmp == null || cmp.first < cmp.second
        }.entries.joinToString("\n\n") { (name, notes) -> "## Miauyomi $name\n$notes" }
    }

    // Only accept notes with the precise first heading from the official release for this tag.
    // Displayed as plain Compose Text, without executing/rendering HTML or following links.
    internal fun officialReleaseNotes(tag: String, body: String): String? {
        val version = tag.removePrefix("v")
        if (!stableVersion.matches(version) || body.length > MAX_NOTES ||
            body.trimStart().lineSequence().firstOrNull()?.trim() != "## Miauyomi $version"
        ) {
            return null
        }
        return runCatching { parseHistory(body)[version] }.getOrNull()?.takeIf {
            it.none { ch -> ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t' }
        }
    }
}
