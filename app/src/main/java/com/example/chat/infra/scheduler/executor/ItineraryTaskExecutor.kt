package com.example.chat.infra.scheduler.executor

import android.content.Context
import android.util.Log
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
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
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.GeneratedImage
import com.example.chat.infra.image.ImageParams
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.data.ScheduleItemJsonConverter
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageEntity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * 行程任务执行器
 * 当时间触发器触发时，执行行程任务
 * 使用关联角色的配置进行LLM调用，并将消息保存到聊天会话
 */
class ItineraryTaskExecutor(
    private val itineraryDao: ItineraryDao,
    private val roleManager: RoleManager,
    private val responseGenerator: ResponseGenerator,
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val gson: Gson,
    private val imageService: DoubaoImageService,
    private val secureStorage: SecureStorage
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

                // 4. 执行LLM查询（生成提醒内容）
                val reminderContent = executeLLMQuery(scheduleItem, role)

                // 5. 如果需要拍照，生成自拍照片
                var photoPath: String? = null
                if (scheduleItem.needPhoto && !scheduleItem.photoContext.isNullOrBlank()) {
                    photoPath = generateSelfie(context, scheduleItem, role)
                }

                // 6. 保存消息到会话（会在聊天界面显示）
                val messageId = saveMessageToSession(actualRoleId, reminderContent, role.name, photoPath)

                // 7. 显示通知
                val displayContent = if (reminderContent.length > 200) reminderContent.take(200) + "..." else reminderContent
                Log.d(tag, "Showing notification: $displayContent")
                NotificationHelper.showTaskResultNotification(
                    context = context,
                    roleName = role.name,
                    roleId = role.id,
                    title = scheduleItem.activity,
                    content = displayContent,
                    messageId = messageId
                )

                Log.d(tag, "Itinerary task executed successfully")
            } catch (e: Exception) {
                Log.e(tag, "Failed to execute itinerary task: ${e.message}", e)
            }
        }
    }

    /**
     * 使用 ResponseGenerator 执行LLM查询，生成行程提醒内容
     * 与 TaskExecutor.executeLlmQuery 保持一致的逻辑，prompt复用普通聊天流程
     */
    private suspend fun executeLLMQuery(item: ScheduleItem, role: BotRole): String = withContext(Dispatchers.IO) {
        // 构建提醒prompt - 说明这是AI角色自己的行程任务
        val time = item.datetime.format(DateTimeFormatter.ofPattern("HH:mm"))
        val prompt = "[系统]现在是 $time，${role.name} 需要执行行程任务：${item.activity}。请用第一人称描述你（${role.name}）将如何完成这个任务，以自然的方式表达。"

        Log.d(tag, "Calling ResponseGenerator.generate() with prompt: $prompt")

        // 1. Intent recognition (key step for tool injection) - 与普通聊天一致的逻辑
        val userInput = UserInput(
            text = prompt,
            audioData = null,
            imageData = null,
            sessionId = "itinerary_${item.id}"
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
            sessionId = "itinerary_${item.id}",
            messages = emptyList(),
            longTermSummary = prompt,
            metadata = ContextMetadata()
        )
        val constraints = GenerationConstraints(
            maxTokens = 500,
            temperature = 0.7f,
            responseLength = com.example.chat.core.response.ResponseLength.MEDIUM
        )

        // 4. Build GenerationRequest with tools injected - 与普通聊天一致的逻辑
        val request = GenerationRequest(
            intent = intentResult,
            context = conversationContext,
            role = role,
            constraints = constraints,
            tools = enabledTools  // Inject MCP tools
        )

        // 5. Call LLM using ResponseGenerator.generate (same as normal chat)
        Log.d(tag, "Calling ResponseGenerator.generate()...")
        return@withContext try {
            val response = responseGenerator.generate(request)
            Log.d(tag, "ResponseGenerator returned: ${response::class.simpleName}")

            when (response) {
                is Response.TextResponse -> {
                    Log.d(tag, "TextResponse text: ${response.text.take(100)}")
                    response.text
                }
                is Response.ErrorResponse -> {
                    Log.e(tag, "ErrorResponse: ${response.message}")
                    "提醒：${item.activity}"
                }
                else -> {
                    Log.w(tag, "Unexpected response type: ${response::class.simpleName}")
                    "提醒：${item.activity}"
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "LLM call failed: ${e.message}", e)
            "提醒：${item.activity}"
        }
    }

    /**
     * 生成自拍照片
     * 根据行程中的 photoContext 生成 AI 角色的自拍照
     */
    private suspend fun generateSelfie(context: Context, item: ScheduleItem, role: BotRole): String? {
        return withContext(Dispatchers.IO) {
            try {
                val photoContext = item.photoContext ?: return@withContext null

                // 构建图片生成 prompt，包含角色信息
                val personality = role.personality
                val traits = if (personality.traits.isNotEmpty()) {
                    personality.traits.joinToString("、") { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } }
                } else {
                    "友好、专业"
                }

                // 获取参考图片信息
                val referenceResourceNames = secureStorage.getImageGenReferenceResources()
                val hasReference = referenceResourceNames.isNotEmpty()
                val referenceDesc = if (hasReference) {
                    "【参考图】请严格按照参考图中的角色形象生成，参考图包含：${referenceResourceNames.joinToString("、")}"
                } else {
                    ""
                }

                val prompt = """
【AI角色自拍照 - 严格自拍角度】

$referenceDesc

角色信息：
- 姓名：${role.name}
- 角色描述：${role.description.take(100)}
- 性格特点：$traits
- 说话风格：${role.personality.speakingStyle.name.lowercase().replaceFirstChar { it.uppercase() }}

当前行程任务：
- 活动：${item.activity}
- 场景描述：$photoContext
${item.location?.let { "- 地点：$it" } ?: ""}
${item.dressCode?.let { "- 穿着要求：$it" } ?: ""}

【强制要求 - 必须严格遵守】
1. 必须是自拍照片（SELFIES），人物位于画面中心
2. 必须严格按照参考图中的角色形象生成
3. 必须是自拍角度：一只手臂伸长举着手机/相机拍摄，设备边缘可见
4. 人物表情和姿势要自然，符合当前活动场景
5. 背景要与活动地点相符，简洁不杂乱
6. 正面照或微侧角度，胸部以上 selfie 构图
7. 光线充足，避免过曝或过暗
8. 真实手机自拍风格，不要使用美颜或滤镜效果过重的效果
9. 比例：9:16 竖幅（手机自拍比例）
                """.trimIndent()

                Log.d(tag, "Generating selfie with prompt: $prompt")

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

                // 获取参考图片（如果有的话）
                val referenceImages = if (referenceResourceNames.isNotEmpty()) {
                    imageService.resourcesToBase64List(referenceResourceNames)
                } else {
                    emptyList()
                }

                // 调用图片生成服务
                val result = imageService.generateImage(prompt, params, referenceImages)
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
     * 保存消息到会话（在聊天界面显示）
     * 图片和文本分开显示：先发图片消息，再发文本消息
     */
    private suspend fun saveMessageToSession(roleId: String, content: String, senderName: String, imagePath: String? = null): String {
        return withContext(Dispatchers.IO) {
            try {
                // Get or create session for this role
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

                var lastMessageId = ""

                // 1. 如果有图片，先保存图片消息
                if (!imagePath.isNullOrBlank()) {
                    val imageMessageId = UUID.randomUUID().toString()
                    val imageMetadataJson = gson.toJson(mapOf("imageUrl" to imagePath))
                    val imageMessage = MessageEntity(
                        id = imageMessageId,
                        sessionId = session.id,
                        sender = "bot",
                        type = "IMAGE",
                        content = "图片",
                        timestamp = System.currentTimeMillis(),
                        metadataJson = imageMetadataJson
                    )
                    messageDao.insertMessage(imageMessage)
                    lastMessageId = imageMessageId
                    Log.d(tag, "Image message saved: $imageMessageId, path: $imagePath")
                }

                // 2. 保存文本消息
                val textMessageId = UUID.randomUUID().toString()
                val textMessage = MessageEntity(
                    id = textMessageId,
                    sessionId = session.id,
                    sender = "bot",
                    type = "TEXT",
                    content = content,
                    timestamp = System.currentTimeMillis() + 1  // 确保文本在图片之后
                )
                messageDao.insertMessage(textMessage)
                lastMessageId = textMessageId

                // Update session timestamp
                sessionDao.updateTimestamp(session.id, textMessage.timestamp)

                Log.d(tag, "Text message saved to session: $textMessageId")
                lastMessageId
            } catch (e: Exception) {
                Log.e(tag, "Failed to save message to session: ${e.message}", e)
                ""
            }
        }
    }
}