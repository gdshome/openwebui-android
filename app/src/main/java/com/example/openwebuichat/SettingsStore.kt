package com.example.openwebuichat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Saves the app's settings in its private storage. The API key is encrypted with a key held
 * in the Android Keystore, which never leaves the phone's secure hardware.
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("openwebui_settings", Context.MODE_PRIVATE)

    init {
        // Move a key saved by older versions (in plain text) into encrypted storage.
        prefs.getString(KEY_API_PLAIN, null)?.let { plain ->
            if (plain.isNotEmpty()) apiKey = plain
            prefs.edit().remove(KEY_API_PLAIN).apply()
        }
    }

    var baseUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_URL, value).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API_ENCRYPTED, null)?.let { SecureBox.decrypt(it) }.orEmpty()
        set(value) {
            val encrypted = if (value.isEmpty()) null else SecureBox.encrypt(value)
            prefs.edit().putString(KEY_API_ENCRYPTED, encrypted).apply()
        }

    var model: String
        get() = prefs.getString(KEY_MODEL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    var webSearch: Boolean
        get() = prefs.getBoolean(KEY_WEB_SEARCH, false)
        set(value) = prefs.edit().putBoolean(KEY_WEB_SEARCH, value).apply()

    var toolIds: List<String>
        get() = prefs.getString(KEY_TOOLS, null)?.let { json ->
            runCatching { JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrNull()
        }.orEmpty()
        set(value) = prefs.edit().putString(KEY_TOOLS, JSONArray(value).toString()).apply()

    var followUps: Boolean
        get() = prefs.getBoolean(KEY_FOLLOW_UPS, true)
        set(value) = prefs.edit().putBoolean(KEY_FOLLOW_UPS, value).apply()

    /** Ask for fingerprint, face or screen lock to open the app. */
    var appLock: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_APP_LOCK, value).apply()

    private companion object {
        const val KEY_URL = "base_url"
        const val KEY_API_PLAIN = "api_key"
        const val KEY_API_ENCRYPTED = "api_key_encrypted"
        const val KEY_MODEL = "model"
        const val KEY_WEB_SEARCH = "web_search"
        const val KEY_TOOLS = "tool_ids"
        const val KEY_FOLLOW_UPS = "follow_ups"
        const val KEY_APP_LOCK = "app_lock"
    }
}

/** AES-GCM encryption with a key that lives in the Android Keystore. */
private object SecureBox {
    private const val ALIAS = "openwebui_chat_settings"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    /** Returns "iv:ciphertext" in base64. */
    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return b64(cipher.iv) + ":" + b64(data)
    }

    /** Null if the data can't be decrypted (e.g. the keystore was reset); the user re-enters the key. */
    fun decrypt(stored: String): String? = try {
        val (iv, data) = stored.split(":", limit = 2).let { unb64(it[0]) to unb64(it[1]) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(data), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(text: String) = Base64.decode(text, Base64.NO_WRAP)
}
