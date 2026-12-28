package eu.kanade.tachiyomi.ui.miauboxd

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.widget.Toast
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchRequest
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR

/** The only implicit v1 entry; no library query or visible book content here. */
class MiauboxdSearchEntryActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Never replay a request if Android recreates this NoDisplay router.
        if (savedInstanceState != null) {
            finish()
            return
        }
        val request = MiauboxdSearchRequest.parse(intent.action, intent.dataString)
        val uri = intent.data
        val launched = request != null && uri != null &&
            MiauboxdSearchTaskRouter.launch(
                this,
                MiauboxdSearchRequest.ACTION,
                uri,
                ComponentName(this, MainActivity::class.java),
                ComponentName(this, ReaderActivity::class.java),
                ComponentName(this, MiauboxdSearchActivity::class.java),
            )
        if (!launched) {
            Toast.makeText(this, stringResource(KMR.strings.miauboxd_search_error), Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
