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
import com.example.chat.infra.service.accessibility.UITree
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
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
 * 优先使用 UI 树提供精确结构化数据，视觉模型作为兜底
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
     * 分析图片内容
     * 策略：UI 树为主 → 视觉模型为兜底
     *
     * @param imagePath 图片文件路径（来自 captureScreen 的返回值）
     * @param question 要询问关于图片的问题
     * @return 分析结果
     */
    suspend fun analyzeImage(
        @ToolParam("imagePath") imagePath: String?,
        @ToolParam("question") question: String?
    ): String = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始分析图片: $imagePath")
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

            // 第一优先级：尝试通过 UI 树获取结构化数据
            val uiTreeResult = tryGetUITree()
            if (uiTreeResult != null) {
                Log.i(TAG, "使用 UI 树模式，${uiTreeResult.elements.size} 个元素")
                val formatted = uiTreeResult.toFormattedString(onlyInteractive = false)

                // 打印完整格式化输出（调试用）
                Log.d(TAG, "===== 格式化 UI 树开始 =====")
                formatted.chunked(3000).forEach { chunk ->
                    Log.d(TAG, chunk)
                }
                Log.d(TAG, "===== 格式化 UI 树结束 (${formatted.length} chars) =====")

                return@withContext buildString {
                    append(formatted)
                    if (imgWidth > 0 && imgHeight > 0) {
                        appendLine("[屏幕分辨率: ${imgWidth}x${imgHeight}]")
                    }
                }
            }

            // 兜底：UI 树不可用时，使用视觉模型
            Log.i(TAG, "UI 树不可用，回退到视觉模型")
            val visionResult = callVisionApi(imagePath, question, imgWidth, imgHeight)
            return@withContext visionResult

        } catch (e: Exception) {
            Log.e(TAG, "图片分析失败", e)
            "错误: 图片分析失败 - ${e.message}"
        }
    }

    /**
     * 尝试获取 UI 树（主线程调用）
     */
    private suspend fun tryGetUITree(): com.example.chat.infra.service.accessibility.UITree? {
        return try {
            withContext(Dispatchers.Main) {
                val service = UITreeAccessibilityService.getInstance()
                if (service == null) {
                    Log.d(TAG, "无障碍服务未启用，跳过 UI 树")
                    return@withContext null
                }
                val uiTree = service.getUITree(forceRefresh = true)
                if (uiTree == null || uiTree.elements.isEmpty()) {
                    Log.w(TAG, "UI 树为空（可能是敏感应用/锁屏/系统界面）")
                    return@withContext null
                }
                uiTree
            }
        } catch (e: Exception) {
            Log.w(TAG, "获取 UI 树失败", e)
            null
        }
    }

    /**
     * 调用视觉模型 API（兜底方案）
     */
    private fun callVisionApi(
        imagePath: String?,
        question: String?,
        imgWidth: Int,
        imgHeight: Int
    ): String {
        if (imagePath.isNullOrBlank()) {
            return "错误: 图片路径为空，且无障碍服务未启用，无法分析界面"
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

        Log.i(TAG, "视觉分析完成（兜底模式），结果长度: ${result.length}")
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
