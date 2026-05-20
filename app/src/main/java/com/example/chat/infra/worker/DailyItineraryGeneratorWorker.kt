package com.example.chat.infra.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.scheduler.executor.AIAgentItineraryGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Worker for daily AI itinerary generation.
 * Runs at 6:00 AM every day to generate daily itineraries for all AI roles.
 *
 * TODO: 使用 Hilt Worker 注入依赖
 * 当前通过 unsafe cast 获取 AIAgentItineraryHolder，如果 Application 未实现该接口会静默失败
 * 应该使用 @HiltWorker 和 @AssistedInject 进行依赖注入
 */
class DailyItineraryGeneratorWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "DailyItineraryGenWorker"
        const val WORK_NAME = "daily_itinerary_generation"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "Starting daily AI itinerary generation")

            // Get dependencies from application context
            // TODO: Replace with Hilt Worker injection for better type safety
            val holder = applicationContext as? AIAgentItineraryHolder
            if (holder == null) {
                Log.e(TAG, "Application does not implement AIAgentItineraryHolder")
                return@withContext Result.failure()
            }

            // 检查自动生成设置是否仍然启用
            val prefs = applicationContext.getSharedPreferences("chat_prefs", android.content.Context.MODE_PRIVATE)
            val isEnabled = prefs.getBoolean("ai_daily_itinerary_enabled", false)
            if (!isEnabled) {
                Log.d(TAG, "AI daily itinerary generation is disabled, skipping")
                return@withContext Result.success() // 返回成功，不需要重试
            }

            val generator = holder.aiAgentItineraryGenerator
            val roleManager = holder.roleManager

            // Get today's date
            val today = LocalDate.now()

            // Get all roles, excluding official accounts
            val allRoles = roleManager.listRoles().filter { !it.isOfficialAccount }

            var successCount = 0
            var failCount = 0

            for (role in allRoles) {
                try {
                    Log.d(TAG, "Generating itinerary for role: ${role.name} (${role.id})")

                    val result = generator.generateDailyItineraryForRole(role.id, today)

                    if (result.success) {
                        Log.d(TAG, "Successfully generated ${result.itemsGenerated} items for ${role.name}")
                        successCount++
                    } else {
                        Log.e(TAG, "Failed to generate itinerary for ${role.name}: ${result.error}")
                        failCount++
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Exception generating itinerary for ${role.name}: ${e.message}", e)
                    failCount++
                }
            }

            Log.d(TAG, "Daily itinerary generation completed. Success: $successCount, Failed: $failCount")

            // Return success if at least some roles were processed
            if (successCount > 0) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Daily itinerary generation failed: ${e.message}", e)
            Result.retry()
        }
    }
}

/**
 * Interface to hold AI itinerary generator dependencies for Worker
 */
interface AIAgentItineraryHolder {
    val aiAgentItineraryGenerator: AIAgentItineraryGenerator
    val roleManager: RoleManager
}