package com.example.chat.infra.scheduler.trigger

import android.content.Context
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.chat.infra.worker.DailyItineraryGeneratorWorker
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 每日行程自动生成调度器
 * 使用 WorkManager 每天定时（早上6:00）为所有 AI 角色生成行程
 */
object DailyItineraryScheduler {

    private const val TAG = "DailyItineraryScheduler"
    private const val WORK_NAME = "daily_ai_itinerary_generation"

    /**
     * 调度每日行程生成任务
     * 会在每天早上 6:00 执行
     */
    fun schedule(context: Context) {
        Log.d(TAG, "Scheduling daily AI itinerary generation")

        // 计算距离明天早上 6:00 的时间
        val initialDelay = calculateInitialDelayTo6AM()

        Log.d(TAG, "Initial delay to 6AM: ${initialDelay / (1000 * 60 * 60)} hours")

        // 创建每日定时工作请求
        val dailyWorkRequest = PeriodicWorkRequestBuilder<DailyItineraryGeneratorWorker>(
            1, TimeUnit.DAYS  // 每天执行一次
        )
            .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
            .build()

        // 入队，使用 KEEP 策略避免重复调度
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,  // 如果已存在则保持现有调度
            dailyWorkRequest
        )

        Log.d(TAG, "Daily AI itinerary generation scheduled successfully")
    }

    /**
     * 取消每日行程生成调度
     */
    fun cancel(context: Context) {
        Log.d(TAG, "Cancelling daily AI itinerary generation")
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /**
     * 计算距离明天早上 6:00 的毫秒数
     * 如果当前时间已经过了今天的 6:00，则返回距离明天 6:00 的时间
     */
    private fun calculateInitialDelayTo6AM(): Long {
        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 6)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)

            // 如果已经过了今天6:00，则设置为明天6:00
            if (before(now)) {
                add(Calendar.DAY_OF_MONTH, 1)
            }
        }

        return target.timeInMillis - now.timeInMillis
    }
}