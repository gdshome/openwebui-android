package com.example.openwebuichat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.openwebuichat.AppLock
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
fun ChatScreen(
    vm: ChatViewModel,
    onOpenSettings: () -> Unit,
    onOpenFunctions: () -> Unit = {},
    onOpenMemories: () -> Unit = {},
    onOpenAdmin: () -> Unit = {},
    onOpenWorkspace: () -> Unit = {},
    onUnlockHidden: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var overflowOpen by remember { mutableStateOf(false) }
    val exportChatFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::exportCurrentChat)
    }
    val importChatFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importChats)
    }
    var chatSettingsOpen by remember { mutableStateOf(false) }
    var compareOpen by remember { mutableStateOf(false) }
    var shareOpen by remember { mutableStateOf(false) }
    var branchMapOpen by remember { mutableStateOf(false) }

    // Find in chat: matching messages, newest first; [findIndex] is the one shown.
    var findOpen by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findIndex by remember { mutableStateOf(0) }
    val matches = remember(findQuery, vm.messages.toList()) {
        if (findQuery.isBlank()) emptyList()
        else vm.messages.indices.reversed().filter { i ->
            val m = vm.messages[i]
            m.content.contains(findQuery, ignoreCase = true) ||
                m.compare.any { it.content.contains(findQuery, ignoreCase = true) }
        }
    }
    val currentMatchId = matches.getOrNull(findIndex)?.let { vm.messages.getOrNull(it)?.id }
    LaunchedEffect(findQuery) { findIndex = 0 }
    LaunchedEffect(currentMatchId) {
        val i = matches.getOrNull(findIndex) ?: return@LaunchedEffect
        // The list is drawn newest-first, after any reply being written.
        val liveItems = if (vm.liveReplies.isEmpty()) 0 else 1
        listState.animateScrollToItem(liveItems + (vm.messages.size - 1 - i))
    }
    val context = LocalContext.current

    LaunchedEffect(vm.error) {
        vm.error?.let {
            snackbar.showSnackbar(it)
            vm.error = null
        }
    }

    // The list is drawn bottom-up, so item 0 is the newest message; jump there when one is added.
    LaunchedEffect(vm.messages.size, vm.liveReplies.size) {
        if (vm.messages.isNotEmpty() || vm.liveReplies.isNotEmpty()) listState.animateScrollToItem(0)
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
                onUnlockHidden = onUnlockHidden,
            )
        },
    ) {
        Scaffold(
            topBar = {
                if (findOpen) {
                    FindBar(
                        query = findQuery,
                        onQuery = { findQuery = it },
                        position = if (matches.isEmpty()) null else findIndex + 1,
                        total = matches.size,
                        onOlder = { if (findIndex < matches.size - 1) findIndex++ },
                        onNewer = { if (findIndex > 0) findIndex-- },
                        onClose = { findOpen = false; findQuery = "" },
                    )
                } else TopAppBar(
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
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("New temporary chat") },
                                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                    onClick = { overflowOpen = false; vm.newTemporaryChat() },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (vm.compareModel != null) "Change comparison…" else "Compare models…") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
                                    onClick = { overflowOpen = false; compareOpen = true },
                                )
                                if (vm.messages.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Find in chat") },
                                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                        onClick = { overflowOpen = false; findOpen = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Branch map") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
                                        onClick = { overflowOpen = false; branchMapOpen = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share chat…") },
                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                        onClick = { overflowOpen = false; shareOpen = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Export chat (JSON)") },
                                        leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, contentDescription = null) },
                                        enabled = vm.backupBusy == null,
                                        onClick = {
                                            overflowOpen = false
                                            AppLock.returningFromPicker = true
                                            exportChatFile.launch(vm.currentChatFileName)
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Import chats…") },
                                    leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, contentDescription = null) },
                                    enabled = vm.backupBusy == null,
                                    onClick = {
                                        overflowOpen = false
                                        AppLock.returningFromPicker = true
                                        importChatFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
                                    },
                                )
                                vm.currentChatId?.let { id ->
                                    DropdownMenuItem(
                                        text = { Text("Archive chat") },
                                        leadingIcon = { Icon(Icons.Default.Done, contentDescription = null) },
                                        onClick = { overflowOpen = false; vm.toggleArchive(id) },
                                    )
                                }
                                // Hidden folders: unlock with fingerprint / screen lock, or lock again.
                                if (vm.hiddenFolderIds.isNotEmpty() && (vm.hiddenUnlocked || vm.showHiddenEntry)) {
                                    DropdownMenuItem(
                                        text = { Text(if (vm.hiddenUnlocked) "Lock hidden folders" else "Hidden folders") },
                                        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                        onClick = {
                                            overflowOpen = false
                                            if (vm.hiddenUnlocked) vm.lockHidden() else onUnlockHidden()
                                        },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Chat settings") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = { overflowOpen = false; chatSettingsOpen = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Workspace") },
                                    leadingIcon = { Icon(Icons.Default.Home, contentDescription = null) },
                                    onClick = { overflowOpen = false; onOpenWorkspace() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Functions") },
                                    leadingIcon = { Icon(Icons.Default.Build, contentDescription = null) },
                                    onClick = { overflowOpen = false; onOpenFunctions() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Memories") },
                                    leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                                    onClick = { overflowOpen = false; onOpenMemories() },
                                )
                                if (vm.isAdmin) {
                                    DropdownMenuItem(
                                        text = { Text("Admin") },
                                        leadingIcon = { Icon(Icons.Default.AccountCircle, contentDescription = null) },
                                        onClick = { overflowOpen = false; onOpenAdmin() },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("App settings") },
                                    leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                    onClick = { overflowOpen = false; onOpenSettings() },
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = { Composer(vm, vm.draft, vm::updateDraft) },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                vm.update?.takeIf { !vm.updateDismissed }?.let { info -> UpdateBanner(vm, info.versionName) }
                if (vm.temporaryChat) {
                    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Text(
                            "Temporary chat — not saved to Open WebUI or this phone",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        vm.chatLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                        vm.messages.isEmpty() && vm.liveReplies.isEmpty() -> Text(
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
                        when (vm.liveReplies.size) {
                            0 -> {}
                            1 -> vm.liveReplies.first().let { live ->
                                item(key = live.id) { AssistantMessage(live, live = true, actionsEnabled = false) }
                            }
                            else -> item(key = "live-compare") { CompareRow(vm.liveReplies.toList(), currentId = null, live = true) }
                        }
                        items(vm.messages.asReversed(), key = { it.id }) { msg ->
                          Box(
                              Modifier
                                  .fillMaxWidth()
                                  .clip(RoundedCornerShape(12.dp))
                                  .background(
                                      if (msg.id == currentMatchId) MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                                      else Color.Transparent,
                                  ),
                          ) {
                            val actionsEnabled = !vm.isStreaming
                            val isLatest = vm.liveReplies.isEmpty() && msg.id == vm.messages.lastOrNull()?.id
                            when (msg.role) {
                                Role.USER -> UserMessage(
                                    vm = vm,
                                    msg = msg,
                                    highlight = findQuery.takeIf { findOpen && it.isNotBlank() },
                                    // The newest message is yours with no reply: the reply failed or was never sent.
                                    onRetry = if (isLatest && actionsEnabled) ({ vm.retry(msg.id) }) else null,
                                    actionsEnabled = actionsEnabled,
                                    onEdit = { vm.updateDraft(vm.startEdit(msg.id)) },
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(msg.content))
                                        scope.launch { snackbar.showSnackbar("Copied") }
                                    },
                                    onVersion = { delta -> vm.switchVersion(msg.id, delta) },
                                )
                                else -> if (msg.compare.size > 1) CompareRow(
                                    replies = msg.compare,
                                    currentId = msg.id,
                                    live = false,
                                    onChoose = vm::chooseReply,
                                    onCopy = { text ->
                                        clipboard.setText(AnnotatedString(text))
                                        scope.launch { snackbar.showSnackbar("Copied") }
                                    },
                                ) else AssistantMessage(
                                    msg = msg,
                                    vm = vm,
                                    onRate = { rating -> vm.rate(msg.id, rating) },
                                    canRate = vm.currentChatId != null && !vm.temporaryChat,
                                    live = false,
                                    actionsEnabled = actionsEnabled,
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(msg.content))
                                        scope.launch { snackbar.showSnackbar("Copied") }
                                    },
                                    onRegenerate = { vm.regenerate(msg.id) },
                                    onVersion = { delta -> vm.switchVersion(msg.id, delta) },
                                    followUps = if (isLatest && actionsEnabled) msg.followUps else emptyList(),
                                    onFollowUp = { question -> vm.send(question) },
                                )
                            }
                          }
                        }
                    }
                }
            }
        }
    }

    if (chatSettingsOpen) ChatSettingsDialog(vm, onDismiss = { chatSettingsOpen = false })
    if (compareOpen) CompareDialog(vm, onDismiss = { compareOpen = false })
    if (branchMapOpen) BranchMapDialog(vm, onDismiss = { branchMapOpen = false })
    if (shareOpen) {
        ShareDialog(
            canLink = vm.currentChatId != null && !vm.temporaryChat,
            onDismiss = { shareOpen = false },
            onText = {
                shareOpen = false
                shareText(context, vm.currentTitle, vm.chatAsText())
            },
            onLink = {
                shareOpen = false
                vm.currentChatId?.let { id -> vm.shareLink(id) { link -> shareText(context, vm.currentTitle, link) } }
            },
        )
    }
}

@Composable
private fun UpdateBanner(vm: ChatViewModel, version: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Version $version is available",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.updateDismissed = true }) { Text("Later") }
                TextButton(onClick = vm::installUpdate) { Text("Download") }
            }
            vm.updateStatus?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp, end = 12.dp))
            }
        }
    }
}

@Composable
private fun ModelPicker(vm: ChatViewModel) {
    var expanded by remember { mutableStateOf(false) }
    val main = vm.models.firstOrNull { it.id == vm.selectedModel }?.name
        ?: vm.selectedModel.ifBlank { "Select model" }
    // While comparing, show both: "Model A vs Model B".
    val label = vm.compareModel?.let { c -> "$main vs ${vm.modelInfo(c)?.name ?: c}" } ?: main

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
            // Favourites first (starred here or pinned in the web UI).
            vm.sortedModels.forEach { model ->
                val starred = model.id in vm.pinnedModels
                DropdownMenuItem(
                    text = { Text(model.name) },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ModelBadges(model)
                            IconButton(onClick = { vm.togglePinnedModel(model.id) }, modifier = Modifier.size(36.dp)) {
                                Icon(
                                    Icons.Default.Star,
                                    contentDescription = if (starred) "Remove from favourites" else "Add to favourites",
                                    tint = if (starred) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    },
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
    vm: ChatViewModel,
    msg: ChatMessage,
    highlight: String? = null,
    onRetry: (() -> Unit)?,
    actionsEnabled: Boolean,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onVersion: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (msg.images.isNotEmpty()) MessageImages(vm, msg.images)
        if (msg.fileNames.isNotEmpty()) FileNames(msg.fileNames)
        if (msg.content.isNotBlank()) Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            SelectionContainer {
                Text(
                    text = highlightMatches(msg.content, highlight, MaterialTheme.colorScheme.tertiaryContainer),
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
        if (onRetry != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp),
                ) {
                    Text(
                        "No reply received",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    TextButton(onClick = onRetry) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  Retry")
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantMessage(
    msg: ChatMessage,
    vm: ChatViewModel? = null,
    live: Boolean,
    actionsEnabled: Boolean,
    onCopy: () -> Unit = {},
    onRegenerate: () -> Unit = {},
    onVersion: (Int) -> Unit = {},
    followUps: List<String> = emptyList(),
    onFollowUp: (String) -> Unit = {},
    onRate: (Int) -> Unit = {},
    canRate: Boolean = false,
) {
    var infoOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(end = 8.dp)) {
        msg.modelName?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        msg.thinking?.let { ThinkingSection(it, msg.thinkingSeconds) }
        if (vm != null && msg.images.isNotEmpty()) MessageImages(vm, msg.images)
        if (live && msg.content.isEmpty()) {
            if (msg.thinking == null) {
                Text("…", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (msg.content.isNotEmpty()) {
            ReplyContent(msg.content, Modifier.fillMaxWidth(), complete = !live)
        }
        SourcesRow(msg.sources)
        if (actionsEnabled && !live) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallAction(CopyIcon, "Copy", onCopy)
                if (vm != null && msg.content.isNotBlank()) {
                    val speaking = vm.speakingId == msg.id
                    SmallAction(if (speaking) StopIcon else SpeakerIcon, if (speaking) "Stop reading" else "Read aloud") { vm.speak(msg) }
                }
                SmallAction(Icons.Default.Refresh, "Regenerate", onRegenerate)
                if (canRate) {
                    RateButton(up = true, selected = msg.rating == 1) { onRate(1) }
                    RateButton(up = false, selected = msg.rating == -1) { onRate(-1) }
                }
                SmallAction(Icons.Default.Info, "Reply details") { infoOpen = true }
                VersionSwitcher(msg, onVersion)
            }
        }
        if (infoOpen) ReplyInfoDialog(msg, onDismiss = { infoOpen = false })
        if (followUps.isNotEmpty()) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                followUps.forEach { question ->
                    SuggestionChip(
                        onClick = { onFollowUp(question) },
                        label = { Text(question, style = MaterialTheme.typography.bodyMedium) },
                    )
                }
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

/** Marks every occurrence of [query] in [text] (for Find in chat). */
private fun highlightMatches(text: String, query: String?, color: Color): AnnotatedString {
    if (query.isNullOrBlank()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var start = text.indexOf(query, ignoreCase = true)
        while (start >= 0) {
            addStyle(SpanStyle(background = color), start, start + query.length)
            start = text.indexOf(query, start + query.length, ignoreCase = true)
        }
    }
}

/** The search bar shown in place of the title while finding in a chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FindBar(
    query: String,
    onQuery: (String) -> Unit,
    position: Int?,
    total: Int,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Find in chat") },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotBlank()) {
                Text(
                    if (position == null) "None" else "$position of $total",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Up = older messages, down = newer, like scrolling the chat.
            IconButton(onClick = onOlder, enabled = position != null && position < total) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Older match")
            }
            IconButton(onClick = onNewer, enabled = position != null && position > 1) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Newer match")
            }
        },
    )
}
