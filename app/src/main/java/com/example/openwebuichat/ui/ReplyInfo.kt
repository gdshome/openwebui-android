package com.example.openwebuichat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatMessage
import java.util.Locale

/** The reply's details: model, length, token counts, speed and timings. */
@Composable
internal fun ReplyInfoDialog(msg: ChatMessage, onDismiss: () -> Unit) {
    val stats = msg.stats
    val words = msg.content.split(Regex("\\s+")).count { it.isNotBlank() }
    fun seconds(ms: Long) = String.format(Locale.UK, if (ms < 10_000) "%.1f s" else "%.0f s", ms / 1000.0)
    fun count(n: Long) = String.format(Locale.UK, "%,d", n)

    val rows = buildList {
        (msg.modelName ?: msg.modelId)?.let { add("Model" to it) }
        add("Words" to count(words.toLong()))
        add("Characters" to count(msg.content.length.toLong()))
        stats?.inputTokens?.let { add("Prompt tokens" to count(it)) }
        stats?.outputTokens?.let { add("Reply tokens" to count(it)) }
        stats?.totalTokens?.let { add("Total tokens" to count(it)) }
        stats?.tokensPerSecond?.let { add("Speed" to String.format(Locale.UK, "%.1f tokens/s", it)) }
        stats?.firstTokenMs?.let { add("Time to first word" to seconds(it)) }
        stats?.totalMs?.let { add("Total time" to seconds(it)) }
        msg.thinkingSeconds?.takeIf { msg.thinking != null && it > 0 }?.let { add("Thinking" to "$it s") }
        if (msg.sources.isNotEmpty()) add("Sources" to msg.sources.size.toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reply details") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                rows.forEach { (label, value) -> InfoRow(label, value) }
                if (stats?.inputTokens == null && stats?.outputTokens == null) {
                    Text(
                        "Token counts weren't reported for this reply. Open WebUI only gets them from " +
                            "providers that send them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                if (!stats?.extras.isNullOrEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Reported by the server", style = MaterialTheme.typography.labelLarge)
                    stats!!.extras.forEach { (label, value) -> InfoRow(label.replaceFirstChar { it.uppercase() }, value) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}
