package com.example.chat.ui.floating

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.net.toUri
import coil.load
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.auth.DeviceControlAuthActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 图片选择管理器
 */
class ImagePickerManager(
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val getFloatingView: () -> View?,
    private val updateFloatingUI: () -> Unit,
    private val updateSendButtonState: () -> Unit
) {
    companion object {
        private const val TAG = "ImagePickerManager"
    }

    /**
     * 启动图片选择器
     */
    fun launchImagePicker(uiState: MutableStateFlow<FloatingChatUiState>) {
        Log.i(TAG, "启动图片选择器")
        // 使用 DeviceControlAuthActivity 作为透明 Activity 来启动图片选择器
        DeviceControlAuthActivity.startImagePicker(context) { uri ->
            handleImageResult(uri, uiState)
        }
    }

    /**
     * 启动相机拍照
     */
    fun launchCamera(uiState: MutableStateFlow<FloatingChatUiState>) {
        Log.i(TAG, "启动相机拍照")
        DeviceControlAuthActivity.startCamera(context) { uri ->
            handleImageResult(uri, uiState)
        }
    }

    /**
     * 处理图片结果（选择或拍照）
     */
    private fun handleImageResult(uri: Uri?, uiState: MutableStateFlow<FloatingChatUiState>) {
        if (uri != null) {
            Log.i(TAG, "图片获取成功: $uri")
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
                        setPendingImage(tempFile.toUri().toString(), uiState)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "复制图片失败", e)
                    // 如果复制失败，直接使用原始 URI
                    withContext(Dispatchers.Main) {
                        setPendingImage(uri.toString(), uiState)
                    }
                }
            }
        }
    }

    /**
     * 设置待发送图片
     */
    fun setPendingImage(imageUri: String, uiState: MutableStateFlow<FloatingChatUiState>) {
        uiState.update { it.copy(pendingImageUri = imageUri) }
        updateFloatingUI()

        // 显示图片预览
        getFloatingView()?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.load(imageUri.toUri()) {
                crossfade(true)
                placeholder(R.drawable.pixel_placeholder)
            }
            imagePreviewContainer?.visibility = View.VISIBLE
        }

        updateSendButtonState()
    }

    /**
     * 清除待发送图片
     */
    fun clearPendingImage(uiState: MutableStateFlow<FloatingChatUiState>) {
        uiState.update { it.copy(pendingImageUri = null) }

        // 隐藏图片预览
        getFloatingView()?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.setImageDrawable(null)
            imagePreviewContainer?.visibility = View.GONE
        }

        updateSendButtonState()
    }
}
