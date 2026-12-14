package com.example.openwebuichat.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import android.content.Context
import android.content.Intent
import java.io.File
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.openwebuichat.AttachmentReader
import com.example.openwebuichat.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/** Thumbnails of the images attached to a message; tap one to see it full screen. */
@Composable
internal fun MessageImages(vm: ChatViewModel, urls: List<String>) {
    var viewing by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(bottom = 4.dp),
    ) {
        urls.take(4).forEach { url ->
            val bitmap = rememberImage(vm, url, maxSide = 400)
            Box(
                Modifier
                    .size(if (urls.size == 1) 180.dp else 96.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { viewing = url },
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(bitmap, contentDescription = "Attached image", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
        if (urls.size > 4) Text("+${urls.size - 4}", modifier = Modifier.align(Alignment.CenterVertically))
    }
    viewing?.let { url ->
        Dialog(onDismissRequest = { viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(
                Modifier.fillMaxSize().background(Color.Black).clickable { viewing = null },
                contentAlignment = Alignment.Center,
            ) {
                val full = rememberImage(vm, url, maxSide = 2048)
                if (full != null) {
                    Image(full, contentDescription = "Image", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
                } else {
                    CircularProgressIndicator()
                }
                TextButton(
                    onClick = { scope.launch { shareImage(context, vm, url) } },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp),
                ) { Text("Share or save", color = Color.White) }
            }
        }
    }
}

/** Shares an image to another app (Photos, Files, Messages…), where it can also be saved. */
private suspend fun shareImage(context: Context, vm: ChatViewModel, url: String) {
    try {
        val file = withContext(Dispatchers.IO) {
            val bytes = if (url.startsWith("data:")) AttachmentReader.dataUrlBytes(url) else vm.loadServerImage(url)
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            File(dir, "image-${System.currentTimeMillis()}.png").apply { writeBytes(bytes ?: error("No image")) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/*")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share image").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        vm.error = "Couldn't share image: ${e.message}"
    }
}

/** Loads an image from a data: URL, or from the server for images attached in the web UI. */
@Composable
private fun rememberImage(vm: ChatViewModel, url: String, maxSide: Int): ImageBitmap? {
    val state by produceState<ImageBitmap?>(null, url, maxSide) {
        value = try {
            withContext(Dispatchers.IO) {
                val bytes = if (url.startsWith("data:")) AttachmentReader.dataUrlBytes(url) else vm.loadServerImage(url)
                bytes?.let { AttachmentReader.thumbnail(it, maxSide) }?.asImageBitmap()
            }
        } catch (e: Exception) {
            null
        }
    }
    return state
}

@Composable
internal fun FileNames(names: List<String>) {
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 4.dp)) {
        names.forEach { name ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp).widthIn(max = 280.dp),
            ) {
                Text(
                    name, // already starts with 📄 (document) or 📚 (knowledge base)
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** The model's reasoning: a "Thought for N seconds" header that opens to show it. */
@Composable
internal fun ThinkingSection(text: String, seconds: Int?) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom = 6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = !open }
                .padding(vertical = 4.dp, horizontal = 2.dp),
        ) {
            if (seconds == null) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
            }
            Text(
                when {
                    seconds == null -> "Thinking…"
                    seconds <= 0 -> "Thoughts"
                    seconds == 1 -> "Thought for 1 second"
                    else -> "Thought for $seconds seconds"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (open) "  ▾" else "  ▸",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

/** System prompt and temperature for the open chat, stored with the chat in Open WebUI. */
@Composable
internal fun ChatSettingsDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    var system by remember { mutableStateOf(vm.chatSystemPrompt) }
    var customTemperature by remember { mutableStateOf(vm.chatTemperature != null) }
    var temperature by remember { mutableStateOf((vm.chatTemperature ?: 0.8).toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chat settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "These apply to this chat only, and are shared with the web UI's chat settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(12.dp))
                OutlinedTextField(
                    value = system,
                    onValueChange = { system = it },
                    label = { Text("System prompt") },
                    placeholder = { Text("e.g. Answer briefly, in British English.") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                )
                Spacer(Modifier.size(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Temperature")
                        Text(
                            if (customTemperature) String.format(Locale.UK, "%.1f — lower is more focused, higher more creative", temperature)
                            else "Model default",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = customTemperature, onCheckedChange = { customTemperature = it })
                }
                if (customTemperature) {
                    Slider(
                        value = temperature,
                        onValueChange = { temperature = (it * 10).roundToInt() / 10f },
                        valueRange = 0f..2f,
                        steps = 19,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.updateChatSettings(system, if (customTemperature) temperature.toDouble() else null)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
