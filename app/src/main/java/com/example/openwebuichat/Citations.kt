package com.example.openwebuichat

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * One document or web page a reply drew on. [number] is how the model cites it in the text,
 * as [1], [2]…; [passages] are the parts of it the model was given.
 */
data class Citation(
    val number: Int,
    val title: String,
    val url: String?,
    val passages: List<String>,
    /** Relevance of each passage (same order), 0–1, when the server scored it. */
    val relevance: List<Double?> = emptyList(),
)

/** Groups Open WebUI's `sources` into one citation per document, like the web UI. */
object Citations {

    fun from(sources: JSONArray?): List<Citation> {
        if (sources == null) return emptyList()
        class Builder(val id: String, val number: Int, var title: String, val url: String?) {
            val passages = ArrayList<String>()
            val relevance = ArrayList<Double?>()
        }
        val out = LinkedHashMap<String, Builder>()
        for (s in 0 until sources.length()) {
            val source = sources.optJSONObject(s) ?: continue
            val documents = source.optJSONArray("document") ?: continue
            val metadata = source.optJSONArray("metadata")
            val distances = source.optJSONArray("distances")
            val inner = source.optJSONObject("source")
            for (i in 0 until documents.length()) {
                val meta = metadata?.optJSONObject(i)
                val id = meta?.str("source") ?: inner?.str("id") ?: inner?.str("name") ?: "N/A"
                val text = documents.optString(i).trim()
                val distance = distances?.optDouble(i)?.takeIf { !it.isNaN() }
                val existing = out[id]
                val b = existing ?: run {
                    val isUrl = id.startsWith("http://") || id.startsWith("https://")
                    val url = if (isUrl) id else inner?.str("url")?.takeIf { it.startsWith("http") }
                    val saved = source.optJSONArray("citation_ids")?.optInt(i, 0)?.takeIf { it > 0 }
                    // Web pages: their title, else the site's name. Files: their name.
                    val title = meta?.str("title") ?: meta?.str("name")
                        ?: if (isUrl) host(id) else inner?.str("name") ?: id
                    Builder(id, saved ?: (out.size + 1), decode(title), url).also { out[id] = it }
                }
                if (text.isNotEmpty()) {
                    b.passages += text
                    b.relevance += distance?.takeIf { it in 0.0..1.0 }
                }
            }
        }
        return out.values.map { Citation(it.number, it.title, it.url, it.passages, it.relevance) }.sortedBy { it.number }
    }

    /** "www.bbc.co.uk/news/…" → "bbc.co.uk". */
    fun host(url: String): String =
        try { Uri.parse(url).host?.removePrefix("www.") ?: url } catch (e: Exception) { url }

    private fun decode(s: String): String = try { Uri.decode(s) } catch (e: Exception) { s }

    /** Reads saved sources from a stored message. */
    fun of(message: JSONObject): List<Citation> = from(message.optJSONArray("sources") ?: message.optJSONArray("citations"))
}
