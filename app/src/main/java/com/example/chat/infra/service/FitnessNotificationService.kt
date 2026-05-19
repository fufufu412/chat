package com.example.chat.infra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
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
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var updateJob: Job? = null

    // 传感器相关
    private var sensorManager: SensorManager? = null
    private var stepCounterSensor: Sensor? = null
    private var stepSensorListener: SensorEventListener? = null

    // 当前数据
    private var currentSteps = 0
    private var currentStepGoal = DEFAULT_STEP_GOAL
    private var currentCalories = 0
    private var currentActiveMinutes = 0
    private var currentDistance = 0f

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        createNotificationChannel()
        initSensors()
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

        // 计算进度百分比
        val progressPercent = if (currentStepGoal > 0) {
            ((currentSteps.toFloat() / currentStepGoal) * 100).toInt().coerceIn(0, 100)
        } else 0

        // 格式化时间
        val hours = currentActiveMinutes / 60
        val minutes = currentActiveMinutes % 60
        val timeStr = if (hours > 0) {
            "${hours}时${minutes}分"
        } else {
            "${minutes}分钟"
        }

        // 构建通知内容
        val contentText = "步数: $currentSteps/$currentStepGoal | 时间: $timeStr | 卡路里: ${currentCalories}kcal"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("🏃 运动中 $progressPercent%")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_fitness_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setProgress(100, progressPercent, false)
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText("步数: $currentSteps/$currentStepGoal\n锻炼时间: $timeStr\n消耗卡路里: ${currentCalories}kcal\n距离: ${String.format("%.1f", currentDistance / 1000)}km"))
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
        if (stepCounterSensor == null || sensorManager == null) {
            Log.w(TAG, "步数传感器不可用")
            return
        }

        stepSensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event != null && event.values.isNotEmpty()) {
                    val totalSteps = event.values[0].toInt()
                    onStepDataChanged(totalSteps)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        sensorManager?.registerListener(
            stepSensorListener,
            stepCounterSensor,
            SensorManager.SENSOR_DELAY_UI
        )
        Log.d(TAG, "步数监听器已启动")
    }

    private fun stopStepListener() {
        stepSensorListener?.let {
            sensorManager?.unregisterListener(it)
            stepSensorListener = null
        }
        Log.d(TAG, "步数监听器已停止")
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
                delay(60 * 1000L) // 每分钟更新一次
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
}
