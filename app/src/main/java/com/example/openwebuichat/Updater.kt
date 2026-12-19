package com.example.openwebuichat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class UpdateInfo(val versionName: String, val versionCode: Long, val pageUrl: String, val notes: String)

/**
 * Checks this app's GitHub Releases (published by the build workflow) for a newer version.
 *
 * The app only *tells* you about an update and opens the release page; your browser downloads
 * the APK and Android's installer installs it. The app deliberately doesn't download or install
 * APKs itself: that needs a high-risk permission that makes Play Protect treat it as harmful.
 */
object Updater {

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun currentVersionCode(context: Context): Long = try {
        @Suppress("DEPRECATION")
        PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0))
    } catch (e: Exception) {
        0L
    }

    /** Returns the latest release if it's newer than the installed app, else null. */
    suspend fun check(context: Context): UpdateInfo? =
        latest()?.takeIf { it.versionCode > currentVersionCode(context) }

    /** The newest release on GitHub, whatever is installed (null if none are published yet). */
    suspend fun latest(): UpdateInfo? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "OpenWebUIChat-Android")
            .build()
        val body = http.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext null // no releases yet
            if (response.code == 403 || response.code == 429) {
                throw IOException("GitHub is limiting checks from your network right now. Try again in a while.")
            }
            if (!response.isSuccessful) throw IOException("GitHub returned ${response.code}")
            response.body?.string().orEmpty()
        }
        val json = JSONObject(body)
        val tag = json.optString("tag_name") // e.g. "v1.0.12"; the last number is the versionCode
        val code = tag.substringAfterLast('.').toLongOrNull() ?: return@withContext null
        val page = json.optString("html_url").ifBlank { "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest" }
        UpdateInfo(tag.removePrefix("v"), code, page, json.optString("body").trim())
    }

    /** Opens the release page in the browser, where the APK can be downloaded. */
    fun openReleasePage(context: Context, info: UpdateInfo) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.pageUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
