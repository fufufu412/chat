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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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
    // onSensorChanged 回调仍派发到 sensorHandler，保证回调与 sensor event 高亲和
    // 但 register/unregister 改在独立的 sensorControlExecutor 上执行，避免阻塞回调派发
    private lateinit var sensorThread: HandlerThread
    private lateinit var sensorHandler: Handler

    // ── 线程安全的原子字段 ────────────────────────────────────────────────
    @Volatile private var isSensorRunning = false
    @Volatile private var lastSensorEventTime = 0L  // 最后一次传感器事件时间

    // 内存镜像（替代 sensorHandler 上的 prefs 读取；IO 线程写回后由 sensorHandler 读取）
    @Volatile private var lastRecordDate: String = ""
    @Volatile private var dailyStartSteps: Int = -1

    // 传感器数据：纯内存态更新，sensorHandler 单写多读（其他线程读取走 @Volatile 字段）
    @Volatile private var currentSteps = 0
    @Volatile private var currentStepGoal = DEFAULT_STEP_GOAL
    @Volatile private var currentCalories = 0
    @Volatile private var currentActiveMinutes = 0
    @Volatile private var currentDistance = 0f

    // ── register/unregister 专用线程（与系统小组件/控制中心的 register 隔离）────
    // SensorService mLock 是全局锁，多 App 串行执行 register/unregister。
    // 把这些调用放到独立线程，避免阻塞 sensorHandler 的 onSensorChanged 派发。
    private val sensorControlExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "FitnessSensorControl").apply { isDaemon = true }
        }

    // ── 重试代际令牌（防止 postDelayed 自递归堆积）─────────────────────────
    // 每次 scheduleRetry 都 ++retryGeneration，并清掉旧 token 的延迟任务，
    // 保证任意时刻 sensorHandler 上最多只有一个待执行的重试。
    private val retryToken = Any()
    @Volatile private var retryGeneration: Int = 0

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

        // 启动预热：异步加载 lastRecordDate / dailyStartSteps / 内存字段到 @Volatile，
        // 避免后续 sensorHandler 第一次回调时再去读 SP 触发磁盘 I/O 阻塞。
        serviceScope.launch { refreshFromPrefs() }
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
                startForeground(NOTIFICATION_ID, createNotification(snapshotForNotification()))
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
                // 只从 SharedPreferences 刷新内存字段并更新通知，IO 派发到 serviceScope
                serviceScope.launch {
                    refreshFromPrefs()
                    updateNotificationAsync()
                }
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
        sensorControlExecutor.shutdownNow()  // 释放 sensor control 线程
        sensorThread.quitSafely()   // 安全退出 HandlerThread
        super.onDestroy()
    }

    // ── 传感器：回调派发与 register/unregister 解耦 ─────────────────────────
    // - listener 创建 / isSensorRunning 标志  → sensorHandler
    // - register / unregister 调用            → sensorControlExecutor（独立线程）
    // 这样与系统其他 App 的 SensorService mLock 竞争不会阻塞 onSensorChanged 派发。

    /**
     * 重试调度的幂等封装。每次调用都 ++retryGeneration，并清掉上一次 token 的延迟任务，
     * 保证 sensorHandler 上最多只有一个待执行的重试，避免 postDelayed 自递归堆积。
     * 注：仅清除本 retryToken 关联的 callback，不会影响 sensorHandler 上的 sensor event 派发。
     */
    private fun scheduleRetry(action: () -> Unit, delayMs: Long) {
        val gen = ++retryGeneration
        sensorHandler.removeCallbacksAndMessages(retryToken)
        sensorHandler.postDelayed({
            if (gen == retryGeneration) action()
        }, retryToken, delayMs)
        Log.w(TAG, "调度重试 gen=$gen delay=${delayMs}ms")
    }

    private fun startStepListener() {
        sensorHandler.post {
            if (isSensorRunning) {
                Log.d(TAG, "步数监听器已在运行")
                return@post
            }
            if (!hasActivityRecognitionPermission()) {
                Log.w(TAG, "缺少 ACTIVITY_RECOGNITION 权限")
                scheduleRetry({ startStepListener() }, 5000)
                return@post
            }
            val sensor = stepCounterSensor ?: run {
                Log.w(TAG, "步数传感器不可用，尝试延迟重试")
                sensorRetryCount++
                if (sensorRetryCount <= MAX_SENSOR_RETRY) {
                    // 重新获取传感器实例
                    stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
                    scheduleRetry({ startStepListener() }, 3000)
                } else {
                    Log.w(TAG, "重试耗尽，放弃")
                }
                return@post
            }

            // listener 先在 sensorHandler 上创建（线程亲和性），后续 register 在 controlExecutor 上执行
            if (stepSensorListener == null) {
                stepSensorListener = object : SensorEventListener {
                    // 回调运行在 sensorHandler，与 register 标志回写同线程
                    override fun onSensorChanged(event: SensorEvent?) {
                        lastSensorEventTime = System.currentTimeMillis()
                        event?.values?.firstOrNull()?.toInt()?.let { onStepDataChanged(it) }
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                        Log.d(TAG, "传感器精度变化: $accuracy")
                    }
                }
            }

            // 把 register 搬到 controlExecutor，避免阻塞 sensorHandler 的回调派发
            val listenerToRegister = stepSensorListener!!
            sensorControlExecutor.execute {
                val ok = try {
                    sensorManager?.registerListener(
                        listenerToRegister,
                        sensor,
                        SensorManager.SENSOR_DELAY_NORMAL,
                        sensorHandler  // ← 回调仍派发到 sensorHandler
                    ) ?: false
                } catch (e: Throwable) {
                    Log.e(TAG, "registerListener 异常", e)
                    false
                }
                // register 结果回 sensorHandler 写 isSensorRunning（保持标志只在 sensorHandler 读写）
                sensorHandler.post {
                    isSensorRunning = ok
                    if (ok) sensorRetryCount = 0
                    Log.d(TAG, "传感器注册${if (ok) "成功" else "失败"} (sensorControl)")
                    if (!ok) scheduleRetry({ restartStepListener() }, 5000)
                }
            }
        }
    }

    private fun stopStepListener() {
        // 把 unregister 搬到 controlExecutor，避免阻塞 sensorHandler 的回调派发
        sensorControlExecutor.execute {
            val listener = stepSensorListener ?: return@execute
            try {
                sensorManager?.unregisterListener(listener)
            } catch (e: Throwable) {
                Log.e(TAG, "unregisterListener 异常", e)
            }
            stepSensorListener = null
            // unregister 完成后再清 sensorHandler 上的标志
            sensorHandler.post {
                isSensorRunning = false
                Log.d(TAG, "步数监听器已停止")
            }
        }
    }

    private fun restartStepListener() {
        // 两次 sensorControlExecutor.execute 在单线程上自然串行，无需额外锁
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

    // ── 步数数据处理（核心修复点）──────────────────────────────────────────
    // sensorHandler 回调只做纯内存计算；SharedPreferences 读写 + 通知更新
    // 全部派发到 serviceScope(Dispatchers.IO)，sensorHandler 立刻返回，
    // 避免任何磁盘 I/O 或 binder 调用阻塞后续 onSensorChanged 派发。

    private fun onStepDataChanged(totalSteps: Int) {
        // 仍在 sensorHandler 线程：纯内存计算（O(1)，不阻塞派发）
        val today = getTodayDateString()
        val newSteps: Int

        // 处理跨天逻辑（基于内存镜像，避免 sensorHandler 读 SP）
        if (lastRecordDate != today) {
            val cachedStart = dailyStartSteps
            if (cachedStart == -1 || totalSteps < cachedStart) {
                // 首次使用或设备重启
                dailyStartSteps = totalSteps
                lastRecordDate = today
                newSteps = 0
                Log.d(TAG, "首次启动/设备重启，设置今日起点: $totalSteps")
            } else {
                // 正常跨天：保留 lastRecordDate 一份用于持久化时写 yesterdaySteps
                // （昨天的步数持久化放到 IO 协程）
                val prevDateSnapshot = lastRecordDate
                dailyStartSteps = totalSteps
                lastRecordDate = today
                newSteps = 0
                Log.d(TAG, "新的一天开始，今日起点设为: $totalSteps, prevDate=$prevDateSnapshot")
            }
        } else {
            val cachedStart = dailyStartSteps
            newSteps = if (totalSteps >= cachedStart && cachedStart >= 0) {
                totalSteps - cachedStart
            } else {
                currentSteps  // 不更新，保持上次值
            }
        }

        // 写内存（@Volatile 字段，sensorHandler 单写；其他线程读安全）
        currentSteps = newSteps
        currentDistance = newSteps * 0.7f
        currentCalories = (newSteps * 0.04).toInt()
        currentActiveMinutes = (newSteps / 100).coerceAtMost(180)

        Log.d(TAG, "传感器数据: totalSteps=$totalSteps, 今日=$currentSteps, 卡路里=$currentCalories, 距离=$currentDistance")

        // 所有 IO 派发到 serviceScope，sensorHandler 立刻返回
        serviceScope.launch { persistStepData(today, totalSteps, newSteps) }
        serviceScope.launch { updateNotificationAsync() }
    }

    /**
     * 异步持久化（运行在 Dispatchers.IO）。
     * 跨天写昨日步数 + 当日起点 + 今日步数等所有 SP 操作在此完成，
     * sensorHandler 上的 onSensorChanged 派发回路不再触碰磁盘。
     */
    private suspend fun persistStepData(today: String, totalSteps: Int, newSteps: Int) {
        try {
            val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val ed = prefs.edit()
            val prevDate = prefs.getString("last_date", "") ?: ""
            if (prevDate != today) {
                val prevStart = prefs.getInt("daily_start_steps", -1)
                if (prevStart == -1 || totalSteps < prevStart) {
                    ed.putInt("daily_start_steps", totalSteps)
                } else if (prevDate.isNotEmpty()) {
                    val yesterdaySteps = (totalSteps - prevStart).coerceAtLeast(0)
                    ed.putInt("steps_$prevDate", yesterdaySteps)
                    Log.d(TAG, "保存昨天步数: steps_$prevDate = $yesterdaySteps")
                    ed.putInt("daily_start_steps", totalSteps)
                }
                ed.putInt("steps_$today", 0)
                ed.putString("last_date", today)
            } else {
                ed.putInt("steps_$today", newSteps)
            }
            ed.putInt(KEY_STEPS, newSteps)
            ed.putInt(KEY_CALORIES, (newSteps * 0.04).toInt())
            ed.putInt(KEY_ACTIVE_MINUTES, (newSteps / 100).coerceAtMost(180))
            ed.putFloat(KEY_DISTANCE, newSteps * 0.7f)
            ed.putLong(KEY_LAST_UPDATE, System.currentTimeMillis())
            ed.apply()
        } catch (e: Throwable) {
            Log.e(TAG, "持久化步数失败", e)
        }
    }

    /**
     * 异步通知更新（运行在 Dispatchers.IO）。
     * 从 @Volatile 内存字段构造快照再构建 Notification，binder 调用不再阻塞 sensorHandler。
     */
    private suspend fun updateNotificationAsync() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, createNotification(snapshotForNotification()))
        } catch (e: Throwable) {
            Log.e(TAG, "updateNotification 失败", e)
        }
    }

    /**
     * 通知快照：构造通知时从 @Volatile 字段拷贝一份，避免与 sensorHandler 上的写竞争。
     */
    private fun snapshotForNotification(): NotificationSnapshot = NotificationSnapshot(
        steps = currentSteps,
        stepGoal = currentStepGoal,
        calories = currentCalories,
        activeMinutes = currentActiveMinutes,
        distance = currentDistance
    )

    /** 通知数据快照（不可变，跨线程安全） */
    private data class NotificationSnapshot(
        val steps: Int,
        val stepGoal: Int,
        val calories: Int,
        val activeMinutes: Int,
        val distance: Float
    )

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

                // 定时刷新内存字段 + 更新通知（防止 onStepDataChanged 长时间没触发）
                // 已在 serviceScope(Dispatchers.IO) 中，可直接调用
                refreshFromPrefs()
                updateNotificationAsync()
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

    /**
     * 从 SharedPreferences 异步刷新所有内存字段（包括 lastRecordDate / dailyStartSteps），
     * 仅写 @Volatile 字段，sensorHandler 读安全。
     * 必须从 serviceScope(Dispatchers.IO) 调用，不可在主线程 / sensorHandler 上调用。
     */
    private suspend fun refreshFromPrefs() {
        try {
            val prefs = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            lastRecordDate = prefs.getString("last_date", "") ?: ""
            dailyStartSteps = prefs.getInt("daily_start_steps", -1)
            currentSteps = prefs.getInt(KEY_STEPS, 0)
            currentStepGoal = prefs.getInt(KEY_STEP_GOAL, DEFAULT_STEP_GOAL)
            currentCalories = prefs.getInt(KEY_CALORIES, 0)
            currentActiveMinutes = prefs.getInt(KEY_ACTIVE_MINUTES, 0)
            currentDistance = prefs.getFloat(KEY_DISTANCE, 0f)
            Log.d(TAG, "预热完成 lastRecordDate=$lastRecordDate daily_start=$dailyStartSteps")
        } catch (e: Throwable) {
            Log.e(TAG, "refreshFromPrefs 失败", e)
        }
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

    private fun createNotification(snapshot: NotificationSnapshot): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, FitnessAccountChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 全部从快照读取，函数无 IO、无外部状态读写，跨线程安全
        val steps = snapshot.steps
        val stepGoal = snapshot.stepGoal
        val calories = snapshot.calories
        val activeMinutes = snapshot.activeMinutes
        val distance = snapshot.distance

        // 格式化时间
        val hours = activeMinutes / 60
        val minutes = activeMinutes % 60
        val timeStr = if (hours > 0) {
            "${hours}时${minutes}分"
        } else {
            "${minutes}分钟"
        }

        // 格式化距离
        val distanceKm = String.format("%.2f", distance / 1000)

        // 两行显示：步数和时间一行，卡路里和距离一行
        val line1 = "步数: $steps/$stepGoal    时间: $timeStr"
        val line2 = "卡路里: ${calories}kcal    距离: ${distanceKm}km"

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
        notificationManager.notify(NOTIFICATION_ID, createNotification(snapshotForNotification()))
    }
}
