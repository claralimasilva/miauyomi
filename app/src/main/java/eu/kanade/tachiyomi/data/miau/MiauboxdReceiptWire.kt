package eu.kanade.tachiyomi.data.miau

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

// KMK -->
/** A bounded HTTPS Date sample. Never trust the handset wall clock for server receipts. */
internal class MiauboxdReceiptClock(
    dateHeader: String?,
    private val requestStartedMs: Long,
    private val responseReceivedMs: Long,
    private val elapsedNow: () -> Long,
) {
    private val serverDate = dateHeader?.takeIf { it.endsWith(" GMT") }?.let {
        runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
    }

    fun deadline(expiresAt: Instant): () -> Boolean {
        val date = serverDate ?: throw MiauboxdReceiptTimeUnavailable()
        val roundTrip = responseReceivedMs - requestStartedMs
        if (requestStartedMs < 0 || roundTrip !in 0L..30_000L) throw MiauboxdReceiptTimeUnavailable()
        // HTTP Date has second precision. Its next second plus the full round
        // trip is a conservative upper bound on server time at receipt.
        val upper = date.plusSeconds(1)
        if (expiresAt.isAfter(upper.plusSeconds(300))) throw MiauboxdReceiptTimeUnavailable()
        val remaining = Duration.between(upper.plusMillis(roundTrip), expiresAt).toMillis()
        if (remaining !in 1L..300_000L) throw MiauboxdReceiptTimeUnavailable()
        return {
            val elapsed = elapsedNow() - responseReceivedMs
            elapsed in 0L until remaining
        }
    }
}

internal class MiauboxdReceiptTimeUnavailable : IllegalArgumentException("Monitor receipt time unavailable")

/** A short-lived, opaque selection proof. Never put it in UI state, logs or disk. */
internal class MiauboxdSelectionReceipt private constructor(
    private val token: String,
    private val expiresAt: Instant,
    private val scope: MiauboxdSearchScope,
    private val serverDeadline: (() -> Boolean)?,
) {
    fun validAt(now: Instant, expected: MiauboxdSearchScope): Boolean =
        scope == expected && (serverDeadline?.invoke() ?: (expiresAt.isAfter(now) && !expiresAt.isAfter(now.plusSeconds(300))))

    fun sameToken(other: MiauboxdSelectionReceipt): Boolean = token == other.token

    fun confirmationBody(expected: MiauboxdSearchScope, now: Instant): JsonObject {
        require(validAt(now, expected)) { "Selection receipt unavailable" }
        return buildJsonObject {
            put("p_receipt", token)
            put("p_work_key", expected.workKey)
        }
    }

    override fun toString(): String = "MiauboxdSelectionReceipt(redacted)"

    companion object {
        fun parse(
            token: String,
            expiresAt: String,
            scope: MiauboxdSearchScope,
            now: Instant,
            clock: MiauboxdReceiptClock? = null,
        ): MiauboxdSelectionReceipt {
            require(MiauboxdReceiptWire.validScope(scope) && Regex("[0-9a-f]{64}").matches(token))
            val expiry = try {
                Instant.parse(expiresAt)
            } catch (_: Exception) {
                if (clock != null) throw MiauboxdReceiptTimeUnavailable()
                throw IllegalArgumentException("Selection receipt unavailable")
            }
            return MiauboxdSelectionReceipt(token, expiry, scope, clock?.deadline(expiry)).also {
                require(it.validAt(now, scope)) { "Selection receipt unavailable" }
            }
        }
    }
}

internal data class MiauboxdReceiptCandidate(
    val candidate: MiauboxdWorkCandidate,
    val receipt: MiauboxdSelectionReceipt?,
)

internal sealed interface MiauboxdConfirmResult {
    data class Acknowledged(val linkId: UUID) : MiauboxdConfirmResult
    data object Confirmed : MiauboxdConfirmResult
    data object Retryable : MiauboxdConfirmResult
    data object Conflict : MiauboxdConfirmResult
    data object Unavailable : MiauboxdConfirmResult
    data object Invalid : MiauboxdConfirmResult
}

/** Exactly the #240 read_link_v1 projection, not the complete work/history. */
internal data class MiauboxdLinkProjection(
    val title: String,
    val status: String?,
    val rating5: Double?,
    val linkedChapterReads: Int?,
    val maxChapterNumber: Double? = null,
)

/** Pure codecs only. No HTTP client, authorization material, logging or storage. */
internal object MiauboxdReceiptWire {
    const val MATCH_RPC = "miauboxd_miauyomi_match_v2"
    const val CONFIRM_RPC = "miauboxd_miauyomi_confirm_link_v2"
    const val READ_RPC = "miauboxd_miauyomi_read_link_v1"
    private val uuidPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val workKey = Regex("[0-9a-f]{64}")
    private val statuses = setOf("planned", "active", "completed", "paused", "dropped")
    private val candidateFields = setOf(
        "record_id", "title", "author", "source", "publisher", "language", "release_year",
        "external_ids", "more_candidates", "selection_receipt", "receipt_expires_at",
    )

    fun validScope(scope: MiauboxdSearchScope): Boolean =
        scope.ownerId.isNotBlank() && scope.storageKey.isNotBlank() &&
            scope.sessionEpoch >= 0 && workKey.matches(scope.workKey)

    fun matchBody(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): JsonObject {
        require(validScope(scope))
        return buildJsonObject {
            put("p_work_key", scope.workKey)
            put("p_limit", 5)
            when (query) {
                is MiauboxdLookupQuery.CatalogId -> {
                    require(MiauboxdLookupQuery.validId(query.value))
                    put("p_ids", JsonArray(listOf(JsonPrimitive(query.value))))
                }
                is MiauboxdLookupQuery.Title -> {
                    require(MiauboxdLookupQuery.parse(query.value) == query)
                    put("p_title", query.value)
                }
            }
        }
    }

    private fun parse(body: String) = try {
        require(body.length <= 32768)
        rejectDuplicateKeys(body)
        Json.parseToJsonElement(body)
    } catch (_: Exception) {
        throw IllegalArgumentException("Invalid monitor response")
    }

    // kotlinx.serialization's object tree may overwrite duplicate keys.
    // Preflight the bounded raw text, including escaped key spellings, before
    // parsing its grammar with the library. Do not interpret values here.
    private fun rejectDuplicateKeys(body: String) {
        val stack = ArrayDeque<MutableSet<String>>()
        var i = 0
        while (i < body.length) {
            when (body[i]) {
                '{', '[' -> {
                    require(stack.size < 8)
                    stack.addLast(mutableSetOf())
                    i++
                }
                '}', ']' -> {
                    require(stack.isNotEmpty())
                    stack.removeLast()
                    i++
                }
                '"' -> {
                    val start = i++
                    while (i < body.length && body[i] != '"') {
                        if (body[i] == '\\') i++
                        i++
                    }
                    require(i < body.length)
                    i++
                    var next = i
                    while (next < body.length && body[next].isWhitespace()) next++
                    if (next < body.length && body[next] == ':') {
                        val key = Json.parseToJsonElement(body.substring(start, i)) as JsonPrimitive
                        require(stack.isNotEmpty() && stack.last().add(key.content))
                    }
                }
                else -> i++
            }
        }
        require(stack.isEmpty())
    }

    private fun JsonObject.optionalString(key: String): String? {
        val field = getValue(key)
        if (field == JsonNull) return null
        require(field is JsonPrimitive && field.isString)
        return field.content
    }

    private fun uuid(value: String): UUID {
        require(uuidPattern.matches(value) && value != "00000000-0000-0000-0000-000000000000")
        return UUID.fromString(value)
    }

    fun decodeLookup(
        httpStatus: Int,
        body: String,
        scope: MiauboxdSearchScope,
        query: MiauboxdLookupQuery,
        now: Instant,
        clock: MiauboxdReceiptClock? = null,
    ): MiauboxdLookupResult {
        if (httpStatus != 200) return MiauboxdLookupResult.Unavailable
        require(validScope(scope))
        val rows = parse(body) as? JsonArray ?: throw IllegalArgumentException("Invalid monitor response")
        require(rows.size <= 5)
        var more: Boolean? = null
        val candidates = rows.map { value ->
            val row = value as? JsonObject ?: throw IllegalArgumentException("Invalid monitor response")
            require(row.keys == candidateFields)
            val flag = row.getValue("more_candidates") as? JsonPrimitive
            require(flag != null && !flag.isString && flag.booleanOrNull != null)
            val truncated = requireNotNull(flag.booleanOrNull)
            require(more == null || more == truncated)
            more = truncated
            val ids = row.getValue("external_ids") as? JsonArray
                ?: throw IllegalArgumentException("Invalid monitor response")
            val candidate = MiauboxdWorkCandidate(
                recordId = requireNotNull(row.optionalString("record_id")),
                title = requireNotNull(row.optionalString("title")),
                author = row.optionalString("author"),
                source = row.optionalString("source"),
                publisher = row.optionalString("publisher"),
                language = row.optionalString("language"),
                releaseYear = row.optionalString("release_year"),
                externalIds = ids.map {
                    require(it is JsonPrimitive && it.isString)
                    it.content
                },
            )
            require(candidate.validFor(query))
            val token = row.optionalString("selection_receipt")
            val expiry = row.optionalString("receipt_expires_at")
            require((token == null) == (expiry == null))
            val receipt = if (token != null && expiry != null) {
                MiauboxdSelectionReceipt.parse(token, expiry, scope, now, clock)
            } else {
                null
            }
            MiauboxdReceiptCandidate(candidate, receipt)
        }
        require(candidates.map { it.candidate.recordId }.distinct().size == candidates.size)
        val proofs = candidates.mapNotNull { it.receipt }
        require(proofs.indices.all { i -> (0 until i).none { j -> proofs[i].sameToken(proofs[j]) } })
        return MiauboxdLookupResult.Matches(candidates, more == true)
    }

    fun decodeConfirmation(httpStatus: Int, body: String): MiauboxdConfirmResult = when {
        httpStatus == 200 -> try {
            val value = parse(body)
            require(value is JsonPrimitive && value.isString)
            MiauboxdConfirmResult.Acknowledged(uuid(value.content))
        } catch (_: Exception) {
            MiauboxdConfirmResult.Invalid
        }
        httpStatus == 409 -> MiauboxdConfirmResult.Conflict
        httpStatus == 401 || httpStatus == 403 -> MiauboxdConfirmResult.Unavailable
        httpStatus == 408 || httpStatus == 429 || httpStatus in 500..599 -> MiauboxdConfirmResult.Retryable
        else -> MiauboxdConfirmResult.Invalid
    }

    fun readBody(linkId: UUID): JsonObject = buildJsonObject {
        put("p_link_id", uuid(linkId.toString()).toString())
    }

    fun decodeProjection(httpStatus: Int, body: String): MiauboxdLinkProjection? {
        if (httpStatus != 200) return null
        val row = parse(body) as? JsonObject ?: throw IllegalArgumentException("Invalid monitor response")
        val requiredKeys = setOf(
            "title",
            "status",
            "rating_5",
            "linked_chapter_reads",
            "total_chapters",
            "started_at",
            "completed_at",
        )
        require(row.keys == requiredKeys || row.keys == requiredKeys + "max_chapter_number")
        require(listOf("total_chapters", "started_at", "completed_at").all { row[it] == JsonNull })
        val title = requireNotNull(row.optionalString("title"))
        require(title.isNotBlank() && title.codePointCount(0, title.length) <= 160 && title.none { it.isISOControl() })
        val status = row.optionalString("status")
        require(status == null || status in statuses)
        val rating = row.getValue("rating_5")
        val rating5 = if (rating == JsonNull) {
            null
        } else {
            require(rating is JsonPrimitive && !rating.isString)
            requireNotNull(rating.doubleOrNull).also { require(it.isFinite() && it > 0 && it <= 5) }
        }
        val count = row.getValue("linked_chapter_reads")
        val linkedReads = if (count == JsonNull) {
            null
        } else {
            require(count is JsonPrimitive && !count.isString)
            requireNotNull(count.intOrNull).also { require(it in 0..100000) }
        }
        val maxNumber = row["max_chapter_number"]?.takeUnless { it == JsonNull }?.let { number ->
            require(number is JsonPrimitive && !number.isString)
            requireNotNull(number.doubleOrNull).also { require(it.isFinite() && it >= 0.0) }
        }
        return MiauboxdLinkProjection(title, status, rating5, linkedReads, maxNumber)
    }
}
// KMK <--
