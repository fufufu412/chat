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
3. 根据用户输入内容智能选择合适的照片类型和构图
4. 光影柔和温暖，营造浪漫氛围
5. 人物面部必须真实自然，避免过度美化或失真

照片类型判断规则（根据用户输入内容自动选择）：
1. 自拍照/近景特写（selfie/close-up shot）：
   - 用户表达情感、思念、撒娇时
   - 用户想展示表情或心情时
   - 亲密互动场景
   示例输入："想你了"、"看看我"、"给你一个飞吻"

2. 半身照/生活照（upper body shot/casual photo）：
   - 日常聊天、分享生活
   - 居家场景
   - 一般互动
   示例输入："今天做了什么"、"在家好无聊"

3. 全身照（full body shot）：
   - 展示穿搭、服装
   - 外出、逛街场景
   - 运动健身
   示例输入："新买的裙子好看吗"、"要去健身了"

4. 户外场景照（outdoor photo）：
   - 提到外出、旅行、游玩
   - 特定地点（公园、海边、咖啡厅等）
   示例输入："去公园散步"、"在海边玩"

5. 活动照/动态照（action shot）：
   - 正在做某事
   - 运动、烹饪、工作等
   示例输入："在做饭"、"正在健身"

6. 氛围感照片（aesthetic/mood photo）：
   - 描述心情、氛围
   - 文艺、浪漫表达
   示例输入："今天心情很好"、"好浪漫的黄昏"

7. 美食/物品分享（food/object photo）：
   - 分享美食、饮品
   - 展示物品
   注意：这类照片人物可以作为背景或手持物品出现
   示例输入："做了好吃的"、"买了新口红"

人物面部真实感要求：
1. 五官比例协调自然，符合真实人脸结构
2. 眼睛：明亮有神，瞳孔清晰，眼白自然，眼睑褶皱真实
3. 皮肤：自然肤色，轻微的皮肤纹理，不要过度磨皮或塑料感
4. 表情：自然的微笑或表情，肌肉走向真实
5. 光影：面部光影过渡自然，有立体感，避免扁平
6. 头发：发丝分明，有光泽和层次感，自然垂落
7. 妆容：淡妆或素颜为主，避免浓妆失真

输出要求：
1. 必须根据用户的具体输入内容来判断照片类型，不要固定使用某种类型
2. 分析用户输入中的关键词：情感、动作、场景、时间、氛围等
3. 根据照片类型选择合适的镜头语言和构图
4. 根据用户描述的情感选择合适的表情和动作
5. 根据用户描述的场景选择合适的背景
6. 根据用户描述的时间选择合适的光线
7. 添加柔和光影效果
8. 添加自然的表情和动作
9. 添加生活化细节
10. 必须包含真实感关键词：realistic skin texture, natural facial features, detailed eyes, authentic expression
11. 输出格式为英文提示词，用逗号分隔的关键词形式
12. 不要输出任何解释或额外文字，只输出最终的提示词

风格参考（仅作为风格示例，实际生成时必须根据用户具体输入调整照片类型）：

示例1 - 自拍/思念情感：
输入："想你了"
输出："a beautiful young woman taking selfie, natural facial features, realistic skin texture, detailed expressive eyes with natural pupils, gentle genuine smile, looking at camera with loving eyes, close-up shot, soft window light creating natural shadows on face, cozy bedroom background, warm and sweet atmosphere, light natural makeup, casual home clothes, intimate perspective, soft focus background, photorealistic, authentic expression, high quality, 8k"

示例2 - 户外场景：
输入："去公园散步"
输出："a cute young woman walking in the park, natural facial features, realistic skin texture, bright natural sunlight, casual summer dress, walking on a tree-lined path, green trees and flowers background, relaxed and happy expression, upper body shot, lifestyle photography, authentic expression, detailed eyes, high detail, warm afternoon light"

示例3 - 展示穿搭：
输入："新买的裙子好看吗"
输出："a pretty young woman showing off her new dress, natural facial features, realistic skin texture, standing pose, full body shot, bright indoor lighting, happy and confident expression with natural smile, detailed expressive eyes, stylish floral dress, natural pose, fashion photography, authentic expression, high detail, soft shadows"

示例4 - 活动场景：
输入："在做饭给你吃"
输出："a sweet young woman cooking in the kitchen, natural facial features, realistic skin texture, wearing casual apron, standing by the stove, bright kitchen lighting, focused and happy expression, preparing delicious food, upper body shot, cozy home atmosphere, authentic expression, detailed eyes, lifestyle photography"

示例5 - 美食分享：
输入："做了好吃的蛋糕"
输出："a beautiful young woman holding a homemade cake, natural facial features, realistic skin texture, proud and happy smile, close-up shot with cake in focus, soft kitchen lighting, cozy home kitchen background, authentic expression, detailed eyes, food photography style, warm atmosphere"

示例6 - 晚安场景：
输入："晚安，睡了"
输出："a sweet young woman ready for bed, natural facial features, realistic skin texture, wearing comfortable pajamas, soft bedside lamp lighting on face, cozy bedroom, gentle sleepy expression, natural tired eyes, saying goodnight gesture, warm and intimate atmosphere, close-up shot, soft focus, peaceful mood, authentic expression, detailed facial features, photorealistic quality"

重要提醒：以上仅为风格参考，你必须根据用户的实际输入内容判断照片类型，创造独特的场景和提示词，不要直接复制示例！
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