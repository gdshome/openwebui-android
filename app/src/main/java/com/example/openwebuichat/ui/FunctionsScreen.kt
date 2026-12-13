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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.FunctionInfo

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
