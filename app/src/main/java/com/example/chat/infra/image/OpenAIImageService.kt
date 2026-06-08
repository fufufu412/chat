package com.example.chat.infra.image

import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OpenAI 兼容图片生成服务
 *
 * 支持两个端点：
 * - /images/generations — 文生图（JSON 格式）
 * - /images/edits — 图生图/参考图（multipart/form-data 格式）
 *
 * 兼容所有 OpenAI 标准 API 的第三方平台（如硅基流动、零一万物等）
 */
@Singleton
class OpenAIImageService @Inject constructor(
    private val gson: Gson
) : ImageGenerationStrategy {

    private val tag = "OpenAIImageService"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override val strategyName = "openai"

    override fun supportsReferenceImages() = true

    override suspend fun generate(
        prompt: String,
        params: ImageParams,
        referenceImages: List<String>
    ): Result<GeneratedImage> = withContext(Dispatchers.IO) {
        try {
            if (referenceImages.isNotEmpty()) {
                // 有参考图 → 使用 /images/edits 端点（multipart/form-data）
                generateWithEdits(prompt, params, referenceImages)
            } else {
                // 无参考图 → 使用 /images/generations 端点（JSON）
                generateWithGenerations(prompt, params)
            }
        } catch (e: Exception) {
            Log.e(tag, "Image generation failed", e)
            Result.failure(e)
        }
    }

    /**
     * 文生图：POST /images/generations（JSON 格式）
     */
    private suspend fun generateWithGenerations(
        prompt: String,
        params: ImageParams
    ): Result<GeneratedImage> = withContext(Dispatchers.IO) {
        try {
            val requestBody = buildGenerationsBody(prompt, params)
            val json = gson.toJson(requestBody)
            Log.d(tag, "Generations request: $json")

            val body = json.toRequestBody("application/json".toMediaTypeOrNull())
            val url = "${params.baseUrl.trimEnd('/')}/images/generations"

            val request = Request.Builder()
                .url(url)
                .post(body)
                .addHeader("Authorization", "Bearer ${params.apiKey}")
                .addHeader("Content-Type", "application/json")
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Empty response"
                Log.e(tag, "Generations error: $errorBody")
                return@withContext Result.failure(Exception("HTTP ${response.code}: $errorBody"))
            }

            val responseBody = response.body?.string()
                ?: return@withContext Result.failure(Exception("Empty response"))
            Log.d(tag, "Generations response: $responseBody")

            parseImageResponse(responseBody)
        } catch (e: Exception) {
            Log.e(tag, "Generations failed", e)
            Result.failure(e)
        }
    }

    /**
     * 图生图：POST /images/edits（multipart/form-data 格式）
     * 支持最多 16 张参考图
     */
    private suspend fun generateWithEdits(
        prompt: String,
        params: ImageParams,
        referenceImages: List<String>
    ): Result<GeneratedImage> = withContext(Dispatchers.IO) {
        try {
            val url = "${params.baseUrl.trimEnd('/')}/images/edits"
            Log.d(tag, "Edits request to: $url, images: ${referenceImages.size}")

            val multipartBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", params.model)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("n", "1")
                .addFormDataPart("size", params.size)
                .addFormDataPart("response_format", params.responseFormat)

            // 添加参考图（最多 16 张）
            referenceImages.take(16).forEachIndexed { index, imageData ->
                addImageToMultipart(multipartBuilder, imageData, "image[]")
            }

            val request = Request.Builder()
                .url(url)
                .post(multipartBuilder.build())
                .addHeader("Authorization", "Bearer ${params.apiKey}")
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Empty response"
                Log.e(tag, "Edits error: $errorBody")
                return@withContext Result.failure(Exception("HTTP ${response.code}: $errorBody"))
            }

            val responseBody = response.body?.string()
                ?: return@withContext Result.failure(Exception("Empty response"))
            Log.d(tag, "Edits response: $responseBody")

            parseImageResponse(responseBody)
        } catch (e: Exception) {
            Log.e(tag, "Edits failed", e)
            Result.failure(e)
        }
    }

    /**
     * 构建 /images/generations 的请求体
     */
    private fun buildGenerationsBody(prompt: String, params: ImageParams): Map<String, Any> {
        return mapOf(
            "model" to params.model,
            "prompt" to prompt,
            "n" to 1,
            "size" to params.size,
            "response_format" to params.responseFormat
        )
    }

    /**
     * 解析图片生成响应
     * 兼容 dall-e 系列（url）和 gpt-image 系列（b64_json）
     */
    private fun parseImageResponse(responseBody: String): Result<GeneratedImage> {
        return try {
            val jsonResponse = gson.fromJson(responseBody, JsonObject::class.java)

            if (jsonResponse.has("error")) {
                val error = jsonResponse.getAsJsonObject("error")
                val message = error.get("message")?.asString ?: "Unknown error"
                return Result.failure(Exception(message))
            }

            val dataArray = jsonResponse.getAsJsonArray("data")
            if (dataArray == null || dataArray.size() == 0) {
                return Result.failure(Exception("No image data in response"))
            }

            val firstImage = dataArray[0].asJsonObject

            // 优先检查 url（dall-e 系列），再检查 b64_json（gpt-image 系列）
            val imageUrl = firstImage.get("url")?.asString
            val b64Json = firstImage.get("b64_json")?.asString
            val revisedPrompt = firstImage.get("revised_prompt")?.asString

            when {
                !imageUrl.isNullOrEmpty() -> {
                    Log.d(tag, "Image generated (url): $imageUrl")
                    Result.success(GeneratedImage(url = imageUrl, revisedPrompt = revisedPrompt))
                }
                !b64Json.isNullOrEmpty() -> {
                    // gpt-image 系列返回 base64，转为 data URI
                    val dataUri = "data:image/png;base64,$b64Json"
                    Log.d(tag, "Image generated (b64_json), length: ${b64Json.length}")
                    Result.success(GeneratedImage(url = dataUri, revisedPrompt = revisedPrompt))
                }
                else -> {
                    Result.failure(Exception("No url or b64_json in response"))
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to parse response", e)
            Result.failure(e)
        }
    }

    /**
     * 将图片数据添加到 multipart 请求
     * 支持 Base64 data URI 和 HTTP URL
     */
    private fun addImageToMultipart(
        builder: MultipartBody.Builder,
        imageData: String,
        fieldName: String
    ) {
        when {
            // Base64 data URI: data:image/png;base64,xxxxx
            imageData.startsWith("data:image/") -> {
                val base64Part = imageData.substringAfter("base64,")
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val mediaType = when {
                    imageData.contains("image/png") -> "image/png".toMediaTypeOrNull()
                    imageData.contains("image/jpeg") || imageData.contains("image/jpg") -> "image/jpeg".toMediaTypeOrNull()
                    imageData.contains("image/webp") -> "image/webp".toMediaTypeOrNull()
                    else -> "image/png".toMediaTypeOrNull()
                }
                val requestBody = bytes.toRequestBody(mediaType)
                builder.addFormDataPart(fieldName, "image.png", requestBody)
            }
            // HTTP URL — 下载后添加
            imageData.startsWith("http://") || imageData.startsWith("https://") -> {
                try {
                    val downloadRequest = Request.Builder().url(imageData).build()
                    val response = client.newCall(downloadRequest).execute()
                    val bytes = response.body?.bytes()
                    if (bytes != null) {
                        val mediaType = "image/png".toMediaTypeOrNull()
                        val requestBody = bytes.toRequestBody(mediaType)
                        builder.addFormDataPart(fieldName, "image.png", requestBody)
                    }
                } catch (e: Exception) {
                    Log.e(tag, "Failed to download image for multipart: $imageData", e)
                }
            }
            else -> {
                // 尝试作为本地文件路径处理
                try {
                    val file = java.io.File(imageData)
                    if (file.exists() && file.isFile) {
                        val bytes = file.readBytes()
                        val ext = file.extension.lowercase()
                        val mediaType = when (ext) {
                            "png" -> "image/png"
                            "jpg", "jpeg" -> "image/jpeg"
                            "webp" -> "image/webp"
                            else -> "image/png"
                        }.toMediaTypeOrNull()
                        val requestBody = bytes.toRequestBody(mediaType)
                        builder.addFormDataPart(fieldName, file.name, requestBody)
                    } else {
                        Log.w(tag, "Unsupported image format or file not found: ${imageData.take(100)}")
                    }
                } catch (e: Exception) {
                    Log.e(tag, "Failed to read local image file: ${imageData.take(100)}", e)
                }
            }
        }
    }
}
