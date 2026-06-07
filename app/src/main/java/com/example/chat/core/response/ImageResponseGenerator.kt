package com.example.chat.core.response

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.ImageParams
import com.example.chat.infra.image.ImageStrategyFactory
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片响应生成器 - 负责处理图片生成请求
 * 遵循单一职责原则
 *
 * 流程：
 * 1. 获取用户的原始提示词
 * 2. 使用 ImagePromptEnhancer 增强提示词（添加环境、光影、细节等）
 * 3. 调用图片生成 API
 */
@Singleton
class ImageResponseGenerator @Inject constructor(
    private val context: Context,
    private val gson: Gson,
    private val secureStorage: SecureStorage,
    private val imageService: DoubaoImageService,
    private val strategyFactory: ImageStrategyFactory,
    private val chatLogger: ChatLogger,
    private val promptEnhancer: ImagePromptEnhancer,
    private val roleManager: RoleManager
) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /**
     * 判断用户请求是否需要展示人物形象
     * 只有需要展示人物时才注入参考图片
     */
    private fun needsCharacterImage(userPrompt: String): Boolean {
        val prompt = userPrompt.lowercase()

        // 不需要人物形象的关键词（风景、物品、抽象等）
        val noCharacterKeywords = listOf(
            "风景", "景色", "风景照", "风景图",
            "物品", "东西", "物体",
            "食物", "美食", "菜品", "蛋糕", "甜点",
            "建筑", "房子", "大楼",
            "动物", "宠物", "猫", "狗",
            "植物", "花", "树", "草",
            "抽象", "图案", "纹理", "背景",
            "纯色", "渐变", "壁纸",
            "landscape", "scenery", "still life", "object", "food", "animal", "plant", "abstract"
        )

        // 如果明确不需要人物，返回 false
        if (noCharacterKeywords.any { prompt.contains(it) }) {
            return false
        }

        // 需要人物形象的关键词
        val characterKeywords = listOf(
            // 展示自己
            "看看你", "看看我", "给我看看", "想看看",
            "你长什么样", "你的样子", "你的照片",
            "你在干嘛", "你在做什么", "你在哪里",
            "你的状态", "今天的状态", "现在的样子",
            // 展示穿搭
            "穿", "衣服", "裙子", "裤子", "外套", "鞋子",
            "新买的", "穿搭", "搭配",
            "outfit", "dress", "wear", "clothes",
            // 展示活动
            "自拍", "照片", "合影", "拍照",
            "在做饭", "在健身", "在运动", "在看书", "在工作",
            "在睡觉", "在起床", "在洗澡", "在化妆",
            // 情感表达
            "想你了", "好想你", "思念", "想你",
            "爱你", "喜欢你", "撒娇", "卖萌",
            // 场景互动
            "一起", "和你", "我们",
            // 默认人物展示
            "生成你", "画你", "你的图", "你的形象"
        )

        return characterKeywords.any { prompt.contains(it) }
    }

    /**
     * 准备图片生成所需的上下文信息
     * 返回增强提示词所需的全部信息
     */
    suspend fun prepareImageContext(request: GenerationRequest): ImageContext {
        val userPrompt = request.rawEntities["image_prompt"]
            ?: request.originalText

        // 判断是否需要注入人物参考图
        val needsCharacter = needsCharacterImage(userPrompt)
        Log.d("ImageResponseGenerator", "Needs character image: $needsCharacter")

        // 优先从当前角色获取参考图配置
        val activeRole = roleManager.getActiveRole()
        val roleReferenceImages = if (!activeRole?.referenceImagesJson.isNullOrEmpty()) {
            try {
                gson.fromJson(activeRole!!.referenceImagesJson, ReferenceImagesConfig::class.java)
            } catch (e: Exception) {
                null
            }
        } else null

        // 只有需要展示人物形象时才加载参考图
        val referenceImageBase64List = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
            val localPaths = roleReferenceImages.getSortedImages().map { it.localPath }
            Log.d("ImageResponseGenerator", "Using role reference images: ${localPaths.size}")
            imageService.localImagesToBase64List(localPaths)
        } else if (needsCharacter) {
            val referenceResourceNames = secureStorage.getImageGenReferenceResources()
            if (referenceResourceNames.isNotEmpty()) {
                imageService.resourcesToBase64List(referenceResourceNames)
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        // Build reference image description for prompt enhancement
        val referenceImageDesc = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
            buildDynamicReferenceImageDescription(roleReferenceImages)
        } else if (needsCharacter) {
            val referenceResourceNames = secureStorage.getImageGenReferenceResources()
            if (referenceResourceNames.isNotEmpty()) {
                buildReferenceImageDescription(referenceResourceNames)
            } else {
                null
            }
        } else {
            null
        }

        // Build system prompt describing the reference images
        val systemPrompt = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
            buildDynamicImageGenSystemPrompt(roleReferenceImages)
        } else if (needsCharacter) {
            val referenceResourceNames = secureStorage.getImageGenReferenceResources()
            if (referenceResourceNames.isNotEmpty()) {
                buildImageGenSystemPrompt(referenceResourceNames)
            } else {
                ""
            }
        } else {
            ""
        }

        return ImageContext(
            userPrompt = userPrompt,
            needsCharacter = needsCharacter,
            referenceImages = referenceImageBase64List,
            referenceImageDesc = referenceImageDesc,
            systemPrompt = systemPrompt
        )
    }

    /**
     * 使用增强后的提示词生成图片
     */
    suspend fun generateImageWithEnhancedPrompt(
        request: GenerationRequest,
        imageContext: ImageContext,
        enhancedPrompt: String
    ): Response {
        Log.d("ImageResponseGenerator", "generateImageWithEnhancedPrompt called")
        val startTime = System.currentTimeMillis()
        val messageId = request.messageId ?: java.util.UUID.randomUUID().toString()

        return try {
            // 合并系统提示词和增强后的提示词
            val combinedPrompt = if (imageContext.systemPrompt.isNotBlank()) {
                "${imageContext.systemPrompt}\n\n$enhancedPrompt"
            } else {
                enhancedPrompt
            }

            Log.d("ImageResponseGenerator", "Generating image with prompt: $combinedPrompt")
            Log.d("ImageResponseGenerator", "Reference images count: ${imageContext.referenceImages.size}")

            // Get image generation model config
            val imageGenConfig = secureStorage.getImageGenModelConfig()
            val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""

            if (apiKey.isBlank()) {
                Log.e("ImageResponseGenerator", "API Key is empty!")
                return Response.ErrorResponse(
                    errorCode = -1,
                    message = "未配置API Key，请在设置中配置图片生成模型",
                    metadata = ResponseMetadata(
                        intent = "IMAGE_GENERATE",
                        logMessageId = messageId
                    )
                )
            }

            val provider = imageGenConfig?.provider ?: "doubao"
            val defaultModel = if (provider in listOf("doubao", "volcano", "ark")) "doubao-seedream-4-5-251128" else "dall-e-3"
            val defaultBaseUrl = if (provider in listOf("doubao", "volcano", "ark")) "https://ark.cn-beijing.volces.com/api/v3" else "https://api.openai.com/v1"
            val defaultSize = if (provider in listOf("doubao", "volcano", "ark")) "2K" else "1024x1024"

            val params = ImageParams(
                model = imageGenConfig?.modelId ?: defaultModel,
                apiKey = apiKey,
                baseUrl = imageGenConfig?.baseUrl ?: defaultBaseUrl,
                size = defaultSize
            )

            val strategy = strategyFactory.getStrategy(provider)
            val requestUrl = "${params.baseUrl.trimEnd('/')}/images/generations"
            val requestBody = gson.toJson(mapOf(
                "model" to params.model,
                "prompt" to combinedPrompt,
                "size" to params.size,
                "response_format" to params.responseFormat
            ))

            Log.d("ImageResponseGenerator", "Calling strategy: ${strategy.strategyName}...")
            val result = strategy.generate(combinedPrompt, params, imageContext.referenceImages)
            Log.d("ImageResponseGenerator", "Image generation result: ${result.isSuccess}")

            result.fold(
                onSuccess = { generatedImage ->
                    Log.d("ImageResponseGenerator", "Image generated: ${generatedImage.url}")
                    val localPath = downloadAndSaveImage(generatedImage.url)
                    val imageUrl = localPath ?: generatedImage.url
                    Log.d("ImageResponseGenerator", "Image saved locally: $imageUrl")

                    // 保存 HTTP 日志
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf(
                        "url" to generatedImage.url,
                        "revised_prompt" to (generatedImage.revisedPrompt ?: "")
                    ))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 200,
                        responseBody = responseBody,
                        intentType = "IMAGE_GENERATE",
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0
                    )

                    Response.ImageResponse(
                        imageUrl = imageUrl,
                        prompt = imageContext.userPrompt,
                        metadata = ResponseMetadata(
                            intent = "IMAGE_GENERATE",
                            logMessageId = messageId
                        )
                    )
                },
                onFailure = { error ->
                    Log.e("ImageResponseGenerator", "Image generation failed: ${error.message}")

                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf("error" to error.message))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 500,
                        responseBody = responseBody,
                        intentType = "IMAGE_GENERATE",
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0
                    )

                    Response.ErrorResponse(
                        errorCode = -1,
                        message = "图片生成失败: ${error.message}",
                        metadata = ResponseMetadata(
                            intent = "IMAGE_GENERATE",
                            logMessageId = messageId
                        )
                    )
                }
            )
        } catch (e: Exception) {
            Log.e("ImageResponseGenerator", "Image generation exception: ${e.message}", e)

            val processingTimeMs = System.currentTimeMillis() - startTime
            val requestUrl = "image-generation"
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = requestUrl,
                requestMethod = "POST",
                requestBody = null,
                responseStatusCode = 500,
                responseBody = responseBody,
                intentType = "IMAGE_GENERATE",
                modelUsed = "",
                processingTimeMs = processingTimeMs,
                tokensUsed = 0,
                responseSummary = responseBody.take(200),
                roundIndex = 0
            )

            Response.ErrorResponse(
                errorCode = -1,
                message = "图片生成异常: ${e.message}",
                metadata = ResponseMetadata(
                    intent = "IMAGE_GENERATE",
                    logMessageId = messageId
                )
            )
        }
    }

    /**
     * 简化的图片生成方法 — 供 Agent 工具调用
     * 不依赖 GenerationRequest，直接接收增强后的 prompt
     * @param needsCharacter 是否需要人物参考图
     * @return 生成的图片本地路径，失败返回 null
     */
    suspend fun generateImageDirect(enhancedPrompt: String, needsCharacter: Boolean = false): String? {
        return withContext(Dispatchers.IO) {
            try {
                val imageGenConfig = secureStorage.getImageGenModelConfig()
                val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""
                if (apiKey.isBlank()) {
                    Log.e("ImageResponseGenerator", "generateImageDirect: API Key is empty")
                    return@withContext null
                }

                val provider = imageGenConfig?.provider ?: "doubao"
                val defaultModel = if (provider in listOf("doubao", "volcano", "ark")) "doubao-seedream-4-5-251128" else "dall-e-3"
                val defaultBaseUrl = if (provider in listOf("doubao", "volcano", "ark")) "https://ark.cn-beijing.volces.com/api/v3" else "https://api.openai.com/v1"
                val defaultSize = if (provider in listOf("doubao", "volcano", "ark")) "2K" else "1024x1024"

                val params = ImageParams(
                    model = imageGenConfig?.modelId ?: defaultModel,
                    apiKey = apiKey,
                    baseUrl = imageGenConfig?.baseUrl ?: defaultBaseUrl,
                    size = defaultSize
                )

                // 加载角色参考图（与完整版逻辑一致）
                val referenceImageBase64List = if (needsCharacter) {
                    loadRoleReferenceImages()
                } else {
                    emptyList()
                }
                Log.d("ImageResponseGenerator", "generateImageDirect: provider=$provider, needsCharacter=$needsCharacter, referenceImages=${referenceImageBase64List.size}")

                val strategy = strategyFactory.getStrategy(provider)
                val result = strategy.generate(enhancedPrompt, params, referenceImageBase64List)
                result.fold(
                    onSuccess = { generatedImage ->
                        val localPath = downloadAndSaveImage(generatedImage.url)
                        localPath ?: generatedImage.url
                    },
                    onFailure = { error ->
                        Log.e("ImageResponseGenerator", "generateImageDirect failed: ${error.message}")
                        null
                    }
                )
            } catch (e: Exception) {
                Log.e("ImageResponseGenerator", "generateImageDirect exception: ${e.message}", e)
                null
            }
        }
    }

    /**
     * 获取当前角色的参考图描述 — 供 Agent 工具调用
     */
    fun getReferenceImageDescription(): String? {
        val activeRole = roleManager.getActiveRole() ?: return null
        if (activeRole.referenceImagesJson.isNullOrEmpty()) return null
        val config = try {
            gson.fromJson(activeRole.referenceImagesJson, ReferenceImagesConfig::class.java)
        } catch (e: Exception) {
            return null
        }
        if (config.images.isEmpty()) return null
        return buildDynamicReferenceImageDescription(config)
    }

    /**
     * 加载当前角色的参考图 Base64 列表
     */
    private fun loadRoleReferenceImages(): List<String> {
        val activeRole = roleManager.getActiveRole() ?: return emptyList()
        if (activeRole.referenceImagesJson.isNullOrEmpty()) return emptyList()
        val config = try {
            gson.fromJson(activeRole.referenceImagesJson, ReferenceImagesConfig::class.java)
        } catch (e: Exception) {
            return emptyList()
        }
        if (config.images.isEmpty()) return emptyList()
        val localPaths = config.getSortedImages().map { it.localPath }
        Log.d("ImageResponseGenerator", "loadRoleReferenceImages: ${localPaths.size} images")
        return imageService.localImagesToBase64List(localPaths)
    }

    /**
     * 图片生成上下文
     */
    data class ImageContext(
        val userPrompt: String,
        val needsCharacter: Boolean,
        val referenceImages: List<String>,
        val referenceImageDesc: String?,
        val systemPrompt: String
    )

    /**
     * Generate image response
     */
    suspend fun generateImageResponse(request: GenerationRequest): Response {
        Log.d("ImageResponseGenerator", "generateImageResponse called")
        val startTime = System.currentTimeMillis()
        val messageId = request.messageId ?: java.util.UUID.randomUUID().toString()

        return try {
            val userPrompt = request.rawEntities["image_prompt"]
                ?: request.originalText

            // 判断是否需要注入人物参考图
            val needsCharacter = needsCharacterImage(userPrompt)
            Log.d("ImageResponseGenerator", "Needs character image: $needsCharacter")

            // 优先从当前角色获取参考图配置
            val activeRole = roleManager.getActiveRole()
            val roleReferenceImages = if (!activeRole?.referenceImagesJson.isNullOrEmpty()) {
                try {
                    gson.fromJson(activeRole!!.referenceImagesJson, ReferenceImagesConfig::class.java)
                } catch (e: Exception) {
                    null
                }
            } else null

            // 只有需要展示人物形象时才加载参考图
            val referenceImageBase64List = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
                // 使用角色配置的本地参考图
                val localPaths = roleReferenceImages.getSortedImages().map { it.localPath }
                Log.d("ImageResponseGenerator", "Using role reference images: ${localPaths.size}")
                imageService.localImagesToBase64List(localPaths)
            } else if (needsCharacter) {
                // 回退到旧的资源方式
                val referenceResourceNames = secureStorage.getImageGenReferenceResources()
                if (referenceResourceNames.isNotEmpty()) {
                    imageService.resourcesToBase64List(referenceResourceNames)
                } else {
                    emptyList()
                }
            } else {
                // 不需要人物形象，不加载参考图
                Log.d("ImageResponseGenerator", "No character needed, skipping reference images")
                emptyList()
            }

            // Get explicitly provided reference images (URL or path as string)
            val explicitReferenceImages = request.rawEntities["reference_images"]
                ?.let { listOf(it) }
                ?: request.rawEntities["reference_image_url"]?.let { listOf(it) }
                ?: emptyList()

            // Merge: reference images first, then explicit references
            val allReferenceImages = referenceImageBase64List + explicitReferenceImages

            // Build reference image description for prompt enhancement (only when character is needed)
            val referenceImageDesc = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
                buildDynamicReferenceImageDescription(roleReferenceImages)
            } else if (needsCharacter) {
                val referenceResourceNames = secureStorage.getImageGenReferenceResources()
                if (referenceResourceNames.isNotEmpty()) {
                    buildReferenceImageDescription(referenceResourceNames)
                } else {
                    null
                }
            } else {
                null
            }

            // 使用 LLM 增强提示词（添加环境、光影、细节等描述）
            Log.d("ImageResponseGenerator", "原始提示词: $userPrompt")
            val enhancedPromptResult = promptEnhancer.enhancePrompt(
                userPrompt = userPrompt,
                conversationContext = request.context.messages,
                referenceImageDesc = referenceImageDesc
            )

            // 获取增强后的提示词，如果增强失败则使用原始提示词
            val enhancedPrompt = enhancedPromptResult.getOrDefault(userPrompt)
            Log.d("ImageResponseGenerator", "增强后的提示词: $enhancedPrompt")

            // Build system prompt describing the reference images (only when character is needed)
            val systemPrompt = if (needsCharacter && roleReferenceImages != null && roleReferenceImages.images.isNotEmpty()) {
                buildDynamicImageGenSystemPrompt(roleReferenceImages)
            } else if (needsCharacter) {
                val referenceResourceNames = secureStorage.getImageGenReferenceResources()
                if (referenceResourceNames.isNotEmpty()) {
                    buildImageGenSystemPrompt(referenceResourceNames)
                } else {
                    ""
                }
            } else {
                ""
            }

            // 合并系统提示词和增强后的提示词
            val combinedPrompt = if (systemPrompt.isNotBlank()) {
                "$systemPrompt\n\n$enhancedPrompt"
            } else {
                enhancedPrompt
            }

            Log.d("ImageResponseGenerator", "Generating image with prompt: $combinedPrompt")
            Log.d("ImageResponseGenerator", "Reference images count: ${allReferenceImages.size}")

            // Get image generation model config
            val imageGenConfig = secureStorage.getImageGenModelConfig()
            val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""

            if (apiKey.isBlank()) {
                Log.e("ImageResponseGenerator", "API Key is empty!")
                return Response.ErrorResponse(
                    errorCode = -1,
                    message = "未配置API Key，请在设置中配置图片生成模型",
                    metadata = ResponseMetadata(
                        intent = "IMAGE_GENERATE",
                        logMessageId = messageId
                    )
                )
            }

            val provider = imageGenConfig?.provider ?: "doubao"
            val defaultModel = if (provider in listOf("doubao", "volcano", "ark")) "doubao-seedream-4-5-251128" else "dall-e-3"
            val defaultBaseUrl = if (provider in listOf("doubao", "volcano", "ark")) "https://ark.cn-beijing.volces.com/api/v3" else "https://api.openai.com/v1"
            val defaultSize = if (provider in listOf("doubao", "volcano", "ark")) "2K" else "1024x1024"

            val params = ImageParams(
                model = imageGenConfig?.modelId ?: defaultModel,
                apiKey = apiKey,
                baseUrl = imageGenConfig?.baseUrl ?: defaultBaseUrl,
                size = defaultSize
            )

            val strategy = strategyFactory.getStrategy(provider)

            // 构建请求日志
            val requestUrl = "${params.baseUrl.trimEnd('/')}/images/generations"
            val requestBody = gson.toJson(mapOf(
                "model" to params.model,
                "prompt" to combinedPrompt,
                "size" to params.size,
                "response_format" to params.responseFormat
            ))

            Log.d("ImageResponseGenerator", "Calling strategy: ${strategy.strategyName}...")
            val result = strategy.generate(combinedPrompt, params, allReferenceImages)
            Log.d("ImageResponseGenerator", "Image generation result: ${result.isSuccess}")

            result.fold(
                onSuccess = { generatedImage ->
                    Log.d("ImageResponseGenerator", "Image generated: ${generatedImage.url}")
                    // Download and save image to app's filesDir
                    val localPath = downloadAndSaveImage(generatedImage.url)
                    val imageUrl = localPath ?: generatedImage.url
                    Log.d("ImageResponseGenerator", "Image saved locally: $imageUrl")

                    // 保存 HTTP 日志到数据库
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf(
                        "url" to generatedImage.url,
                        "revised_prompt" to (generatedImage.revisedPrompt ?: "")
                    ))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 200,
                        responseBody = responseBody,
                        intentType = "IMAGE_GENERATE",
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0
                    )

                    Response.ImageResponse(
                        imageUrl = imageUrl,
                        prompt = userPrompt,
                        metadata = ResponseMetadata(
                            intent = "IMAGE_GENERATE",
                            logMessageId = messageId
                        )
                    )
                },
                onFailure = { error ->
                    Log.e("ImageResponseGenerator", "Image generation failed: ${error.message}")

                    // 保存 HTTP 日志到数据库
                    val processingTimeMs = System.currentTimeMillis() - startTime
                    val responseBody = gson.toJson(mapOf("error" to error.message))
                    chatLogger.saveCompleteLog(
                        messageId = messageId,
                        requestUrl = requestUrl,
                        requestMethod = "POST",
                        requestBody = requestBody,
                        responseStatusCode = 500,
                        responseBody = responseBody,
                        intentType = "IMAGE_GENERATE",
                        modelUsed = params.model,
                        processingTimeMs = processingTimeMs,
                        tokensUsed = 0,
                        responseSummary = responseBody.take(200),
                        roundIndex = 0
                    )

                    Response.ErrorResponse(
                        errorCode = -1,
                        message = "图片生成失败: ${error.message}",
                        metadata = ResponseMetadata(
                            intent = "IMAGE_GENERATE",
                            logMessageId = messageId
                        )
                    )
                }
            )
        } catch (e: Exception) {
            Log.e("ImageResponseGenerator", "Image generation exception: ${e.message}", e)

            // 保存 HTTP 日志到数据库
            val processingTimeMs = System.currentTimeMillis() - startTime
            val requestUrl = "image-generation"
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.saveCompleteLog(
                messageId = messageId,
                requestUrl = requestUrl,
                requestMethod = "POST",
                requestBody = null,
                responseStatusCode = 500,
                responseBody = responseBody,
                intentType = "IMAGE_GENERATE",
                modelUsed = "",
                processingTimeMs = processingTimeMs,
                tokensUsed = 0,
                responseSummary = responseBody.take(200),
                roundIndex = 0
            )

            Response.ErrorResponse(
                errorCode = -1,
                message = "图片生成异常: ${e.message}",
                metadata = ResponseMetadata(
                    intent = "IMAGE_GENERATE",
                    logMessageId = messageId
                )
            )
        }
    }

    /**
     * Download image from URL/content URI and save to app's filesDir.
     * Returns local file path instead of the original URL.
     */
    private suspend fun downloadAndSaveImage(imageUrl: String): String? = withContext(Dispatchers.IO) {
        try {
            Log.d("ImageResponseGenerator", "Downloading image from: $imageUrl")

            val imageBytes = if (imageUrl.startsWith("content://")) {
                // Handle content:// URI
                val uri: Uri = imageUrl.toUri()
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext null
            } else {
                // Handle regular HTTP URL
                val request = Request.Builder()
                    .url(imageUrl)
                    .build()
                val response = httpClient.newCall(request).execute()
                if (!response.isSuccessful) {
                    Log.e("ImageResponseGenerator", "Failed to download image: ${response.code}")
                    return@withContext null
                }
                response.body?.bytes()
            }

            if (imageBytes == null || imageBytes.isEmpty()) {
                Log.e("ImageResponseGenerator", "Image data is empty")
                return@withContext null
            }

            // Save to app's filesDir
            val filename = "generated_image_${System.currentTimeMillis()}.png"
            val file = File(context.filesDir, filename)
            FileOutputStream(file).use { output ->
                output.write(imageBytes)
            }

            Log.d("ImageResponseGenerator", "Image saved to: ${file.absolutePath}")
            file.absolutePath
        } catch (e: Exception) {
            Log.e("ImageResponseGenerator", "Failed to download image: ${e.message}", e)
            null
        }
    }

    /**
     * Build system prompt for image generation that describes reference images.
     * 图1=body.jpeg（身材照）、图2=cloth.jpg（经常穿的衣服）、图3=face.jpg（面部特写照）
     */
    private fun buildImageGenSystemPrompt(referenceResourceNames: List<String>): String {
        val descriptions = referenceResourceNames.mapIndexed { index, name ->
            val desc = when (name.lowercase()) {
                "body.jpeg", "body.jpg" -> "身材照"
                "cloth.jpeg", "cloth.jpg" -> "经常穿的衣服"
                "face.jpeg", "face.jpg" -> "面部特写照"
                else -> name.substringBeforeLast(".")
            }
            "图${index + 1}=$name（$desc）"
        }
        return "【参考图说明】${descriptions.joinToString("、")}。生成你的图片的时候请参考以上图片中的人物特征,黑长直发型，每次仅有你一个人出镜，而且是的单人，不要有两个甚至多个你，没有其他人，大师级光影，高质量生成。"
    }

    /**
     * Build reference image description for prompt enhancement
     * 用于传递给 ImagePromptEnhancer，帮助 LLM 理解参考图内容
     */
    private fun buildReferenceImageDescription(referenceResourceNames: List<String>): String {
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

    /**
     * Build system prompt for dynamic reference images from role config
     * 使用用户配置的参考图和说明文字构建系统提示
     */
    private fun buildDynamicImageGenSystemPrompt(config: ReferenceImagesConfig): String {
        val sortedImages = config.getSortedImages()
        if (sortedImages.isEmpty()) return ""

        val descriptions = sortedImages.mapIndexed { index, image ->
            val desc = image.description.ifBlank {
                "参考图${index + 1}"
            }
            "图${index + 1}（$desc）"
        }

        return "【参考图说明】${descriptions.joinToString("、")}。生成你的图片的时候请参考以上图片中的人物特征，保持人物外貌一致性，每次仅有你一个人出镜，不要有两个甚至多个你，没有其他人，大师级光影，高质量生成。"
    }

    /**
     * Build reference image description for prompt enhancement from dynamic config
     */
    private fun buildDynamicReferenceImageDescription(config: ReferenceImagesConfig): String {
        val sortedImages = config.getSortedImages()
        if (sortedImages.isEmpty()) return ""

        val descriptions = sortedImages.mapIndexed { index, image ->
            val desc = image.description.ifBlank {
                "参考图${index + 1}"
            }
            "图${index + 1}: $desc"
        }

        return "参考图片包含：${descriptions.joinToString("、")}。请确保生成的图片与参考图中的人物特征保持一致。"
    }
}