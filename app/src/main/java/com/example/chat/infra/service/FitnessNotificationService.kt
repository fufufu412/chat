package com.example.chat.infra.service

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

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var updateJob: Job? = null

    // 传感器相关
    private var sensorManager: SensorManager? = null
    private var stepCounterSensor: Sensor? = null
    private var stepSensorListener: SensorEventListener? = null

    // 唤醒锁 - 防止系统休眠时停止传感器
    private var wakeLock: PowerManager.WakeLock? = null

    // 当前数据
    private var currentSteps = 0
    private var currentStepGoal = DEFAULT_STEP_GOAL
    private var currentCalories = 0
    private var currentActiveMinutes = 0
    private var currentDistance = 0f

    // 传感器是否正在运行
    private var isSensorRunning = false

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        createNotificationChannel()
        initSensors()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service onStartCommand: ${intent?.action}")

        when (intent?.action) {
            ACTION_START -> {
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
        super.onDestroy()
    }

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

    private fun initSensors() {
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        Log.d(TAG, "传感器初始化: stepCounterSensor=${stepCounterSensor != null}")
    }

    private fun startStepListener() {
        // 检查权限
        if (!hasActivityRecognitionPermission()) {
            Log.w(TAG, "缺少 ACTIVITY_RECOGNITION 权限，无法启动步数监听")
            return
        }

        if (stepCounterSensor == null || sensorManager == null) {
            Log.w(TAG, "步数传感器不可用")
            return
        }

        if (isSensorRunning) {
            Log.d(TAG, "步数监听器已在运行")
            return
        }

        stepSensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event != null && event.values.isNotEmpty()) {
                    val totalSteps = event.values[0].toInt()
                    Log.d(TAG, "传感器数据: totalSteps=$totalSteps")
                    onStepDataChanged(totalSteps)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        // 使用 SENSOR_DELAY_FASTEST 确保在后台也能接收数据
        // Android 12+ 对后台传感器有限制，但 FOREGROUND_SERVICE_HEALTH 类型可以豁免
        val success = sensorManager?.registerListener(
            stepSensorListener,
            stepCounterSensor,
            SensorManager.SENSOR_DELAY_FASTEST  // 使用最快采样率
        ) ?: false

        isSensorRunning = success
        Log.d(TAG, "步数监听器启动${if (success) "成功" else "失败"}")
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

    private fun stopStepListener() {
        stepSensorListener?.let {
            sensorManager?.unregisterListener(it)
            stepSensorListener = null
        }
        isSensorRunning = false
        Log.d(TAG, "步数监听器已停止")
    }

    /**
     * 获取唤醒锁 - 持久模式，配合前台服务保持运行
     */
    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "FitnessNotificationService:StepSensorWakeLock"
            )
            // 持久持有唤醒锁，前台服务会保持服务不被杀
            // 但需要配合电池优化豁免才能长期稳定运行
            wakeLock?.acquire()
            Log.d(TAG, "唤醒锁已获取（持久模式）")
        } catch (e: Exception) {
            Log.e(TAG, "获取唤醒锁失败", e)
        }
    }

    /**
     * 释放唤醒锁
     */
    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d(TAG, "唤醒锁已释放")
            }
            wakeLock = null
        }
    }

    /**
     * 步数变化时更新数据
     */
    private fun onStepDataChanged(totalSteps: Int) {
        // 计算今日步数（与 FitnessService 逻辑一致）
        val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val dailyStartSteps = prefs.getInt("daily_start_steps", -1)

        if (dailyStartSteps == -1) {
            // 首次启动，设置起点
            prefs.edit().putInt("daily_start_steps", totalSteps).apply()
            currentSteps = 0
        } else if (totalSteps >= dailyStartSteps) {
            currentSteps = totalSteps - dailyStartSteps
        }

        // 计算衍生数据
        currentDistance = currentSteps * 0.7f
        currentCalories = (currentSteps * 0.04).toInt()
        currentActiveMinutes = (currentSteps / 100).coerceAtMost(180)

        // 保存到 SharedPreference
        prefs.edit().apply {
            putInt(KEY_STEPS, currentSteps)
            putInt(KEY_CALORIES, currentCalories)
            putInt(KEY_ACTIVE_MINUTES, currentActiveMinutes)
            putFloat(KEY_DISTANCE, currentDistance)
            putLong(KEY_LAST_UPDATE, System.currentTimeMillis())
            apply()
        }

        // 更新通知
        updateNotificationContent()
    }

    private fun startPeriodicUpdate() {
        updateJob?.cancel()
        updateJob = serviceScope.launch {
            while (isActive) {
                // 定期从 SharedPreference 加载数据（确保与 FitnessActivity 同步）
                loadFitnessData()
                updateNotificationContent()

                // 每30秒检查并重启传感器监听器，确保后台持续运行
                // Android 可能会在后台一段时间后停止传感器
                if (!isSensorRunning) {
                    Log.d(TAG, "传感器已停止，尝试重启")
                    startStepListener()
                } else {
                    // 即使传感器在运行，也定期重新注册，防止被系统静默停止
                    Log.d(TAG, "定期重启传感器监听器")
                    restartStepListener()
                }

                delay(30 * 1000L) // 每30秒检查一次
            }
        }
    }

    /**
     * 重启传感器监听器 - 确保后台持续接收数据
     */
    private fun restartStepListener() {
        stopStepListener()
        startStepListener()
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
}
