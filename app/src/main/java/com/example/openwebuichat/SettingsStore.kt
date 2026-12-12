package com.example.openwebuichat

import android.content.Context

/** Saves the server address, API key and chosen model on the device (app-private storage). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("openwebui_settings", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_URL, value).apply()

    var apiKey: String
        get() = prefs.getString(KEY_API, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_API, value).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    private companion object {
        const val KEY_URL = "base_url"
        const val KEY_API = "api_key"
        const val KEY_MODEL = "model"
    }
}
