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

data class ChatMessage(val id: String, val role: Role, val content: String)

/** One entry in the chat list. [updatedAt] is in epoch seconds. */
data class ChatSummary(val id: String, val title: String, val updatedAt: Long)

/** A saved chat: its message tree and the message the current branch ends at. */
class RemoteChat(
    val id: String,
    val title: String,
    val messages: JSONObject,
    val currentId: String?,
    val model: String?,
)

/**
 * Talks to Open WebUI:
 *   GET  {base}/api/models                  – models
 *   POST {base}/api/chat/completions        – chat, streamed as Server-Sent Events
 *   GET  {base}/api/v1/chats/?page=N        – your saved chats, newest first
 *   GET  {base}/api/v1/chats/{id}           – one chat with its messages
 *   POST {base}/api/v1/chats/new            – save a new chat
 *   POST {base}/api/v1/chats/{id}           – save changes to a chat
 * Authenticated with an API key from Open WebUI → Settings → Account → API Keys.
 */
class OpenWebUiClient(baseUrl: String, private val apiKey: String) {

    private val base = normalizeUrl(baseUrl)

    suspend fun listChats(page: Int): List<ChatSummary> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/?page=$page").get().build())
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.str("id") ?: return@mapNotNull null
                ChatSummary(id, o.str("title") ?: "New Chat", o.optLong("updated_at", 0L))
            }
        }
    }

    suspend fun getChat(id: String): RemoteChat = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/$id").get().build())
        parse {
            val root = JSONObject(body)
            val chat = root.optJSONObject("chat") ?: JSONObject()
            val history = chat.optJSONObject("history")
            var map = history?.optJSONObject("messages") ?: JSONObject()
            var currentId = history?.str("currentId")
            if (map.length() == 0) {
                chat.optJSONArray("messages")?.let { list ->
                    val (m, c) = ChatHistory.fromList(list)
                    map = m; currentId = c
                }
            }
            if (currentId == null || !map.has(currentId)) currentId = ChatHistory.latestId(map)
            val model = chat.optJSONArray("models")?.let { if (it.length() > 0) it.optString(0) else null }
                ?: ChatHistory.path(map, currentId).lastOrNull { it.str("role") == "assistant" }?.str("model")
            RemoteChat(
                id = root.str("id") ?: id,
                title = root.str("title") ?: chat.str("title") ?: "New Chat",
                messages = map,
                currentId = currentId,
                model = model?.takeIf { it.isNotBlank() },
            )
        }
    }

    /** Saves a new chat and returns its id. [chatJson] is the serialized `{"chat": {...}}` body. */
    suspend fun createChat(chatJson: String): String = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/new").post(chatJson.toRequestBody(JSON)).build())
        parse { JSONObject(body).str("id") } ?: throw IOException("Server didn't return a chat id")
    }

    suspend fun updateChat(id: String, chatJson: String) {
        withContext(Dispatchers.IO) {
            execute(authed("/api/v1/chats/$id").post(chatJson.toRequestBody(JSON)).build())
        }
    }

    private fun execute(request: Request): String =
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(httpError(response.code, body))
            body
        }

    private inline fun <T> parse(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw IOException("Unexpected response from server. Is this your Open WebUI address?")
    }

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
