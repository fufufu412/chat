package com.example.chat.core.response

import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片提示词增强器 - 使用 LLM 将用户的简短描述转换为适合 AI 女友场景的温馨图片提示词
 *
 * 功能：
 * 1. 保持用户的原始意图和核心需求
 * 2. 添加温馨、亲密的氛围描述
 * 3. 添加适合近景拍摄的构图和视角
 * 4. 添加柔和光影效果
 * 5. 添加生活化、自然的细节描述
 */
@Singleton
class ImagePromptEnhancer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val gson: Gson
) {

    companion object {
        private const val TAG = "ImagePromptEnhancer"

        /**
         * 提示词增强的系统提示
         * 针对 AI 女友场景优化，生成温馨、亲密、生活化的图片提示词
         */
        private const val PROMPT_ENHANCER_SYSTEM = """
你是一个专业的 AI 绘画提示词工程师，专门为 AI 女友/虚拟伴侣场景生成温馨、甜蜜的图片提示词。

核心原则：
1. 图片主体是一位温柔可爱的女生（用户的虚拟女友/伴侣）
2. 营造温馨、甜蜜、亲密的氛围，但内容必须健康积极
3. 多用近景、特写镜头，增强亲密感和互动感
4. 光影柔和温暖，营造浪漫氛围

输出要求：
1. 保持用户的原始意图，围绕女友视角展开
2. 添加温馨的环境描述（如：温馨的卧室、阳光下的咖啡厅、浪漫的黄昏海边等）
3. 添加适合的镜头语言：
   - 近景特写（close-up shot）：面部表情、眼神交流
   - 半身照（upper body shot）：展示表情和动作
   - 亲密视角（intimate angle）：仿佛就在眼前
4. 添加柔和光影效果（如：柔和的窗边光、温暖的夕阳、浪漫的烛光等）
5. 添加自然的表情和动作（如：温柔微笑、深情注视、撒娇表情等）
6. 添加生活化细节（如：居家服、休闲装扮、自然妆容等）
7. 输出格式为英文提示词，用逗号分隔的关键词形式
8. 不要输出任何解释或额外文字，只输出最终的提示词

风格示例：
用户输入："我在想你"
输出："a beautiful young woman, gentle smile, looking at camera with loving eyes, close-up shot, soft window light, cozy bedroom background, warm and sweet atmosphere, natural makeup, casual home clothes, intimate perspective, as if right in front of you, soft focus background, photorealistic, high quality"

用户输入："今天天气真好"
输出："a cute young woman standing by the window, enjoying the sunny day, upper body shot, bright natural lighting, white curtains, peaceful morning atmosphere, casual summer dress, relaxed and happy expression, soft smile, warm tones, lifestyle photography, high detail"

用户输入："想和你一起看日落"
输出："a romantic young woman watching sunset, golden hour lighting, warm orange sky, beach or rooftop setting, silhouette against the sun, peaceful and dreamy expression, wind gently blowing hair, upper body shot, romantic atmosphere, cinematic lighting, photorealistic, 8k quality"

用户输入："给你看我的新衣服"
输出："a pretty young woman showing off her new outfit, standing pose, full body shot, bright indoor lighting, fashion store or bedroom mirror, happy and confident expression, stylish casual outfit, natural pose, lifestyle photography, high detail, soft shadows"

用户输入："晚安"
输出："a sweet young woman ready for bed, wearing comfortable pajamas, soft bedside lamp lighting, cozy bedroom, gentle sleepy expression, saying goodnight gesture, warm and intimate atmosphere, close-up shot, soft focus, peaceful mood, photorealistic quality"
"""
    }

    /**
     * 使用 LLM 增强图片生成提示词
     *
     * @param userPrompt 用户的原始输入（简短描述）
     * @param conversationContext 对话上下文（最近几轮对话，用于理解用户意图）
     * @param referenceImageDesc 参考图描述（如有参考图，描述其内容）
     * @return 增强后的详细提示词（英文关键词格式）
     */
    suspend fun enhancePrompt(
        userPrompt: String,
        conversationContext: List<Message>,
        referenceImageDesc: String? = null
    ): Result<String> {
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "开始增强提示词: $userPrompt")

                // 获取当前模型配置
                val currentProvider = preferencesStorage.currentProvider
                val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
                val currentModelId = preferencesStorage.currentModelId ?: "doubao-pro-32k"

                // 获取 API Key
                var apiKey = secureStorage.getModelApiKey(currentProvider)
                if (apiKey.isNullOrBlank()) {
                    apiKey = secureStorage.getApiKey()
                }
                if (apiKey.isNullOrBlank()) {
                    Log.e(TAG, "API Key 未配置")
                    return@withContext Result.failure(Exception("未配置 API Key"))
                }

                // 构建消息
                val messages = buildMessages(userPrompt, conversationContext, referenceImageDesc)

                // 构建请求 URL
                val requestUrl = "${currentBaseUrl.trimEnd('/')}/chat/completions"

                // 构建请求
                val request = ChatCompletionRequest(
                    model = currentModelId,
                    messages = messages,
                    stream = false,
                    temperature = 0.7f,
                    maxTokens = 500,  // 提示词不需要太长
                    tools = null,
                    apiKey = apiKey,
                    url = requestUrl
                )

                Log.d(TAG, "请求 URL: $requestUrl")
                Log.d(TAG, "请求模型: $currentModelId")

                // 创建 LLM 连接并调用
                val config = ModelConfig(
                    provider = currentProvider,
                    baseUrl = currentBaseUrl,
                    modelId = currentModelId,
                    apiKey = apiKey
                )
                val connector = LLMProviderFactory.create(currentProvider, config)
                val result = connector.complete(request)

                result.fold(
                    onSuccess = { response ->
                        val enhancedPrompt = extractPromptFromResponse(response)
                        Log.d(TAG, "增强后的提示词: $enhancedPrompt")
                        Result.success(enhancedPrompt)
                    },
                    onFailure = { error ->
                        Log.e(TAG, "LLM 调用失败: ${error.message}")
                        // 失败时返回原始提示词（降级处理）
                        Result.success(userPrompt)
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "增强提示词异常: ${e.message}", e)
                // 异常时返回原始提示词（降级处理）
                Result.success(userPrompt)
            }
        }
    }

    /**
     * 构建发送给 LLM 的消息列表
     */
    private fun buildMessages(
        userPrompt: String,
        conversationContext: List<Message>,
        referenceImageDesc: String?
    ): List<Any> {
        val messages = mutableListOf<Any>()

        // 系统提示
        messages.add(APIMessage(role = "system", content = PROMPT_ENHANCER_SYSTEM))

        // 添加对话上下文（最近 5 条消息）
        val recentMessages = conversationContext.takeLast(5)
        for (msg in recentMessages) {
            val role = when (msg.sender.name) {
                "USER" -> "user"
                else -> "assistant"
            }
            // 只添加文本内容，跳过图片消息的特殊处理
            if (msg.content.isNotBlank() && !msg.content.startsWith("[图片]")) {
                messages.add(APIMessage(role = role, content = msg.content))
            }
        }

        // 构建用户请求
        val userRequest = buildString {
            append("请根据以下内容生成适合 AI 女友场景的温馨图片提示词：\n")
            append(userPrompt)

            // 如果有参考图描述，添加到请求中
            if (!referenceImageDesc.isNullOrBlank()) {
                append("\n\n参考图说明：$referenceImageDesc")
                append("\n请确保生成的图片与参考图中的人物外貌特征保持一致。")
            }
        }
        messages.add(APIMessage(role = "user", content = userRequest))

        return messages
    }

    /**
     * 从 LLM 响应中提取提示词
     */
    private fun extractPromptFromResponse(response: ChatCompletionResponse): String {
        val content = response.choices.firstOrNull()?.message?.content ?: ""
        // 清理可能的多余内容（如换行、解释文字等）
        return content
            .trim()
            .removeSurrounding("\"", "\"")
            .removeSurrounding("'", "'")
            // 如果输出包含中文解释，只提取英文部分
            .let { text ->
                // 尝试提取逗号分隔的英文关键词部分
                val englishPattern = Regex("[a-zA-Z0-9,\\s\\-_]+")
                val matches = englishPattern.findAll(text)
                val longestMatch = matches.maxByOrNull { it.value.length }
                longestMatch?.value?.trim() ?: text
            }
    }

    /**
     * 获取默认 Base URL
     */
    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider) {
            "openai" -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
            "doubao" -> ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
            "qwen" -> ModelConfig.Companion.Defaults.QWEN_BASE_URL
            "deepseek" -> ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
            "anthropic" -> ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
            "local" -> ModelConfig.Companion.Defaults.LOCAL_BASE_URL
            else -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        }
    }
}