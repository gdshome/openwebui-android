package com.example.openwebuichat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

data class ModelInfo(val id: String, val name: String)

enum class Role(val apiName: String) { USER("user"), ASSISTANT("assistant"), SYSTEM("system") }

/**
 * A message as shown on screen. [siblingIndex]/[siblingCount] describe alternative versions
 * (regenerated replies or edited prompts) at this point in the chat, shown as "‹ 2/3 ›".
 */
data class ChatMessage(
    val id: String,
    val role: Role,
    val content: String,
    val siblingIndex: Int = 0,
    val siblingCount: Int = 1,
    val modelName: String? = null,
)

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
 *   GET  {base}/api/v1/chats/pinned         – pinned chats
 *   GET  {base}/api/v1/chats/search?text=   – search titles and messages
 *   POST {base}/api/v1/chats/{id}/pin       – pin / unpin
 *   DELETE {base}/api/v1/chats/{id}         – delete
 *   GET  {base}/api/v1/chats/{id}           – one chat with its messages
 *   POST {base}/api/v1/chats/new            – save a new chat
 *   POST {base}/api/v1/chats/{id}           – save changes to a chat
 *   POST {base}/api/v1/system_model/title/completions – generate a chat title
 *        (older servers: /api/v1/tasks/title/completions)
 * Authenticated with an API key from Open WebUI → Settings → Account → API Keys.
 */
class OpenWebUiClient(baseUrl: String, private val apiKey: String) {

    private val base = normalizeUrl(baseUrl)

    /** Saved chats, newest first. Includes chats in folders; pinned ones come from [listPinnedChats]. */
    suspend fun listChats(page: Int): List<ChatSummary> = withContext(Dispatchers.IO) {
        parseChatList(execute(authed("/api/v1/chats/?page=$page&include_folders=true").get().build()))
    }

    suspend fun listPinnedChats(): List<ChatSummary> = withContext(Dispatchers.IO) {
        try {
            parseChatList(execute(authed("/api/v1/chats/pinned").get().build()))
        } catch (e: IOException) {
            // Older servers may not have this endpoint; the main list still works.
            if (isConnectFailure(e)) throw e else emptyList()
        }
    }

    suspend fun searchChats(text: String): List<ChatSummary> = withContext(Dispatchers.IO) {
        val url = (base + "/api/v1/chats/search").toHttpUrl().newBuilder()
            .addQueryParameter("text", text).addQueryParameter("page", "1").build()
        parseChatList(execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build()))
    }

    suspend fun renameChat(id: String, title: String) {
        updateChat(id, JSONObject().put("chat", JSONObject().put("title", title)).toString())
    }

    suspend fun deleteChat(id: String) {
        withContext(Dispatchers.IO) { execute(authed("/api/v1/chats/$id").delete().build()) }
    }

    /** Pins or unpins (it toggles). Returns whether the chat is now pinned. */
    suspend fun togglePin(id: String): Boolean = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/$id/pin").post("{}".toRequestBody(JSON)).build())
        parse { JSONObject(body).optBoolean("pinned", false) }
    }

    private fun parseChatList(body: String): List<ChatSummary> = parse {
        val array = JSONArray(body.trim())
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            ChatSummary(id, o.str("title") ?: "New Chat", o.optLong("updated_at", 0L))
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

    /**
     * Asks Open WebUI to title a chat, using the server's own title settings.
     * Returns null if title generation is turned off or gives nothing usable.
     */
    suspend fun generateTitle(model: String, history: List<ChatMessage>, chatId: String?): String? =
        withContext(Dispatchers.IO) {
            val messages = JSONArray()
            history.filter { it.content.isNotBlank() }.forEach {
                messages.put(JSONObject().put("role", it.role.apiName).put("content", it.content))
            }
            val payload = JSONObject().put("model", model).put("messages", messages)
            if (chatId != null) payload.put("chat_id", chatId)
            val body = payload.toString()

            var result: String? = null
            for (path in listOf("/api/v1/system_model/title/completions", "/api/v1/tasks/title/completions")) {
                val request = authed(path).post(body.toRequestBody(JSON)).build()
                val (code, text) = http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
                if (code == 404 || code == 405) continue // endpoint not on this server version
                if (code !in 200..299) throw IOException(httpError(code, text))
                result = text
                break
            }
            val content = result?.let {
                try {
                    JSONObject(it).optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.str("content")
                } catch (e: JSONException) { null }
            } ?: return@withContext null
            parseTitle(content)
        }

    private fun parseTitle(content: String): String? {
        val text = ChatHistory.clean(content)
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) {
            val fromJson = try { JSONObject(text.substring(start, end + 1)).str("title") } catch (e: JSONException) { null }
            if (!fromJson.isNullOrBlank()) return fromJson.trim().take(80)
        }
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        return line.trim('"', '\'', '#', '*', ' ').take(80).ifBlank { null }
    }

    private fun execute(request: Request): String =
        executeWithRetry(request).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException(httpError(response.code, body))
            body
        }

    /**
     * Retries when the connection can't even be opened, e.g. right after the phone wakes up
     * or switches network. Those requests never reached the server, so retrying is safe.
     */
    private fun executeWithRetry(request: Request): Response {
        var attempt = 0
        while (true) {
            try {
                return http.newCall(request).execute()
            } catch (e: IOException) {
                if (!isConnectFailure(e) || attempt >= RETRIES) throw e
                attempt++
                Thread.sleep(RETRY_DELAY_MS * attempt)
            }
        }
    }

    private inline fun <T> parse(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw IOException("Unexpected response from server. Is this your Open WebUI address?")
    }

    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val request = authed("/api/models").get().build()
        executeWithRetry(request).use { response ->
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
        val call = AtomicReference(http.newCall(request))

        launch(Dispatchers.IO) {
            try {
                var attempt = 0
                var opened: Response? = null
                while (opened == null) {
                    try {
                        opened = call.get().execute()
                    } catch (e: IOException) {
                        if (!isConnectFailure(e) || attempt >= RETRIES || call.get().isCanceled()) throw e
                        attempt++
                        delay(RETRY_DELAY_MS * attempt)
                        call.set(http.newCall(request))
                    }
                }
                opened!!.use { response ->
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

        awaitClose { call.get().cancel() }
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
        private const val RETRIES = 3
        private const val RETRY_DELAY_MS = 1500L

        /** The request never got through: no network, DNS failure, or server unreachable. */
        fun isConnectFailure(e: Throwable): Boolean =
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException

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
