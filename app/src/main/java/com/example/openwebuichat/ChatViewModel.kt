package com.example.openwebuichat

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    /** The conversation on screen: Open WebUI's message tree plus where it's saved. */
    private class Conversation(
        var chatId: String?,
        var title: String,
        val map: JSONObject,
        var currentId: String?,
        /** Chat settings in Open WebUI's format: "system" prompt, "temperature", and any set in the web UI. */
        val params: JSONObject = JSONObject(),
        var folderId: String? = null,
        /** True for chats started in the app, until the server has titled them. */
        var needsTitle: Boolean = false,
    ) {
        val saveLock = Mutex()
        /** Set once the app changes this chat, so a slower server copy doesn't overwrite it. */
        var changedLocally = false
    }

    private val store = SettingsStore(app)
    private val cache = ChatCache(app)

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
    /** True while the list shows the offline copy because the server can't be reached. */
    var offline by mutableStateOf(false); private set

    // Folders
    val folders = mutableStateListOf<FolderInfo>()
    val expandedFolders = mutableStateListOf<String>()
    val folderChats = mutableStateMapOf<String, List<ChatSummary>>()
    val folderHasMore = mutableStateMapOf<String, Boolean>()
    private val folderPages = HashMap<String, Int>()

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

    // Message options: attachments, web search, tools
    val attachments = mutableStateListOf<Attachment>()
    var webSearch by mutableStateOf(store.webSearch); private set
    val selectedToolIds = mutableStateListOf<String>().apply { addAll(store.toolIds) }
    var tools by mutableStateOf<List<ToolInfo>>(emptyList()); private set
    var toolsLoading by mutableStateOf(false); private set
    var followUpsEnabled by mutableStateOf(store.followUps); private set

    // Chat search
    var searchQuery by mutableStateOf(""); private set
    val searchResults = mutableStateListOf<ChatSummary>()
    var searching by mutableStateOf(false); private set
    private var searchJob: Job? = null

    // App updates (GitHub Releases)
    var update by mutableStateOf<UpdateInfo?>(null); private set
    var updateDismissed by mutableStateOf(false)
    var updateStatus by mutableStateOf<String?>(null); private set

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
            showCachedLists()
            refreshModels()
            loadChats(reset = true)
        }
    }

    private fun client() = OpenWebUiClient(baseUrl, apiKey)
    private val app: Application get() = getApplication()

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
        if (backgroundWork++ == 0) GenerationService.start(app, chatTitle)
    }

    private fun endWork() {
        if (backgroundWork > 0 && --backgroundWork == 0) GenerationService.stop(app)
    }

    override fun onCleared() {
        GenerationService.stop(app)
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
                if (!offline) error = "Couldn't load models: ${e.readable()}"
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
        val serverChanged = newUrl != baseUrl
        val changed = serverChanged || newKey != apiKey
        baseUrl = newUrl; store.baseUrl = newUrl
        apiKey = newKey; store.apiKey = newKey
        if (changed) {
            newChat()
            if (serverChanged) cache.clear()
            models = emptyList()
            tools = emptyList()
            chats.clear(); pinnedChats.clear(); folders.clear(); folderChats.clear()
            refreshModels()
            loadChats(reset = true)
        }
    }

    fun setFollowUps(enabled: Boolean) {
        followUpsEnabled = enabled
        store.followUps = enabled
    }

    // ---------- Chat list ----------

    private fun showCachedLists() {
        val cached = cache.loadLists() ?: return
        if (chats.isEmpty() && pinnedChats.isEmpty()) {
            pinnedChats.addAll(cached.pinned)
            chats.addAll(cached.recent)
            folders.clear(); folders.addAll(cached.folders)
        }
    }

    /** Loads the first page ([reset]) or the next page of saved chats. */
    fun loadChats(reset: Boolean = false) {
        if (!isConfigured || chatsLoading || (!reset && chatsEnd)) return
        chatsLoading = true
        viewModelScope.launch {
            try {
                val c = client()
                if (reset) {
                    val folderList = try {
                        c.listFolders()
                    } catch (e: Exception) {
                        // Older servers without folders: just show all chats in the main list.
                        if (e is CancellationException || OpenWebUiClient.isConnectFailure(e)) throw e else emptyList()
                    }
                    folders.clear(); folders.addAll(folderList)
                    // Chats in folders are listed under their folder, as in the web UI.
                    expandedFolders.toList().forEach { if (folderList.any { f -> f.id == it }) loadFolder(it, reset = true) }
                }
                val page = if (reset) 1 else chatsPage + 1
                val items = c.listChats(page, includeFolders = folders.isEmpty())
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
                offline = false
                if (reset) cache.saveLists(pinnedChats.toList(), chats.toList(), folders.toList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chatsEnd = true // stop the list from retrying endlessly; refresh to try again
                if (OpenWebUiClient.isConnectFailure(e) && (chats.isNotEmpty() || pinnedChats.isNotEmpty() || cache.loadLists() != null)) {
                    showCachedLists()
                    offline = true
                } else {
                    error = "Couldn't load chats: ${e.readable()}"
                }
            } finally {
                chatsLoading = false
            }
        }
    }

    // ---------- Folders ----------

    fun toggleFolder(id: String) {
        if (id in expandedFolders) {
            expandedFolders.remove(id)
        } else {
            expandedFolders.add(id)
            if (folderChats[id] == null) loadFolder(id, reset = true)
        }
    }

    fun loadFolder(id: String, reset: Boolean = false) {
        val page = if (reset) 1 else (folderPages[id] ?: 0) + 1
        viewModelScope.launch {
            try {
                val items = client().listFolderChats(id, page)
                val existing = if (reset) emptyList() else folderChats[id].orEmpty()
                val known = existing.mapTo(HashSet()) { it.id }
                folderChats[id] = existing + items.filter { it.id !in known }
                folderPages[id] = page
                folderHasMore[id] = items.isNotEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                folderHasMore[id] = false
                if (!offline) error = "Couldn't load folder: ${e.readable()}"
            }
        }
    }

    fun moveChat(id: String, folderId: String?) {
        viewModelScope.launch {
            try {
                client().moveChatToFolder(id, folderId)
                if (thread.chatId == id) thread.folderId = folderId
                folderChats.clear()
                refreshChatLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't move chat: ${e.readable()}"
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
                folderChats.clear()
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
                cache.removeChat(id)
                if (thread.chatId == id) newChat()
                pendingSaves.keys.removeAll { it.chatId == id }
                folderChats.clear()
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
        val prefs = app.getSharedPreferences("app_state", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("last_update_check", 0L) < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("last_update_check", now).apply()
        if (manual) updateStatus = "Checking…"
        viewModelScope.launch {
            try {
                val found = Updater.check(app)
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

    /** Opens the new version's download page in the browser. */
    fun installUpdate() {
        val info = update ?: return
        try {
            Updater.openReleasePage(app, info)
            updateStatus = "Download the APK from the page that opened, then open it to install."
        } catch (e: Exception) {
            updateStatus = "Couldn't open the download page: ${e.readable()}"
        }
    }

    // ---------- Opening chats ----------

    private fun conversationFrom(remote: RemoteChat) =
        Conversation(remote.id, remote.title, remote.messages, remote.currentId, remote.params, remote.folderId)

    fun openChat(id: String) {
        if (id == currentChatId && !chatLoading) return
        stop()
        loadJob?.cancel()
        cancelEdit()
        attachments.clear()

        // Show the offline copy straight away, if there is one; the server copy replaces it.
        val cached = cache.loadChat(id)?.let { conversationFrom(it) }
        if (cached != null) {
            showThread(cached)
            cached.model()?.let { m -> if (models.isEmpty() || models.any { it.id == m }) selectModel(m) }
            chatLoading = false
        } else {
            chatLoading = true
            messages.clear()
        }

        loadJob = viewModelScope.launch {
            try {
                val c = client()
                val body = c.getChatJson(id)
                val remote = OpenWebUiClient.parseChat(body, id)
                cache.saveChatJson(id, body)
                val current = thread
                val stillWanted = if (cached != null) current === cached && !cached.changedLocally else true
                if (stillWanted) {
                    showThread(conversationFrom(remote))
                    remote.model?.let { m -> if (models.isEmpty() || models.any { it.id == m }) selectModel(m) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cached != null) {
                    if (OpenWebUiClient.isConnectFailure(e)) offline = true
                    else error = "Couldn't refresh chat: ${e.readable()}"
                } else {
                    error = "Couldn't open chat: ${e.readable()}"
                    showThread(Conversation(null, NEW_CHAT_TITLE, JSONObject(), null))
                }
            } finally {
                chatLoading = false
            }
        }
    }

    private fun Conversation.model(): String? =
        ChatHistory.path(map, currentId).lastOrNull { it.str("role") == "assistant" }?.str("model")

    fun newChat() {
        stop()
        loadJob?.cancel()
        chatLoading = false
        error = null
        cancelEdit()
        attachments.clear()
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

    // ---------- Chat settings ----------

    val chatSystemPrompt: String get() = thread.params.str("system").orEmpty()
    val chatTemperature: Double? get() = if (thread.params.has("temperature") && !thread.params.isNull("temperature")) thread.params.optDouble("temperature") else null

    /** System prompt and temperature for this chat (null temperature = the model's default). */
    fun updateChatSettings(system: String, temperature: Double?) {
        val t = thread
        if (system.isBlank()) t.params.remove("system") else t.params.put("system", system.trim())
        if (temperature == null) t.params.remove("temperature") else t.params.put("temperature", temperature)
        t.changedLocally = true
        if (t.chatId != null) save(t, selectedModel)
    }

    // ---------- Message options ----------

    fun toggleWebSearch() {
        webSearch = !webSearch
        store.webSearch = webSearch
    }

    fun toggleTool(id: String) {
        if (id in selectedToolIds) selectedToolIds.remove(id) else selectedToolIds.add(id)
        store.toolIds = selectedToolIds.toList()
    }

    fun loadTools() {
        if (toolsLoading || !isConfigured) return
        toolsLoading = true
        viewModelScope.launch {
            try {
                tools = client().listTools()
                // Forget tools that no longer exist.
                selectedToolIds.removeAll { id -> tools.none { it.id == id } }
                store.toolIds = selectedToolIds.toList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load tools: ${e.readable()}"
            } finally {
                toolsLoading = false
            }
        }
    }

    fun toolName(id: String) = tools.firstOrNull { it.id == id }?.name ?: id

    // ---------- Open WebUI Functions ----------

    var functions by mutableStateOf<List<FunctionInfo>>(emptyList()); private set
    var functionsLoading by mutableStateOf(false); private set
    /** Only admins can turn Functions on or off. */
    var canManageFunctions by mutableStateOf(false); private set
    var functionsError by mutableStateOf<String?>(null); private set
    /** Functions with a change on its way to the server. */
    val functionsBusy = mutableStateListOf<String>()

    fun loadFunctions() {
        if (functionsLoading || !isConfigured) return
        functionsLoading = true
        functionsError = null
        viewModelScope.launch {
            try {
                val (list, admin) = client().listFunctions()
                functions = list
                canManageFunctions = admin
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                functionsError = "Couldn't load functions: ${e.readable()}"
            } finally {
                functionsLoading = false
            }
        }
    }

    /** [global] = false turns the function on/off; true makes it apply to all models (or not). */
    fun toggleFunction(id: String, global: Boolean) {
        if (!canManageFunctions || id in functionsBusy) return
        functionsBusy += id
        viewModelScope.launch {
            try {
                val c = client()
                val updated = if (global) c.toggleFunctionGlobal(id) else c.toggleFunction(id)
                if (updated != null) functions = functions.map { if (it.id == id) updated else it }
                // Pipes add or remove models, so the model list may have changed.
                if (!global && updated?.type == "pipe") {
                    models = emptyList()
                    refreshModels()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't change function: ${e.readable()}"
            } finally {
                functionsBusy -= id
            }
        }
    }

    var knowledge by mutableStateOf<List<KnowledgeInfo>>(emptyList()); private set
    var knowledgeLoading by mutableStateOf(false); private set

    fun loadKnowledge() {
        if (knowledgeLoading || !isConfigured) return
        knowledgeLoading = true
        viewModelScope.launch {
            try {
                knowledge = client().listKnowledge()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load knowledge bases: ${e.readable()}"
            } finally {
                knowledgeLoading = false
            }
        }
    }

    /** Attaches a knowledge base to the next message, like # in the web UI. */
    fun attachKnowledge(k: KnowledgeInfo) {
        if (attachments.any { it.fileItem?.str("id") == k.id }) return
        // Only what Open WebUI needs to find it; the full record can be large.
        val item = JSONObject()
            .put("type", "collection")
            .put("id", k.id)
            .put("name", k.name)
            .put("description", k.description)
            .put("status", "processed")
        attachments += Attachment(ChatHistory.newId(), k.name, isImage = false, fileItem = item)
    }

    fun addImage(uri: Uri) {
        val id = ChatHistory.newId()
        val name = AttachmentReader.displayName(app, uri)
        attachments += Attachment(id, name, isImage = true, uploading = true)
        viewModelScope.launch {
            try {
                val dataUrl = withContext(Dispatchers.IO) { AttachmentReader.imageDataUrl(app, uri) }
                replaceAttachment(id) { it.copy(dataUrl = dataUrl, uploading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attachments.removeAll { it.id == id }
                error = "Couldn't read image: ${e.readable()}"
            }
        }
    }

    /** Images are sent to the model directly; other files are uploaded so Open WebUI can read them. */
    fun addFile(uri: Uri) {
        if (AttachmentReader.mimeType(app, uri).startsWith("image/")) return addImage(uri)
        val id = ChatHistory.newId()
        val name = AttachmentReader.displayName(app, uri)
        attachments += Attachment(id, name, isImage = false, uploading = true)
        viewModelScope.launch {
            try {
                val mime = AttachmentReader.mimeType(app, uri)
                val bytes = withContext(Dispatchers.IO) { AttachmentReader.readBytes(app, uri) }
                val item = client().uploadFile(name, mime, bytes)
                replaceAttachment(id) { it.copy(fileItem = item, uploading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attachments.removeAll { it.id == id }
                error = "Couldn't attach $name: ${e.readable()}"
            }
        }
    }

    fun removeAttachment(id: String) {
        attachments.removeAll { it.id == id }
    }

    private fun replaceAttachment(id: String, change: (Attachment) -> Attachment) {
        val i = attachments.indexOfFirst { it.id == id }
        if (i >= 0) attachments[i] = change(attachments[i])
    }

    /** Images on the server (attached in the web UI) need the API key to download. */
    suspend fun loadServerImage(url: String): ByteArray = client().fetchImage(url)

    // ---------- Sending, regenerating, editing ----------

    /** Returns false if the message couldn't be sent (so the UI keeps the typed text). */
    fun send(text: String): Boolean {
        val prompt = text.trim()
        if (attachments.any { it.uploading }) {
            error = "Wait for attachments to finish loading."
            return false
        }
        if ((prompt.isEmpty() && attachments.isEmpty()) || !canAct()) return false
        val t = thread
        val editing = editingId?.let { t.map.optJSONObject(it) }
        // An edit becomes a new version of that message: same parent, new branch.
        val parentId = if (editing != null) editing.str("parentId") else t.currentId
        editingId = null

        val files = JSONArray()
        editing?.optJSONArray("files")?.let { old -> for (i in 0 until old.length()) files.put(old.get(i)) }
        attachments.forEach { a ->
            when {
                a.isImage && a.dataUrl != null -> files.put(ChatHistory.imageFile(a.dataUrl))
                a.fileItem != null -> files.put(a.fileItem)
            }
        }
        attachments.clear()

        if (t.chatId == null && t.map.length() == 0) {
            t.title = prompt.lineSequence().firstOrNull()?.take(60)?.ifBlank { null } ?: NEW_CHAT_TITLE
            t.needsTitle = true
            currentTitle = t.title
        }
        val userId = ChatHistory.newId()
        ChatHistory.attach(t.map, ChatHistory.userMessage(userId, parentId, prompt, selectedModel, files))
        t.currentId = userId
        t.changedLocally = true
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
        t.changedLocally = true
        rebuild()
        reply(t, userId)
    }

    /** Tries again for a message whose reply failed (network drop, server error). */
    fun retry(userMessageId: String) {
        if (!canAct()) return
        val t = thread
        if (t.map.optJSONObject(userMessageId)?.str("role") != "user") return
        t.currentId = userMessageId
        rebuild()
        reply(t, userMessageId)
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
        t.changedLocally = true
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
        val options = RequestOptions(
            webSearch = webSearch,
            toolIds = selectedToolIds.toList(),
            files = ChatHistory.documents(t.map, userId),
            params = JSONObject(t.params.toString()),
        )
        val replyId = ChatHistory.newId()
        liveReply = ChatMessage(replyId, Role.ASSISTANT, "", modelName = modelName)
        isStreaming = true
        beginWork(t.title)

        streamJob = viewModelScope.launch {
            val raw = StringBuilder()       // answer text as streamed (may contain <think> tags)
            val reasoning = StringBuilder() // reasoning sent in its own field
            var thinkingStarted = 0L
            var thinkingEnded = 0L
            var lastShown = 0L

            /** Splits what has arrived into thinking and answer, and times the thinking. */
            fun snapshot(): ChatMessage {
                val inline = ChatHistory.thinkingOf(JSONObject().put("content", raw.toString()))?.text
                val thinking = listOfNotNull(reasoning.toString().trim().ifEmpty { null }, inline).joinToString("\n\n").ifEmpty { null }
                val answer = ChatHistory.clean(raw.toString())
                val now = SystemClock.uptimeMillis()
                if (thinking != null && thinkingStarted == 0L) thinkingStarted = now
                if (thinking != null && answer.isNotEmpty() && thinkingEnded == 0L) thinkingEnded = now
                val seconds = if (thinkingEnded > 0) ((thinkingEnded - thinkingStarted) / 1000).toInt().coerceAtLeast(1) else null
                return ChatMessage(replyId, Role.ASSISTANT, answer, modelName = modelName, thinking = thinking, thinkingSeconds = seconds)
            }

            try {
                client().streamChat(model, context, options).collect { delta ->
                    raw.append(delta.text)
                    reasoning.append(delta.reasoning)
                    // Redraw at most ~15 times a second; markdown re-renders on each update.
                    val now = SystemClock.uptimeMillis()
                    if (now - lastShown > 66) {
                        lastShown = now
                        val shown = snapshot()
                        if (liveReply?.id == replyId) liveReply = shown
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
                val result = snapshot()
                if (result.content.isNotEmpty() || result.thinking != null) {
                    // Also runs after Stop, so a partial answer is kept like in the web UI.
                    val seconds = result.thinkingSeconds
                        ?: if (thinkingStarted > 0) ((SystemClock.uptimeMillis() - thinkingStarted) / 1000).toInt().coerceAtLeast(1) else 0
                    val stored = (result.thinking?.let { ChatHistory.reasoningBlock(it, seconds) } ?: "") + result.content
                    ChatHistory.attach(t.map, ChatHistory.assistantMessage(replyId, userId, stored, model, modelName))
                    t.currentId = replyId
                    if (thread === t) rebuild()
                    if (!appVisible) Notifications.replyReady(app, t.title, result.content.ifEmpty { "(Thinking only)" })
                    // Keep the background service until the chat is saved, titled and has follow-ups.
                    val finishing = viewModelScope.launch {
                        if (!persist(t, model)) return@launch
                        if (t.needsTitle) generateTitle(t, model)
                        if (followUpsEnabled) generateFollowUps(t, model, replyId)
                    }
                    viewModelScope.launch { finishing.join(); endWork() }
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

    // ---------- Saving ----------

    private fun save(t: Conversation, model: String): Job = viewModelScope.launch { persist(t, model) }

    /** Saves the conversation to Open WebUI (and the offline copy). Returns false if it failed. */
    private suspend fun persist(t: Conversation, model: String): Boolean {
        val c = client()
        try {
            t.saveLock.withLock {
                val existing = t.chatId
                if (existing == null) {
                    val body = JSONObject().put("chat", ChatHistory.payload(t.title, model, t.map, t.currentId, t.params)).toString()
                    val id = c.createChat(body)
                    t.chatId = id
                    if (thread === t) currentChatId = id
                } else {
                    val body = JSONObject().put("chat", ChatHistory.payload(null, model, t.map, t.currentId, t.params)).toString()
                    c.updateChat(existing, body)
                }
                t.chatId?.let { cache.saveChat(it, t.title, t.map, t.currentId, model, t.params, t.folderId) }
            }
            loadChats(reset = true)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingSaves[t] = model
            error = "Couldn't save the chat to Open WebUI (will retry when you return to the app): ${e.readable()}"
            return false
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

    /** Asks Open WebUI for suggested next questions and stores them on the reply, like the web UI. */
    private suspend fun generateFollowUps(t: Conversation, model: String, replyId: String) {
        try {
            val context = ChatHistory.path(t.map, replyId).mapNotNull { ChatHistory.toChatMessage(it) }
            val followUps = client().generateFollowUps(model, context, t.chatId)
            if (followUps.isEmpty()) return
            val message = t.map.optJSONObject(replyId) ?: return
            message.put("followUps", JSONArray(followUps))
            if (thread === t) rebuild()
            persist(t, model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Optional extra: ignore failures.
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
