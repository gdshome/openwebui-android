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
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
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
        /** A temporary chat is never saved, on the server or the phone. */
        val temporary: Boolean = false,
    ) {
        val saveLock = Mutex()
        /** Set once the app changes this chat, so a slower server copy doesn't overwrite it. */
        var changedLocally = false
    }

    private val store = SettingsStore(app)
    private var cache = ChatCache(app, store.activeProfileId)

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
    /** Replies being streamed right now (several when comparing models), shown after [messages]. */
    val liveReplies = mutableStateListOf<ChatMessage>()
    var isStreaming by mutableStateOf(false); private set
    /** The text in the message box. Kept per chat and saved on the phone, so it isn't lost. */
    var draft by mutableStateOf(""); private set
    private var drafts: MutableMap<String, String> = store.loadDrafts()

    /** Which draft belongs to the open chat. */
    private fun draftKey(t: Conversation) = when {
        t.temporary -> "temporary"
        else -> t.chatId ?: "new"
    }

    fun updateDraft(text: String) {
        draft = text
        val key = draftKey(thread)
        if (text.isEmpty()) drafts.remove(key) else drafts[key] = text
        store.saveDrafts(drafts)
    }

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
    var checkingForUpdate by mutableStateOf(false); private set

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
        speechPlayer.release()
        cancelRecording()
        super.onCleared()
    }

    // ---------- Voice: read aloud and voice input ----------

    private val speechPlayer by lazy { SpeechPlayer(app) }
    private var speakJob: Job? = null
    /** Set once the server turns out to have no voice, so later replies go straight to the phone's. */
    private var serverVoiceMissing = false

    /** The reply being read aloud, if any. */
    var speakingId by mutableStateOf<String?>(null); private set
    var phoneVoice by mutableStateOf(store.phoneVoice); private set
    var serverVoiceInput by mutableStateOf(store.serverVoiceInput); private set

    fun changePhoneVoice(on: Boolean) {
        phoneVoice = on
        store.phoneVoice = on
        serverVoiceMissing = false
    }

    fun changeServerVoiceInput(on: Boolean) {
        serverVoiceInput = on
        store.serverVoiceInput = on
    }

    /** Reads a reply aloud, or stops if it's already being read. */
    fun speak(msg: ChatMessage) {
        if (speakingId == msg.id) return stopSpeaking()
        stopSpeaking()
        val text = SpeechText.plain(msg.content)
        if (text.isBlank()) return
        speakingId = msg.id
        speakJob = viewModelScope.launch {
            try {
                val spokenByServer = !phoneVoice && !serverVoiceMissing && speakWithServer(text)
                if (!spokenByServer) speechPlayer.speakOnPhone(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't read aloud: ${e.readable()}"
            } finally {
                if (speakingId == msg.id) speakingId = null
            }
        }
    }

    /**
     * Plays the server's voice, fetching the next piece while one plays. Returns false (so the
     * phone's voice is used) if the server has no voice set up or won't let this account use it.
     */
    private suspend fun speakWithServer(text: String): Boolean = coroutineScope {
        val c = client()
        val parts = SpeechText.chunks(text, max = 600, firstMax = 220)
        fun fetch(i: Int) = async { runCatching { c.speech(parts[i]) } }
        var next = fetch(0)
        for (i in parts.indices) {
            val audio = next.await().getOrElse { e ->
                if (i == 0 && (e !is HttpException || e.code in listOf(400, 401, 403, 404, 405, 500, 501, 503))) {
                    if (e is HttpException) serverVoiceMissing = true
                    return@coroutineScope false
                }
                throw e
            }
            if (i + 1 < parts.size) next = fetch(i + 1)
            speechPlayer.playAudio(audio)
        }
        true
    }

    fun stopSpeaking() {
        speakJob?.cancel()
        speakJob = null
        speakingId = null
    }

    var recording by mutableStateOf(false); private set
    /** When recording started (SystemClock.elapsedRealtime). */
    var recordingSince by mutableStateOf(0L); private set
    var transcribing by mutableStateOf(false); private set
    private var recorder: android.media.MediaRecorder? = null
    private var recordingFile: java.io.File? = null

    /** Starts recording for the server's speech-to-text. Needs the microphone permission. */
    fun startRecording() {
        if (recording || transcribing) return
        stopSpeaking()
        val file = java.io.File(app.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        @Suppress("DEPRECATION")
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) android.media.MediaRecorder(app) else android.media.MediaRecorder()
        try {
            r.setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16000)
            r.setAudioEncodingBitRate(48000)
            r.setOutputFile(file.path)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            file.delete()
            error = "Couldn't start recording: ${e.message ?: e.javaClass.simpleName}"
            return
        }
        recorder = r
        recordingFile = file
        recordingSince = SystemClock.elapsedRealtime()
        recording = true
    }

    /** Stops the recorder; false if nothing usable was recorded. */
    private fun stopRecorder(): Boolean {
        val r = recorder ?: return false
        recorder = null
        recording = false
        return try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            false // stopped too soon after starting
        } finally {
            r.release()
        }
    }

    fun cancelRecording() {
        stopRecorder()
        recordingFile?.delete()
        recordingFile = null
    }

    /** Stops recording and turns it into text with the server; [onText] gets the words. */
    fun finishRecording(onText: (String) -> Unit) {
        val file = recordingFile
        recordingFile = null
        val ok = stopRecorder()
        if (!ok || file == null || file.length() == 0L) {
            file?.delete()
            error = "Nothing was recorded. Speak for a moment before tapping done."
            return
        }
        transcribing = true
        viewModelScope.launch {
            try {
                val text = client().transcribe(file, "audio/mp4")
                if (text.isBlank()) error = "No speech was recognised." else onText(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when {
                    e is HttpException && (e.code == 401 || e.code == 403) -> "Your account isn't allowed to use speech-to-text on this server."
                    else -> "Couldn't turn speech into text: ${e.readable()}"
                }
            } finally {
                transcribing = false
                file.delete()
            }
        }
    }

    // ---------- Settings & models ----------

    fun refreshModels() {
        if (!isConfigured || modelsLoading) return
        modelsLoading = true
        viewModelScope.launch {
            try {
                models = client().listModels()
                loadPinnedModels()
                checkAdmin()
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

    fun saveSettings(url: String, key: String, name: String = serverName) {
        store.profileName = name.trim()
        serverName = store.profileName
        val newUrl = OpenWebUiClient.normalizeUrl(url)
        val newKey = key.trim()
        val serverChanged = newUrl != baseUrl
        val changed = serverChanged || newKey != apiKey
        baseUrl = newUrl; store.baseUrl = newUrl
        apiKey = newKey; store.apiKey = newKey
        servers = store.profiles
        activeServerId = store.activeProfileId
        cache = ChatCache(app, activeServerId)
        serverName = store.profileName // named after the server's address if left blank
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

    var replyNotifications by mutableStateOf(store.replyNotifications); private set

    fun changeReplyNotifications(enabled: Boolean) {
        replyNotifications = enabled
        store.replyNotifications = enabled
    }

    fun setFollowUps(enabled: Boolean) {
        followUpsEnabled = enabled
        store.followUps = enabled
    }

    // ---------- Servers ----------

    var servers by mutableStateOf(store.profiles); private set
    var activeServerId by mutableStateOf(store.activeProfileId); private set
    var serverName by mutableStateOf(store.profileName); private set

    fun switchServer(id: String) {
        if (id == activeServerId) return
        store.switchTo(id)
        reloadServer()
    }

    /** Starts a new, empty server entry; the settings screen then fills in its details. */
    fun addServer() {
        store.addProfile()
        reloadServer()
    }

    fun removeServer(id: String) {
        ChatCache(app, id).clear()
        store.removeProfile(id)
        reloadServer()
    }

    /** Everything on screen belongs to one server, so switching starts afresh. */
    private fun reloadServer() {
        stop()
        loadJob?.cancel()
        servers = store.profiles
        activeServerId = store.activeProfileId
        serverName = store.profileName
        baseUrl = store.baseUrl
        apiKey = store.apiKey
        selectedModel = store.model
        compareModel = null
        cache = ChatCache(app, activeServerId)
        drafts = store.loadDrafts()
        loadHiddenState()
        newChat()
        models = emptyList(); tools = emptyList(); knowledge = emptyList(); prompts = emptyList()
        functions = emptyList(); memories = emptyList()
        pinnedModels.clear(); users.clear(); isAdmin = false; modelUsage = emptyList(); userUsage = emptyList()
        workspaceItems.clear(); workspaceErrors.clear()
        chats.clear(); pinnedChats.clear(); folders.clear(); folderChats.clear(); expandedFolders.clear()
        searchResults.clear(); archivedChats.clear(); pendingSaves.clear()
        searchQuery = ""
        offline = false
        chatsEnd = false
        if (isConfigured) {
            showCachedLists()
            refreshModels()
            loadChats(reset = true)
        }
    }

    // ---------- Appearance ----------

    var themeMode by mutableStateOf(store.themeMode); private set
    var textScale by mutableStateOf(store.textScale); private set

    fun setTheme(mode: ThemeMode) {
        themeMode = mode
        store.themeMode = mode
    }

    fun setTextSize(scale: Float) {
        textScale = scale
        store.textScale = scale
    }

    // ---------- Temporary chats ----------

    /** The open chat is temporary: not saved anywhere. */
    var temporaryChat by mutableStateOf(false); private set

    fun newTemporaryChat() {
        newChat()
        showThread(Conversation(null, "Temporary chat", JSONObject(), null, temporary = true))
    }

    // ---------- Saved prompts ----------

    var prompts by mutableStateOf<List<PromptInfo>>(emptyList()); private set
    private var promptsLoaded = false

    fun loadPrompts() {
        if (promptsLoaded || !isConfigured) return
        promptsLoaded = true
        viewModelScope.launch {
            try {
                prompts = client().listPrompts()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                promptsLoaded = false
            }
        }
    }

    /** A prompt's text, with the simple variables the web UI fills in. */
    fun fillPrompt(p: PromptInfo): String {
        val now = java.time.LocalDateTime.now()
        return p.content
            .replace("{{CURRENT_DATE}}", now.toLocalDate().toString())
            .replace("{{CURRENT_TIME}}", now.toLocalTime().withNano(0).toString())
            .replace("{{CURRENT_DATETIME}}", now.withNano(0).toString().replace('T', ' '))
            .replace("{{CURRENT_WEEKDAY}}", now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()))
    }

    // ---------- Ratings ----------

    /** 👍 (1) or 👎 (-1) for a reply, sent to Open WebUI's evaluations like the web UI. */
    fun rate(replyId: String, rating: Int) {
        val t = thread
        val chatId = t.chatId
        if (t.temporary || chatId == null) {
            error = "Only saved chats can be rated."
            return
        }
        val message = t.map.optJSONObject(replyId) ?: return
        val annotation = message.optJSONObject("annotation") ?: JSONObject().also { message.put("annotation", it) }
        if (annotation.optInt("rating", 0) == rating) return
        annotation.put("rating", rating)
        rebuild()
        viewModelScope.launch {
            try {
                val c = client()
                val snapshot = JSONObject(c.getChatJson(chatId))
                val siblings = ChatHistory.siblings(t.map, replyId).filter { it != replyId }
                    .mapNotNull { t.map.optJSONObject(it)?.str("model") }
                val data = JSONObject().put("rating", rating).put("model_id", message.str("model") ?: selectedModel)
                if (siblings.isNotEmpty()) data.put("sibling_model_ids", JSONArray(siblings))
                val meta = JSONObject()
                    .put("model_id", message.str("model") ?: selectedModel)
                    .put("message_id", replyId)
                    .put("message_index", ChatHistory.path(t.map, replyId).size)
                    .put("chat_id", chatId)
                val feedback = JSONObject().put("type", "rating").put("data", data).put("meta", meta)
                    .put("snapshot", JSONObject().put("chat", snapshot))
                c.sendFeedback(message.str("feedbackId"), feedback)?.let { message.put("feedbackId", it) }
                persist(t, selectedModel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't send rating: ${e.readable()}"
            }
        }
    }

    // ---------- Sharing and archive ----------

    /** The open chat as plain text, for sharing to other apps. */
    fun chatAsText(): String = buildString {
        append(currentTitle).append("\n\n")
        messages.forEach { m ->
            append(if (m.role == Role.USER) "You" else (m.modelName ?: "Assistant")).append(":\n")
            append(m.content.trim()).append("\n\n")
        }
    }.trim()

    /** Makes a share link for a chat (anyone signed in to your Open WebUI can open it). */
    fun shareLink(chatId: String, onLink: (String) -> Unit) {
        viewModelScope.launch {
            try {
                onLink(client().shareChat(chatId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't create a share link: ${e.readable()}"
            }
        }
    }

    val archivedChats = mutableStateListOf<ChatSummary>()
    var archivedLoading by mutableStateOf(false); private set

    fun loadArchived() {
        if (archivedLoading || !isConfigured) return
        archivedLoading = true
        viewModelScope.launch {
            try {
                val list = client().listArchivedChats(1)
                archivedChats.clear()
                archivedChats.addAll(list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load archived chats: ${e.readable()}"
            } finally {
                archivedLoading = false
            }
        }
    }

    /** Archives a chat, or brings it back from the archive. */
    fun toggleArchive(chatId: String) {
        viewModelScope.launch {
            try {
                val archived = client().toggleArchive(chatId)
                if (archived && thread.chatId == chatId) newChat()
                archivedChats.removeAll { it.id == chatId }
                if (archived) cache.removeChat(chatId)
                folderChats.clear()
                refreshChatLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't archive: ${e.readable()}"
            }
        }
    }

    // ---------- Memories ----------

    var memories by mutableStateOf<List<MemoryInfo>>(emptyList()); private set
    var memoriesLoading by mutableStateOf(false); private set
    var memoriesError by mutableStateOf<String?>(null); private set

    fun loadMemories() {
        if (memoriesLoading || !isConfigured) return
        memoriesLoading = true
        memoriesError = null
        viewModelScope.launch {
            try {
                memories = client().listMemories()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                memoriesError = "Couldn't load memories: ${e.readable()}"
            } finally {
                memoriesLoading = false
            }
        }
    }

    /** [id] null = add a new memory. Empty [content] for an existing one deletes it. */
    fun saveMemory(id: String?, content: String) {
        viewModelScope.launch {
            try {
                val c = client()
                when {
                    id == null -> if (content.isNotBlank()) c.addMemory(content.trim())
                    content.isBlank() -> c.deleteMemory(id)
                    else -> c.updateMemory(id, content.trim())
                }
                memories = c.listMemories()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't save memory: ${e.readable()}"
            }
        }
    }

    fun deleteMemory(id: String) = saveMemory(id, "")

    // ---------- Function settings ("valves") ----------

    /** The settings form for a Function: (schema, current values), or null if it has none. */
    suspend fun loadValves(functionId: String, user: Boolean): Result<Pair<JSONObject, JSONObject>?> = try {
        Result.success(client().getValves(functionId, user))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(Exception(e.readable()))
    }

    suspend fun saveValves(functionId: String, user: Boolean, values: JSONObject): Result<Unit> = try {
        client().updateValves(functionId, user, values)
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(Exception(e.readable()))
    }

    // ---------- Workspace (models, knowledge, prompts, tools) ----------

    val workspaceItems = mutableStateMapOf<WorkspaceKind, List<WorkspaceItem>>()
    val workspaceLoading = mutableStateListOf<WorkspaceKind>()
    val workspaceErrors = mutableStateMapOf<WorkspaceKind, String>()

    fun loadWorkspace(kind: WorkspaceKind) {
        if (kind in workspaceLoading || !isConfigured) return
        workspaceLoading += kind
        workspaceErrors.remove(kind)
        viewModelScope.launch {
            try {
                workspaceItems[kind] = client().listWorkspace(kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                workspaceErrors[kind] = if (e is HttpException && (e.code == 401 || e.code == 403))
                    "Your account doesn't have access to ${kind.label} in the Workspace."
                else "Couldn't load ${kind.label.lowercase()}: ${e.readable()}"
            } finally {
                workspaceLoading -= kind
            }
        }
    }

    /** After a change, refresh the list and anything in the app that shows these items. */
    private fun workspaceChanged(kind: WorkspaceKind) {
        loadWorkspace(kind)
        when (kind) {
            WorkspaceKind.MODELS -> { models = emptyList(); refreshModels() }
            WorkspaceKind.PROMPTS -> { promptsLoaded = false; prompts = emptyList() }
            WorkspaceKind.TOOLS -> tools = emptyList()
            WorkspaceKind.KNOWLEDGE -> knowledge = emptyList()
            WorkspaceKind.FUNCTIONS -> { functions = emptyList(); loadFunctions(); models = emptyList(); refreshModels() }
        }
    }

    fun toggleWorkspaceModel(item: WorkspaceItem) {
        viewModelScope.launch {
            try {
                client().toggleWorkspaceModel(item.id)
                workspaceChanged(WorkspaceKind.MODELS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't change ${item.name}: ${e.readable()}"
            }
        }
    }

    fun deleteWorkspaceItem(kind: WorkspaceKind, item: WorkspaceItem) {
        viewModelScope.launch {
            try {
                client().deleteWorkspace(kind, item)
                workspaceChanged(kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't delete ${item.name}: ${e.readable()}"
            }
        }
    }

    fun createKnowledgeBase(name: String, description: String) {
        val clean = name.trim().ifEmpty { return }
        viewModelScope.launch {
            try {
                client().createKnowledge(clean, description.trim())
                workspaceChanged(WorkspaceKind.KNOWLEDGE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't create knowledge base: ${e.readable()}"
            }
        }
    }

    // Editing (the editors call these and show the result themselves)

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(Exception(e.readable()))
    }

    suspend fun loadWorkspaceItem(kind: WorkspaceKind, item: WorkspaceItem): Result<JSONObject> =
        attempt { client().getWorkspaceItem(kind, item) }

    suspend fun saveWorkspaceModel(model: JSONObject, isNew: Boolean): Result<Unit> =
        attempt { client().saveModel(model, isNew) }.onSuccess { workspaceChanged(WorkspaceKind.MODELS) }

    suspend fun saveWorkspacePrompt(id: String?, oldCommand: String?, command: String, name: String, content: String, tags: JSONArray?): Result<Unit> =
        attempt { client().savePrompt(id, oldCommand, command, name, content, tags) }.onSuccess { workspaceChanged(WorkspaceKind.PROMPTS) }

    suspend fun saveWorkspaceTool(id: String, name: String, description: String, content: String, oldMeta: JSONObject?, isNew: Boolean): Result<Unit> =
        attempt { client().saveTool(id, name, description, content, oldMeta, isNew) }.onSuccess { workspaceChanged(WorkspaceKind.TOOLS) }

    suspend fun saveWorkspaceFunction(id: String, name: String, description: String, content: String, oldMeta: JSONObject?, isNew: Boolean): Result<Unit> =
        attempt { client().saveFunction(id, name, description, content, oldMeta, isNew) }.onSuccess { workspaceChanged(WorkspaceKind.FUNCTIONS) }

    /** [global] = false turns a function on/off; true makes a filter/action apply to all models. */
    fun toggleWorkspaceFunction(item: WorkspaceItem, global: Boolean) {
        viewModelScope.launch {
            try {
                val c = client()
                if (global) c.toggleFunctionGlobal(item.id) else c.toggleFunction(item.id)
                workspaceChanged(WorkspaceKind.FUNCTIONS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is HttpException && (e.code == 401 || e.code == 403)) "Only admins can change functions."
                else "Couldn't change ${item.name}: ${e.readable()}"
            }
        }
    }

    suspend fun saveWorkspaceKnowledge(id: String, name: String, description: String): Result<Unit> =
        attempt { client().updateKnowledge(id, name, description) }.onSuccess { workspaceChanged(WorkspaceKind.KNOWLEDGE) }

    suspend fun knowledgeFiles(id: String): Result<List<Triple<String, String, Long>>> = attempt { client().knowledgeFiles(id) }

    suspend fun addKnowledgeFile(id: String, uri: Uri): Result<Unit> = attempt {
        val name = AttachmentReader.displayName(app, uri)
        val mime = AttachmentReader.mimeType(app, uri)
        val bytes = withContext(Dispatchers.IO) { AttachmentReader.readBytes(app, uri) }
        client().addKnowledgeFile(id, name, mime, bytes)
    }

    suspend fun removeKnowledgeFile(id: String, fileId: String): Result<Unit> = attempt { client().removeKnowledgeFile(id, fileId) }

    /** The export file's contents (all items of [kind], or only [onlyId]). */
    suspend fun exportWorkspaceJson(kind: WorkspaceKind, onlyId: String? = null): Result<String> = try {
        Result.success(client().exportWorkspace(kind, onlyId))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(Exception(e.readable()))
    }

    /** Imports a JSON export (from the web UI or this app) and reports how it went. */
    fun importWorkspaceJson(kind: WorkspaceKind, text: String) {
        val items = try {
            val trimmed = text.trim()
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> JSONObject(trimmed).let { o ->
                    // Accept a single item, or a wrapper like {"models": [...]}.
                    o.optJSONArray(kind.fileName) ?: o.optJSONArray("items") ?: JSONArray().put(o)
                }
            }
        } catch (e: Exception) {
            error = "That file isn't a JSON export."
            return
        }
        if (items.length() == 0) {
            error = "The file has no ${kind.label.lowercase()} in it."
            return
        }
        viewModelScope.launch {
            try {
                val (ok, failed) = client().importWorkspace(kind, items)
                error = when {
                    failed == 0 -> "Imported $ok ${kind.label.lowercase()}."
                    ok == 0 -> "Nothing imported: the server refused all $failed (they may already exist, or need permission)."
                    else -> "Imported $ok; $failed couldn't be imported (they may already exist)."
                }
                workspaceChanged(kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Import failed: ${e.readable()}"
            }
        }
    }

    // ---------- Folder management ----------

    fun createFolder(name: String, parentId: String?) {
        val clean = name.trim().ifEmpty { return }
        viewModelScope.launch {
            try {
                client().createFolder(clean, parentId)
                parentId?.let { if (it !in expandedFolders) expandedFolders.add(it) }
                loadChats(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't create folder: ${e.readable()}"
            }
        }
    }

    fun renameFolder(id: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        viewModelScope.launch {
            try {
                client().renameFolder(id, clean)
                loadChats(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't rename folder: ${e.readable()}"
            }
        }
    }

    /** [deleteChats] false keeps the folder's chats (they move out of it). */
    fun deleteFolder(id: String, deleteChats: Boolean) {
        viewModelScope.launch {
            try {
                client().deleteFolder(id, deleteChats)
                expandedFolders.remove(id)
                folderChats.clear()
                if (deleteChats && thread.folderId == id) newChat()
                loadChats(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't delete folder: ${e.readable()}"
            }
        }
    }

    // ---------- Favourite models (shared with the web UI's pinned models) ----------

    val pinnedModels = mutableStateListOf<String>()

    private fun loadPinnedModels() {
        viewModelScope.launch {
            try {
                val ui = client().getUserSettings().optJSONObject("ui")
                val pinned = ui?.optJSONArray("pinnedModels")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                pinnedModels.clear()
                pinnedModels.addAll(pinned.filter { it.isNotEmpty() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not essential: the picker just shows no favourites.
            }
        }
    }

    /** Stars or un-stars a model. Saved in your Open WebUI settings, so the web UI pins it too. */
    fun togglePinnedModel(id: String) {
        if (id in pinnedModels) pinnedModels.remove(id) else pinnedModels.add(id)
        val wanted = pinnedModels.toList()
        viewModelScope.launch {
            try {
                val c = client()
                // Read the full settings and change only the pins, so nothing else is lost.
                val settings = c.getUserSettings()
                val ui = settings.optJSONObject("ui") ?: JSONObject().also { settings.put("ui", it) }
                ui.put("pinnedModels", JSONArray(wanted))
                c.updateUserSettings(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't save favourite: ${e.readable()}"
            }
        }
    }

    /** Models with favourites first, each group in name order. */
    val sortedModels: List<ModelInfo>
        get() = models.sortedWith(compareBy({ it.id !in pinnedModels }, { it.name.lowercase() }))

    // ---------- Admin: users and usage ----------

    /** Whether this account is an Open WebUI admin (shows the Admin page). */
    var isAdmin by mutableStateOf(false); private set
    val users = mutableStateListOf<UserInfo>()
    var usersTotal by mutableStateOf(0); private set
    var usersLoading by mutableStateOf(false); private set
    var usersQuery by mutableStateOf(""); private set
    private var usersPage = 0
    private var usersJob: Job? = null

    private fun checkAdmin() {
        viewModelScope.launch {
            isAdmin = try {
                client().listUsers(1, null) != null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
    }

    fun searchUsers(query: String) {
        usersQuery = query
        loadUsers(reset = true, debounce = true)
    }

    fun loadUsers(reset: Boolean = false, debounce: Boolean = false) {
        if (!reset && (usersLoading || users.size >= usersTotal)) return
        usersJob?.cancel()
        usersLoading = true
        usersJob = viewModelScope.launch {
            try {
                if (debounce) delay(350)
                val page = if (reset) 1 else usersPage + 1
                val result = client().listUsers(page, usersQuery.trim().ifEmpty { null })
                if (result == null) {
                    isAdmin = false
                    return@launch
                }
                if (reset) users.clear()
                val known = users.mapTo(HashSet()) { it.id }
                users.addAll(result.first.filter { it.id !in known })
                usersTotal = maxOf(result.second, users.size)
                usersPage = page
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't load users: ${e.readable()}"
            } finally {
                usersLoading = false
            }
        }
    }

    /** Approve a pending sign-up ("user"), make admin, or change back. */
    fun setUserRole(user: UserInfo, role: String) {
        viewModelScope.launch {
            try {
                client().setUserRole(user, role)
                val i = users.indexOfFirst { it.id == user.id }
                if (i >= 0) users[i] = users[i].copy(role = role)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't change role: ${e.readable()}"
            }
        }
    }

    fun removeUser(user: UserInfo) {
        viewModelScope.launch {
            try {
                client().deleteUser(user.id)
                users.removeAll { it.id == user.id }
                usersTotal = (usersTotal - 1).coerceAtLeast(users.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't delete user: ${e.readable()}"
            }
        }
    }

    /** Usage time range in days (null = all time). */
    var usageDays by mutableStateOf<Int?>(7); private set
    var modelUsage by mutableStateOf<List<UsageRow>>(emptyList()); private set
    var userUsage by mutableStateOf<List<UsageRow>>(emptyList()); private set
    var usageLoading by mutableStateOf(false); private set
    var usageError by mutableStateOf<String?>(null); private set

    fun loadUsage(days: Int? = usageDays) {
        usageDays = days
        usageLoading = true
        usageError = null
        viewModelScope.launch {
            try {
                val since = days?.let { System.currentTimeMillis() / 1000 - it * 86_400L }
                val (byModel, byUser) = client().usage(since)
                modelUsage = byModel
                userUsage = byUser
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                usageError = e.readable()
            } finally {
                usageLoading = false
            }
        }
    }

    // ---------- Branch map ----------

    /** The open chat's versions as an outline (see [ChatHistory.branchMap]). */
    fun branchMap(): List<ChatHistory.BranchRow> = ChatHistory.branchMap(thread.map, thread.currentId)

    /** Shows the branch through [messageId] (continuing to its newest reply). */
    fun jumpToBranch(messageId: String) {
        if (isStreaming) return
        val t = thread
        if (!t.map.has(messageId)) return
        t.currentId = ChatHistory.deepestLeaf(t.map, messageId)
        t.changedLocally = true
        rebuild()
        if (t.chatId != null) save(t, selectedModel)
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
                    if (hiddenFolderIds.isNotEmpty()) {
                        // Forget hidden folders that were deleted, then re-check what's inside them.
                        if (folderList.isNotEmpty()) {
                            val gone = hiddenFolderIds.filter { id -> folderList.none { it.id == id } }
                            if (gone.isNotEmpty()) {
                                hiddenFolderIds.removeAll(gone)
                                store.saveHiddenFolders(activeServerId, hiddenFolderIds.toSet())
                            }
                        }
                        refreshHiddenChats()
                    }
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
                // Moving into or out of a hidden folder hides or shows the chat straight away.
                hiddenChatIds = if (isFolderHidden(folderId)) hiddenChatIds + id else hiddenChatIds - id
                store.saveHiddenChats(activeServerId, hiddenChatIds)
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
        // Each time the app is opened, at most every 20 minutes (GitHub allows 60 checks an hour).
        if (!manual && now - prefs.getLong("last_update_check", 0L) < 20 * 60 * 1000L) return
        prefs.edit().putLong("last_update_check", now).apply()
        if (manual) {
            if (checkingForUpdate) return
            checkingForUpdate = true
            updateStatus = "Checking…"
        }
        viewModelScope.launch {
            try {
                val latest = Updater.latest()
                val installed = Updater.currentVersionCode(app)
                val found = latest?.takeIf { it.versionCode > installed }
                update = found
                if (found != null) updateDismissed = false
                if (manual) {
                    val mine = Updater.installedVersionName(app)
                    updateStatus = when {
                        latest == null -> "No versions have been published on GitHub yet."
                        found != null -> "Version ${found.versionName} is available (you have $mine). Tap Download to get it."
                        else -> "You're up to date: you have $mine · newest on GitHub ${latest.versionName}."
                    }
                    // Also say it out loud, in case the message is off the bottom of the screen.
                    android.widget.Toast.makeText(app, updateStatus, android.widget.Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (manual) {
                    updateStatus = "Couldn't check for updates: ${e.readable()}"
                    android.widget.Toast.makeText(app, updateStatus, android.widget.Toast.LENGTH_LONG).show()
                }
            } finally {
                if (manual) checkingForUpdate = false
            }
        }
    }

    /** Opens the page with every version, in the browser (works whatever the check says). */
    fun openDownloadsPage() {
        try {
            Updater.openPage(app, Updater.releasesPage())
        } catch (e: Exception) {
            updateStatus = "Couldn't open the downloads page: ${e.readable()}"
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

    // ---------- Hidden folders ----------
    // Folders marked hidden (on this phone, per server) and everything inside them are left out
    // of the chat list, search and pinned chats until unlocked with fingerprint or screen lock.

    /** Folders marked hidden on this server. */
    val hiddenFolderIds = mutableStateListOf<String>().apply { addAll(store.hiddenFolders(store.activeProfileId)) }
    /** Chats inside hidden folders (search and pinned lists don't say which folder a chat is in). */
    private var hiddenChatIds by mutableStateOf(store.hiddenChats(store.activeProfileId))
    var hiddenUnlocked by mutableStateOf(false); private set
    var showHiddenEntry by mutableStateOf(store.showHiddenEntry); private set

    private fun loadHiddenState() {
        hiddenFolderIds.clear()
        hiddenFolderIds.addAll(store.hiddenFolders(activeServerId))
        hiddenChatIds = store.hiddenChats(activeServerId)
        hiddenUnlocked = false
    }

    fun changeShowHiddenEntry(on: Boolean) {
        showHiddenEntry = on
        store.showHiddenEntry = on
    }

    /** True if the folder, or a folder it's inside, is hidden. */
    fun isFolderHidden(id: String?): Boolean {
        var current = id
        var depth = 0
        while (current != null && depth++ < 64) {
            if (current in hiddenFolderIds) return true
            current = folders.firstOrNull { it.id == current }?.parentId
        }
        return false
    }

    /** Whether a folder is shown in the chat list right now. */
    fun showFolder(folder: FolderInfo): Boolean = hiddenUnlocked || !isFolderHidden(folder.id)

    /** A chat list without the chats in hidden folders (unless they're unlocked). */
    fun visibleChats(list: List<ChatSummary>): List<ChatSummary> =
        if (hiddenUnlocked || hiddenChatIds.isEmpty()) list else list.filter { it.id !in hiddenChatIds }

    fun isChatHidden(id: String?): Boolean = id != null && id in hiddenChatIds

    private fun isConversationHidden(t: Conversation): Boolean = isChatHidden(t.chatId) || isFolderHidden(t.folderId)

    fun setFolderHidden(id: String, hidden: Boolean) {
        if (hidden) { if (id !in hiddenFolderIds) hiddenFolderIds.add(id) } else hiddenFolderIds.remove(id)
        store.saveHiddenFolders(activeServerId, hiddenFolderIds.toSet())
        if (hidden && !hiddenUnlocked) expandedFolders.remove(id)
        refreshHiddenChats()
    }

    /** Called after fingerprint / screen lock succeeds. */
    fun unlockHidden() {
        hiddenUnlocked = true
    }

    /** Hides them again; an open hidden chat is closed. */
    fun lockHidden() {
        if (!hiddenUnlocked) return
        hiddenUnlocked = false
        if (isConversationHidden(thread)) newChat()
        hiddenFolderIds.forEach { expandedFolders.remove(it) }
    }

    /** Finds which chats are inside hidden folders (and their subfolders). */
    private fun refreshHiddenChats() {
        if (hiddenFolderIds.isEmpty()) {
            hiddenChatIds = emptySet()
            store.saveHiddenChats(activeServerId, emptySet())
            return
        }
        val server = activeServerId
        viewModelScope.launch {
            try {
                val c = client()
                val ids = HashSet<String>()
                for (folder in folders.filter { isFolderHidden(it.id) }) {
                    var page = 1
                    while (page <= 100) {
                        val items = c.listFolderChats(folder.id, page)
                        if (items.isEmpty() || !items.fold(false) { added, chat -> ids.add(chat.id) || added }) break
                        page++
                    }
                }
                if (server != activeServerId) return@launch
                hiddenChatIds = ids
                store.saveHiddenChats(server, ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Keep the last known list (it's saved on the phone), e.g. when offline.
            }
        }
    }

    // ---------- Backup ----------

    /** What a backup or import is doing right now, or null. */
    var backupBusy by mutableStateOf<String?>(null); private set

    private fun toast(text: String) = android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()

    private fun countText(n: Int) = if (n == 1) "1 chat" else "$n chats"

    /** Saves every chat on this server to [uri], in the web UI's export format. */
    fun exportAllChats(uri: Uri) {
        if (backupBusy != null) return
        backupBusy = "Exporting chats…"
        viewModelScope.launch {
            try {
                val c = client()
                val count = withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { out -> c.exportAllChats(out) }
                        ?: throw IOException("Can't write to that file")
                }
                toast("Exported ${countText(count)}.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't export chats: ${e.readable()}"
            } finally {
                backupBusy = null
            }
        }
    }

    /** A file name for backing up the open chat. */
    val currentChatFileName: String get() = ChatBackup.fileName(currentTitle)

    /** Saves the open chat to [uri] (as a one-chat backup that Import, or the web UI, can read back). */
    fun exportCurrentChat(uri: Uri) {
        if (backupBusy != null) return
        val t = thread
        backupBusy = "Exporting chat…"
        viewModelScope.launch {
            try {
                // The server's copy keeps its folder, pin and tags; the phone's copy works offline.
                val record = t.chatId?.takeIf { !t.temporary }?.let { id ->
                    try { client().chatRecord(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                } ?: run {
                    val now = System.currentTimeMillis() / 1000
                    JSONObject()
                        .put("title", t.title)
                        .put("chat", ChatHistory.payload(t.title, selectedModel, t.map, t.currentId, t.params))
                        .put("folder_id", t.folderId ?: JSONObject.NULL)
                        .put("pinned", false)
                        .put("meta", JSONObject())
                        .put("created_at", now)
                        .put("updated_at", now)
                }
                val text = JSONArray().put(record).toString(2)
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
                        ?: throw IOException("Can't write to that file")
                }
                toast("Chat exported.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't export the chat: ${e.readable()}"
            } finally {
                backupBusy = null
            }
        }
    }

    /** Adds the chats in a backup file (one or many, from this app or the web UI) to this server. */
    fun importChats(uri: Uri) {
        if (backupBusy != null) return
        backupBusy = "Importing chats…"
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IOException("Can't read that file")
                }
                val known = folders.map { it.id }.toSet()
                val chats = try {
                    withContext(Dispatchers.Default) { ChatBackup.parse(text, known) }
                } catch (e: org.json.JSONException) {
                    error = "That file isn't a chat backup (it should be a .json file exported from this app or Open WebUI)."
                    return@launch
                }
                if (chats.isEmpty()) {
                    error = "No chats were found in that file."
                    return@launch
                }
                val c = client()
                var added = 0
                for (batch in chats.chunked(50)) {
                    backupBusy = "Importing chats… ${added + batch.size}/${chats.size}"
                    added += c.importChats(batch)
                }
                loadChats(reset = true)
                toast("Imported ${countText(added)}.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is HttpException && (e.code == 401 || e.code == 403)) {
                    "Your account isn't allowed to import chats on this server."
                } else {
                    "Couldn't import chats: ${e.readable()}"
                }
            } finally {
                backupBusy = null
            }
        }
    }

    /** Set when something is shared into the app, so the chat screen comes to the front. */
    var showChatForShare by mutableStateOf(false); private set

    fun shareShown() {
        showChatForShare = false
    }

    /** Starts a new chat with what another app shared: [text] goes in the message box, files are attached. */
    fun receiveShare(text: String?, uris: List<Uri>) {
        if (!isConfigured) {
            error = "Set up your Open WebUI server first, then share again."
            return
        }
        newChat()
        uris.take(10).forEach(::addFile) // images are recognised and sent as pictures
        if (!text.isNullOrBlank()) updateDraft(if (draft.isBlank()) text else draft.trimEnd() + "\n\n" + text)
        showChatForShare = true
    }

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
        temporaryChat = t.temporary
        draft = drafts[draftKey(t)].orEmpty()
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

    /** A second model to compare against (each message goes to both), or null. */
    var compareModel by mutableStateOf<String?>(null); private set

    fun setCompare(id: String?) {
        compareModel = id?.takeIf { it != selectedModel }
    }

    fun modelInfo(id: String?) = models.firstOrNull { it.id == id }
    private fun modelName(id: String) = modelInfo(id)?.name ?: id

    /** The models a new message goes to: the selected one, plus the comparison model if any. */
    private fun targetModels(): List<String> =
        listOfNotNull(selectedModel, compareModel?.takeIf { c -> c != selectedModel && models.any { it.id == c } })

    /** When on, sending creates an image from the text instead of chatting. */
    var imageMode by mutableStateOf(false); private set

    fun toggleImageMode() {
        imageMode = !imageMode
    }

    /** Returns false if the message couldn't be sent (so the UI keeps the typed text). */
    fun send(text: String): Boolean {
        if (imageMode) return createImage(text)
        val prompt = text.trim()
        if (attachments.any { it.uploading }) {
            error = "Wait for attachments to finish loading."
            return false
        }
        if ((prompt.isEmpty() && attachments.isEmpty()) || !canAct()) return false
        val t = thread
        val targets = targetModels()
        val editing = editingId?.let { t.map.optJSONObject(it) }

        // Images only work with models that can see them; Open WebUI marks the ones that can't.
        val editingHasImages = editing?.optJSONArray("files")?.let { f ->
            (0 until f.length()).any { f.optJSONObject(it)?.str("type") == "image" }
        } == true
        if (attachments.any { it.isImage } || editingHasImages) {
            val blind = targets.mapNotNull { modelInfo(it) }.filter { !it.vision }
            if (blind.isNotEmpty()) {
                error = "${blind.joinToString { it.name }} can't see images. Choose a model marked 👁, or remove the image."
                return false
            }
        }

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
            t.needsTitle = !t.temporary
            currentTitle = t.title
        }
        val userId = ChatHistory.newId()
        ChatHistory.attach(t.map, ChatHistory.userMessage(userId, parentId, prompt, targets, files))
        t.currentId = userId
        t.changedLocally = true
        rebuild()
        startReplies(t, userId, targets)
        return true
    }

    /** Creates an image from [text] with the server's image generation, as a reply in this chat. */
    private fun createImage(text: String): Boolean {
        val prompt = text.trim()
        if (prompt.isEmpty() || isStreaming || chatLoading) return false
        if (attachments.isNotEmpty()) {
            error = "Image creation uses your description only. Remove the attachments first."
            return false
        }
        error = null
        val t = thread
        if (t.chatId == null && t.map.length() == 0) {
            t.title = prompt.lineSequence().firstOrNull()?.take(60)?.ifBlank { null } ?: NEW_CHAT_TITLE
            t.needsTitle = false // the description is a good title already
            currentTitle = t.title
        }
        val userId = ChatHistory.newId()
        ChatHistory.attach(t.map, ChatHistory.userMessage(userId, t.currentId, prompt, listOf(selectedModel)))
        t.currentId = userId
        t.changedLocally = true
        rebuild()
        imageReply(t, userId, prompt)
        return true
    }

    /** Creates the image for the description in [userId] and stores it as that message's reply. */
    private fun imageReply(t: Conversation, userId: String, prompt: String) {
        val replyId = ChatHistory.newId()
        liveReplies.clear()
        liveReplies += ChatMessage(replyId, Role.ASSISTANT, "", modelName = IMAGE_MODEL_NAME)
        isStreaming = true
        beginWork(t.title)
        streamJob = viewModelScope.launch {
            var created = false
            try {
                val images = client().generateImages(prompt)
                val reply = ChatHistory.assistantMessage(replyId, userId, "", selectedModel, IMAGE_MODEL_NAME)
                    .put("files", JSONArray(images))
                ChatHistory.attach(t.map, reply)
                t.currentId = replyId
                created = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "Couldn't create image: ${e.readable()}"
            } finally {
                isStreaming = false
                streamJob = null
                liveReplies.clear()
                if (thread === t) rebuild()
                if (created) {
                    if (!appVisible) Notifications.replyReady(app, if (isConversationHidden(t)) "Open WebUI" else t.title, "Your image is ready.")
                    val saving = viewModelScope.launch { persist(t, selectedModel) }
                    viewModelScope.launch { saving.join(); endWork() }
                } else {
                    endWork()
                }
            }
        }
    }

    /** Asks the same model again for a new version of this reply. The old one stays as a version. */
    fun regenerate(assistantId: String) {
        if (!canAct()) return
        val t = thread
        val reply = t.map.optJSONObject(assistantId) ?: return
        val userId = reply.str("parentId") ?: return
        if (reply.str("modelName") == IMAGE_MODEL_NAME) {
            // An image reply: create another image from the same description.
            val prompt = (t.map.optJSONObject(userId)?.opt("content") as? String).orEmpty()
            t.currentId = userId
            t.changedLocally = true
            rebuild()
            imageReply(t, userId, prompt)
            return
        }
        val model = reply.str("model")?.takeIf { m -> models.isEmpty() || models.any { it.id == m } } ?: selectedModel
        t.currentId = userId
        t.changedLocally = true
        rebuild()
        startReplies(t, userId, listOf(model), firstIndex = reply.optInt("modelIdx", 0))
    }

    /** Tries again for a message whose reply failed (network drop, server error). */
    fun retry(userMessageId: String) {
        if (!canAct()) return
        val t = thread
        val message = t.map.optJSONObject(userMessageId) ?: return
        if (message.str("role") != "user") return
        val asked = message.optJSONArray("models")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            .filter { m -> models.isEmpty() || models.any { it.id == m } }
        t.currentId = userMessageId
        rebuild()
        startReplies(t, userMessageId, asked.ifEmpty { listOf(selectedModel) })
    }

    /** Continues the conversation with this model's reply (in a comparison). */
    fun chooseReply(replyId: String) {
        if (isStreaming) return
        val t = thread
        if (!t.map.has(replyId)) return
        t.currentId = ChatHistory.deepestLeaf(t.map, replyId)
        t.changedLocally = true
        rebuild()
        if (t.chatId != null) save(t, selectedModel)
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

    /** One reply being written: which model, and where it goes in the chat. */
    private class Slot(val id: String, val model: String, val modelName: String, val modelIdx: Int)

    /**
     * Streams replies to the user message [userId], one per model (several when comparing),
     * stores each as that message's child, then saves the chat.
     */
    private fun startReplies(t: Conversation, userId: String, targets: List<String>, firstIndex: Int = 0) {
        val context = ChatHistory.path(t.map, userId).mapNotNull { ChatHistory.toChatMessage(it) }
        val options = RequestOptions(
            webSearch = webSearch,
            toolIds = selectedToolIds.toList(),
            files = ChatHistory.documents(t.map, userId),
            params = JSONObject(t.params.toString()),
        )
        val slots = targets.mapIndexed { i, model -> Slot(ChatHistory.newId(), model, modelName(model), firstIndex + i) }
        liveReplies.clear()
        liveReplies.addAll(slots.map { ChatMessage(it.id, Role.ASSISTANT, "", modelName = it.modelName, modelId = it.model) })
        isStreaming = true
        beginWork(t.title)

        streamJob = viewModelScope.launch {
            try {
                // Each model streams on its own; one failing doesn't stop the others.
                supervisorScope {
                    slots.forEach { slot -> launch { streamOne(t, userId, slot, context, options) } }
                }
            } finally {
                isStreaming = false
                streamJob = null
                liveReplies.clear()
                val stored = slots.filter { t.map.has(it.id) }
                if (stored.isNotEmpty()) {
                    val first = stored.first()
                    t.currentId = first.id
                    if (thread === t) rebuild()
                    if (!appVisible) {
                        val preview = (t.map.optJSONObject(first.id)?.opt("content") as? String)?.let { ChatHistory.clean(it) }.orEmpty()
                        if (isConversationHidden(t)) Notifications.replyReady(app, "Open WebUI", "Your reply is ready.")
                        else Notifications.replyReady(app, t.title, preview.ifEmpty { "(Thinking only)" })
                    }
                    // Keep the background service until the chat is saved, titled and has follow-ups.
                    val finishing = viewModelScope.launch {
                        if (!persist(t, first.model)) return@launch
                        if (t.needsTitle) generateTitle(t, first.model)
                        if (followUpsEnabled) generateFollowUps(t, first.model, first.id)
                    }
                    viewModelScope.launch { finishing.join(); endWork() }
                } else {
                    if (thread === t) rebuild()
                    endWork()
                }
            }
        }
    }

    /** Streams one model's reply, showing it live, and stores it (even a partial one after Stop). */
    private suspend fun streamOne(t: Conversation, userId: String, slot: Slot, context: List<ChatMessage>, options: RequestOptions) {
        val raw = StringBuilder()       // answer text as streamed (may contain <think> tags)
        val reasoning = StringBuilder() // reasoning sent in its own field
        val sources = JSONArray()       // what web search / knowledge found
        var citations = emptyList<Citation>()
        var usage: JSONObject? = null   // token counts from the server
        val started = SystemClock.uptimeMillis()
        var firstToken = 0L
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
            return ChatMessage(
                slot.id, Role.ASSISTANT, answer, modelName = slot.modelName, modelId = slot.model,
                thinking = thinking, thinkingSeconds = seconds, sources = citations,
            )
        }

        try {
            client().streamChat(slot.model, context, options).collect { delta ->
                raw.append(delta.text)
                reasoning.append(delta.reasoning)
                if (firstToken == 0L && (delta.text.isNotEmpty() || delta.reasoning.isNotEmpty())) firstToken = SystemClock.uptimeMillis()
                delta.usage?.let { usage = it }
                delta.sources?.let { s ->
                    for (i in 0 until s.length()) sources.put(s.opt(i))
                    citations = Citations.from(sources)
                }
                // Redraw at most ~15 times a second; markdown re-renders on each update.
                val now = SystemClock.uptimeMillis()
                if (now - lastShown > 66) {
                    lastShown = now
                    val shown = snapshot()
                    val i = liveReplies.indexOfFirst { it.id == slot.id }
                    if (i >= 0) liveReplies[i] = shown
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (liveReplies.size > 1) "${slot.modelName}: ${e.readable()}" else e.readable()
        } finally {
            val result = snapshot()
            if (result.content.isNotEmpty() || result.thinking != null || sources.length() > 0) {
                val seconds = result.thinkingSeconds
                    ?: if (thinkingStarted > 0) ((SystemClock.uptimeMillis() - thinkingStarted) / 1000).toInt().coerceAtLeast(1) else 0
                val stored = (result.thinking?.let { ChatHistory.reasoningBlock(it, seconds) } ?: "") + result.content
                val message = ChatHistory.assistantMessage(slot.id, userId, stored, slot.model, slot.modelName, slot.modelIdx)
                // Saved like the web UI does, so the sources show there too.
                if (sources.length() > 0) message.put("sources", sources)
                usage?.let { message.put("usage", it) }
                message.put(
                    "appStats",
                    ReplyStats.appJson(firstToken.takeIf { it > 0 }?.let { it - started }, SystemClock.uptimeMillis() - started),
                )
                ChatHistory.attach(t.map, message)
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
        if (t.temporary) return true // never saved
        val c = client()
        try {
            t.saveLock.withLock {
                val existing = t.chatId
                if (existing == null) {
                    val body = JSONObject().put("chat", ChatHistory.payload(t.title, model, t.map, t.currentId, t.params)).toString()
                    val id = c.createChat(body)
                    t.chatId = id
                    if (thread === t) currentChatId = id
                    // Text typed while the new chat was being saved now belongs to it.
                    drafts.remove("new")?.let { drafts[id] = it; store.saveDrafts(drafts) }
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
        const val IMAGE_MODEL_NAME = "Image generation"
    }
}
