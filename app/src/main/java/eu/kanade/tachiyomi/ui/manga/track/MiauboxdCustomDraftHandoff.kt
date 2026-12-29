package eu.kanade.tachiyomi.ui.manga.track

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import eu.kanade.tachiyomi.data.miau.MiauboxdCustomDraft
import eu.kanade.tachiyomi.data.miau.MiauboxdPresencePolicy
import java.security.MessageDigest

@Suppress("DEPRECATION")
private fun trustedMiauboxd(context: Context): Boolean {
    return try {
        val pm = context.packageManager
        val pkg = MiauboxdPresencePolicy.PACKAGE
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageInfo(pkg, flags)
        val uid = info.applicationInfo?.uid ?: return false
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners else info.signatures
        val digests = signers?.map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString()
        }
        MiauboxdPresencePolicy.authorized(uid, pkg, pm.getPackagesForUid(uid)?.toList(), uid, digests)
    } catch (_: Exception) {
        false
    }
}

private fun draftUri(draft: MiauboxdCustomDraft): Uri = Uri.Builder()
    .scheme("miauboxd")
    .authority("work")
    .appendQueryParameter("w", "miauyomi:draft")
    .appendQueryParameter("k", "book")
    .appendQueryParameter("t", draft.title)
    .appendQueryParameter("v", "1")
    .appendQueryParameter("m", draft.json())
    .build()

/** Dispatch only after a person taps Create custom work; recipient presents an editable draft. */
internal fun openMiauboxdCustomDraft(context: Context, draft: MiauboxdCustomDraft): Boolean {
    if (!trustedMiauboxd(context)) return false
    var bounded = draft
    var uri = draftUri(bounded)
    while (uri.toString().encodeToByteArray().size > 16_384) {
        val synopsis = bounded.synopsis
        bounded = when {
            synopsis != null -> {
                val points = synopsis.codePointCount(0, synopsis.length)
                bounded.copy(synopsis = if (points > 256) synopsis.substring(0, synopsis.offsetByCodePoints(0, points - 256)) else null)
            }
            bounded.genres.isNotEmpty() -> bounded.copy(genres = bounded.genres.dropLast(1))
            else -> return false
        }
        uri = draftUri(bounded)
    }
    val intent = Intent(Intent.ACTION_VIEW, uri)
        .setPackage(MiauboxdPresencePolicy.PACKAGE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
