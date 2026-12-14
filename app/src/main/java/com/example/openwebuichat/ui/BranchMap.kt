package com.example.openwebuichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatViewModel

/**
 * The whole conversation as an outline, including every edited, regenerated or compared
 * version. The branch on screen is highlighted; tap any message to switch to its branch.
 */
@Composable
internal fun BranchMapDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    val rows = remember { vm.branchMap() }
    val branches = rows.count { it.label?.startsWith("Version 1 ") == true }
    val listState = rememberLazyListState()
    // Start at the newest message on the current branch.
    LaunchedEffect(Unit) {
        val last = rows.indexOfLast { it.onPath }
        if (last > 3) listState.scrollToItem(last - 3)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Branch map") },
        text = {
            Column {
                Text(
                    if (branches == 0) "This chat has no other versions yet. Edit a message or regenerate a reply to make one."
                    else "Highlighted: what's on screen. Tap any message to switch to its branch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(state = listState, modifier = Modifier.heightIn(max = 480.dp)) {
                    items(rows, key = { it.id }) { row ->
                        Column(Modifier.padding(start = (minOf(row.depth, 6) * 14).dp)) {
                            row.label?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 6.dp, start = 10.dp),
                                )
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (row.onPath) MaterialTheme.colorScheme.secondaryContainer
                                        else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                                    )
                                    .clickable {
                                        vm.jumpToBranch(row.id)
                                        onDismiss()
                                    }
                                    .padding(vertical = 5.dp),
                            ) {
                                // A line down the left shows which messages belong together.
                                Box(
                                    Modifier
                                        .padding(start = 2.dp, end = 8.dp)
                                        .width(2.dp)
                                        .heightIn(min = 18.dp)
                                        .fillMaxHeight()
                                        .background(if (row.isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                                )
                                Text(
                                    row.preview,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (row.onPath) FontWeight.Medium else FontWeight.Normal,
                                    color = if (row.onPath) MaterialTheme.colorScheme.onSecondaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
