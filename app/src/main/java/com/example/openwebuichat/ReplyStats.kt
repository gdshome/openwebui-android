package com.example.openwebuichat

import org.json.JSONObject

/**
 * What's known about how a reply was made: token counts from the server (Open WebUI's `usage`)
 * and timings the app measured (`appStats`). Any of it can be missing.
 */
data class ReplyStats(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val totalTokens: Long? = null,
    /** Tokens per second, as reported by the server or worked out from the timings. */
    val tokensPerSecond: Double? = null,
    val firstTokenMs: Long? = null,
    val totalMs: Long? = null,
    /** Anything else the server reported, as label → value. */
    val extras: List<Pair<String, String>> = emptyList(),
) {
    companion object {
        private val known = setOf(
            "input_tokens", "prompt_tokens", "prompt_eval_count", "output_tokens", "completion_tokens", "eval_count",
            "total_tokens", "response_token/s", "incomplete",
        )

        fun of(message: JSONObject): ReplyStats? {
            val usage = message.optJSONObject("usage")
            val app = message.optJSONObject("appStats")
            if ((usage == null || usage.length() == 0) && app == null) return null
            fun num(vararg keys: String): Long? = keys.firstNotNullOfOrNull { k ->
                usage?.opt(k)?.let { v -> (v as? Number)?.toLong() ?: v.toString().toDoubleOrNull()?.toLong() }
            }
            val input = num("input_tokens", "prompt_tokens", "prompt_eval_count")
            val output = num("output_tokens", "completion_tokens", "eval_count")
            val total = num("total_tokens") ?: if (input != null && output != null) input + output else null
            val first = app?.optLong("firstTokenMs", -1)?.takeIf { it >= 0 }
            val all = app?.optLong("totalMs", -1)?.takeIf { it > 0 }
            val reported = usage?.opt("response_token/s")?.toString()?.toDoubleOrNull()
            val measured = if (output != null && output > 0 && all != null) {
                val generating = (all - (first ?: 0)).coerceAtLeast(1)
                output * 1000.0 / generating
            } else null
            val extras = buildList {
                usage?.keys()?.forEach { k ->
                    if (k in known) return@forEach
                    val v = usage.opt(k)
                    when (v) {
                        is Number, is String, is Boolean -> add(k.replace('_', ' ') to v.toString())
                        is JSONObject -> v.keys().forEach { sub ->
                            val sv = v.opt(sub)
                            if (sv is Number || sv is String) add("${k.replace('_', ' ')} · ${sub.replace('_', ' ')}" to sv.toString())
                        }
                    }
                }
            }
            return ReplyStats(input, output, total, reported ?: measured, first, all, extras)
        }

        /** The app's own timings, saved with the reply. */
        fun appJson(firstTokenMs: Long?, totalMs: Long): JSONObject =
            JSONObject().put("totalMs", totalMs).apply { firstTokenMs?.let { put("firstTokenMs", it) } }
    }
}
