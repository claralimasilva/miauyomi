package eu.kanade.tachiyomi.ui.miauboxd

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import cafe.adriel.voyager.navigator.CurrentScreen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchRequest
import eu.kanade.tachiyomi.data.miau.miauboxdSearchAccessAllowed
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mihon.core.migration.Migrator
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

/** Private, local-only screen overlay above an existing reader, or cold search task. */
class MiauboxdSearchActivity : BaseActivity() {
    private val preferences: BasePreferences by injectLazy()
    private val securityPreferences: SecurityPreferences by injectLazy()
    private var request by mutableStateOf<MiauboxdSearchRequest?>(null)
    private var revision by mutableStateOf(0L)
    private var ready = false
    private var expectedTask = -1
    private var linkedActivityEpoch: Long? = null

    init {
        // Same secure-screen and lock delegate as MainActivity, but refuse a
        // locked external search instead of launching UnlockActivity (whose
        // cancel path may finish the reader's whole affinity).
        registerSecureActivity(this, onExternalLockRequired = ::refuse)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Never display a previous frame before initialization/security checks.
        window.decorView.visibility = View.INVISIBLE
        expectedTask = if (savedInstanceState == null) {
            intent.getIntExtra(MiauboxdSearchTaskRouter.EXPECTED_TASK, -1)
        } else {
            savedInstanceState.getInt(MiauboxdSearchTaskRouter.EXPECTED_TASK, -1)
        }
        if (!taskMatches() || !accessAllowed()) {
            refuse()
            return
        }
        request = if (savedInstanceState == null) {
            MiauboxdSearchRequest.parse(intent.action, intent.dataString)
        } else {
            MiauboxdSearchRequest.restore(
                savedInstanceState.getString("search.kind"),
                savedInstanceState.getString("search.value"),
            )
        }
        if (request == null) {
            refuse()
            return
        }
        revision = savedInstanceState?.getLong("search.revision") ?: 0L
        if (request is MiauboxdSearchRequest.OpenLink) {
            linkedActivityEpoch = MiauAccount.get(this).miauboxdSessionChanges.value
        }
        lifecycleScope.launch {
            MiauAccount.get(this@MiauboxdSearchActivity).miauboxdSessionChanges.collect { epoch ->
                if (linkedActivityEpoch?.let { it != epoch } == true) refuse()
            }
        }
        lifecycleScope.launch {
            try {
                // App initializes the shared migrator. Await it without releasing
                // another activity's result or duplicating startup work.
                Migrator.await()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                refuse()
                return@launch
            }
            val state = lifecycle.currentStateFlow.first {
                it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED
            }
            if (state != Lifecycle.State.RESUMED || isFinishing) return@launch
            if (!taskMatches() || !accessAllowed()) {
                refuse()
                return@launch
            }
            setComposeContent {
                val current = request
                if (current != null) {
                    key(revision) {
                        // A dedicated sentinel lets both the search toolbar and
                        // an exact favorite's existing MangaScreen pop back to
                        // this Activity's exit, never to a duplicate HomeScreen.
                        Navigator(
                            screens = listOf(MiauboxdSearchExitScreen(), MiauboxdSearchScreen(current)),
                        ) { navigator ->
                            if (navigator.lastItem is MiauboxdSearchExitScreen) {
                                LaunchedEffect(navigator) { finish() }
                            } else {
                                CurrentScreen()
                            }
                        }
                    }
                }
            }
            ready = true
            window.decorView.visibility = View.VISIBLE
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val next = MiauboxdSearchRequest.parse(intent.action, intent.dataString)
        if (next == null) {
            refuse()
            return
        }
        if (!MiauboxdSearchTaskRouter.matchesTask(this, intent) || !accessAllowed()) {
            refuse()
            return
        }
        expectedTask = intent.getIntExtra(MiauboxdSearchTaskRouter.EXPECTED_TASK, -1)
        linkedActivityEpoch = if (next is MiauboxdSearchRequest.OpenLink) {
            MiauAccount.get(this).miauboxdSessionChanges.value
        } else {
            null
        }
        request = next
        revision += 1
    }

    override fun onPostResume() {
        super.onPostResume()
        if (!taskMatches() || !accessAllowed() ||
            linkedActivityEpoch?.let { it != MiauAccount.get(this).miauboxdSessionChanges.value } == true
        ) {
            refuse()
        } else if (ready && !isFinishing) {
            window.decorView.visibility = View.VISIBLE
        }
    }

    override fun onPause() {
        // Keep the same Navigator alive, but hide before app switching so a
        // delayed lock or a restored Activity cannot flash book details.
        window.decorView.visibility = View.INVISIBLE
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val current = request ?: return
        // A process-local capability must never be restored or replayed.
        if (current is MiauboxdSearchRequest.OpenLink) return
        outState.putString("search.kind", if (current is MiauboxdSearchRequest.Title) "title" else "id")
        outState.putString("search.value", current.value)
        outState.putLong("search.revision", revision)
        outState.putInt(MiauboxdSearchTaskRouter.EXPECTED_TASK, expectedTask)
    }

    private fun taskMatches(): Boolean = if (expectedTask < 0) {
        isTaskRoot
    } else {
        taskId == expectedTask && !isTaskRoot
    }

    private fun accessAllowed(): Boolean = hasMiauboxdSearchAccess(preferences, securityPreferences)

    private fun refuse() {
        if (isFinishing) return
        ready = false
        request = null
        window.decorView.visibility = View.INVISIBLE
        Toast.makeText(this, stringResource(KMR.strings.miauboxd_search_error), Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** The same policy gates both Activity visibility and an explicit global-search click. */
internal fun Context.hasMiauboxdSearchAccess(
    preferences: BasePreferences = Injekt.get(),
    securityPreferences: SecurityPreferences = Injekt.get(),
): Boolean = miauboxdSearchAccessAllowed(
    preferences.shownOnboardingFlow().get(),
    securityPreferences.useAuthenticator().get(),
    SecureActivityDelegate.requireUnlock,
) { isAuthenticationSupported() }

/** Non-data screen, reached only when the user pops the private search stack. */
private class MiauboxdSearchExitScreen : Screen() {
    @Composable
    override fun Content() = Unit
}
