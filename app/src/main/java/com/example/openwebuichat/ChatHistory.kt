package com.example.openwebuichat

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Helpers for Open WebUI's stored chat format.
 *
 * Open WebUI keeps every chat as a tree of messages (so edits/regenerations can branch):
 *   chat.history.messages = { "<id>": { id, parentId, childrenIds, role, content, ... }, ... }
 *   chat.history.currentId = id of the last message on the branch being shown
 * plus chat.messages, a flat copy of that branch. This app shows and extends the
 * current branch, and leaves any other branches untouched.
 */
object ChatHistory {

    fun newId(): String = UUID.randomUUID().toString()

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    fun userMessage(id: String, parentId: String?, content: String, model: String, files: JSONArray? = null): JSONObject =
        JSONObject()
            .put("id", id)
            .put("parentId", parentId ?: JSONObject.NULL)
            .put("childrenIds", JSONArray())
            .put("role", "user")
            .put("content", content)
            .put("timestamp", nowSeconds())
            .put("models", JSONArray().put(model))
            .apply { if (files != null && files.length() > 0) put("files", files) }

    /** Image attachment in the web UI's format. */
    fun imageFile(dataUrl: String): JSONObject = JSONObject().put("type", "image").put("url", dataUrl)

    private fun isImage(file: JSONObject): Boolean =
        file.str("type") == "image" || file.str("content_type")?.startsWith("image/") == true

    /** Uploaded documents attached anywhere on this branch, so the model keeps seeing them. */
    fun documents(map: JSONObject, currentId: String?): List<JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        for (message in path(map, currentId)) {
            val files = message.optJSONArray("files") ?: continue
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                if (isImage(f)) continue
                val key = f.str("id") ?: f.str("url") ?: continue
                out[key] = f
            }
        }
        return out.values.toList()
    }

    fun assistantMessage(id: String, parentId: String, content: String, model: String, modelName: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("parentId", parentId)
            .put("childrenIds", JSONArray())
            .put("role", "assistant")
            .put("content", content)
            .put("model", model)
            .put("modelName", modelName)
            .put("modelIdx", 0)
            .put("done", true)
            .put("timestamp", nowSeconds())

    /** Adds [message] to the tree and links it from its parent. */
    fun attach(map: JSONObject, message: JSONObject) {
        val id = message.getString("id")
        message.str("parentId")?.let { parentId ->
            map.optJSONObject(parentId)?.let { parent ->
                val children = parent.optJSONArray("childrenIds") ?: JSONArray().also { parent.put("childrenIds", it) }
                children.put(id)
            }
        }
        map.put(id, message)
    }

    /** The branch ending at [currentId], oldest message first. */
    fun path(map: JSONObject, currentId: String?): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        var id = currentId
        while (id != null && seen.add(id)) {
            val message = map.optJSONObject(id) ?: break
            out += message
            id = message.str("parentId")
        }
        return out.asReversed()
    }

    /** Ids of the alternative versions of [id] (itself included), oldest first. */
    fun siblings(map: JSONObject, id: String): List<String> {
        val message = map.optJSONObject(id) ?: return listOf(id)
        val parentId = message.str("parentId")
        val ids = if (parentId != null) {
            val children = map.optJSONObject(parentId)?.optJSONArray("childrenIds") ?: return listOf(id)
            (0 until children.length()).mapNotNull { i -> children.optString(i).takeIf { it.isNotEmpty() && map.has(it) } }.distinct()
        } else {
            map.keys().asSequence()
                .filter { key -> map.optJSONObject(key)?.str("parentId") == null }
                .sortedBy { key -> map.optJSONObject(key)?.optLong("timestamp", 0L) ?: 0L }
                .toList()
        }
        return ids.ifEmpty { listOf(id) }
    }

    /** Follows the newest reply down from [id] to the end of that branch. */
    fun deepestLeaf(map: JSONObject, id: String): String {
        var current = id
        val seen = HashSet<String>()
        while (seen.add(current)) {
            val children = map.optJSONObject(current)?.optJSONArray("childrenIds") ?: break
            var next: String? = null
            for (i in children.length() - 1 downTo 0) {
                val child = children.optString(i)
                if (child.isNotEmpty() && map.has(child)) { next = child; break }
            }
            current = next ?: break
        }
        return current
    }

    /** Fallback when a chat has no valid currentId: the newest message. */
    fun latestId(map: JSONObject): String? {
        var best: String? = null
        var bestTime = Long.MIN_VALUE
        for (key in map.keys()) {
            val t = map.optJSONObject(key)?.optLong("timestamp", 0L) ?: continue
            if (t >= bestTime) { bestTime = t; best = key }
        }
        return best
    }

    /** Builds a tree from an old-style flat message list. Returns (messages map, currentId). */
    fun fromList(list: JSONArray): Pair<JSONObject, String?> {
        val map = JSONObject()
        var parent: String? = null
        for (i in 0 until list.length()) {
            val m = list.optJSONObject(i) ?: continue
            val id = m.str("id") ?: newId()
            m.put("id", id).put("parentId", parent ?: JSONObject.NULL).put("childrenIds", JSONArray())
            attach(map, m)
            parent = id
        }
        return map to parent
    }

    fun toChatMessage(json: JSONObject, siblingIndex: Int = 0, siblingCount: Int = 1): ChatMessage? {
        val role = when (json.str("role")) {
            "user" -> Role.USER
            "assistant" -> Role.ASSISTANT
            else -> return null
        }
        val raw = json.opt("content") as? String ?: ""
        val images = ArrayList<String>()
        val fileNames = ArrayList<String>()
        json.optJSONArray("files")?.let { files ->
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                if (isImage(f)) {
                    (f.str("url") ?: f.str("id"))?.let { images += it }
                } else {
                    (f.str("name") ?: f.optJSONObject("file")?.str("filename"))?.let { fileNames += it }
                }
            }
        }
        val followUps = json.optJSONArray("followUps")?.let { a ->
            (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
        }.orEmpty()
        return ChatMessage(
            id = json.str("id") ?: newId(),
            role = role,
            content = clean(raw),
            siblingIndex = siblingIndex,
            siblingCount = siblingCount,
            modelName = if (role == Role.ASSISTANT) json.str("modelName") ?: json.str("model") else null,
            images = images,
            fileNames = fileNames,
            followUps = followUps,
        )
    }

    /** The branch ending at [currentId] as on-screen messages, with version counts. */
    fun visibleMessages(map: JSONObject, currentId: String?): List<ChatMessage> =
        path(map, currentId).mapNotNull { json ->
            val id = json.str("id") ?: return@mapNotNull toChatMessage(json)
            val siblings = siblings(map, id)
            toChatMessage(json, siblings.indexOf(id).coerceAtLeast(0), siblings.size)
        }

    private val hiddenBlocks = Regex("<details\\b[^>]*>[\\s\\S]*?</details>|<think>[\\s\\S]*?</think>")

    /** Removes collapsible blocks (model "thinking", tool calls) that the web UI hides by default. */
    fun clean(content: String): String = content.replace(hiddenBlocks, "").trim()

    /** The `chat` object sent to /api/v1/chats/new and /api/v1/chats/{id}. */
    fun payload(title: String?, model: String, map: JSONObject, currentId: String?, params: JSONObject? = null): JSONObject {
        val chat = JSONObject()
            .put("models", JSONArray().put(model))
            .put("history", JSONObject().put("messages", map).put("currentId", currentId ?: JSONObject.NULL))
            .put("messages", JSONArray(path(map, currentId)))
        if (params != null) chat.put("params", params)
        if (title != null) {
            chat.put("title", title).put("tags", JSONArray()).put("timestamp", System.currentTimeMillis())
        }
        return chat
    }
}

/** Like optString, but null for missing, JSON null, or empty values. */
fun JSONObject.str(key: String): String? =
    if (isNull(key)) null else (opt(key) as? String)?.takeIf { it.isNotEmpty() }
