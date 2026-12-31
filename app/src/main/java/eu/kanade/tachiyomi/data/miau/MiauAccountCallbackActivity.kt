package eu.kanade.tachiyomi.data.miau

import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import java.io.IOException

class MiauAccountCallbackActivity : ComponentActivity() {
    private var activeKey: String? = null
    private var activeDeferred: Deferred<String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.data
        if (callback == null) {
            finish()
            return
        }
        // KMK -->
        setContentView(createProgressView())
        val key = callback.toString()
        val deferred = obtainCompletion(callback)
        activeKey = key
        activeDeferred = deferred
        lifecycleScope.launch {
            val messageRes = deferred.await()
            clearCompletion(key, deferred)
            Toast.makeText(this@MiauAccountCallbackActivity, messageRes, Toast.LENGTH_LONG).show()
            finish()
        }
        // KMK <--
    }

    override fun onDestroy() {
        val key = activeKey
        val deferred = activeDeferred
        if (isFinishing && !isChangingConfigurations && key != null && deferred != null) {
            clearCompletion(key, deferred)
        }
        super.onDestroy()
    }

    // KMK -->
    private fun createProgressView(): LinearLayout {
        val density = resources.displayMetrics.density
        val pad = (24 * density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(ProgressBar(context))
            addView(
                TextView(context).apply {
                    text = context.stringResource(KMR.strings.miauyomi_cloud_connecting)
                    setPadding((16 * density).toInt(), 0, 0, 0)
                },
            )
        }
    }

    private fun obtainCompletion(callback: Uri): Deferred<String> {
        val key = callback.toString()
        val appContext = applicationContext
        return synchronized(inFlightLock) {
            val existing = inFlight[key]
            if (existing != null) {
                existing
            } else {
                callbackScope.async {
                    try {
                        if (callback.getQueryParameters("error").isNotEmpty()) {
                            return@async appContext.stringResource(KMR.strings.miauyomi_cloud_sign_in_cancelled)
                        }
                        MiauAccount.get(appContext).completeSignIn(callback)
                        appContext.stringResource(KMR.strings.miauyomi_cloud_connected)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        appContext.stringResource(KMR.strings.miauyomi_cloud_sign_in_offline)
                    } catch (_: Exception) {
                        appContext.stringResource(KMR.strings.miauyomi_cloud_sign_in_failed)
                    }
                }.also { inFlight[key] = it }
            }
        }
    }

    companion object {
        private val callbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val inFlightLock = Any()
        private val inFlight = mutableMapOf<String, Deferred<String>>()

        private fun clearCompletion(key: String, deferred: Deferred<String>) {
            synchronized(inFlightLock) {
                if (inFlight[key] === deferred) {
                    inFlight.remove(key)
                }
            }
        }
    }
    // KMK <--
}
