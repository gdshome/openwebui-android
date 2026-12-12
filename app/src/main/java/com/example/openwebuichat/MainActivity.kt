package com.example.openwebuichat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.example.openwebuichat.ui.AppTheme
import com.example.openwebuichat.ui.ChatScreen
import com.example.openwebuichat.ui.SettingsScreen

class MainActivity : ComponentActivity() {

    private val vm: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
}
