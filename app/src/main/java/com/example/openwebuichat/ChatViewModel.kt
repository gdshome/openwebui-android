package com.example.openwebuichat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SettingsStore(app)
    private var nextId = 0L

    var baseUrl by mutableStateOf(store.baseUrl); private set
    var apiKey by mutableStateOf(store.apiKey); private set
    var selectedModel by mutableStateOf(store.model); private set

    var models by mutableStateOf<List<ModelInfo>>(emptyList()); private set
    var modelsLoading by mutableStateOf(false); private set

    val messages = mutableStateListOf<ChatMessage>()
    var isStreaming by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)

    private var streamJob: Job? = null

    val isConfigured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    init {
        if (isConfigured) refreshModels()
    }

    private fun client() = OpenWebUiClient(baseUrl, apiKey)

    fun refreshModels() {
        if (!isConfigured || modelsLoading) return
        viewModelScope.launch {
            modelsLoading = true
            try {
                models = client().listModels()
                if (models.none { it.id == selectedModel }) {
                    selectModel(models.firstOrNull()?.id.orEmpty())
                }
                if (models.isEmpty()) error = "No models available on the server."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load models: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                modelsLoading = false
            }
        }
    }

    fun selectModel(id: String) {
        selectedModel = id
        store.model = id
    }

    /** Used by the settings screen before saving. Returns the number of models found. */
    suspend fun testConnection(url: String, key: String): Result<Int> = try {
        Result.success(OpenWebUiClient(url, key.trim()).listModels().size)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    fun saveSettings(url: String, key: String) {
        val newUrl = OpenWebUiClient.normalizeUrl(url)
        val newKey = key.trim()
        val changed = newUrl != baseUrl || newKey != apiKey
        baseUrl = newUrl; store.baseUrl = newUrl
        apiKey = newKey; store.apiKey = newKey
        if (changed) {
            models = emptyList()
            refreshModels()
        }
    }

    /** Returns false if the message couldn't be sent (so the UI keeps the typed text). */
    fun send(text: String): Boolean {
        val prompt = text.trim()
        if (prompt.isEmpty() || isStreaming) return false
        if (selectedModel.isBlank()) {
            error = "Pick a model first (tap the title bar)."
            return false
        }
        error = null

        messages += ChatMessage(nextId++, Role.USER, prompt)
        val history = messages.toList()
        val replyId = nextId++
        messages += ChatMessage(replyId, Role.ASSISTANT, "")

        isStreaming = true
        val model = selectedModel
        streamJob = viewModelScope.launch {
            val reply = StringBuilder()
            try {
                client().streamChat(model, history).collect { piece ->
                    reply.append(piece)
                    updateMessage(replyId, reply.toString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } finally {
                if (reply.isEmpty()) removeMessage(replyId)
                isStreaming = false
                streamJob = null
            }
        }
        return true
    }

    fun stop() {
        streamJob?.cancel()
    }

    fun newChat() {
        stop()
        messages.clear()
        error = null
    }

    private fun updateMessage(id: Long, content: String) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages[i] = messages[i].copy(content = content)
    }

    private fun removeMessage(id: Long) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages.removeAt(i)
    }
}
