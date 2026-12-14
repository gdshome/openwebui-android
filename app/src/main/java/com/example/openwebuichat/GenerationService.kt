package com.example.openwebuichat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Runs while a reply is being generated or saved. Android cuts network access for apps in the
 * background (the "can't resolve host" error). A foreground service, shown as a notification,
 * keeps the connection alive so replies finish even when you switch apps or lock the phone.
 */
class GenerationService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifications.ensureChannels(this)
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_WORKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Generating reply…")
            .setContentText(intent?.getStringExtra(EXTRA_TITLE))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(Notifications.openApp(this))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, Notifications.ID_WORKING, notification, type)

        if (wakeLock == null) {
            // Keeps the CPU awake with the screen off; released when the work ends (or after 15 min).
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenWebUIChat:reply")
                .apply { acquire(15 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TITLE = "title"

        /** Must be called while the app is on screen (Android blocks starting it from the background). */
        fun start(context: Context, chatTitle: String) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, GenerationService::class.java).putExtra(EXTRA_TITLE, chatTitle),
                )
            } catch (e: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException: the reply still runs while the app is open.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GenerationService::class.java))
        }
    }
}

object Notifications {
    const val CHANNEL_WORKING = "working"
    const val CHANNEL_REPLIES = "replies"
    const val ID_WORKING = 1
    private const val ID_REPLY = 2

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_WORKING, "Generating replies", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while a reply is being written in the background" },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REPLIES, "Finished replies", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When a reply finishes while the app is in the background" },
        )
    }

    fun openApp(context: Context): PendingIntent {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Whether Android lets the app show notifications at all (the app-wide switch / permission). */
    fun allowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Opens Android's notification settings for this app (per-type switches, sound, lock screen). */
    fun openSystemSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun clearReplyReady(context: Context) {
        NotificationManagerCompat.from(context).cancel(ID_REPLY)
    }

    /** "Reply ready" notification, used when a reply finishes while the app isn't on screen. */
    fun replyReady(context: Context, chatTitle: String, reply: String) {
        if (!SettingsStore(context).replyNotifications) return // turned off in Settings
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannels(context)
        // With the app lock on, don't show the reply on the lock screen or in the shade.
        val preview = if (SettingsStore(context).appLock) "Your reply is ready."
        else reply.replace(Regex("\\s+"), " ").take(200)
        val notification: Notification = NotificationCompat.Builder(context, CHANNEL_REPLIES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(chatTitle)
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        NotificationManagerCompat.from(context).notify(ID_REPLY, notification)
    }
}
