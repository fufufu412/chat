package com.example.chat.infra.cli.tools

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.chat.infra.llm.providers.doubao.DoubaoContent
import com.example.chat.infra.llm.providers.doubao.DoubaoInput
import com.example.chat.infra.llm.providers.doubao.DoubaoRequest
import com.example.chat.infra.llm.providers.doubao.DoubaoResponse
import com.example.chat.infra.cli.anno.ToolParam
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 视觉理解工具类
 * 通过视觉模型分析截图内容
 */
class VisionTool(private val context: Context) {

    companion object {
        private const val TAG = "VisionTool"
        private const val DEFAULT_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3"
    }

    private val gson = Gson()
    private val preferencesStorage = PreferencesStorage(context)
    private val secureStorage = SecureStorage(context)

    private val bboxPattern = Regex("<bbox>(\\d+)\\s+(\\d+)\\s+(\\d+)\\s+(\\d+)</bbox>")

    private val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * 通过视觉模型分析截图内容
     * 将截图发送给视觉模型进行分析，返回图片中的内容描述和元素坐标
     *
     * @param imagePath 图片文件路径（来自 captureScreen 的返回值）
     * @param question 要询问关于图片的问题
     * @return 视觉分析结果
     */
    suspend fun analyzeScreenshot(
        @ToolParam("imagePath") imagePath: String?,
        @ToolParam("question") question: String?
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
     * 调用视觉模型 API
     */
    private fun callVisionApi(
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

        // 获取配置
        val provider = preferencesStorage.currentProvider
        val baseUrl = preferencesStorage.currentBaseUrl ?: DEFAULT_BASE_URL
        val modelId = preferencesStorage.currentModelId ?: "doubao-seed-2-0-pro-260215"

        var apiKey = secureStorage.getModelApiKey(provider)
        if (apiKey.isNullOrBlank()) {
            apiKey = secureStorage.getApiKey()
        }

        if (apiKey.isNullOrBlank()) {
            return "错误: 未配置 API Key"
        }

        // 构建请求
        val inputContent = listOf(
            DoubaoContent(
                type = "input_image",
                imageUrl = "data:image/jpeg;base64,$imageBase64"
            ),
            DoubaoContent(
                type = "input_text",
                text = question ?: ""
            )
        )

        val input = listOf(
            DoubaoInput(
                role = "user",
                content = inputContent
            )
        )

        val request = DoubaoRequest(
            model = modelId,
            input = input,
            stream = false,
            tools = null
        )

        val json = gson.toJson(request)
        val body = json.toRequestBody("application/json".toMediaTypeOrNull())

        val url = baseUrl.trimEnd('/') + "/responses"

        val httpRequest = Request.Builder()
            .url(url)
            .post(body)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .build()

        val response = client.newCall(httpRequest).execute()

        if (!response.isSuccessful) {
            val errorBody = response.body?.string() ?: "Unknown error"
            Log.e(TAG, "API 请求失败: HTTP ${response.code}: $errorBody")
            return "错误: 视觉分析失败 - HTTP ${response.code}"
        }

        val responseBody = response.body?.string()
            ?: return "错误: 响应为空"

        Log.d(TAG, "API 响应: ${responseBody.take(500)}")

        // 解析响应
        val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)

        val messageItem = doubaoResponse.output?.firstOrNull { it.type == "message" }
        val textContent = messageItem?.content?.firstOrNull { it.type == "output_text" }
        val rawResult = textContent?.text ?: "无法解析图片内容"

        val result = convertBboxToPixels(rawResult, imgWidth, imgHeight)

        Log.i(TAG, "视觉分析完成，结果长度: ${result.length}")
        return "$result\n\n[屏幕分辨率: ${imgWidth}x${imgHeight}，以上坐标均为实际像素坐标]"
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
