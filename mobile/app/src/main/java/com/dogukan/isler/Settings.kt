package com.dogukan.isler

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val serverUrl: String get() = prefs.getString("url", "").orEmpty()
    val apiKey: String get() = prefs.getString("key", null)?.let(KeyVault::decrypt).orEmpty()
    val isConfigured: Boolean get() = serverUrl.isNotEmpty() && prefs.contains("key")

    var cursor: Long
        get() = prefs.getLong("cursor", 0)
        set(value) = prefs.edit { putLong("cursor", value) }

    var theme: ThemeChoice
        get() = ThemeChoice.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: ThemeChoice.SYSTEM
        set(value) = prefs.edit { putString("theme", value.name) }

    /** SQLCipher raw key (x'hex'), which skips slow password derivation. Null if there is none or it can no longer be unwrapped. */
    fun databaseKey(): String? = prefs.getString("dbKey", null)?.let(KeyVault::decrypt)

    fun createDatabaseKey(): String {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        val key = "x'" + bytes.joinToString("") { "%02x".format(it) } + "'"
        // commit, not apply: the key must be on disk before anything is encrypted with it.
        check(prefs.edit().putString("dbKey", KeyVault.encrypt(key)).putLong("cursor", 0).commit())
        return key
    }

    private val _status = MutableStateFlow(prefs.getString("status", "").orEmpty())
    val status: StateFlow<String> get() = _status

    fun setStatus(text: String) {
        _status.value = text
        prefs.edit { putString("status", text) }
    }

    fun saveServer(url: String, key: String) = prefs.edit {
        putString("url", url)
        putString("key", KeyVault.encrypt(key))
    }
}

object ServerUrl {
    private val privateHost = Regex("""localhost|127\..*|10\..*|192\.168\..*|172\.(1[6-9]|2\d|3[01])\..*""")

    /** Returns the cleaned URL, or null if it is invalid or would send the key unencrypted over the internet. */
    fun normalize(input: String): String? {
        val text = input.trim().trimEnd('/')
        val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
        if (!url.isHttps && !(privateHost.matches(url.host) && (url.host == "localhost" || url.host.all { it.isDigit() || it == '.' }))) return null
        return url.toString().trimEnd('/')
    }
}

/** Encrypts the API key with a key that never leaves the phone's secure hardware. */
private object KeyVault {
    private const val ALIAS = "api-key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(text: String): String? = runCatching {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_LENGTH))
        String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH))
    }.getOrNull()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }
}
