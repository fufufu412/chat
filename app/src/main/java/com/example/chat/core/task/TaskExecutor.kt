package com.example.chat.core.task

import android.content.Context
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.intent.Sentiment
import com.example.chat.core.intent.UserInput
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.GenerationConstraints
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.EventBus
import com.example.chat.infra.scheduler.model.TaskExecutedEvent
import com.example.chat.infra.storage.ActionType
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageEntity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.infra.storage.TriggerType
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
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val responseGenerator: ResponseGenerator,
    private val gson: Gson,
    private val eventBus: EventBus? = null  // Optional - may be null if not injected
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
                ActionType.MCP_TOOL_CALL.name -> executeMcpToolCall(rule, role)
                else -> return@withContext TaskResult.Failure("Unknown action type: ${rule.actionType}")
            }

            android.util.Log.d("TaskExecutor", "Response received, length: ${response.length}")

            // 3. Save message to session
            val messageId = saveMessageToSession(role.id, response, role.name)

            // 4. Show notification with full response
            val displayContent = if (response.length > 200) response.take(200) + "..." else response
            android.util.Log.d("TaskExecutor", "Showing notification: $displayContent")
            NotificationHelper.showTaskResultNotification(
                context = context,
                roleName = role.name,
                roleId = role.id,
                title = rule.name,
                content = displayContent,
                messageId = messageId
            )

            // 5. Publish TaskExecutedEvent for PhotoWorker to consume asynchronously
            eventBus?.let { bus ->
                try {
                    val event = TaskExecutedEvent(
                        taskId = "task_${rule.id}",
                        ruleId = rule.id,
                        result = response,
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

            TaskResult.Success(response, messageId)
        } catch (e: Exception) {
            android.util.Log.e("TaskExecutor", "Task execution failed: ${e.message}", e)
            e.printStackTrace()
            TaskResult.Failure(e.message ?: "Unknown error")
        }
    }

    private suspend fun executeLlmQuery(rule: TaskRuleEntity, role: BotRole): String {
        // Parse action config to get prompt template
        val config = try {
            gson.fromJson(rule.actionConfig, Map::class.java)
        } catch (e: Exception) {
            return "Error parsing action config: ${e.message}"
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

        // 1. Intent recognition (key step for tool injection)
        val userInput = UserInput(
            text = prompt,
            audioData = null,
            imageData = null,
            sessionId = "task_${rule.id}"
        )
        val intentResult = if (preferencesStorage.intentRecognitionEnabled) {
            intentLLMRecognizer.recognize(userInput)
        } else {
            intentRecognizer.recognize(userInput)
        }

        // 2. Get enabled MCP tools
        val enabledTools = mcpManager.getEnabledToolDefinitions()

        // 3. Build context for LLM
        val conversationContext = ConversationContext(
            sessionId = "task_${rule.id}",
            messages = emptyList(),
            longTermSummary = prompt,
            metadata = ContextMetadata()
        )
        val constraints = GenerationConstraints(
            maxTokens = 1000,
            temperature = 0.7f,
            responseLength = com.example.chat.core.response.ResponseLength.MEDIUM
        )

        // 4. Build GenerationRequest with tools injected
        val request = GenerationRequest(
            intent = intentResult,
            context = conversationContext,
            role = role,
            constraints = constraints,
            tools = enabledTools  // Inject MCP tools
        )

        // 5. Call LLM using ResponseGenerator.generate (same as normal chat)
        android.util.Log.d("TaskExecutor", "Calling ResponseGenerator.generate()...")
        return try {
            val response = responseGenerator.generate(request)
            android.util.Log.d("TaskExecutor", "ResponseGenerator returned: ${response::class.simpleName}")

            when (response) {
                is Response.TextResponse -> {
                    android.util.Log.d("TaskExecutor", "TextResponse text length: ${response.text.length}, first 100 chars: ${response.text.take(100)}")
                    response.text
                }
                is Response.ErrorResponse -> {
                    android.util.Log.e("TaskExecutor", "ErrorResponse: ${response.message}")
                    "错误: ${response.message}"
                }
                else -> {
                    android.util.Log.w("TaskExecutor", "Unexpected response type: ${response::class.simpleName}")
                    "无法解析响应"
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("TaskExecutor", "LLM call failed: ${e.message}", e)
            "调用大模型失败: ${e.message}"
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

    private suspend fun saveMessageToSession(roleId: String, content: String, senderName: String): String? {
        return withContext(Dispatchers.IO) {
            try {
                // Get or create session for this role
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

                // Create bot message
                val messageId = UUID.randomUUID().toString()
                val message = MessageEntity(
                    id = messageId,
                    sessionId = session.id,
                    sender = "bot",
                    type = "TEXT",
                    content = content,
                    timestamp = System.currentTimeMillis()
                )
                messageDao.insertMessage(message)

                // Update session timestamp
                sessionDao.updateTimestamp(session.id, message.timestamp)

                messageId
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
    }
}
