package eu.kanade.tachiyomi.data.miau

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MiauAccountAndroidTest {
    @Test
    fun callbackAndRefreshSurviveNewAccountInstance() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = "d8463965-b91c-4d1b-a2d0-13b74744ff44"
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
        account.signOut()
        try {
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
            assertEquals(owner, account.completeSignIn(valid).ownerId)
            assertTrue(runCatching { account.completeSignIn(valid) }.isFailure)
            assertEquals(1, authorizationCalls)
            assertEquals(owner, MiauAccount(context, fixtureRequest).session()?.ownerId)
            assertEquals(owner, MiauAccount(context, fixtureRequest).session()?.ownerId)
            assertEquals(2, refreshCalls)
        } finally {
            account.signOut()
        }
        assertNull(MiauAccount(context, fixtureRequest).session())
    }
}
