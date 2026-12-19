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

/**
 * A model. [vision] is false only when the model is marked as unable to see images
 * (Open WebUI treats "not set" as able). The other flags are true when explicitly enabled.
 */
data class ModelInfo(
    val id: String,
    val name: String,
    val vision: Boolean = true,
    val visionMarked: Boolean = false,
    val webSearch: Boolean = false,
    val tools: Boolean = false,
)

/** A saved prompt from your Open WebUI workspace, used by typing /command. */
data class PromptInfo(val command: String, val name: String, val content: String)

/** A user account on the server (admin view). Roles: "admin", "user", or "pending" (awaiting approval). */
data class UserInfo(
    val id: String,
    val name: String,
    val email: String,
    val role: String,
    val lastActiveAt: Long,
    val profileImageUrl: String,
)

/** Messages per model, or per user with tokens, over a time range (admin view). */
data class UsageRow(val id: String, val name: String, val detail: String, val count: Int, val tokens: Long)

/** The kinds of item in Open WebUI's Workspace (plus admin Functions), for import and export. */
enum class WorkspaceKind(val label: String, val fileName: String) {
    MODELS("Models", "models"),
    KNOWLEDGE("Knowledge", "knowledge"),
    PROMPTS("Prompts", "prompts"),
    TOOLS("Tools", "tools"),
    FUNCTIONS("Functions", "functions"),
}

/** An item in the Workspace: a custom model, knowledge base, prompt or tool. */
data class WorkspaceItem(
    val id: String,
    val name: String,
    val subtitle: String,
    val description: String,
    /** For models and functions: whether it's turned on (null = no switch). */
    val active: Boolean? = null,
    /** For filter and action functions: whether it applies to every model (null = not applicable). */
    val global: Boolean? = null,
    /** The item as the server sent it. */
    val raw: JSONObject,
)

/** One of the memories Open WebUI keeps about you. */
data class MemoryInfo(val id: String, val content: String, val updatedAt: Long)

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
    /** Filters only: users can switch it on and off in the chat (shown under ＋). */
    val toggleable: Boolean = false,
)

/** An HTTP error with its status code, so callers can tell e.g. "not an admin" (403) apart. */
class HttpException(val code: Int, message: String) : IOException(message)

data class KnowledgeInfo(val id: String, val name: String, val description: String, val raw: JSONObject)

/** A piece of a streamed reply: answer text and/or the model's reasoning ("thinking"). */
/** A piece of a streamed reply. [sources] are the documents or web pages it draws on, sent once. */
data class StreamDelta(
    val text: String = "",
    val reasoning: String = "",
    val sources: JSONArray? = null,
    /** Token counts and timings, usually sent with the last piece. */
    val usage: JSONObject? = null,
)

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
    /** Your rating of a reply: 1 (👍), -1 (👎) or null. */
    val rating: Int? = null,
    /** The model that wrote a reply. */
    val modelId: String? = null,
    /** In a model comparison: every model's reply to the same message, in order. */
    val compare: List<ChatMessage> = emptyList(),
    /** The model's reasoning, shown collapsed as "Thought for N seconds" (replies only). */
    val thinking: String? = null,
    /** How long it thought; null while still thinking. */
    val thinkingSeconds: Int? = null,
    /** Documents and web pages the reply used (web search, knowledge bases, files). */
    val sources: List<Citation> = emptyList(),
    /** Token counts and timings, for the reply's info button. */
    val stats: ReplyStats? = null,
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
 *   POST {base}/api/v1/images/generations   – create images (needs image generation on the server)
 *   POST {base}/api/v1/folders/ , /{id}/update , DELETE /{id} – create, rename, delete folders
 *   GET/POST {base}/api/v1/users/user/settings(/update) – your settings (pinned models)
 *   GET  {base}/api/v1/users/ , POST /{id}/update , DELETE /{id} – users (admin)
 *   GET  {base}/api/v1/analytics/models , /users – usage (admin, newer servers)
 *   Workspace: /api/v1/models/(list|export|import|model/toggle|model/delete), /api/v1/prompts/(create|id/{id}/delete),
 *              /api/v1/tools/(export|create|id/{id}/delete), /api/v1/knowledge/(create|{id}/delete),
 *              /api/v1/functions/(export|create)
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
            toggleable = o.optJSONObject("meta")?.optBoolean("toggle", false) == true,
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

    // ---------- Prompts, memories, sharing, archive, feedback ----------

    suspend fun listPrompts(): List<PromptInfo> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/prompts/").get().build())
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                if (!o.optBoolean("is_active", true)) return@mapNotNull null
                val command = (o.str("command") ?: return@mapNotNull null).removePrefix("/")
                PromptInfo(command, o.str("name") ?: o.str("title") ?: command, o.str("content").orEmpty())
            }.sortedBy { it.command.lowercase() }
        }
    }

    suspend fun listMemories(): List<MemoryInfo> = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/memories/").get().build())
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                MemoryInfo(o.str("id") ?: return@mapNotNull null, o.str("content").orEmpty(), o.optLong("updated_at", o.optLong("created_at")))
            }.sortedByDescending { it.updatedAt }
        }
    }

    suspend fun addMemory(content: String) {
        withContext(Dispatchers.IO) {
            execute(authed("/api/v1/memories/add").post(JSONObject().put("content", content).toString().toRequestBody(JSON)).build())
        }
    }

    suspend fun updateMemory(id: String, content: String) {
        withContext(Dispatchers.IO) {
            execute(authed("/api/v1/memories/$id/update").post(JSONObject().put("content", content).toString().toRequestBody(JSON)).build())
        }
    }

    suspend fun deleteMemory(id: String) {
        withContext(Dispatchers.IO) { execute(authed("/api/v1/memories/$id").delete().build()) }
    }

    /** Creates (or returns) a share link that anyone signed in to your server can open. */
    suspend fun shareChat(id: String): String = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/$id/share").post("{}".toRequestBody(JSON)).build())
        val shareId = parse { JSONObject(body).str("share_id") } ?: throw IOException("Server didn't return a share link")
        "$base/s/$shareId"
    }

    /** Archives or un-archives a chat (it toggles). Returns whether it's now archived. */
    suspend fun toggleArchive(id: String): Boolean = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/chats/$id/archive").post("{}".toRequestBody(JSON)).build())
        parse { JSONObject(body).optBoolean("archived", false) }
    }

    suspend fun listArchivedChats(page: Int): List<ChatSummary> = withContext(Dispatchers.IO) {
        parseChatList(execute(authed("/api/v1/chats/archived?page=$page").get().build()))
    }

    /** Sends a 👍/👎 rating to Open WebUI's evaluations. Returns the feedback id (to update it later). */
    suspend fun sendFeedback(existingId: String?, feedback: JSONObject): String? = withContext(Dispatchers.IO) {
        val path = if (existingId != null) "/api/v1/evaluations/feedback/$existingId" else "/api/v1/evaluations/feedback"
        val body = execute(authed(path).post(feedback.toString().toRequestBody(JSON)).build())
        parse { JSONObject(body).str("id") }
    }

    // ---------- Folders ----------

    /** Creates a folder (inside [parentId], or at the top level). Returns its id. */
    suspend fun createFolder(name: String, parentId: String?): String? = withContext(Dispatchers.IO) {
        val body = JSONObject().put("name", name)
        if (parentId != null) body.put("parent_id", parentId)
        val result = execute(authed("/api/v1/folders/").post(body.toString().toRequestBody(JSON)).build())
        parse { JSONObject(result).str("id") }
    }

    suspend fun renameFolder(id: String, name: String) {
        withContext(Dispatchers.IO) {
            execute(authed("/api/v1/folders/$id/update").post(JSONObject().put("name", name).toString().toRequestBody(JSON)).build())
        }
    }

    /** Deletes a folder. With [deleteChats] false its chats are kept (moved out of the folder). */
    suspend fun deleteFolder(id: String, deleteChats: Boolean) {
        withContext(Dispatchers.IO) { execute(authed("/api/v1/folders/$id?delete_contents=$deleteChats").delete().build()) }
    }

    // ---------- Your settings (pinned models) ----------

    /** Your Open WebUI settings, as stored by the web UI (null if none yet). */
    suspend fun getUserSettings(): JSONObject = withContext(Dispatchers.IO) {
        val body = execute(authed("/api/v1/users/user/settings").get().build()).trim()
        if (body.isEmpty() || body == "null") JSONObject() else parse { JSONObject(body) }
    }

    /** Saves your settings. Send the whole object (read with [getUserSettings]) so nothing is lost. */
    suspend fun updateUserSettings(settings: JSONObject) {
        withContext(Dispatchers.IO) {
            execute(authed("/api/v1/users/user/settings/update").post(settings.toString().toRequestBody(JSON)).build())
        }
    }

    // ---------- Admin: users and usage ----------

    /** One page of users, or null if you're not an admin. */
    suspend fun listUsers(page: Int, query: String?): Pair<List<UserInfo>, Int>? = withContext(Dispatchers.IO) {
        val url = (base + "/api/v1/users/").toHttpUrl().newBuilder().addQueryParameter("page", "$page")
            .apply { if (!query.isNullOrBlank()) addQueryParameter("query", query) }.build()
        val body = try {
            execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build()).trim()
        } catch (e: HttpException) {
            if (e.code == 401 || e.code == 403) return@withContext null else throw e
        }
        parse {
            // Newer servers: {"users": [...], "total": n}; older ones: a plain list.
            val (array, total) = if (body.startsWith("[")) JSONArray(body).let { it to it.length() }
            else JSONObject(body).let { (it.optJSONArray("users") ?: JSONArray()) to it.optInt("total", 0) }
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { o ->
                UserInfo(
                    id = o.str("id") ?: return@mapNotNull null,
                    name = o.str("name") ?: "",
                    email = o.str("email") ?: "",
                    role = o.str("role") ?: "user",
                    lastActiveAt = o.optLong("last_active_at", 0L),
                    profileImageUrl = o.str("profile_image_url") ?: "",
                )
            } to total
        }
    }

    /** Changes a user's role ("admin", "user" or "pending"). Name and email are sent unchanged. */
    suspend fun setUserRole(u: UserInfo, role: String) {
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("role", role).put("name", u.name).put("email", u.email)
                .put("profile_image_url", u.profileImageUrl.ifEmpty { "/user.png" })
            execute(authed("/api/v1/users/${u.id}/update").post(body.toString().toRequestBody(JSON)).build())
        }
    }

    suspend fun deleteUser(id: String) {
        withContext(Dispatchers.IO) { execute(authed("/api/v1/users/$id").delete().build()) }
    }

    /** Messages per model, and per user with tokens, since [since] (epoch seconds; null = all time). */
    suspend fun usage(since: Long?): Pair<List<UsageRow>, List<UsageRow>> = withContext(Dispatchers.IO) {
        val q = if (since != null) "?start_date=$since" else ""
        val models = try {
            execute(authed("/api/v1/analytics/models$q").get().build())
        } catch (e: HttpException) {
            if (e.code == 404) throw IOException("Usage statistics need a newer version of Open WebUI.") else throw e
        }
        val users = execute(authed("/api/v1/analytics/users$q").get().build())
        parse {
            val m = JSONObject(models).optJSONArray("models") ?: JSONArray()
            val u = JSONObject(users).optJSONArray("users") ?: JSONArray()
            (0 until m.length()).mapNotNull { m.optJSONObject(it) }.map { o ->
                val id = o.optString("model_id")
                UsageRow(id, o.str("name") ?: id, "${o.optInt("unique_users")} users · ${o.optInt("unique_chats")} chats", o.optInt("count"), 0)
            } to (0 until u.length()).mapNotNull { u.optJSONObject(it) }.map { o ->
                UsageRow(o.optString("user_id"), o.str("name") ?: o.optString("email"), o.optString("email"), o.optInt("count"), o.optLong("total_tokens"))
            }
        }
    }

    // ---------- Workspace ----------

    /** Lists the Workspace items of one kind. */
    suspend fun listWorkspace(kind: WorkspaceKind): List<WorkspaceItem> = withContext(Dispatchers.IO) {
        when (kind) {
            WorkspaceKind.MODELS -> workspaceModels().map { o ->
                val id = o.optString("id")
                WorkspaceItem(
                    id = id,
                    name = o.str("name") ?: id,
                    subtitle = o.str("base_model_id")?.let { "Based on $it" } ?: id,
                    description = o.optJSONObject("meta")?.str("description").orEmpty(),
                    active = o.optBoolean("is_active", true),
                    raw = o,
                )
            }
            WorkspaceKind.PROMPTS -> jsonList("/api/v1/prompts/").map { o ->
                val command = o.str("command").orEmpty().removePrefix("/")
                WorkspaceItem(
                    id = o.str("id") ?: command,
                    name = o.str("name") ?: o.str("title") ?: command,
                    subtitle = "/$command",
                    description = o.str("content").orEmpty().take(200),
                    raw = o,
                )
            }
            WorkspaceKind.TOOLS -> jsonList("/api/v1/tools/").map { o ->
                val id = o.optString("id")
                WorkspaceItem(id, o.str("name") ?: id, id, o.optJSONObject("meta")?.str("description").orEmpty(), raw = o)
            }
            WorkspaceKind.KNOWLEDGE -> listKnowledge().map { k ->
                WorkspaceItem(k.id, k.name, "", k.description, raw = k.raw)
            }
            WorkspaceKind.FUNCTIONS -> jsonList("/api/v1/functions/").map { o ->
                val id = o.optString("id")
                val type = o.str("type") ?: "function"
                WorkspaceItem(
                    id = id,
                    name = o.str("name") ?: id,
                    subtitle = type.replaceFirstChar { it.uppercase() },
                    description = o.optJSONObject("meta")?.str("description").orEmpty(),
                    active = o.optBoolean("is_active", false),
                    global = if (type == "filter" || type == "action") o.optBoolean("is_global", false) else null,
                    raw = o,
                )
            }
        }.sortedBy { it.name.lowercase() }
    }

    /** Custom models: the paged /list on newer servers, the plain list on older ones. */
    private fun workspaceModels(): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        try {
            var page = 1
            while (page <= 20) {
                val body = JSONObject(execute(authed("/api/v1/models/list?page=$page").get().build()))
                val items = body.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) items.optJSONObject(i)?.let { out += it }
                if (items.length() == 0 || out.size >= body.optInt("total", out.size)) break
                page++
            }
        } catch (e: HttpException) {
            if (e.code != 404 && e.code != 405 && e.code != 422) throw e
            return jsonList("/api/v1/models/")
        }
        return out
    }

    private fun jsonList(path: String): List<JSONObject> {
        val body = execute(authed(path).get().build()).trim()
        return parse {
            val array = if (body.startsWith("[")) JSONArray(body)
            else JSONObject(body).let { it.optJSONArray("items") ?: it.optJSONArray("data") ?: JSONArray() }
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        }
    }

    /** The JSON file the web UI's "Export" makes for this kind (a list of items). */
    suspend fun exportWorkspace(kind: WorkspaceKind, onlyId: String? = null): String = withContext(Dispatchers.IO) {
        val array: JSONArray = when (kind) {
            WorkspaceKind.MODELS -> JSONArray(execute(authed("/api/v1/models/export").get().build()))
            WorkspaceKind.TOOLS -> JSONArray(execute(authed("/api/v1/tools/export").get().build()))
            WorkspaceKind.FUNCTIONS -> JSONArray(execute(authed("/api/v1/functions/export").get().build()))
            WorkspaceKind.PROMPTS -> JSONArray(jsonList("/api/v1/prompts/"))
            WorkspaceKind.KNOWLEDGE -> JSONArray(listKnowledge().map { it.raw })
        }
        val chosen = if (onlyId == null) array else JSONArray().apply {
            for (i in 0 until array.length()) array.optJSONObject(i)?.let { o ->
                if (o.optString("id") == onlyId || o.optString("command").removePrefix("/") == onlyId) put(o)
            }
        }
        chosen.toString(2)
    }

    /**
     * Imports a file made by the web UI's (or this app's) Export. Returns (imported, failed).
     * Items that already exist are reported as failed by the server and left unchanged.
     */
    suspend fun importWorkspace(kind: WorkspaceKind, items: JSONArray): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val list = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
        if (kind == WorkspaceKind.MODELS) {
            // Newer servers import the whole list in one go.
            try {
                execute(authed("/api/v1/models/import").post(JSONObject().put("models", JSONArray(list)).toString().toRequestBody(JSON)).build())
                return@withContext list.size to 0
            } catch (e: HttpException) {
                if (e.code != 404 && e.code != 405) throw e
            }
        }
        var ok = 0
        var failed = 0
        for (item in list) {
            val (path, body) = when (kind) {
                WorkspaceKind.MODELS -> "/api/v1/models/create" to item
                WorkspaceKind.TOOLS -> "/api/v1/tools/create" to item
                WorkspaceKind.FUNCTIONS -> "/api/v1/functions/create" to item
                WorkspaceKind.PROMPTS -> "/api/v1/prompts/create" to JSONObject()
                    .put("command", item.optString("command").let { if (it.startsWith("/")) it else "/$it" })
                    .put("name", item.str("name") ?: item.str("title") ?: item.optString("command"))
                    .put("content", item.optString("content"))
                    .apply { item.optJSONArray("tags")?.let { put("tags", it) } }
                WorkspaceKind.KNOWLEDGE -> "/api/v1/knowledge/create" to JSONObject()
                    .put("name", item.optString("name")).put("description", item.optString("description"))
            }
            try {
                execute(authed(path).post(body.toString().toRequestBody(JSON)).build())
                ok++
            } catch (e: HttpException) {
                failed++
            }
        }
        ok to failed
    }

    suspend fun toggleWorkspaceModel(id: String) {
        withContext(Dispatchers.IO) {
            val url = (base + "/api/v1/models/model/toggle").toHttpUrl().newBuilder().addQueryParameter("id", id).build()
            execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").post("{}".toRequestBody(JSON)).build())
        }
    }

    suspend fun deleteWorkspace(kind: WorkspaceKind, item: WorkspaceItem) {
        withContext(Dispatchers.IO) {
            when (kind) {
                WorkspaceKind.MODELS -> try {
                    execute(authed("/api/v1/models/model/delete").post(JSONObject().put("id", item.id).toString().toRequestBody(JSON)).build())
                } catch (e: HttpException) {
                    if (e.code != 404 && e.code != 405) throw e
                    val url = (base + "/api/v1/models/model/delete").toHttpUrl().newBuilder().addQueryParameter("id", item.id).build()
                    execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").delete().build())
                }
                WorkspaceKind.PROMPTS -> try {
                    execute(authed("/api/v1/prompts/id/${item.id}/delete").delete().build())
                } catch (e: HttpException) {
                    if (e.code != 404 && e.code != 405) throw e
                    // Older servers identify prompts by their command.
                    execute(authed("/api/v1/prompts/command/${item.subtitle.removePrefix("/")}/delete").delete().build())
                }
                WorkspaceKind.TOOLS -> execute(authed("/api/v1/tools/id/${item.id}/delete").delete().build())
                WorkspaceKind.KNOWLEDGE -> execute(authed("/api/v1/knowledge/${item.id}/delete").delete().build())
                WorkspaceKind.FUNCTIONS -> execute(authed("/api/v1/functions/id/${item.id}/delete").delete().build())
            }
        }
    }

    // ---------- Workspace editing ----------

    /** The full item, for editing (models include their settings; tools their code). */
    suspend fun getWorkspaceItem(kind: WorkspaceKind, item: WorkspaceItem): JSONObject = withContext(Dispatchers.IO) {
        val body = when (kind) {
            WorkspaceKind.MODELS -> {
                val url = (base + "/api/v1/models/model").toHttpUrl().newBuilder().addQueryParameter("id", item.id).build()
                execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").get().build())
            }
            WorkspaceKind.PROMPTS -> try {
                execute(authed("/api/v1/prompts/id/${item.id}").get().build())
            } catch (e: HttpException) {
                if (e.code != 404 && e.code != 405 && e.code != 401) throw e
                execute(authed("/api/v1/prompts/command/${item.subtitle.removePrefix("/")}").get().build())
            }
            WorkspaceKind.TOOLS -> execute(authed("/api/v1/tools/id/${item.id}").get().build())
            WorkspaceKind.KNOWLEDGE -> execute(authed("/api/v1/knowledge/${item.id}").get().build())
            WorkspaceKind.FUNCTIONS -> execute(authed("/api/v1/functions/id/${item.id}").get().build())
        }
        parse { JSONObject(body) }
    }

    /** Creates ([isNew]) or updates a custom model. [model] is the full model object (ModelForm). */
    suspend fun saveModel(model: JSONObject, isNew: Boolean) {
        withContext(Dispatchers.IO) {
            val body = model.toString().toRequestBody(JSON)
            if (isNew) {
                execute(authed("/api/v1/models/create").post(body).build())
            } else {
                // The id goes in the body (newer servers) and the address (older ones).
                val url = (base + "/api/v1/models/model/update").toHttpUrl().newBuilder().addQueryParameter("id", model.optString("id")).build()
                execute(Request.Builder().url(url).header("Authorization", "Bearer $apiKey").post(body).build())
            }
        }
    }

    suspend fun savePrompt(id: String?, oldCommand: String?, command: String, name: String, content: String, tags: JSONArray?) {
        withContext(Dispatchers.IO) {
            val form = JSONObject()
                .put("command", if (command.startsWith("/")) command else "/$command")
                .put("name", name)
                .put("title", name) // older servers
                .put("content", content)
            if (tags != null) form.put("tags", tags)
            val body = form.toString().toRequestBody(JSON)
            when {
                id == null && oldCommand == null -> execute(authed("/api/v1/prompts/create").post(body).build())
                else -> try {
                    execute(authed("/api/v1/prompts/id/$id/update").post(body).build())
                } catch (e: HttpException) {
                    if (e.code != 404 && e.code != 405 && e.code != 401) throw e
                    execute(authed("/api/v1/prompts/command/${oldCommand.orEmpty().removePrefix("/")}/update").post(body).build())
                }
            }
        }
    }

    /** Creates ([isNew]) or updates a tool. The server checks the code and reports errors in it. */
    suspend fun saveTool(id: String, name: String, description: String, content: String, oldMeta: JSONObject?, isNew: Boolean) {
        withContext(Dispatchers.IO) {
            val meta = JSONObject((oldMeta ?: JSONObject()).toString()).put("description", description)
            if (!meta.has("manifest")) meta.put("manifest", JSONObject())
            val body = JSONObject().put("id", id).put("name", name).put("content", content).put("meta", meta).toString().toRequestBody(JSON)
            val path = if (isNew) "/api/v1/tools/create" else "/api/v1/tools/id/$id/update"
            execute(authed(path).post(body).build())
        }
    }

    /** Creates ([isNew]) or updates a Function (admin). The server checks the code. */
    suspend fun saveFunction(id: String, name: String, description: String, content: String, oldMeta: JSONObject?, isNew: Boolean) {
        withContext(Dispatchers.IO) {
            val meta = JSONObject((oldMeta ?: JSONObject()).toString()).put("description", description)
            if (!meta.has("manifest")) meta.put("manifest", JSONObject())
            val body = JSONObject().put("id", id).put("name", name).put("content", content).put("meta", meta).toString().toRequestBody(JSON)
            val path = if (isNew) "/api/v1/functions/create" else "/api/v1/functions/id/$id/update"
            execute(authed(path).post(body).build())
        }
    }

    suspend fun updateKnowledge(id: String, name: String, description: String) {
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("name", name).put("description", description)
            execute(authed("/api/v1/knowledge/$id/update").post(body.toString().toRequestBody(JSON)).build())
        }
    }

    /** The documents in a knowledge base: (file id, name, size in bytes). */
    suspend fun knowledgeFiles(id: String): List<Triple<String, String, Long>> = withContext(Dispatchers.IO) {
        val files: JSONArray = try {
            val out = JSONArray()
            var page = 1
            while (page <= 20) {
                val body = JSONObject(execute(authed("/api/v1/knowledge/$id/files?page=$page").get().build()))
                val items = body.optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) out.put(items.get(i))
                if (items.length() == 0 || out.length() >= body.optInt("total", out.length())) break
                page++
            }
            out
        } catch (e: HttpException) {
            if (e.code != 404 && e.code != 405) throw e
            JSONObject(execute(authed("/api/v1/knowledge/$id").get().build())).optJSONArray("files") ?: JSONArray()
        }
        (0 until files.length()).mapNotNull { files.optJSONObject(it) }.mapNotNull { f ->
            val fid = f.str("id") ?: return@mapNotNull null
            val meta = f.optJSONObject("meta")
            Triple(fid, meta?.str("name") ?: f.str("filename") ?: fid, meta?.optLong("size", 0L) ?: 0L)
        }
    }

    /** Uploads a document and adds it to a knowledge base. */
    suspend fun addKnowledgeFile(id: String, name: String, mimeType: String, bytes: ByteArray) {
        val item = uploadFile(name, mimeType, bytes)
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("file_id", item.getString("id")).toString().toRequestBody(JSON)
            execute(authed("/api/v1/knowledge/$id/file/add").post(body).build())
        }
    }

    suspend fun removeKnowledgeFile(id: String, fileId: String) {
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("file_id", fileId).toString().toRequestBody(JSON)
            execute(authed("/api/v1/knowledge/$id/file/remove").post(body).build())
        }
    }

    suspend fun createKnowledge(name: String, description: String) {
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("name", name).put("description", description)
            execute(authed("/api/v1/knowledge/create").post(body.toString().toRequestBody(JSON)).build())
        }
    }

    // ---------- Image generation ----------

    /**
     * Creates image(s) from a description, with the server's image settings (ComfyUI, DALL·E, …).
     * Returns them as image items for a message, like the web UI stores generated images.
     */
    suspend fun generateImages(prompt: String): List<JSONObject> = withContext(Dispatchers.IO) {
        val request = authed("/api/v1/images/generations")
            .post(JSONObject().put("prompt", prompt).toString().toRequestBody(JSON))
            .build()
        val body = try {
            execute(request)
        } catch (e: HttpException) {
            if (e.code == 403) throw IOException(
                "Image generation is turned off on your server, or not allowed for your account " +
                    "(Admin Panel → Settings → Images).",
            ) else throw e
        }
        parse {
            val array = JSONArray(body.trim())
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { o ->
                val url = o.str("url") ?: return@mapNotNull null
                JSONObject()
                    .put("type", "image")
                    .put("url", url)
                    .put("content_type", o.str("content_type") ?: "image/png")
                    .apply {
                        o.str("id")?.let { put("id", it) }
                        o.str("name")?.let { put("name", it) }
                    }
            }
        }.ifEmpty { throw IOException("The server didn't return an image.") }
    }

    // ---------- Function settings ("valves") ----------

    /**
     * A Function's settings: the JSON schema describing them, and the current values.
     * [user] = your own per-user settings; otherwise the admin settings for everyone.
     * Null when the Function has no settings of that kind.
     */
    suspend fun getValves(functionId: String, user: Boolean): Pair<JSONObject, JSONObject>? = withContext(Dispatchers.IO) {
        val prefix = "/api/v1/functions/id/$functionId/valves" + if (user) "/user" else ""
        val spec = execute(authed("$prefix/spec").get().build()).trim()
        if (spec.isEmpty() || spec == "null") return@withContext null
        val values = execute(authed(prefix).get().build()).trim()
        parse {
            JSONObject(spec) to if (values.isEmpty() || values == "null") JSONObject() else JSONObject(values)
        }
    }

    suspend fun updateValves(functionId: String, user: Boolean, values: JSONObject) {
        withContext(Dispatchers.IO) {
            val path = "/api/v1/functions/id/$functionId/valves" + (if (user) "/user" else "") + "/update"
            execute(authed(path).post(values.toString().toRequestBody(JSON)).build())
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
                val meta = o.optJSONObject("info")?.optJSONObject("meta")
                val caps = meta?.optJSONObject("capabilities")
                val toolIds = meta?.optJSONArray("toolIds")
                ModelInfo(
                    id = id,
                    name = o.optString("name").ifBlank { id },
                    vision = caps?.optBoolean("vision", true) ?: true,
                    visionMarked = caps?.has("vision") == true && caps.optBoolean("vision", false),
                    webSearch = caps?.optBoolean("web_search", false) ?: false,
                    tools = (toolIds?.length() ?: 0) > 0,
                )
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
                            json.optJSONArray("sources")?.let { send(StreamDelta(sources = it)) }
                            json.optJSONObject("usage")?.let { send(StreamDelta(usage = it)) }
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
                                // Open WebUI sends what web search / knowledge found before the answer.
                                json.optJSONArray("sources")?.let { send(StreamDelta(sources = it)) }
                                // Token counts arrive at the end, often in a piece with no text.
                                json.optJSONObject("usage")?.takeIf { it.length() > 0 }?.let { send(StreamDelta(usage = it)) }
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

    // ---------- Backup ----------

    /**
     * Writes every chat to [out] as a JSON array, in the same format as the web UI's
     * "Export chats" (so either can import the other's file). Returns how many chats.
     */
    suspend fun exportAllChats(out: java.io.OutputStream): Int = withContext(Dispatchers.IO) {
        val request = authed("/api/v1/chats/all").header("Accept", "application/x-ndjson").get().build()
        executeWithRetry(request).use { r ->
            if (!r.isSuccessful) throw HttpException(r.code, httpError(r.code, r.body?.string().orEmpty()))
            val source = r.body?.source() ?: throw IOException("Empty response")
            val writer = out.bufferedWriter()
            // Older servers send a JSON array; newer ones one chat per line.
            var first = ' '
            val peek = source.peek()
            while (!peek.exhausted()) {
                val c = (peek.readByte().toInt() and 0xFF).toChar()
                if (!c.isWhitespace()) { first = c; break }
            }
            if (first == '[') {
                val text = source.readUtf8()
                val count = parse { JSONArray(text).length() }
                writer.write(text)
                writer.flush()
                return@withContext count
            }
            var count = 0
            writer.write("[")
            while (true) {
                val line = source.readUtf8Line() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                if (!trimmed.startsWith("{")) continue
                if (count > 0) writer.write(",\n")
                writer.write(trimmed)
                count++
            }
            writer.write("]")
            writer.flush()
            count
        }
    }

    /** A saved chat as the server stores it (title, chat, folder, pinned, tags…), for backing up. */
    suspend fun chatRecord(id: String): JSONObject = parse { JSONObject(getChatJson(id)) }

    /** Imports chats in the web UI's import format. Returns how many were added. */
    suspend fun importChats(chats: List<JSONObject>): Int = withContext(Dispatchers.IO) {
        val body = JSONObject().put("chats", JSONArray(chats)).toString().toRequestBody(JSON)
        val reply = execute(authed("/api/v1/chats/import").post(body).build())
        parse { JSONArray(reply).length() }
    }

    // ---------- Speech ----------

    /**
     * Turns text into speech with the server's voice. Throws [HttpException] 404 when the server
     * has no speech engine set up (the web UI then uses the browser's voice).
     */
    suspend fun speech(text: String): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("input", text).toString().toRequestBody(JSON)
        val request = authed("/api/v1/audio/speech").post(body).build()
        executeWithRetry(request).use { r ->
            if (!r.isSuccessful) throw HttpException(r.code, httpError(r.code, r.body?.string().orEmpty()))
            val type = r.header("Content-Type").orEmpty()
            if (type.contains("json") || type.contains("html")) throw IOException("The server didn't send audio.")
            r.body?.bytes() ?: throw IOException("Empty response")
        }
    }

    /** Turns a recording into text with the server's speech-to-text. */
    suspend fun transcribe(file: java.io.File, mimeType: String): String = withContext(Dispatchers.IO) {
        val form = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.readBytes().toRequestBody(mimeType.toMediaTypeOrNull()))
            .build()
        val body = execute(authed("/api/v1/audio/transcriptions").post(form).build())
        parse { JSONObject(body).optString("text").trim() }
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
