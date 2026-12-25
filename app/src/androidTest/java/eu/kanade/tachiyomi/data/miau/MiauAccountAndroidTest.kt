package eu.kanade.tachiyomi.data.miau

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.sync.service.MiauyomiLibrarySnapshot
import eu.kanade.tachiyomi.data.sync.service.MiauyomiLibrarySync
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(AndroidJUnit4::class)
class MiauAccountAndroidTest {
    @Test
    fun callbackAndRefreshSurviveNewAccountInstance() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalOwner = "d8463965-b91c-4d1b-a2d0-13b74744ff44"
        var owner = originalOwner
        var authorizationCalls = 0
        var refreshCalls = 0
        var challenge: String? = null
        val fixtureRequest: (String, Map<String, String>?, String?) -> JSONObject = { path, form, bearer ->
            when (path) {
                "token" -> {
                    val data = requireNotNull(form)
                    val refresh = when (data["grant_type"]) {
                        "authorization_code" -> {
                            authorizationCalls++
                            assertEquals("fixture-code", data["code"])
                            assertEquals(
                                MiauAccount.pkceChallenge(data.getValue("code_verifier")),
                                challenge,
                            )
                            assertEquals("${context.packageName}.contamiau://auth/callback", data["redirect_uri"])
                            "fixture-refresh-0"
                        }
                        "refresh_token" -> {
                            assertEquals("fixture-refresh-$refreshCalls", data["refresh_token"])
                            refreshCalls++
                            "fixture-refresh-$refreshCalls"
                        }
                        else -> error("Unexpected fixture grant")
                    }
                    JSONObject()
                        .put("access_token", "fixture-access")
                        .put("expires_in", 3600)
                        .put("token_type", "Bearer")
                        .put("refresh_token", refresh)
                }
                "userinfo" -> {
                    assertEquals("fixture-access", bearer)
                    JSONObject().put("sub", owner).put("email_verified", true).put("email", "fixture@example.invalid")
                }
                else -> error("Unexpected fixture endpoint")
            }
        }
        val account = MiauAccount(context, fixtureRequest)
        MiauAccount.setAndroidFixture(account)
        try {
            account.signOut()
            val authorization = account.prepareSignIn()
            challenge = authorization.getQueryParameter("code_challenge")
            val redirect = Uri.parse(authorization.getQueryParameter("redirect_uri"))
            val intent = Intent(Intent.ACTION_VIEW, redirect)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(context.packageName)
            assertEquals(
                MiauAccountCallbackActivity::class.java.name,
                context.packageManager.resolveActivity(intent, 0)?.activityInfo?.name,
            )
            val callback = redirect.buildUpon()
                .appendQueryParameter("code", "fixture-code")
            val invalid = redirect.buildUpon()
                .appendQueryParameter("code", "fixture-code")
                .appendQueryParameter("state", "not-the-pending-state")
                .build()
            assertTrue(runCatching { account.completeSignIn(invalid) }.isFailure)
            assertEquals(0, authorizationCalls)
            val valid = callback
                .appendQueryParameter("state", authorization.getQueryParameter("state"))
                .build()
            context.startActivity(
                Intent(Intent.ACTION_VIEW, valid)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .setPackage(context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            val returnedOwner = withTimeout(10_000) {
                var current = account.session()
                while (current == null) {
                    delay(50)
                    current = account.session()
                }
                current.ownerId
            }
            assertEquals(owner, returnedOwner)
            assertTrue(runCatching { account.completeSignIn(valid) }.isFailure)
            assertEquals(1, authorizationCalls)
            assertEquals(owner, MiauAccount(context, fixtureRequest).session()?.ownerId)
            assertEquals(owner, MiauAccount(context, fixtureRequest).session()?.ownerId)
            assertEquals(2, refreshCalls)
            verifySyncKeepsLocalProgress(account)
            // KMK -->
            val previous = verifyMiauboxdReferencePersists(account, MiauAccount(context, fixtureRequest))
            suspend fun signInAs(nextOwner: String) {
                owner = nextOwner
                val uri = account.prepareSignIn()
                challenge = uri.getQueryParameter("code_challenge")
                account.completeSignIn(
                    Uri.parse(uri.getQueryParameter("redirect_uri")).buildUpon()
                        .appendQueryParameter("code", "fixture-code")
                        .appendQueryParameter("state", uri.getQueryParameter("state"))
                        .build(),
                )
            }
            signInAs("e8463965-b91c-4d1b-a2d0-13b74744ff44")
            val second = requireNotNull(account.readMiauboxdReference(4488L, "/fixture/work"))
            assertEquals(owner, second.ownerId)
            assertNull(second.reference)
            assertTrue(runCatching { account.writeMiauboxdReference(4488L, "/fixture/work", previous, null) }.isFailure)
            account.signOut()
            signInAs(originalOwner)
            val restored = requireNotNull(account.readMiauboxdReference(4488L, "/fixture/work"))
            assertEquals(previous.reference, restored.reference)
            assertTrue(runCatching { account.writeMiauboxdReference(4488L, "/fixture/work", previous, null) }.isFailure)
            account.writeMiauboxdReference(4488L, "/fixture/work", restored, null)
            assertEquals(2, refreshCalls)
            // KMK <--
        } finally {
            try {
                account.signOut()
            } finally {
                MiauAccount.setAndroidFixture(null)
            }
        }
        assertNull(MiauAccount(context, fixtureRequest).session())
    }

    // KMK -->
    private suspend fun verifyMiauboxdReferencePersists(
        account: MiauAccount,
        reopened: MiauAccount,
    ): MiauboxdLocalSelection {
        val source = 4488L
        val url = "/fixture/work"
        assertTrue(account.hasMiauboxdLocalAccount())
        val sessionEpoch = account.miauboxdSessionChanges.value
        val initialRevision = account.miauboxdReferenceChanges.value
        val empty = requireNotNull(account.readMiauboxdReference(source, url))
        assertNull(empty.reference)
        val reference = MiauboxdLocalReference(MiauboxdLocalReference.Provider.ANILIST, 42, "Fixture work")
        account.writeMiauboxdReference(source, url, empty, reference)
        val chosen = requireNotNull(account.readMiauboxdReference(source, url))
        assertEquals(reference, chosen.reference)
        assertTrue(chosen.generation != null && chosen.generation != empty.generation)
        assertEquals(initialRevision + 1, account.miauboxdReferenceChanges.value)
        account.writeMiauboxdReference(source, url, empty, reference)
        assertEquals(initialRevision + 1, account.miauboxdReferenceChanges.value)
        assertEquals(chosen, reopened.readMiauboxdReference(source, url))
        assertNull(reopened.readMiauboxdReference(source + 1, url)?.reference)
        assertTrue(
            runCatching {
                reopened.writeMiauboxdReference(source + 1, url, empty, reference)
            }.isFailure,
        )
        assertTrue(
            runCatching {
                reopened.writeMiauboxdReference(source, url, empty, reference.copy(id = 43))
            }.isFailure,
        )
        // Same-session A -> B -> A does not permit a stale dialog to change the newer A.
        reopened.writeMiauboxdReference(source, url, chosen, reference.copy(id = 43))
        val other = requireNotNull(account.readMiauboxdReference(source, url))
        account.writeMiauboxdReference(source, url, other, reference)
        val recreated = requireNotNull(reopened.readMiauboxdReference(source, url))
        assertEquals(reference, recreated.reference)
        assertTrue(chosen.generation != recreated.generation)
        assertTrue(runCatching { account.writeMiauboxdReference(source, url, chosen, null) }.isFailure)
        assertTrue(runCatching { account.writeMiauboxdReference(source, url, chosen, other.reference) }.isFailure)
        account.writeMiauboxdReference(source, url, chosen, reference)
        assertEquals(initialRevision + 3, account.miauboxdReferenceChanges.value)
        assertEquals(recreated, account.readMiauboxdReference(source, url))
        // Removing and recreating also retains ABA protection, even through another instance.
        reopened.writeMiauboxdReference(source, url, recreated, null)
        val removed = requireNotNull(account.readMiauboxdReference(source, url))
        assertNull(removed.reference)
        assertTrue(removed.generation != null && removed.generation != empty.generation)
        assertTrue(runCatching { account.writeMiauboxdReference(source, url, empty, reference) }.isFailure)
        account.writeMiauboxdReference(source, url, removed, reference)
        val finalSelection = requireNotNull(reopened.readMiauboxdReference(source, url))
        assertEquals(reference, finalSelection.reference)
        assertTrue(recreated.generation != finalSelection.generation)
        assertTrue(runCatching { reopened.writeMiauboxdReference(source, url, recreated, null) }.isFailure)
        assertEquals(initialRevision + 5, account.miauboxdReferenceChanges.value)
        assertEquals(sessionEpoch, account.miauboxdSessionChanges.value)
        account.signOut()
        assertEquals(sessionEpoch + 1, account.miauboxdSessionChanges.value)
        assertTrue(!reopened.hasMiauboxdLocalAccount())
        assertNull(reopened.readMiauboxdReference(source, url))
        assertTrue(runCatching { reopened.writeMiauboxdReference(source, url, empty, reference) }.isFailure)
        return finalSelection
    }
    // KMK <--

    private suspend fun verifySyncKeepsLocalProgress(account: MiauAccount) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val json = Json { encodeDefaults = true }
        val database: DatabaseHandler = Injekt.get()
        val sourceId = "62844709010901"
        val source = sourceId.toLong()
        val original = MiauyomiLibrarySnapshot.Work(
            sourceId = sourceId,
            locator = "/miau-fixture-original",
            title = "Obra de teste original",
            favorite = true,
            favoriteChangedAt = 1,
            addedAt = 1,
            categories = listOf("Estante do teste"),
            chapters = listOf(
                MiauyomiLibrarySnapshot.Progress(
                    locator = "/miau-fixture-original/capitulo-1",
                    title = "Capítulo 1",
                    read = false,
                    page = 2,
                    version = 1,
                    number = 1.0,
                    order = 1,
                ),
            ),
        )
        val remoteOnly = original.copy(
            locator = "/miau-fixture-outra",
            title = "Obra do outro aparelho",
            chapters = emptyList(),
        )
        var cloud = MiauyomiLibrarySnapshot(manga = listOf(original), categories = original.categories)
        var revision = 1L
        var writes = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("fixture.supabase.co", request.url.host)
            assertEquals("Bearer fixture-access", request.header("Authorization"))
            val response = when (request.url.encodedPath) {
                "/rest/v1/miauyomi_library_sync" -> {
                    assertEquals("GET", request.method)
                    """[{"revision":$revision,"payload":${json.encodeToString(cloud)}}]"""
                }
                "/rest/v1/rpc/miauyomi_save_library" -> {
                    assertEquals("POST", request.method)
                    val buffer = Buffer()
                    requireNotNull(request.body).writeTo(buffer)
                    val posted = json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    assertEquals(revision.toString(), posted.getValue("expected_revision").toString())
                    cloud = json.decodeFromString<MiauyomiLibrarySnapshot>(posted.getValue("snapshot").toString())
                    writes++
                    (++revision).toString()
                }
                else -> error("Unexpected fixture path")
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(response.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val sync = MiauyomiLibrarySync(context, database, account, client)
        sync.sync()
        val writesAfterRestore = writes
        val localChapterId = database.await(inTransaction = true) {
            val work = mangasQueries.getMangaByUrlAndSource(original.locator, source).executeAsOne()
            assertTrue(work.favorite)
            assertEquals(
                original.categories,
                categoriesQueries.getCategoriesByMangaId(work._id).executeAsList().map { it.name },
            )
            val chapter = chaptersQueries.getChapterByUrlAndMangaId(original.chapters.single().locator, work._id)
                .executeAsOne()
            assertEquals(2L, chapter.last_page_read)
            chaptersQueries.applyMiauProgress(true, 12L, 2L, chapter._id)
            chapter._id
        }
        cloud = cloud.copy(manga = listOf(original, remoteOnly))
        revision++
        sync.sync()
        assertEquals(writesAfterRestore + 1, writes)
        val uploaded = cloud.manga.single { it.locator == original.locator }.chapters.single()
        assertTrue(uploaded.read)
        assertEquals(12L, uploaded.page)
        database.await {
            val work = mangasQueries.getMangaByUrlAndSource(original.locator, source).executeAsOne()
            val chapter = chaptersQueries.getChapterByUrlAndMangaId(original.chapters.single().locator, work._id)
                .executeAsOne()
            assertEquals(localChapterId, chapter._id)
            assertEquals(12L, chapter.last_page_read)
            assertTrue(chapter.read)
            assertTrue(mangasQueries.getMangaByUrlAndSource(remoteOnly.locator, source).executeAsOne().favorite)
        }
    }
}
