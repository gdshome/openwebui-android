package com.example.openwebuichat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A saved Open WebUI server: its address, API key and last-used model. */
data class ServerProfile(val id: String, val name: String, val url: String)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Saves the app's settings in its private storage. You can save several servers; the
 * address, API key and model belong to the one in use. API keys are encrypted with a key held
 * in the Android Keystore, which never leaves the phone's secure hardware.
 */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("openwebui_settings", Context.MODE_PRIVATE)

    init {
        migrate()
    }

    /** Older versions saved one server in separate fields; turn that into the first profile. */
    private fun migrate() {
        if (prefs.contains(KEY_PROFILES)) return
        val url = prefs.getString(KEY_URL, "").orEmpty()
        val plainKey = prefs.getString(KEY_API_PLAIN, null)
        val encKey = prefs.getString(KEY_API_ENCRYPTED, null)
        val model = prefs.getString(KEY_MODEL, "").orEmpty()
        val profiles = JSONArray()
        if (url.isNotEmpty() || plainKey != null || encKey != null) {
            val key = encKey ?: plainKey?.takeIf { it.isNotEmpty() }?.let { SecureBox.encrypt(it) }
            profiles.put(
                JSONObject().put("id", "default").put("name", nameFor(url)).put("url", url)
                    .put("key", key ?: JSONObject.NULL).put("model", model),
            )
        }
        prefs.edit()
            .putString(KEY_PROFILES, profiles.toString())
            .putString(KEY_ACTIVE, if (profiles.length() > 0) "default" else "")
            .remove(KEY_URL).remove(KEY_API_PLAIN).remove(KEY_API_ENCRYPTED).remove(KEY_MODEL)
            .apply()
    }

    private fun loadProfiles(): JSONArray =
        runCatching { JSONArray(prefs.getString(KEY_PROFILES, "[]")) }.getOrElse { JSONArray() }

    private fun saveProfiles(list: JSONArray) = prefs.edit().putString(KEY_PROFILES, list.toString()).apply()

    private fun active(): JSONObject? {
        val id = prefs.getString(KEY_ACTIVE, "").orEmpty()
        val list = loadProfiles()
        return (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
    }

    /** Changes a field of the server in use, creating it if there is none yet. */
    private fun updateActive(change: (JSONObject) -> Unit) {
        val list = loadProfiles()
        var id = prefs.getString(KEY_ACTIVE, "").orEmpty()
        var profile = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        if (profile == null) {
            id = UUID.randomUUID().toString()
            profile = JSONObject().put("id", id).put("name", "Server").put("url", "").put("model", "")
            list.put(profile)
            prefs.edit().putString(KEY_ACTIVE, id).apply()
        }
        change(profile)
        saveProfiles(list)
    }

    val profiles: List<ServerProfile>
        get() = loadProfiles().let { list ->
            (0 until list.length()).map { list.getJSONObject(it) }.map {
                ServerProfile(it.optString("id"), it.optString("name").ifBlank { nameFor(it.optString("url")) }, it.optString("url"))
            }
        }

    val activeProfileId: String get() = prefs.getString(KEY_ACTIVE, "").orEmpty()

    fun switchTo(id: String) = prefs.edit().putString(KEY_ACTIVE, id).apply()

    /** Adds a new, empty server and makes it the one in use. */
    fun addProfile(): String {
        val id = UUID.randomUUID().toString()
        val list = loadProfiles()
        list.put(JSONObject().put("id", id).put("name", "").put("url", "").put("model", ""))
        saveProfiles(list)
        switchTo(id)
        return id
    }

    fun removeProfile(id: String) {
        val list = loadProfiles()
        val kept = JSONArray()
        for (i in 0 until list.length()) list.getJSONObject(i).let { if (it.optString("id") != id) kept.put(it) }
        saveProfiles(kept)
        if (activeProfileId == id) switchTo(if (kept.length() > 0) kept.getJSONObject(0).optString("id") else "")
    }

    var profileName: String
        get() = active()?.optString("name").orEmpty()
        set(value) = updateActive { it.put("name", value) }

    var baseUrl: String
        get() = active()?.optString("url").orEmpty()
        set(value) = updateActive {
            it.put("url", value)
            if (it.optString("name").isBlank()) it.put("name", nameFor(value))
        }

    var apiKey: String
        get() = active()?.let { if (it.isNull("key")) null else it.optString("key") }?.let { SecureBox.decrypt(it) }.orEmpty()
        set(value) = updateActive { it.put("key", if (value.isEmpty()) JSONObject.NULL else SecureBox.encrypt(value)) }

    var model: String
        get() = active()?.optString("model").orEmpty()
        set(value) = updateActive { it.put("model", value) }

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

    /** Hidden folders, per server: the folders marked hidden and the chats inside them. */
    fun hiddenFolders(serverId: String): Set<String> = prefs.getStringSet("hidden_folders_$serverId", null)?.toSet().orEmpty()
    fun saveHiddenFolders(serverId: String, ids: Set<String>) = prefs.edit().putStringSet("hidden_folders_$serverId", ids).apply()
    fun hiddenChats(serverId: String): Set<String> = prefs.getStringSet("hidden_chats_$serverId", null)?.toSet().orEmpty()
    fun saveHiddenChats(serverId: String, ids: Set<String>) = prefs.edit().putStringSet("hidden_chats_$serverId", ids).apply()

    /** Whether the chat list shows a "Hidden folders" button (otherwise long-press "Folders"). */
    var showHiddenEntry: Boolean
        get() = prefs.getBoolean(KEY_SHOW_HIDDEN_ENTRY, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_HIDDEN_ENTRY, value).apply()

    /** Voice input: false = the phone's speech recogniser, true = record and send to the server. */
    var serverVoiceInput: Boolean
        get() = prefs.getBoolean(KEY_SERVER_VOICE_INPUT, false)
        set(value) = prefs.edit().putBoolean(KEY_SERVER_VOICE_INPUT, value).apply()

    /** Read aloud: false = the server's voice (phone voice if it has none), true = always the phone's. */
    var phoneVoice: Boolean
        get() = prefs.getBoolean(KEY_PHONE_VOICE, false)
        set(value) = prefs.edit().putBoolean(KEY_PHONE_VOICE, value).apply()

    /** Notify when a reply finishes while the app isn't on screen. */
    var replyNotifications: Boolean
        get() = prefs.getBoolean(KEY_REPLY_NOTIFICATIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_REPLY_NOTIFICATIONS, value).apply()

    /** Ask for fingerprint, face or screen lock to open the app. */
    var appLock: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_APP_LOCK, value).apply()

    /** Unsent text per chat, so it survives switching apps, chats or screens (per server). */
    fun loadDrafts(): MutableMap<String, String> {
        val json = runCatching { JSONObject(prefs.getString(KEY_DRAFTS + activeProfileId, "{}")!!) }.getOrElse { JSONObject() }
        return json.keys().asSequence().associateWith { json.optString(it) }.toMutableMap()
    }

    fun saveDrafts(drafts: Map<String, String>) {
        val json = JSONObject()
        drafts.forEach { (k, v) -> if (v.isNotEmpty()) json.put(k, v) }
        prefs.edit().putString(KEY_DRAFTS + activeProfileId, json.toString()).apply()
    }

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(prefs.getString(KEY_THEME, "SYSTEM")!!) }.getOrDefault(ThemeMode.SYSTEM)
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    /** Text size, as a multiple of normal (0.85 to 1.3). */
    var textScale: Float
        get() = prefs.getFloat(KEY_TEXT_SCALE, 1f)
        set(value) = prefs.edit().putFloat(KEY_TEXT_SCALE, value).apply()

    private fun nameFor(url: String): String =
        url.substringAfter("://").substringBefore('/').ifBlank { "Server" }

    private companion object {
        const val KEY_PROFILES = "profiles"
        const val KEY_ACTIVE = "active_profile"
        // Single-server keys from older versions (migrated into profiles)
        const val KEY_URL = "base_url"
        const val KEY_API_PLAIN = "api_key"
        const val KEY_API_ENCRYPTED = "api_key_encrypted"
        const val KEY_MODEL = "model"
        const val KEY_WEB_SEARCH = "web_search"
        const val KEY_TOOLS = "tool_ids"
        const val KEY_FOLLOW_UPS = "follow_ups"
        const val KEY_SERVER_VOICE_INPUT = "server_voice_input"
        const val KEY_PHONE_VOICE = "phone_voice"
        const val KEY_SHOW_HIDDEN_ENTRY = "show_hidden_entry"
        const val KEY_APP_LOCK = "app_lock"
        const val KEY_REPLY_NOTIFICATIONS = "reply_notifications"
        const val KEY_THEME = "theme"
        const val KEY_DRAFTS = "drafts_"
        const val KEY_TEXT_SCALE = "text_scale"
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
