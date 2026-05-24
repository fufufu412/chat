package com.example.chat.infra.cli.tools

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.ui.floating.auth.ScreenCaptureAuthActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * 截图工具类
 * 提供屏幕截图功能，返回截图文件的 URI 路径
 */
@Tool(name = "ScreenshotTool", category = "屏幕感知")
class ScreenshotTool(private val context: Context) {

    companion object {
        private const val TAG = "ScreenshotTool"
        private const val DEFAULT_QUALITY = 85
    }

    /**
     * 截取当前屏幕并保存到文件
     *
     * @param quality 压缩质量 (0-100)，默认 85
     * @return 截图文件的 URI 路径，失败时返回错误信息
     */
    @ToolMethod(title = "正在截屏", description = "截取当前屏幕画面，返回截图文件路径")
    suspend fun captureScreen(
        @ToolParam("quality", defaultValue = "85", description = "压缩质量 0-100") quality: Int = DEFAULT_QUALITY
    ): String = withContext(Dispatchers.IO) {
        // 第五层安全防护：截图前检测敏感页面
        val blockReason = withContext(Dispatchers.Main) {
            checkScreenshotSecurity()
        }
        if (blockReason != null) {
            Log.w(TAG, "截图安全拦截: $blockReason")
            return@withContext "安全拦截: $blockReason。请勿尝试绕过此限制。"
        }

        suspendCancellableCoroutine { continuation ->
            Log.i(TAG, "开始截屏")

            val safeQuality = quality.coerceIn(10, 100)

            ScreenCaptureAuthActivity.requestCapture(context) { bitmap ->
                if (bitmap != null) {
                    Log.i(TAG, "截屏成功，尺寸: ${bitmap.width}x${bitmap.height}")
                    try {
                        val result = saveBitmapToFile(bitmap, safeQuality)
                        bitmap.recycle()

                        Log.i(TAG, "截图已保存: $result")
                        continuation.resume(result)
                    } catch (e: Exception) {
                        Log.e(TAG, "保存截图失败", e)
                        continuation.resume("错误: ${e.message}")
                    }
                } else {
                    Log.e(TAG, "截屏失败")
                    continuation.resume("错误: 截屏失败，可能是用户拒绝授权")
                }
            }

            continuation.invokeOnCancellation {
                Log.w(TAG, "截屏被取消")
                ScreenCaptureAuthActivity.clearCallbacks()
            }
        }
    }

    /**
     * 截图前安全检查：检测当前页面是否包含付款码/收款码等敏感内容
     * @return 拦截原因，null 表示允许截图
     */
    private fun checkScreenshotSecurity(): String? {
        val service = UITreeAccessibilityService.getInstance() ?: return null
        val rootNode = service.rootInActiveWindow ?: return null
        try {
            val pkg = rootNode.packageName?.toString() ?: ""

            // 完全黑名单应用禁止截图
            if (UITreeSecurityFilter.isSensitiveApp(pkg)) {
                return "敏感应用禁止截图: $pkg"
            }

            // 第五层：检测二维码/付款码等敏感内容
            return UITreeSecurityFilter.detectScreenshotSensitive(rootNode)
        } finally {
            rootNode.recycle()
        }
    }

    /**
     * 保存 Bitmap 到文件
     */
    private fun saveBitmapToFile(bitmap: Bitmap, quality: Int): String {
        val screenshotsDir = File(context.cacheDir, "screenshots")
        if (!screenshotsDir.exists()) {
            screenshotsDir.mkdirs()
        }

        val fileName = "screenshot_${System.currentTimeMillis()}.jpg"
        val file = File(screenshotsDir, fileName)

        FileOutputStream(file).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
        }

        return file.absolutePath
    }
}
