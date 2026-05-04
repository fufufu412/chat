package com.example.chat.infra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.chat.ChatApplication
import com.example.chat.R
import com.example.chat.ui.chat.ChatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Foreground Service for maintaining background operation.
 * This service keeps the app alive in the background to:
 * 1. Receive push messages from server
 * 2. Execute scheduled tasks
 * 3. Send HTTP requests
 */
class ChatBackgroundService : Service() {

    companion object {
        private const val TAG = "ChatBackgroundService"
        const val CHANNEL_ID = "chat_background_service"
        const val CHANNEL_NAME = "后台运行服务"
        const val NOTIFICATION_ID = 10001

        // HTTP 请求结果通知渠道
        const val HTTP_RESULT_CHANNEL_ID = "http_result_channel"
        const val HTTP_RESULT_CHANNEL_NAME = "HTTP请求结果"
        const val HTTP_RESULT_NOTIFICATION_ID_BASE = 20000

        const val ACTION_START = "com.example.chat.action.START_BACKGROUND_SERVICE"
        const val ACTION_STOP = "com.example.chat.action.STOP_BACKGROUND_SERVICE"
        const val ACTION_SEND_REQUEST = "com.example.chat.action.SEND_HTTP_REQUEST"
        const val ACTION_HIDE_NOTIFICATION = "com.example.chat.action.HIDE_NOTIFICATION"
        const val ACTION_SHOW_NOTIFICATION = "com.example.chat.action.SHOW_NOTIFICATION"

        const val EXTRA_URL = "extra_url"
        const val EXTRA_METHOD = "extra_method"
        const val EXTRA_BODY = "extra_body"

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

        fun sendHttpRequest(context: Context, url: String, method: String = "GET", body: String? = null) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_SEND_REQUEST
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_METHOD, method)
                putExtra(EXTRA_BODY, body)
            }
            context.startService(intent)
        }

        fun hideNotification(context: Context) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_HIDE_NOTIFICATION
            }
            context.startService(intent)
        }

        fun showNotification(context: Context) {
            val intent = Intent(context, ChatBackgroundService::class.java).apply {
                action = ACTION_SHOW_NOTIFICATION
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var httpClient: OkHttpClient? = null
    private var keepAliveJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        createNotificationChannel()
        httpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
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
            ACTION_SEND_REQUEST -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: return START_STICKY
                val method = intent.getStringExtra(EXTRA_METHOD) ?: "GET"
                val body = intent.getStringExtra(EXTRA_BODY)
                sendHttp(url, method, body)
            }
            ACTION_HIDE_NOTIFICATION -> {
                // 先停止前台，然后停止服务
                stopKeepAlive()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_SHOW_NOTIFICATION -> {
                startForeground(NOTIFICATION_ID, createNotification())
            }
        }

        // STICKY ensures the service is restarted if killed by the system
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "Service onDestroy")
        stopKeepAlive()
        serviceScope.cancel()
        httpClient?.dispatcher?.executorService?.shutdown()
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

        // HTTP 请求结果通知渠道
        val httpResultChannel = NotificationChannel(
            HTTP_RESULT_CHANNEL_ID,
            HTTP_RESULT_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "HTTP请求完成通知"
            setShowBadge(true)
            enableLights(true)
            enableVibration(true)
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannelGroup(channelGroup)
        notificationManager.createNotificationChannel(channel)
        notificationManager.createNotificationChannel(httpResultChannel)
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("聊天助手运行中")
            .setContentText("点击打开应用")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = serviceScope.launch {
            while (isActive) {
                Log.d(TAG, "Service is alive, checking for tasks...")
                // Periodically sync with server or check for pending tasks
                checkPendingTasks()
                // Wait for 5 minutes before next check
                delay(5 * 60 * 1000L)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private fun checkPendingTasks() {
        // This method can be used to sync with your server
        // or check for pending notifications/tasks
        Log.d(TAG, "Checking for pending tasks...")
    }

    private fun sendHttp(url: String, method: String, body: String?) {
        serviceScope.launch {
            val requestId = System.currentTimeMillis().toInt()
            try {
                Log.d(TAG, "Sending HTTP request: $method $url")

                val requestBuilder = Request.Builder().url(url)
                val jsonMediaType = "application/json".toMediaTypeOrNull()

                when (method.uppercase()) {
                    "GET" -> requestBuilder.get()
                    "POST" -> requestBuilder.post(
                        body?.let { okhttp3.RequestBody.create(jsonMediaType!!, it) }
                            ?: okhttp3.RequestBody.create(null, ByteArray(0))
                    )
                    "PUT" -> requestBuilder.put(
                        body?.let { okhttp3.RequestBody.create(jsonMediaType!!, it) }
                            ?: okhttp3.RequestBody.create(null, ByteArray(0))
                    )
                    "DELETE" -> requestBuilder.delete()
                    else -> requestBuilder.get()
                }

                val request = requestBuilder.build()
                val response = httpClient?.newCall(request)?.execute()

                response?.let {
                    val code = it.code
                    Log.d(TAG, "HTTP response code: $code")
                    // 发送成功通知
                    showHttpResultNotification(
                        requestId = requestId,
                        success = code in 200..299,
                        method = method,
                        url = url,
                        statusCode = code,
                        message = if (code in 200..299) "请求成功" else "请求失败: HTTP $code"
                    )
                    it.close()
                }
            } catch (e: Exception) {
                Log.e(TAG, "HTTP request failed: ${e.message}")
                // 发送失败通知
                showHttpResultNotification(
                    requestId = requestId,
                    success = false,
                    method = method,
                    url = url,
                    statusCode = null,
                    message = "请求失败: ${e.message}"
                )
            }
        }
    }

    private fun showHttpResultNotification(
        requestId: Int,
        success: Boolean,
        method: String,
        url: String,
        statusCode: Int?,
        message: String
    ) {
        val notificationManager = getSystemService(NotificationManager::class.java)

        // 简化 URL 显示
        val displayUrl = url.take(50).let { if (url.length > 50) "$it..." else it }

        val notification = NotificationCompat.Builder(this, HTTP_RESULT_CHANNEL_ID)
            .setContentTitle(if (success) "✅ HTTP请求成功" else "❌ HTTP请求失败")
            .setContentText("$method $displayUrl")
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("方法: $method\n地址: $displayUrl\n状态: $message"))
            .setSmallIcon(R.drawable.ic_notification)
            .setPriority(if (success) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setCategory(if (success) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .apply {
                if (!success) {
                    setVibrate(longArrayOf(0, 500, 200, 500))
                }
            }
            .build()

        notificationManager.notify(HTTP_RESULT_NOTIFICATION_ID_BASE + requestId, notification)
    }
}
