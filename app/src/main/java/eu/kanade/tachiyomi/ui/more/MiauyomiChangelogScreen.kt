package eu.kanade.tachiyomi.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.WhatsNewScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.updater.MIAUYOMI_RELEASES_URL
import eu.kanade.tachiyomi.data.updater.MiauyomiChangelog
import eu.kanade.tachiyomi.util.system.openInBrowser

class MiauyomiChangelogScreen : Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val history = remember(context) {
            MiauyomiChangelog.installedHistory(context, BuildConfig.VERSION_NAME)
                .ifBlank { context.getString(R.string.miauyomi_changelog_unavailable) }
        }
        WhatsNewScreen(
            currentVersion = BuildConfig.VERSION_NAME,
            versionName = BuildConfig.VERSION_NAME,
            changelogInfo = history,
            onOpenInBrowser = { context.openInBrowser(MIAUYOMI_RELEASES_URL) },
            onAcceptUpdate = { navigator.pop() },
        )
    }
}
