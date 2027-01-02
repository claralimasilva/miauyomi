package eu.kanade.tachiyomi.data.sync.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Base64
import java.util.Locale

internal const val BACKUP_V2_CONTROL_LIMIT = 2048L
internal const val BACKUP_V2_REPLY_LIMIT = 16L * 1024

// Reject duplicate keys before the ordinary JSON decoder can collapse them.
internal fun backupV2Object(raw: String, keys: Set<String>? = null): JsonObject {
    try {
        var index = 0
        fun whitespace() {
            while (index < raw.length && raw[index] in " \r\n\t") index++
        }
        fun take(character: Char) {
            whitespace()
            backupV2Require(index < raw.length && raw[index] == character)
            index++
        }
        fun string(): String {
            whitespace()
            val start = index
            take('"')
            while (index < raw.length) {
                val character = raw[index++]
                if (character == '\\') {
                    backupV2Require(index < raw.length)
                    index++
                } else if (character == '"') {
                    return Json.decodeFromString<String>(raw.substring(start, index))
                }
            }
            throw BackupV2Failure(BackupV2Error.INVALID)
        }
        fun value(depth: Int) {
            backupV2Require(depth <= 12)
            whitespace()
            backupV2Require(index < raw.length)
            when (raw[index]) {
                '{' -> {
                    take('{')
                    whitespace()
                    if (raw.getOrNull(index) == '}') {
                        index++
                        return
                    }
                    val seen = mutableSetOf<String>()
                    while (true) {
                        backupV2Require(seen.add(string()))
                        take(':')
                        value(depth + 1)
                        whitespace()
                        if (raw.getOrNull(index) == '}') {
                            index++
                            break
                        }
                        take(',')
                    }
                }
                '"' -> string()
                '[' -> throw BackupV2Failure(BackupV2Error.INVALID)
                else -> {
                    val start = index
                    while (index < raw.length && raw[index] !in ",} \r\n\t") index++
                    backupV2Require(index > start)
                }
            }
        }
        value(0)
        whitespace()
        backupV2Require(index == raw.length)
        val result = Json.parseToJsonElement(raw) as? JsonObject
            ?: throw BackupV2Failure(BackupV2Error.INVALID)
        return if (keys == null) result else result.only(keys)
    } catch (_: IllegalArgumentException) {
        throw BackupV2Failure(BackupV2Error.INVALID)
    }
}

internal fun JsonObject.only(keys: Set<String>): JsonObject {
    backupV2Require(this.keys == keys)
    return this
}

internal fun JsonObject.text(key: String): String {
    val value = this[key] as? JsonPrimitive
    backupV2Require(value != null && value.isString)
    return requireNotNull(value).content
}

internal fun JsonObject.number(key: String): Int {
    val value = this[key] as? JsonPrimitive
    backupV2Require(value != null && !value.isString && Regex("0|[1-9][0-9]*").matches(value.content))
    return value?.content?.toIntOrNull() ?: throw BackupV2Failure(BackupV2Error.INVALID)
}

internal fun JsonObject.objectField(key: String): JsonObject =
    this[key] as? JsonObject ?: throw BackupV2Failure(BackupV2Error.INVALID)

internal fun JsonObject.integrity(): BackupIntegrity = try {
    BackupIntegrity(number("bytes"), text("sha256"))
} catch (_: IllegalArgumentException) {
    throw BackupV2Failure(BackupV2Error.INVALID)
}

internal fun backupV2Head(value: JsonObject): BackupV2Head {
    value.only(setOf("generation", "consentEpoch", "revision", "activeId"))
    val revision = backupV2Revision(value.text("revision"))
    val epoch = backupV2Revision(value.text("consentEpoch"))
    val active = if (value["activeId"] == JsonNull) null else backupV2Uuid(value.text("activeId"))
    backupV2Require(epoch > 0 && (revision == 0L) == (active == null))
    return BackupV2Head(backupV2Uuid(value.text("generation")), epoch, revision, active)
}

internal fun backupV2Manifest(value: JsonObject): BackupV2Manifest {
    value.only(setOf("id", "generation", "revision", "versionId", "bytes", "sha256"))
    val revision = backupV2Revision(value.text("revision"))
    backupV2Require(revision > 0)
    return BackupV2Manifest(
        backupV2Uuid(value.text("id")),
        backupV2Uuid(value.text("generation")),
        revision,
        backupV2Version(value.text("versionId")),
        value.integrity(),
    )
}

internal fun backupV2Origin(value: String): HttpUrl {
    val origin = value.toHttpUrlOrNull()
        ?: throw BackupV2Failure(BackupV2Error.INVALID)
    backupV2Require(
        origin.isHttps && origin.port == 443 && origin.username.isEmpty() &&
            origin.password.isEmpty() && origin.encodedPath == "/" &&
            origin.encodedQuery == null && origin.fragment == null &&
            (value == "https://${origin.host}" || value == "https://${origin.host}/"),
    )
    return origin
}

// Intentionally not a data class: an accidental toString must not expose URL.
internal class BackupV2Grant private constructor(
    val url: HttpUrl,
    val headers: Map<String, String>,
    val expiry: Instant,
) {
    fun requireLive(now: Instant) = backupV2Require(now < expiry, BackupV2Error.EXPIRED)

    companion object {
        private val signatureDate = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)

        fun parse(
            value: JsonObject,
            storageOrigin: HttpUrl,
            snapshotId: String,
            integrity: BackupIntegrity,
            versionId: String?,
            now: Instant,
        ): BackupV2Grant {
            value.only(setOf("method", "url", "headers", "ttlSeconds", "expiresAt"))
            val upload = versionId == null
            val expectedMethod = if (upload) "PUT" else "GET"
            backupV2Require(value.text("method") == expectedMethod)
            val ttl = value.number("ttlSeconds")
            backupV2Require(ttl in 1..(if (upload) 120 else 60))
            val raw = value.text("url")
            backupV2Require(raw.length <= 8192)
            val uri = runCatching { URI(raw) }.getOrElse { throw BackupV2Failure(BackupV2Error.INVALID) }
            val expectedPath = "/miauyomi-v2/${backupV2Uuid(snapshotId)}.json.gz"
            backupV2Require(
                uri.scheme == "https" && uri.rawAuthority == storageOrigin.host &&
                    uri.rawFragment == null && uri.rawPath == expectedPath,
            )
            val url = raw.toHttpUrlOrNull() ?: throw BackupV2Failure(BackupV2Error.INVALID)
            backupV2Require(
                url.port == 443 && url.host == storageOrigin.host && url.isHttps &&
                    url.encodedPath == expectedPath && url.encodedQuery == uri.rawQuery,
            )
            // Reject unknown/duplicate parameters and unsupplied signed headers.
            val permitted = setOf(
                "X-Amz-Algorithm", "X-Amz-Credential", "X-Amz-Date", "X-Amz-Expires",
                "X-Amz-SignedHeaders", "X-Amz-Signature", "X-Amz-Security-Token", "x-id",
                "X-Amz-Content-Sha256", "versionId",
            )
            backupV2Require(
                url.queryParameterNames.all {
                    it in permitted && url.queryParameterValues(it).size == 1
                },
            )
            backupV2Require(
                url.queryParameter("X-Amz-Algorithm") == "AWS4-HMAC-SHA256" &&
                    url.queryParameter("X-Amz-Expires") == ttl.toString() &&
                    !url.queryParameter("X-Amz-Credential").isNullOrBlank() &&
                    !url.queryParameter("X-Amz-Signature").isNullOrBlank() &&
                    url.queryParameter("versionId") == versionId &&
                    (if (upload) "versionId" !in url.queryParameterNames else url.queryParameterValues("versionId").size == 1),
            )
            val headers = value.objectField("headers")
            val checksum = Base64.getEncoder().encodeToString(
                integrity.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            )
            val expectedHeaders = if (upload) {
                mapOf(
                    "Content-Type" to "application/gzip",
                    "Content-Length" to integrity.bytes.toString(),
                    "If-None-Match" to "*",
                    "x-amz-checksum-sha256" to checksum,
                )
            } else {
                emptyMap()
            }
            headers.only(expectedHeaders.keys)
            backupV2Require(expectedHeaders.all { (name, expected) -> headers.text(name) == expected })
            val signed = (expectedHeaders.keys.map { it.lowercase(Locale.ROOT) } + "host").sorted().joinToString(";")
            backupV2Require(url.queryParameter("X-Amz-SignedHeaders") == signed)
            val signedAt = runCatching {
                LocalDateTime.parse(url.queryParameter("X-Amz-Date"), signatureDate).toInstant(ZoneOffset.UTC)
            }.getOrElse { throw BackupV2Failure(BackupV2Error.INVALID) }
            val expiry = runCatching { OffsetDateTime.parse(value.text("expiresAt")).toInstant() }
                .getOrElse { throw BackupV2Failure(BackupV2Error.INVALID) }
            backupV2Require(
                expiry == signedAt.plusSeconds(ttl.toLong()) &&
                    signedAt <= now.plusSeconds(30) && expiry <= now.plusSeconds(ttl.toLong() + 30),
            )
            return BackupV2Grant(url, expectedHeaders, expiry).also { it.requireLive(now) }
        }
    }
}
