package com.example.chat.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

/**
 * 相机管理器
 * 处理相机拍照功能
 */
class CameraManager(
    private val activity: AppCompatActivity,
    private val onImageCaptured: (Uri) -> Unit,
    private val onError: (String) -> Unit = {}
) {
    companion object {
        private const val TAG = "CameraManager"
    }

    // 相机拍照临时文件
    private var cameraImageFile: File? = null

    // 相机权限请求
    private val permissionLauncher: ActivityResultLauncher<String> = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            launchCameraInternal()
        } else {
            onError("需要相机权限才能拍照")
        }
    }

    // 相机拍照
    private val cameraLauncher: ActivityResultLauncher<Uri> = activity.registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success && cameraImageFile != null && cameraImageFile!!.exists()) {
            val uri = Uri.fromFile(cameraImageFile)
            Log.i(TAG, "拍照成功: $uri")
            onImageCaptured(uri)
        } else {
            // 拍照失败或取消，清理临时文件
            cameraImageFile?.delete()
            cameraImageFile = null
            Log.w(TAG, "拍照取消或失败")
        }
    }

    /**
     * 启动相机拍照
     */
    fun launchCamera() {
        // 检查相机权限
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            // 请求相机权限
            permissionLauncher.launch(Manifest.permission.CAMERA)
        } else {
            launchCameraInternal()
        }
    }

    /**
     * 实际启动相机
     */
    private fun launchCameraInternal() {
        try {
            // 创建临时文件存储拍照结果
            cameraImageFile = File(activity.cacheDir, "camera_${System.currentTimeMillis()}.jpg")

            // 使用 FileProvider 获取 URI
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                cameraImageFile!!
            )

            Log.i(TAG, "启动相机拍照")
            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            Log.e(TAG, "启动相机失败", e)
            cameraImageFile?.delete()
            cameraImageFile = null
            onError("启动相机失败: ${e.message}")
        }
    }

    /**
     * 检查是否有相机权限
     */
    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
}
