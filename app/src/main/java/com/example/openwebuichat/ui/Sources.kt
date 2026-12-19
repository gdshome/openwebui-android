package com.example.openwebuichat.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.Citation
import com.example.openwebuichat.Citations

/** "Sources" chips under a reply; tapping one shows what the model read from it. */
@Composable
internal fun SourcesRow(sources: List<Citation>) {
    if (sources.isEmpty()) return
    var open by remember { mutableStateOf<Citation?>(null) }
    Column(Modifier.padding(top = 4.dp)) {
        Text(
            if (sources.size == 1) "1 source" else "${sources.size} sources",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            sources.forEach { c ->
                AssistChip(
                    onClick = { open = c },
                    label = {
                        Text(
                            "${c.number}  ${c.url?.let(Citations::host) ?: c.title}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                    },
                )
            }
        }
    }
    open?.let { SourceDialog(it, onDismiss = { open = null }) }
}

@Composable
private fun SourceDialog(c: Citation, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("[${c.number}] ${c.title}", maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                c.url?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (c.passages.isEmpty()) {
                    Text("No text was saved for this source.", style = MaterialTheme.typography.bodySmall)
                }
                c.passages.take(8).forEachIndexed { i, passage ->
                    if (i > 0 || c.url != null) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    c.relevance.getOrNull(i)?.let { r: Double ->
                        Text(
                            "Relevance ${(r * 100).toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SelectionContainer {
                        Text(
                            passage.take(1500) + if (passage.length > 1500) "…" else "",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (c.passages.size > 8) {
                    Text("…and ${c.passages.size - 8} more passages", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            if (c.url != null) {
                TextButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url)))
                    } catch (_: Exception) {
                    }
                    onDismiss()
                }) { Text("Open page") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
