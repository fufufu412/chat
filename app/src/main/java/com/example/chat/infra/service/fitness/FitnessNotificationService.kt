package com.example.chat.infra.service.fitness

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.ui.official.fitness.FitnessAccountChatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 运动健康前台服务
 * 在通知栏显示实时运动数据（步数、时间、卡路里）
 * 与 FitnessService 共享数据
 *
 * 核心设计：所有传感器操作在专用 HandlerThread 上执行，杜绝跨线程死锁
 */
class FitnessNotificationService : Service() {

    companion object {
        private const val TAG = "FitnessNotificationSvc"
        const val CHANNEL_ID = "fitness_notification_channel"
        const val CHANNEL_NAME = "运动健康"
        const val NOTIFICATION_ID = 30001

        const val ACTION_START = "com.example.chat.action.START_FITNESS_SERVICE"
        const val ACTION_STOP = "com.example.chat.action.STOP_FITNESS_SERVICE"
        const val ACTION_UPDATE = "com.example.chat.action.UPDATE_FITNESS_DATA"

        // SharedPreference 名称和键
        const val PREF_NAME = "fitness_data"
        const val KEY_STEPS = "current_steps"
        const val KEY_STEP_GOAL = "step_goal"
        const val KEY_CALORIES = "current_calories"
        const val KEY_ACTIVE_MINUTES = "current_active_minutes"
        const val KEY_DISTANCE = "current_distance"
        const val KEY_LAST_UPDATE = "last_update_time"

        // 默认步数目标
        private const val DEFAULT_STEP_GOAL = 10000

        fun start(context: Context) {
            // 先检查权限，避免启动后崩溃
            if (!hasActivityRecognitionPermission(context)) {
                Log.w(TAG, "缺少 ACTIVITY_RECOGNITION 权限，无法启动健康服务")
                return
            }
            val intent = Intent(context, FitnessNotificationService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FitnessNotificationService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        /**
         * 检查是否有健身运动权限（静态方法，供外部调用）
         */
        fun hasActivityRecognitionPermission(context: Context): Boolean {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACTIVITY_RECOGNITION
            ) == PackageManager.PERMISSION_GRANTED
        }

        fun updateNotification(context: Context) {
            val intent = Intent(context, FitnessNotificationService::class.java).apply {
                action = ACTION_UPDATE
            }
            context.startService(intent)
        }

        /**
         * 更新运动数据（供外部调用）
         */
        fun updateFitnessData(
            context: Context,
            steps: Int,
            stepGoal: Int = DEFAULT_STEP_GOAL,
            calories: Int,
            activeMinutes: Int,
            distance: Float
        ) {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs.edit().apply {
                putInt(KEY_STEPS, steps)
                putInt(KEY_STEP_GOAL, stepGoal)
                putInt(KEY_CALORIES, calories)
                putInt(KEY_ACTIVE_MINUTES, activeMinutes)
                putFloat(KEY_DISTANCE, distance)
                putLong(KEY_LAST_UPDATE, System.currentTimeMillis())
                apply()
            }
            // 触发通知更新
            updateNotification(context)
        }

        /**
         * 检查是否已豁免电池优化
         */
        fun isBatteryOptimizationIgnored(context: Context): Boolean {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }

        /**
         * 请求电池优化豁免
         */
        fun requestBatteryOptimizationIgnored(context: Context) {
            if (!isBatteryOptimizationIgnored(context)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = android.net.Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                } catch (e: Exception) {
                    Log.e(TAG, "请求电池优化豁免失败", e)
                }
            }
        }
    }

    // ── 传感器专用 HandlerThread ──────────────────────────────────────────
    // 所有 register/unregister/回调 都在同一线程，彻底消灭死锁
    private lateinit var sensorThread: HandlerThread
    private lateinit var sensorHandler: Handler

    // ── 线程安全的原子字段 ────────────────────────────────────────────────
    @Volatile private var isSensorRunning = false
    @Volatile private var lastSensorEventTime = 0L  // 最后一次传感器事件时间

    // 传感器数据只在 sensorThread 上读写，无需额外锁
    private var currentSteps = 0
    private var currentStepGoal = DEFAULT_STEP_GOAL
    private var currentCalories = 0
    private var currentActiveMinutes = 0
    private var currentDistance = 0f

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var updateJob: Job? = null
    private var sensorManager: SensorManager? = null
    private var stepCounterSensor: Sensor? = null
    private var stepSensorListener: SensorEventListener? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // 传感器重试计数
    private var sensorRetryCount = 0
    private val MAX_SENSOR_RETRY = 3

    // ── 生命周期 ──────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")

        // 先启动 HandlerThread，保证 sensorHandler 在一切之前就绪
        sensorThread = HandlerThread("FitnessSensorThread").also { it.start() }
        sensorHandler = Handler(sensorThread.looper)

        createNotificationChannel()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service onStartCommand: ${intent?.action}")

        when (intent?.action) {
            ACTION_START -> {
                // 必须先检查权限，否则 startForeground 会抛出 SecurityException
                if (!hasActivityRecognitionPermission()) {
                    Log.e(TAG, "缺少 ACTIVITY_RECOGNITION 权限，无法启动健康服务")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForeground(NOTIFICATION_ID, createNotification())
                startStepListener()
                startPeriodicUpdate()
            }
            ACTION_STOP -> {
                stopStepListener()
                stopPeriodicUpdate()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_UPDATE -> {
                // 只从 SharedPreferences 刷新，不动传感器
                loadFitnessData()
                updateNotificationContent()
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.d(TAG, "Service onDestroy")
        stopStepListener()
        stopPeriodicUpdate()
        releaseWakeLock()
        serviceScope.cancel()
        sensorThread.quitSafely()   // 安全退出 HandlerThread
        super.onDestroy()
    }

    // ── 传感器：全部 Post 到 sensorHandler，确保单线程操作 ─────────────────

    private fun startStepListener() {
        sensorHandler.post {
            if (isSensorRunning) {
                Log.d(TAG, "步数监听器已在运行")
                return@post
            }
            if (!hasActivityRecognitionPermission()) {
                Log.w(TAG, "缺少 ACTIVITY_RECOGNITION 权限")
                // 权限缺失时，延迟重试
                sensorHandler.postDelayed({ startStepListener() }, 5000)
                return@post
            }
            val sensor = stepCounterSensor ?: run {
                Log.w(TAG, "步数传感器不可用，尝试延迟重试")
                sensorRetryCount++
                if (sensorRetryCount <= MAX_SENSOR_RETRY) {
                    // 重新获取传感器实例
                    stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
                    sensorHandler.postDelayed({ startStepListener() }, 3000)
                }
                return@post
            }

            stepSensorListener = object : SensorEventListener {
                // 此回调运行在 sensorHandler 所在线程，与 register/unregister 同线程
                override fun onSensorChanged(event: SensorEvent?) {
                    lastSensorEventTime = System.currentTimeMillis()
                    event?.values?.firstOrNull()?.toInt()?.let { onStepDataChanged(it) }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                    Log.d(TAG, "传感器精度变化: $accuracy")
                }
            }

            val ok = sensorManager?.registerListener(
                stepSensorListener,
                sensor,
                SensorManager.SENSOR_DELAY_NORMAL,  // FASTEST 在后台无意义且耗电
                sensorHandler                        // ← 关键：指定回调 Handler
            ) ?: false

            isSensorRunning = ok
            sensorRetryCount = 0  // 成功后重置计数
            Log.d(TAG, "传感器注册${if (ok) "成功" else "失败，将尝试重试"}")

            if (!ok) {
                sensorHandler.postDelayed({ restartStepListener() }, 5000)
            }
        }
    }

    private fun stopStepListener() {
        // 同样 post 到 sensorHandler，保证与 onSensorChanged 串行
        sensorHandler.post {
            stepSensorListener?.let {
                sensorManager?.unregisterListener(it)
                stepSensorListener = null
            }
            isSensorRunning = false
            Log.d(TAG, "步数监听器已停止")
        }
    }

    private fun restartStepListener() {
        // 先 post stop，再 post start，两个任务在同一队列中按序执行
        stopStepListener()
        startStepListener()
    }

    /**
     * 检查是否有健身运动权限
     */
    private fun hasActivityRecognitionPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    // ── WakeLock：加超时保护，防止泄漏 ───────────────────────────────────

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "FitnessNotificationService:SensorWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)  // 最长持有 12 小时，到期自动释放
            }
            Log.d(TAG, "唤醒锁已获取（12小时超时）")
        } catch (e: Exception) {
            Log.e(TAG, "获取唤醒锁失败", e)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "唤醒锁已释放")
            }
            wakeLock = null
        }
    }

    // ── 步数数据处理（在 sensorThread 上执行，无竞争）───────────────────────

    private fun onStepDataChanged(totalSteps: Int) {
        Log.d(TAG, "传感器数据: totalSteps=$totalSteps")
        val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val today = getTodayDateString()
        val lastRecordDate = prefs.getString("last_date", "") ?: ""

        // 处理跨天逻辑
        if (lastRecordDate != today) {
            // 新的一天到来
            val dailyStart = prefs.getInt("daily_start_steps", -1)

            if (dailyStart == -1 || totalSteps < dailyStart) {
                // 首次使用或设备重启，当前累计步数作为起点
                prefs.edit().apply {
                    putInt("daily_start_steps", totalSteps)
                    putInt("steps_$today", 0)
                    putString("last_date", today)
                    apply()
                }
                currentSteps = 0
                Log.d(TAG, "首次启动/设备重启，设置今日起点: $totalSteps")
            } else {
                // 正常跨天：保存昨天的最终步数
                val yesterdaySteps = totalSteps - dailyStart
                if (lastRecordDate.isNotEmpty()) {
                    prefs.edit().putInt("steps_$lastRecordDate", yesterdaySteps).apply()
                    Log.d(TAG, "保存昨天步数: steps_$lastRecordDate = $yesterdaySteps")
                }

                // 更新今天的起点
                prefs.edit().apply {
                    putInt("daily_start_steps", totalSteps)
                    putInt("steps_$today", 0)
                    putString("last_date", today)
                    apply()
                }
                currentSteps = 0
                Log.d(TAG, "新的一天开始，今日起点设为: $totalSteps")
            }
        } else {
            // 同一天，计算今日步数
            val dailyStart = prefs.getInt("daily_start_steps", 0)
            if (totalSteps >= dailyStart && dailyStart >= 0) {
                currentSteps = totalSteps - dailyStart
                prefs.edit().putInt("steps_$today", currentSteps).apply()
            }
        }

        currentDistance = currentSteps * 0.7f
        currentCalories = (currentSteps * 0.04).toInt()
        currentActiveMinutes = (currentSteps / 100).coerceAtMost(180)

        prefs.edit().apply {
            putInt(KEY_STEPS, currentSteps)
            putInt(KEY_CALORIES, currentCalories)
            putInt(KEY_ACTIVE_MINUTES, currentActiveMinutes)
            putFloat(KEY_DISTANCE, currentDistance)
            putLong(KEY_LAST_UPDATE, System.currentTimeMillis())
            apply()
        }

        Log.d(TAG, "今日步数: $currentSteps, 卡路里: $currentCalories, 距离: $currentDistance")
        updateNotificationContent()
    }

    private fun getTodayDateString(): String {
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date())
    }

    // ── 定时任务：传感器健康检查 + 数据同步 ──────────────────────────────

    private fun startPeriodicUpdate() {
        updateJob?.cancel()
        updateJob = serviceScope.launch {
            while (isActive) {
                delay(10_000L)  // 缩短到 10 秒检查一次

                // 检查传感器是否长时间无数据（超过 60 秒）
                val timeSinceLastEvent = System.currentTimeMillis() - lastSensorEventTime
                if (isSensorRunning && timeSinceLastEvent > 60_000L) {
                    Log.w(TAG, "传感器超过60秒无数据，尝试重启监听器")
                    restartStepListener()
                }

                // 传感器意外停止时重启
                if (!isSensorRunning) {
                    Log.w(TAG, "传感器已停止，尝试恢复")
                    restartStepListener()
                }

                // 定时把内存数据同步到通知（防止 onStepDataChanged 长时间没触发）
                loadFitnessData()
                updateNotificationContent()
            }
        }
    }

    private fun stopPeriodicUpdate() {
        updateJob?.cancel()
        updateJob = null
    }

    private fun loadFitnessData() {
        val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        currentSteps = prefs.getInt(KEY_STEPS, 0)
        currentStepGoal = prefs.getInt(KEY_STEP_GOAL, DEFAULT_STEP_GOAL)
        currentCalories = prefs.getInt(KEY_CALORIES, 0)
        currentActiveMinutes = prefs.getInt(KEY_ACTIVE_MINUTES, 0)
        currentDistance = prefs.getFloat(KEY_DISTANCE, 0f)
    }

    // ── 通知构建 ──────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示实时运动数据"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }

        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(channel)
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, FitnessAccountChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 加载当前数据
        loadFitnessData()

        // 格式化时间
        val hours = currentActiveMinutes / 60
        val minutes = currentActiveMinutes % 60
        val timeStr = if (hours > 0) {
            "${hours}时${minutes}分"
        } else {
            "${minutes}分钟"
        }

        // 格式化距离
        val distanceKm = String.format("%.2f", currentDistance / 1000)

        // 两行显示：步数和时间一行，卡路里和距离一行
        val line1 = "步数: $currentSteps/$currentStepGoal    时间: $timeStr"
        val line2 = "卡路里: ${currentCalories}kcal    距离: ${distanceKm}km"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("运动健康")
            .setContentText(line1)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("$line1\n$line2"))
            .build()
    }

    private fun updateNotificationContent() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, createNotification())
    }
}
