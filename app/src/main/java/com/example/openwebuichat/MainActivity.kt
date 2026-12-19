package com.example.openwebuichat

import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import androidx.compose.runtime.LaunchedEffect
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.openwebuichat.ui.AdminScreen
import com.example.openwebuichat.ui.AppTheme
import com.example.openwebuichat.ui.ChatScreen
import com.example.openwebuichat.ui.MemoriesScreen
import com.example.openwebuichat.ui.LockScreen
import com.example.openwebuichat.ui.SettingsScreen
import com.example.openwebuichat.ui.WorkspaceScreen

// FragmentActivity (a ComponentActivity) because Android's fingerprint prompt needs it.
class MainActivity : FragmentActivity() {

    private val vm: ChatViewModel by viewModels()
    private val settings by lazy { SettingsStore(this) }
    private lateinit var appLock: AppLock

    private var lockEnabled by mutableStateOf(false)
    private var notificationsAllowed by mutableStateOf(true)
    private var locked by mutableStateOf(false)
    private var stoppedAt = 0L

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            notificationsAllowed = Notifications.allowed(this)
            // Android stops showing the request after it's been refused twice; go to Settings instead.
            if (!granted && askedFromSettings && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) Notifications.openSystemSettings(this)
            askedFromSettings = false
        }
    private var askedFromSettings = false

    /** The Notifications button in Settings: ask for permission if it's off, otherwise open Android's settings. */
    private fun notificationsButton() {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            askedFromSettings = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            Notifications.openSystemSettings(this) // also where a fully switched-off app is turned back on
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        appLock = AppLock(this)
        lockEnabled = settings.appLock
        // Stay unlocked across screen rotation; lock on a fresh start.
        locked = lockEnabled && savedInstanceState?.getBoolean(KEY_UNLOCKED) != true
        updateRecentsPreview()
        askForNotificationsOnce()
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            AppTheme(mode = vm.themeMode, textScale = vm.textScale) {
                if (locked) {
                    LockScreen(onUnlock = ::unlock)
                    return@AppTheme
                }

                var showSettings by rememberSaveable { mutableStateOf(!vm.isConfigured) }
                var showFunctions by rememberSaveable { mutableStateOf(false) }
                var showMemories by rememberSaveable { mutableStateOf(false) }
                var showAdmin by rememberSaveable { mutableStateOf(false) }
                var showWorkspace by rememberSaveable { mutableStateOf(false) }

                // Something was shared into the app: show the new chat it started.
                LaunchedEffect(vm.showChatForShare) {
                    if (vm.showChatForShare && vm.isConfigured) {
                        showSettings = false
                        showFunctions = false
                        showMemories = false
                        showAdmin = false
                        showWorkspace = false
                    }
                    vm.shareShown()
                }

                BackHandler(enabled = showSettings && vm.isConfigured) { showSettings = false }
                BackHandler(enabled = showFunctions && !showSettings) { showFunctions = false }
                BackHandler(enabled = showMemories && !showSettings) { showMemories = false }
                BackHandler(enabled = showAdmin && !showSettings) { showAdmin = false }
                BackHandler(enabled = showWorkspace && !showSettings) { showWorkspace = false }

                if (showWorkspace && !showSettings) {
                    WorkspaceScreen(vm = vm, onBack = { showWorkspace = false })
                } else if (showAdmin && !showSettings && vm.isAdmin) {
                    AdminScreen(vm = vm, onBack = { showAdmin = false })
                } else if (showMemories && !showSettings) {
                    MemoriesScreen(vm = vm, onBack = { showMemories = false })
                } else if (showFunctions && !showSettings) {
                    // Functions now live in the Workspace, on their own tab.
                    WorkspaceScreen(vm = vm, onBack = { showFunctions = false }, initialKind = WorkspaceKind.FUNCTIONS)
                } else if (showSettings || !vm.isConfigured) {
                    SettingsScreen(
                        vm = vm,
                        canGoBack = vm.isConfigured,
                        onDone = { showSettings = false },
                        appLockEnabled = lockEnabled,
                        onAppLockChange = ::setAppLock,
                        notificationsAllowed = notificationsAllowed,
                        onNotificationsButton = ::notificationsButton,
                    )
                } else {
                    ChatScreen(
                        vm = vm,
                        onOpenSettings = { showSettings = true },
                        onOpenFunctions = { showFunctions = true },
                        onOpenMemories = { showMemories = true },
                        onOpenAdmin = { showAdmin = true },
                        onOpenWorkspace = { showWorkspace = true },
                        onUnlockHidden = ::unlockHiddenFolders,
                    )
                }
            }
        }
    }

    private fun unlock() {
        appLock.authenticate("Unlock Open WebUI Chat") { locked = false }
    }

    /** Turning the lock on or off both need a successful unlock, so nobody else can change it. */
    private fun setAppLock(enable: Boolean) {
        if (enable && !appLock.available()) {
            Toast.makeText(
                this,
                "Set up a fingerprint, face unlock or screen lock in Android settings first.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        appLock.authenticate(if (enable) "Turn on app lock" else "Turn off app lock") {
            settings.appLock = enable
            lockEnabled = enable
            updateRecentsPreview()
        }
    }

    /** With the lock on, hide the chat in the recent-apps screen (Android 13+). */
    private fun updateRecentsPreview() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!lockEnabled)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    /** Text, links, photos or files shared from another app start a new chat with them. */
    @Suppress("DEPRECATION")
    private fun handleShare(intent: Intent?) {
        if (intent == null) return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // reopened from Recents
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = ArrayList<Uri>()
        if (action == Intent.ACTION_SEND) {
            (intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri)?.let { uris += it }
        } else {
            intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)?.forEach { (it as? Uri)?.let(uris::add) }
        }
        // Some apps only put the files in the clip data.
        if (uris.isEmpty()) {
            intent.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add) }
        }
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        // Browsers send the page title as the subject and the link as the text.
        val text = listOf(subject, body).filter { it.isNotEmpty() }.distinct().joinToString("\n")
        intent.action = null // handled: don't repeat it after a screen rotation
        vm.receiveShare(text.ifEmpty { null }, uris)
    }

    override fun onStart() {
        super.onStart()
        vm.appVisible = true
        val away = if (stoppedAt > 0) SystemClock.elapsedRealtime() - stoppedAt else 0L
        val fromPicker = AppLock.returningFromPicker
        AppLock.returningFromPicker = false
        if (lockEnabled && !fromPicker && away > AppLock.GRACE_MS) locked = true
    }

    override fun onResume() {
        super.onResume()
        Notifications.clearReplyReady(this)
        notificationsAllowed = Notifications.allowed(this) // may have changed in Android's settings
        vm.onAppResumed()
    }

    /** Shows hidden folders after fingerprint, face or the phone's screen lock. */
    private fun unlockHiddenFolders() {
        if (appLock.available()) {
            appLock.authenticate("Show hidden folders") { vm.unlockHidden() }
        } else {
            // Nothing to check against: show them, but say they aren't protected.
            vm.unlockHidden()
            vm.error = "Set up a screen lock or fingerprint on your phone to protect hidden folders."
        }
    }

    override fun onStop() {
        // Leaving the app hides them again (but not for the file picker or camera).
        if (!AppLock.returningFromPicker) vm.lockHidden()
        vm.appVisible = false
        stoppedAt = SystemClock.elapsedRealtime()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_UNLOCKED, !locked)
    }

    /**
     * Android 13+ needs permission to show notifications: the "Generating reply…" one while
     * working in the background, and "reply ready" when it finishes. Asked once; replies still
     * run in the background if you say no, just without the notifications.
     */
    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        val prefs = getSharedPreferences("app_state", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private companion object {
        const val KEY_UNLOCKED = "unlocked"
    }
}
