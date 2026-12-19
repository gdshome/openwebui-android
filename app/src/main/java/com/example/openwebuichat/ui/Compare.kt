package com.example.openwebuichat.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatMessage
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.ModelInfo

/**
 * Replies from several models to the same message, side by side (swipe across).
 * The highlighted one is the reply the conversation continues from; tap another to switch.
 */
@Composable
internal fun CompareRow(
    replies: List<ChatMessage>,
    currentId: String?,
    live: Boolean,
    onChoose: (String) -> Unit = {},
    onCopy: (String) -> Unit = {},
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            if (live) "Comparing ${replies.size} models…" else "${replies.size} models compared — swipe to see each",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(replies, key = { it.id }) { reply ->
                val chosen = reply.id == currentId
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = if (chosen) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.width(300.dp),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            reply.modelName ?: reply.modelId ?: "Model",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        reply.thinking?.let { ThinkingSection(it, reply.thinkingSeconds) }
                        if (reply.content.isEmpty()) {
                            Text("…", style = MaterialTheme.typography.headlineSmall)
                        } else {
                            ReplyContent(reply.content, Modifier.fillMaxWidth(), complete = !live)
                        }
                        SourcesRow(reply.sources)
                        if (!live) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onCopy(reply.content) }) { Text("Copy") }
                                if (chosen) {
                                    Text(
                                        "Continuing with this one",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else {
                                    TextButton(onClick = { onChoose(reply.id) }) { Text("Continue with this") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Pick a second model: each message then goes to both, and their replies show side by side. */
@Composable
internal fun CompareDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compare models") },
        text = {
            Column {
                Text(
                    "Your messages go to ${vm.modelInfo(vm.selectedModel)?.name ?: "the selected model"} and the model you pick here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(vm.sortedModels.filter { it.id != vm.selectedModel }, key = { it.id }) { model ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    vm.setCompare(model.id)
                                    onDismiss()
                                }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                (if (model.id == vm.compareModel) "✓ " else "") + model.name,
                                modifier = Modifier.weight(1f),
                            )
                            ModelBadges(model)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (vm.compareModel != null) {
                TextButton(onClick = { vm.setCompare(null); onDismiss() }) { Text("Stop comparing") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Small marks for what a model can do: 👁 sees images, 🌐 web search, 🛠 tools. */
@Composable
internal fun ModelBadges(model: ModelInfo) {
    val marks = buildString {
        if (model.visionMarked) append("👁")
        if (model.webSearch) append("🌐")
        if (model.tools) append("🛠")
        if (!model.vision) append("🚫👁")
    }
    if (marks.isNotEmpty()) Text(marks, style = MaterialTheme.typography.labelMedium)
}

@Composable
internal fun ShareDialog(canLink: Boolean, onDismiss: () -> Unit, onText: () -> Unit, onLink: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share chat") },
        text = {
            Column {
                TextButton(onClick = onText, modifier = Modifier.fillMaxWidth()) {
                    Text("As text — to any app", modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = onLink, enabled = canLink, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (canLink) "As an Open WebUI link — anyone signed in to your server can open it"
                        else "As a link — only for saved chats",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun shareText(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, "Share chat").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** 👍 / 👎 for a reply (the thumbs-down is the thumbs-up icon turned over). */
@Composable
internal fun RateButton(up: Boolean, selected: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Default.ThumbUp,
            contentDescription = if (up) "Good reply" else "Bad reply",
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(16.dp).rotate(if (up) 0f else 180f),
        )
    }
}
