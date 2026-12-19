package com.example.openwebuichat.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.FunctionInfo
import com.example.openwebuichat.WorkspaceKind

/** Open WebUI's Functions, like Admin Panel → Functions: grouped by type, with on/off switches. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FunctionsScreen(vm: ChatViewModel, onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.loadFunctions() }
    LaunchedEffect(vm.error) {
        vm.error?.let {
            snackbar.showSnackbar(it)
            vm.error = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Functions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (vm.functionsLoading) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = vm::loadFunctions) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val functions = vm.functions
        when {
            functions.isEmpty() && vm.functionsLoading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            functions.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        vm.functionsError ?: "No functions on this server. An admin can add them in Open WebUI under " +
                            "Admin Panel → Functions, or Functions may be turned off on the server.",
                        textAlign = TextAlign.Center,
                        color = if (vm.functionsError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (vm.functionsError != null) TextButton(onClick = vm::loadFunctions) { Text("Try again") }
                    if (vm.functionsError == null && vm.canManageFunctions) {
                        Spacer(Modifier.size(16.dp))
                        ImportExportButtons(vm, WorkspaceKind.FUNCTIONS)
                    }
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "summary") {
                    val on = functions.count { it.isActive }
                    Column {
                        Text(
                            "$on of ${functions.size} enabled",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (vm.canManageFunctions) {
                            Spacer(Modifier.size(8.dp))
                            ImportExportButtons(vm, WorkspaceKind.FUNCTIONS)
                        }
                        if (!vm.canManageFunctions) {
                            Text(
                                "Only Open WebUI admins can turn functions on or off.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                TYPE_ORDER.forEach { (type, heading, explanation) ->
                    val group = functions.filter { it.type == type }.sortedWith(compareBy({ !it.isActive }, { it.name.lowercase() }))
                    if (group.isNotEmpty()) {
                        item(key = "header-$type") { GroupHeader(heading, explanation) }
                        items(group, key = { it.id }) { f -> FunctionCard(vm, f) }
                    }
                }
                val others = functions.filter { f -> TYPE_ORDER.none { it.first == f.type } }
                if (others.isNotEmpty()) {
                    item(key = "header-other") { GroupHeader("Other", "") }
                    items(others, key = { it.id }) { f -> FunctionCard(vm, f) }
                }
            }
        }
    }
}

private val TYPE_ORDER = listOf(
    Triple("pipe", "Pipes", "Add their own models to the model list."),
    Triple("filter", "Filters", "Change messages on the way to or from the model."),
    Triple("action", "Actions", "Add buttons to replies in the web UI."),
)

@Composable
private fun GroupHeader(title: String, explanation: String) {
    Column(Modifier.padding(top = 12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (explanation.isNotEmpty()) {
            Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FunctionCard(vm: ChatViewModel, f: FunctionInfo) {
    var settingsFor by remember { mutableStateOf<Boolean?>(null) } // true = my settings, false = admin settings
    val busy = f.id in vm.functionsBusy
    val canChange = vm.canManageFunctions && !busy
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (f.isActive) MaterialTheme.colorScheme.surfaceContainerHigh
            else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            f.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.size(8.dp))
                        StatusBadge(f.isActive)
                    }
                    if (f.description.isNotBlank()) {
                        Text(
                            f.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (busy) {
                    CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(20.dp), strokeWidth = 2.dp)
                } else {
                    Switch(
                        checked = f.isActive,
                        onCheckedChange = { vm.toggleFunction(f.id, global = false) },
                        enabled = canChange,
                    )
                }
            }
            // Filters and actions can apply to every model ("global") instead of chosen ones.
            if (f.type == "filter" || f.type == "action") {
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Global", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (f.isGlobal) "Applies to all models" else "Only for models it's added to",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = f.isGlobal,
                        onCheckedChange = { vm.toggleFunction(f.id, global = true) },
                        enabled = canChange,
                    )
                }
            }
            Row {
                if (vm.canManageFunctions) TextButton(onClick = { settingsFor = false }) { Text("Settings") }
                TextButton(onClick = { settingsFor = true }) { Text("My settings") }
            }
        }
    }
    settingsFor?.let { user -> ValvesDialog(vm, f, user, onDismiss = { settingsFor = null }) }
}

/**
 * A Function's settings ("valves"), as a form built from the schema Open WebUI sends.
 * [user] = your own settings; otherwise the admin settings that apply to everyone.
 */
@Composable
internal fun ValvesDialog(vm: ChatViewModel, f: FunctionInfo, user: Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ValvesState>(ValvesState.Loading) }
    val text = remember { mutableStateMapOf<String, String>() }
    val toggles = remember { mutableStateMapOf<String, Boolean>() }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(f.id, user) {
        state = vm.loadValves(f.id, user).fold(
            onSuccess = { result ->
                if (result == null) ValvesState.None
                else {
                    val fields = valveFields(result.first)
                    val values = result.second
                    fields.forEach { field ->
                        val v = if (values.has(field.key) && !values.isNull(field.key)) values.get(field.key) else null
                        if (field.type == "boolean") toggles[field.key] = (v as? Boolean) ?: (field.default as? Boolean) ?: false
                        else text[field.key] = v?.toString().orEmpty()
                    }
                    if (fields.isEmpty()) ValvesState.None else ValvesState.Form(fields)
                }
            },
            onFailure = { ValvesState.Failed(it.message ?: "Couldn't load settings") },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text((if (user) "My settings — " else "Settings — ") + f.name) },
        text = {
            when (val st = state) {
                ValvesState.Loading -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                ValvesState.None -> Text(
                    if (user) "This function has no personal settings." else "This function has no settings.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                is ValvesState.Failed -> Text(st.message, color = MaterialTheme.colorScheme.error)
                is ValvesState.Form -> LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text(
                            "Leave a box empty to use the function's default.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(st.fields, key = { it.key }) { field -> ValveField(field, text, toggles) }
                }
            }
        },
        confirmButton = {
            val form = state as? ValvesState.Form
            if (form != null) {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        val values = JSONObject()
                        form.fields.forEach { field -> valueFor(field, text[field.key], toggles[field.key])?.let { values.put(field.key, it) } }
                        vm.saveValves(f.id, user, values).fold(
                            onSuccess = { onDismiss() },
                            onFailure = { vm.error = "Couldn't save settings: ${it.message}" },
                        )
                        saving = false
                    }
                }) { Text(if (saving) "Saving…" else "Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private sealed interface ValvesState {
    data object Loading : ValvesState
    data object None : ValvesState
    data class Failed(val message: String) : ValvesState
    data class Form(val fields: List<ValveFieldSpec>) : ValvesState
}

/** One setting, from the JSON schema: its type, label, help text, choices and default. */
internal data class ValveFieldSpec(
    val key: String,
    val title: String,
    val description: String,
    val type: String,
    val choices: List<String>,
    val secret: Boolean,
    val default: Any?,
)

internal fun valveFields(schema: JSONObject): List<ValveFieldSpec> {
    val props = schema.optJSONObject("properties") ?: return emptyList()
    return props.keys().asSequence().mapNotNull { key ->
        val p = props.optJSONObject(key) ?: return@mapNotNull null
        // Optional settings come as anyOf: [{type: X}, {type: "null"}].
        val type = p.optString("type").ifEmpty {
            p.optJSONArray("anyOf")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("type") }.firstOrNull { it.isNotEmpty() && it != "null" }
            } ?: "string"
        }
        val choices = p.optJSONArray("enum")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val secret = p.optJSONObject("input")?.optString("type") == "password" ||
            listOf("key", "token", "secret", "password").any { key.lowercase().contains(it) }
        ValveFieldSpec(
            key = key,
            title = p.optString("title").ifEmpty { key },
            description = p.optString("description"),
            type = type,
            choices = choices,
            secret = secret,
            default = if (p.has("default") && !p.isNull("default")) p.get("default") else null,
        )
    }.toList()
}

/** The value to send for a field, or null to leave it out (= the default). */
internal fun valueFor(field: ValveFieldSpec, text: String?, toggle: Boolean?): Any? {
    if (field.type == "boolean") return toggle ?: false
    val t = text?.trim().orEmpty()
    if (t.isEmpty()) return null
    return when (field.type) {
        "integer" -> t.toLongOrNull() ?: t
        "number" -> t.toDoubleOrNull() ?: t
        "array" -> runCatching { JSONArray(t) }.getOrElse { JSONArray(t.split(',').map { it.trim() }.filter { it.isNotEmpty() }) }
        "object" -> runCatching { JSONObject(t) }.getOrElse { t }
        else -> t
    }
}

@Composable
private fun ValveField(field: ValveFieldSpec, text: MutableMap<String, String>, toggles: MutableMap<String, Boolean>) {
    Column {
        if (field.type == "boolean") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(field.title, modifier = Modifier.weight(1f))
                Switch(checked = toggles[field.key] == true, onCheckedChange = { toggles[field.key] = it })
            }
        } else if (field.choices.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Text(field.title, style = MaterialTheme.typography.bodyMedium)
            Box {
                TextButton(onClick = { open = true }) {
                    Text(text[field.key].orEmpty().ifEmpty { "Default" + (field.default?.let { " ($it)" } ?: "") })
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text("Default") }, onClick = { text[field.key] = ""; open = false })
                    field.choices.forEach { choice ->
                        DropdownMenuItem(text = { Text(choice) }, onClick = { text[field.key] = choice; open = false })
                    }
                }
            }
        } else {
            var show by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = text[field.key].orEmpty(),
                onValueChange = { text[field.key] = it },
                label = { Text(field.title) },
                placeholder = { field.default?.let { Text("Default: $it", maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                singleLine = field.type != "object" && field.type != "array",
                visualTransformation = if (field.secret && !show) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (field.type) {
                        "integer" -> KeyboardType.Number
                        "number" -> KeyboardType.Decimal
                        else -> if (field.secret) KeyboardType.Password else KeyboardType.Text
                    },
                ),
                trailingIcon = if (field.secret) ({ TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } }) else null,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (field.description.isNotBlank()) {
            Text(field.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatusBadge(active: Boolean) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            if (active) "Enabled" else "Off",
            style = MaterialTheme.typography.labelSmall,
            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
