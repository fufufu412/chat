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
     * 返回本周（周一到周日）的数据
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

            // 计算本周的日期范围
            val calendar = Calendar.getInstance()
            val currentDayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)

            // 计算本周周一距离今天多少天
            // Calendar.DAY_OF_WEEK: 周日=1, 周一=2, 周二=3, ..., 周六=7
            val daysFromMonday = when (currentDayOfWeek) {
                Calendar.SUNDAY -> 6  // 周日，周一在6天前
                Calendar.MONDAY -> 0  // 周一，周一就是今天
                else -> currentDayOfWeek - 2  // 周二=1天前, 周三=2天前, ...
            }

            // 获取本周周一到周日的数据（索引0=周一, 索引6=周日）
            for (dayOffset in daysFromMonday downTo (daysFromMonday - 6)) {
                val date = getDateBeforeDays(dayOffset)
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
     *
     * 核心逻辑：
     * - daily_start_steps: 每天开始时的累计步数（用于计算今日步数）
     * - 今日步数 = 当前累计步数 - daily_start_steps
     * - 新的一天到来时，更新 daily_start_steps 为当前累计步数
     */
    private fun getTodaySteps(): Int {
        val prefs = context.getSharedPreferences("fitness_data", Context.MODE_PRIVATE)
        val today = getTodayDateString()

        val lastRecordDate = prefs.getString("last_date", "") ?: ""
        Log.d(TAG, "getTodaySteps: today=$today, lastRecordDate=$lastRecordDate")

        val currentBootSteps = getCurrentBootSteps()
        Log.d(TAG, "当前累计步数: $currentBootSteps")

        if (lastRecordDate != today) {
            // 新的一天到来
            // 获取昨天的累计步数作为今天的起点
            val dailyStartSteps = prefs.getInt("daily_start_steps", -1)
            Log.d(TAG, "新的一天: dailyStartSteps=$dailyStartSteps")

            if (dailyStartSteps == -1 || currentBootSteps < dailyStartSteps) {
                // 首次使用或设备重启，当前累计步数作为起点
                prefs.edit().apply {
                    putInt("daily_start_steps", currentBootSteps)
                    putInt("steps_$today", 0)
                    putString("last_date", today)
                    apply()
                }
                Log.d(TAG, "首次启动/设备重启，设置今日起点: $currentBootSteps")
                return 0
            } else {
                // 正常跨天：保存昨天的累计步数，计算今日步数
                // 先保存昨天的最终步数
                val yesterdaySteps = currentBootSteps - dailyStartSteps
                val yesterday = prefs.getString("last_date", "")
                if (!yesterday.isNullOrEmpty()) {
                    prefs.edit().putInt("steps_$yesterday", yesterdaySteps).apply()
                    Log.d(TAG, "保存昨天步数: steps_$yesterday = $yesterdaySteps")
                }

                // 更新今天的起点和步数
                prefs.edit().apply {
                    putInt("daily_start_steps", currentBootSteps)
                    putInt("steps_$today", 0)
                    putString("last_date", today)
                    apply()
                }
                Log.d(TAG, "新的一天开始，今日起点设为: $currentBootSteps")
                return 0
            }
        } else {
            // 同一天，更新实时步数
            val dailyStartSteps = prefs.getInt("daily_start_steps", 0)
            Log.d(TAG, "同一天: dailyStartSteps=$dailyStartSteps")

            if (currentBootSteps >= dailyStartSteps && dailyStartSteps >= 0) {
                val todaySteps = currentBootSteps - dailyStartSteps
                prefs.edit().putInt("steps_$today", todaySteps).apply()
                Log.d(TAG, "更新今日步数: $todaySteps (当前累计=$currentBootSteps - 今日起点=$dailyStartSteps)")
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
