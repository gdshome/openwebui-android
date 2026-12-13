package com.example.openwebuichat

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
        /** True for chats started in the app, until the server has titled them. */
        var needsTitle: Boolean = false,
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
    val pinnedChats = mutableStateListOf<ChatSummary>()
    val chats = mutableStateListOf<ChatSummary>()
    var chatsLoading by mutableStateOf(false); private set
    var chatsEnd by mutableStateOf(false); private set
    private var chatsPage = 0

    // Open chat
    private var thread = Conversation(null, NEW_CHAT_TITLE, JSONObject(), null)
    var currentChatId by mutableStateOf<String?>(null); private set
    var currentTitle by mutableStateOf(NEW_CHAT_TITLE); private set
    var chatLoading by mutableStateOf(false); private set
    /** Saved messages on the current branch. */
    val messages = mutableStateListOf<ChatMessage>()
    /** The reply being streamed right now, shown after [messages]. */
    var liveReply by mutableStateOf<ChatMessage?>(null); private set
    var isStreaming by mutableStateOf(false); private set
    /** Id of the user message being edited, if any. */
    var editingId by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null)

    // Chat search
    var searchQuery by mutableStateOf(""); private set
    val searchResults = mutableStateListOf<ChatSummary>()
    var searching by mutableStateOf(false); private set
    private var searchJob: Job? = null

    // App updates (GitHub Releases)
    var update by mutableStateOf<UpdateInfo?>(null); private set
    var updateDismissed by mutableStateOf(false)
    /** null = idle, 0..1 = downloading. */
    var updateProgress by mutableStateOf<Float?>(null); private set
    var updateStatus by mutableStateOf<String?>(null); private set
    private var updateApk: java.io.File? = null

    private var streamJob: Job? = null
    private var loadJob: Job? = null

    /** Set by the activity: whether the app is on screen. */
    var appVisible = true
    /** Replies or saves in progress; the background service runs while this is above 0. */
    private var backgroundWork = 0
    /** Chats whose save failed (e.g. no network); retried when the app comes back. */
    private val pendingSaves = LinkedHashMap<Conversation, String>()

    val isConfigured: Boolean get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    init {
        if (isConfigured) {
            refreshModels()
            loadChats(reset = true)
        }
    }

    private fun client() = OpenWebUiClient(baseUrl, apiKey)

    /** Called when the app comes back on screen. */
    fun onAppResumed() {
        checkForUpdate()
        if (!isConfigured) return
        val retry = pendingSaves.toList()
        pendingSaves.clear()
        retry.forEach { (t, model) -> save(t, model) }
        if (models.isEmpty()) refreshModels()
        loadChats(reset = true)
    }

    private fun beginWork(chatTitle: String) {
        if (backgroundWork++ == 0) GenerationService.start(getApplication<Application>(), chatTitle)
    }

    private fun endWork() {
        if (backgroundWork > 0 && --backgroundWork == 0) GenerationService.stop(getApplication<Application>())
    }

    override fun onCleared() {
        GenerationService.stop(getApplication<Application>())
        super.onCleared()
    }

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
                val c = client()
                val items = c.listChats(page)
                if (reset) {
                    val pinned = c.listPinnedChats()
                    pinnedChats.clear()
                    pinnedChats.addAll(pinned)
                    chats.clear()
                }
                val known = chats.mapTo(HashSet()) { it.id }
                chats.addAll(items.filter { it.id !in known })
                chatsPage = page
                chatsEnd = items.isEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load chats: ${e.readable()}"
                chatsEnd = true // stop the list from retrying endlessly; refresh to try again
            } finally {
                chatsLoading = false
            }
        }
    }

    // ---------- Search, rename, pin, delete ----------

    fun search(query: String) {
        searchQuery = query
        searchJob?.cancel()
        if (query.isBlank()) {
            searchResults.clear()
            searching = false
            return
        }
        searching = true
        searchJob = viewModelScope.launch {
            try {
                delay(350) // wait until typing pauses
                val results = client().searchChats(query.trim())
                searchResults.clear()
                searchResults.addAll(results)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Search failed: ${e.readable()}"
            } finally {
                if (searchQuery == query) searching = false
            }
        }
    }

    fun renameChat(id: String, title: String) {
        val newTitle = title.trim().ifBlank { return }
        viewModelScope.launch {
            try {
                client().renameChat(id, newTitle)
                if (thread.chatId == id) {
                    thread.title = newTitle
                    thread.needsTitle = false
                    currentTitle = newTitle
                }
                refreshChatLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't rename: ${e.readable()}"
            }
        }
    }

    fun togglePin(id: String) {
        viewModelScope.launch {
            try {
                client().togglePin(id)
                refreshChatLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't pin: ${e.readable()}"
            }
        }
    }

    fun deleteChat(id: String) {
        viewModelScope.launch {
            try {
                client().deleteChat(id)
                if (thread.chatId == id) newChat()
                pendingSaves.keys.removeAll { it.chatId == id }
                refreshChatLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't delete: ${e.readable()}"
            }
        }
    }

    private fun refreshChatLists() {
        loadChats(reset = true)
        if (searchQuery.isNotBlank()) search(searchQuery)
    }

    fun isPinned(id: String) = pinnedChats.any { it.id == id }

    // ---------- App updates ----------

    /** Checks GitHub for a newer version. [manual] = the user pressed the button. */
    fun checkForUpdate(manual: Boolean = false) {
        val prefs = getApplication<Application>().getSharedPreferences("app_state", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("last_update_check", 0L) < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("last_update_check", now).apply()
        if (manual) updateStatus = "Checking…"
        viewModelScope.launch {
            try {
                val found = Updater.check(getApplication<Application>())
                update = found
                if (found != null) updateDismissed = false
                if (manual) updateStatus = if (found == null) "You're on the latest version." else null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) updateStatus = "Couldn't check for updates: ${e.readable()}"
            }
        }
    }

    /** Downloads the update (if needed) and opens Android's installer. */
    fun installUpdate() {
        val info = update ?: return
        val app = getApplication<Application>()
        if (!Updater.canInstall(app)) {
            updateStatus = "Allow this app to install updates, then come back and tap Update again."
            Updater.openInstallPermissionSettings(app)
            return
        }
        updateApk?.takeIf { it.exists() }?.let { Updater.install(app, it); return }
        if (updateProgress != null) return
        updateProgress = 0f
        updateStatus = null
        viewModelScope.launch {
            try {
                val apk = Updater.download(app, info) { p -> updateProgress = p }
                updateApk = apk
                Updater.install(app, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateStatus = "Update download failed: ${e.readable()}"
            } finally {
                updateProgress = null
            }
        }
    }

    fun openChat(id: String) {
        if (id == currentChatId && !chatLoading) return
        stop()
        loadJob?.cancel()
        cancelEdit()
        chatLoading = true
        messages.clear()
        loadJob = viewModelScope.launch {
            try {
                val remote = client().getChat(id)
                showThread(Conversation(remote.id, remote.title, remote.messages, remote.currentId))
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
        cancelEdit()
        showThread(Conversation(null, NEW_CHAT_TITLE, JSONObject(), null))
    }

    private fun showThread(t: Conversation) {
        thread = t
        currentChatId = t.chatId
        currentTitle = t.title
        rebuild()
    }

    private fun rebuild() {
        messages.clear()
        messages.addAll(ChatHistory.visibleMessages(thread.map, thread.currentId))
    }

    // ---------- Sending, regenerating, editing ----------

    /** Returns false if the message couldn't be sent (so the UI keeps the typed text). */
    fun send(text: String): Boolean {
        val prompt = text.trim()
        if (prompt.isEmpty() || !canAct()) return false
        val t = thread
        val editing = editingId?.let { t.map.optJSONObject(it) }
        // An edit becomes a new version of that message: same parent, new branch.
        val parentId = if (editing != null) editing.str("parentId") else t.currentId
        editingId = null

        if (t.chatId == null && t.map.length() == 0) {
            t.title = prompt.lineSequence().first().take(60).ifBlank { NEW_CHAT_TITLE }
            t.needsTitle = true
            currentTitle = t.title
        }
        val userId = ChatHistory.newId()
        ChatHistory.attach(t.map, ChatHistory.userMessage(userId, parentId, prompt, selectedModel))
        t.currentId = userId
        rebuild()
        reply(t, userId)
        return true
    }

    /** Asks the model again for a new version of this reply. The old one stays as a version. */
    fun regenerate(assistantId: String) {
        if (!canAct()) return
        val t = thread
        val userId = t.map.optJSONObject(assistantId)?.str("parentId") ?: return
        t.currentId = userId
        rebuild()
        reply(t, userId)
    }

    /** Returns the text to put in the input box. */
    fun startEdit(userMessageId: String): String {
        editingId = userMessageId
        return messages.firstOrNull { it.id == userMessageId }?.content.orEmpty()
    }

    fun cancelEdit() {
        editingId = null
    }

    /** Shows the previous ([delta] = -1) or next (+1) version of a message. */
    fun switchVersion(messageId: String, delta: Int) {
        if (isStreaming) return
        val t = thread
        val siblings = ChatHistory.siblings(t.map, messageId)
        val target = siblings.getOrNull(siblings.indexOf(messageId) + delta) ?: return
        t.currentId = ChatHistory.deepestLeaf(t.map, target)
        rebuild()
        if (t.chatId != null) save(t, selectedModel) // so the web UI opens on the same version
    }

    private fun canAct(): Boolean {
        if (isStreaming || chatLoading) return false
        if (selectedModel.isBlank()) {
            error = "Pick a model first (tap the model name under the title)."
            return false
        }
        error = null
        return true
    }

    /** Streams a reply to the user message [userId] and stores it as that message's child. */
    private fun reply(t: Conversation, userId: String) {
        val model = selectedModel
        val modelName = models.firstOrNull { it.id == model }?.name ?: model
        val context = ChatHistory.path(t.map, userId).mapNotNull { ChatHistory.toChatMessage(it) }
        val replyId = ChatHistory.newId()
        liveReply = ChatMessage(replyId, Role.ASSISTANT, "", modelName = modelName)
        isStreaming = true
        beginWork(t.title)

        streamJob = viewModelScope.launch {
            val text = StringBuilder()
            var lastShown = 0L
            try {
                client().streamChat(model, context).collect { piece ->
                    text.append(piece)
                    // Redraw at most ~15 times a second; markdown re-renders on each update.
                    val now = SystemClock.uptimeMillis()
                    if (now - lastShown > 66) {
                        lastShown = now
                        if (liveReply?.id == replyId) liveReply = liveReply?.copy(content = text.toString())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.readable()
            } finally {
                isStreaming = false
                streamJob = null
                if (liveReply?.id == replyId) liveReply = null
                if (text.isNotEmpty()) {
                    // Also runs after Stop, so a partial answer is kept like in the web UI.
                    ChatHistory.attach(t.map, ChatHistory.assistantMessage(replyId, userId, text.toString(), model, modelName))
                    t.currentId = replyId
                    if (thread === t) rebuild()
                    if (!appVisible) Notifications.replyReady(getApplication<Application>(), t.title, ChatHistory.clean(text.toString()))
                    // Keep the background service until the chat is saved too.
                    val saving = save(t, model)
                    viewModelScope.launch { saving.join(); endWork() }
                } else {
                    if (thread === t) rebuild()
                    endWork()
                }
            }
        }
    }

    fun stop() {
        streamJob?.cancel()
    }

    /** Saves the conversation to Open WebUI so it appears in the web UI and the chat list. */
    private fun save(t: Conversation, model: String): Job {
        val c = client()
        return viewModelScope.launch {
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
                pendingSaves[t] = model
                error = "Couldn't save the chat to Open WebUI (will retry when you return to the app): ${e.readable()}"
                return@launch
            }
            if (t.needsTitle) generateTitle(t, model)
        }
    }

    /** Lets Open WebUI title a new chat the same way the web UI does. */
    private suspend fun generateTitle(t: Conversation, model: String) {
        t.needsTitle = false
        val c = client()
        try {
            val context = ChatHistory.path(t.map, t.currentId).mapNotNull { ChatHistory.toChatMessage(it) }
            val title = c.generateTitle(model, context, t.chatId) ?: return
            t.title = title
            if (thread === t) currentTitle = title
            t.saveLock.withLock {
                val id = t.chatId ?: return
                c.updateChat(id, JSONObject().put("chat", JSONObject().put("title", title)).toString())
            }
            loadChats(reset = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not worth interrupting the user: the chat keeps its first-message title.
        }
    }

    private fun Exception.readable(): String = when {
        this is java.net.UnknownHostException ->
            "Can't find the server ($message). Check you're online, and that this address works " +
                "where you are now (a home-network address won't work on mobile data without a VPN)."
        OpenWebUiClient.isConnectFailure(this) ->
            "Can't connect to the server. Check you're online and Open WebUI is running."
        else -> message ?: javaClass.simpleName
    }

    private companion object {
        const val NEW_CHAT_TITLE = "New chat"
    }
}
