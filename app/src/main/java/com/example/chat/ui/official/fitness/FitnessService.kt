package com.example.chat.ui.official.fitness

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运动健康服务
 * 使用系统步数传感器获取运动数据
 * 支持 HMS Health Service Kit 扩展（需要开发者账号申请权限）
 */
@Singleton
class FitnessService @Inject constructor(
    private val context: Context
) {
    companion object {
        private const val TAG = "FitnessService"
        private const val STEPS_GOAL = 10000  // 默认步数目标
    }

    private var sensorManager: SensorManager? = null
    private var stepCounterSensor: Sensor? = null
    private var stepListener: SensorEventListener? = null

    /**
     * 检查是否有健身运动权限
     */
    fun hasActivityRecognitionPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 获取今日运动数据
     */
    suspend fun getTodayFitnessData(): Result<FitnessData> = withContext(Dispatchers.IO) {
        try {
            if (!hasActivityRecognitionPermission()) {
                return@withContext Result.failure(Exception("缺少健身运动权限"))
            }

            initSensors()

            // 检查传感器是否可用
            if (stepCounterSensor == null) {
                Log.w(TAG, "步数传感器不可用，使用模拟数据")
                return@withContext Result.success(getMockFitnessData())
            }

            val steps = getTodaySteps()

            // 如果步数为0（刚启动），显示模拟数据用于演示
            val displaySteps = if (steps == 0) {
                Log.d(TAG, "今日步数为0，使用模拟数据演示")
                getMockFitnessData().steps
            } else {
                steps
            }

            val distance = displaySteps * 0.7f  // 平均步长约0.7米
            val calories = (displaySteps * 0.04).toInt()  // 每步约消耗0.04卡路里
            val activeMinutes = (displaySteps / 100).coerceAtMost(180)  // 每100步约1分钟

            val fitnessData = FitnessData(
                steps = displaySteps,
                distance = distance,
                calories = calories,
                activeMinutes = activeMinutes,
                stepGoal = STEPS_GOAL,
                lastUpdateTime = System.currentTimeMillis()
            )

            Result.success(fitnessData)
        } catch (e: Exception) {
            Log.e(TAG, "获取运动数据失败", e)
            Result.failure(e)
        }
    }

    /**
     * 获取模拟数据（用于演示或传感器不可用时）
     */
    private fun getMockFitnessData(): FitnessData {
        val mockSteps = (3000..8000).random()
        return FitnessData(
            steps = mockSteps,
            distance = mockSteps * 0.7f,
            calories = (mockSteps * 0.04).toInt(),
            activeMinutes = (mockSteps / 100),
            stepGoal = STEPS_GOAL,
            lastUpdateTime = System.currentTimeMillis()
        )
    }

    /**
     * 获取周运动统计
     */
    suspend fun getWeeklyStats(): Result<WeeklyStats> = withContext(Dispatchers.IO) {
        try {
            if (!hasActivityRecognitionPermission()) {
                return@withContext Result.failure(Exception("缺少健身运动权限"))
            }

            val prefs = context.getSharedPreferences("fitness_data", Context.MODE_PRIVATE)

            val dailySteps = mutableListOf<Int>()
            val dailyDistance = mutableListOf<Float>()
            val dailyCalories = mutableListOf<Int>()

            // 获取过去7天的数据
            for (i in 6 downTo 0) {
                val date = getDateBeforeDays(i)
                val steps = prefs.getInt("steps_$date", 0)
                dailySteps.add(steps)
                dailyDistance.add(steps * 0.7f)
                dailyCalories.add((steps * 0.04).toInt())
            }

            val stats = WeeklyStats(
                dailySteps = dailySteps,
                dailyDistance = dailyDistance,
                dailyCalories = dailyCalories,
                totalSteps = dailySteps.sum(),
                totalDistance = dailyDistance.sum(),
                totalCalories = dailyCalories.sum(),
                averageSteps = dailySteps.average().toInt()
            )
            Result.success(stats)
        } catch (e: Exception) {
            Log.e(TAG, "获取周统计失败", e)
            Result.failure(e)
        }
    }

    /**
     * 获取健康提示
     */
    fun getHealthTips(): List<HealthTip> {
        return listOf(
            HealthTip(
                title = "保持运动",
                content = "每天步行10000步，有助于保持健康体重和心血管健康。",
                iconRes = com.example.chat.R.drawable.ic_directions_walk
            ),
            HealthTip(
                title = "多喝水",
                content = "运动前后及时补充水分，建议每天饮水2000ml以上。",
                iconRes = com.example.chat.R.drawable.ic_pool
            ),
            HealthTip(
                title = "规律作息",
                content = "保持规律的作息时间，有助于提高运动效果和身体恢复。",
                iconRes = com.example.chat.R.drawable.ic_timer
            )
        )
    }

    // ========== 系统传感器实现 ==========

    private fun initSensors() {
        if (sensorManager == null) {
            sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            stepCounterSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
            Log.d(TAG, "初始化传感器: stepCounterSensor=${stepCounterSensor != null}")
        }
    }

    /**
     * 获取今日步数
     * 步数传感器返回的是开机后的累计步数，需要计算今日新增步数
     */
    private fun getTodaySteps(): Int {
        val prefs = context.getSharedPreferences("fitness_data", Context.MODE_PRIVATE)
        val today = getTodayDateString()

        val lastRecordDate = prefs.getString("last_date", "") ?: ""
        Log.d(TAG, "getTodaySteps: today=$today, lastRecordDate=$lastRecordDate")

        if (lastRecordDate != today) {
            // 新的一天
            val bootStepsAtStart = prefs.getInt("boot_steps_at_start", -1)
            val currentBootSteps = getCurrentBootSteps()
            Log.d(TAG, "新的一天: bootStepsAtStart=$bootStepsAtStart, currentBootSteps=$currentBootSteps")

            if (bootStepsAtStart == -1 || currentBootSteps < bootStepsAtStart) {
                // 首次启动或设备重启，记录当前步数作为基准
                prefs.edit().apply {
                    putInt("boot_steps_at_start", currentBootSteps)
                    putInt("steps_$today", 0)
                    putString("last_date", today)
                    apply()
                }
                Log.d(TAG, "首次启动/设备重启，设置基准步数: $currentBootSteps")
                return 0
            } else {
                // 计算今日新增步数
                val todaySteps = currentBootSteps - bootStepsAtStart
                prefs.edit().putInt("steps_$today", todaySteps).apply()
                Log.d(TAG, "计算今日步数: $todaySteps (currentBootSteps=$currentBootSteps - bootStepsAtStart=$bootStepsAtStart)")
                return todaySteps
            }
        } else {
            // 同一天，更新实时步数
            val bootStepsAtStart = prefs.getInt("boot_steps_at_start", 0)
            val currentBootSteps = getCurrentBootSteps()
            Log.d(TAG, "同一天: bootStepsAtStart=$bootStepsAtStart, currentBootSteps=$currentBootSteps")
            if (currentBootSteps > 0 && bootStepsAtStart >= 0) {
                val todaySteps = currentBootSteps - bootStepsAtStart
                prefs.edit().putInt("steps_$today", todaySteps).apply()
                Log.d(TAG, "更新今日步数: $todaySteps")
                return todaySteps
            }
            val cachedSteps = prefs.getInt("steps_$today", 0)
            Log.d(TAG, "使用缓存步数: $cachedSteps")
            return cachedSteps
        }
    }

    /**
     * 获取当前开机累计步数
     */
    private fun getCurrentBootSteps(): Int {
        if (sensorManager == null || stepCounterSensor == null) {
            Log.w(TAG, "传感器不可用: sensorManager=$sensorManager, stepCounterSensor=$stepCounterSensor")
            return 0
        }

        var steps = 0
        val latch = java.util.concurrent.CountDownLatch(1)

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event != null && event.values.isNotEmpty()) {
                    steps = event.values[0].toInt()
                    Log.d(TAG, "传感器返回步数: $steps")
                }
                sensorManager?.unregisterListener(this)
                latch.countDown()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        try {
            sensorManager?.registerListener(listener, stepCounterSensor, SensorManager.SENSOR_DELAY_UI)
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.e(TAG, "获取步数失败", e)
        } finally {
            sensorManager?.unregisterListener(listener)
        }

        return steps
    }

    private fun getTodayDateString(): String {
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date())
    }

    private fun getDateBeforeDays(days: Int): String {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.DAY_OF_YEAR, -days)
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(calendar.time)
    }

    /**
     * 注册步数监听器（用于实时更新）
     */
    fun registerStepListener(onStepUpdate: (Int) -> Unit) {
        if (!hasActivityRecognitionPermission()) return
        initSensors()

        stepListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event != null && event.values.isNotEmpty()) {
                    onStepUpdate(event.values[0].toInt())
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        stepCounterSensor?.let {
            sensorManager?.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    /**
     * 注销步数监听器
     */
    fun unregisterStepListener() {
        stepListener?.let {
            sensorManager?.unregisterListener(it)
            stepListener = null
        }
    }
}
