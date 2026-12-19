package com.example.openwebuichat.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.Lock
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatSummary
import com.example.openwebuichat.FolderInfo
import com.example.openwebuichat.ChatViewModel

/** The slide-out list of chats: search, pinned chats, then all chats, each with a ⋮ menu. */
@Composable
internal fun ChatListDrawer(
    vm: ChatViewModel,
    onNewChat: () -> Unit,
    onOpen: (String) -> Unit,
    onUnlockHidden: () -> Unit = {},
) {
    var renaming by remember { mutableStateOf<ChatSummary?>(null) }
    var deleting by remember { mutableStateOf<ChatSummary?>(null) }
    var moving by remember { mutableStateOf<ChatSummary?>(null) }
    var showArchived by remember { mutableStateOf(false) }
    var folderDialog by remember { mutableStateOf<FolderDialog?>(null) }
    val context = LocalContext.current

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

            if (vm.offline) {
                Text(
                    "Offline — showing saved copies",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 24.dp, bottom = 4.dp),
                )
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
                val actions = ChatActions(
                    onFolder = { folderDialog = it },
                    onOpen = onOpen,
                    onRename = { renaming = it },
                    onDelete = { deleting = it },
                    onMove = { moving = it },
                    onShare = { chat -> vm.shareLink(chat.id) { link -> shareText(context, chat.title, link) } },
                )

                if (vm.searchQuery.isNotBlank()) {
                    if (vm.searching && vm.searchResults.isEmpty()) {
                        item(key = "searching") { Spinner() }
                    } else if (vm.searchResults.isEmpty()) {
                        item(key = "no-results") { Hint("No chats match “${vm.searchQuery.trim()}”.") }
                    }
                    chatItems("search", vm.searchResults, vm, actions)
                } else {
                    if (vm.pinnedChats.isNotEmpty()) {
                        item(key = "pinned-header") { SectionHeader("Pinned") }
                        chatItems("pinned", vm.pinnedChats, vm, actions)
                    }
                    if (!vm.offline) {
                        item(key = "folders-header") {
                            // Long-press "Folders" to show hidden folders (when their button is turned off).
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.pointerInput(vm.hiddenUnlocked) {
                                    detectTapGestures(onLongPress = {
                                        if (vm.hiddenUnlocked) vm.lockHidden() else if (vm.hiddenFolderIds.isNotEmpty()) onUnlockHidden()
                                    })
                                },
                            ) {
                                SectionHeader("Folders")
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { folderDialog = FolderDialog.Create(null) }) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" New folder")
                                }
                            }
                        }
                        folderItems(vm, actions)
                        hiddenFoldersEntry(vm, onUnlockHidden)
                        item(key = "all-header") { SectionHeader("Recent") }
                    } else if (vm.pinnedChats.isNotEmpty() || vm.folders.isNotEmpty()) {
                        folderItems(vm, actions)
                        item(key = "all-header") { SectionHeader("Recent") }
                    }
                    chatItems("all", vm.chats, vm, actions)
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
                    // Archived chats, shown on request (like the web UI's Archived Chats).
                    item(key = "archived-toggle") {
                        TextButton(
                            onClick = {
                                showArchived = !showArchived
                                if (showArchived) vm.loadArchived()
                            },
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                        ) { Text(if (showArchived) "Hide archived chats" else "Show archived chats") }
                    }
                    if (showArchived) {
                        if (vm.archivedLoading && vm.archivedChats.isEmpty()) item(key = "archived-loading") { Spinner() }
                        else if (vm.archivedChats.isEmpty()) item(key = "archived-empty") { Hint("No archived chats.") }
                        chatItems("archived", vm.archivedChats, vm, actions)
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

    when (val d = folderDialog) {
        is FolderDialog.Create -> NameDialog(
            title = if (d.parent == null) "New folder" else "New folder in ${d.parent.name}",
            initial = "",
            confirm = "Create",
            onDismiss = { folderDialog = null },
            onConfirm = { name -> vm.createFolder(name, d.parent?.id); folderDialog = null },
        )
        is FolderDialog.Rename -> NameDialog(
            title = "Rename folder",
            initial = d.folder.name,
            confirm = "Rename",
            onDismiss = { folderDialog = null },
            onConfirm = { name -> vm.renameFolder(d.folder.id, name); folderDialog = null },
        )
        is FolderDialog.Delete -> AlertDialog(
            onDismissRequest = { folderDialog = null },
            title = { Text("Delete “${d.folder.name}”?") },
            text = { Text("Keep its chats (they move out of the folder), or delete them too? Deleted chats can't be recovered.") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { vm.deleteFolder(d.folder.id, deleteChats = false); folderDialog = null }) {
                        Text("Delete folder, keep chats")
                    }
                    TextButton(onClick = { vm.deleteFolder(d.folder.id, deleteChats = true); folderDialog = null }) {
                        Text("Delete folder and its chats", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { folderDialog = null }) { Text("Cancel") }
                }
            },
        )
        null -> {}
    }

    moving?.let { chat ->
        MoveToFolderDialog(
            vm = vm,
            onDismiss = { moving = null },
            onMove = { folderId ->
                vm.moveChat(chat.id, folderId)
                moving = null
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

/** What the folder ⋮ menu asked for. */
private sealed interface FolderDialog {
    data class Create(val parent: FolderInfo?) : FolderDialog
    data class Rename(val folder: FolderInfo) : FolderDialog
    data class Delete(val folder: FolderInfo) : FolderDialog
}

private class ChatActions(
    val onFolder: (FolderDialog) -> Unit,
    val onOpen: (String) -> Unit,
    val onRename: (ChatSummary) -> Unit,
    val onDelete: (ChatSummary) -> Unit,
    val onMove: (ChatSummary) -> Unit,
    val onShare: (ChatSummary) -> Unit,
)

private fun LazyListScope.chatItems(
    section: String,
    list: List<ChatSummary>,
    vm: ChatViewModel,
    actions: ChatActions,
    indent: Int = 0,
) {
    items(vm.visibleChats(list), key = { "$section-${it.id}" }) { chat ->
        ChatRow(
            chat = chat,
            selected = chat.id == vm.currentChatId,
            pinned = vm.isPinned(chat.id),
            onOpen = { actions.onOpen(chat.id) },
            onRename = { actions.onRename(chat) },
            onTogglePin = { vm.togglePin(chat.id) },
            onMove = { actions.onMove(chat) },
            onDelete = { actions.onDelete(chat) },
            onShare = { actions.onShare(chat) },
            onArchive = { vm.toggleArchive(chat.id) },
            archived = section == "archived",
            modifier = Modifier.padding(start = (indent * 16).dp),
        )
    }
}

/** "Hidden folders": unlock with fingerprint / screen lock, or lock them again. */
private fun LazyListScope.hiddenFoldersEntry(vm: ChatViewModel, onUnlock: () -> Unit) {
    if (vm.hiddenFolderIds.isEmpty()) return
    if (!vm.hiddenUnlocked && !vm.showHiddenEntry) return // long-press "Folders" instead
    item(key = "hidden-entry") {
        NavigationDrawerItem(
            label = { Text(if (vm.hiddenUnlocked) "Lock hidden folders" else "Hidden folders") },
            icon = { Icon(Icons.Default.Lock, contentDescription = null) },
            selected = false,
            onClick = { if (vm.hiddenUnlocked) vm.lockHidden() else onUnlock() },
        )
    }
}

/** Folders as expandable rows (nested folders indented), each listing its chats when open. */
private fun LazyListScope.folderItems(vm: ChatViewModel, actions: ChatActions) {
    val shown = vm.folders.filter(vm::showFolder) // hidden folders only once unlocked
    val ids = vm.folders.mapTo(HashSet()) { it.id }
    fun addLevel(parentId: String?, depth: Int) {
        // Top level: folders without a parent (or whose parent isn't visible to us).
        val level = if (parentId == null) shown.filter { it.parentId == null || it.parentId !in ids }
        else shown.filter { it.parentId == parentId }
        level.sortedBy { it.name.lowercase() }
            .forEach { folder ->
                val open = folder.id in vm.expandedFolders
                item(key = "folder-${folder.id}") {
                    var menuOpen by remember { mutableStateOf(false) }
                    NavigationDrawerItem(
                        label = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (folder.id in vm.hiddenFolderIds) {
                                    Icon(Icons.Default.Lock, contentDescription = "Hidden", modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(6.dp))
                                }
                                Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        badge = {
                            Box {
                                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Folder options", modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("New folder inside") },
                                        leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                                        onClick = { menuOpen = false; actions.onFolder(FolderDialog.Create(folder)) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename") },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = { menuOpen = false; actions.onFolder(FolderDialog.Rename(folder)) },
                                    )
                                    val hidden = folder.id in vm.hiddenFolderIds
                                    DropdownMenuItem(
                                        text = { Text(if (hidden) "Unhide folder" else "Hide folder") },
                                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                        onClick = { menuOpen = false; vm.setFolderHidden(folder.id, !hidden) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = { menuOpen = false; actions.onFolder(FolderDialog.Delete(folder)) },
                                    )
                                }
                            }
                        },
                        icon = {
                            Icon(
                                if (open) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = if (open) "Collapse" else "Expand",
                            )
                        },
                        selected = false,
                        onClick = { vm.toggleFolder(folder.id) },
                        modifier = Modifier.padding(start = (depth * 16).dp),
                    )
                }
                if (open) {
                    addLevel(folder.id, depth + 1)
                    val inFolder = vm.folderChats[folder.id]
                    when {
                        inFolder == null -> item(key = "folder-loading-${folder.id}") { Spinner() }
                        inFolder.isEmpty() && vm.folders.none { it.parentId == folder.id } ->
                            item(key = "folder-empty-${folder.id}") {
                                Text(
                                    "Empty",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = ((depth + 1) * 16 + 16).dp, top = 4.dp, bottom = 8.dp),
                                )
                            }
                        else -> {
                            chatItems("folder-${folder.id}", inFolder, vm, actions, indent = depth + 1)
                            if (vm.folderHasMore[folder.id] == true) {
                                item(key = "folder-more-${folder.id}") {
                                    TextButton(
                                        onClick = { vm.loadFolder(folder.id) },
                                        modifier = Modifier.padding(start = ((depth + 1) * 16).dp),
                                    ) { Text("Show more") }
                                }
                            }
                        }
                    }
                }
            }
    }
    addLevel(null, 0)
}

@Composable
private fun ChatRow(
    chat: ChatSummary,
    selected: Boolean,
    pinned: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onTogglePin: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onArchive: () -> Unit,
    archived: Boolean = false,
    modifier: Modifier = Modifier,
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
                        text = { Text("Share link") },
                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                        onClick = { menuOpen = false; onShare() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (archived) "Unarchive" else "Archive") },
                        leadingIcon = { Icon(Icons.Default.Done, contentDescription = null) },
                        onClick = { menuOpen = false; onArchive() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move to folder…") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
                        onClick = { menuOpen = false; onMove() },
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
        modifier = modifier,
    )
}

@Composable
private fun MoveToFolderDialog(vm: ChatViewModel, onDismiss: () -> Unit, onMove: (String?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to folder") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                item(key = "none") {
                    TextButton(onClick = { onMove(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("No folder", modifier = Modifier.fillMaxWidth())
                    }
                }
                items(vm.folders.sortedBy { it.name.lowercase() }, key = { it.id }) { folder ->
                    TextButton(onClick = { onMove(folder.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text(folder.name, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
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
private fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Folder name") },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(confirm) } },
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
