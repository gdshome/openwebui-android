package com.example.openwebuichat.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.openwebuichat.ChatViewModel
import com.example.openwebuichat.UsageRow
import com.example.openwebuichat.UserInfo
import java.text.NumberFormat

/** Admin tools: users (approve sign-ups, change roles, delete) and usage per model and user. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminScreen(vm: ChatViewModel, onBack: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm.error) {
        vm.error?.let {
            snackbar.showSnackbar(it)
            vm.error = null
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Admin") },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    },
                )
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Users") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Usage") })
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (tab == 0) UsersTab(vm) else UsageTab(vm)
        }
    }
}

@Composable
private fun UsersTab(vm: ChatViewModel) {
    var deleting by remember { mutableStateOf<UserInfo?>(null) }
    LaunchedEffect(Unit) { vm.loadUsers(reset = true) }

    // Sign-ups waiting for approval first, then everyone else.
    val sorted = vm.users.sortedWith(compareBy({ it.role != "pending" }, { it.name.lowercase() }))
    val pending = vm.users.count { it.role == "pending" }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "search") {
            OutlinedTextField(
                value = vm.usersQuery,
                onValueChange = vm::searchUsers,
                placeholder = { Text("Search by name or email") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "summary") {
            Text(
                "${vm.usersTotal} users" + if (pending > 0) " · $pending waiting for approval" else "",
                style = MaterialTheme.typography.labelLarge,
                color = if (pending > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(sorted, key = { it.id }) { user -> UserCard(vm, user, onDelete = { deleting = user }) }
        if (vm.usersLoading) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        } else if (vm.users.size < vm.usersTotal) {
            item(key = "more") {
                LaunchedEffect(vm.users.size) { vm.loadUsers() }
            }
        }
    }

    deleting?.let { user ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${user.name.ifBlank { user.email }}?") },
            text = { Text("Their account, chats and files are deleted from the server. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { vm.removeUser(user); deleting = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun UserCard(vm: ChatViewModel, user: UserInfo, onDelete: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    val pending = user.role == "pending"
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (pending) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        user.name.ifBlank { user.email },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.size(8.dp))
                    RoleBadge(user.role)
                }
                Text(user.email, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (user.lastActiveAt > 0) {
                    Text(
                        "Active " + DateUtils.getRelativeTimeSpanString(user.lastActiveAt * 1000),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (pending) {
                Button(onClick = { vm.setUserRole(user, "user") }) { Text("Approve") }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = "User options") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (user.role != "admin") {
                        DropdownMenuItem(text = { Text("Make admin") }, onClick = { menuOpen = false; vm.setUserRole(user, "admin") })
                    }
                    if (user.role != "user") {
                        DropdownMenuItem(
                            text = { Text(if (pending) "Approve" else "Make regular user") },
                            onClick = { menuOpen = false; vm.setUserRole(user, "user") },
                        )
                    }
                    if (user.role != "pending") {
                        DropdownMenuItem(text = { Text("Suspend (set to pending)") }, onClick = { menuOpen = false; vm.setUserRole(user, "pending") })
                    }
                    DropdownMenuItem(
                        text = { Text("Delete user", color = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onDelete() },
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleBadge(role: String) {
    val (label, color) = when (role) {
        "admin" -> "Admin" to MaterialTheme.colorScheme.primaryContainer
        "pending" -> "Pending" to MaterialTheme.colorScheme.errorContainer
        else -> "User" to MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(shape = RoundedCornerShape(50), color = color) {
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun UsageTab(vm: ChatViewModel) {
    LaunchedEffect(Unit) { vm.loadUsage() }
    val numbers = remember { NumberFormat.getIntegerInstance() }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "range") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7 to "7 days", 30 to "30 days", null to "All time").forEach { (days, label) ->
                    FilterChip(selected = vm.usageDays == days, onClick = { vm.loadUsage(days) }, label = { Text(label) })
                }
            }
        }
        when {
            vm.usageLoading -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            vm.usageError != null -> item(key = "error") {
                Text(vm.usageError.orEmpty(), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(24.dp))
            }
            else -> {
                item(key = "models-title") {
                    Text("Messages per model", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
                if (vm.modelUsage.isEmpty()) item(key = "models-empty") { Text("No messages in this period.") }
                val maxModel = vm.modelUsage.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
                items(vm.modelUsage, key = { "m-" + it.id }) { row -> UsageBar(row, maxModel, numbers.format(row.count.toLong()), row.detail) }

                item(key = "users-title") {
                    Text(
                        "Messages per user",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                if (vm.userUsage.isEmpty()) item(key = "users-empty") { Text("No messages in this period.") }
                val maxUser = vm.userUsage.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
                items(vm.userUsage, key = { "u-" + it.id }) { row ->
                    UsageBar(
                        row,
                        maxUser,
                        numbers.format(row.count.toLong()),
                        if (row.tokens > 0) "${numbers.format(row.tokens)} tokens" else row.detail,
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageBar(row: UsageRow, max: Int, value: String, detail: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
        LinearProgressIndicator(
            progress = { row.count.toFloat() / max },
            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        )
        if (detail.isNotBlank()) {
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
