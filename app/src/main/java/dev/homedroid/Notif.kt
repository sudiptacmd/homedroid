package dev.homedroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Notifications and foreground services without Android 8 only APIs: notification channels
 * and startForegroundService arrived in API 26, while Homedroid also runs on Android 7.1.
 */
object Notif {
    /** Registers a channel on Android 8+; a no-op before that, where all notifications share one. */
    fun channel(
        ctx: Context,
        id: String,
        name: String,
        importance: Int,
        description: String? = null,
        silent: Boolean = false,
    ) {
        if (Build.VERSION.SDK_INT < 26) return
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(id, name, importance).apply {
                description?.let { this.description = it }
                if (silent) {
                    setSound(null, null)
                    enableVibration(false)
                }
            })
    }

    fun builder(ctx: Context, channel: String, importance: Int = NotificationManager.IMPORTANCE_DEFAULT): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel)
        else Notification.Builder(ctx).setPriority(priority(importance))

    /** startForegroundService on Android 8+, a plain startService before that. */
    fun startService(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
    }

    /** PendingIntent.getForegroundService is API 26; a plain service intent works before that. */
    fun foregroundPending(ctx: Context, request: Int, intent: Intent, flags: Int): android.app.PendingIntent =
        if (Build.VERSION.SDK_INT >= 26) android.app.PendingIntent.getForegroundService(ctx, request, intent, flags)
        else android.app.PendingIntent.getService(ctx, request, intent, flags)

    /** setTimeoutAfter is API 26; before that the notification simply stays until cancelled. */
    fun timeout(builder: Notification.Builder, millis: Long): Notification.Builder {
        if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(millis)
        return builder
    }

    private fun priority(importance: Int): Int = when {
        importance >= NotificationManager.IMPORTANCE_HIGH -> Notification.PRIORITY_HIGH
        importance <= NotificationManager.IMPORTANCE_MIN -> Notification.PRIORITY_MIN
        importance <= NotificationManager.IMPORTANCE_LOW -> Notification.PRIORITY_LOW
        else -> Notification.PRIORITY_DEFAULT
    }
}
