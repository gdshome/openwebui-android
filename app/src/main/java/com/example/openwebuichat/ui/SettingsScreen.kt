package com.example.openwebuichat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.example.openwebuichat.AppLock
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import com.example.openwebuichat.ServerProfile
import com.example.openwebuichat.ThemeMode
import kotlin.math.roundToInt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: ChatViewModel,
    canGoBack: Boolean,
    onDone: () -> Unit,
    appLockEnabled: Boolean = false,
    onAppLockChange: (Boolean) -> Unit = {},
    notificationsAllowed: Boolean = true,
    onNotificationsButton: () -> Unit = {},
) {
    // The form shows the server in use; switching servers reloads it.
    var name by rememberSaveable(vm.activeServerId) { mutableStateOf(vm.serverName) }
    var url by rememberSaveable(vm.activeServerId) { mutableStateOf(vm.baseUrl) }
    var key by rememberSaveable(vm.activeServerId) { mutableStateOf(vm.apiKey) }
    var removing by remember { mutableStateOf<ServerProfile?>(null) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val canSave = url.isNotBlank() && key.isNotBlank()
    val context = LocalContext.current
    val appVersion = remember {
        @Suppress("DEPRECATION")
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (canGoBack) "Settings" else "Connect to Open WebUI") },
                navigationIcon = {
                    if (canGoBack) {
                        IconButton(onClick = onDone) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---- Servers ----
            if (vm.servers.size > 1 || vm.isConfigured) {
                SectionTitle("Servers")
                vm.servers.forEach { server ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        RadioButton(selected = server.id == vm.activeServerId, onClick = { vm.switchServer(server.id) })
                        Column(Modifier.weight(1f)) {
                            Text(server.name.ifBlank { "New server" })
                            if (server.url.isNotBlank()) {
                                Text(server.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (vm.servers.size > 1) {
                            IconButton(onClick = { removing = server }) { Icon(Icons.Default.Delete, contentDescription = "Remove server") }
                        }
                    }
                }
                TextButton(onClick = vm::addServer) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Add another server")
                }
                HorizontalDivider()
                SectionTitle("This server")
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name (optional)") },
                placeholder = { Text("e.g. Home") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; status = null },
                label = { Text("Server URL") },
                placeholder = { Text("http://192.168.1.20:3000") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = key,
                onValueChange = { key = it; status = null },
                label = { Text("API key") },
                placeholder = { Text("sk-…") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Create a key in Open WebUI under Settings → Account → API Keys. " +
                    "If you don't see that option, an admin needs to enable API keys in Admin Settings.\n\n" +
                    "Running Open WebUI on this computer and testing in the Android emulator? Use http://10.0.2.2:3000.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = canSave && !testing,
                    onClick = {
                        scope.launch {
                            testing = true
                            status = vm.testConnection(url, key).fold(
                                onSuccess = { "✓ Connected — $it model(s) available" },
                                onFailure = { "✗ ${it.message ?: it.javaClass.simpleName}" },
                            )
                            testing = false
                        }
                    },
                ) { Text("Test connection") }

                Button(
                    enabled = canSave,
                    onClick = {
                        vm.saveSettings(url, key, name)
                        onDone()
                    },
                ) { Text("Save") }

                if (testing) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }

            status?.let {
                Text(
                    it,
                    color = if (it.startsWith("✓")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider(Modifier.padding(top = 8.dp))
            SectionTitle("Appearance")
            Text("Theme")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ThemeMode.SYSTEM to "Phone setting", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark").forEach { (mode, label) ->
                    FilterChip(selected = vm.themeMode == mode, onClick = { vm.setTheme(mode) }, label = { Text(label) })
                }
            }
            Text("Text size: ${(vm.textScale * 100).roundToInt()}%")
            Slider(
                value = vm.textScale,
                onValueChange = { vm.setTextSize((it * 20).roundToInt() / 20f) },
                valueRange = 0.85f..1.3f,
                steps = 8,
            )
            HorizontalDivider()
            SectionTitle("Notifications")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (notificationsAllowed) "Notifications are on" else "Notifications are off")
                    Text(
                        if (notificationsAllowed) "Change which ones show, their sound and the lock screen in Android's settings."
                        else "Without them you won't see “Generating reply…” or “Reply ready”. Replies still finish in the background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (notificationsAllowed) {
                    OutlinedButton(onClick = onNotificationsButton) { Text("Manage") }
                } else {
                    Button(onClick = onNotificationsButton) { Text("Turn on") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Notify when a reply is ready")
                    Text(
                        "When a reply finishes while you're in another app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = vm.replyNotifications && notificationsAllowed,
                    onCheckedChange = vm::changeReplyNotifications,
                    enabled = notificationsAllowed,
                )
            }
            Text(
                "Android always shows “Generating reply…” while a reply is being written in the background — " +
                    "it's what lets the reply keep going. You can hide it under Manage.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            SectionTitle("Chat")

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Suggest follow-up questions")
                    Text(
                        "Shows a few next questions under each reply, generated by your Open WebUI server " +
                            "(if follow-up generation is turned on there).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = vm.followUpsEnabled, onCheckedChange = vm::setFollowUps)
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            SectionTitle("Voice")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Use the server for voice input")
                    Text(
                        if (vm.serverVoiceInput) {
                            "The 🎤 button records you and your Open WebUI server turns it into text " +
                                "(it needs speech-to-text set up; the app asks for microphone access)."
                        } else {
                            "The 🎤 button uses your phone's speech recognition. Turn this on to use your " +
                                "Open WebUI server's speech-to-text instead."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = vm.serverVoiceInput, onCheckedChange = vm::changeServerVoiceInput)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Read aloud with the phone's voice")
                    Text(
                        if (vm.phoneVoice) {
                            "The 🔊 button under replies always uses your phone's text-to-speech voice."
                        } else {
                            "The 🔊 button under replies uses your Open WebUI server's voice, or the phone's " +
                                "voice if the server has none set up."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = vm.phoneVoice, onCheckedChange = vm::changePhoneVoice)
            }

            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            SectionTitle("Hidden folders")
            Text(
                "In the chat list, a folder's ⋮ → Hide folder keeps it and its chats out of the list, search " +
                    "and pinned chats until you unlock them from the chat screen's ⋮ menu → Hidden folders, with " +
                    "your fingerprint or screen lock. They lock again " +
                    "when you leave the app. Hiding is on this phone only: the web UI still shows them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Show “Hidden folders” in the ⋮ menu")
                    Text(
                        if (vm.showHiddenEntry) "Shown in the chat screen's ⋮ menu when you have hidden folders."
                        else "Not shown, so nobody can tell there are any. Long-press “Folders” in the chat list to unlock.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = vm.showHiddenEntry, onCheckedChange = vm::changeShowHiddenEntry)
            }

            if (vm.isConfigured) {
                HorizontalDivider(Modifier.padding(vertical = 16.dp))
                SectionTitle("Backup")
                BackupButtons(vm)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("App lock")
                    Text(
                        "Ask for your fingerprint, face or screen lock when opening the app, and after " +
                            "30 seconds away. Also hides chats in recent apps and reply notifications.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = appLockEnabled, onCheckedChange = onAppLockChange)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 24.dp),
            ) {
                Text(
                    "App version $appVersion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                val available = vm.update
                if (available != null) {
                    Button(onClick = vm::installUpdate) {
                        Text("Download ${available.versionName}")
                    }
                } else if (vm.checkingForUpdate) {
                    CircularProgressIndicator(Modifier.padding(horizontal = 24.dp).size(20.dp), strokeWidth = 2.dp)
                } else {
                    OutlinedButton(onClick = { vm.checkForUpdate(manual = true) }) { Text("Check for updates") }
                }
            }
            vm.updateStatus?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (it.startsWith("Couldn't")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            TextButton(onClick = vm::openDownloadsPage, modifier = Modifier.padding(bottom = 24.dp)) {
                Text("Open downloads page")
            }
        }
    }

    removing?.let { server ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${server.name.ifBlank { "this server" }}?") },
            text = { Text("Its address and API key are removed from this phone. Nothing changes on the server.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeServer(server.id)
                    removing = null
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** Export every chat to a file, or import chats from one (this app's or the web UI's backups). */
@Composable
private fun BackupButtons(vm: ChatViewModel) {
    val exportAll = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(vm::exportAllChats)
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importChats)
    }
    Text(
        "Save all your chats on this server to a file, or add chats from a backup. Files work both ways " +
            "with Open WebUI's own Export/Import chats, and a single chat exported from the chat's ⋮ menu " +
            "imports the same way.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            enabled = vm.backupBusy == null,
            onClick = {
                AppLock.returningFromPicker = true
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.UK).format(java.util.Date())
                exportAll.launch("open-webui-chats-$day.json")
            },
        ) { Text("Export all chats") }
        OutlinedButton(
            enabled = vm.backupBusy == null,
            onClick = {
                AppLock.returningFromPicker = true
                importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            },
        ) { Text("Import chats") }
    }
    vm.backupBusy?.let { status ->
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text("  $status", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}
