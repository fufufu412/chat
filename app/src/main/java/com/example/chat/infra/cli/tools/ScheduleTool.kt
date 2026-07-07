package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.ChatApplication
import com.example.chat.core.agent.tool.ToolStructuredResult
import com.example.chat.core.task.TaskRuleConfig
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.core.protocol.local.LocalUIResources
import com.example.chat.annotations.ToolParam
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
 *
 * 所有方法返回 [ScheduleToolResult]（实现 [ToolStructuredResult]）。
 * MCP App UI 触发由 @ToolMethod(mcpAppUri="...") 注解声明，
 * ToolExecutor + McpAppInterceptor 根据注解元数据自动处理，
 * Tool 层不关心 UI 渲染逻辑。
 */
@Tool(name = "ScheduleTool", category = "定时提醒")
class ScheduleTool(private val context: Context) {

    companion object {
        private const val TAG = "ScheduleTool"
    }

    private val gson = Gson()

    /**
     * ScheduleTool 的结构化结果包装：
     * - [userMessage] 进入 LLM Observation（替代原 Map.toString()）
     * - [structured] 进入 LLM 结构化字段（供 {{stepN.output.<field>}} 占位符）
     * - [extra] 系统内部元数据（不含 uiResourceUri——UI 触发由注解声明）
     */
    data class ScheduleToolResult(
        override val userMessage: String,
        override val structured: Map<String, Any?> = emptyMap(),
        override val extra: Map<String, Any?> = emptyMap()
    ) : ToolStructuredResult

    /**
     * 构造成功结果（不含 UI 资源声明）。
     * UI 触发由 @ToolMethod(mcpAppUri="...") 注解负责，Tool 返回值不关心。
     */
    private fun successResult(message: String, structured: Map<String, Any?>): ScheduleToolResult =
        ScheduleToolResult(
            userMessage = message,
            structured = structured,
            extra = emptyMap()
        )

    /**
     * 构造失败结果
     */
    private fun errorResult(errorMessage: String): ScheduleToolResult =
        ScheduleToolResult(
            userMessage = "错误: $errorMessage",
            structured = mapOf("success" to false, "error" to errorMessage),
            extra = emptyMap()
        )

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
    @ToolMethod(title = "创建提醒", description = "创建单次定时提醒，到时间后向用户发送消息", mcpAppUri = LocalUIResources.SCHEDULE)
    suspend fun createOneTimeReminder(
        @ToolParam("title", description = "提醒标题") title: String,
        @ToolParam("triggerTime", description = "触发时间，ISO8601格式(yyyy-MM-ddTHH:mm:ss)或毫秒时间戳") triggerTime: String,
        @ToolParam("prompt", description = "提醒触发时发送给用户的消息内容") prompt: String,
        @ToolParam("description", defaultValue = "", description = "提醒详细描述") description: String? = null,
        @ToolParam("isRecurring", defaultValue = "false", description = "是否重复提醒") isRecurring: Boolean = false
    ): ScheduleToolResult = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext errorResult("TaskRuleManager not available")

            // 解析触发时间
            val triggerTimestamp = parseTriggerTime(triggerTime) ?: return@withContext errorResult(
                "Invalid trigger time format: $triggerTime. Use ISO8601 (yyyy-MM-ddTHH:mm:ss) or timestamp in milliseconds"
            )

            // 验证时间是否在未来
            if (triggerTimestamp <= System.currentTimeMillis()) {
                return@withContext errorResult("Trigger time must be in the future")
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

            successResult(
                message = "已创建提醒：$title，将在 ${formatTime(triggerTimestamp)} 触发",
                structured = mapOf(
                    "success" to true,
                    "ruleId" to rule.id,
                    "title" to title,
                    "description" to (description ?: title),
                    "triggerType" to TriggerType.CRON.name,
                    "triggerInfo" to parseTriggerInfo(TriggerType.CRON.name, triggerConfig),
                    "isRecurring" to isRecurring,
                    "isEnabled" to true,
                    "createdAt" to rule.createdAt,
                    "nextTriggerTime" to formatTime(triggerTimestamp)
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create one-time reminder", e)
            errorResult(e.message ?: "Unknown error")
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
    @ToolMethod(title = "创建每日提醒", description = "创建每日重复提醒，在指定时间点触发", mcpAppUri = LocalUIResources.SCHEDULE)
    suspend fun createDailyReminder(
        @ToolParam("title", description = "提醒标题") title: String,
        @ToolParam("times", description = "每日触发时间列表，HH:mm格式") times: List<String>,
        @ToolParam("prompt", description = "提醒触发时发送给用户的消息内容") prompt: String,
        @ToolParam("description", defaultValue = "", description = "提醒详细描述") description: String? = null,
        @ToolParam("isRecurring", defaultValue = "true", description = "是否重复提醒") isRecurring: Boolean = true
    ): ScheduleToolResult = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext errorResult("TaskRuleManager not available")

            // 验证时间格式
            val validTimes = times.filter { isValidTimeFormat(it) }
            if (validTimes.isEmpty()) {
                return@withContext errorResult(
                    "No valid times provided. Use HH:mm format (e.g., 08:30)"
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

            successResult(
                message = "已创建每日提醒：$title，将在 ${validTimes.joinToString(", ")} 触发",
                structured = mapOf(
                    "success" to true,
                    "ruleId" to rule.id,
                    "title" to title,
                    "description" to (description ?: title),
                    "triggerType" to TriggerType.SPECIFIC_TIME.name,
                    "triggerInfo" to parseTriggerInfo(TriggerType.SPECIFIC_TIME.name, triggerConfig),
                    "isRecurring" to isRecurring,
                    "isEnabled" to true,
                    "createdAt" to rule.createdAt,
                    "nextTriggerTime" to (nextTrigger?.let { formatTime(it) } ?: "")
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create daily reminder", e)
            errorResult(e.message ?: "Unknown error")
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
    @ToolMethod(title = "创建间隔提醒", description = "创建按固定时间间隔重复的提醒", mcpAppUri = LocalUIResources.SCHEDULE)
    suspend fun createIntervalReminder(
        @ToolParam("title", description = "提醒标题") title: String,
        @ToolParam("intervalMinutes", description = "重复间隔(分钟)，最小1分钟") intervalMinutes: Int,
        @ToolParam("prompt", description = "提醒触发时发送给用户的消息内容") prompt: String,
        @ToolParam("description", description = "提醒详细描述") description: String? = null,
        @ToolParam("isRecurring", description = "是否重复提醒") isRecurring: Boolean = true
    ): ScheduleToolResult = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext errorResult("TaskRuleManager not available")

            if (intervalMinutes < 1) {
                return@withContext errorResult("Interval must be at least 1 minute")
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

            successResult(
                message = "已创建间隔提醒：$title，每隔 $intervalMinutes 分钟触发",
                structured = mapOf(
                    "success" to true,
                    "ruleId" to rule.id,
                    "title" to title,
                    "description" to (description ?: title),
                    "triggerType" to TriggerType.INTERVAL.name,
                    "triggerInfo" to parseTriggerInfo(TriggerType.INTERVAL.name, triggerConfig),
                    "isRecurring" to isRecurring,
                    "isEnabled" to true,
                    "createdAt" to rule.createdAt,
                    "nextTriggerTime" to formatTime(triggerTime)
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create interval reminder", e)
            errorResult(e.message ?: "Unknown error")
        }
    }

    /**
     * 获取所有提醒详情
     * 用于查看当前已创建的提醒列表，以便根据用户意图匹配并取消特定提醒
     * @return 提醒列表
     */
    @ToolMethod(title = "获取所有提醒", description = "获取当前所有已启用的提醒详情列表，包含ID、标题、触发类型、触发时间等信息，用于匹配用户要取消的提醒", mcpAppUri = LocalUIResources.SCHEDULE)
    suspend fun getAllReminders(): ScheduleToolResult = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext errorResult("TaskRuleManager not available")

            val roleId = getCurrentRoleId()
            val allRules = taskRuleManager.getEnabledRulesOnce()
            // 过滤当前角色的提醒
            val reminders = allRules.filter { it.roleId == roleId }

            if (reminders.isEmpty()) {
                return@withContext successResult(
                    message = "当前没有任何提醒",
                    structured = mapOf(
                        "success" to true,
                        "reminders" to emptyList<Map<String, Any>>(),
                        "count" to 0
                    )
                )
            }

            val reminderList = reminders.map { rule ->
                val triggerInfo = parseTriggerInfo(rule.triggerType, rule.triggerConfig)
                mutableMapOf<String, Any>(
                    "ruleId" to rule.id,
                    "title" to rule.name,
                    "description" to rule.description,
                    "triggerType" to rule.triggerType,
                    "triggerInfo" to triggerInfo,
                    "isRecurring" to rule.isRecurring,
                    "isEnabled" to rule.isEnabled,
                    "createdAt" to rule.createdAt
                ).also { map ->
                    rule.nextTriggerAt?.let { map["nextTriggerTime"] = formatTime(it) }
                    rule.lastTriggeredAt?.let { map["lastTriggeredTime"] = formatTime(it) }
                }
            }

            // 构建 LLM 可读的摘要文本，让 LLM 能直接看到每条提醒的关键信息
            val summaryLines = reminderList.mapIndexed { i, r ->
                val idx = i + 1
                val title = r["title"] ?: ""
                val triggerInfo = r["triggerInfo"] ?: ""
                val nextTime = r["nextTriggerTime"]?.let { "，下次: $it" } ?: ""
                val recurLabel = if (r["isRecurring"] == true) "重复" else "单次"
                "${idx}. [$recurLabel] $title — $triggerInfo$nextTime (ID: ${r["ruleId"]})"
            }

            successResult(
                message = "当前共有 ${reminderList.size} 个提醒：\n${summaryLines.joinToString("\n")}",
                structured = mapOf(
                    "success" to true,
                    "reminders" to reminderList,
                    "count" to reminderList.size
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get all reminders", e)
            errorResult(e.message ?: "Unknown error")
        }
    }

    /**
     * 解析触发配置为可读信息
     */
    private fun parseTriggerInfo(triggerType: String, triggerConfig: String): String {
        return try {
            when (triggerType) {
                "INTERVAL" -> {
                    val config = gson.fromJson(triggerConfig, Map::class.java)
                    val minutes = config["intervalMinutes"]?.toString()?.toInt() ?: 0
                    "每隔 $minutes 分钟"
                }
                "CRON" -> {
                    val config = gson.fromJson(triggerConfig, Map::class.java)
                    val expression = config["expression"]?.toString() ?: ""
                    val isOneTime = config["oneTime"]?.toString()?.toBoolean() ?: false
                    if (isOneTime) "一次性定时" else "CRON: $expression"
                }
                "SPECIFIC_TIME" -> {
                    val config = gson.fromJson(triggerConfig, Map::class.java)
                    @Suppress("UNCHECKED_CAST")
                    val times = config["times"] as? List<String> ?: emptyList()
                    "每日 ${times.joinToString(", ")}"
                }
                else -> triggerConfig
            }
        } catch (e: Exception) {
            triggerConfig
        }
    }

    /**
     * 取消提醒
     * @param ruleId 规则ID
     * @return 取消结果
     */
    @ToolMethod(title = "取消提醒", description = "取消已创建的定时提醒")
    suspend fun cancelReminder(@ToolParam("ruleId", description = "提醒规则ID，创建提醒时返回") ruleId: String): ScheduleToolResult = withContext(Dispatchers.IO) {
        try {
            val taskRuleManager = getTaskRuleManager()
                ?: return@withContext errorResult("TaskRuleManager not available")

            val success = taskRuleManager.deleteRule(ruleId)

            if (success) {
                // 取消调度
                val taskScheduler = TaskScheduler(context)
                taskScheduler.cancelSchedule(ruleId)

                Log.i(TAG, "Cancelled reminder: $ruleId")
                successResult(
                    message = "已取消提醒",
                    structured = mapOf("success" to true, "ruleId" to ruleId)
                )
            } else {
                errorResult("Reminder not found: $ruleId")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cancel reminder", e)
            errorResult(e.message ?: "Unknown error")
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
     * 支持：ISO8601格式（含带毫秒/Z后缀的完整格式）或 时间戳毫秒
     */
    private fun parseTriggerTime(timeStr: String): Long? {
        return try {
            // 尝试解析为时间戳
            timeStr.toLongOrNull()?.let { return it }

            // 尝试解析 ISO8601 格式
            // 优先尝试 Instant.parse（支持带 Z 和毫秒的完整 ISO8601，如 2026-06-27T14:25:00.000Z）
            try {
                return java.time.Instant.parse(timeStr).toEpochMilli()
            } catch (e: Exception) {
                // 不是 Instant 格式，继续尝试本地时间格式
            }

            // 本地时间格式（不带时区信息）
            val localFormats = listOf(
                java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME,
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            )

            for (format in localFormats) {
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