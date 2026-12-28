package eu.kanade.tachiyomi.data.miau

import android.content.Context
import android.content.Intent
import android.net.Uri
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal fun monitorSelectionCurrent(
    expected: MiauboxdLocalSelection,
    owner: String?,
    epoch: Long,
    key: String,
    generation: String?,
): Boolean = expected.ownerId == owner && expected.sessionEpoch == epoch &&
    expected.storageKey == key && expected.generation == generation

class MiauSession internal constructor(
    val ownerId: String,
    val accessToken: String,
    val supabaseUrl: String,
    val publishableKey: String,
    // KMK -->
    internal val localGeneration: Long,
    // KMK <--
)

class MiauAccount internal constructor(
    context: Context,
    private val fixtureRequest: ((String, Map<String, String>?, String?) -> JSONObject)? = null,
) {
    private val application = context.applicationContext
    private val mutex = accountMutex
    private val vault by lazy { MiauAccountVault(context) }
    private val url = BuildConfig.MIAUYOMI_SUPABASE_URL
    private val clientId = BuildConfig.MIAUYOMI_SUPABASE_CLIENT_ID
    private val key = BuildConfig.MIAUYOMI_SUPABASE_PUBLISHABLE_KEY
    init {
        require(fixtureRequest == null || (BuildConfig.DEBUG && url == "https://fixture.supabase.co"))
    }

    private val redirect = "${context.packageName}.contamiau://auth/callback"
    private var cache: MiauSession? = null
    private var validUntil = 0L

    val isConfigured: Boolean = url.isNotEmpty() && clientId.isNotEmpty() && key.isNotEmpty()

    suspend fun startSignIn(context: Context) {
        val uri = prepareSignIn()
        withContext(Dispatchers.Main.immediate) {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    internal suspend fun prepareSignIn(): Uri = withContext(Dispatchers.IO) {
        check(isConfigured)
        mutex.withLock {
            val verifier = randomValue()
            val state = randomValue()
            val pending = JSONObject()
                .put("state", state)
                .put("verifier", verifier)
                .put("created", System.currentTimeMillis())
            vault.write("pending", scoped(pending))
            Uri.parse("$url/auth/v1/oauth/authorize").buildUpon()
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("client_id", clientId)
                .appendQueryParameter("redirect_uri", redirect)
                .appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge", pkceChallenge(verifier))
                .appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("scope", "email")
                .build()
        }
    }

    internal suspend fun completeSignIn(callback: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(isConfigured)
            val pending = scopedRecord("pending") ?: error("Nenhuma autorização em andamento.")
            val age = System.currentTimeMillis() - pending.getLong("created")
            require(age in 0..600_000)
            require(callback.encodedFragment == null && callback.buildUpon().clearQuery().build().toString() == redirect)
            require(callback.getQueryParameters("state").singleOrNull() == pending.getString("state"))
            // Consume before any network round trip; a second callback cannot reuse the verifier.
            vault.delete("pending")
            require(callback.getQueryParameters("error").isEmpty())
            val code = callback.getQueryParameters("code").singleOrNull()?.takeIf { it.length in 1..4096 }
                ?: error("Código de autorização ausente.")
            val token = token(
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to clientId,
                    "code" to code,
                    "redirect_uri" to redirect,
                    "code_verifier" to pending.getString("verifier"),
                ),
            )
            val identity = identity(token.access)
            save(identity, token.refresh ?: error("Sessão incompleta."))
            // KMK -->
            notifyReferenceSessionChanged()
            remember(identity, token).also { runCatching { MiauboxdMonitorJob.schedule(application) } }
            // KMK <--
        }
    }

    suspend fun session(): MiauSession? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!isConfigured) return@withLock null
            // KMK -->
            cache?.takeIf {
                it.localGeneration == referenceSessionEpoch.value && android.os.SystemClock.elapsedRealtime() < validUntil
            }?.let { return@withLock it }
            // KMK <--
            val record = scopedRecord("session") ?: return@withLock null
            val owner = record.getString("owner")
            val previous = record.getString("refresh")
            val tokens = try {
                token(mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to previous))
            } catch (e: MiauHttpFailure) {
                if (e.status != 400 || e.oauthError != "invalid_grant") throw e
                clear()
                return@withLock null
            }
            // Preserve rotation if UserInfo is transiently unavailable; no access token is returned until bound.
            save(owner, tokens.refresh ?: previous)
            val identity = identity(tokens.access)
            if (identity != owner) {
                clear()
                error("A conta mudou. Entre novamente.")
            }
            remember(owner, tokens)
        }
    }

    // KMK -->
    internal suspend fun <T> withCurrentRestoreSession(session: MiauSession, apply: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                check(session.localGeneration == referenceSessionEpoch.value && session.ownerId == verifiedLocalOwner()) {
                    "A sessão da Conta Miau mudou durante a restauração."
                }
                // Keep sign-out and sign-in serialized with the guarded database transaction.
                apply()
            }
        }

    internal val miauboxdSessionChanges: StateFlow<Long> get() = referenceSessionEpoch
    internal val miauboxdReferenceChanges: StateFlow<Long> get() = referenceRevision

    internal suspend fun hasMiauboxdLocalAccount(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            verifiedLocalOwner() != null
        }
    }

    // Capture only the previously verified local owner while the account lock
    // prevents sign-out/sign-in during the atomic chapter DB write. No network.
    internal suspend fun withMonitorCapture(block: suspend (String?) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val owner = try {
                verifiedLocalOwner()
            } catch (_: Exception) {
                null
            }
            block(owner)
        }
    }

    internal suspend fun <T> withConfirmedMonitorScope(
        session: MiauSession,
        scope: MiauboxdSearchScope,
        sourceId: Long,
        sourceUrl: String,
        apply: suspend () -> T,
    ): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(session.ownerId == scope.ownerId && session.localGeneration == scope.sessionEpoch)
            check(scope.sessionEpoch == referenceSessionEpoch.value && verifiedLocalOwner() == scope.ownerId)
            val key = referenceKey(scope.ownerId, sourceId, sourceUrl)
            check(key == scope.storageKey && readLocalReference(key).generation == scope.referenceGeneration)
            apply()
        }
    }

    private fun verifiedLocalOwner(): String? {
        if (!isConfigured) return null
        val record = scopedRecord("session") ?: return null
        val owner = record.optString("owner")
        if (record.optString("refresh").isBlank()) return null
        return owner.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
    }

    private fun referenceKey(owner: String, sourceId: Long, sourceUrl: String): String =
        MiauboxdLocalReference.storageKey(owner, sourceId, sourceUrl, url, clientId, redirect)

    internal suspend fun readMiauboxdReference(sourceId: Long, sourceUrl: String): MiauboxdLocalSelection? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                // Use the identity previously verified at sign-in, even while offline.
                val owner = verifiedLocalOwner() ?: return@withLock null
                val name = referenceKey(owner, sourceId, sourceUrl)
                val current = readLocalReference(name)
                MiauboxdLocalSelection(owner, name, referenceSessionEpoch.value, current.generation, current.reference)
            }
        }

    internal suspend fun <T> withCurrentMonitorSelection(
        previous: MiauboxdLocalSelection,
        sourceId: Long,
        sourceUrl: String,
        apply: suspend () -> T,
    ): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val owner = verifiedLocalOwner()
            check(owner == previous.ownerId && referenceSessionEpoch.value == previous.sessionEpoch)
            val key = referenceKey(previous.ownerId, sourceId, sourceUrl)
            check(key == previous.storageKey)
            val current = readLocalReference(key)
            check(monitorSelectionCurrent(previous, owner, referenceSessionEpoch.value, key, current.generation))
            apply()
        }
    }

    internal suspend fun writeMiauboxdReference(
        sourceId: Long,
        sourceUrl: String,
        previous: MiauboxdLocalSelection,
        reference: MiauboxdLocalReference?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(verifiedLocalOwner() == previous.ownerId)
            val name = referenceKey(previous.ownerId, sourceId, sourceUrl)
            check(name == previous.storageKey && referenceSessionEpoch.value == previous.sessionEpoch)
            require(reference == null || reference.id > 0)
            val current = readLocalReference(name)
            // A retry that already has the requested result does not mutate the store.
            if (current.reference == reference) return@withLock
            check(current.generation == previous.generation && current.reference == previous.reference)
            // Persist the generation and reference together; removal retains only a generation.
            // A stale dialog cannot pass CAS after a reference is deleted and recreated.
            val next = JSONObject().put("generation", UUID.randomUUID().toString())
            if (reference != null) next.put("reference", JSONObject(Json.encodeToString(reference)))
            vault.write(name, next)
            referenceRevision.update { it + 1 }
        }
    }

    private data class LocalReferenceRecord(
        val generation: String?,
        val reference: MiauboxdLocalReference?,
    )

    private fun readLocalReference(name: String): LocalReferenceRecord {
        val record = vault.read(name) ?: return LocalReferenceRecord(null, null)
        if (!record.has("generation")) {
            // Accept the previous local format without modifying it during reads.
            return LocalReferenceRecord(null, Json.decodeFromString<MiauboxdLocalReference>(record.toString()))
        }
        val generation = record.getString("generation")
        require(UUID.fromString(generation).toString() == generation)
        val reference = if (record.has("reference")) {
            Json.decodeFromString<MiauboxdLocalReference>(record.getJSONObject("reference").toString())
        } else {
            null
        }
        return LocalReferenceRecord(generation, reference)
    }
    // KMK <--

    suspend fun signOut() = withContext(Dispatchers.IO) {
        mutex.withLock { clear() }
    }

    private fun clear() {
        cache = null
        validUntil = 0
        vault.delete("session")
        vault.delete("pending")
        notifyReferenceSessionChanged()
    }

    private fun notifyReferenceSessionChanged() {
        referenceSessionEpoch.update { it + 1 }
        referenceRevision.update { it + 1 }
    }

    private fun remember(owner: String, token: Tokens): MiauSession {
        validUntil = android.os.SystemClock.elapsedRealtime() + (token.seconds.coerceIn(1, 86_400) - 30) * 1000
        // KMK -->
        return MiauSession(owner, token.access, url, key, referenceSessionEpoch.value).also { cache = it }
        // KMK <--
    }

    private fun scoped(value: JSONObject): JSONObject = value.put("url", url).put("client", clientId)
        .put("redirect", redirect)

    private fun scopedRecord(name: String): JSONObject? = vault.read(name)?.takeIf {
        it.optString("url") == url && it.optString("client") == clientId && it.optString("redirect") == redirect
    }

    private fun save(owner: String, refresh: String) {
        vault.write("session", scoped(JSONObject().put("owner", owner).put("refresh", refresh)))
    }

    private fun token(form: Map<String, String>): Tokens {
        val data = request("token", form = form)
        val access = data.getString("access_token")
        val expiry = data.getLong("expires_in")
        require(access.length in 1..16384 && expiry > 0 && data.getString("token_type").equals("bearer", true))
        val refresh = data.optString("refresh_token").takeIf { it.length in 1..8192 && it != "null" }
        return Tokens(access, refresh, expiry)
    }

    private fun identity(access: String): String {
        val info = request("userinfo", bearer = access)
        val id = info.getString("sub")
        require(info.optBoolean("email_verified") && info.optString("email").isNotBlank())
        require(UUID.fromString(id).toString() == id)
        return id
    }

    private fun request(path: String, form: Map<String, String>? = null, bearer: String? = null): JSONObject {
        fixtureRequest?.let { return it(path, form, bearer) }
        val conn = URL("$url/auth/v1/oauth/$path").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("apikey", key)
            conn.setRequestProperty("Accept", "application/json")
            bearer?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (form != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                val body = form.entries.joinToString("&") {
                    "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
                }.encodeToByteArray()
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            if (status != 200) {
                val error = runCatching {
                    conn.errorStream?.use { stream ->
                        val buffer = ByteArray(2048)
                        val count = stream.read(buffer)
                        if (count > 0) JSONObject(buffer.decodeToString(0, count)).optString("error") else null
                    }
                }.getOrNull()
                throw MiauHttpFailure(status, error)
            }
            return conn.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(bytes.size() + n <= 65536)
                    bytes.write(buffer, 0, n)
                }
                JSONObject(bytes.toByteArray().decodeToString())
            }
        } finally {
            conn.disconnect()
        }
    }

    private data class Tokens(val access: String, val refresh: String?, val seconds: Long)

    private class MiauHttpFailure(val status: Int, val oauthError: String?) :
        Exception("Não foi possível autenticar a Conta Miau.")

    companion object {
        // The same encrypted vault is shared by recreated account instances.
        private val accountMutex = Mutex()
        private val referenceSessionEpoch = MutableStateFlow(0L)
        private val referenceRevision = MutableStateFlow(0L)

        @Volatile
        private var instance: MiauAccount? = null

        fun get(context: Context): MiauAccount = instance ?: synchronized(this) {
            instance ?: MiauAccount(context.applicationContext).also { instance = it }
        }

        internal fun setAndroidFixture(account: MiauAccount?) = synchronized(this) {
            check(BuildConfig.DEBUG && BuildConfig.MIAUYOMI_SUPABASE_URL == "https://fixture.supabase.co")
            require(account == null || account.fixtureRequest != null)
            instance = account
        }

        private fun randomValue(): String =
            encodeUrl(ByteArray(32).also { SecureRandom().nextBytes(it) })

        internal fun pkceChallenge(verifier: String): String =
            encodeUrl(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))

        private fun encodeUrl(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
