package eu.kanade.tachiyomi.data.miau

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.Locale

// KMK -->
/** Only the exact, bounded, single-work query described by Miauboxd #221. */
internal sealed interface MiauboxdLookupQuery {
    data class CatalogId(val value: String) : MiauboxdLookupQuery
    data class Title(val value: String) : MiauboxdLookupQuery

    companion object {
        private val qualifiedId = Regex("(anilist|mal|kitsu):manga:[1-9][0-9]{0,11}")

        fun parse(raw: String): MiauboxdLookupQuery? {
            val value = raw.trim()
            if (value.any { it.isISOControl() } || value.length !in 3..160) return null
            if (qualifiedId.matches(value)) return CatalogId(value)
            if (value.contains(":manga:", ignoreCase = true)) return null
            return Title(value)
        }

        fun validId(value: String): Boolean = qualifiedId.matches(value)

        fun normalizedTitle(value: String): String = value.trim()
            .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
    }
}

/** Private candidate projection: no fabricated publishing/personal fields. */
internal data class MiauboxdWorkCandidate(
    val recordId: String,
    val title: String,
    val author: String? = null,
    val source: String? = null,
    val publisher: String? = null,
    val language: String? = null,
    val releaseYear: String? = null,
    val externalIds: List<String> = emptyList(),
) {
    fun validFor(query: MiauboxdLookupQuery): Boolean {
        fun field(value: String?, limit: Int) =
            value == null || (value.length <= limit && value.none { it.isISOControl() })
        return recordId.isNotBlank() && field(recordId, 180) &&
            title.isNotBlank() && field(title, 160) && field(author, 160) &&
            field(source, 160) && field(publisher, 160) && field(language, 32) &&
            field(releaseYear, 16) && externalIds.size <= 12 &&
            externalIds.all { MiauboxdLookupQuery.validId(it) } &&
            externalIds.distinct().size == externalIds.size &&
            when (query) {
                is MiauboxdLookupQuery.CatalogId -> query.value in externalIds
                is MiauboxdLookupQuery.Title -> MiauboxdLookupQuery.normalizedTitle(title) ==
                    MiauboxdLookupQuery.normalizedTitle(query.value)
            }
    }
}

/** Local context only; not a wire body or authorization assertion. */
internal data class MiauboxdSearchScope(
    val ownerId: String,
    val storageKey: String,
    val sessionEpoch: Long,
    val referenceGeneration: String?,
    val workKey: String,
)

internal sealed interface MiauboxdLookupResult {
    data object Unavailable : MiauboxdLookupResult
    data class Matches(val candidates: List<MiauboxdReceiptCandidate>, val moreCandidates: Boolean) : MiauboxdLookupResult
}

/** No production implementation until the #240 authority is proved and deployed. */
internal interface MiauboxdRemoteSearchTransport {
    suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): MiauboxdLookupResult

    // #240: the only confirmation proof is the selected short-lived receipt.
    // No client-assembled record/title fields or v1 fallback.
    suspend fun confirm(
        scope: MiauboxdSearchScope,
        receipt: MiauboxdSelectionReceipt,
    ): MiauboxdConfirmResult
}

internal object UnavailableMiauboxdSearchTransport : MiauboxdRemoteSearchTransport {
    override suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery) =
        MiauboxdLookupResult.Unavailable

    override suspend fun confirm(
        scope: MiauboxdSearchScope,
        receipt: MiauboxdSelectionReceipt,
    ) = MiauboxdConfirmResult.Unavailable
}

internal sealed interface MiauboxdSearchState {
    data object Ready : MiauboxdSearchState
    data object Loading : MiauboxdSearchState
    data object Invalid : MiauboxdSearchState
    data object Empty : MiauboxdSearchState
    data object Refine : MiauboxdSearchState
    data object Unavailable : MiauboxdSearchState
    data object ReceiptTimeUnavailable : MiauboxdSearchState
    data object Failed : MiauboxdSearchState
    data object Invalidated : MiauboxdSearchState
    data class Results(
        val query: MiauboxdLookupQuery,
        val items: List<MiauboxdWorkCandidate>,
        val selected: MiauboxdWorkCandidate? = null,
        val confirming: Boolean = false,
    ) : MiauboxdSearchState

    // Test transport acknowledgement is not a persisted remote link.
    data object FixtureAcknowledged : MiauboxdSearchState
    data object Linked : MiauboxdSearchState
}

/** Navigation only: no private record ID, receipt or work key leaves this app. */
internal data class MiauboxdHandoffTarget(
    val title: String,
    val workId: String = MiauboxdLocalReference.LOOKUP_ID,
    val found: Boolean = false,
)

private val handoffCatalogId = Regex("(anilist|mal|kitsu):manga:[1-9][0-9]{0,8}")

/** Returns the highest-priority canonical ID (AniList > MAL > Kitsu) if unambiguous per provider. */
internal fun preferredMiauboxdCatalogId(externalIds: Iterable<String>): String? {
    val valid = externalIds.filter(handoffCatalogId::matches).distinct()
    val byProvider = valid.groupBy { it.substringBefore(':') }
    for (provider in listOf("anilist", "mal", "kitsu")) {
        val ids = byProvider[provider] ?: continue
        if (ids.size == 1) return ids.single()
    }
    return null
}

internal fun MiauboxdSearchState.handoffTarget(
    rawQuery: String,
    originalTitle: String,
    fallbackWorkId: String = MiauboxdLocalReference.LOOKUP_ID,
): MiauboxdHandoffTarget {
    val query = MiauboxdLookupQuery.parse(rawQuery)
    val results = (this as? MiauboxdSearchState.Results)?.takeIf { !it.confirming && it.query == query }
    val candidate = results?.let { it.selected ?: it.items.singleOrNull() }
    val fallbackTitle = (query as? MiauboxdLookupQuery.Title)?.value ?: originalTitle
    val requestedId = (query as? MiauboxdLookupQuery.CatalogId)?.value?.takeIf(handoffCatalogId::matches)
    val verifiedFallback = fallbackWorkId.takeIf(handoffCatalogId::matches)
    val matchesOriginalTitle = query is MiauboxdLookupQuery.Title &&
        MiauboxdLookupQuery.normalizedTitle(query.value) == MiauboxdLookupQuery.normalizedTitle(originalTitle)
    if (candidate == null || results == null) {
        val workId = requestedId
            ?: (if (matchesOriginalTitle) verifiedFallback else null)
            ?: MiauboxdLocalReference.LOOKUP_ID
        return MiauboxdHandoffTarget(fallbackTitle, workId)
    }
    // A shared alias is not a distinct destination. Prefer the user's queried
    // ID only when it identifies this candidate uniquely among these results.
    val uniqueAliases = candidate.externalIds.filter { id ->
        handoffCatalogId.matches(id) && results.items.count { id in it.externalIds } == 1
    }
    val id = requestedId?.takeIf { it in uniqueAliases } ?: uniqueAliases.firstOrNull()
    return MiauboxdHandoffTarget(
        title = candidate.title,
        workId = id ?: MiauboxdLocalReference.LOOKUP_ID,
        found = results.items.size == 1 || id != null,
    )
}

internal fun shouldStartInitialLookup(
    initialLookupAttempted: Boolean,
    confirming: Boolean,
    fallbackBusy: Boolean,
    state: MiauboxdSearchState,
): Boolean = !initialLookupAttempted &&
    !confirming &&
    !fallbackBusy &&
    state != MiauboxdSearchState.Invalidated

/** Main-context coordinator; each UI action replaces the previous generation. */
internal class MiauboxdSearchCoordinator(
    private val scope: MiauboxdSearchScope,
    private val transport: MiauboxdRemoteSearchTransport = UnavailableMiauboxdSearchTransport,
    private val now: () -> Instant = Instant::now,
    private val stillCurrent: suspend () -> Boolean,
) {
    private val mutableState = MutableStateFlow<MiauboxdSearchState>(MiauboxdSearchState.Ready)
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var closed = false
    private var initialLookupStarted = false
    private var receipts = emptyMap<String, MiauboxdSelectionReceipt>()

    fun edit() {
        if (closed) return
        generation++
        receipts = emptyMap()
        mutableState.value = MiauboxdSearchState.Ready
    }

    fun close() {
        closed = true
        generation++
        receipts = emptyMap()
        mutableState.value = MiauboxdSearchState.Invalidated
    }

    private fun active(token: Long) = !closed && token == generation

    private suspend fun eligible(token: Long): Boolean {
        if (!active(token)) return false
        val current = stillCurrent()
        if (!active(token)) return false
        if (!current) close()
        return current
    }

    private fun hasDuplicateReceipts(candidates: List<MiauboxdReceiptCandidate>): Boolean {
        val proofs = candidates.mapNotNull { it.receipt }
        return proofs.indices.any { i -> (0 until i).any { j -> proofs[i].sameToken(proofs[j]) } }
    }

    /** Starts at most one automatic lookup per coordinator instance using the pre-filled query. */
    suspend fun lookupInitial(raw: String): Boolean {
        if (closed || initialLookupStarted || (mutableState.value as? MiauboxdSearchState.Results)?.confirming == true) {
            return false
        }
        initialLookupStarted = true
        lookup(raw)
        return true
    }

    suspend fun lookup(raw: String) {
        if (closed || (mutableState.value as? MiauboxdSearchState.Results)?.confirming == true) return
        val token = ++generation
        receipts = emptyMap()
        val query = MiauboxdLookupQuery.parse(raw)
        if (query == null || !MiauboxdReceiptWire.validScope(scope)) {
            mutableState.value = MiauboxdSearchState.Invalid
            return
        }
        mutableState.value = MiauboxdSearchState.Loading
        try {
            if (!eligible(token)) return
            val result = transport.lookup(scope, query)
            if (!eligible(token)) return
            mutableState.value = when (result) {
                MiauboxdLookupResult.Unavailable -> MiauboxdSearchState.Unavailable
                is MiauboxdLookupResult.Matches -> when {
                    result.candidates.size > 5 ||
                        result.candidates.map { it.candidate.recordId }.distinct().size != result.candidates.size ||
                        result.candidates.any { !it.candidate.validFor(query) } ||
                        hasDuplicateReceipts(result.candidates) -> MiauboxdSearchState.Failed
                    result.moreCandidates -> MiauboxdSearchState.Refine
                    result.candidates.isEmpty() -> MiauboxdSearchState.Empty
                    result.candidates.any { it.receipt?.validAt(now(), scope) != true } ->
                        MiauboxdSearchState.Refine
                    else -> {
                        receipts = result.candidates.associate { it.candidate.recordId to requireNotNull(it.receipt) }
                        MiauboxdSearchState.Results(
                            query,
                            result.candidates.map { it.candidate.copy(externalIds = it.candidate.externalIds.toList()) },
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            if (active(token)) close()
            throw e
        } catch (_: MiauboxdReceiptTimeUnavailable) {
            if (active(token)) {
                receipts = emptyMap()
                mutableState.value = MiauboxdSearchState.ReceiptTimeUnavailable
            }
        } catch (_: Exception) {
            if (active(token)) {
                receipts = emptyMap()
                mutableState.value = MiauboxdSearchState.Failed
            }
        }
    }

    fun select(candidate: MiauboxdWorkCandidate) {
        val results = mutableState.value as? MiauboxdSearchState.Results ?: return
        if (!closed && !results.confirming && candidate in results.items) {
            mutableState.value = results.copy(selected = results.items.first { it == candidate })
        }
    }

    suspend fun confirm() {
        val results = mutableState.value as? MiauboxdSearchState.Results ?: return
        val selected = results.selected ?: return
        if (closed || results.confirming) return
        val receipt = receipts[selected.recordId]
        if (receipt == null || !receipt.validAt(now(), scope)) {
            receipts = emptyMap()
            mutableState.value = MiauboxdSearchState.Refine
            return
        }
        val token = ++generation
        mutableState.value = results.copy(confirming = true)
        try {
            if (!eligible(token)) return
            if (!receipt.validAt(now(), scope)) {
                receipts = emptyMap()
                mutableState.value = MiauboxdSearchState.Refine
                return
            }
            val response = transport.confirm(scope, receipt)
            if (!eligible(token)) return
            mutableState.value = when (response) {
                is MiauboxdConfirmResult.Acknowledged -> {
                    receipts = emptyMap()
                    // Still fixture-only: never persist/display a real link.
                    MiauboxdSearchState.FixtureAcknowledged
                }
                MiauboxdConfirmResult.Confirmed -> {
                    receipts = emptyMap()
                    MiauboxdSearchState.Linked
                }
                MiauboxdConfirmResult.Retryable -> {
                    if (receipt.validAt(now(), scope)) {
                        // An uncertain reply may already have committed. Keep
                        // only the same candidate/receipt for an explicit retry.
                        receipts = mapOf(selected.recordId to receipt)
                        results.copy(items = listOf(selected), confirming = false)
                    } else {
                        receipts = emptyMap()
                        MiauboxdSearchState.Refine
                    }
                }
                MiauboxdConfirmResult.Conflict -> {
                    receipts = emptyMap()
                    MiauboxdSearchState.Refine
                }
                MiauboxdConfirmResult.Unavailable -> {
                    receipts = emptyMap()
                    MiauboxdSearchState.Unavailable
                }
                MiauboxdConfirmResult.Invalid -> {
                    receipts = emptyMap()
                    MiauboxdSearchState.Failed
                }
            }
        } catch (e: CancellationException) {
            if (active(token)) close()
            throw e
        } catch (_: Exception) {
            if (active(token)) {
                receipts = emptyMap()
                mutableState.value = MiauboxdSearchState.Failed
            }
        }
    }
}
// KMK <--
