package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.response.ImagePromptEnhancer
import com.example.chat.core.response.ImageResponseGenerator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 图片生成工具
 * 供 Agent SubAgent 调用，包装 ImagePromptEnhancer 和 ImageResponseGenerator 的核心逻辑
 */
@Tool(name = "ImageGenerateTool", category = "图片生成")
class ImageGenerateTool(private val context: Context) {

    companion object {
        private const val TAG = "ImageGenerateTool"
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ImageGenerateToolEntryPoint {
        fun imagePromptEnhancer(): ImagePromptEnhancer
        fun imageResponseGenerator(): ImageResponseGenerator
    }

    private val entryPoint: ImageGenerateToolEntryPoint by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            ImageGenerateToolEntryPoint::class.java
        )
    }

    private val promptEnhancer: ImagePromptEnhancer by lazy { entryPoint.imagePromptEnhancer() }
    private val imageGenerator: ImageResponseGenerator by lazy { entryPoint.imageResponseGenerator() }

    @ToolMethod(
        name = "enhanceImagePrompt",
        title = "增强图片提示词",
        description = "将用户的图片描述增强为更详细的图片生成提示词。返回增强后的英文提示词。"
    )
    suspend fun enhanceImagePrompt(
        @ToolParam("userPrompt", description = "用户原始图片描述") userPrompt: String,
        @ToolParam("needCharacterRef", description = "是否需要人物参考图（用户说看看你、你长什么样等场景设为true）", defaultValue = "false") needCharacterRef: String
    ): String = withContext(Dispatchers.IO) {
        Log.d(TAG, "enhanceImagePrompt: userPrompt=$userPrompt, needCharacterRef=$needCharacterRef")
        // 需要人物参考时，从角色配置中获取参考图描述
        val referenceImageDesc = if (needCharacterRef.toBoolean()) {
            imageGenerator.getReferenceImageDescription()
        } else {
            null
        }
        Log.d(TAG, "referenceImageDesc: ${referenceImageDesc?.take(50)}")
        val result = promptEnhancer.enhancePrompt(
            userPrompt = userPrompt,
            conversationContext = emptyList(),
            referenceImageDesc = referenceImageDesc
        )
        result.getOrDefault(userPrompt)
    }

    @ToolMethod(
        name = "generateImage",
        title = "生成图片",
        description = "根据增强后的提示词调用图片生成API，返回生成的图片本地路径。"
    )
    suspend fun generateImage(
        @ToolParam("prompt", description = "增强后的图片提示词") prompt: String,
        @ToolParam("needCharacterRef", description = "是否需要人物参考图", defaultValue = "false") needCharacterRef: String
    ): String = withContext(Dispatchers.IO) {
        val needsCharacter = needCharacterRef.toBoolean()
        Log.d(TAG, "generateImage: prompt=${prompt.take(100)}..., needsCharacter=$needsCharacter")
        val result = imageGenerator.generateImageDirect(prompt, needsCharacter)
        result ?: "图片生成失败"
    }
}
