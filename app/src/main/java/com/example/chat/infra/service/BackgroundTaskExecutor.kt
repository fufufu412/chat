package com.example.chat.infra.service

import android.content.Context
import android.util.Log
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.tts.TtsEmotionMapper
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.example.chat.core.memory.Sender
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 后台聊天任务执行器
 *
 * 使用独立于 ViewModel 生命周期的协程作用域，
 * 确保任务在 Activity 进入后台时不会被取消。
 *
 * 适用场景：
 * - 意图识别
 * - 情感分析
 * - LLM 响应生成
 * - MCP 工具调用
 */
@Singleton
class BackgroundTaskExecutor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "BackgroundTaskExecutor"
    }

    // 使用 SupervisorJob 确保子任务失败不会影响其他任务
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 在后台执行消息处理任务
     * 即使 Activity 进入后台，任务也会继续执行
     *
     * @param task 任务描述（用于日志）
     * @param block 要执行的挂起函数
     * @return Job 可用于取消任务
     */
    fun <T> executeInBackground(
        task: String,
        block: suspend () -> T
    ): Job {
        return backgroundScope.launch {
            try {
                Log.d(TAG, "Starting background task: $task")
                block()
                Log.d(TAG, "Completed background task: $task")
            } catch (e: Exception) {
                Log.e(TAG, "Background task failed: $task", e)
            }
        }
    }

    /**
     * 在后台执行消息处理并显示授权对话框（如果需要）
     *
     * @param chatOrchestrator 聊天编排器
     * @param text 用户输入文本
     * @param imageUris 图片 URI 列表
     * @param quotedMessage 引用消息
     * @param sessionId 会话 ID
     * @param toolCallback 工具执行回调
     * @param onSuccess 成功回调
     * @param onFailure 失败回调
     */
    fun processMessageInBackground(
        chatOrchestrator: ChatOrchestrator,
        text: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolCallback: ResponseGenerator.ToolExecutionCallback,
        onSuccess: (Response) -> Unit,
        onFailure: (Throwable) -> Unit
    ): Job {
        return backgroundScope.launch {
            try {
                Log.d(TAG, "Starting message processing in background")
                val result = chatOrchestrator.processUserMessage(
                    text = text,
                    imageUris = imageUris,
                    quotedMessage = quotedMessage,
                    sessionId = sessionId,
                    toolCallback = toolCallback
                )

                result.fold(
                    onSuccess = { response ->
                        withContext(Dispatchers.Main) {
                            onSuccess(response)
                        }
                    },
                    onFailure = { error ->
                        withContext(Dispatchers.Main) {
                            onFailure(error)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Message processing failed", e)
                withContext(Dispatchers.Main) {
                    onFailure(e)
                }
            }
        }
    }

    /**
     * 在后台处理 Bot 响应（完整流程）
     * 包括：消息分割、持久化、通知发送
     * 即使 Activity 进入后台，也会完成所有操作
     *
     * @param chatOrchestrator 聊天编排器
     * @param botEmotionManager Bot 情绪管理器
     * @param preferencesStorage 存储配置
     * @param response Bot 响应
     * @param sessionId 会话 ID
     * @param roleName 角色名称
     * @param roleId 角色 ID
     * @param isInForegroundSupplier 实时检查是否在前台的函数
     * @param onMessagesReady 消息准备好回调（用于 UI 更新）
     * @param onComplete 完成回调
     * @param onFailure 失败回调
     */
    fun processBotResponseInBackground(
        chatOrchestrator: ChatOrchestrator,
        botEmotionManager: BotEmotionManager,
        preferencesStorage: PreferencesStorage,
        response: Response,
        sessionId: String,
        roleName: String,
        roleId: String,
        isInForegroundSupplier: () -> Boolean,
        onMessagesReady: (List<ChatUiMessage>, String) -> Unit,
        onComplete: () -> Unit,
        onFailure: (Throwable) -> Unit
    ): Job {
        return backgroundScope.launch {
            try {
                Log.d(TAG, "Starting bot response processing in background")

                // 使用日志保存时使用的 messageId
                val botMessageId = response.metadata.logMessageId.ifEmpty {
                    UUID.randomUUID().toString()
                }
                Log.d(TAG, "processBotResponseInBackground: using messageId=$botMessageId")

                // 处理响应（分割消息）
                val result = chatOrchestrator.processBotResponse(response, sessionId, botMessageId)

                result.fold(
                    onSuccess = { messages ->
                        if (messages.isEmpty()) {
                            withContext(Dispatchers.Main) {
                                onComplete()
                            }
                            return@launch
                        }

                        // 保存所有消息到数据库
                        messages.forEach { msg ->
                            chatOrchestrator.saveMessage(msg, sessionId)
                            Log.d(TAG, "Saved message to database: id=${msg.id}, type=${msg.type}")
                        }

                        // 更新 Bot 情绪状态（仅文本响应）
                        if (response is Response.TextResponse) {
                            botEmotionManager.updateOnBotResponse(response.text)
                        }

                        // 实时检查是否在后台，如果是则发送通知
                        val isInForegroundNow = isInForegroundSupplier()
                        Log.d(TAG, "Checking foreground status for notification: isInForeground=$isInForegroundNow")
                        if (!isInForegroundNow && response is Response.TextResponse) {
                            Log.d(TAG, "App in background, showing notification")
                            NotificationHelper.showTaskResultNotification(
                                context = context,
                                roleName = roleName,
                                roleId = roleId,
                                title = "新消息",
                                content = response.text,
                                messageId = botMessageId
                            )
                        }

                        // 回调 UI 更新
                        withContext(Dispatchers.Main) {
                            onMessagesReady(messages, botMessageId)
                        }

                        Log.d(TAG, "Completed bot response processing in background")
                    },
                    onFailure = { error ->
                        Log.e(TAG, "Bot response processing failed", error)
                        withContext(Dispatchers.Main) {
                            onFailure(error)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Bot response processing failed", e)
                withContext(Dispatchers.Main) {
                    onFailure(e)
                }
            }
        }
    }

    /**
     * 在后台保存消息到数据库
     *
     * @param chatOrchestrator 聊天编排器
     * @param message 消息
     * @param sessionId 会话 ID
     */
    fun saveMessageInBackground(
        chatOrchestrator: ChatOrchestrator,
        message: ChatUiMessage,
        sessionId: String
    ): Job {
        return backgroundScope.launch {
            try {
                chatOrchestrator.saveMessage(message, sessionId)
                Log.d(TAG, "Saved message in background: id=${message.id}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save message in background", e)
            }
        }
    }

    /**
     * 清理资源
     * 通常在应用退出时调用
     */
    fun cleanup() {
        backgroundScope.cancel()
        Log.d(TAG, "BackgroundTaskExecutor cleaned up")
    }
}
