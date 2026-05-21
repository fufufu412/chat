package com.example.chat.infra.scheduler.executor

import android.content.Context
import android.util.Log
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.message.MessageManager
import com.example.chat.core.personality.TraitDescriptor
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.ImagePromptEnhancer
import com.example.chat.core.response.ImageResponseGenerator
import com.example.chat.core.response.Response
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.role.SpeakingStyle
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.ImageParams
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.example.chat.ui.chat.ChatUiMessage
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行程任务执行器
 * 当时间触发器触发时，执行行程任务
 * 使用 ChatCoordinator 统一入口，确保大模型行为一致性
 */
@Singleton
class ItineraryTaskExecutor @Inject constructor(
    private val itineraryDao: ItineraryDao,
    private val roleManager: RoleManager,
    private val chatCoordinator: ChatCoordinator,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val messageManager: MessageManager,
    private val imageService: DoubaoImageService,
    private val imagePromptEnhancer: ImagePromptEnhancer,
    private val imageResponseGenerator: ImageResponseGenerator,
    private val secureStorage: SecureStorage,
    private val promptRuntime: PromptRuntime,
    private val sessionDao: SessionDao,
    private val gson: Gson
) {
    private val tag = "ItineraryTaskExecutor"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_ITINERARY_DATE = "itinerary_date"
        const val EXTRA_ROLE_ID = "role_id"
    }

    /**
     * 执行行程任务
     * @param context Context（用于兼容，但消息会保存到会话中）
     * @param taskId 行程项ID (ScheduleItem.id)
     * @param itineraryDate 行程日期 (yyyy-MM-dd)
     * @param roleId 角色ID（可选，用于AI行程的精确查找）
     */
    fun execute(context: Context, taskId: String, itineraryDate: String, roleId: String? = null) {
        Log.d(tag, "Executing itinerary task: taskId=$taskId, date=$itineraryDate, roleId=$roleId")

        scope.launch {
            try {
                // 1. 获取行程记录（按日期和角色ID查询）
                val itinerary = if (roleId != null) {
                    itineraryDao.getByDateAndRole(itineraryDate, roleId)
                } else {
                    itineraryDao.getByDate(itineraryDate)
                }
                if (itinerary == null) {
                    Log.e(tag, "Itinerary not found for date: $itineraryDate, roleId: $roleId")
                    return@launch
                }

                // 2. 解析行程项
                val items = ScheduleItemJsonConverter.toScheduleItems(itinerary.scheduleItemsJson)
                val scheduleItem = items.find { it.id == taskId }
                if (scheduleItem == null) {
                    Log.e(tag, "ScheduleItem not found: $taskId")
                    return@launch
                }

                // 3. 获取角色配置
                // AI行程的roleId格式是 "AI_AGENT:$roleId"，需要提取真正的角色ID
                val actualRoleId = if (itinerary.roleId.startsWith("AI_AGENT:")) {
                    itinerary.roleId.removePrefix("AI_AGENT:")
                } else {
                    itinerary.roleId
                }
                val role = roleManager.getRole(actualRoleId)
                if (role == null) {
                    Log.e(tag, "Role not found: $actualRoleId (from ${itinerary.roleId})")
                    return@launch
                }
                Log.d(tag, "Using role: ${role.name} (${itinerary.roleId})")

                // 4. 如果需要拍照，先生成自拍照片（同步等待完成）
                var photoPath: String? = null
                if (scheduleItem.needPhoto && !scheduleItem.photoContext.isNullOrBlank()) {
                    Log.d(tag, "Generating selfie photo for activity: ${scheduleItem.activity}")
                    photoPath = generateSelfie(context, scheduleItem, role)
                    if (photoPath != null) {
                        Log.d(tag, "Selfie photo generated: $photoPath")
                    } else {
                        Log.w(tag, "Selfie photo generation failed, continuing without photo")
                    }
                }

                // 5. 使用 ChatCoordinator 统一生成提醒内容
                val result = executeLLMQueryWithResponse(scheduleItem, role, itinerary.roleId)

                // 提取响应内容
                val response = result.getOrNull()
                val reminderContent = if (response is Response.TextResponse) {
                    response.text
                } else {
                    "提醒：${scheduleItem.activity}"
                }

                // 6. 获取或创建会话
                val session = getOrCreateSession(actualRoleId, role.name)

                // 7. 发送消息（图片 + 文本）
                var finalMessageId = ""
                if (session != null) {
                    // 7.1 如果有图片，先发送图片消息
                    if (photoPath != null) {
                        val imageMessageId = UUID.randomUUID().toString()
                        val imageMessage = ChatUiMessage(
                            id = imageMessageId,
                            sender = Sender.BOT,
                            type = "IMAGE",
                            content = "图片",
                            timestamp = System.currentTimeMillis(),
                            imageUrl = photoPath
                        )
                        messageManager.saveMessage(imageMessage, session.id)

                        // 存入短期记忆
                        val imageMemoryMsg = Message(
                            id = imageMessageId,
                            sessionId = session.id,
                            sender = Sender.BOT,
                            type = MessageType.IMAGE,
                            content = "图片",
                            timestamp = imageMessage.timestamp,
                            metadata = mapOf("imageUrl" to photoPath)
                        )
                        slidingWindowMemory.remember(imageMemoryMsg)
                        Log.d(tag, "Image message saved: $imageMessageId")
                    }

                    // 7.2 使用 ChatCoordinator.processBotResponse 处理文本响应（包含分句逻辑）
                    if (response != null) {
                        val messageId = UUID.randomUUID().toString()
                        val processResult = chatCoordinator.processBotResponse(
                            response = response,
                            sessionId = session.id,
                            messageId = messageId
                        )
                        processResult.onSuccess { messages ->
                            Log.d(tag, "Processed ${messages.size} messages with sentence splitting")
                            // 保存分句后的消息到数据库
                            messages.forEach { uiMessage ->
                                messageManager.saveMessage(uiMessage, session.id)
                            }
                            // 更新会话时间戳
                            if (messages.isNotEmpty()) {
                                sessionDao.updateTimestamp(session.id, messages.last().timestamp)
                            }
                            finalMessageId = messageId
                        }.onFailure { error ->
                            Log.e(tag, "Failed to process bot response: ${error.message}")
                            // 降级处理：直接保存整段文本
                            finalMessageId = saveTextMessageToSession(session.id, reminderContent)
                        }
                    } else {
                        // 降级处理：直接保存整段文本
                        finalMessageId = saveTextMessageToSession(session.id, reminderContent)
                    }
                }

                // 8. 显示通知
                val displayContent = if (reminderContent.length > 200) reminderContent.take(200) + "..." else reminderContent
                Log.d(tag, "Showing notification: $displayContent")
                NotificationHelper.showTaskResultNotification(
                    context = context,
                    roleName = role.name,
                    roleId = role.id,
                    title = scheduleItem.activity,
                    content = displayContent,
                    messageId = finalMessageId
                )

                Log.d(tag, "Itinerary task executed successfully, photoPath=$photoPath")
            } catch (e: Exception) {
                Log.e(tag, "Failed to execute itinerary task: ${e.message}", e)
            }
        }
    }

    /**
     * 使用 ChatCoordinator 统一入口执行 LLM 查询
     * 返回 Response 对象，供 processBotResponse 处理分句
     */
    private suspend fun executeLLMQueryWithResponse(item: ScheduleItem, role: BotRole, itineraryRoleId: String): Result<Response> = withContext(Dispatchers.IO) {
        val time = item.datetime?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: "位置触发"

        // 判断是 AI 自己的行程还是用户的行程
        val isAiItinerary = itineraryRoleId.startsWith("AI_AGENT:")

        // 构建模板变量
        val templateVariables = buildTemplateVariables(role, item, time)

        // 选择正确的 prompt key
        val promptKey = if (isAiItinerary) {
            PromptRuntime.SCHEDULER_AI_REMINDER
        } else {
            PromptRuntime.SCHEDULER_USER_REMINDER
        }

        Log.d(tag, "Using ChatCoordinator for prompt: $promptKey, isAiItinerary=$isAiItinerary")

        // 使用 ChatCoordinator 统一入口
        chatCoordinator.processProactiveMessage(
            role = role,
            promptKey = promptKey,
            templateVariables = templateVariables,
            sessionId = "itinerary_${item.id}"
        )
    }

    /**
     * 获取或创建会话
     */
    private suspend fun getOrCreateSession(roleId: String, senderName: String): SessionEntity? {
        return withContext(Dispatchers.IO) {
            try {
                var session = sessionDao.getSessionByRole(roleId)
                if (session == null) {
                    val sessionId = UUID.randomUUID().toString()
                    val now = System.currentTimeMillis()
                    session = SessionEntity(
                        id = sessionId,
                        title = senderName,
                        createdAt = now,
                        updatedAt = now,
                        roleId = roleId
                    )
                    sessionDao.insertSession(session)
                }
                session
            } catch (e: Exception) {
                Log.e(tag, "Failed to get or create session: ${e.message}", e)
                null
            }
        }
    }

    /**
     * 构建模板变量
     */
    private fun buildTemplateVariables(role: BotRole, item: ScheduleItem, time: String): Map<String, Any> {
        // 提取性格特点
        val traitsDesc = role.personality.traits.takeIf { it.isNotEmpty() }?.let { traits ->
            traits.map { trait -> TraitDescriptor.describe(trait) }.joinToString("、")
        } ?: "友好、活泼"

        // 提取说话风格
        val speakingStyleDesc = when (role.personality.speakingStyle) {
            SpeakingStyle.FORMAL -> "正式、礼貌"
            SpeakingStyle.CASUAL -> "随意、轻松"
            SpeakingStyle.FRIENDLY -> "友好、亲切"
            SpeakingStyle.PROFESSIONAL -> "专业、严谨"
            else -> "日常口语、轻松自然"
        }

        return mapOf(
            "roleName" to role.name,
            "roleDescription" to (role.description ?: ""),
            "traits" to traitsDesc,
            "speakingStyle" to speakingStyleDesc,
            "time" to time,
            "activity" to item.activity,
            "location" to (item.location ?: ""),
            "dressCode" to (item.dressCode ?: "")
        )
    }

    /**
     * 生成自拍照片
     * 复用 ImageResponseGenerator 和 ImagePromptEnhancer 的高级图片生成能力
     */
    private suspend fun generateSelfie(context: Context, item: ScheduleItem, role: BotRole): String? {
        return withContext(Dispatchers.IO) {
            try {
                val photoContext = item.photoContext ?: return@withContext null

                // 构建自拍场景的用户提示词
                val userPrompt = buildSelfieUserPrompt(role, item, photoContext)

                Log.d(tag, "Selfie user prompt: $userPrompt")

                // 使用 ImagePromptEnhancer 增强提示词
                val enhancedPromptResult = imagePromptEnhancer.enhancePrompt(
                    userPrompt = userPrompt,
                    conversationContext = emptyList(),  // 自拍场景不需要对话上下文
                    referenceImageDesc = buildReferenceImageDesc(role)
                )

                val enhancedPrompt = enhancedPromptResult.getOrDefault(userPrompt)
                Log.d(tag, "Enhanced selfie prompt: ${enhancedPrompt.take(200)}...")

                // 构建图片上下文
                val imageContext = imageResponseGenerator.prepareImageContext(
                    com.example.chat.core.response.GenerationRequest(
                        intent = com.example.chat.core.intent.IntentResult.defaultChat(userPrompt).copy(
                            rawEntities = mapOf("image_prompt" to userPrompt)
                        ),
                        context = com.example.chat.core.memory.ConversationContext(
                            sessionId = "selfie_${item.id}",
                            messages = emptyList(),
                            longTermSummary = "",
                            metadata = com.example.chat.core.memory.ContextMetadata()
                        ),
                        role = role,
                        constraints = com.example.chat.core.response.GenerationConstraints(
                            maxTokens = 500,
                            temperature = 0.7f
                        )
                    )
                )

                // 合并系统提示词和增强后的提示词
                val combinedPrompt = if (imageContext.systemPrompt.isNotBlank()) {
                    "${imageContext.systemPrompt}\n\n$enhancedPrompt"
                } else {
                    enhancedPrompt
                }

                Log.d(tag, "Combined selfie prompt: ${combinedPrompt.take(200)}...")
                Log.d(tag, "Reference images count: ${imageContext.referenceImages.size}")

                // 获取图片生成配置
                val imageGenConfig = secureStorage.getImageGenModelConfig()
                val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""

                if (apiKey.isBlank()) {
                    Log.e(tag, "API Key is empty for image generation!")
                    return@withContext null
                }

                val params = ImageParams(
                    model = imageGenConfig?.modelId ?: "doubao-seedream-4-5-251128",
                    apiKey = apiKey,
                    baseUrl = imageGenConfig?.baseUrl ?: "https://ark.cn-beijing.volces.com/api/v3"
                )

                // 调用图片生成服务
                val result = imageService.generateImage(combinedPrompt, params, imageContext.referenceImages)
                val imageUrl = result.getOrNull()?.url

                // 下载并保存图片到本地，返回本地路径
                if (imageUrl != null) {
                    downloadAndSaveImage(context, imageUrl)
                } else {
                    Log.e(tag, "Image generation failed: ${result.exceptionOrNull()?.message}")
                    null
                }
            } catch (e: Exception) {
                Log.e(tag, "Exception generating selfie: ${e.message}", e)
                null
            }
        }
    }

    /**
     * 构建自拍场景的用户提示词
     */
    private fun buildSelfieUserPrompt(role: BotRole, item: ScheduleItem, photoContext: String): String {
        val traitsDesc = role.personality.traits.takeIf { it.isNotEmpty() }?.let { traits ->
            traits.map { trait -> TraitDescriptor.describe(trait) }.joinToString("、")
        } ?: "友好、活泼"

        val speakingStyleDesc = when (role.personality.speakingStyle) {
            SpeakingStyle.FRIENDLY -> "友好、亲切"
            SpeakingStyle.PROFESSIONAL -> "专业、严谨"
            SpeakingStyle.FORMAL -> "正式、庄重"
            SpeakingStyle.CASUAL -> "轻松、随意"
            else -> "日常口语、轻松自然"
        }

        return buildString {
            append("生成一张自拍照片：")
            append(photoContext)
            append("。")
            append("角色是${role.name}，")
            append("性格${traitsDesc}，")
            append("说话风格$speakingStyleDesc。")
            append("当前活动：${item.activity}。")
            if (!item.location.isNullOrBlank()) {
                append("地点：${item.location}。")
            }
            if (!item.dressCode.isNullOrBlank()) {
                append("穿着：${item.dressCode}。")
            }
            // 修正自拍描述：人物看向镜头，自拍视角，不是"举手机"的动作
            append("要求：自拍视角，人物看向镜头，自然表情，近景特写，柔和光线。")
        }
    }

    /**
     * 构建参考图描述（用于提示词增强）
     */
    private fun buildReferenceImageDesc(role: BotRole): String? {
        // 优先使用角色配置的参考图
        if (!role.referenceImagesJson.isNullOrBlank()) {
            try {
                val config = gson.fromJson(
                    role.referenceImagesJson,
                    com.example.chat.core.response.ReferenceImagesConfig::class.java
                )
                if (config.images.isNotEmpty()) {
                    val descriptions = config.getSortedImages().mapIndexed { index, image ->
                        val desc = image.description.ifBlank { "参考图${index + 1}" }
                        "图${index + 1}: $desc"
                    }
                    return "参考图片包含：${descriptions.joinToString("、")}。请确保生成的图片与参考图中的人物特征保持一致。"
                }
            } catch (e: Exception) {
                Log.w(tag, "Failed to parse role reference images: ${e.message}")
            }
        }

        // 回退到全局配置
        val referenceResourceNames = secureStorage.getImageGenReferenceResources()
        if (referenceResourceNames.isNotEmpty()) {
            val descriptions = referenceResourceNames.mapIndexed { index, name ->
                val desc = when (name.lowercase()) {
                    "body.jpeg", "body.jpg" -> "身材照（用于参考体型和姿态）"
                    "cloth.jpeg", "cloth.jpg" -> "经常穿的衣服（用于参考服装风格）"
                    "face.jpeg", "face.jpg" -> "面部特写照（用于参考面部特征）"
                    else -> name.substringBeforeLast(".")
                }
                "图${index + 1}: $desc"
            }
            return "参考图片包含：${descriptions.joinToString("、")}。请确保生成的图片与参考图中的人物特征保持一致。"
        }

        return null
    }

    /**
     * 下载并保存图片到 app 的 filesDir
     */
    private suspend fun downloadAndSaveImage(context: Context, imageUrl: String): String? {
        return withContext(Dispatchers.IO) {
            try {
                if (imageUrl.startsWith("content://") || imageUrl.startsWith("file://")) {
                    return@withContext imageUrl
                }

                val request = okhttp3.Request.Builder()
                    .url(imageUrl)
                    .build()
                val response = okhttp3.OkHttpClient().newCall(request).execute()

                if (!response.isSuccessful) {
                    Log.e(tag, "Failed to download image: ${response.code}")
                    return@withContext null
                }

                val imageBytes = response.body?.bytes() ?: return@withContext null
                val filename = "selfie_${System.currentTimeMillis()}.png"
                val file = java.io.File(
                    context.filesDir,
                    filename
                )
                java.io.FileOutputStream(file).use { output ->
                    output.write(imageBytes)
                }

                Log.d(tag, "Selfie saved to: ${file.absolutePath}")
                file.absolutePath
            } catch (e: Exception) {
                Log.e(tag, "Failed to save selfie: ${e.message}", e)
                null
            }
        }
    }

    /**
     * 保存文本消息到会话（降级处理，不分句）
     * 同时存入短期记忆
     */
    private suspend fun saveTextMessageToSession(sessionId: String, content: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val textMessageId = UUID.randomUUID().toString()
                val textMessage = ChatUiMessage(
                    id = textMessageId,
                    sender = Sender.BOT,
                    type = "TEXT",
                    content = content,
                    timestamp = System.currentTimeMillis()
                )
                messageManager.saveMessage(textMessage, sessionId)

                // 存入短期记忆
                val textMemoryMsg = Message(
                    id = textMessageId,
                    sessionId = sessionId,
                    sender = Sender.BOT,
                    type = MessageType.TEXT,
                    content = content,
                    timestamp = textMessage.timestamp
                )
                slidingWindowMemory.remember(textMemoryMsg)

                // 更新会话时间戳
                sessionDao.updateTimestamp(sessionId, textMessage.timestamp)

                Log.d(tag, "Text message saved to session: $textMessageId")
                textMessageId
            } catch (e: Exception) {
                Log.e(tag, "Failed to save text message to session: ${e.message}", e)
                ""
            }
        }
    }
}