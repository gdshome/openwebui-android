package com.example.openwebuichat.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatSummary
import com.example.openwebuichat.ChatViewModel

/** The slide-out list of chats: search, pinned chats, then all chats, each with a ⋮ menu. */
@Composable
internal fun ChatListDrawer(vm: ChatViewModel, onNewChat: () -> Unit, onOpen: (String) -> Unit) {
    var renaming by remember { mutableStateOf<ChatSummary?>(null) }
    var deleting by remember { mutableStateOf<ChatSummary?>(null) }

    ModalDrawerSheet {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Chats", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                if (vm.chatsLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                IconButton(onClick = { vm.loadChats(reset = true) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh chats")
                }
            }

            OutlinedTextField(
                value = vm.searchQuery,
                onValueChange = vm::search,
                placeholder = { Text("Search chats") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (vm.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { vm.search("") }) { Icon(Icons.Default.Clear, contentDescription = "Clear search") }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if (vm.searchQuery.isBlank()) {
                NavigationDrawerItem(
                    label = { Text("New chat") },
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    selected = vm.currentChatId == null,
                    onClick = onNewChat,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            ) {
                val onRename: (ChatSummary) -> Unit = { renaming = it }
                val onDelete: (ChatSummary) -> Unit = { deleting = it }

                if (vm.searchQuery.isNotBlank()) {
                    if (vm.searching && vm.searchResults.isEmpty()) {
                        item(key = "searching") { Spinner() }
                    } else if (vm.searchResults.isEmpty()) {
                        item(key = "no-results") { Hint("No chats match “${vm.searchQuery.trim()}”.") }
                    }
                    chatItems("search", vm.searchResults, vm, onOpen, onRename, onDelete)
                } else {
                    if (vm.pinnedChats.isNotEmpty()) {
                        item(key = "pinned-header") { SectionHeader("Pinned") }
                        chatItems("pinned", vm.pinnedChats, vm, onOpen, onRename, onDelete)
                        item(key = "all-header") { SectionHeader("Recent") }
                    }
                    chatItems("all", vm.chats, vm, onOpen, onRename, onDelete)
                    if (!vm.chatsEnd && vm.chats.isNotEmpty()) {
                        item(key = "load-more") {
                            // Reaching the end of the list loads the next page.
                            LaunchedEffect(vm.chats.size) { vm.loadChats() }
                            Spinner()
                        }
                    }
                    if (vm.chats.isEmpty() && vm.pinnedChats.isEmpty() && !vm.chatsLoading) {
                        item(key = "empty") { Hint("No saved chats yet.") }
                    }
                }
            }
        }
    }

    renaming?.let { chat ->
        RenameDialog(
            initial = chat.title,
            onDismiss = { renaming = null },
            onRename = { title ->
                vm.renameChat(chat.id, title)
                renaming = null
            },
        )
    }

    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete chat?") },
            text = { Text("“${chat.title}” will be deleted from Open WebUI too. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteChat(chat.id)
                    deleting = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

private fun LazyListScope.chatItems(
    section: String,
    list: List<ChatSummary>,
    vm: ChatViewModel,
    onOpen: (String) -> Unit,
    onRename: (ChatSummary) -> Unit,
    onDelete: (ChatSummary) -> Unit,
) {
    items(list, key = { "$section-${it.id}" }) { chat ->
        ChatRow(
            chat = chat,
            selected = chat.id == vm.currentChatId,
            pinned = vm.isPinned(chat.id),
            onOpen = { onOpen(chat.id) },
            onRename = { onRename(chat) },
            onTogglePin = { vm.togglePin(chat.id) },
            onDelete = { onDelete(chat) },
        )
    }
}

@Composable
private fun ChatRow(
    chat: ChatSummary,
    selected: Boolean,
    pinned: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    NavigationDrawerItem(
        label = {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (chat.updatedAt > 0) {
                    Text(
                        DateUtils.getRelativeTimeSpanString(chat.updatedAt * 1000).toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        badge = {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Chat options", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = { menuOpen = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (pinned) "Unpin" else "Pin") },
                        leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                        onClick = { menuOpen = false; onTogglePin() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        },
        selected = selected,
        onClick = onOpen,
    )
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var title by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { onRename(title) }, enabled = title.isNotBlank()) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Spinner() {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}
