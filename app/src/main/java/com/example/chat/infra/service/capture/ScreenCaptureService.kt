package com.example.chat.infra.service.capture

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.chat.R
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.chat.widget.FloatingLiveIslandManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.graphics.createBitmap

/**
 * 屏幕截取服务
 *
 * 核心功能：
 * - 使用 MediaProjection API 捕获屏幕
 * - 作为前台服务运行，保持悬浮窗存活
 * - 支持截屏功能，将截图保存并回调
 *
 * 设计要点：
 * - 使用 foreground service type mediaProjection 避免 Android 10+ 崩溃
 * - 截屏时保持悬浮窗可见，避免授权弹窗杀死悬浮窗
 */
@AndroidEntryPoint
class ScreenCaptureService : Service() {

    @javax.inject.Inject
    lateinit var floatingLiveIslandManager: FloatingLiveIslandManager

    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val CHANNEL_ID = "screen_capture_service"
        private const val NOTIFICATION_ID = 10004

        const val ACTION_START = "com.example.chat.action.START_SCREEN_CAPTURE"
        const val ACTION_STOP = "com.example.chat.action.STOP_SCREEN_CAPTURE"
        const val ACTION_CAPTURE = "com.example.chat.action.CAPTURE_SCREEN"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        // 截图回调 - 使用 WeakReference 避免内存泄漏
        private var captureCallbackRef: java.lang.ref.WeakReference<((Bitmap?) -> Unit)>? = null

        // 服务状态回调 - 使用 WeakReference 避免内存泄漏
        private var serviceStateCallbackRef: java.lang.ref.WeakReference<((Boolean) -> Unit)>? = null

        /**
         * 启动屏幕截取服务
         * @param context 上下文
         * @param resultCode MediaProjection 授权结果码
         * @param data MediaProjection 授权数据
         */
        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            context.startForegroundService(intent)
        }

        /**
         * 停止屏幕截取服务
         */
        fun stop(context: Context) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        /**
         * 请求截屏
         * @param callback 截图回调，返回 Bitmap 或 null（失败时）
         */
        fun captureScreen(context: Context, callback: (Bitmap?) -> Unit) {
            captureCallbackRef = java.lang.ref.WeakReference(callback)
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_CAPTURE
            }
            context.startService(intent)
        }

        /**
         * 设置服务状态回调
         */
        fun setServiceStateCallback(callback: (Boolean) -> Unit) {
            serviceStateCallbackRef = java.lang.ref.WeakReference(callback)
        }

        /**
         * 清除回调
         */
        fun clearCallbacks() {
            captureCallbackRef?.clear()
            captureCallbackRef = null
            serviceStateCallbackRef?.clear()
            serviceStateCallbackRef = null
        }

        /**
         * 检查服务是否正在运行
         */
        fun isRunning(): Boolean {
            // 通过检查静态实例来判断
            return _instance?.isRunning?.get() == true
        }

        // 服务实例引用
        private var _instance: ScreenCaptureService? = null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var mediaProjectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val isRunning = AtomicBoolean(false)
    private val isCapturing = AtomicBoolean(false)

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate: 服务创建")
        _instance = this

        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        // 获取屏幕尺寸
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val displayMetrics = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(displayMetrics)
            screenWidth = displayMetrics.widthPixels
            screenHeight = displayMetrics.heightPixels
            screenDensity = displayMetrics.densityDpi
        }

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand: action=${intent?.action}")

        when (intent?.action) {
            ACTION_START -> {
                // 必须先启动前台服务，否则 getMediaProjection() 会抛出 SecurityException
                startForegroundWithNotification()

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode == Activity.RESULT_OK && data != null) {
                    startProjection(resultCode, data)
                } else {
                    Log.e(TAG, "无效的授权结果")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopProjection()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_CAPTURE -> {
                captureScreenInternal()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: 服务销毁")
        stopProjection()
        serviceScope.cancel()
        serviceStateCallbackRef?.get()?.invoke(false)
        clearCallbacks()
        _instance = null
        super.onDestroy()
    }

    /**
     * 启动屏幕投影
     */
    private fun startProjection(resultCode: Int, data: Intent) {
        if (isRunning.get()) {
            Log.w(TAG, "投影已在运行")
            return
        }

        Log.i(TAG, "启动屏幕投影: ${screenWidth}x${screenHeight}")

        try {
            // 创建 MediaProjection
            mediaProjection = mediaProjectionManager?.getMediaProjection(resultCode, data)

            if (mediaProjection == null) {
                Log.e(TAG, "创建 MediaProjection 失败")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            // 注册回调
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection 停止")
                    mainHandler.post {
                        stopProjection()
                    }
                }
            }, mainHandler)

            // 创建 ImageReader
            imageReader = ImageReader.newInstance(
                screenWidth,
                screenHeight,
                PixelFormat.RGBA_8888,
                2
            )

            // 创建 VirtualDisplay
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                mainHandler
            )

            isRunning.set(true)
            serviceStateCallbackRef?.get()?.invoke(true)

            Log.i(TAG, "屏幕投影启动成功")

        } catch (e: Exception) {
            Log.e(TAG, "启动屏幕投影失败", e)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * 停止屏幕投影
     */
    private fun stopProjection() {
        if (!isRunning.get()) return

        Log.i(TAG, "停止屏幕投影")

        virtualDisplay?.release()
        virtualDisplay = null

        imageReader?.close()
        imageReader = null

        mediaProjection?.stop()
        mediaProjection = null

        isRunning.set(false)
        serviceStateCallbackRef?.get()?.invoke(false)
    }

    /**
     * 截屏
     * 截屏前隐藏灵动岛悬浮窗，截屏后恢复
     */
    private fun captureScreenInternal() {
        if (!isRunning.get()) {
            Log.w(TAG, "服务未运行，无法截屏")
            invokeCaptureCallback(null)
            return
        }

        if (isCapturing.get()) {
            Log.w(TAG, "正在截屏中，请稍后")
            return
        }

        isCapturing.set(true)

        // 截屏前隐藏灵动岛悬浮窗
        floatingLiveIslandManager.setVisible(false)

        // 等待画面刷新后再截取（确保悬浮窗已从屏幕上消失）
        mainHandler.postDelayed({
            serviceScope.launch(Dispatchers.IO) {
                try {
                    // 丢弃旧帧（可能还包含悬浮窗）
                    imageReader?.acquireLatestImage()?.close()
                    kotlinx.coroutines.delay(50)

                    // 等待新帧
                    var image: Image? = null
                    var retryCount = 0
                    val maxRetries = 10

                    while (image == null && retryCount < maxRetries) {
                        image = imageReader?.acquireLatestImage()
                        if (image == null) {
                            retryCount++
                            Log.d(TAG, "等待帧就绪... ($retryCount/$maxRetries)")
                            kotlinx.coroutines.delay(50)
                        }
                    }

                    if (image == null) {
                        Log.e(TAG, "获取图像失败：等待超时")
                        withContext(Dispatchers.Main) {
                            isCapturing.set(false)
                            floatingLiveIslandManager.setVisible(true)
                            invokeCaptureCallback(null)
                        }
                        return@launch
                    }

                    val bitmap = imageToBitmap(image)
                    image.close()

                    withContext(Dispatchers.Main) {
                        isCapturing.set(false)
                        floatingLiveIslandManager.setVisible(true)
                        invokeCaptureCallback(bitmap)
                    }

                } catch (e: Exception) {
                    Log.e(TAG, "截屏失败", e)
                    withContext(Dispatchers.Main) {
                        isCapturing.set(false)
                        floatingLiveIslandManager.setVisible(true)
                        invokeCaptureCallback(null)
                    }
                }
            }
        }, 100)
    }

    /**
     * 将 Image 转换为 Bitmap
     */
    private fun imageToBitmap(image: Image): Bitmap? {
        val planes = image.planes
        val buffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * screenWidth

        // 创建 Bitmap
        val bitmap = createBitmap(screenWidth + rowPadding / pixelStride, screenHeight)
        bitmap.copyPixelsFromBuffer(buffer)

        // 裁剪掉多余的部分
        val finalBitmap = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
        if (finalBitmap != bitmap) {
            bitmap.recycle()
        }

        return finalBitmap
    }

    /**
     * 调用截图回调
     */
    private fun invokeCaptureCallback(bitmap: Bitmap?) {
        captureCallbackRef?.get()?.invoke(bitmap)
        captureCallbackRef?.clear()
        captureCallbackRef = null
    }

    /**
     * 创建通知渠道
     */
    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "屏幕共享服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "屏幕共享功能正在运行"
            setShowBadge(false)
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(channel)
    }

    /**
     * 启动前台服务并显示通知
     */
    private fun startForegroundWithNotification() {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("屏幕共享中")
            .setContentText("点击截取屏幕")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        Log.i(TAG, "前台服务已启动")
    }
}
