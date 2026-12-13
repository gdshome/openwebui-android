# Open WebUI Chat for Android

A small native Android app (Kotlin + Jetpack Compose) for chatting with your own
[Open WebUI](https://github.com/open-webui/open-webui) server.

**Features**
- Connect to any Open WebUI server (http or https, LAN or internet) with an API key
- Pick from the models your server offers (Ollama, OpenAI, custom pipelines and so on)
- Replies stream in word by word, with a Stop button
- **Your Open WebUI chats in the app:** the ☰ menu lists your saved chats (newest first,
  same as the web UI sidebar). Tap one to read it and carry on the conversation
- Chats you start or continue in the app are saved to Open WebUI, so they show up in the
  web UI too; **+** starts a new chat
- Material You theme with dynamic colours and dark mode; text is selectable for copying

## 1. Get an API key from Open WebUI
1. In Open WebUI, open **Settings → Account → API Keys** and create a key (`sk-…`).
2. If the API Keys section is missing, an admin has to turn on API keys in **Admin Settings**.

## 2. Build and install

### Option A: Android Studio (easiest)
1. Install [Android Studio](https://developer.android.com/studio).
2. **File → Open** and choose this folder. Let Gradle sync; it downloads everything it needs.
3. Plug in your phone with USB debugging on (or start an emulator) and press **Run ▶**.

### Option B: Command line
With the Android SDK installed and `ANDROID_HOME` set:
```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
```

### Option C: Let GitHub build it
Push this folder to a GitHub repository. The included workflow
(`.github/workflows/build-apk.yml`) builds the APK. Download it from the run's
**Artifacts** section, copy it to your phone and open it. You'll need to allow
installs from unknown sources.

## 3. Connect
On first launch, enter:
- **Server URL**: the address you use in the browser, e.g. `http://192.168.1.20:3000`
  or `https://chat.example.com`
- **API key**: from step 1

Tap **Test connection**, then **Save**. Choose a model from the title bar and start chatting.

**Emulator tip:** to reach an Open WebUI running on the same computer, use `http://10.0.2.2:3000`.

## Notes
- Uses Open WebUI's OpenAI-compatible endpoints: `GET /api/models` and
  `POST /api/chat/completions` (streamed).
- Chat history uses `/api/v1/chats`. If your admin has turned on API key endpoint
  restrictions, those endpoints must be allowed for the key.
- Open WebUI chats can branch (edited or regenerated messages). The app shows and continues
  the branch the web UI last showed, and leaves other branches as they are.
- Hidden "thinking" and tool-call blocks are left out of replies, as in the web UI's default view.
- New chats are titled with the first line of your first message (the app doesn't generate titles).
- Plain `http://` is allowed so LAN servers work (`res/xml/network_security_config.xml`).
  If you only use https, set `cleartextTrafficPermitted="false"`. On http your API key
  travels unencrypted, so use https outside your home network.
- The API key is stored in the app's private storage.

## Project layout
```
app/src/main/java/com/example/openwebuichat/
├── MainActivity.kt        – switches between the settings and chat screens
├── OpenWebUiClient.kt     – HTTP client: model list + streaming chat (OkHttp, SSE)
├── ChatHistory.kt        – reading and writing Open WebUI's chat format
├── ChatViewModel.kt       – app state: settings, models, chat list, open chat, saving
├── SettingsStore.kt       – saves URL / key / model
└── ui/
    ├── ChatScreen.kt      – chat UI, model picker, input bar
    ├── SettingsScreen.kt  – connection setup with "Test connection"
    └── Theme.kt
```

## Ideas for next steps
- Markdown and code-block rendering (e.g. the `multiplatform-markdown-renderer` library)
- Image attachments for vision models
- Renaming, deleting, pinning and searching chats
