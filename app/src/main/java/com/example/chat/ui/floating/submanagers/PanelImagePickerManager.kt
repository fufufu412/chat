package com.example.chat.ui.floating.submanagers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.net.toUri
import coil.load
import com.example.chat.R
import com.example.chat.ui.floating.auth.DeviceControlAuthActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * AI 面板图片选择管理器
 *
 * 负责：
 * - 图片选择器启动
 * - 图片预览显示
 * - 图片权限处理
 */
class PanelImagePickerManager(
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val getFloatingView: () -> View?,
    private val updateSendButtonState: () -> Unit
) {
    companion object {
        private const val TAG = "PanelImagePickerManager"
    }

    private var pendingImageUri: String? = null

    /**
     * 启动图片选择器
     */
    fun launchImagePicker() {
        Log.i(TAG, "启动图片选择器")
        DeviceControlAuthActivity.startImagePicker(context) { uri ->
            if (uri != null) {
                handleImageResult(uri)
            }
        }
    }

    /**
     * 处理图片结果
     */
    private fun handleImageResult(uri: Uri?) {
        if (uri == null) return

        Log.i(TAG, "图片获取成功: $uri")

        // 尝试获取持久化权限
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            Log.w(TAG, "无法获取持久化权限: ${e.message}")
        }

        // 复制图片到本地缓存，避免 URI 权限问题
        scope.launch(Dispatchers.IO) {
            try {
                val tempFile = File(
                    context.cacheDir,
                    "pending_image_${System.currentTimeMillis()}.jpg"
                )
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                withContext(Dispatchers.Main) {
                    setPendingImage(tempFile.toUri().toString())
                }
            } catch (e: Exception) {
                Log.e(TAG, "复制图片失败", e)
                withContext(Dispatchers.Main) {
                    setPendingImage(uri.toString())
                }
            }
        }
    }

    /**
     * 设置待发送图片
     */
    fun setPendingImage(imageUri: String) {
        pendingImageUri = imageUri
        showImagePreview(imageUri)
        updateSendButtonState()
    }

    /**
     * 清除待发送图片
     */
    fun clearPendingImage() {
        pendingImageUri = null
        hideImagePreview()
        updateSendButtonState()
    }

    /**
     * 显示图片预览
     */
    private fun showImagePreview(imageUri: String) {
        getFloatingView()?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.load(imageUri.toUri()) {
                crossfade(true)
            }
            imagePreviewContainer?.visibility = View.VISIBLE
        }
    }

    /**
     * 隐藏图片预览
     */
    private fun hideImagePreview() {
        getFloatingView()?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.setImageDrawable(null)
            imagePreviewContainer?.visibility = View.GONE
        }
    }
}