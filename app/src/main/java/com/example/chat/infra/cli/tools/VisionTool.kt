package com.example.chat.infra.cli.tools

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.chat.core.role.ModelConfig
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 视觉理解工具类
 * 通过视觉模型分析截图内容，使用 LLMConnector 抽象层支持多 provider
 */
@Tool(name = "VisionTool", category = "屏幕感知")
class VisionTool(
    private val context: Context,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {

    companion object {
        private const val TAG = "VisionTool"
    }

    private val bboxPattern = Regex("<bbox>(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)</bbox>")

    /**
     * 通过视觉模型分析截图内容
     * 将截图发送给视觉模型进行分析，返回图片中的内容描述和元素坐标
     *
     * @param imagePath 图片文件路径（来自 captureScreen 的返回值）
     * @param question 要询问关于图片的问题
     * @return 视觉分析结果
     */
    @ToolMethod(title = "视觉分析截图", description = "使用视觉模型分析截图内容，回答关于图片的问题")
    suspend fun analyzeScreenshot(
        @ToolParam("imagePath", description = "截图文件路径，来自 captureScreen 的返回值") imagePath: String?,
        @ToolParam("question", description = "关于图片内容的问题") question: String?
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始视觉分析截图: $imagePath")
            Log.i(TAG, "问题: $question")

            if (question.isNullOrBlank()) {
                return@withContext "错误: 问题为空"
            }

            // 读取图片分辨率
            var imgWidth = 0
            var imgHeight = 0
            if (!imagePath.isNullOrBlank() && !imagePath.startsWith("错误")) {
                val file = File(imagePath)
                if (file.exists()) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(imagePath, options)
                    imgWidth = options.outWidth
                    imgHeight = options.outHeight
                    Log.i(TAG, "图片分辨率: ${imgWidth}x${imgHeight}")
                }
            }

            val visionResult = callVisionApi(imagePath, question, imgWidth, imgHeight)
            return@withContext visionResult

        } catch (e: Exception) {
            Log.e(TAG, "视觉分析截图失败", e)
            "错误: 视觉分析截图失败 - ${e.message}"
        }
    }

    /**
     * 通过 LLMConnector 抽象层调用视觉模型 API
     */
    private suspend fun callVisionApi(
        imagePath: String?,
        question: String?,
        imgWidth: Int,
        imgHeight: Int
    ): String {
        if (imagePath.isNullOrBlank()) {
            return "错误: 图片路径为空，无法进行视觉分析"
        }
        if (imagePath.startsWith("错误")) {
            return imagePath
        }

        val file = File(imagePath)
        if (!file.exists()) {
            return "错误: 图片文件不存在 - $imagePath"
        }

        val imageBytes = file.readBytes()
        val imageBase64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
        Log.i(TAG, "图片读取成功，Base64 长度: ${imageBase64.length}")

        // 获取配置并创建 LLMConnector
        val provider = preferencesStorage.currentProvider
        val modelId = preferencesStorage.currentModelId ?: ""
        val baseUrl = preferencesStorage.currentBaseUrl

        var apiKey = secureStorage.getModelApiKey(provider)
        if (apiKey.isNullOrBlank()) {
            apiKey = secureStorage.getApiKey()
        }
        if (apiKey.isNullOrBlank()) {
            return "错误: 未配置 API Key"
        }

        val modelConfig = ModelConfig.create(provider, modelId, apiKey, baseUrl)
        val connector = LLMProviderFactory.create(provider, modelConfig)

        // 通过 LLMConnector 抽象层调用
        val result = connector.completeWithImage(imageBase64, question ?: "", modelConfig.modelId)

        return result.fold(
            onSuccess = { response ->
                val rawResult = response.choices.firstOrNull()?.message?.content ?: "无法解析图片内容"
                val converted = convertBboxToPixels(rawResult, imgWidth, imgHeight)
                Log.i(TAG, "视觉分析完成，结果长度: ${converted.length}")
                "$converted\n\n[屏幕分辨率: ${imgWidth}x${imgHeight}，以上坐标均为实际像素坐标]"
            },
            onFailure = { e ->
                Log.e(TAG, "视觉分析失败", e)
                "错误: 视觉分析失败 - ${e.message}"
            }
        )
    }

    /**
     * 将模型返回的 bbox 归一化坐标（0-999）转换为实际像素坐标
     */
    private fun convertBboxToPixels(text: String, imgWidth: Int, imgHeight: Int): String {
        if (imgWidth <= 0 || imgHeight <= 0) return text

        return bboxPattern.replace(text) { match ->
            val x1 = match.groupValues[1].toInt()
            val y1 = match.groupValues[2].toInt()
            val x2 = match.groupValues[3].toInt()
            val y2 = match.groupValues[4].toInt()

            val px1 = (x1 * imgWidth / 999.0).toInt()
            val py1 = (y1 * imgHeight / 999.0).toInt()
            val px2 = (x2 * imgWidth / 999.0).toInt()
            val py2 = (y2 * imgHeight / 999.0).toInt()

            Log.d(TAG, "bbox 坐标转换: ($x1,$y1,$x2,$y2) -> ($px1,$py1,$px2,$py2)")
            "<bbox>$px1 $py1 $px2 $py2</bbox>"
        }
    }
}
