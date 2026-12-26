package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.util.UUID

// KMK -->
class MiauboxdRemoteSearchTest {
    private val scope = MiauboxdSearchScope("owner-fixture", "key-fixture", 1, null, "a".repeat(64))
    private val candidate = MiauboxdWorkCandidate(
        recordId = "mal:manga:42",
        title = "Título Teste",
        author = "Autora",
        source = "AniList",
        externalIds = listOf("anilist:manga:70", "mal:manga:42"),
    )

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
            lookupResult = MiauboxdLookupResult.Matches(listOf(candidate), false),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake) { true }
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
        fake.confirmations shouldBe listOf(Triple(scope, candidate, "anilist:manga:70"))
        coordinator.state.value shouldBe MiauboxdSearchState.FixtureAcknowledged
    }

    @Test
    fun `bounded exact query never falls back to broad or truncated results`(): Unit = runBlocking {
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(candidate), true),
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake) { true }
        coordinator.lookup("  título   teste ")
        coordinator.state.value shouldBe MiauboxdSearchState.Refine
        coordinator.select(candidate)
        coordinator.confirm()
        fake.confirmations.size shouldBe 0
        fake.lookupResult = MiauboxdLookupResult.Matches(listOf(candidate), false)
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
            lookupResult = MiauboxdLookupResult.Matches(listOf(candidate), false),
            delayedLookup = delayed,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake) { current }
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.lookup("Título Teste")
        }
        coordinator.state.value shouldBe MiauboxdSearchState.Loading
        coordinator.edit()
        delayed.complete(MiauboxdLookupResult.Matches(listOf(candidate), false))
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
        val delayed = CompletableDeferred<UUID?>()
        val fake = FixtureTransport(
            lookupResult = MiauboxdLookupResult.Matches(listOf(candidate), false),
            delayedConfirmation = delayed,
        )
        val coordinator = MiauboxdSearchCoordinator(scope, fake) { true }
        coordinator.lookup("Título Teste")
        coordinator.select(candidate)
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { coordinator.confirm() }
        (coordinator.state.value as MiauboxdSearchState.Results).confirming shouldBe true
        coordinator.confirm()
        fake.confirmations.size shouldBe 1
        coordinator.close()
        delayed.complete(UUID.fromString("30000000-0000-4000-8000-000000000001"))
        pending.join()
        coordinator.state.value shouldBe MiauboxdSearchState.Invalidated
    }

    private class FixtureTransport(
        var lookupResult: MiauboxdLookupResult,
        val delayedLookup: CompletableDeferred<MiauboxdLookupResult>? = null,
        val delayedConfirmation: CompletableDeferred<UUID?>? = null,
    ) : MiauboxdRemoteSearchTransport {
        val lookups = mutableListOf<MiauboxdLookupQuery>()
        val confirmations = mutableListOf<Triple<MiauboxdSearchScope, MiauboxdWorkCandidate, String?>>()

        override suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): MiauboxdLookupResult {
            lookups.add(query)
            return delayedLookup?.await() ?: lookupResult
        }

        override suspend fun confirm(scope: MiauboxdSearchScope, selection: MiauboxdWorkCandidate, catalogId: String?): UUID? {
            confirmations.add(Triple(scope, selection, catalogId))
            return delayedConfirmation?.await() ?: UUID.fromString("30000000-0000-4000-8000-000000000001")
        }
    }
}
// KMK <--
