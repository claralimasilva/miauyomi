package eu.kanade.tachiyomi.data.miau

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MiauAccountCallbackActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.data
        if (callback == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val message = try {
                MiauAccount.get(applicationContext).completeSignIn(callback)
                "Conta Miau conectada."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Não foi possível conectar a Conta Miau. Tente entrar novamente nos ajustes."
            }
            Toast.makeText(this@MiauAccountCallbackActivity, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
