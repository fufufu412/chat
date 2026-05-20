package com.example.chat.infra.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.view.View
import androidx.core.app.NotificationCompat
import androidx.core.util.PatternsCompat
import com.example.chat.R
import com.example.chat.ui.chat.ChatActivity
import java.util.concurrent.ConcurrentHashMap

/**
 * Helper class for showing task-related notifications
 */
object NotificationHelper {

    private const val TAG = "NotificationHelper"
    const val CHANNEL_TASK_RESULTS = "task_results"
    const val CHANNEL_TASK_ALERTS = "task_alerts"

    // 追踪每个角色最近的通知ID，便于在进入聊天时清除
    private val recentNotificationIds = ConcurrentHashMap<String, Int>()

    /**
     * 清除指定角色的所有最近任务通知
     */
    fun cancelRecentTaskNotifications(context: Context, roleId: String) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        recentNotificationIds[roleId]?.let { notificationId ->
            android.util.Log.d(TAG, "Canceling notification $notificationId for role $roleId")
            notificationManager.cancel(notificationId)
            recentNotificationIds.remove(roleId)
        }
    }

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
        android.util.Log.d(TAG, "Showing task result notification: $title, content length: ${content.length}")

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

        // Parse content to make URLs clickable and blue
        val spannedContent = linkifyUrls(content, context)

        val notification = NotificationCompat.Builder(context, CHANNEL_TASK_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("【$roleName】$title")
            .setContentText(spannedContent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(spannedContent))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVibrate(longArrayOf(0, 300, 200, 300))
            .build()

        val notificationId = roleId.hashCode() + System.currentTimeMillis().toInt()
        recentNotificationIds[roleId] = notificationId
        notificationManager.notify(notificationId, notification)
        android.util.Log.d(TAG, "Notification sent successfully with ID: $notificationId")
    }

    /**
     * Parse text and make URLs clickable with blue color
     */
    private fun linkifyUrls(text: String, context: Context): Spanned {
        val urlPattern = PatternsCompat.AUTOLINK_WEB_URL
        val spannable = android.text.SpannableString(text)

        val matches = urlPattern.toRegex().findAll(text)
        for (match in matches) {
            val url = match.value
            val start = match.range.first
            val end = match.range.last + 1

            val clickableSpan = object : ClickableSpan() {
                override fun onClick(widget: View) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        android.util.Log.e(TAG, "Failed to open URL: ${e.message}")
                    }
                }

                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = 0xFF1E88E5.toInt() // Blue color
                    ds.isUnderlineText = false
                }
            }

            spannable.setSpan(clickableSpan, start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        return spannable
    }

    /**
     * Show notification for task execution result with image
     */
    fun showTaskResultNotificationWithImage(
        context: Context,
        roleName: String,
        roleId: String,
        title: String,
        content: String,
        messageId: String? = null,
        imageUrl: String? = null
    ) {
        android.util.Log.d(TAG, "Showing task result notification with image: $title, hasImage=${imageUrl != null}")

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

        // Parse content to make URLs clickable and blue
        val spannedContent = linkifyUrls(content, context)

        val builder = NotificationCompat.Builder(context, CHANNEL_TASK_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("【$roleName】$title")
            .setContentText(spannedContent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(spannedContent))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVibrate(longArrayOf(0, 300, 200, 300))

        // Add image if provided (BigPictureStyle)
        if (!imageUrl.isNullOrBlank()) {
            // Note: In production, you would download the image first and use a Bitmap
            // For now, we use a placeholder approach with messaging style
            android.util.Log.d(TAG, "Image URL available but not downloaded in notification helper: $imageUrl")
            // To actually show the image, you would need to:
            // 1. Download the image bitmap
            // 2. Use NotificationCompat.BigPictureStyle().bigPicture(bitmap)
        }

        val notification = builder.build()

        val notificationId = roleId.hashCode() + System.currentTimeMillis().toInt()
        recentNotificationIds[roleId] = notificationId
        notificationManager.notify(notificationId, notification)
        android.util.Log.d(TAG, "Notification with image sent successfully with ID: $notificationId")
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
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(roleId.hashCode() + System.currentTimeMillis().toInt(), notification)
    }

    /**
     * Show itinerary reminder notification
     */
    fun showItineraryNotification(
        context: Context,
        title: String,
        content: String,
        photoPath: String? = null
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val openIntent = Intent(context, ChatActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            "itinerary".hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_TASK_RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVibrate(longArrayOf(0, 300, 200, 300))

        val notification = builder.build()
        notificationManager.notify(title.hashCode() + System.currentTimeMillis().toInt(), notification)
    }
}
