package com.example.chat.infra.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.chat.R
import com.example.chat.ui.chat.ChatActivity

/**
 * Helper class for showing task-related notifications
 */
object NotificationHelper {

    const val CHANNEL_TASK_RESULTS = "task_results"
    const val CHANNEL_TASK_ALERTS = "task_alerts"

    /**
     * Create notification channels for Android O+
     */
    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            // Task results channel
            val resultsChannel = NotificationChannel(
                CHANNEL_TASK_RESULTS,
                "任务结果",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "定时任务执行结果通知"
                enableVibration(true)
                enableLights(true)
            }

            // Task alerts channel
            val alertsChannel = NotificationChannel(
                CHANNEL_TASK_ALERTS,
                "任务提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "定时任务提醒通知"
                enableVibration(true)
            }

            notificationManager.createNotificationChannels(listOf(resultsChannel, alertsChannel))
        }
    }

    /**
     * Show notification for task execution result
     */
    fun showTaskResultNotification(
        context: Context,
        roleName: String,
        roleId: String,
        title: String,
        content: String,
        messageId: String? = null
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Create intent to open chat activity
        val openIntent = Intent(context, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ROLE_ID, roleId)
            putExtra(ChatActivity.EXTRA_SCROLL_TO_LATEST, true)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            roleId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_TASK_RESULTS)
            .setSmallIcon(R.drawable.ic_bot)
            .setContentTitle("【$roleName】$title")
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVibrate(longArrayOf(0, 300, 200, 300))
            .build()

        notificationManager.notify(roleId.hashCode() + System.currentTimeMillis().toInt(), notification)
    }

    /**
     * Show a simple alert notification
     */
    fun showTaskAlertNotification(
        context: Context,
        roleId: String,
        title: String,
        content: String
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val openIntent = Intent(context, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ROLE_ID, roleId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            roleId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_TASK_ALERTS)
            .setSmallIcon(R.drawable.ic_bot)
            .setContentTitle(title)
            .setContentText(content)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(roleId.hashCode() + System.currentTimeMillis().toInt(), notification)
    }
}
