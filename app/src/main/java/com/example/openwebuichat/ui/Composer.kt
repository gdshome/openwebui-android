package com.example.openwebuichat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.speech.RecognizerIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.openwebuichat.AppLock
import com.example.openwebuichat.Attachment
import com.example.openwebuichat.AttachmentReader
import com.example.openwebuichat.ChatViewModel
import java.io.File

/** The bottom bar: edit banner, attachment/option chips, ＋ menu, message box and send. */
@Composable
internal fun Composer(vm: ChatViewModel, input: String, onInputChange: (String) -> Unit) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var toolsOpen by remember { mutableStateOf(false) }
    var knowledgeOpen by remember { mutableStateOf(false) }
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { uris ->
        uris.forEach(vm::addImage)
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) cameraUri?.let { vm.addImage(Uri.parse(it)) }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach(vm::addFile)
    }

    // Voice input: spoken words are added to whatever is already typed.
    val currentInput by rememberUpdatedState(input)
    val addSpoken: (String) -> Unit = { words ->
        onInputChange(if (currentInput.isBlank()) words else currentInput.trimEnd() + " " + words)
    }
    val recognise = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(addSpoken)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startRecording() else vm.error = "Allow microphone access to use voice input."
    }
    fun recordForServer() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.startRecording()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun startVoice() {
        if (!vm.serverVoiceInput) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak now")
            try {
                AppLock.returningFromPicker = true
                recognise.launch(intent)
                return
            } catch (e: ActivityNotFoundException) {
                AppLock.returningFromPicker = false
                // No speech recogniser on this phone: use the server's speech-to-text instead.
            }
        }
        recordForServer()
    }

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
                    TextButton(onClick = { vm.cancelEdit(); onInputChange("") }) { Text("Cancel") }
                }
            }

            OptionChips(vm)
            PromptSuggestions(vm, input, onPick = onInputChange)

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Attach or turn on web search and tools")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Photos") },
                            onClick = {
                                menuOpen = false
                                AppLock.returningFromPicker = true
                                pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Take photo") },
                            onClick = {
                                menuOpen = false
                                val dir = File(context.cacheDir, "camera").apply { mkdirs() }
                                val file = File(dir, "photo-${System.currentTimeMillis()}.jpg")
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                cameraUri = uri.toString()
                                AppLock.returningFromPicker = true
                                takePhoto.launch(uri)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("File (PDF, document…)") },
                            onClick = {
                                menuOpen = false
                                AppLock.returningFromPicker = true
                                pickFiles.launch(arrayOf("*/*"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Knowledge…") },
                            onClick = {
                                menuOpen = false
                                knowledgeOpen = true
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Create image") },
                            leadingIcon = { Icon(Icons.Default.Face, contentDescription = null) },
                            trailingIcon = { if (vm.imageMode) Icon(Icons.Default.Check, contentDescription = "On") },
                            onClick = { menuOpen = false; vm.toggleImageMode() },
                        )
                        DropdownMenuItem(
                            text = { Text("Web search") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = { if (vm.webSearch) Icon(Icons.Default.Check, contentDescription = "On") },
                            onClick = { vm.toggleWebSearch() },
                        )
                        DropdownMenuItem(
                            text = { Text("Tools…") },
                            leadingIcon = { Icon(Icons.Default.Build, contentDescription = null) },
                            trailingIcon = {
                                if (vm.selectedToolIds.isNotEmpty()) Text("${vm.selectedToolIds.size}")
                            },
                            onClick = {
                                menuOpen = false
                                toolsOpen = true
                            },
                        )
                    }
                }
                if (vm.recording) {
                    RecordingBar(vm, Modifier.weight(1f))
                } else {
                    OutlinedTextField(
                        value = input,
                        onValueChange = onInputChange,
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                when {
                                    vm.transcribing -> "Turning speech into text…"
                                    vm.imageMode -> "Describe an image…"
                                    else -> "Message"
                                },
                            )
                        },
                        maxLines = 6,
                    )
                }
                if (vm.recording) {
                    IconButton(onClick = { vm.finishRecording(addSpoken) }) {
                        Icon(Icons.Default.Check, contentDescription = "Done — turn into text")
                    }
                } else if (vm.transcribing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                } else if (!vm.isStreaming && input.isBlank() && vm.attachments.isEmpty()) {
                    IconButton(onClick = ::startVoice) {
                        Icon(MicIcon, contentDescription = "Voice input")
                    }
                } else if (vm.isStreaming) {
                    IconButton(onClick = vm::stop) {
                        Icon(Icons.Default.Close, contentDescription = "Stop")
                    }
                } else {
                    val ready = (input.isNotBlank() || vm.attachments.isNotEmpty()) && vm.attachments.none { it.uploading }
                    IconButton(
                        onClick = { if (vm.send(input)) onInputChange("") },
                        enabled = ready && !vm.chatLoading,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }

    if (toolsOpen) ToolsDialog(vm, onDismiss = { toolsOpen = false })
    if (knowledgeOpen) KnowledgeDialog(vm, onDismiss = { knowledgeOpen = false })
}

/** Shown in place of the text box while recording for the server's speech-to-text. */
@Composable
private fun RecordingBar(vm: ChatViewModel, modifier: Modifier) {
    var elapsed by remember { mutableStateOf(0L) }
    LaunchedEffect(vm.recordingSince) {
        while (true) {
            elapsed = (SystemClock.elapsedRealtime() - vm.recordingSince) / 1000
            delay(250)
        }
    }
    Row(modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = vm::cancelRecording) {
            Icon(Icons.Default.Close, contentDescription = "Cancel recording")
        }
        Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.error, CircleShape))
        Text(
            "  Recording  %d:%02d".format(elapsed / 60, elapsed % 60),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

/** Chips for attachments and active options (web search, tools); ✕ removes or turns off. */
@Composable
private fun OptionChips(vm: ChatViewModel) {
    if (vm.attachments.isEmpty() && !vm.webSearch && vm.selectedToolIds.isEmpty() && !vm.imageMode) return
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 12.dp, end = 12.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (vm.imageMode) {
            InputChip(
                selected = true,
                onClick = vm::toggleImageMode,
                label = { Text("Create image") },
                leadingIcon = { Icon(Icons.Default.Face, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Turn off", modifier = Modifier.size(16.dp)) },
            )
        }
        vm.attachments.forEach { AttachmentChip(it, onRemove = { vm.removeAttachment(it.id) }) }
        if (vm.webSearch) {
            InputChip(
                selected = true,
                onClick = vm::toggleWebSearch,
                label = { Text("Web search") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Turn off", modifier = Modifier.size(16.dp)) },
            )
        }
        vm.selectedToolIds.toList().forEach { id ->
            InputChip(
                selected = true,
                onClick = { vm.toggleTool(id) },
                label = { Text(vm.toolName(id), maxLines = 1) },
                leadingIcon = { Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp)) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Turn off", modifier = Modifier.size(16.dp)) },
            )
        }
    }
}

@Composable
private fun AttachmentChip(attachment: Attachment, onRemove: () -> Unit) {
    val thumb = remember(attachment.dataUrl) {
        attachment.dataUrl?.let { AttachmentReader.dataUrlBytes(it) }?.let { AttachmentReader.thumbnail(it, 128) }?.asImageBitmap()
    }
    InputChip(
        selected = false,
        onClick = onRemove,
        label = {
            Text(
                if (attachment.uploading) (if (attachment.isImage) "Preparing…" else "Uploading…") else attachment.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(max = 40.dp),
            )
        },
        avatar = {
            when {
                attachment.uploading -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                thumb != null -> Image(
                    thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(InputChipDefaults.AvatarSize).clip(RoundedCornerShape(4.dp)),
                )
                else -> Text(if (attachment.fileItem?.optString("type") == "collection") "📚" else "📄")
            }
        },
        trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp)) },
    )
}

@Composable
private fun ToolsDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadTools() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tools") },
        text = {
            when {
                vm.toolsLoading && vm.tools.isEmpty() -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                vm.tools.isEmpty() -> Text(
                    "No tools are available to you on this server. An admin can add them in Open WebUI under Workspace → Tools.",
                )
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(vm.tools, key = { it.id }) { tool ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = tool.id in vm.selectedToolIds, onCheckedChange = { vm.toggleTool(tool.id) })
                            Column(Modifier.weight(1f)) {
                                Text(tool.name)
                                if (tool.description.isNotBlank()) {
                                    Text(
                                        tool.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Pick a knowledge base to attach to the next message, like # in the web UI. */
@Composable
private fun KnowledgeDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadKnowledge() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Knowledge") },
        text = {
            when {
                vm.knowledgeLoading && vm.knowledge.isEmpty() -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                vm.knowledge.isEmpty() -> Text(
                    "You have no knowledge bases on this server. Create one in Open WebUI under Workspace → Knowledge.",
                )
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(vm.knowledge, key = { it.id }) { k ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    vm.attachKnowledge(k)
                                    onDismiss()
                                }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        ) {
                            Text("📚  ${k.name}")
                            if (k.description.isNotBlank()) {
                                Text(
                                    k.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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

/** Typing "/" lists your saved prompts from Open WebUI; tapping one puts its text in the box. */
@Composable
private fun PromptSuggestions(vm: ChatViewModel, input: String, onPick: (String) -> Unit) {
    val typing = input.startsWith("/") && input.none { it.isWhitespace() }
    LaunchedEffect(typing) { if (typing) vm.loadPrompts() }
    if (!typing) return
    val query = input.removePrefix("/").lowercase()
    val matches = vm.prompts.filter { it.command.lowercase().startsWith(query) || it.name.lowercase().contains(query) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (matches.isEmpty()) {
            Text(
                if (vm.prompts.isEmpty()) "No saved prompts. Add them in Open WebUI under Workspace → Prompts."
                else "No prompt starts with /$query",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp),
            )
        } else {
            LazyColumn(Modifier.heightIn(max = 220.dp)) {
                items(matches, key = { it.command }) { prompt ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(vm.fillPrompt(prompt)) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("/${prompt.command}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(
                            prompt.name.takeIf { it != prompt.command } ?: prompt.content,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
