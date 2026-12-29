package dev.simlink.client.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

// Only persist session credentials and an explicitly submitted but unacknowledged command.
// Plaintext drafts, pairing codes, CSRF tokens and message history stay in memory.
internal class Account(val server: String, val cookie: String, val session: String, val subscription: String? = null, val pending: Attempt? = null) {
    constructor(json: JSONObject) : this(json.getString("server"), json.getString("cookie"), json.getString("session"), json.str("subscription"), json.optJSONObject("pending")?.let(::Attempt))
    fun json(): JSONObject = JSONObject().put("server", server).put("cookie", cookie).put("session", session)
        .put("subscription", subscription).put("pending", pending?.payload())
}

internal class Vault(context: Context) {
    private val store = AtomicFile(File(context.noBackupFilesDir, "session.bin"))
    private fun key(): SecretKey {
        val alias = "dev.simlink.client.session"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
            generateKey()
        }
    }

    fun load(): Account? = synchronized(lock) {
        if (!store.baseFile.exists()) return null
        val data = store.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        Account(JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)))
    }

    fun save(account: Account?) = synchronized(lock) {
        if (account == null) {
            store.delete()
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            check(cipher.iv.size == 12)
            val encrypted = cipher.iv + cipher.doFinal(account.json().toString().toByteArray())
            val output = store.startWrite()
            try {
                output.write(encrypted)
                store.finishWrite(output)
            } catch (problem: Exception) {
                store.failWrite(output)
                throw problem
            }
        }
    }
    private companion object {
        val lock = Any()
    }
}
