package com.example.chat.infra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.chat.R
import com.example.chat.ui.chat.ChatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.URL

/**
 * 前台服务，保持应用在后台运行
 */
class ChatBackgroundService : Service() {

    companion object {
        private const val TAG = "ChatBackgroundService"
        const val CHANNEL_ID = "chat_background_service"
        const val CHANNEL_NAME = "后台运行服务"
        const val NOTIFICATION_ID = 10001

        const val ACTION_START = "com.example.chat.action.START_BACKGROUND_SERVICE"
        const val ACTION_STOP = "com.example.chat.action.STOP_BACKGROUND_SERVICE"
        const val ACTION_HIDE_NOTIFICATION = "com.example.chat.action.HIDE_NOTIFICATION"
        const val ACTION_SHOW_NOTIFICATION = "com.example.chat.action.SHOW_NOTIFICATION"

        // Intent Extra 键
        const val EXTRA_ROLE_NAME = "extra_role_name"
        const val EXTRA_ROLE_AVATAR = "extra_role_avatar"

        fun start(context: Context) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun hideNotification(context: Context) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_HIDE_NOTIFICATION
            }
            context.startService(intent)
        }

        /**
         * 显示通知，带角色信息
         * @param roleName 角色名称
         * @param roleAvatar 角色头像 URL（可选）
         */
        fun showNotification(context: Context, roleName: String, roleAvatar: String? = null) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_SHOW_NOTIFICATION
                putExtra(EXTRA_ROLE_NAME, roleName)
                putExtra(EXTRA_ROLE_AVATAR, roleAvatar)
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var keepAliveJob: Job? = null

    // 当前角色信息
    private var currentRoleName: String = "AI助手"
    private var currentRoleAvatar: String? = null
    private var cachedAvatarBitmap: Bitmap? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service onStartCommand: ${intent?.action}")

        when (intent?.action) {
            ACTION_START -> {
                startForeground(NOTIFICATION_ID, createNotification())
                startKeepAlive()
            }
            ACTION_STOP -> {
                stopKeepAlive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_HIDE_NOTIFICATION -> {
                stopKeepAlive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_SHOW_NOTIFICATION -> {
                // 更新角色信息
                currentRoleName = intent.getStringExtra(EXTRA_ROLE_NAME) ?: "AI助手"
                currentRoleAvatar = intent.getStringExtra(EXTRA_ROLE_AVATAR)

                // 加载头像并更新通知
                loadAvatarAndUpdateNotification()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "Service onDestroy")
        stopKeepAlive()
        serviceScope.cancel()
        cachedAvatarBitmap = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val channelGroup = NotificationChannelGroup(
            "chat_service_group",
            "聊天服务"
        )
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持应用在后台运行，接收消息和执行任务"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannelGroup(channelGroup)
        notificationManager.createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("$currentRoleName 运行中")
            .setContentText("点击继续对话")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)

        // 设置头像
        cachedAvatarBitmap?.let { bitmap ->
            builder.setLargeIcon(bitmap)
        }

        return builder.build()
    }

    /**
     * 加载头像并更新通知
     */
    private fun loadAvatarAndUpdateNotification() {
        // 先立即更新通知（使用当前缓存头像）
        updateNotificationContent()

        // 如果有头像 URL，异步加载
        if (!currentRoleAvatar.isNullOrBlank()) {
            serviceScope.launch {
                try {
                    val bitmap = loadAvatarFromUrl(currentRoleAvatar!!)
                    if (bitmap != null) {
                        cachedAvatarBitmap = bitmap
                        updateNotificationContent()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load avatar: ${e.message}")
                }
            }
        }
    }

    /**
     * 从路径加载头像
     * avatar 可能是：
     * 1. 相对路径（相对于 filesDir）
     * 2. 绝对路径
     * 3. URL
     * 4. assets 路径
     */
    private fun loadAvatarFromUrl(avatar: String): Bitmap? {
        return try {
            // 1. 先尝试作为 filesDir 下的相对路径
            val avatarFile = java.io.File(filesDir, avatar)
            if (avatarFile.exists()) {
                Log.d(TAG, "Loading avatar from filesDir: ${avatarFile.absolutePath}")
                return BitmapFactory.decodeFile(avatarFile.absolutePath)
            }

            // 2. 尝试作为绝对路径
            val absoluteFile = java.io.File(avatar)
            if (absoluteFile.exists()) {
                Log.d(TAG, "Loading avatar from absolute path: ${avatar}")
                return BitmapFactory.decodeFile(avatar)
            }

            // 3. 处理 assets 路径
            if (avatar.startsWith("file:///android_asset/")) {
                val assetPath = avatar.removePrefix("file:///android_asset/")
                Log.d(TAG, "Loading avatar from assets: $assetPath")
                assets.open(assetPath).use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            } else if (avatar.startsWith("file://")) {
                // 4. file:// URI
                val path = avatar.removePrefix("file://")
                Log.d(TAG, "Loading avatar from file URI: $path")
                BitmapFactory.decodeFile(path)
            } else if (avatar.startsWith("http://") || avatar.startsWith("https://")) {
                // 5. 网络图片
                Log.d(TAG, "Loading avatar from URL: $avatar")
                val connection = URL(avatar).openConnection()
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.getInputStream().use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            } else if (avatar.startsWith("content://")) {
                // 6. content:// URI
                Log.d(TAG, "Loading avatar from content URI: $avatar")
                val uri = android.net.Uri.parse(avatar)
                contentResolver.openInputStream(uri)?.use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            } else {
                Log.w(TAG, "Unknown avatar format: $avatar")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load avatar from $avatar: ${e.message}")
            null
        }
    }

    private fun updateNotificationContent() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, createNotification())
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = serviceScope.launch {
            while (isActive) {
                Log.d(TAG, "Service is alive")
                // 保持服务活跃，防止被系统杀死
                kotlinx.coroutines.delay(5 * 60 * 1000L)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }
}