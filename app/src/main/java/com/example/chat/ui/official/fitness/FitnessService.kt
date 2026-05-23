package com.example.chat.ui.official.fitness

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.infra.service.fitness.FitnessNotificationService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运动健康服务
 * 数据由 FitnessNotificationService 前台服务通过传感器实时更新
 * 本服务仅从 SharedPreferences 读取数据，不直接操作传感器
 */
@Singleton
class FitnessService @Inject constructor(
    private val context: Context
) {
    companion object {
        private const val TAG = "FitnessService"
        private const val STEPS_GOAL = 10000  // 默认步数目标
    }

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
     * 直接从 SharedPreferences 读取，由 FitnessNotificationService 实时更新
     */
    suspend fun getTodayFitnessData(): Result<FitnessData> = withContext(Dispatchers.IO) {
        try {
            if (!hasActivityRecognitionPermission()) {
                return@withContext Result.failure(Exception("缺少健身运动权限"))
            }

            // 直接从 SharedPreferences 读取数据
            val prefs = context.getSharedPreferences(FitnessNotificationService.PREF_NAME, Context.MODE_PRIVATE)
            val steps = prefs.getInt(FitnessNotificationService.KEY_STEPS, 0)
            val stepGoal = prefs.getInt(FitnessNotificationService.KEY_STEP_GOAL, STEPS_GOAL)
            val calories = prefs.getInt(FitnessNotificationService.KEY_CALORIES, 0)
            val activeMinutes = prefs.getInt(FitnessNotificationService.KEY_ACTIVE_MINUTES, 0)
            val distance = prefs.getFloat(FitnessNotificationService.KEY_DISTANCE, 0f)
            val lastUpdate = prefs.getLong(FitnessNotificationService.KEY_LAST_UPDATE, 0L)

            Log.d(TAG, "读取运动数据: steps=$steps, calories=$calories, distance=$distance")

            val fitnessData = FitnessData(
                steps = steps,
                distance = distance,
                calories = calories,
                activeMinutes = activeMinutes,
                stepGoal = stepGoal,
                lastUpdateTime = lastUpdate
            )

            Result.success(fitnessData)
        } catch (e: Exception) {
            Log.e(TAG, "获取运动数据失败", e)
            Result.failure(e)
        }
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

            // 使用与 FitnessNotificationService 相同的 SharedPreferences
            val prefs = context.getSharedPreferences(FitnessNotificationService.PREF_NAME, Context.MODE_PRIVATE)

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

    private fun getDateBeforeDays(days: Int): String {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.DAY_OF_YEAR, -days)
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(calendar.time)
    }
}
