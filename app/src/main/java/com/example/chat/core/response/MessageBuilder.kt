package com.example.chat.core.response

import android.util.Log
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.intent.IntentType
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ContentBlock
import com.example.chat.core.protocol.ImageUrlBlock
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 消息构建器 - 负责构建发送给 LLM 的消息列表
 * 遵循单一职责原则
 */
@Singleton
class MessageBuilder @Inject constructor(
    private val personalityPromptBuilder: com.example.chat.core.personality.PersonalityPromptBuilder
) {

    /**
     * Build messages list for LLM request
     */
    suspend fun buildMessages(request: GenerationRequest): List<Any> {
        val messages = mutableListOf<Any>()

        val role = request.role
        val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
        val botEmotion = request.botEmotionState

        // 使用新的人格化 Prompt 构建器
        val systemPrompt = if (personalityPromptBuilder.shouldUseSimplePrompt(request)) {
            // 情绪平稳时使用极简版
            personalityPromptBuilder.buildSimplePrompt(request)
        } else {
            // 情绪波动时使用完整版
            personalityPromptBuilder.buildPersonalityPrompt(request)
        }

        // 追加 MCP 服务会话上下文到 system prompt
        val finalSystemPrompt = if (request.serverSessionContext.isNotBlank()) {
            "$systemPrompt\n\n${request.serverSessionContext}"
        } else {
            systemPrompt
        }

        if (finalSystemPrompt.isNotBlank()) {
            messages.add(APIMessage(role = "system", content = finalSystemPrompt))
        }

        // Log context messages count
        Log.d("MessageBuilder", "buildMessages: context.messages.size=${request.context.messages.size}")
        Log.d("MessageBuilder", "buildMessages: userEmotion=${userEmotion.getEmotionLabel()}, botEmotion=${botEmotion?.getMoodDescription() ?: "none"}")

        // Add conversation history from context
        // 跳过最后一条用户消息（如果与当前输入相同且没有引用），避免重复
        // 注意：历史消息可能包含引用格式「引用者: 引用内容」\n用户输入
        // 如果历史消息包含引用格式且实际内容与当前输入相同，应该跳过添加当前用户输入
        val currentInput = request.intent.originalText
        val historyMessages = request.context.messages.takeLast(10)

        // 检查消息是否包含引用格式
        fun hasQuoteFormat(content: String): Boolean {
            return content.startsWith("「") && content.contains("」\n")
        }

        // 提取历史消息中的实际用户输入（去除引用格式）
        fun extractActualContent(content: String): String {
            if (hasQuoteFormat(content)) {
                val quoteEndIndex = content.indexOf("」\n")
                if (quoteEndIndex != -1) {
                    return content.substring(quoteEndIndex + 2).trim()
                }
            }
            return content.trim()
        }

        // 判断是否需要跳过添加当前用户输入
        // 条件：最后一条历史消息是用户消息，且（内容完全相同 或 包含引用格式且实际内容相同）
        val shouldSkipCurrentInput = if (historyMessages.lastOrNull()?.sender?.name == "USER") {
            val lastUserMsg = historyMessages.last()
            val actualContent = extractActualContent(lastUserMsg.content)
            // 内容完全相同，或者包含引用格式且实际内容相同
            lastUserMsg.content == currentInput.trim() ||
                (hasQuoteFormat(lastUserMsg.content) && actualContent == currentInput.trim())
        } else {
            false
        }

        val messagesToAdd = if (shouldSkipCurrentInput) {
            historyMessages  // 保留所有历史消息（包括最后一条带引用的用户消息）
        } else {
            historyMessages  // 也保留所有历史消息，后面会添加当前用户输入
        }

        var skipAddingCurrentInput = shouldSkipCurrentInput

        messagesToAdd.forEach { msg ->
            val msgRole = when (msg.sender.name) {
                "USER" -> "user"
                else -> "assistant"
            }

            // 处理图片消息：将图片转换为多模态格式
            if (msg.type.name == "IMAGE" && (msg.metadata.containsKey("imageBase64") || msg.metadata.containsKey("imageBase64List"))) {
                // 支持多图：优先使用 imageBase64List
                @Suppress("UNCHECKED_CAST")
                val imageBase64List = msg.metadata["imageBase64List"] as? List<String>
                val singleImageBase64 = msg.metadata["imageBase64"] as? String

                val allImages = mutableListOf<String>()
                if (!imageBase64List.isNullOrEmpty()) {
                    allImages.addAll(imageBase64List)
                } else if (!singleImageBase64.isNullOrEmpty()) {
                    allImages.add(singleImageBase64)
                }

                if (allImages.isNotEmpty()) {
                    // 构建多模态消息，包含文字说明和多张 Base64 图片
                    val contentBlocks = mutableListOf<ContentBlock>()
                    contentBlocks.add(ContentBlock(type = "text", text = msg.content))

                    allImages.forEach { imageBase64 ->
                        contentBlocks.add(
                            ContentBlock(
                                type = "image_url",
                                imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,$imageBase64", detail = "low")
                            )
                        )
                    }

                    messages.add(MultimodalAPIMessage(role = msgRole, content = contentBlocks))
                    Log.d("MessageBuilder", "buildMessages: adding image message from $msgRole with ${allImages.size} images")
                } else {
                    // 没有 Base64 数据，只添加文字
                    Log.d("MessageBuilder", "buildMessages: adding msg from $msgRole: ${msg.content.take(50)}")
                    messages.add(APIMessage(role = msgRole, content = msg.content))
                }
            } else if (msg.metadata.containsKey("quotedImageBase64")) {
                // 处理带引用图片的用户消息
                val quotedImageBase64 = msg.metadata["quotedImageBase64"] as? String
                if (!quotedImageBase64.isNullOrEmpty()) {
                    // 提取实际用户输入（去除引用格式）
                    val actualContent = extractActualContent(msg.content)
                    val contentBlocks = mutableListOf<ContentBlock>()
                    contentBlocks.add(ContentBlock(type = "text", text = actualContent))
                    contentBlocks.add(
                        ContentBlock(
                            type = "image_url",
                            imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,$quotedImageBase64", detail = "low")
                        )
                    )
                    messages.add(MultimodalAPIMessage(role = msgRole, content = contentBlocks))
                    Log.d("MessageBuilder", "buildMessages: adding user message with quoted image, base64 size=${quotedImageBase64.length}")
                } else {
                    Log.d("MessageBuilder", "buildMessages: adding msg from $msgRole: ${msg.content.take(50)}")
                    messages.add(APIMessage(role = msgRole, content = msg.content))
                }
            } else {
                Log.d("MessageBuilder", "buildMessages: adding msg from $msgRole: ${msg.content.take(50)}")
                messages.add(APIMessage(role = msgRole, content = msg.content))
            }
        }

        // Add current user input (with image if present)
        // 如果历史消息已经包含带引用格式的相同内容，跳过添加
        if (!skipAddingCurrentInput) {
            // 处理引用图片：如果有引用图片的 Base64 数据，需要作为多模态消息发送
            Log.d("MessageBuilder", "quotedImageData: ${request.quotedImageData?.length ?: "null"}")

            // 合并所有图片数据
            val allImages = mutableListOf<String>()
            if (request.imageDataList.isNotEmpty()) {
                allImages.addAll(request.imageDataList)
            } else if (request.imageData != null) {
                allImages.add(request.imageData)
            }

            if (request.quotedImageData != null) {
                // 构建包含引用图片的多模态消息
                val contentBlocks = mutableListOf<ContentBlock>()

                // 添加文本内容
                contentBlocks.add(ContentBlock(type = "text", text = request.intent.originalText))

                // 添加引用图片
                contentBlocks.add(
                    ContentBlock(
                        type = "image_url",
                        imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,${request.quotedImageData}", detail = "low")
                    )
                )

                // 添加用户上传的图片（支持多图）
                allImages.forEach { imageData ->
                    contentBlocks.add(
                        ContentBlock(
                            type = "image_url",
                            imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,$imageData", detail = "low")
                        )
                    )
                }

                messages.add(MultimodalAPIMessage(role = "user", content = contentBlocks))
                Log.d("MessageBuilder", "buildMessages: adding multimodal user input with quoted image, base64 size=${request.quotedImageData!!.length}, user images=${allImages.size}")
            } else if (allImages.isNotEmpty()) {
                // 构建包含多张图片的多模态消息
                val contentBlocks = mutableListOf<ContentBlock>()
                contentBlocks.add(ContentBlock(type = "text", text = request.intent.originalText))

                allImages.forEach { imageData ->
                    contentBlocks.add(
                        ContentBlock(
                            type = "image_url",
                            imageUrl = ImageUrlBlock(url = "data:image/jpeg;base64,$imageData", detail = "low")
                        )
                    )
                }

                messages.add(MultimodalAPIMessage(role = "user", content = contentBlocks))
                Log.d("MessageBuilder", "buildMessages: adding multimodal user input with ${allImages.size} images")
            } else {
                Log.d("MessageBuilder", "buildMessages: adding user input: ${request.intent.originalText.take(50)}")
                messages.add(APIMessage(role = "user", content = request.intent.originalText))
            }
        }

        Log.d("MessageBuilder", "buildMessages: total messages count = ${messages.size}")

        return messages
    }

    /**
     * Combine promptTemplate and personality context into a single prompt
     */
    fun buildCombinedPrompt(promptTemplate: String, personalityContext: String): String {
        return if (promptTemplate.isNotBlank()) {
            if (personalityContext.isNotBlank()) {
                "$promptTemplate\n\n$personalityContext"
            } else {
                promptTemplate
            }
        } else personalityContext.ifBlank {
            "你是一个友好的AI助手。"
        }
    }

    /**
     * Build personality context from role
     */
    fun buildPersonalityContext(role: BotRole): String {
        val sb = StringBuilder()
        sb.append("你是 ${role.name}。")

        if (role.description.isNotBlank()) {
            sb.append(" ${role.description}")
        }

        val personality = role.personality
        if (personality.traits.isNotEmpty()) {
            sb.append(" 性格特点: ${personality.traits.joinToString("、") { it.name.lowercase() }}")
        }

        sb.append(" 说话风格: ${personality.speakingStyle.name.lowercase()}")
        sb.append(" 回答长度: ${personality.responseLength.name.lowercase()}")
        sb.append(" 注意不要捏造用户并未提及以及你的记忆中没有的消息，但是可以对你已经知道的事情进行些许的思维发散")
        sb.append(" 重要：用户输入中的\"我\"指用户本人，不是指你。当你使用第一人称时，只代表你自己。")

        return sb.toString()
    }
}