package com.example.openwebuichat

import org.json.JSONArray
import org.json.JSONObject

/**
 * Chat backup files: a JSON array of chats, the same as the web UI's Settings → Data controls →
 * Export chats. A one-chat backup is simply an array with one chat in it.
 */
object ChatBackup {

    /**
     * Reads a backup file into the server's import format. Accepts an array of chats, a single
     * chat, or one chat per line. Folder ids are kept only if that folder exists on this server.
     */
    fun parse(text: String, knownFolders: Set<String>): List<JSONObject> {
        val t = text.trim().removePrefix("\uFEFF")
        val items: List<JSONObject> = when {
            t.startsWith("[") -> JSONArray(t).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            t.startsWith("{") && !t.contains("}\n{") -> listOf(JSONObject(t))
            else -> t.lines().map { it.trim() }.filter { it.startsWith("{") }.map { JSONObject(it) }
        }
        return items.mapNotNull { importForm(it, knownFolders) }
    }

    /** One chat in the import format, like the web UI builds it. Null if it isn't a chat. */
    fun importForm(c: JSONObject, knownFolders: Set<String>): JSONObject? {
        fun time(key: String, from: JSONObject): Any = (from.opt(key) as? Number)?.toLong() ?: JSONObject.NULL
        val inner = c.optJSONObject("chat")
        return when {
            inner != null -> JSONObject()
                .put("chat", inner)
                .put("meta", c.optJSONObject("meta") ?: JSONObject())
                .put("pinned", c.optBoolean("pinned", false))
                .put("archived", c.optBoolean("archived", false))
                .put("folder_id", c.str("folder_id")?.takeIf { it in knownFolders } ?: JSONObject.NULL)
                .put("created_at", time("created_at", c))
                .put("updated_at", time("updated_at", c))
            // Older backups held just the chat itself.
            c.has("history") || c.has("messages") -> JSONObject()
                .put("chat", c)
                .put("meta", JSONObject())
                .put("pinned", false)
                .put("folder_id", JSONObject.NULL)
                .put("created_at", time("created_at", c))
                .put("updated_at", time("updated_at", c))
            else -> null
        }
    }

    /** A file name for one chat's backup, from its title. */
    fun fileName(title: String): String {
        val clean = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().replace(Regex("\\s+"), " ").take(60)
        return "chat - ${clean.ifEmpty { "untitled" }}.json"
    }
}
