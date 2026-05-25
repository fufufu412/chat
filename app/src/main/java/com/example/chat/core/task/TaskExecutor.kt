package com.example.chat.core.task

import android.content.Context
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.engine.EventBus
import com.example.chat.infra.scheduler.model.TaskExecutedEvent
import com.example.chat.infra.storage.ActionType
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageEntity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.ui.chat.ChatUiMessage
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executor for running scheduled tasks
 */
@Singleton
class TaskExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val roleManager: RoleManager,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val chatCoordinator: ChatCoordinator,
    private val gson: Gson,
    private val eventBus: EventBus? = null
) {

    /**
     * Execute a task rule and return the result
     */
    suspend fun execute(rule: TaskRuleEntity): TaskResult = withContext(Dispatchers.IO) {
        try {
            // 1. Get the role for this task
            val role = roleManager.getRole(rule.roleId)
            if (role == null) {
                android.util.Log.e("TaskExecutor", "Role not found: ${rule.roleId}")
                return@withContext TaskResult.Failure("Role not found: ${rule.roleId}")
            }

            // 2. Build and execute the action
            android.util.Log.d("TaskExecutor", "Executing ${rule.actionType} for role ${role.name}")
            val response = when (rule.actionType) {
                ActionType.LLM_QUERY.name -> executeLlmQuery(rule, role)
                ActionType.MCP_TOOL_CALL.name -> {
                    val result = executeMcpToolCall(rule, role)
                    // 将 MCP 结果包装为 Response
                    Response.TextResponse(
                        text = result,
                        metadata = com.example.chat.core.response.ResponseMetadata(
                            intent = "TOOL_CALL",
                            logMessageId = UUID.randomUUID().toString()
                        )
                    )
                }
                else -> return@withContext TaskResult.Failure("Unknown action type: ${rule.actionType}")
            }

            android.util.Log.d("TaskExecutor", "Response received: ${response::class.simpleName}")

            // 3. 使用 ChatCoordinator 处理响应（包含分句逻辑）
            val messageId = UUID.randomUUID().toString()
            val sessionId = getOrCreateSession(role.id, role.name)
            val processResult = chatCoordinator.processBotResponse(response, sessionId, messageId)

            val (fullText, uiMessages) = processResult.fold(
                onSuccess = { messages ->
                    val text = messages.joinToString("") { it.content }
                    android.util.Log.d("TaskExecutor", "Processed ${messages.size} messages, total text length: ${text.length}")
                    Pair(text, messages)
                },
                onFailure = { error ->
                    android.util.Log.e("TaskExecutor", "Failed to process response: ${error.message}")
                    val fallbackText = when (response) {
                        is Response.TextResponse -> response.text
                        is Response.ErrorResponse -> "错误: ${response.message}"
                        else -> "无法解析响应"
                    }
                    Pair(fallbackText, emptyList<ChatUiMessage>())
                }
            )

            // 4. Save messages to session
            saveMessagesToSession(sessionId, uiMessages)

            // 5. Show notification with full response
            val displayContent = if (fullText.length > 200) fullText.take(200) + "..." else fullText
            android.util.Log.d("TaskExecutor", "Showing notification: $displayContent")
            NotificationHelper.showTaskResultNotification(
                context = context,
                roleName = role.name,
                roleId = role.id,
                title = rule.name,
                content = displayContent,
                messageId = messageId
            )

            // 6. Publish TaskExecutedEvent for PhotoWorker to consume asynchronously
            eventBus?.let { bus ->
                try {
                    val event = TaskExecutedEvent(
                        taskId = "task_${rule.id}",
                        ruleId = rule.id,
                        result = fullText,
                        activity = rule.name,
                        location = parseLocationFromRule(rule),
                        needPhoto = parseNeedPhotoFromRule(rule),
                        photoContext = parsePhotoContextFromRule(rule)
                    )
                    bus.publish(event)
                    android.util.Log.d("TaskExecutor", "Published TaskExecutedEvent for rule: ${rule.id}")
                } catch (e: Exception) {
                    android.util.Log.e("TaskExecutor", "Failed to publish event: ${e.message}")
                }
            }

            TaskResult.Success(fullText, messageId)
        } catch (e: Exception) {
            android.util.Log.e("TaskExecutor", "Task execution failed: ${e.message}", e)
            e.printStackTrace()
            TaskResult.Failure(e.message ?: "Unknown error")
        }
    }

    /**
     * 获取或创建会话
     */
    private suspend fun getOrCreateSession(roleId: String, senderName: String): String {
        var session = sessionDao.getSessionByRole(roleId)
        if (session == null) {
            val sessionId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            session = com.example.chat.infra.storage.SessionEntity(
                id = sessionId,
                title = senderName,
                createdAt = now,
                updatedAt = now,
                roleId = roleId
            )
            sessionDao.insertSession(session)
        }
        return session.id
    }

    /**
     * 保存消息到会话
     */
    private suspend fun saveMessagesToSession(sessionId: String, messages: List<ChatUiMessage>) {
        messages.forEach { uiMessage ->
            val message = MessageEntity(
                id = uiMessage.id,
                sessionId = sessionId,
                sender = if (uiMessage.sender == com.example.chat.core.memory.Sender.BOT) "bot" else "user",
                type = uiMessage.type,
                content = uiMessage.content,
                timestamp = uiMessage.timestamp
            )
            messageDao.insertMessage(message)
        }
        if (messages.isNotEmpty()) {
            sessionDao.updateTimestamp(sessionId, messages.last().timestamp)
        }
    }

    private suspend fun executeLlmQuery(rule: TaskRuleEntity, role: BotRole): Response {
        // Parse action config to get prompt template
        val config = try {
            gson.fromJson(rule.actionConfig, Map::class.java)
        } catch (e: Exception) {
            return Response.ErrorResponse(
                errorCode = -1,
                message = "Error parsing action config: ${e.message}",
                metadata = com.example.chat.core.response.ResponseMetadata(
                    intent = "CHAT",
                    logMessageId = UUID.randomUUID().toString()
                )
            )
        }

        val promptTemplate = config["promptTemplate"] as? String
            ?: "请提供相关信息。"
        val variables = (config["variables"] as? Map<*, *>)?.mapKeys { it.key.toString() }
            ?.mapValues { it.value.toString() } ?: emptyMap()

        // Replace variables in prompt
        var prompt = promptTemplate
        for ((key, value) in variables) {
            prompt = prompt.replace("{{$key}}", value)
        }

        // 使用 ChatCoordinator 统一 Agent 路径生成响应
        val sessionId = "task_${rule.id}"
        android.util.Log.d("TaskExecutor", "Calling ChatCoordinator.processUserMessage()...")
        return try {
            val result = chatCoordinator.processUserMessage(
                text = prompt,
                sessionId = sessionId,
                skipExtraProcessing = true,
                saveLog = false
            )
            result.fold(
                onSuccess = { response ->
                    android.util.Log.d("TaskExecutor", "ChatCoordinator returned: ${response::class.simpleName}")
                    response
                },
                onFailure = { e ->
                    android.util.Log.e("TaskExecutor", "ChatCoordinator failed: ${e.message}", e)
                    Response.ErrorResponse(
                        errorCode = -1,
                        message = "调用大模型失败: ${e.message}",
                        metadata = com.example.chat.core.response.ResponseMetadata(
                            intent = "CHAT",
                            logMessageId = UUID.randomUUID().toString()
                        )
                    )
                }
            )
        } catch (e: Exception) {
            android.util.Log.e("TaskExecutor", "LLM call failed: ${e.message}", e)
            Response.ErrorResponse(
                errorCode = -1,
                message = "调用大模型失败: ${e.message}",
                metadata = com.example.chat.core.response.ResponseMetadata(
                    intent = "CHAT",
                    logMessageId = UUID.randomUUID().toString()
                )
            )
        }
    }

    private fun executeMcpToolCall(rule: TaskRuleEntity, role: BotRole): String {
        // Parse action config
        val config = try {
            gson.fromJson(rule.actionConfig, Map::class.java)
        } catch (e: Exception) {
            return "Error parsing action config: ${e.message}"
        }

        val serverId = config["serverId"] as? String ?: return "No server specified"
        val toolName = config["toolName"] as? String ?: return "No tool specified"

        // In production, this would call the actual MCP tool
        return "MCP调用完成：$toolName (服务器: $serverId)"
    }

    /**
     * 从 rule 中解析位置信息（如果 triggerConfig 中包含）
     */
    private fun parseLocationFromRule(rule: TaskRuleEntity): String? {
        return try {
            val triggerConfig = gson.fromJson(rule.triggerConfig, Map::class.java)
            triggerConfig["location"] as? String
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 从 rule 中解析是否需要拍照
     */
    private fun parseNeedPhotoFromRule(rule: TaskRuleEntity): Boolean {
        return try {
            val triggerConfig = gson.fromJson(rule.triggerConfig, Map::class.java)
            (triggerConfig["needPhoto"] as? Boolean) ?: false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 从 rule 中解析拍照上下文
     */
    private fun parsePhotoContextFromRule(rule: TaskRuleEntity): String? {
        return try {
            val triggerConfig = gson.fromJson(rule.triggerConfig, Map::class.java)
            triggerConfig["photoContext"] as? String
        } catch (e: Exception) {
            null
        }
    }
}
