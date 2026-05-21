package com.example.chat.infra.localtool.tools

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.chat.infra.llm.DoubaoContent
import com.example.chat.infra.llm.DoubaoInput
import com.example.chat.infra.llm.DoubaoRequest
import com.example.chat.infra.llm.DoubaoResponse
import com.example.chat.infra.localtool.anno.ToolParam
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
 * 调用 LLM Vision API 分析图片内容
 */
class VisionTool(private val context: Context) {

    companion object {
        private const val TAG = "VisionTool"
        private const val DEFAULT_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3"
    }

    private val gson = Gson()
    private val preferencesStorage = PreferencesStorage(context)
    private val secureStorage = SecureStorage(context)

    private val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * 分析图片内容
     *
     * @param imagePath 图片文件路径（来自 captureScreen 的返回值）
     * @param question 要询问关于图片的问题
     * @return 图片分析结果
     */
    suspend fun analyzeImage(
        @ToolParam("imagePath") imagePath: String?,
        @ToolParam("question") question: String?
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始分析图片: $imagePath")
            Log.i(TAG, "问题: $question")

            // 检查参数
            if (imagePath.isNullOrBlank()) {
                return@withContext "错误: 图片路径为空"
            }
            if (question.isNullOrBlank()) {
                return@withContext "错误: 问题为空"
            }

            // 检查是否是错误信息
            if (imagePath.startsWith("错误")) {
                return@withContext imagePath
            }

            // 读取图片文件并转换为 Base64
            val file = File(imagePath)
            if (!file.exists()) {
                return@withContext "错误: 图片文件不存在 - $imagePath"
            }

            val imageBytes = file.readBytes()
            val imageBase64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
            Log.i(TAG, "图片读取成功，Base64长度: ${imageBase64.length}")

            // 获取配置
            val provider = preferencesStorage.currentProvider
            val baseUrl = preferencesStorage.currentBaseUrl ?: DEFAULT_BASE_URL
            val modelId = preferencesStorage.currentModelId ?: "doubao-seed-2-0-pro-260215"

            var apiKey = secureStorage.getModelApiKey(provider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }

            if (apiKey.isNullOrBlank()) {
                return@withContext "错误: 未配置 API Key"
            }

            // 构建请求
            val inputContent = listOf(
                DoubaoContent(
                    type = "input_image",
                    imageUrl = "data:image/jpeg;base64,$imageBase64"
                ),
                DoubaoContent(
                    type = "input_text",
                    text = question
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
                return@withContext "错误: 视觉分析失败 - HTTP ${response.code}"
            }

            val responseBody = response.body?.string()
                ?: return@withContext "错误: 响应为空"

            Log.d(TAG, "API 响应: ${responseBody.take(500)}")

            // 解析响应
            val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)

            // 提取文本结果
            val messageItem = doubaoResponse.output?.filter { it.type == "message" }?.firstOrNull()
            val textContent = messageItem?.content?.filter { it.type == "output_text" }?.firstOrNull()
            val result = textContent?.text ?: "无法解析图片内容"

            Log.i(TAG, "图片分析完成，结果长度: ${result.length}")
            return@withContext result

        } catch (e: Exception) {
            Log.e(TAG, "图片分析失败", e)
            "错误: 图片分析失败 - ${e.message}"
        }
    }
}
