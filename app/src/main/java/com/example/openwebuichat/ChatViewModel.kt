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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    /** The conversation on screen: Open WebUI's message tree plus where it's saved. */
    private class Conversation(
        var chatId: String?,
        var title: String,
        val map: JSONObject,
        var currentId: String?,
    ) {
        val saveLock = Mutex()
    }

    private val store = SettingsStore(app)

    // Connection settings
    var baseUrl by mutableStateOf(store.baseUrl); private set
    var apiKey by mutableStateOf(store.apiKey); private set
    var selectedModel by mutableStateOf(store.model); private set

    // Models
    var models by mutableStateOf<List<ModelInfo>>(emptyList()); private set
    var modelsLoading by mutableStateOf(false); private set

    // Chat list (drawer)
    val chats = mutableStateListOf<ChatSummary>()
    var chatsLoading by mutableStateOf(false); private set
    var chatsEnd by mutableStateOf(false); private set
    private var chatsPage = 0

    // Open chat
    private var thread = Conversation(null, NEW_CHAT_TITLE, JSONObject(), null)
    var currentChatId by mutableStateOf<String?>(null); private set
    var currentTitle by mutableStateOf(NEW_CHAT_TITLE); private set
    var chatLoading by mutableStateOf(false); private set
    val messages = mutableStateListOf<ChatMessage>()
    var isStreaming by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)

    private var streamJob: Job? = null
    private var loadJob: Job? = null

    val isConfigured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    init {
        if (isConfigured) {
            refreshModels()
            loadChats(reset = true)
        }
    }

    private fun client() = OpenWebUiClient(baseUrl, apiKey)

    // ---------- Settings & models ----------

    fun refreshModels() {
        if (!isConfigured || modelsLoading) return
        modelsLoading = true
        viewModelScope.launch {
            try {
                models = client().listModels()
                if (models.none { it.id == selectedModel }) {
                    selectModel(models.firstOrNull()?.id.orEmpty())
                }
                if (models.isEmpty()) error = "No models available on the server."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load models: ${e.readable()}"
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
            newChat()
            models = emptyList()
            chats.clear()
            refreshModels()
            loadChats(reset = true)
        }
    }

    // ---------- Chat list ----------

    /** Loads the first page ([reset]) or the next page of saved chats. */
    fun loadChats(reset: Boolean = false) {
        if (!isConfigured || chatsLoading || (!reset && chatsEnd)) return
        chatsLoading = true
        viewModelScope.launch {
            try {
                val page = if (reset) 1 else chatsPage + 1
                val items = client().listChats(page)
                if (reset) chats.clear()
                val known = chats.mapTo(HashSet()) { it.id }
                chats.addAll(items.filter { it.id !in known })
                chatsPage = page
                chatsEnd = items.isEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load chats: ${e.readable()}"
                chatsEnd = true // stop the list from retrying endlessly; pull again with refresh
            } finally {
                chatsLoading = false
            }
        }
    }

    fun openChat(id: String) {
        if (id == currentChatId && !chatLoading) return
        stop()
        loadJob?.cancel()
        chatLoading = true
        messages.clear()
        loadJob = viewModelScope.launch {
            try {
                val remote = client().getChat(id)
                val t = Conversation(remote.id, remote.title, remote.messages, remote.currentId)
                showThread(t)
                remote.model?.let { m -> if (models.isEmpty() || models.any { it.id == m }) selectModel(m) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't open chat: ${e.readable()}"
                showThread(Conversation(null, NEW_CHAT_TITLE, JSONObject(), null))
            } finally {
                chatLoading = false
            }
        }
    }

    fun newChat() {
        stop()
        loadJob?.cancel()
        chatLoading = false
        error = null
        showThread(Conversation(null, NEW_CHAT_TITLE, JSONObject(), null))
    }

    private fun showThread(t: Conversation) {
        thread = t
        currentChatId = t.chatId
        currentTitle = t.title
        messages.clear()
        messages.addAll(ChatHistory.path(t.map, t.currentId).mapNotNull(ChatHistory::toChatMessage))
    }

    // ---------- Sending ----------

    /** Returns false if the message couldn't be sent (so the UI keeps the typed text). */
    fun send(text: String): Boolean {
        val prompt = text.trim()
        if (prompt.isEmpty() || isStreaming || chatLoading) return false
        if (selectedModel.isBlank()) {
            error = "Pick a model first (tap the title bar)."
            return false
        }
        error = null

        val t = thread
        val model = selectedModel
        val modelName = models.firstOrNull { it.id == model }?.name ?: model
        if (t.chatId == null && t.map.length() == 0) {
            t.title = prompt.lineSequence().first().take(60).ifBlank { NEW_CHAT_TITLE }
            currentTitle = t.title
        }

        val userId = ChatHistory.newId()
        ChatHistory.attach(t.map, ChatHistory.userMessage(userId, t.currentId, prompt, model))
        t.currentId = userId
        messages += ChatMessage(userId, Role.USER, prompt)
        val context = messages.toList()

        val replyId = ChatHistory.newId()
        messages += ChatMessage(replyId, Role.ASSISTANT, "")

        isStreaming = true
        streamJob = viewModelScope.launch {
            val reply = StringBuilder()
            try {
                client().streamChat(model, context).collect { piece ->
                    reply.append(piece)
                    updateMessage(replyId, reply.toString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            } finally {
                isStreaming = false
                streamJob = null
                if (reply.isEmpty()) {
                    removeMessage(replyId)
                } else {
                    // Also runs after Stop, so a partial answer is kept like in the web UI.
                    ChatHistory.attach(t.map, ChatHistory.assistantMessage(replyId, userId, reply.toString(), model, modelName))
                    t.currentId = replyId
                    save(t, model)
                }
            }
        }
        return true
    }

    fun stop() {
        streamJob?.cancel()
    }

    /** Saves the conversation to Open WebUI so it appears in the web UI and the chat list. */
    private fun save(t: Conversation, model: String) {
        val c = client()
        viewModelScope.launch {
            try {
                t.saveLock.withLock {
                    val existing = t.chatId
                    if (existing == null) {
                        val body = JSONObject().put("chat", ChatHistory.payload(t.title, model, t.map, t.currentId)).toString()
                        val id = c.createChat(body)
                        t.chatId = id
                        if (thread === t) currentChatId = id
                    } else {
                        val body = JSONObject().put("chat", ChatHistory.payload(null, model, t.map, t.currentId)).toString()
                        c.updateChat(existing, body)
                    }
                }
                loadChats(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Reply received, but couldn't save the chat to Open WebUI: ${e.readable()}"
            }
        }
    }

    private fun updateMessage(id: String, content: String) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages[i] = messages[i].copy(content = content)
    }

    private fun removeMessage(id: String) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages.removeAt(i)
    }

    private fun Exception.readable() = message ?: javaClass.simpleName

    private companion object {
        const val NEW_CHAT_TITLE = "New chat"
    }
}
