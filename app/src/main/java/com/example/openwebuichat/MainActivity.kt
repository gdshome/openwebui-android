package com.example.openwebuichat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import com.example.openwebuichat.ui.AppTheme
import com.example.openwebuichat.ui.ChatScreen
import com.example.openwebuichat.ui.SettingsScreen

class MainActivity : ComponentActivity() {

    private val vm: ChatViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* works either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askForNotificationsOnce()
        setContent {
            AppTheme {
                var showSettings by rememberSaveable { mutableStateOf(!vm.isConfigured) }

                BackHandler(enabled = showSettings && vm.isConfigured) { showSettings = false }

                if (showSettings) {
                    SettingsScreen(
                        vm = vm,
                        canGoBack = vm.isConfigured,
                        onDone = { showSettings = false },
                    )
                } else {
                    ChatScreen(vm = vm, onOpenSettings = { showSettings = true })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.appVisible = true
    }

    override fun onResume() {
        super.onResume()
        Notifications.clearReplyReady(this)
        vm.onAppResumed()
    }

    override fun onStop() {
        vm.appVisible = false
        super.onStop()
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
}
