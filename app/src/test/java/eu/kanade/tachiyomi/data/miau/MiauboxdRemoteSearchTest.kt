package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

// KMK -->
class MiauboxdRemoteSearchTest {
    private val scope = MiauboxdSearchScope("owner-fixture", "key-fixture", 1, null, "a".repeat(64))
    private val now = Instant.parse("2026-12-26T12:00:00Z")
    private val candidate = MiauboxdWorkCandidate(
        recordId = "mal:manga:42",
        title = "Título Teste",
        author = "Autora",
        source = "AniList",
        externalIds = listOf("anilist:manga:70", "mal:manga:42"),
    )

    private val receipt = MiauboxdSelectionReceipt.parse(
        "b".repeat(64),
        now.plusSeconds(300).toString(),
        scope,
        now,
    )
    private val row = MiauboxdReceiptCandidate(candidate, receipt)

    @Test
    fun `default client is unavailable and cannot confirm any candidate`(): Unit = runBlocking {
        val coordinator = MiauboxdSearchCoordinator(scope) { true }
        coordinator.lookup("Título Teste")
        coordinator.state.value shouldBe MiauboxdSearchState.Unavailable
        coordinator.select(candidate)
        coordinator.confirm()
        coordinator.state.value shouldBe MiauboxdSearchState.Unavailable
    }

    @Test
    fun `one matching ID is not automatically selected and confirmation uses the exact choice`(): Unit = runBlocking {
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(row), false),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookup("anilist:manga:70")
        val results = coordinator.state.value as MiauboxdSearchState.Results
        results.selected shouldBe null
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
        coordinator.select(candidate.copy(recordId = "different"))
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
        coordinator.select(candidate)
        coordinator.confirm()
        fake.confirmations shouldBe listOf(scope to receipt)
        coordinator.state.value shouldBe MiauboxdSearchState.FixtureAcknowledged
    }

    @Test
    fun `handoff uses edited query or uniquely identified result but never confirms it`(): Unit = runBlocking {
        val fake = FixtureTransport(lookupResult = MiauboxdLookupResult.Matches(listOf(row), false))
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.state.value.handoffTarget("Outro título", "Original") shouldBe MiauboxdHandoffTarget("Outro título")
        coordinator.lookup("mal:manga:42")
        val target = coordinator.state.value.handoffTarget("mal:manga:42", "Original")
        target shouldBe MiauboxdHandoffTarget(candidate.title, "mal:manga:42", true)
        (coordinator.state.value as MiauboxdSearchState.Results).selected shouldBe null
        fake.confirmations.size shouldBe 0
        coordinator.edit()
        coordinator.state.value.handoffTarget("Novo título", "Original") shouldBe MiauboxdHandoffTarget("Novo título")
    }

    @Test
    fun `ambiguous handoff requires explicit distinguishable candidate and never transmits record ID`() {
        val other = candidate.copy(recordId = "private-opaque-id", externalIds = listOf("mal:manga:42"))
        val query = MiauboxdLookupQuery.Title(candidate.title)
        val multiple = MiauboxdSearchState.Results(query, listOf(candidate, other))
        multiple.handoffTarget(candidate.title, "Original") shouldBe MiauboxdHandoffTarget(candidate.title)
        multiple.copy(selected = candidate).handoffTarget(candidate.title, "Original") shouldBe
            MiauboxdHandoffTarget(candidate.title, "anilist:manga:70", true)
        multiple.copy(selected = other).handoffTarget(candidate.title, "Original") shouldBe MiauboxdHandoffTarget(candidate.title)
        multiple.copy(selected = candidate).handoffTarget("Changed title", "Original") shouldBe MiauboxdHandoffTarget("Changed title")
        MiauboxdSearchState.Empty.handoffTarget("mal:manga:42", "Original") shouldBe
            MiauboxdHandoffTarget("Original", "mal:manga:42")
        MiauboxdSearchState.Empty.handoffTarget("mal:manga:123456789012", "Original") shouldBe
            MiauboxdHandoffTarget("Original")
    }

    @Test
    fun `verified local catalog id is preferred for unedited title and rejected on conflict`() {
        preferredMiauboxdCatalogId(listOf("mal:manga:42", "anilist:manga:70")) shouldBe "anilist:manga:70"
        preferredMiauboxdCatalogId(listOf("kitsu:manga:9", "mal:manga:42")) shouldBe "mal:manga:42"
        preferredMiauboxdCatalogId(listOf("anilist:manga:70", "anilist:manga:71", "mal:manga:42")) shouldBe "mal:manga:42"
        preferredMiauboxdCatalogId(listOf("anilist:manga:70", "anilist:manga:71")) shouldBe null
        preferredMiauboxdCatalogId(listOf("invalid:manga:1")) shouldBe null

        val original = "Baby Dragon to the Duke\u2019s Rescue"
        MiauboxdSearchState.Unavailable.handoffTarget(original, original, "anilist:manga:70") shouldBe
            MiauboxdHandoffTarget(original, "anilist:manga:70")
        MiauboxdSearchState.Unavailable.handoffTarget("Edited title", original, "anilist:manga:70") shouldBe
            MiauboxdHandoffTarget("Edited title", MiauboxdLocalReference.LOOKUP_ID)
    }

    @Test
    fun `bounded exact query never falls back to broad or truncated results`(): Unit = runBlocking {
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(row), true),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookup("  título   teste ")
        coordinator.state.value shouldBe MiauboxdSearchState.Refine
        coordinator.select(candidate)
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
        fake.lookupResult = MiauboxdLookupResult.Matches(listOf(row), false)
        coordinator.lookup("anilist:manga:71")
        coordinator.state.value shouldBe MiauboxdSearchState.Failed
        coordinator.lookup("mal:manga:0001")
        coordinator.state.value shouldBe MiauboxdSearchState.Invalid
        fake.lookups.size shouldBe 2
        fake.lookupResult = MiauboxdLookupResult.Matches(emptyList(), false)
        coordinator.lookup("Não existe")
        coordinator.state.value shouldBe MiauboxdSearchState.Empty
    }

    @Test
    fun `editing query invalidates a late response and revocation prevents confirmation`(): Unit = runBlocking {
        val delayed = CompletableDeferred<MiauboxdLookupResult>()
        var current = true
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(row), false),
            delayedLookup = delayed,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { current }
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.lookup("Título Teste")
        }
        coordinator.state.value shouldBe MiauboxdSearchState.Loading
        coordinator.edit()
        delayed.complete(MiauboxdLookupResult.Matches(listOf(row), false))
        pending.join()
        coordinator.state.value shouldBe MiauboxdSearchState.Ready
        coordinator.lookup("Título Teste")
        coordinator.select(candidate)
        current = false
        coordinator.confirm()
        coordinator.state.value shouldBe MiauboxdSearchState.Invalidated
        fake.confirmations.size shouldBe 0
    }

    @Test
    fun `closing screen cannot accept late fixture receipt`(): Unit = runBlocking {
        val delayed = CompletableDeferred<MiauboxdConfirmResult>()
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(row), false),
            delayedConfirmation = delayed,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookup("Título Teste")
        coordinator.select(candidate)
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.confirm() }
        (coordinator.state.value as MiauboxdSearchState.Results).confirming shouldBe true
        coordinator.confirm()
        fake.confirmations.size shouldBe 1
        coordinator.close()
        delayed.complete(MiauboxdConfirmResult.Acknowledged(UUID.fromString("30000000-0000-4000-8000-000000000001")))
        pending.join()
        coordinator.state.value shouldBe MiauboxdSearchState.Invalidated
    }

    @Test
    fun `two different candidates require explicit selection and use only selected receipt`(): Unit = runBlocking {
        val other = candidate.copy(recordId = "mal:manga:43")
        val otherReceipt = MiauboxdSelectionReceipt.parse(
            "c".repeat(64),
            now.plusSeconds(300).toString(),
            scope,
            now,
        )
        val fake = FixtureTransport(
            MiauboxdLookupResult.Matches(listOf(row, MiauboxdReceiptCandidate(other, otherReceipt)), false),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookup("Título Teste")
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
        coordinator.select(other)
        coordinator.confirm()
        fake.confirmations shouldBe listOf(scope to otherReceipt)
    }

    @Test
    fun `unavailable receipt and foreign scope cannot confirm`(): Unit = runBlocking {
        val fake = FixtureTransport(MiauboxdLookupResult.Matches(listOf(row.copy(receipt = null)), false))
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookup("Título Teste")
        coordinator.state.value shouldBe MiauboxdSearchState.Refine
        val foreign = MiauboxdSelectionReceipt.parse(
            "c".repeat(64),
            now.plusSeconds(300).toString(),
            scope.copy(sessionEpoch = 2),
            now,
        )
        fake.lookupResult = MiauboxdLookupResult.Matches(listOf(row.copy(receipt = foreign)), false)
        coordinator.lookup("Título Teste")
        coordinator.state.value shouldBe MiauboxdSearchState.Refine
        coordinator.select(candidate)
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
    }

    @Test
    fun `retry reuses same receipt and expires without another confirmation`(): Unit = runBlocking {
        var clock = now
        val fake = FixtureTransport(
            MiauboxdLookupResult.Matches(listOf(row), false),
            confirmResult = MiauboxdConfirmResult.Retryable,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { clock }) { true }
        coordinator.lookup("Título Teste")
        coordinator.select(candidate)
        coordinator.confirm()
        (coordinator.state.value as MiauboxdSearchState.Results).confirming shouldBe false
        coordinator.confirm()
        fake.confirmations shouldBe listOf(scope to receipt, scope to receipt)
        clock = now.plusSeconds(300)
        coordinator.confirm()
        fake.confirmations.size shouldBe 2
        coordinator.state.value shouldBe MiauboxdSearchState.Refine
    }

    @Test
    fun `initial lookup runs once per open and never auto-selects or repeats on recomposition`(): Unit = runBlocking {
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(row), false),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        coordinator.lookupInitial("Título Teste") shouldBe true
        coordinator.lookupInitial("Título Teste") shouldBe false
        fake.lookups shouldBe listOf(MiauboxdLookupQuery.Title("Título Teste"))
        val results = coordinator.state.value as MiauboxdSearchState.Results
        results.selected shouldBe null
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
    }

    @Test
    fun `initial lookup guard blocks rerun after rotation or while busy or invalidated`() {
        shouldStartInitialLookup(false, false, false, MiauboxdSearchState.Ready) shouldBe true
        shouldStartInitialLookup(true, false, false, MiauboxdSearchState.Ready) shouldBe false
        shouldStartInitialLookup(false, true, false, MiauboxdSearchState.Ready) shouldBe false
        shouldStartInitialLookup(false, false, true, MiauboxdSearchState.Ready) shouldBe false
        shouldStartInitialLookup(false, false, false, MiauboxdSearchState.Invalidated) shouldBe false
    }

    @Test
    fun `editing during initial lookup discards stale response and allows manual search`(): Unit = runBlocking {
        val delayed = CompletableDeferred<MiauboxdLookupResult>()
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(emptyList(), false),
            delayedLookup = delayed,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
        val initialJob = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.lookupInitial("Título Teste")
        }
        coordinator.state.value shouldBe MiauboxdSearchState.Loading
        coordinator.edit()
        delayed.complete(MiauboxdLookupResult.Matches(listOf(row), false))
        initialJob.join()
        coordinator.state.value shouldBe MiauboxdSearchState.Ready

        val manualFake = FixtureTransport(MiauboxdLookupResult.Matches(emptyList(), false))
        val manual = MiauboxdSearchCoordinator(scope, manualFake, { now }) { true }
        manual.lookupInitial("Título Teste") shouldBe true
        manual.edit()
        manual.lookupInitial("Título Teste") shouldBe false
        manual.lookup("Outro título")
        manual.state.value shouldBe MiauboxdSearchState.Empty
        manualFake.lookups shouldBe listOf(
            MiauboxdLookupQuery.Title("Título Teste"),
            MiauboxdLookupQuery.Title("Outro título"),
        )
    }

    @Test
    fun `invalidated session prevents initial lookup from calling transport`(): Unit = runBlocking {
        val fake = FixtureTransport(MiauboxdLookupResult.Matches(listOf(row), false))
        val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { false }
        coordinator.lookupInitial("Título Teste") shouldBe true
        coordinator.state.value shouldBe MiauboxdSearchState.Invalidated
        fake.lookups.size shouldBe 0
        coordinator.lookupInitial("Título Teste") shouldBe false
        fake.lookups.size shouldBe 0
    }

    @Test
    fun `403 and 409 discard receipt and require fresh lookup`(): Unit = runBlocking {
        for ((response, expected) in listOf(
            MiauboxdConfirmResult.Unavailable to MiauboxdSearchState.Unavailable,
            MiauboxdConfirmResult.Conflict to MiauboxdSearchState.Refine,
        )) {
            val fake = FixtureTransport(MiauboxdLookupResult.Matches(listOf(row), false), confirmResult = response)
            val coordinator = MiauboxdSearchCoordinator(scope, fake, { now }) { true }
            coordinator.lookup("Título Teste")
            coordinator.select(candidate)
            coordinator.confirm()
            coordinator.state.value shouldBe expected
            coordinator.confirm()
            fake.confirmations.size shouldBe 1
        }
    }

    private class FixtureTransport(
        var lookupResult: MiauboxdLookupResult,
        val delayedLookup: CompletableDeferred<MiauboxdLookupResult>? = null,
        val delayedConfirmation: CompletableDeferred<MiauboxdConfirmResult>? = null,
        var confirmResult: MiauboxdConfirmResult = MiauboxdConfirmResult.Acknowledged(UUID.fromString("30000000-0000-4000-8000-000000000001")),
    ) : MiauboxdRemoteSearchTransport {
        val lookups = mutableListOf<MiauboxdLookupQuery>()
        val confirmations = mutableListOf<Pair<MiauboxdSearchScope, MiauboxdSelectionReceipt>>()

        override suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): MiauboxdLookupResult {
            lookups.add(query)
            return delayedLookup?.await() ?: lookupResult
        }

        override suspend fun confirm(scope: MiauboxdSearchScope, receipt: MiauboxdSelectionReceipt): MiauboxdConfirmResult {
            confirmations.add(scope to receipt)
            return delayedConfirmation?.await() ?: confirmResult
        }
    }
}
// KMK <--
