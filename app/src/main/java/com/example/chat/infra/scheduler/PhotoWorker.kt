package com.example.chat.infra.scheduler

import android.content.Context
import android.util.Log
import com.example.chat.infra.image.GeneratedImage
import com.example.chat.infra.image.ImageGenerationService
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.model.PhotoGeneratedEvent
import com.example.chat.infra.scheduler.model.PhotoSkippedEvent
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.scheduler.model.TaskExecutedEvent
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 照片Worker
 * 异步监听 TaskExecutedEvent，决定是否生图并执行
 *
 * 核心思想：不在 TaskExecutor 主执行链上调用 LLM 判断
 * 而是通过事件总线异步处理，不阻塞主流程
 */
@Singleton
class PhotoWorker @Inject constructor(
    @ApplicationContext private val context: Context,
    private val eventBus: EventBus,
    private val imageService: ImageGenerationService,
    private val photoPromptBuilder: PhotoPromptBuilder,
    private val notificationHelper: NotificationHelper,
    private val gson: Gson
) {
    private val tag = "PhotoWorker"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // 启动事件监听
        startListening()
    }

    /**
     * 启动事件监听
     */
    private fun startListening() {
        scope.launch {
            try {
                eventBus.events.collectLatest { event ->
                    when (event) {
                        is TaskExecutedEvent -> handleTaskExecuted(event)
                        else -> { /* ignore */ }
                    }
                }
            } catch (e: Exception) {
                Log.e(tag, "Error in event listener", e)
            }
        }
    }

    /**
     * 处理任务执行完成事件
     */
    private suspend fun handleTaskExecuted(event: TaskExecutedEvent) {
        Log.d(tag, "Handling TaskExecutedEvent: taskId=${event.taskId}, needPhoto=${event.needPhoto}")

        // 如果预标记需要生图，直接生图
        if (event.needPhoto) {
            generatePhotoAsync(event)
        } else {
            // 否则异步询问LLM判断
            val decision = llmDecidePhoto(event)
            if (decision.needPhoto) {
                generatePhotoAsync(event, decision.prompt)
            } else {
                Log.d(tag, "LLM decided no photo needed for task ${event.taskId}")
            }
        }
    }

    /**
     * LLM 异步判断是否需要生图
     */
    private suspend fun llmDecidePhoto(event: TaskExecutedEvent): PhotoDecision {
        // TODO: 实现LLM判断逻辑
        // 目前简化处理：如果预标记为false，直接返回不需要
        // 后续可以在这里实现真正的LLM判断

        Log.d(tag, "Skipping LLM decision for now, using pre-marked needPhoto=${event.needPhoto}")
        return PhotoDecision(
            needPhoto = event.needPhoto,
            prompt = event.photoContext
        )
    }

    /**
     * 异步生成照片
     */
    private suspend fun generatePhotoAsync(event: TaskExecutedEvent, customPrompt: String? = null) {
        val prompt = customPrompt
            ?: photoPromptBuilder.buildFromScheduleItem(
                ScheduleItem(
                    id = event.taskId,
                    datetime = java.time.LocalDateTime.now(),
                    activity = event.activity,
                    location = event.location,
                    needPhoto = true,
                    photoContext = event.photoContext
                ),
                null
            )

        Log.d(tag, "Generating photo for task ${event.taskId}, prompt: $prompt")

        val result = imageService.generateImage(prompt)

        result.onSuccess { image ->
            Log.d(tag, "Photo generated successfully: ${image.url}")
            eventBus.publish(PhotoGeneratedEvent(
                taskId = event.taskId,
                ruleId = event.ruleId,
                imageUrl = image.url
            ))

            // 发送带图片的通知
            notificationHelper.showTaskResultNotificationWithImage(
                context = context,
                roleName = "行程助手",
                roleId = "itinerary",
                title = event.activity,
                content = "已完成并生成了纪念照片",
                messageId = null,
                imageUrl = image.url
            )
        }.onFailure { error ->
            Log.e(tag, "Photo generation failed: ${error.message}", error)
            eventBus.publish(PhotoSkippedEvent(
                taskId = event.taskId,
                ruleId = event.ruleId,
                reason = "generation_failed: ${error.message}"
            ))
        }
    }
}

/**
 * 生图决策
 */
data class PhotoDecision(
    val needPhoto: Boolean,
    val prompt: String? = null
)
