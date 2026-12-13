package com.example.openwebuichat.ui

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatMessage
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.Role
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onOpenSettings: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(vm.error) {
        vm.error?.let {
            snackbar.showSnackbar(it)
            vm.error = null
        }
    }

    // The list is drawn bottom-up, so item 0 is the newest message; jump there when one is added.
    LaunchedEffect(vm.messages.size, vm.liveReply?.id) {
        if (vm.messages.isNotEmpty() || vm.liveReply != null) listState.animateScrollToItem(0)
    }
    val clipboard = LocalClipboardManager.current

    // Refresh the chat list each time the drawer opens, to pick up chats made in the web UI.
    LaunchedEffect(drawerState.targetValue) {
        if (drawerState.targetValue == DrawerValue.Open) vm.loadChats(reset = true)
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ChatListDrawer(
                vm = vm,
                onNewChat = {
                    vm.newChat()
                    scope.launch { drawerState.close() }
                },
                onOpen = { id ->
                    vm.openChat(id)
                    scope.launch { drawerState.close() }
                },
            )
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Default.Menu, contentDescription = "Chats")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                vm.currentTitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            ModelPicker(vm)
                        }
                    },
                    actions = {
                        IconButton(onClick = vm::newChat) { Icon(Icons.Default.Add, contentDescription = "New chat") }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "Settings") }
                    },
                )
            },
            bottomBar = {
                Surface(tonalElevation = 3.dp) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        if (vm.editingId != null) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    "  Editing message — sending makes a new version",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { vm.cancelEdit(); input = "" }) { Text("Cancel") }
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Message") },
                                maxLines = 6,
                            )
                            if (vm.isStreaming) {
                                IconButton(onClick = vm::stop) {
                                    Icon(Icons.Default.Close, contentDescription = "Stop")
                                }
                            } else {
                                IconButton(
                                    onClick = { if (vm.send(input)) input = "" },
                                    enabled = input.isNotBlank() && !vm.chatLoading,
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                                }
                            }
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when {
                    vm.chatLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    vm.messages.isEmpty() && vm.liveReply == null -> Text(
                        text = if (vm.selectedModel.isBlank()) "Choose a model under the title to start."
                        else "Start a conversation, or open a saved chat from the ☰ menu.",
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    vm.liveReply?.let { live ->
                        item(key = live.id) { AssistantMessage(live, live = true, actionsEnabled = false) }
                    }
                    items(vm.messages.asReversed(), key = { it.id }) { msg ->
                        val actionsEnabled = !vm.isStreaming
                        when (msg.role) {
                            Role.USER -> UserMessage(
                                msg = msg,
                                actionsEnabled = actionsEnabled,
                                onEdit = { input = vm.startEdit(msg.id) },
                                onCopy = {
                                    clipboard.setText(AnnotatedString(msg.content))
                                    scope.launch { snackbar.showSnackbar("Copied") }
                                },
                                onVersion = { delta -> vm.switchVersion(msg.id, delta) },
                            )
                            else -> AssistantMessage(
                                msg = msg,
                                live = false,
                                actionsEnabled = actionsEnabled,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(msg.content))
                                    scope.launch { snackbar.showSnackbar("Copied") }
                                },
                                onRegenerate = { vm.regenerate(msg.id) },
                                onVersion = { delta -> vm.switchVersion(msg.id, delta) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatListDrawer(vm: ChatViewModel, onNewChat: () -> Unit, onOpen: (String) -> Unit) {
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
            NavigationDrawerItem(
                label = { Text("New chat") },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                selected = vm.currentChatId == null,
                onClick = onNewChat,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            ) {
                items(vm.chats, key = { it.id }) { chat ->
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
                        selected = chat.id == vm.currentChatId,
                        onClick = { onOpen(chat.id) },
                    )
                }
                if (!vm.chatsEnd && vm.chats.isNotEmpty()) {
                    item(key = "load-more") {
                        // Reaching the end of the list loads the next page.
                        LaunchedEffect(vm.chats.size) { vm.loadChats() }
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }
                if (vm.chats.isEmpty() && !vm.chatsLoading) {
                    item(key = "empty") {
                        Text(
                            "No saved chats yet.",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPicker(vm: ChatViewModel) {
    var expanded by remember { mutableStateOf(false) }
    val label = vm.models.firstOrNull { it.id == vm.selectedModel }?.name
        ?: vm.selectedModel.ifBlank { "Select model" }

    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable {
                    expanded = true
                    if (vm.models.isEmpty()) vm.refreshModels()
                }
                .padding(vertical = 2.dp),
        ) {
            Text(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.widthIn(max = 200.dp),
            )
            Icon(
                Icons.Default.ArrowDropDown,
                contentDescription = "Change model",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (vm.modelsLoading) {
                DropdownMenuItem(text = { Text("Loading…") }, onClick = {}, enabled = false)
            }
            vm.models.forEach { model ->
                DropdownMenuItem(
                    text = { Text(model.name) },
                    onClick = {
                        vm.selectModel(model.id)
                        expanded = false
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Refresh list") },
                leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                onClick = { vm.refreshModels() },
            )
        }
    }
}

@Composable
private fun UserMessage(
    msg: ChatMessage,
    actionsEnabled: Boolean,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onVersion: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            SelectionContainer {
                Text(
                    text = msg.content,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        if (actionsEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                VersionSwitcher(msg, onVersion)
                SmallAction(Icons.Default.Edit, "Edit", onEdit)
                SmallAction(CopyIcon, "Copy", onCopy)
            }
        }
    }
}

@Composable
private fun AssistantMessage(
    msg: ChatMessage,
    live: Boolean,
    actionsEnabled: Boolean,
    onCopy: () -> Unit = {},
    onRegenerate: () -> Unit = {},
    onVersion: (Int) -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(end = 8.dp)) {
        msg.modelName?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        if (live && msg.content.isEmpty()) {
            Text("…", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            MarkdownText(msg.content, Modifier.fillMaxWidth())
        }
        if (actionsEnabled && !live) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallAction(CopyIcon, "Copy", onCopy)
                SmallAction(Icons.Default.Refresh, "Regenerate", onRegenerate)
                VersionSwitcher(msg, onVersion)
            }
        }
    }
}

/** "‹ 2/3 ›" for messages that have been regenerated or edited. */
@Composable
private fun VersionSwitcher(msg: ChatMessage, onVersion: (Int) -> Unit) {
    if (msg.siblingCount <= 1) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onVersion(-1) }, enabled = msg.siblingIndex > 0, modifier = Modifier.size(32.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous version", modifier = Modifier.size(18.dp))
        }
        Text(
            "${msg.siblingIndex + 1}/${msg.siblingCount}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        IconButton(
            onClick = { onVersion(1) },
            enabled = msg.siblingIndex < msg.siblingCount - 1,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next version", modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SmallAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            icon,
            contentDescription = description,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Material "content copy" icon (not in the core icon set, so defined here). */
private val CopyIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "ContentCopy",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = addPathNodes(
            "M16,1L4,1c-1.1,0 -2,0.9 -2,2v14h2L4,3h12L16,1zM19,5L8,5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2L21,7c0,-1.1 -0.9,-2 -2,-2zM19,21L8,21L8,7h11v14z",
        ),
        fill = SolidColor(Color.Black),
    ).build()
}
