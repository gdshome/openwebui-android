package com.example.openwebuichat.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.AppLock
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.FunctionInfo
import com.example.openwebuichat.WorkspaceItem
import com.example.openwebuichat.WorkspaceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WORKSPACE_TABS = listOf(
    WorkspaceKind.MODELS, WorkspaceKind.KNOWLEDGE, WorkspaceKind.PROMPTS, WorkspaceKind.TOOLS, WorkspaceKind.FUNCTIONS,
)

/** Open WebUI's Workspace: models, knowledge, prompts, tools and functions, with JSON import and export. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(vm: ChatViewModel, onBack: () -> Unit, initialKind: WorkspaceKind = WorkspaceKind.MODELS) {
    var tab by rememberSaveable { mutableStateOf(WORKSPACE_TABS.indexOf(initialKind).coerceAtLeast(0)) }
    val snackbar = remember { SnackbarHostState() }
    val kind = WORKSPACE_TABS[tab]
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    LaunchedEffect(vm.error) {
        vm.error?.let {
            snackbar.showSnackbar(it)
            vm.error = null
        }
    }

    editing?.let { target ->
        WorkspaceEditor(vm, target, onClose = { editing = null })
        return
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Workspace") },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    },
                    actions = {
                        if (kind in vm.workspaceLoading) {
                            CircularProgressIndicator(Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(onClick = { vm.loadWorkspace(kind) }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                        }
                    },
                )
                ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                    WORKSPACE_TABS.forEachIndexed { i, k ->
                        Tab(selected = tab == i, onClick = { tab = i }, text = { Text(k.label) })
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            WorkspaceList(vm, kind, onEdit = { item -> editing = EditTarget(kind, item) })
        }
    }
}

@Composable
private fun WorkspaceList(vm: ChatViewModel, kind: WorkspaceKind, onEdit: (WorkspaceItem?) -> Unit) {
    LaunchedEffect(kind) { if (vm.workspaceItems[kind] == null) vm.loadWorkspace(kind) }
    var filter by remember(kind) { mutableStateOf("") }
    var deleting by remember { mutableStateOf<WorkspaceItem?>(null) }
    var creatingKnowledge by remember { mutableStateOf(false) }
    val saveJson = rememberJsonSaver(vm)

    val all = vm.workspaceItems[kind].orEmpty()
    val shown = if (filter.isBlank()) all else all.filter {
        it.name.contains(filter, true) || it.subtitle.contains(filter, true) || it.description.contains(filter, true)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(explanation(kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (kind == WorkspaceKind.KNOWLEDGE) {
                        OutlinedButton(onClick = { creatingKnowledge = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" New knowledge base")
                        }
                    } else {
                        OutlinedButton(onClick = { onEdit(null) }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(" New")
                        }
                    }
                }
                if (kind != WorkspaceKind.KNOWLEDGE) {
                    ImportExportButtons(vm, kind)
                }
                if (all.size > 5) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text("Filter ${kind.label.lowercase()}") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        val error = vm.workspaceErrors[kind]
        when {
            error != null -> item(key = "error") {
                Text(error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
            }
            kind in vm.workspaceLoading && all.isEmpty() -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            all.isEmpty() -> item(key = "empty") {
                Text(
                    "No ${kind.label.lowercase()} yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                )
            }
        }
        items(shown, key = { it.id }) { item ->
            WorkspaceCard(
                vm = vm,
                kind = kind,
                item = item,
                onExport = { saveJson(kind, item.id, "${kind.fileName.removeSuffix("s")}-${safeName(item.name)}-export.json") },
                onDelete = { deleting = item },
                onEdit = { onEdit(item) },
            )
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${item.name}?") },
            text = {
                Text(
                    "It's deleted from Open WebUI for everyone who uses it. This can't be undone" +
                        if (kind != WorkspaceKind.KNOWLEDGE) " — export it first if you might want it back." else ".",
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.deleteWorkspaceItem(kind, item); deleting = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }

    if (creatingKnowledge) {
        var name by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creatingKnowledge = false },
            title = { Text("New knowledge base") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("What it's for") }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Add documents to it in the web UI, or attach files in a chat.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    vm.createKnowledgeBase(name, description)
                    creatingKnowledge = false
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { creatingKnowledge = false }) { Text("Cancel") } },
        )
    }
}

private fun explanation(kind: WorkspaceKind) = when (kind) {
    WorkspaceKind.MODELS -> "Your custom models: a base model with its own name, system prompt, knowledge or tools."
    WorkspaceKind.KNOWLEDGE -> "Collections of documents that models can answer from (attach with ＋ → Knowledge…)."
    WorkspaceKind.PROMPTS -> "Saved prompts, used by typing / in the message box."
    WorkspaceKind.TOOLS -> "Python tools that models can call, e.g. to look things up."
    WorkspaceKind.FUNCTIONS -> "Server add-ons (admins): pipes add models, filters change messages, actions add buttons. " +
        "Global filters and actions apply to every model."
}

@Composable
private fun WorkspaceCard(
    vm: ChatViewModel,
    kind: WorkspaceKind,
    item: WorkspaceItem,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var valvesFor by remember { mutableStateOf<Boolean?>(null) } // functions: true = my settings, false = admin settings
    Card(
        onClick = onEdit,
        colors = CardDefaults.cardColors(
            containerColor = if (item.active == false) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.subtitle.isNotBlank()) {
                    Text(item.subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (item.description.isNotBlank()) {
                    Text(
                        item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            item.active?.let { on ->
                Switch(
                    checked = on,
                    onCheckedChange = {
                        if (kind == WorkspaceKind.FUNCTIONS) vm.toggleWorkspaceFunction(item, global = false)
                        else vm.toggleWorkspaceModel(item)
                    },
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Options") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menuOpen = false; onEdit() })
                    if (kind == WorkspaceKind.FUNCTIONS) {
                        DropdownMenuItem(text = { Text("Settings") }, onClick = { menuOpen = false; valvesFor = false })
                        DropdownMenuItem(text = { Text("My settings") }, onClick = { menuOpen = false; valvesFor = true })
                    }
                    if (kind != WorkspaceKind.KNOWLEDGE) {
                        DropdownMenuItem(text = { Text("Export JSON") }, onClick = { menuOpen = false; onExport() })
                    }
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
        // Filters and actions can apply to every model ("global").
        item.global?.let { isGlobal ->
            Row(Modifier.padding(start = 16.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (isGlobal) "Global — applies to all models" else "Only for models it's added to",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = isGlobal, onCheckedChange = { vm.toggleWorkspaceFunction(item, global = true) })
            }
        }
    }
    valvesFor?.let { user ->
        ValvesDialog(
            vm,
            FunctionInfo(item.id, item.name, item.raw.optString("type"), item.description, item.active == true, item.global == true),
            user,
            onDismiss = { valvesFor = null },
        )
    }
}

/** Import and Export buttons for a kind of item (Workspace tabs and the Functions page). */
@Composable
internal fun ImportExportButtons(vm: ChatViewModel, kind: WorkspaceKind) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saveJson = rememberJsonSaver(vm)
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val text = try { readText(context, uri) } catch (e: Exception) { null }
            if (text == null) vm.error = "Couldn't read that file." else vm.importWorkspaceJson(kind, text)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            AppLock.returningFromPicker = true
            openFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
        }) { Text("Import JSON") }
        OutlinedButton(onClick = {
            saveJson(kind, null, "${kind.fileName}-export-${System.currentTimeMillis()}.json")
        }) { Text("Export JSON") }
    }
}

/**
 * Returns a function that fetches an export from the server and asks where to save it
 * (Downloads, Drive, …) with Android's file picker.
 */
@Composable
private fun rememberJsonSaver(vm: ChatViewModel): (WorkspaceKind, String?, String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<String?>(null) }
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = pending
        pending = null
        if (uri != null && json != null) scope.launch {
            vm.error = try {
                writeText(context, uri, json)
                "Exported."
            } catch (e: Exception) {
                "Couldn't save the file: ${e.message}"
            }
        }
    }
    return { kind, onlyId, fileName ->
        scope.launch {
            vm.exportWorkspaceJson(kind, onlyId).fold(
                onSuccess = { json ->
                    pending = json
                    AppLock.returningFromPicker = true
                    createFile.launch(fileName)
                },
                onFailure = { vm.error = "Export failed: ${it.message}" },
            )
        }
    }
}

private fun safeName(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "item" }

private suspend fun readText(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Can't open file")
}

private suspend fun writeText(context: Context, uri: Uri, text: String) = withContext(Dispatchers.IO) {
    context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) } ?: error("Can't write file")
}
