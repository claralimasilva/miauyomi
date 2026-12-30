package eu.kanade.tachiyomi.ui.miauboxd

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.library.components.GlobalSearchItem
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchRequest
import eu.kanade.tachiyomi.data.miau.boundedMiauboxdSearchPage
import eu.kanade.tachiyomi.data.miau.miauboxdSourceSearchTitle
import eu.kanade.tachiyomi.data.miau.uniqueMiauboxdFavoriteId
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
/** The receiver and presence provider must use exactly the same local predicate. */
internal suspend fun resolveUniqueMiauboxdFavorite(request: MiauboxdSearchRequest): Long? {
    val database = Injekt.get<DatabaseHandler>()
    val ids: List<Long> = when (request) {
        is MiauboxdSearchRequest.Title -> database.awaitList {
            mangasQueries.findUniqueMiauboxdFavoriteByTitle(request.value)
        }
        is MiauboxdSearchRequest.CatalogId -> database.awaitList {
            mangasQueries.findUniqueMiauboxdFavoriteByCatalogId(request.trackerId, request.remoteId)
        }
        is MiauboxdSearchRequest.OpenLink -> emptyList()
    }
    return uniqueMiauboxdFavoriteId(ids)
}

internal class MiauboxdSearchScreen(private val request: MiauboxdSearchRequest) : Screen() {

    @Composable
    override fun Content() {
        if (request is MiauboxdSearchRequest.OpenLink) {
            LinkedContent(request)
            return
        }
        val navigator = LocalNavigator.currentOrThrow
        var query by rememberSaveable { mutableStateOf(request.value) }
        var directAttempted by rememberSaveable { mutableStateOf(false) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val context = LocalContext.current

        LaunchedEffect(request, lifecycle) {
            // Each incoming screen may try once; restored manual search never
            // unexpectedly opens a work on rotation. The exact query is local.
            if (directAttempted) return@LaunchedEffect
            val state = lifecycle.currentStateFlow.first {
                it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED
            }
            if (state != Lifecycle.State.RESUMED || navigator.lastItem !== this@MiauboxdSearchScreen) {
                directAttempted = true
                return@LaunchedEffect
            }
            val mangaId = try {
                resolveUniqueMiauboxdFavorite(request)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            directAttempted = true
            if (mangaId != null && navigator.lastItem === this@MiauboxdSearchScreen &&
                lifecycle.currentState == Lifecycle.State.RESUMED
            ) {
                navigator.replace(MangaScreen(mangaId, localHandoff = true))
            }
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.miauboxd_search_library),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!directAttempted) {
                    LoadingScreen()
                    return@Column
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(MR.strings.action_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )

                val search = if (query == request.value) request else MiauboxdSearchRequest.title(query)
                if (search != null) {
                    // The exported entry handles untrusted Intents. Never
                    // query external sources merely for receiving one. Use
                    // the existing native, explicit global-search action.
                    if (search is MiauboxdSearchRequest.Title) {
                        GlobalSearchItem(
                            searchQuery = search.value,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            onClick = {
                                val allowed = lifecycle.currentState == Lifecycle.State.RESUMED &&
                                    navigator.lastItem === this@MiauboxdSearchScreen &&
                                    context.hasMiauboxdSearchAccess()
                                miauboxdSourceSearchTitle(search, directAttempted, allowed)?.let { title ->
                                    navigator.push(GlobalSearchScreen(title))
                                }
                            },
                        )
                    }
                    key(search) {
                        SearchResults(search)
                    }
                }
            }
        }
    }

    @Composable
    private fun LinkedContent(link: MiauboxdSearchRequest.OpenLink) {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var failed by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(link, lifecycle) {
            if (failed) return@LaunchedEffect
            val state = lifecycle.currentStateFlow.first {
                it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED
            }
            if (state != Lifecycle.State.RESUMED || !context.hasMiauboxdSearchAccess()) {
                failed = true
                return@LaunchedEffect
            }
            val account = MiauAccount.get(context)
            val ticket = try {
                MiauboxdLinkedOpen.consume(account, link.value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (ticket != null && account.miauboxdSessionChanges.value == ticket.sessionEpoch &&
                context.hasMiauboxdSearchAccess() &&
                navigator.lastItem === this@MiauboxdSearchScreen &&
                lifecycle.currentState == Lifecycle.State.RESUMED
            ) {
                navigator.replace(MangaScreen(ticket.target.mangaId, localHandoff = true))
            } else {
                failed = true
            }
        }
        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.miauboxd_search_library),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { padding ->
            if (failed) {
                Text(
                    stringResource(KMR.strings.miauboxd_search_error),
                    modifier = Modifier.padding(padding).padding(16.dp),
                )
            } else {
                LoadingScreen()
            }
        }
    }

    @Composable
    private fun SearchResults(search: MiauboxdSearchRequest) {
        val result by produceState<Result<List<Candidate>>?>(initialValue = null) {
            if (search != request) delay(250)
            value = try {
                val database = Injekt.get<DatabaseHandler>()
                val candidates: List<Candidate> = when (search) {
                    is MiauboxdSearchRequest.Title -> database.awaitList {
                        mangasQueries.searchMiauboxdFavoritesByTitle(search.value, ::Candidate)
                    }
                    is MiauboxdSearchRequest.CatalogId -> database.awaitList {
                        mangasQueries.searchMiauboxdFavoritesByCatalogId(search.trackerId, search.remoteId, ::Candidate)
                    }
                    is MiauboxdSearchRequest.OpenLink -> emptyList()
                }
                Result.success(candidates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        val candidates = result?.getOrNull()
        when {
            result == null -> LoadingScreen()
            candidates == null -> Text(
                text = stringResource(KMR.strings.miauboxd_search_error),
                modifier = Modifier.padding(16.dp),
            )
            candidates.isEmpty() -> Text(
                text = stringResource(MR.strings.no_results_found),
                modifier = Modifier.padding(16.dp),
            )
            else -> {
                val page = boundedMiauboxdSearchPage(candidates)
                if (page.hasMore) {
                    Text(
                        text = stringResource(KMR.strings.miauboxd_search_refine),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                CandidateList(page.items)
            }
        }
    }

    @Composable
    private fun CandidateList(candidates: List<Candidate>) {
        val sourceManager = Injekt.get<SourceManager>()
        var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
        LazyColumn {
            items(candidates, key = { it.id }) { candidate ->
                val source = sourceLabel(sourceManager, candidate.source)
                ListItem(
                    headlineContent = { Text(candidate.title) },
                    supportingContent = { Text(listOfNotNull(source, candidate.author).joinToString(" · ")) },
                    modifier = Modifier.clickable { selectedId = candidate.id },
                )
            }
        }

        candidates.firstOrNull { it.id == selectedId }?.let { candidate ->
            AlertDialog(
                onDismissRequest = { selectedId = null },
                title = { Text(candidate.title) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(sourceLabel(sourceManager, candidate.source))
                        candidate.author?.let { Text(it) }
                        candidate.description?.let { Text(it) }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { selectedId = null }) { Text(stringResource(MR.strings.action_close)) }
                },
            )
        }
    }

    @Composable
    private fun sourceLabel(sourceManager: SourceManager, sourceId: Long): String =
        sourceManager.get(sourceId)?.name ?: stringResource(MR.strings.source_not_installed, sourceId.toString())

    private data class Candidate(
        val id: Long,
        val source: Long,
        val title: String,
        val author: String?,
        val description: String?,
    )
}
// KMK <--
