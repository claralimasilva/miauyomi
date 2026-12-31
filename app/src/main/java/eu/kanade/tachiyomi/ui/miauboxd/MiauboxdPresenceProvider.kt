package eu.kanade.tachiyomi.ui.miauboxd

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdPresencePolicy
import eu.kanade.tachiyomi.data.miau.canonicalMiauboxdUuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.core.migration.Migrator
import java.security.MessageDigest

// KMK -->
/** Local-only, single-work capability. Never exposes an ID, title, row or account. */
class MiauboxdPresenceProvider : ContentProvider() {

    private val nextAllowedCallByMethod = mutableMapOf<String, Long>()

    @Synchronized
    private fun allowOneCall(method: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        val nextAllowed = nextAllowedCallByMethod[method] ?: 0L
        if (now < nextAllowed) return false
        nextAllowedCallByMethod[method] = now + 500
        return true
    }

    override fun onCreate(): Boolean = true

    @Suppress("DEPRECATION")
    private fun authorizedCaller(): Boolean {
        val ctx = context ?: return false
        val uid = Binder.getCallingUid()
        val caller = callingPackage
        if (caller != MiauboxdPresencePolicy.PACKAGE) return false
        val pm = ctx.packageManager
        val packages = pm.getPackagesForUid(uid)?.toList()
        if (packages != listOf(caller)) return false
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageInfo(caller, flags)
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        val digests = signatures?.map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString()
        }
        return MiauboxdPresencePolicy.authorized(uid, caller, packages, info.applicationInfo?.uid, digests)
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        fun response(result: String) = Bundle(1).apply {
            putString(MiauboxdPresencePolicy.RESULT, result)
        }
        val unavailable = { response(MiauboxdPresencePolicy.UNAVAILABLE) }
        val ctx = context ?: return unavailable()
        return try {
            // Do not parse caller data or use local preferences/SQL before the
            // exact UID, package and current certificate have been verified.
            if (!authorizedCaller() || Looper.myLooper() == Looper.getMainLooper()) return unavailable()
            val linkId = if (method == "prepare_link_open" && arg == null &&
                extras?.keySet() == setOf("link")
            ) {
                extras?.getString("link")?.takeIf(::canonicalMiauboxdUuid) ?: return unavailable()
            } else {
                null
            }
            val request = if (linkId == null) {
                MiauboxdPresencePolicy.request(
                    method,
                    arg,
                    extras?.keySet(),
                    extras?.getString("kind"),
                    extras?.getString("value"),
                ) ?: return unavailable()
            } else {
                null
            }
            if (!allowOneCall(method)) return unavailable()
            val identity = Binder.clearCallingIdentity()
            try {
                val result = runBlocking {
                    withTimeoutOrNull(1500) {
                        // Initialization and security checks use the same
                        // access policy as the actual private receiver.
                        val allowed = withContext(Dispatchers.Main.immediate) {
                            Migrator.await()
                            ctx.hasMiauboxdSearchAccess()
                        }
                        if (!allowed) return@withTimeoutOrNull unavailable()
                        val account = MiauAccount.get(ctx)
                        val accountEpoch = account.miauboxdSessionChanges.value
                        val prepared = if (linkId != null) MiauboxdLinkedOpen.prepare(account, linkId) else null
                        val id = request?.let { resolveUniqueMiauboxdFavorite(it) }
                        val stillAllowed = withContext(Dispatchers.Main.immediate) {
                            ctx.hasMiauboxdSearchAccess()
                        }
                        // Observe only the in-memory epoch; local navigation does not
                        // need an OAuth session, vault read or network request.
                        val sameAccount = account.miauboxdSessionChanges.value == accountEpoch
                        if (!stillAllowed || !sameAccount) return@withTimeoutOrNull unavailable()
                        if (prepared != null) {
                            Bundle(2).apply {
                                putString(MiauboxdPresencePolicy.RESULT, prepared.state)
                                prepared.token?.let { putString("token", it) }
                            }
                        } else {
                            response(MiauboxdPresencePolicy.result(id))
                        }
                    }
                }
                result ?: unavailable()
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        } catch (_: CancellationException) {
            unavailable()
        } catch (_: Exception) {
            unavailable()
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = throw SecurityException("Unsupported presence operation")

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw SecurityException("Unsupported presence operation")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Unsupported presence operation")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Unsupported presence operation")
}
// KMK <--
