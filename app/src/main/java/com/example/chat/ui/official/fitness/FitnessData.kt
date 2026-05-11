package com.example.chat.ui.official.fitness

/**
 * 运动健康数据模型
 */
data class FitnessData(
    val steps: Int = 0,                    // 今日步数
    val distance: Float = 0f,              // 今日距离（米）
    val calories: Int = 0,                 // 今日消耗卡路里
    val activeMinutes: Int = 0,            // 活动时长（分钟）
    val stepGoal: Int = 10000,             // 步数目标
    val lastUpdateTime: Long = System.currentTimeMillis()
)

/**
 * 运动记录
 */
data class ActivityRecord(
    val id: String,
    val type: ActivityType,
    val startTime: Long,
    val duration: Int,          // 分钟
    val distance: Float = 0f,   // 米
    val calories: Int,
    val steps: Int = 0
)

/**
 * 运动类型
 */
enum class ActivityType(val displayName: String, val iconRes: Int) {
    WALKING("步行", com.example.chat.R.drawable.ic_directions_walk),
    RUNNING("跑步", com.example.chat.R.drawable.ic_directions_run),
    CYCLING("骑行", com.example.chat.R.drawable.ic_directions_bike),
    SWIMMING("游泳", com.example.chat.R.drawable.ic_pool)
}

/**
 * 周运动统计
 */
data class WeeklyStats(
    val dailySteps: List<Int>,      // 7天步数
    val dailyDistance: List<Float>, // 7天距离
    val dailyCalories: List<Int>,   // 7天卡路里
    val totalSteps: Int,
    val totalDistance: Float,
    val totalCalories: Int,
    val averageSteps: Int
)

/**
 * 健康提示
 */
data class HealthTip(
    val title: String,
    val content: String,
    val iconRes: Int
)
