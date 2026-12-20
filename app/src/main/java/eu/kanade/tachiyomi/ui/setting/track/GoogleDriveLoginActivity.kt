package eu.kanade.tachiyomi.ui.setting.track

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.sy.SYMR

class GoogleDriveLoginActivity : ComponentActivity() {
    private val service by lazy { GoogleDriveService(applicationContext) }
    private var waitingForConsent = false
    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        waitingForConsent = false
        val data = result.data
        if (result.resultCode != RESULT_OK || data == null) {
            finish()
            return@registerForActivityResult
        }
        val authorized = runCatching { service.finishAuthorization(data) }.getOrDefault(false)
        finishWithMessage(authorized)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        waitingForConsent = savedInstanceState?.getBoolean("driveConsentPending") == true
        if (waitingForConsent) return
        lifecycleScope.launch {
            try {
                val result = service.authorize()
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    waitingForConsent = true
                    consent.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    finishWithMessage(service.isAuthorized(result))
                }
            } catch (e: TimeoutCancellationException) {
                finishWithMessage(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                finishWithMessage(false)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("driveConsentPending", waitingForConsent)
        super.onSaveInstanceState(outState)
    }

    private fun finishWithMessage(authorized: Boolean) {
        val message = if (authorized) {
            stringResource(SYMR.strings.google_drive_login_success)
        } else {
            stringResource(SYMR.strings.google_drive_not_signed_in)
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
