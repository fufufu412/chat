package com.example.chat.infra.localtool.tools

import android.content.Context
import android.util.Log
import com.example.chat.ChatApplication
import com.example.chat.core.task.TaskRuleConfig
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.localtool.anno.ToolParam
import com.example.chat.infra.scheduler.trigger.TaskScheduler
import com.example.chat.infra.storage.ActionType
import com.example.chat.infra.storage.TriggerType
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * 定时任务工具类
 * 提供创建定时提醒的功能
 * 注意：所有方法都是 suspend 函数，避免阻塞调用线程
 */
class ScheduleTool(private val context: Context) {

    companion object {
        private const val TAG = "ScheduleTool"
    }

    private val gson = Gson()

    /**
     * 创建一次性提醒
     * @param title 提醒标题
     * @param triggerTime 触发时间，ISO8601格式 (yyyy-MM-ddTHH:mm:ss) 或时间戳毫秒
     * @param prompt 提醒触发时要执行的提示词
     * @param description 提醒描述（可选）
     * @param isRecurring 是否重复执行（默认 false，执行一次后结束）
     * @return 创建结果
     */
    @JvmOverloads
    suspend fun createOneTimeReminder(
        @ToolParam("title") title: String,
        @ToolParam("triggerTime") triggerTime: String,
        @ToolParam("prompt") prompt: String,
        @ToolParam("description", defaultValue = "") description: String? = null,
        @ToolParam("isRecurring", defaultValue = "false") isRecurring: Boolean = false
    ): Map<String, Any> = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext mapOf(
                    "success" to false,
                    "error" to "TaskRuleManager not available"
                )

            // 解析触发时间
            val triggerTimestamp = parseTriggerTime(triggerTime) ?: return@withContext mapOf(
                "success" to false,
                "error" to "Invalid trigger time format: $triggerTime. Use ISO8601 (yyyy-MM-ddTHH:mm:ss) or timestamp in milliseconds"
            )

            // 验证时间是否在未来
            if (triggerTimestamp <= System.currentTimeMillis()) {
                return@withContext mapOf(
                    "success" to false,
                    "error" to "Trigger time must be in the future"
                )
            }

            // 创建 CRON 类型的触发配置（一次性）
            val calendar = Calendar.getInstance().apply {
                timeInMillis = triggerTimestamp
            }
            val minute = calendar.get(Calendar.MINUTE)
            val hour = calendar.get(Calendar.HOUR_OF_DAY)
            val dayOfMonth = calendar.get(Calendar.DAY_OF_MONTH)
            val month = calendar.get(Calendar.MONTH) + 1

            // 使用 CRON 表达式：分钟 小时 日 月 *
            val cronExpression = "$minute $hour $dayOfMonth $month *"

            val triggerConfig = gson.toJson(mapOf(
                "expression" to cronExpression,
                "oneTime" to true
            ))

            // 创建 LLM 查询动作配置 - 增强 prompt 为完整的提醒格式
            val enhancedPrompt = "提醒用户：$prompt。请以温柔的女友语气简短提醒用户，2-3句话即可，语气要自然亲切。"
            val actionConfig = gson.toJson(mapOf(
                "promptTemplate" to enhancedPrompt
            ))

            // 获取当前角色ID
            val roleId = getCurrentRoleId()

            val config = TaskRuleConfig(
                roleId = roleId,
                name = title,
                description = description ?: title,
                triggerType = TriggerType.CRON,
                triggerConfig = triggerConfig,
                actionType = ActionType.LLM_QUERY,
                actionConfig = actionConfig,
                isRecurring = isRecurring
            )

            val rule = taskRuleManager.createRule(config)

            // 调度任务并更新触发时间
            val taskScheduler = TaskScheduler(context)
            taskScheduler.scheduleOneTime(rule, triggerTimestamp)
            taskRuleManager.updateTriggerTimes(rule.id, 0, triggerTimestamp)

            Log.i(TAG, "Created one-time reminder: ${rule.id} at $triggerTime")

            mapOf(
                "success" to true,
                "ruleId" to rule.id,
                "title" to title,
                "triggerTime" to triggerTimestamp,
                "message" to "已创建提醒：$title，将在 ${formatTime(triggerTimestamp)} 触发"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create one-time reminder", e)
            mapOf(
                "success" to false,
                "error" to (e.message ?: "Unknown error")
            )
        }
    }

    /**
     * 创建每日提醒
     * @param title 提醒标题
     * @param times 触发时间列表，格式为 "HH:mm"，如 ["08:30", "18:00"]
     * @param prompt 提醒触发时要执行的提示词
     * @param description 提醒描述（可选）
     * @param isRecurring 是否重复执行（默认 true）
     * @return 创建结果
     */
    @JvmOverloads
    suspend fun createDailyReminder(
        @ToolParam("title") title: String,
        @ToolParam("times") times: List<String>,
        @ToolParam("prompt") prompt: String,
        @ToolParam("description", defaultValue = "") description: String? = null,
        @ToolParam("isRecurring", defaultValue = "true") isRecurring: Boolean = true
    ): Map<String, Any> = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext mapOf(
                    "success" to false,
                    "error" to "TaskRuleManager not available"
                )

            // 验证时间格式
            val validTimes = times.filter { isValidTimeFormat(it) }
            if (validTimes.isEmpty()) {
                return@withContext mapOf(
                    "success" to false,
                    "error" to "No valid times provided. Use HH:mm format (e.g., 08:30)"
                )
            }

            val triggerConfig = gson.toJson(mapOf(
                "times" to validTimes
            ))

            // 创建 LLM 查询动作配置 - 增强 prompt 为完整的提醒格式
            val enhancedPrompt = "提醒用户：$prompt。请以温柔的女友语气简短提醒用户，2-3句话即可，语气要自然亲切。"
            val actionConfig = gson.toJson(mapOf(
                "promptTemplate" to enhancedPrompt
            ))

            // 获取当前角色ID
            val roleId = getCurrentRoleId()

            val config = TaskRuleConfig(
                roleId = roleId,
                name = title,
                description = description ?: title,
                triggerType = TriggerType.SPECIFIC_TIME,
                triggerConfig = triggerConfig,
                actionType = ActionType.LLM_QUERY,
                actionConfig = actionConfig,
                isRecurring = isRecurring
            )

            val rule = taskRuleManager.createRule(config)

            // 调度任务并更新触发时间
            val taskScheduler = TaskScheduler(context)
            val nextTrigger = taskScheduler.calculateNextTriggerTime(rule)
            if (nextTrigger != null) {
                taskScheduler.scheduleOneTime(rule, nextTrigger)
                taskRuleManager.updateTriggerTimes(rule.id, 0, nextTrigger)
            }

            Log.i(TAG, "Created daily reminder: ${rule.id} at times: $validTimes")

            mapOf(
                "success" to true,
                "ruleId" to rule.id,
                "title" to title,
                "times" to validTimes,
                "message" to "已创建每日提醒：$title，将在 ${validTimes.joinToString(", ")} 触发"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create daily reminder", e)
            mapOf(
                "success" to false,
                "error" to (e.message ?: "Unknown error")
            )
        }
    }

    /**
     * 创建间隔提醒
     * @param title 提醒标题
     * @param intervalMinutes 间隔分钟数
     * @param prompt 提醒触发时要执行的提示词
     * @param description 提醒描述（可选）
     * @param isRecurring 是否重复执行（默认 true）
     * @return 创建结果
     */
    @JvmOverloads
    suspend fun createIntervalReminder(
        @ToolParam("title") title: String,
        @ToolParam("intervalMinutes") intervalMinutes: Int,
        @ToolParam("prompt") prompt: String,
        @ToolParam("description") description: String? = null,
        @ToolParam("isRecurring") isRecurring: Boolean = true
    ): Map<String, Any> = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext mapOf(
                    "success" to false,
                    "error" to "TaskRuleManager not available"
                )

            if (intervalMinutes < 1) {
                return@withContext mapOf(
                    "success" to false,
                    "error" to "Interval must be at least 1 minute"
                )
            }

            val triggerConfig = gson.toJson(mapOf(
                "intervalMinutes" to intervalMinutes
            ))

            // 创建 LLM 查询动作配置 - 增强 prompt 为完整的提醒格式
            val enhancedPrompt = "提醒用户：$prompt。请以温柔的女友语气简短提醒用户，2-3句话即可，语气要自然亲切。"
            val actionConfig = gson.toJson(mapOf(
                "promptTemplate" to enhancedPrompt
            ))

            // 获取当前角色ID
            val roleId = getCurrentRoleId()

            val config = TaskRuleConfig(
                roleId = roleId,
                name = title,
                description = description ?: title,
                triggerType = TriggerType.INTERVAL,
                triggerConfig = triggerConfig,
                actionType = ActionType.LLM_QUERY,
                actionConfig = actionConfig,
                isRecurring = isRecurring
            )

            val rule = taskRuleManager.createRule(config)

            // 调度任务并更新触发时间
            val taskScheduler = TaskScheduler(context)
            val triggerTime = System.currentTimeMillis() + intervalMinutes * 60 * 1000L
            taskScheduler.scheduleOneTime(rule, triggerTime)
            taskRuleManager.updateTriggerTimes(rule.id, 0, triggerTime)

            Log.i(TAG, "Created interval reminder: ${rule.id} every $intervalMinutes minutes, recurring: $isRecurring")

            mapOf(
                "success" to true,
                "ruleId" to rule.id,
                "title" to title,
                "intervalMinutes" to intervalMinutes,
                "message" to "已创建间隔提醒：$title，每隔 $intervalMinutes 分钟触发"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create interval reminder", e)
            mapOf(
                "success" to false,
                "error" to (e.message ?: "Unknown error")
            )
        }
    }

    /**
     * 取消提醒
     * @param ruleId 规则ID
     * @return 取消结果
     */
    suspend fun cancelReminder(@ToolParam("ruleId") ruleId: String): Map<String, Any> = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext mapOf(
                    "success" to false,
                    "error" to "TaskRuleManager not available"
                )

            val success = taskRuleManager.deleteRule(ruleId)

            if (success) {
                // 取消调度
                val taskScheduler = TaskScheduler(context)
                taskScheduler.cancelSchedule(ruleId)

                Log.i(TAG, "Cancelled reminder: $ruleId")
                mapOf(
                    "success" to true,
                    "message" to "已取消提醒"
                )
            } else {
                mapOf(
                    "success" to false,
                    "error" to "Reminder not found: $ruleId"
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel reminder", e)
            mapOf(
                "success" to false,
                "error" to (e.message ?: "Unknown error")
            )
        }
    }

    // ========== 辅助方法 ==========

    private fun getTaskRuleManager(): TaskRuleManager? {
        return ChatApplication.getTaskRuleManager()
    }

    private fun getCurrentRoleId(): String {
        return try {
            ChatApplication.getRoleManager()?.getActiveRole()?.id ?: "default"
        } catch (e: Exception) {
            "default"
        }
    }

    /**
     * 解析触发时间
     * 支持：ISO8601格式 或 时间戳毫秒
     */
    private fun parseTriggerTime(timeStr: String): Long? {
        return try {
            // 尝试解析为时间戳
            timeStr.toLongOrNull()?.let { return it }

            // 尝试解析 ISO8601 格式
            // 支持格式：yyyy-MM-ddTHH:mm:ss
            val formats = listOf(
                java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME,
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            )

            for (format in formats) {
                try {
                    val localDateTime = java.time.LocalDateTime.parse(timeStr, format)
                    return localDateTime.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                } catch (e: Exception) {
                    // 继续尝试下一个格式
                }
            }

            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 验证时间格式是否为 HH:mm
     */
    private fun isValidTimeFormat(time: String): Boolean {
        return try {
            val parts = time.split(":")
            if (parts.size != 2) return false
            val hour = parts[0].toInt()
            val minute = parts[1].toInt()
            hour in 0..23 && minute in 0..59
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 格式化时间显示
     */
    private fun formatTime(timestamp: Long): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        return sdf.format(java.util.Date(timestamp))
    }
}