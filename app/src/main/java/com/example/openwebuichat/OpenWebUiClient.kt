package com.example.openwebuichat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ModelInfo(val id: String, val name: String)

enum class Role(val apiName: String) { USER("user"), ASSISTANT("assistant"), SYSTEM("system") }

data class ChatMessage(val id: Long, val role: Role, val content: String)

/**
 * Talks to Open WebUI's OpenAI-compatible endpoints:
 *   GET  {base}/api/models
 *   POST {base}/api/chat/completions   (streamed as Server-Sent Events)
 * Authenticated with an API key from Open WebUI → Settings → Account → API Keys.
 */
class OpenWebUiClient(baseUrl: String, private val apiKey: String) {

    private val base = normalizeUrl(baseUrl)

    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val request = authed("/api/models").get().build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(httpError(response.code, body))
            try {
                val trimmed = body.trim()
                val array = if (trimmed.startsWith("[")) JSONArray(trimmed)
                else JSONObject(trimmed).optJSONArray("data") ?: JSONArray()
                (0 until array.length()).map { i ->
                    val o = array.getJSONObject(i)
                    val id = o.getString("id")
                    ModelInfo(id = id, name = o.optString("name").ifBlank { id })
                }.sortedBy { it.name.lowercase() }
            } catch (e: JSONException) {
                throw IOException("Unexpected response from server. Is this your Open WebUI address?")
            }
        }
    }

    /** Emits the assistant's reply piece by piece as it streams in. Cancel the collector to stop. */
    fun streamChat(model: String, history: List<ChatMessage>): Flow<String> = callbackFlow {
        val messages = JSONArray()
        history.filter { it.content.isNotBlank() }.forEach {
            messages.put(JSONObject().put("role", it.role.apiName).put("content", it.content))
        }
        val payload = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("messages", messages)
            .toString()

        val request = authed("/api/chat/completions")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON))
            .build()
        val call = http.newCall(request)

        launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException(httpError(response.code, response.body?.string().orEmpty()))
                    }
                    val isSse = response.header("Content-Type").orEmpty().contains("event-stream")
                    val body = response.body ?: throw IOException("Empty response")

                    if (!isSse) {
                        // Server ignored stream=true: read the whole answer at once.
                        val json = JSONObject(body.string())
                        json.optJSONObject("error")?.let { throw IOException(it.optString("message")) }
                        val text = json.optJSONArray("choices")?.optJSONObject(0)
                            ?.optJSONObject("message")?.optString("content").orEmpty()
                        if (text.isNotEmpty()) send(text)
                    } else {
                        val source = body.source()
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            if (data == "[DONE]") break
                            val json = try { JSONObject(data) } catch (e: JSONException) { continue }
                            json.optJSONObject("error")?.let { throw IOException(it.optString("message", "Server error")) }
                            val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                            val delta = choice.optJSONObject("delta") ?: continue
                            if (!delta.isNull("content")) {
                                val piece = delta.optString("content")
                                if (piece.isNotEmpty()) send(piece)
                            }
                        }
                    }
                }
                close()
            } catch (t: Throwable) {
                close(t)
            }
        }

        awaitClose { call.cancel() }
    }

    private fun authed(path: String): Request.Builder =
        Request.Builder().url(base + path).header("Authorization", "Bearer $apiKey")

    private fun httpError(code: Int, body: String): String {
        val detail = try {
            JSONObject(body).let { it.optString("detail").ifBlank { it.optJSONObject("error")?.optString("message").orEmpty() } }
        } catch (e: JSONException) { "" }
        return when (code) {
            401, 403 -> "Not authorised ($code). Check your API key." + if (detail.isNotBlank()) " ($detail)" else ""
            404 -> "Not found (404). Check the server URL."
            else -> "Server error $code" + if (detail.isNotBlank()) ": $detail" else ""
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES) // long gaps are normal while a model thinks
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        fun normalizeUrl(raw: String): String {
            var url = raw.trim()
            if (url.isEmpty()) return url
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                url = "http://$url"
            }
            return url.trimEnd('/')
        }
    }
}
