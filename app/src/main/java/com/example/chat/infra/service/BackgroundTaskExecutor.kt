package com.example.chat.infra.service

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.MediaError
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
 * - 消息处理
 * - Bot 响应处理
 * - 消息保存
 */
@Singleton
class BackgroundTaskExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val errorClassifier: ErrorClassifier
) {
    companion object {
        private const val TAG = "BackgroundTaskExecutor"
    }

    // 使用 SupervisorJob 确保子任务失败不会影响其他任务
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        attachedFiles: List<AttachedFileInfo> = emptyList(),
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
                    attachedFiles = attachedFiles,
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
                        val classified = if (error is AgentError || error is MediaError) {
                            error
                        } else {
                            errorClassifier.classify(error, ErrorContext.Generic)
                        }
                        withContext(Dispatchers.Main) {
                            onFailure(classified)
                        }
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 协程取消时不视为错误，直接抛出让上层处理
                throw e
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
        secureStorage: SecureStorage,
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

                        // 如果 TTS 启用且在前台，将纯文本消息合并为一条 TTS_AUDIO_LOADING
                        val isInForegroundNow = isInForegroundSupplier()
                        val isTtsConfigured = secureStorage.getDoubaoTTSConfig() != null
                        val isTtsEnabled = preferencesStorage.ttsEnabled &&
                                response is Response.TextResponse &&
                                isInForegroundNow &&
                                isTtsConfigured
                        val messagesToSave = if (isTtsEnabled) {
                            val textMessages = messages.filter { it.type == "TEXT" }
                            val nonTextMessages = messages.filter { it.type != "TEXT" }
                            if (textMessages.isNotEmpty()) {
                                val fullContent = textMessages.joinToString("") { it.content }
                                val audioLoadingMessage = textMessages.first().copy(
                                    type = "TTS_AUDIO_LOADING",
                                    content = fullContent,
                                    isAudioLoading = true
                                )
                                nonTextMessages + audioLoadingMessage
                            } else {
                                messages
                            }
                        } else {
                            messages
                        }

                        // 保存所有消息到数据库
                        messagesToSave.forEach { msg ->
                            chatOrchestrator.saveMessage(msg, sessionId)
                            Log.d(TAG, "Saved message to database: id=${msg.id}, type=${msg.type}")
                        }

                        // 更新 Bot 情绪状态（仅文本响应）
                        if (response is Response.TextResponse) {
                            botEmotionManager.updateOnBotResponse(response.text)
                        }

                        // 实时检查是否在后台，如果是则发送通知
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
                            onMessagesReady(messagesToSave, botMessageId)
                        }

                        Log.d(TAG, "Completed bot response processing in background")
                    },
                    onFailure = { error ->
                        Log.e(TAG, "Bot response processing failed", error)
                        val classified = if (error is AgentError || error is MediaError) {
                            error
                        } else {
                            errorClassifier.classify(error, ErrorContext.Generic)
                        }
                        withContext(Dispatchers.Main) {
                            onFailure(classified)
                        }
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 协程取消时不视为错误，直接抛出让上层处理
                throw e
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 协程取消时不视为错误，静默忽略
                Log.d(TAG, "Message save cancelled")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save message in background", e)
            }
        }
    }
}
