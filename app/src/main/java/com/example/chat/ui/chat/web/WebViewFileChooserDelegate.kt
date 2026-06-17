package com.example.chat.ui.chat.web

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import com.example.chat.core.protocol.mcpapps.callback.OnShowFileChooserCallback

/**
 * WebView 文件选择回调委托。
 *
 * 单一职责：
 * - 处理 MCP Apps WebView 中 `<input type="file">` 的文件选择
 * - 管理文件选择回调（filePathCallback）的生命周期
 * - 将 acceptTypes（MIME 类型或扩展名）转换为标准 MIME 类型
 * - 根据 captureMode 选择单选或多选 launcher
 *
 * 注意：ActivityResultLauncher 必须在 Activity.onCreate 之前注册，
 * 因此 launchers 由 Activity 持有并通过构造参数传入此委托。
 */
class WebViewFileChooserDelegate(
    private val context: Context,
    private val singleFileLauncher: ActivityResultLauncher<Array<String>>,
    private val multiFileLauncher: ActivityResultLauncher<Array<String>>
) : OnShowFileChooserCallback {

    /** WebView 文件选择回调，由 launcher 结果消费后置 null */
    private var filePathCallback: android.webkit.ValueCallback<Array<Uri>>? = null

    /**
     * 处理 WebView 中的文件选择请求。
     *
     * @param filePathCallback WebView 提供的回调，用于返回选中的文件 URI
     * @param acceptTypes 接受的文件类型（MIME 类型或扩展名）
     * @param captureMode "open_multiple" 表示多选，其他值表示单选
     * @return true 表示已处理
     */
    override fun onShowFileChooser(
        filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
        acceptTypes: Array<out String>,
        captureMode: String?
    ): Boolean {
        Log.d("WebViewFileChooserDelegate", "onShowFileChooser invoked: acceptTypes=${acceptTypes.toList()}, captureMode=$captureMode")
        // 保存回调，供 launcher 使用
        this.filePathCallback = filePathCallback

        // 根据 acceptTypes 确定 MIME 类型
        val mimeTypes = acceptTypes.map { type ->
            when {
                type.contains("/") -> type
                type == ".xlsx" || type == "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                type == ".xls" || type == "xls" -> "application/vnd.ms-excel"
                type == ".csv" || type == "csv" -> "text/csv"
                type == ".pdf" || type == "pdf" -> "application/pdf"
                type == ".doc" || type == "doc" -> "application/msword"
                type == ".docx" || type == "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                type == ".txt" || type == "txt" -> "text/plain"
                type == ".json" || type == "json" -> "application/json"
                type == ".xml" || type == "xml" -> "application/xml"
                type == ".zip" || type == "zip" -> "application/zip"
                else -> "*/*"
            }
        }.filter { it != "*/*" }.toTypedArray()

        val finalMimeTypes = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes
        Log.d("WebViewFileChooserDelegate", "Launching file picker with mimeTypes=${finalMimeTypes.toList()}")

        if (captureMode == "open_multiple") {
            multiFileLauncher.launch(finalMimeTypes)
        } else {
            singleFileLauncher.launch(finalMimeTypes)
        }
        return true
    }

    /**
     * 处理单选 launcher 返回的结果。
     * 由 Activity 中的 webViewFilePickerLauncher 回调调用。
     */
    fun handleSingleFileResult(uri: Uri?) {
        val callback = filePathCallback ?: return
        if (uri != null) {
            callback.onReceiveValue(arrayOf(uri))
        } else {
            callback.onReceiveValue(null)
        }
        filePathCallback = null
    }

    /**
     * 处理多选 launcher 返回的结果。
     * 由 Activity 中的 webViewMultiFilePickerLauncher 回调调用。
     */
    fun handleMultiFileResult(uris: List<Uri>) {
        val callback = filePathCallback ?: return
        if (uris.isNotEmpty()) {
            callback.onReceiveValue(uris.toTypedArray())
        } else {
            callback.onReceiveValue(null)
        }
        filePathCallback = null
    }

    /**
     * 将 URI 内容复制到应用内部存储，返回本地 file:/// URI。
     * 解决 Photo Picker URI 临时权限问题（content://media/picker/ 离开回调后无法访问）。
     */
    fun copyUriToLocal(uri: Uri): Uri? {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val file = java.io.File(context.cacheDir, "images/${System.currentTimeMillis()}_${uri.lastPathSegment}")
            file.parentFile?.mkdirs()
            inputStream.use { input ->
                file.outputStream().use { out -> input.copyTo(out) }
            }
            Uri.fromFile(file)
        } catch (e: Exception) {
            Log.e("WebViewFileChooserDelegate", "Failed to copy URI to local: $uri", e)
            null
        }
    }
}
