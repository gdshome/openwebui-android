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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ModelInfo(val id: String, val name: String)

data class ToolInfo(val id: String, val name: String, val description: String)

data class FolderInfo(val id: String, val name: String, val parentId: String?)

/** An Open WebUI Function: a pipe (adds models), filter (changes messages) or action (adds a button). */
data class FunctionInfo(
    val id: String,
    val name: String,
    val type: String,
    val description: String,
    val isActive: Boolean,
    val isGlobal: Boolean,
)

/** An HTTP error with its status code, so callers can tell e.g. "not an admin" (403) apart. */
class HttpException(val code: Int, message: String) : IOException(message)

data class KnowledgeInfo(val id: String, val name: String, val description: String, val raw: JSONObject)

/** A piece of a streamed reply: answer text and/or the model's reasoning ("thinking"). */
data class StreamDelta(val text: String = "", val reasoning: String = "")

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
    /** Image URLs: `data:` URLs from this app, or Open WebUI file ids/paths from the web UI. */
    val images: List<String> = emptyList(),
    /** Names of attached documents. */
    val fileNames: List<String> = emptyList(),
    /** Suggested next questions (replies only). */
    val followUps: List<String> = emptyList(),
    /** The model's reasoning, shown collapsed as "Thought for N seconds" (replies only). */
    val thinking: String? = null,
    /** How long it thought; null while still thinking. */
    val thinkingSeconds: Int? = null,
)

/** One entry in the chat list. [updatedAt] is in epoch seconds. */
data class ChatSummary(val id: String, val title: String, val updatedAt: Long)

/** A saved chat: its message tree, the message the current branch ends at, and its settings. */
class RemoteChat(
    val id: String,
    val title: String,
    val messages: JSONObject,
    val currentId: String?,
    val model: String?,
    /** Chat settings as stored by Open WebUI (system prompt, temperature, …). */
    val params: JSONObject,
    val folderId: String?,
)

/** Extra options for a chat request, matching what the web UI sends. */
data class RequestOptions(
    val webSearch: Boolean = false,
    val toolIds: List<String> = emptyList(),
    /** Uploaded documents (Open WebUI file items) the model can read. */
    val files: List<JSONObject> = emptyList(),
    /** The chat's settings; "system" becomes a system message, the rest go in "params". */
    val params: JSONObject = JSONObject(),
)

/**
 * Talks to Open WebUI:
 *   GET  {base}/api/models                  – models
 *   POST {base}/api/chat/completions        – chat, streamed as Server-Sent Events
 *   GET  {base}/api/v1/chats/?page=N        – your saved chats, newest first
 *   GET  {base}/api/v1/chats/pinned         – pinned chats
 *   GET  {base}/api/v1/chats/search?text=   – search titles and messages
 *   GET  {base}/api/v1/chats/folder/{id}/list – chats in a folder
 *   POST {base}/api/v1/chats/{id}/pin       – pin / unpin
 *   POST {base}/api/v1/chats/{id}/folder    – move to a folder
 *   DELETE {base}/api/v1/chats/{id}         – delete
 *   GET  {base}/api/v1/chats/{id}           – one chat with its messages
 *   POST {base}/api/v1/chats/new            – save a new chat
 *   POST {base}/api/v1/chats/{id}           – save changes to a chat
 *   GET  {base}/api/v1/folders/             – folders
 *   GET  {base}/api/v1/tools/               – tools you can use
 *   GET  {base}/api/v1/knowledge/           – knowledge bases you can use
 *   GET  {base}/api/v1/functions/(list)     – Functions (the full list and switches are admin-only)
 *   POST {base}/api/v1/functions/id/{id}/toggle(/global) – turn a Function on/off, or make it global
 *   POST {base}/api/v1/files/               – upload a document
 *   POST {base}/api/v1/system_model/{title,follow_up}/completions – titles and follow-ups
 *        (older servers: /api/v1/tasks/…)
 * Authenticated with an API key from Open WebUI → Settings → Account → API Keys.
 */
class OpenWebUiClient(baseUrl: String, private val apiKey: String) {

    private val base = normalizeUrl(baseUrl)

    // ---------- Chat list ----------

    /** Saved chats, newest first, without pinned ones ([listPinnedChats]). */
    suspend fun listChats(page: Int, includeFolders: Boolean): List<ChatSummary> = withContext(Dispatchers.IO) {
        parseChatList(execute(authed("/api/v1/chats/?page=$page&include_folders=$includeFolders").get().build()))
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

    suspend fun listFolders(): List<FolderInfo> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/folders/").get().build())
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                FolderInfo(o.str("id") ?: return@mapNotNull null, o.str("name") ?: "Folder", o.str("parent_id"))
            }
        }
    }

    suspend fun listFolderChats(folderId: String, page: Int): List<ChatSummary> = withContext(Dispatchers.IO) {
        parseChatList(execute(authed("/api/v1/chats/folder/$folderId/list?page=$page").get().build()))
    }

    suspend fun moveChatToFolder(id: String, folderId: String?) {
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("folder_id", folderId ?: JSONObject.NULL).toString()
            execute(authed("/api/v1/chats/$id/folder").post(body.toRequestBody(JSON)).build())
        }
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

    // ---------- One chat ----------

    /** The chat as raw JSON (also what the offline cache stores). Parse with [parseChat]. */
    suspend fun getChatJson(id: String): String = withContext(Dispatchers.IO) {
        execute(authed("/api/v1/chats/$id").get().build())
    }

    suspend fun getChat(id: String): RemoteChat {
        val body = getChatJson(id)
        return parse { parseChat(body, id) }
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

    // ---------- Tools and files ----------

    suspend fun listTools(): List<ToolInfo> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/tools/").get().build())
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val id = o.str("id") ?: return@mapNotNull null
                ToolInfo(id, o.str("name") ?: id, o.optJSONObject("meta")?.str("description").orEmpty())
            }.sortedBy { it.name.lowercase() }
        }
    }

    /**
     * Open WebUI Functions. Returns the list and whether you can change them: the admin list
     * is tried first; other users get the read-only list.
     */
    suspend fun listFunctions(): Pair<List<FunctionInfo>, Boolean> = withContext(Dispatchers.IO) {
        val (body, admin) = try {
            execute(authed("/api/v1/functions/list").get().build()) to true
        } catch (e: HttpException) {
            if (e.code == 401 || e.code == 403) execute(authed("/api/v1/functions/").get().build()) to false else throw e
        }
        val list = parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::parseFunction) }
        }
        list to admin
    }

    /** Turns a Function on or off (it toggles). Returns its new state. */
    suspend fun toggleFunction(id: String): FunctionInfo? = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/functions/id/$id/toggle").post("{}".toRequestBody(JSON)).build())
        parse { if (body.trim() == "null") null else parseFunction(JSONObject(body)) }
    }

    /** Makes a filter or action apply to every model, or not (it toggles). Returns its new state. */
    suspend fun toggleFunctionGlobal(id: String): FunctionInfo? = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/functions/id/$id/toggle/global").post("{}".toRequestBody(JSON)).build())
        parse { if (body.trim() == "null") null else parseFunction(JSONObject(body)) }
    }

    private fun parseFunction(o: JSONObject): FunctionInfo? {
        val id = o.str("id") ?: return null
        return FunctionInfo(
            id = id,
            name = o.str("name") ?: id,
            type = o.str("type") ?: "function",
            description = o.optJSONObject("meta")?.str("description").orEmpty(),
            isActive = o.optBoolean("is_active", false),
            isGlobal = o.optBoolean("is_global", false),
        )
    }

    suspend fun listKnowledge(): List<KnowledgeInfo> = withContext(Dispatchers.IO) {
        val out = ArrayList<KnowledgeInfo>()
        var page = 1
        while (page <= 10) {
            val body = execute(authed("/api/v1/knowledge/?page=$page").get().build()).trim()
            val (items, paged) = parse {
                // Newer servers: {"items": [...], "total": n}; older ones: a plain list.
                if (body.startsWith("[")) JSONArray(body) to false
                else JSONObject(body).let { (it.optJSONArray("items") ?: JSONArray()) to true }
            }
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                val id = o.str("id") ?: continue
                if (out.none { it.id == id }) out += KnowledgeInfo(id, o.str("name") ?: "Knowledge", o.str("description").orEmpty(), o)
            }
            if (!paged || items.length() == 0) break
            page++
        }
        out.sortedBy { it.name.lowercase() }
    }

    /**
     * Uploads a document; Open WebUI extracts its text so the model can read it.
     * Returns the file item to attach to a message, in the same shape as the web UI.
     */
    suspend fun uploadFile(name: String, mimeType: String, bytes: ByteArray): JSONObject = withContext(Dispatchers.IO) {
        val form = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", name, bytes.toRequestBody(mimeType.toMediaTypeOrNull()))
            .build()
        // process_in_background=false: return once the text is extracted, so it's ready to use.
        val body = execute(authed("/api/v1/files/?process=true&process_in_background=false").post(form).build())
        parse {
            val file = JSONObject(body)
            val id = file.str("id") ?: throw IOException("Upload failed")
            val meta = file.optJSONObject("meta")
            JSONObject()
                .put("type", "file")
                .put("file", file)
                .put("id", id)
                .put("url", id)
                .put("name", name)
                .put("collection_name", meta?.str("collection_name") ?: file.str("collection_name") ?: "")
                .put("status", "uploaded")
                .put("size", bytes.size)
                .put("content_type", meta?.str("content_type") ?: mimeType)
        }
    }

    /** Downloads an image stored on the server (images attached in the web UI). */
    suspend fun fetchImage(url: String): ByteArray = withContext(Dispatchers.IO) {
        val full = when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("/") -> base + url
            else -> "$base/api/v1/files/$url/content"
        }
        val builder = Request.Builder().url(full).get()
        if (full.startsWith(base)) builder.header("Authorization", "Bearer $apiKey")
        executeWithRetry(builder.build()).use { response ->
            if (!response.isSuccessful) throw IOException("Image ${response.code}")
            response.body?.bytes() ?: throw IOException("Empty image")
        }
    }

    // ---------- Titles and follow-ups ----------

    /** Asks Open WebUI to title a chat. Null if title generation is off or gives nothing usable. */
    suspend fun generateTitle(model: String, history: List<ChatMessage>, chatId: String?): String? =
        withContext(Dispatchers.IO) {
            val content = systemTask("title", model, history, chatId) ?: return@withContext null
            parseTitle(content)
        }

    /** Asks Open WebUI for suggested next questions. Empty if the feature is off. */
    suspend fun generateFollowUps(model: String, history: List<ChatMessage>, chatId: String?): List<String> =
        withContext(Dispatchers.IO) {
            val content = systemTask("follow_up", model, history, chatId) ?: return@withContext emptyList()
            val text = ChatHistory.clean(content)
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return@withContext emptyList()
            try {
                val array = JSONObject(text.substring(start, end + 1)).optJSONArray("follow_ups") ?: JSONArray()
                (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf { s -> s.isNotEmpty() } }.take(5)
            } catch (e: JSONException) {
                emptyList()
            }
        }

    /** Runs a server "task" (title, follow_up) and returns the model's raw answer. */
    private fun systemTask(task: String, model: String, history: List<ChatMessage>, chatId: String?): String? {
        val payload = JSONObject().put("model", model).put("messages", plainMessages(history))
        if (chatId != null) payload.put("chat_id", chatId)
        val body = payload.toString()
        for (path in listOf("/api/v1/system_model/$task/completions", "/api/v1/tasks/$task/completions")) {
            val request = authed(path).post(body.toRequestBody(JSON)).build()
            val (code, text) = executeWithRetry(request).use { it.code to it.body?.string().orEmpty() }
            if (code == 404 || code == 405) continue // endpoint not on this server version
            if (code !in 200..299) throw IOException(httpError(code, text))
            return try {
                JSONObject(text).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.str("content")
            } catch (e: JSONException) {
                null
            }
        }
        return null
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

    // ---------- Models and chat ----------

    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/models").get().build())
        parse {
            val trimmed = body.trim()
            val array = if (trimmed.startsWith("[")) JSONArray(trimmed)
            else JSONObject(trimmed).optJSONArray("data") ?: JSONArray()
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val id = o.getString("id")
                ModelInfo(id = id, name = o.optString("name").ifBlank { id })
            }.sortedBy { it.name.lowercase() }
        }
    }

    /** Emits the assistant's reply piece by piece as it streams in. Cancel the collector to stop. */
    fun streamChat(model: String, history: List<ChatMessage>, options: RequestOptions = RequestOptions()): Flow<StreamDelta> =
        callbackFlow {
            val messages = JSONArray()
            options.params.str("system")?.takeIf { it.isNotBlank() }?.let {
                messages.put(JSONObject().put("role", "system").put("content", it))
            }
            history.forEach { m ->
                // Images attached in this app are data: URLs and go to the model as image parts.
                val images = if (m.role == Role.USER) m.images.filter { it.startsWith("data:image") } else emptyList()
                if (images.isNotEmpty()) {
                    val parts = JSONArray().put(JSONObject().put("type", "text").put("text", m.content))
                    images.forEach { url ->
                        parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
                    }
                    messages.put(JSONObject().put("role", "user").put("content", parts))
                } else if (m.content.isNotBlank()) {
                    messages.put(JSONObject().put("role", m.role.apiName).put("content", m.content))
                }
            }
            val payload = JSONObject()
                .put("model", model)
                .put("stream", true)
                .put("messages", messages)
            val params = JSONObject(options.params.toString()).apply { remove("system") }
            if (params.length() > 0) payload.put("params", params)
            if (options.webSearch) payload.put("features", JSONObject().put("web_search", true))
            if (options.toolIds.isNotEmpty()) payload.put("tool_ids", JSONArray(options.toolIds))
            if (options.files.isNotEmpty()) payload.put("files", JSONArray(options.files))

            val request = authed("/api/chat/completions")
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody(JSON))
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
                            val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                            val text = message?.str("content").orEmpty()
                            val reasoning = message?.let { reasoningOf(it) }.orEmpty()
                            if (text.isNotEmpty() || reasoning.isNotEmpty()) send(StreamDelta(text, reasoning))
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
                                val piece = delta.str("content").orEmpty()
                                val reasoning = reasoningOf(delta)
                                if (piece.isNotEmpty() || reasoning.isNotEmpty()) send(StreamDelta(piece, reasoning))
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

    // ---------- Plumbing ----------

    /** Reasoning arrives in different fields depending on the model provider. */
    private fun reasoningOf(o: JSONObject): String =
        o.str("reasoning_content") ?: o.str("reasoning") ?: o.str("thinking") ?: ""

    private fun plainMessages(history: List<ChatMessage>): JSONArray {
        val messages = JSONArray()
        history.filter { it.content.isNotBlank() }.forEach {
            messages.put(JSONObject().put("role", it.role.apiName).put("content", it.content))
        }
        return messages
    }

    private fun execute(request: Request): String =
        executeWithRetry(request).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw HttpException(response.code, httpError(response.code, body))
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
            .writeTimeout(2, TimeUnit.MINUTES) // uploads
            .build()

        fun normalizeUrl(raw: String): String {
            var url = raw.trim()
            if (url.isEmpty()) return url
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
                url = "http://$url"
            }
            return url.trimEnd('/')
        }

        private inline fun <T> parse(block: () -> T): T = try {
            block()
        } catch (e: JSONException) {
            throw IOException("Unexpected response from server. Is this your Open WebUI address?")
        }

        /** Reads a chat in Open WebUI's format (from the server or the offline cache). */
        fun parseChat(body: String, fallbackId: String): RemoteChat {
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
            return RemoteChat(
                id = root.str("id") ?: fallbackId,
                title = root.str("title") ?: chat.str("title") ?: "New Chat",
                messages = map,
                currentId = currentId,
                model = model?.takeIf { it.isNotBlank() },
                params = chat.optJSONObject("params") ?: JSONObject(),
                folderId = root.str("folder_id"),
            )
        }
    }
}
