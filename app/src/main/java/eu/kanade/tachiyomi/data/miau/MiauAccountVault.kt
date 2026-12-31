package eu.kanade.tachiyomi.data.miau

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class MiauAccountVault(private val context: Context) {
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun file(name: String) = AtomicFile(File(context.noBackupFilesDir, "miau-account-$name"))

    fun read(name: String): JSONObject? {
        val bytes = try {
            file(name).readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        return try {
            require(bytes.size in 30..32768 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(name.encodeToByteArray())
            JSONObject(cipher.doFinal(bytes, 13, bytes.size - 13).decodeToString())
        } catch (_: Exception) {
            // KeyStore invalidation or corrupted ciphertext: discard the unreadable entry
            // so the user can sign in again instead of hitting a permanent crash loop.
            delete(name)
            null
        }
    }

    fun write(name: String, value: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        cipher.updateAAD(name.encodeToByteArray())
        val buffer = byteArrayOf(1) + cipher.iv + cipher.doFinal(value.toString().encodeToByteArray())
        require(buffer.size <= 32768)
        val file = file(name)
        val output = file.startWrite()
        try {
            output.write(buffer)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    fun delete(name: String) {
        file(name).delete()
    }

    companion object {
        private const val ALIAS = "miauyomi.conta-miau.v1"
    }
}
