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
import com.example.chat.infra.llm.SharedHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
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

    /**
     * 图片生成配置解析结果
     */
    private data class ResolvedImageConfig(
        val apiKey: String,
        val provider: String,
        val params: ImageParams
    )

    /**
     * 解析图片生成配置（API key + Provider 默认值）
     * @return 配置解析结果，API key 为空时返回 null
     */
    private fun resolveImageConfig(): ResolvedImageConfig? {
        val imageGenConfig = secureStorage.getImageGenModelConfig()
        val apiKey = imageGenConfig?.apiKey ?: secureStorage.getApiKey() ?: ""
        if (apiKey.isBlank()) {
            Log.e("ImageResponseGenerator", "API Key is empty!")
            return null
        }
        val provider = imageGenConfig?.provider ?: "doubao"
        val defaultModel = if (provider in listOf("doubao", "volcano", "ark")) "doubao-seedream-4-5-251128" else "dall-e-3"
        val defaultBaseUrl = if (provider in listOf("doubao", "volcano", "ark")) "https://ark.cn-beijing.volces.com/api/v3" else "https://api.openai.com/v1"
        val defaultSize = if (provider in listOf("doubao", "volcano", "ark")) "2K" else "1024x1024"
        return ResolvedImageConfig(
            apiKey = apiKey,
            provider = provider,
            params = ImageParams(
                model = imageGenConfig?.modelId ?: defaultModel,
                apiKey = apiKey,
                baseUrl = imageGenConfig?.baseUrl ?: defaultBaseUrl,
                size = defaultSize
            )
        )
    }

    /**
     * 构建 API key 缺失的错误响应
     */
    private fun buildApiKeyErrorResponse(messageId: String): Response.ErrorResponse {
        return Response.ErrorResponse(
            errorCode = -1,
            message = "未配置API Key，请在设置中配置图片生成模型",
            metadata = ResponseMetadata(intent = "IMAGE_GENERATE", logMessageId = messageId)
        )
    }

    /**
     * 加载参考图上下文（参考图 Base64 + 系统提示词 + 描述）
     */
    private data class ReferenceContext(
        val images: List<String>,
        val systemPrompt: String,
        val description: String?
    )

    private suspend fun loadReferenceContext(needsCharacter: Boolean): ReferenceContext {
        val activeRole = roleManager.getActiveRole()
        val roleConfig = if (!activeRole?.referenceImagesJson.isNullOrEmpty()) {
            try { gson.fromJson(activeRole!!.referenceImagesJson, ReferenceImagesConfig::class.java) } catch (e: Exception) { null }
        } else null

        val images = if (needsCharacter && roleConfig != null && roleConfig.images.isNotEmpty()) {
            val localPaths = roleConfig.getSortedImages().map { it.localPath }
            Log.d("ImageResponseGenerator", "Using role reference images: ${localPaths.size}")
            imageService.localImagesToBase64List(localPaths)
        } else if (needsCharacter) {
            val resourceNames = secureStorage.getImageGenReferenceResources()
            if (resourceNames.isNotEmpty()) imageService.resourcesToBase64List(resourceNames) else emptyList()
        } else emptyList()

        val systemPrompt = if (needsCharacter && roleConfig != null && roleConfig.images.isNotEmpty()) {
            buildDynamicImageGenSystemPrompt(roleConfig)
        } else if (needsCharacter) {
            val resourceNames = secureStorage.getImageGenReferenceResources()
            if (resourceNames.isNotEmpty()) buildImageGenSystemPrompt(resourceNames) else ""
        } else ""

        val description = if (needsCharacter && roleConfig != null && roleConfig.images.isNotEmpty()) {
            buildDynamicReferenceImageDescription(roleConfig)
        } else if (needsCharacter) {
            val resourceNames = secureStorage.getImageGenReferenceResources()
            if (resourceNames.isNotEmpty()) buildReferenceImageDescription(resourceNames) else null
        } else null

        return ReferenceContext(images, systemPrompt, description)
    }

    /**
     * 执行图片生成策略调用 + 日志记录
     * 统一 generateImageResponse / generateImageWithEnhancedPrompt 中的结果处理逻辑
     */
    private suspend fun executeGenerationStrategy(
        combinedPrompt: String,
        config: ResolvedImageConfig,
        referenceImages: List<String>,
        messageId: String,
        startTime: Long,
        userPrompt: String
    ): Response {
        val strategy = strategyFactory.getStrategy(config.provider)
        val requestUrl = "${config.params.baseUrl.trimEnd('/')}/images/generations"
        val requestBody = gson.toJson(mapOf(
            "model" to config.params.model, "prompt" to combinedPrompt,
            "size" to config.params.size, "response_format" to config.params.responseFormat
        ))

        Log.d("ImageResponseGenerator", "Calling strategy: ${strategy.strategyName}...")
        val result = strategy.generate(combinedPrompt, config.params, referenceImages)
        Log.d("ImageResponseGenerator", "Image generation result: ${result.isSuccess}")

        return result.fold(
            onSuccess = { generatedImage ->
                Log.d("ImageResponseGenerator", "Image generated: ${generatedImage.url}")
                val localPath = downloadAndSaveImage(generatedImage.url)
                val imageUrl = localPath ?: generatedImage.url
                val processingTimeMs = System.currentTimeMillis() - startTime
                val responseBody = gson.toJson(mapOf("url" to generatedImage.url, "revised_prompt" to (generatedImage.revisedPrompt ?: "")))
                chatLogger.saveCompleteLog(
                    messageId = messageId, requestUrl = requestUrl, requestMethod = "POST",
                    requestBody = requestBody, responseStatusCode = 200, responseBody = responseBody,
                    intentType = "IMAGE_GENERATE", modelUsed = config.params.model,
                    processingTimeMs = processingTimeMs, tokensUsed = 0,
                    responseSummary = responseBody.take(200), roundIndex = 0
                )
                Response.ImageResponse(imageUrl = imageUrl, prompt = userPrompt,
                    metadata = ResponseMetadata(intent = "IMAGE_GENERATE", logMessageId = messageId))
            },
            onFailure = { error ->
                Log.e("ImageResponseGenerator", "Image generation failed: ${error.message}")
                val processingTimeMs = System.currentTimeMillis() - startTime
                val responseBody = gson.toJson(mapOf("error" to error.message))
                chatLogger.saveCompleteLog(
                    messageId = messageId, requestUrl = requestUrl, requestMethod = "POST",
                    requestBody = requestBody, responseStatusCode = 500, responseBody = responseBody,
                    intentType = "IMAGE_GENERATE", modelUsed = config.params.model,
                    processingTimeMs = processingTimeMs, tokensUsed = 0,
                    responseSummary = responseBody.take(200), roundIndex = 0
                )
                Response.ErrorResponse(errorCode = -1, message = "图片生成失败: ${error.message}",
                    metadata = ResponseMetadata(intent = "IMAGE_GENERATE", logMessageId = messageId))
            }
        )
    }

    /**
     * 准备图片生成所需的上下文信息
     * 返回增强提示词所需的全部信息
     * @param needsCharacter 是否需要加载人物参考照片（由调用方决定）
     */
    suspend fun prepareImageContext(request: GenerationRequest, needsCharacter: Boolean = true): ImageContext {
        val userPrompt = request.rawEntities["image_prompt"] ?: request.originalText
        Log.d("ImageResponseGenerator", "prepareImageContext: needsCharacter=$needsCharacter")
        val refCtx = loadReferenceContext(needsCharacter)
        return ImageContext(
            userPrompt = userPrompt,
            needsCharacter = needsCharacter,
            referenceImages = refCtx.images,
            referenceImageDesc = refCtx.description,
            systemPrompt = refCtx.systemPrompt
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
            val combinedPrompt = if (imageContext.systemPrompt.isNotBlank()) {
                "${imageContext.systemPrompt}\n\n$enhancedPrompt"
            } else enhancedPrompt

            Log.d("ImageResponseGenerator", "Generating image with prompt: $combinedPrompt")
            Log.d("ImageResponseGenerator", "Reference images count: ${imageContext.referenceImages.size}")

            val config = resolveImageConfig() ?: return buildApiKeyErrorResponse(messageId)
            executeGenerationStrategy(combinedPrompt, config, imageContext.referenceImages, messageId, startTime, imageContext.userPrompt)
        } catch (e: Exception) {
            Log.e("ImageResponseGenerator", "Image generation exception: ${e.message}", e)
            val processingTimeMs = System.currentTimeMillis() - startTime
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.saveCompleteLog(
                messageId = messageId, requestUrl = "image-generation", requestMethod = "POST",
                requestBody = null, responseStatusCode = 500, responseBody = responseBody,
                intentType = "IMAGE_GENERATE", modelUsed = "", processingTimeMs = processingTimeMs,
                tokensUsed = 0, responseSummary = responseBody.take(200), roundIndex = 0
            )
            Response.ErrorResponse(errorCode = -1, message = "图片生成异常: ${e.message}",
                metadata = ResponseMetadata(intent = "IMAGE_GENERATE", logMessageId = messageId))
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
                val config = resolveImageConfig() ?: return@withContext null
                val refCtx = loadReferenceContext(needsCharacter)

                val combinedPrompt = if (refCtx.systemPrompt.isNotBlank()) {
                    "${refCtx.systemPrompt}\n\n$enhancedPrompt"
                } else enhancedPrompt
                Log.d("ImageResponseGenerator", "generateImageDirect: provider=${config.provider}, needsCharacter=$needsCharacter, referenceImages=${refCtx.images.size}")

                val strategy = strategyFactory.getStrategy(config.provider)
                val result = strategy.generate(combinedPrompt, config.params, refCtx.images)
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
    suspend fun generateImageResponse(request: GenerationRequest, needsCharacter: Boolean = true): Response {
        Log.d("ImageResponseGenerator", "generateImageResponse called")
        val startTime = System.currentTimeMillis()
        val messageId = request.messageId ?: java.util.UUID.randomUUID().toString()

        return try {
            val userPrompt = request.rawEntities["image_prompt"] ?: request.originalText
            Log.d("ImageResponseGenerator", "generateImageResponse: needsCharacter=$needsCharacter")

            // 加载参考图上下文
            val refCtx = loadReferenceContext(needsCharacter)

            // 合并显式提供的参考图
            val explicitReferenceImages = request.rawEntities["reference_images"]
                ?.let { listOf(it) }
                ?: request.rawEntities["reference_image_url"]?.let { listOf(it) }
                ?: emptyList()
            val allReferenceImages = refCtx.images + explicitReferenceImages

            // 使用 LLM 增强提示词
            Log.d("ImageResponseGenerator", "原始提示词: $userPrompt")
            val enhancedPromptResult = promptEnhancer.enhancePrompt(
                userPrompt = userPrompt,
                conversationContext = request.context.messages,
                referenceImageDesc = refCtx.description
            )
            val enhancedPrompt = enhancedPromptResult.getOrDefault(userPrompt)
            Log.d("ImageResponseGenerator", "增强后的提示词: $enhancedPrompt")

            // 合并系统提示词和增强后的提示词
            val combinedPrompt = if (refCtx.systemPrompt.isNotBlank()) {
                "${refCtx.systemPrompt}\n\n$enhancedPrompt"
            } else enhancedPrompt

            Log.d("ImageResponseGenerator", "Generating image with prompt: $combinedPrompt")
            Log.d("ImageResponseGenerator", "Reference images count: ${allReferenceImages.size}")

            val config = resolveImageConfig() ?: return buildApiKeyErrorResponse(messageId)
            executeGenerationStrategy(combinedPrompt, config, allReferenceImages, messageId, startTime, userPrompt)
        } catch (e: Exception) {
            Log.e("ImageResponseGenerator", "Image generation exception: ${e.message}", e)
            val processingTimeMs = System.currentTimeMillis() - startTime
            val responseBody = gson.toJson(mapOf("error" to e.message))
            chatLogger.saveCompleteLog(
                messageId = messageId, requestUrl = "image-generation", requestMethod = "POST",
                requestBody = null, responseStatusCode = 500, responseBody = responseBody,
                intentType = "IMAGE_GENERATE", modelUsed = "", processingTimeMs = processingTimeMs,
                tokensUsed = 0, responseSummary = responseBody.take(200), roundIndex = 0
            )
            Response.ErrorResponse(errorCode = -1, message = "图片生成异常: ${e.message}",
                metadata = ResponseMetadata(intent = "IMAGE_GENERATE", logMessageId = messageId))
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
                val response = SharedHttpClient.client.newCall(request).execute()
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

            // Save to app's filesDir，按当前角色分目录归属
            val filename = "generated_image_${System.currentTimeMillis()}.png"
            val roleId = roleManager.getActiveRole()?.id ?: com.example.chat.infra.file.RoleFileStore.DEFAULT_ROLE_ID
            val file = File(
                com.example.chat.infra.file.RoleFileStore.imageDir(context.filesDir, roleId),
                filename
            )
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