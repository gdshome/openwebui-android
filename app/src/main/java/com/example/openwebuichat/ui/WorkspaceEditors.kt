package com.example.openwebuichat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.openwebuichat.AppLock
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.FunctionInfo
import com.example.openwebuichat.WorkspaceItem
import com.example.openwebuichat.WorkspaceKind
import com.example.openwebuichat.str
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** What to edit: an existing item, or a new one when [item] is null. */
internal data class EditTarget(val kind: WorkspaceKind, val item: WorkspaceItem?)

@Composable
internal fun WorkspaceEditor(vm: ChatViewModel, target: EditTarget, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    when (target.kind) {
        WorkspaceKind.MODELS -> ModelEditor(vm, target.item, onClose)
        WorkspaceKind.PROMPTS -> PromptEditor(vm, target.item, onClose)
        WorkspaceKind.TOOLS -> ToolEditor(vm, target.item, onClose)
        WorkspaceKind.KNOWLEDGE -> target.item?.let { KnowledgeEditor(vm, it, onClose) }
        WorkspaceKind.FUNCTIONS -> FunctionEditor(vm, target.item, onClose)
    }
}

/** Loads the full item for editing (null while loading; an empty object for a new item). */
@Composable
private fun rememberFullItem(vm: ChatViewModel, kind: WorkspaceKind, item: WorkspaceItem?, onError: (String) -> Unit): JSONObject? {
    var raw by remember { mutableStateOf<JSONObject?>(if (item == null) JSONObject() else null) }
    LaunchedEffect(item?.id) {
        if (item != null) {
            vm.loadWorkspaceItem(kind, item).fold(onSuccess = { raw = it }, onFailure = { onError(it.message ?: "Couldn't load") })
        }
    }
    return raw
}

/** Top bar with back and Save; the body scrolls and stays above the keyboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorScaffold(
    title: String,
    loading: Boolean,
    saving: Boolean,
    canSave: Boolean,
    error: String?,
    onSave: () -> Unit,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    if (saving) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(20.dp), strokeWidth = 2.dp)
                    else TextButton(onClick = onSave, enabled = canSave && !loading) { Text("Save") }
                },
            )
        },
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp))
                else CircularProgressIndicator()
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                content()
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** "My Model" → "my-model" (ids can't contain spaces). */
private fun slug(name: String, separator: String = "-") =
    name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), separator).trim(separator[0])

// ---------- Models ----------

private val CAPABILITIES = listOf(
    "vision" to "Vision — can see images",
    "file_upload" to "File upload",
    "web_search" to "Web search",
    "image_generation" to "Image generation",
    "code_interpreter" to "Code interpreter",
    "citations" to "Citations",
)

@Composable
private fun ModelEditor(vm: ChatViewModel, item: WorkspaceItem?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val raw = rememberFullItem(vm, WorkspaceKind.MODELS, item) { error = it }
    val isNew = item == null
    LaunchedEffect(Unit) { vm.loadTools(); vm.loadKnowledge(); vm.loadFunctions() }

    // Fields start from the loaded model (and reset once it arrives).
    val meta = raw?.optJSONObject("meta") ?: JSONObject()
    val params = raw?.optJSONObject("params") ?: JSONObject()
    var name by remember(raw) { mutableStateOf(raw?.str("name").orEmpty()) }
    var id by remember(raw) { mutableStateOf(raw?.str("id").orEmpty()) }
    var idEdited by remember(raw) { mutableStateOf(!isNew) }
    var base by remember(raw) { mutableStateOf(raw?.str("base_model_id") ?: vm.selectedModel) }
    var description by remember(raw) { mutableStateOf(meta.str("description").orEmpty()) }
    var system by remember(raw) { mutableStateOf(params.str("system").orEmpty()) }
    var customTemp by remember(raw) { mutableStateOf(params.has("temperature") && !params.isNull("temperature")) }
    var temperature by remember(raw) { mutableStateOf(params.optDouble("temperature", 0.8).toFloat()) }
    val caps = remember(raw) {
        mutableStateMapOf<String, Boolean>().apply {
            val c = meta.optJSONObject("capabilities")
            // Like the web UI, a capability that isn't set counts as on.
            CAPABILITIES.forEach { (key, _) -> put(key, c?.optBoolean(key, true) ?: true) }
        }
    }
    val toolIds = remember(raw) {
        mutableStateListOf<String>().apply {
            meta.optJSONArray("toolIds")?.let { a -> for (i in 0 until a.length()) add(a.optString(i)) }
        }
    }
    fun idList(key: String) = mutableStateListOf<String>().apply {
        meta.optJSONArray(key)?.let { a -> for (i in 0 until a.length()) add(a.optString(i)) }
    }
    val filterIds = remember(raw) { idList("filterIds") }
    val defaultFilterIds = remember(raw) { idList("defaultFilterIds") }
    val actionIds = remember(raw) { idList("actionIds") }
    val knowledgeIds = remember(raw) {
        mutableStateListOf<String>().apply {
            meta.optJSONArray("knowledge")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.str("id")?.let { add(it) } }
        }
    }
    // A new model's ID follows its name until you change the ID yourself.
    val modelId = if (isNew && !idEdited) slug(name) else id
    val canSave = name.isNotBlank() && modelId.isNotBlank() && !modelId.contains(' ')

    EditorScaffold(
        title = if (isNew) "New model" else "Edit ${item?.name}",
        loading = raw == null,
        saving = saving,
        canSave = canSave,
        error = error,
        onClose = onClose,
        onSave = {
            val r = raw ?: return@EditorScaffold
            saving = true
            error = null
            // Start from the full model so settings made in the web UI are kept.
            val m = JSONObject(r.toString())
            m.put("id", modelId.trim()).put("name", name.trim())
            m.put("base_model_id", base.ifBlank { null } ?: JSONObject.NULL)
            val newMeta = m.optJSONObject("meta") ?: JSONObject().also { m.put("meta", it) }
            newMeta.put("description", description.trim())
            if (!newMeta.has("profile_image_url")) newMeta.put("profile_image_url", "/static/favicon.png")
            newMeta.put("capabilities", JSONObject().apply { caps.forEach { (k, v) -> put(k, v) } })
            newMeta.put("toolIds", JSONArray(toolIds.toList()))
            // Like the web UI: empty lists are left out.
            fun putIds(key: String, ids: List<String>) {
                if (ids.isEmpty()) newMeta.remove(key) else newMeta.put(key, JSONArray(ids))
            }
            putIds("filterIds", filterIds.toList())
            putIds("defaultFilterIds", defaultFilterIds.filter { it in filterIds })
            putIds("actionIds", actionIds.toList())
            val oldKnowledge = meta.optJSONArray("knowledge")
            newMeta.put("knowledge", JSONArray().apply {
                knowledgeIds.forEach { kid ->
                    val kept = oldKnowledge?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.str("id") == kid } }
                    val known = vm.knowledge.firstOrNull { it.id == kid }
                    put(kept ?: JSONObject().put("id", kid).put("name", known?.name ?: kid)
                        .put("description", known?.description.orEmpty()).put("type", "collection"))
                }
            })
            val newParams = m.optJSONObject("params") ?: JSONObject().also { m.put("params", it) }
            if (system.isBlank()) newParams.remove("system") else newParams.put("system", system)
            if (customTemp) newParams.put("temperature", ((temperature * 10).roundToInt() / 10.0)) else newParams.remove("temperature")
            scope.launch {
                vm.saveWorkspaceModel(m, isNew).fold(onSuccess = { onClose() }, onFailure = { error = "Couldn't save: ${it.message}" })
                saving = false
            }
        },
    ) {
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (isNew) {
            OutlinedTextField(
                value = modelId,
                onValueChange = { id = it.replace(" ", "-"); idEdited = true },
                label = { Text("Model ID") },
                supportingText = { Text("Used to refer to the model; can't be changed later.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Hint("ID: $id")
        }
        BaseModelPicker(vm, current = base, exclude = modelId, onPick = { base = it })
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())

        Section("System prompt")
        OutlinedTextField(
            value = system,
            onValueChange = { system = it },
            placeholder = { Text("e.g. You are a friendly tutor who explains simply.") },
            minLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Temperature")
                Hint(if (customTemp) String.format(Locale.UK, "%.1f", temperature) else "Base model's default")
            }
            Switch(checked = customTemp, onCheckedChange = { customTemp = it })
        }
        if (customTemp) Slider(value = temperature, onValueChange = { temperature = it }, valueRange = 0f..2f, steps = 19)

        Section("Knowledge")
        Hint("The model answers from these knowledge bases in every chat.")
        if (vm.knowledge.isEmpty()) Hint(if (vm.knowledgeLoading) "Loading…" else "No knowledge bases.")
        vm.knowledge.forEach { k ->
            CheckRow(k.name, k.id in knowledgeIds) { on -> if (on) knowledgeIds.add(k.id) else knowledgeIds.remove(k.id) }
        }

        Section("Tools")
        Hint("Tools the model can use.")
        if (vm.tools.isEmpty()) Hint(if (vm.toolsLoading) "Loading…" else "No tools.")
        vm.tools.forEach { t ->
            CheckRow(t.name, t.id in toolIds) { on -> if (on) toolIds.add(t.id) else toolIds.remove(t.id) }
        }

        val filters = vm.functions.filter { it.type == "filter" }
        val actions = vm.functions.filter { it.type == "action" }
        if (filters.isEmpty() && actions.isEmpty()) {
            Section("Filters and actions")
            Hint(
                when {
                    vm.functionsLoading -> "Loading…"
                    vm.functionsError != null -> vm.functionsError.orEmpty()
                    else -> "No filter or action functions. Add them in the Functions tab."
                },
            )
        }
        if (filters.isNotEmpty()) {
            Section("Filters")
            Hint("Functions that change messages before or after the model replies.")
            filters.forEach { f ->
                val on = f.id in filterIds
                FunctionRow(f, checked = on || f.isGlobal, enabled = !f.isGlobal) { c ->
                    if (c) filterIds.add(f.id) else { filterIds.remove(f.id); defaultFilterIds.remove(f.id) }
                }
                // A switchable filter can start on in new chats.
                if (on && f.toggleable && !f.isGlobal) {
                    Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("On by default in chats", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = f.id in defaultFilterIds,
                            onCheckedChange = { d -> if (d) defaultFilterIds.add(f.id) else defaultFilterIds.remove(f.id) },
                        )
                    }
                }
            }
        }
        if (actions.isNotEmpty()) {
            Section("Actions")
            Hint("Buttons shown under this model's replies.")
            actions.forEach { a ->
                FunctionRow(a, checked = a.id in actionIds || a.isGlobal, enabled = !a.isGlobal) { c ->
                    if (c) actionIds.add(a.id) else actionIds.remove(a.id)
                }
            }
        }

        Section("Capabilities")
        CAPABILITIES.forEach { (key, label) ->
            CheckRow(label, caps[key] == true) { caps[key] = it }
        }
    }
}

/** A filter or action to tick for a model, with notes when it's global or switched off. */
@Composable
private fun FunctionRow(f: FunctionInfo, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(f.name)
            val notes = buildList {
                if (f.isGlobal) add("Global — already applies to every model")
                if (!f.isActive) add("Switched off in Functions")
            }
            if (notes.isNotEmpty()) Hint(notes.joinToString(" · "))
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label)
    }
}

@Composable
private fun BaseModelPicker(vm: ChatViewModel, current: String, exclude: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Hint("Base model")
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(vm.modelInfo(current)?.name ?: current.ifBlank { "Choose a model" }, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                vm.sortedModels.filter { it.id != exclude }.forEach { m ->
                    DropdownMenuItem(text = { Text(m.name) }, onClick = { onPick(m.id); open = false })
                }
            }
        }
    }
}

// ---------- Prompts ----------

@Composable
private fun PromptEditor(vm: ChatViewModel, item: WorkspaceItem?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val raw = rememberFullItem(vm, WorkspaceKind.PROMPTS, item) { error = it }
    var command by remember(raw) { mutableStateOf(raw?.str("command")?.removePrefix("/").orEmpty()) }
    var name by remember(raw) { mutableStateOf(raw?.str("name") ?: raw?.str("title").orEmpty()) }
    var content by remember(raw) { mutableStateOf(raw?.str("content").orEmpty()) }
    val canSave = command.isNotBlank() && !command.contains(' ') && content.isNotBlank()

    EditorScaffold(
        title = if (item == null) "New prompt" else "Edit /${command.ifBlank { item.subtitle.removePrefix("/") }}",
        loading = raw == null,
        saving = saving,
        canSave = canSave,
        error = error,
        onClose = onClose,
        onSave = {
            saving = true
            error = null
            scope.launch {
                vm.saveWorkspacePrompt(
                    // Newer servers have prompt ids; older ones only commands (then the id is the command).
                    id = raw?.str("id") ?: item?.let { if (it.subtitle.removePrefix("/") != it.id) it.id else null },
                    oldCommand = item?.subtitle,
                    command = command.trim(),
                    name = name.trim().ifBlank { command.trim() },
                    content = content,
                    tags = raw?.optJSONArray("tags"),
                ).fold(onSuccess = { onClose() }, onFailure = { error = "Couldn't save: ${it.message}" })
                saving = false
            }
        },
    ) {
        OutlinedTextField(
            value = command,
            onValueChange = { command = it.replace(" ", "-").removePrefix("/") },
            label = { Text("Command") },
            prefix = { Text("/") },
            supportingText = { Text("Type /$command in a chat to use it.") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = content,
            onValueChange = { content = it },
            label = { Text("Prompt") },
            minLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )
        Hint("You can use {{CLIPBOARD}}, {{CURRENT_DATE}}, {{CURRENT_TIME}} and {{USER_NAME}}, as in the web UI.")
    }
}

// ---------- Tools ----------

/** Starting code for a new tool (the web UI's format: a docstring header and a Tools class). */
private val TOOL_TEMPLATE = """
QQQ
title: My Tool
description: What this tool does
QQQ


class Tools:
    def __init__(self):
        pass

    def get_current_time(self) -> str:
        QQQ
        Get the current date and time.
        QQQ
        from datetime import datetime

        return datetime.now().strftime("%A %d %B %Y, %H:%M")
""".trimStart().replace("QQQ", "\"\"\"")

@Composable
private fun ToolEditor(vm: ChatViewModel, item: WorkspaceItem?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val raw = rememberFullItem(vm, WorkspaceKind.TOOLS, item) { error = it }
    val isNew = item == null
    var name by remember(raw) { mutableStateOf(raw?.str("name").orEmpty()) }
    var id by remember(raw) { mutableStateOf(raw?.str("id").orEmpty()) }
    var idEdited by remember(raw) { mutableStateOf(!isNew) }
    var description by remember(raw) { mutableStateOf(raw?.optJSONObject("meta")?.str("description").orEmpty()) }
    var code by remember(raw) { mutableStateOf(raw?.str("content") ?: if (isNew) TOOL_TEMPLATE else "") }
    // A new tool's ID follows its name until you change the ID yourself.
    val toolId = if (isNew && !idEdited) slug(name, "_") else id
    val canSave = name.isNotBlank() && Regex("^[a-zA-Z0-9_]+$").matches(toolId) && code.isNotBlank()

    EditorScaffold(
        title = if (isNew) "New tool" else "Edit ${item?.name}",
        loading = raw == null,
        saving = saving,
        canSave = canSave,
        error = error,
        onClose = onClose,
        onSave = {
            saving = true
            error = null
            scope.launch {
                vm.saveWorkspaceTool(toolId.trim(), name.trim(), description.trim(), code, raw?.optJSONObject("meta"), isNew)
                    .fold(onSuccess = { onClose() }, onFailure = { error = "Couldn't save: ${it.message}" })
                saving = false
            }
        },
    ) {
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (isNew) {
            OutlinedTextField(
                value = toolId,
                onValueChange = { id = it.replace(Regex("[^a-zA-Z0-9_]"), "_"); idEdited = true },
                label = { Text("Tool ID") },
                supportingText = { Text("Letters, numbers and _ only; can't be changed later.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Hint("ID: $id")
        }
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
        Section("Code (Python)")
        Hint("Runs on your server. Only add code you trust. The server checks it when you save.")
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            minLines = 18,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ---------- Functions ----------

/** Starting code for a new function: a filter, the most common kind (the web UI's format). */
private val FUNCTION_TEMPLATE = """
QQQ
title: My Filter
description: Changes messages on their way to and from the model
QQQ

from pydantic import BaseModel, Field


class Filter:
    class Valves(BaseModel):
        priority: int = Field(default=0, description="Order among filters (lower runs first)")

    def __init__(self):
        self.valves = self.Valves()

    def inlet(self, body: dict) -> dict:
        # Runs before the message goes to the model.
        return body

    def outlet(self, body: dict) -> dict:
        # Runs on the reply before it's shown.
        return body
""".trimStart().replace("QQQ", "\"\"\"")

@Composable
private fun FunctionEditor(vm: ChatViewModel, item: WorkspaceItem?, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val raw = rememberFullItem(vm, WorkspaceKind.FUNCTIONS, item) { error = it }
    val isNew = item == null
    var name by remember(raw) { mutableStateOf(raw?.str("name").orEmpty()) }
    var id by remember(raw) { mutableStateOf(raw?.str("id").orEmpty()) }
    var idEdited by remember(raw) { mutableStateOf(!isNew) }
    var description by remember(raw) { mutableStateOf(raw?.optJSONObject("meta")?.str("description").orEmpty()) }
    var code by remember(raw) { mutableStateOf(raw?.str("content") ?: if (isNew) FUNCTION_TEMPLATE else "") }
    // A new function's ID follows its name until you change the ID yourself.
    val functionId = if (isNew && !idEdited) slug(name, "_") else id
    val canSave = name.isNotBlank() && Regex("^[a-zA-Z0-9_]+$").matches(functionId) && code.isNotBlank()

    EditorScaffold(
        title = if (isNew) "New function" else "Edit ${item?.name}",
        loading = raw == null,
        saving = saving,
        canSave = canSave,
        error = error,
        onClose = onClose,
        onSave = {
            saving = true
            error = null
            scope.launch {
                vm.saveWorkspaceFunction(functionId.trim(), name.trim(), description.trim(), code, raw?.optJSONObject("meta"), isNew)
                    .fold(onSuccess = { onClose() }, onFailure = { error = "Couldn't save: ${it.message}" })
                saving = false
            }
        },
    ) {
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (isNew) {
            OutlinedTextField(
                value = functionId,
                onValueChange = { id = it.replace(Regex("[^a-zA-Z0-9_]"), "_"); idEdited = true },
                label = { Text("Function ID") },
                supportingText = { Text("Letters, numbers and _ only; can't be changed later.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Hint("ID: $id · ${raw?.str("type")?.replaceFirstChar { it.uppercase() } ?: "Function"}")
        }
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
        Section("Code (Python)")
        Hint(
            "Runs on your server for everyone, so only add code you trust. Its type (pipe, filter or action) " +
                "comes from the class in the code: Pipe, Filter or Action. New functions start switched off.",
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            minLines = 18,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ---------- Knowledge ----------

@Composable
private fun KnowledgeEditor(vm: ChatViewModel, item: WorkspaceItem, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(item.name) }
    var description by remember { mutableStateOf(item.description) }
    var files by remember { mutableStateOf<List<Triple<String, String, Long>>?>(null) }
    var uploading by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Triple<String, String, Long>?>(null) }

    suspend fun reloadFiles() {
        vm.knowledgeFiles(item.id).fold(onSuccess = { files = it }, onFailure = { error = "Couldn't load documents: ${it.message}"; files = emptyList() })
    }
    LaunchedEffect(item.id) { reloadFiles() }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            uris.forEachIndexed { i, uri ->
                uploading = "Adding ${i + 1} of ${uris.size}…"
                vm.addKnowledgeFile(item.id, uri).onFailure { error = "Couldn't add a document: ${it.message}" }
            }
            uploading = null
            reloadFiles()
        }
    }

    EditorScaffold(
        title = "Edit ${item.name}",
        loading = false,
        saving = saving,
        canSave = name.isNotBlank(),
        error = error,
        onClose = onClose,
        onSave = {
            saving = true
            error = null
            scope.launch {
                vm.saveWorkspaceKnowledge(item.id, name.trim(), description.trim())
                    .fold(onSuccess = { onClose() }, onFailure = { error = "Couldn't save: ${it.message}" })
                saving = false
            }
        },
    ) {
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())

        Section("Documents")
        Hint("Changes to documents take effect straight away; Save is for the name and description.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                enabled = uploading == null,
                onClick = {
                    AppLock.returningFromPicker = true
                    pickFiles.launch(arrayOf("*/*"))
                },
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Add documents")
            }
            uploading?.let {
                CircularProgressIndicator(Modifier.padding(start = 12.dp).size(18.dp), strokeWidth = 2.dp)
                Text("  $it", style = MaterialTheme.typography.bodySmall)
            }
        }
        when {
            files == null -> CircularProgressIndicator(Modifier.size(24.dp))
            files!!.isEmpty() -> Hint("No documents yet.")
            else -> files!!.forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("📄  ${file.second}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (file.third > 0) Hint(android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, file.third))
                    }
                    IconButton(onClick = { removing = file }) { Icon(Icons.Default.Delete, contentDescription = "Remove") }
                }
                HorizontalDivider()
            }
        }
    }

    removing?.let { file ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove document?") },
            text = { Text("“${file.second}” is removed from this knowledge base.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        vm.removeKnowledgeFile(item.id, file.first).onFailure { error = "Couldn't remove: ${it.message}" }
                        reloadFiles()
                    }
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}
