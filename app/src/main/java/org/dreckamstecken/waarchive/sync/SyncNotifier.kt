package org.dreckamstecken.waarchive.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.dreckamstecken.waarchive.MainActivity
import org.dreckamstecken.waarchive.R

/**
 * Ongoing sync notification in the system shade, with a progress bar
 * that follows the upload loop.
 */
object SyncNotifier {

    private const val CHANNEL_ID = "sync"
    private const val NOTIFICATION_ID = 1

    private fun manager(context: Context) =
        context.getSystemService(NotificationManager::class.java)

    /** Show an indeterminate "syncing" notification. */
    fun start(context: Context) {
        ensureChannel(context)
        val notification = builder(context)
            .setContentTitle(context.getString(R.string.status_syncing))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
        manager(context).notify(NOTIFICATION_ID, notification)
    }

    /** Update the notification with a determinate progress bar. */
    fun update(context: Context, current: Int, total: Int) {
        ensureChannel(context)
        val notification = builder(context)
            .setContentTitle(context.getString(R.string.status_syncing))
            .setContentText(context.getString(R.string.sync_progress, current, total))
            .setProgress(total, current, false)
            .setOngoing(true)
            .build()
        manager(context).notify(NOTIFICATION_ID, notification)
    }

    /** Replace the ongoing notification with a finished summary. */
    fun finish(context: Context, text: String) {
        ensureChannel(context)
        val notification = builder(context)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setProgress(0, 0, false)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        manager(context).notify(NOTIFICATION_ID, notification)
    }

    /** Show an upload error in the ongoing notification while sync continues. */
    fun reportError(context: Context, message: String) {
        ensureChannel(context)
        val notification = builder(context)
            .setContentTitle(context.getString(R.string.status_syncing))
            .setContentText(message)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
        manager(context).notify(NOTIFICATION_ID, notification)
    }

    private fun builder(context: Context) =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent(context))

    /** Tapping the notification brings the app back to the foreground. */
    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel(context: Context) {
        val nm = manager(context)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.sync_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }
}