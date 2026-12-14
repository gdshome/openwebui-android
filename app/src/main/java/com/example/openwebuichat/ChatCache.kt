package com.example.openwebuichat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Offline copy of the chat list and recently opened chats, in the app's private storage.
 * Chats open instantly from here and can be read without a connection; the server copy
 * replaces it as soon as it arrives.
 */
class ChatCache(context: Context, serverId: String) {
    // One folder per saved server, so their chats never mix.
    private val dir = File(File(context.filesDir, "chat_cache"), serverId.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "none" })
        .apply { mkdirs() }
    private val listFile = File(dir, "list.json")

    data class Lists(val pinned: List<ChatSummary>, val recent: List<ChatSummary>, val folders: List<FolderInfo>)

    fun saveLists(pinned: List<ChatSummary>, recent: List<ChatSummary>, folders: List<FolderInfo>) = safely {
        val json = JSONObject()
            .put("pinned", summaries(pinned))
            .put("recent", summaries(recent))
            .put("folders", JSONArray().apply {
                folders.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("parent_id", it.parentId ?: JSONObject.NULL)) }
            })
        write(listFile, json.toString())
    }

    fun loadLists(): Lists? = safely {
        if (!listFile.exists()) return@safely null
        val json = JSONObject(listFile.readText())
        val folders = json.optJSONArray("folders")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { FolderInfo(it.getString("id"), it.optString("name"), it.str("parent_id")) }
            }
        }.orEmpty()
        Lists(readSummaries(json.optJSONArray("pinned")), readSummaries(json.optJSONArray("recent")), folders)
    }

    /** Stores a chat exactly as the server sent it. */
    fun saveChatJson(id: String, body: String) = safely {
        write(chatFile(id), body)
        prune()
    }

    /** Stores the app's own copy after a change, in the server's format. */
    fun saveChat(id: String, title: String, map: JSONObject, currentId: String?, model: String, params: JSONObject, folderId: String?) =
        safely {
            val root = JSONObject()
                .put("id", id)
                .put("title", title)
                .put("folder_id", folderId ?: JSONObject.NULL)
                .put("chat", ChatHistory.payload(title, model, map, currentId, params))
            write(chatFile(id), root.toString())
            prune()
        }

    fun loadChat(id: String): RemoteChat? = safely {
        val file = chatFile(id)
        if (!file.exists()) return@safely null
        OpenWebUiClient.parseChat(file.readText(), id)
    }

    fun removeChat(id: String) {
        chatFile(id).delete()
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun chatFile(id: String) = File(dir, "chat_" + id.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    /** Keeps the most recently used chats only. */
    private fun prune() {
        val chats = dir.listFiles { f -> f.name.startsWith("chat_") }?.sortedByDescending { it.lastModified() } ?: return
        chats.drop(MAX_CHATS).forEach { it.delete() }
    }

    /** Writes via a temporary file so a crash never leaves half a file. */
    private fun write(file: File, text: String) {
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun summaries(list: List<ChatSummary>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("updated_at", it.updatedAt)) }
    }

    private fun readSummaries(a: JSONArray?): List<ChatSummary> = a?.let {
        (0 until it.length()).mapNotNull { i ->
            it.optJSONObject(i)?.let { o -> ChatSummary(o.getString("id"), o.optString("title"), o.optLong("updated_at")) }
        }
    }.orEmpty()

    /** The cache is a convenience: any problem just means no cached copy. */
    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val MAX_CHATS = 40
    }
}
