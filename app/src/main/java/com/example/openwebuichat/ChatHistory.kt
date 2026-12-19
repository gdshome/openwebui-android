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

    fun userMessage(id: String, parentId: String?, content: String, models: List<String>, files: JSONArray? = null): JSONObject =
        JSONObject()
            .put("id", id)
            .put("parentId", parentId ?: JSONObject.NULL)
            .put("childrenIds", JSONArray())
            .put("role", "user")
            .put("content", content)
            .put("timestamp", nowSeconds())
            .put("models", JSONArray(models))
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

    fun assistantMessage(id: String, parentId: String, content: String, model: String, modelName: String, modelIdx: Int = 0): JSONObject =
        JSONObject()
            .put("id", id)
            .put("parentId", parentId)
            .put("childrenIds", JSONArray())
            .put("role", "assistant")
            .put("content", content)
            .put("model", model)
            .put("modelName", modelName)
            .put("modelIdx", modelIdx)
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

    /** One line of the branch map. */
    data class BranchRow(
        val id: String,
        val depth: Int,
        val isUser: Boolean,
        val preview: String,
        val onPath: Boolean,
        /** Set where a message has several versions: "Version 2 of 3". */
        val label: String?,
    )

    /**
     * The whole conversation as an outline: a straight run of messages stays at one level,
     * and only where there are several versions (edits, regenerations, comparisons) does it
     * indent, one level per version. [BranchRow.onPath] marks the branch being shown.
     */
    fun branchMap(map: JSONObject, currentId: String?): List<BranchRow> {
        val onPath = path(map, currentId).mapNotNull { it.str("id") }.toHashSet()
        val rows = ArrayList<BranchRow>()

        fun children(id: String): List<String> =
            map.optJSONObject(id)?.optJSONArray("childrenIds")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() && map.has(it) }.distinct()
            }.orEmpty()

        fun row(id: String, depth: Int, label: String?): BranchRow {
            val m = map.optJSONObject(id) ?: JSONObject()
            val isUser = m.str("role") == "user"
            val text = clean(m.opt("content") as? String ?: "").lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            val hasImage = m.optJSONArray("files")?.let { f -> (0 until f.length()).any { f.optJSONObject(it)?.str("type") == "image" } } == true
            val body = (text ?: if (hasImage) "🖼 Image" else "…").take(90)
            val who = if (isUser) "You" else (m.str("modelName") ?: m.str("model") ?: "Assistant")
            return BranchRow(id, depth, isUser, "$who: $body", id in onPath, label)
        }

        // Walks down a branch; long straight runs use a loop rather than recursion.
        fun visit(start: String, depth: Int, firstLabel: String?, seen: HashSet<String>) {
            var id = start
            var label = firstLabel
            while (seen.add(id)) {
                rows += row(id, depth, label)
                label = null
                val kids = children(id)
                when (kids.size) {
                    0 -> return
                    1 -> id = kids[0]
                    else -> {
                        kids.forEachIndexed { i, kid -> visit(kid, depth + 1, "Version ${i + 1} of ${kids.size}", seen) }
                        return
                    }
                }
            }
        }

        val roots = map.keys().asSequence()
            .filter { key -> map.optJSONObject(key)?.str("parentId").let { it == null || !map.has(it) } }
            .sortedBy { key -> map.optJSONObject(key)?.optLong("timestamp", 0L) ?: 0L }
            .toList()
        val seen = HashSet<String>()
        if (roots.size == 1) visit(roots[0], 0, null, seen)
        else roots.forEachIndexed { i, r -> visit(r, 1, "Version ${i + 1} of ${roots.size}", seen) }
        return rows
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
                    val name = f.str("name") ?: f.optJSONObject("file")?.str("filename") ?: continue
                    fileNames += if (f.str("type") == "collection") "📚  $name" else "📄  $name"
                }
            }
        }
        val thinking = if (role == Role.ASSISTANT) thinkingOf(json) else null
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
            thinking = thinking?.text,
            thinkingSeconds = thinking?.let { it.seconds ?: 0 },
            rating = json.optJSONObject("annotation")?.let { a ->
                if (a.has("rating") && !a.isNull("rating")) a.optInt("rating").takeIf { it != 0 } else null
            },
            modelId = if (role == Role.ASSISTANT) json.str("model") else null,
            sources = if (role == Role.ASSISTANT) Citations.of(json) else emptyList(),
            stats = if (role == Role.ASSISTANT) ReplyStats.of(json) else null,
        )
    }

    /** The branch ending at [currentId] as on-screen messages, with version counts. */
    fun visibleMessages(map: JSONObject, currentId: String?): List<ChatMessage> =
        path(map, currentId).mapNotNull { json ->
            val id = json.str("id") ?: return@mapNotNull toChatMessage(json)
            val siblings = siblings(map, id)
            val message = toChatMessage(json, siblings.indexOf(id).coerceAtLeast(0), siblings.size)
            // A reply to a message sent to several models: show all of their replies together.
            val parent = json.str("parentId")?.let { map.optJSONObject(it) }
            val compared = parent?.optJSONArray("models")?.length() ?: 0
            if (message != null && message.role == Role.ASSISTANT && compared > 1) {
                val all = siblings.mapNotNull { sid -> map.optJSONObject(sid) }
                    .sortedBy { it.optInt("modelIdx", 0) }
                    .mapNotNull { toChatMessage(it) }
                message.copy(compare = all)
            } else {
                message
            }
        }

    // Closed blocks, plus an unclosed <think> while a reply is still streaming.
    private val hiddenBlocks = Regex("<details\\b[^>]*>[\\s\\S]*?</details>|<think>[\\s\\S]*?</think>|<think>[\\s\\S]*$")
    private val reasoningDetails = Regex("<details\\b[^>]*type=\"reasoning\"[^>]*>([\\s\\S]*?)</details>")
    private val thinkTags = Regex("<think>([\\s\\S]*?)(?:</think>|$)")
    private val summaryTag = Regex("<summary>[\\s\\S]*?</summary>")
    private val durationAttr = Regex("duration=\"(\\d+(?:\\.\\d+)?)\"")

    data class Thinking(val text: String, val seconds: Int?)

    /**
     * The model's reasoning in a reply, from any of the forms Open WebUI uses: a
     * `<details type="reasoning">` block (older web UI, and this app), `<think>` tags in the
     * text, or the newer structured "output" list.
     */
    fun thinkingOf(message: JSONObject): Thinking? {
        val parts = ArrayList<String>()
        var seconds: Int? = null
        val content = message.opt("content") as? String ?: ""
        for (m in reasoningDetails.findAll(content)) {
            durationAttr.find(m.value.substringBefore('>'))?.groupValues?.get(1)?.toDoubleOrNull()?.let {
                seconds = (seconds ?: 0) + it.toInt()
            }
            val inner = m.groupValues[1].replace(summaryTag, "")
            parts += unescape(inner.lines().joinToString("\n") { it.removePrefix(">").removePrefix(" ") })
        }
        for (m in thinkTags.findAll(content)) parts += m.groupValues[1]
        message.optJSONArray("output")?.let { output ->
            for (i in 0 until output.length()) {
                val item = output.optJSONObject(i) ?: continue
                if (item.str("type") != "reasoning") continue
                val textParts = item.optJSONArray("summary")?.takeIf { it.length() > 0 } ?: item.optJSONArray("content")
                if (textParts != null) {
                    parts += (0 until textParts.length()).joinToString("") { textParts.optJSONObject(it)?.str("text").orEmpty() }
                } else {
                    item.str("summary")?.let { parts += it }
                }
                if (item.has("duration") && !item.isNull("duration")) {
                    item.optString("duration").toDoubleOrNull()?.let { seconds = (seconds ?: 0) + it.toInt() }
                }
            }
        }
        val text = parts.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n\n")
        return if (text.isEmpty()) null else Thinking(text, seconds)
    }

    /** Stores reasoning the way the web UI does, so it shows there as "Thought for N seconds". */
    fun reasoningBlock(text: String, seconds: Int): String {
        val quoted = text.trim().lines().joinToString("\n") { "> " + escape(it) }
        return "<details type=\"reasoning\" done=\"true\" duration=\"$seconds\">\n" +
            "<summary>Thought for $seconds seconds</summary>\n$quoted\n</details>\n"
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&#x27;", "'").replace("&amp;", "&")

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
