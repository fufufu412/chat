package com.example.chat.ui.chat.message

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.viewpager2.widget.ViewPager2
import coil.load
import com.example.chat.R
import com.example.chat.core.agent.artifact.JsonToMarkdownConverter
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.example.chat.ui.chat.adapter.ImagePreviewPagerAdapter
import com.example.chat.ui.log.MessageLogActivity
import com.example.chat.ui.common.FilePreviewWebView
import com.example.chat.ui.common.HtmlPreviewHelper
import com.example.chat.ui.common.ToastTop
import com.github.barteksc.pdfviewer.scroll.DefaultScrollHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * 消息的二级弹窗与动作处理委托
 *
 * 单一职责：
 * - 长按消息弹出的微信风格操作条（复制 / 引用 / 撤回）
 * - 复制消息到系统剪贴板
 * - 显示完整引用消息对话框
 * - 图片全屏预览 Dialog
 * - 文件预览 Dialog（WebView 加载、横竖屏切换、FileProvider 分享）
 * - 下载图片到系统相册（MediaStore 写入）
 * - 双击 Bot 消息跳转到 MessageLogActivity
 *
 * 所有需要 Activity / Context / 协程作用域的能力都通过构造参数注入，
 * 不直接持有 ChatActivity 的其它状态，确保行为与原实现完全一致。
 */
class MessageActionHandler(
    private val activity: Activity,
    private val rootView: View,
    private val lifecycleScope: LifecycleCoroutineScope,
    private val onQuoteMessage: (messageId: String, sender: String, content: String, isImage: Boolean, imageUrl: String?) -> Unit,
    private val onRevokeMessage: (messageId: String) -> Unit,
    private val onDeleteMessage: (messageId: String) -> Unit,
    private val sharedOkHttpClient: OkHttpClient
) {

    private var bubbleActionPopup: PopupWindow? = null

    /**
     * 显示消息长按上下文菜单（微信风格：气泡下方操作条）
     */
    fun showContextMenu(message: ChatUiMessage, bubbleView: View) {
        // 先关闭之前的弹出
        bubbleActionPopup?.dismiss()
        bubbleActionPopup = null

        val popupView = activity.layoutInflater.inflate(R.layout.popup_bubble_action, null)
        val actionCopy = popupView.findViewById<TextView>(R.id.actionCopy)
        val actionQuote = popupView.findViewById<TextView>(R.id.actionQuote)
        val actionRevoke = popupView.findViewById<TextView>(R.id.actionRevoke)

        // 撤回：仅用户消息可撤回
        actionRevoke.visibility = if (message.sender == Sender.USER && !message.isRevoked) View.VISIBLE else View.GONE

        actionCopy.setOnClickListener {
            bubbleActionPopup?.dismiss()
            copyMessage(message)
        }
        actionQuote.setOnClickListener {
            bubbleActionPopup?.dismiss()
            onQuoteMessage(
                message.id,
                message.sender.name,
                message.content,
                message.localImageUri != null || message.imageUrl != null,
                message.localImageUri ?: message.imageUrl
            )
        }
        actionRevoke.setOnClickListener {
            bubbleActionPopup?.dismiss()
            onRevokeMessage(message.id)
        }

        val popup = PopupWindow(
            popupView,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        // 点击外部关闭
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = 4f

        bubbleActionPopup = popup

        // 定位到气泡下方
        val location = IntArray(2)
        bubbleView.getLocationOnScreen(location)
        val anchorX = location[0]
        val anchorY = location[1] + bubbleView.height + 2

        // 计算PopupWindow水平偏移：让操作条中心对齐气泡中心
        popupView.measure(
            View.MeasureSpec.UNSPECIFIED,
            View.MeasureSpec.UNSPECIFIED
        )
        val popupWidth = popupView.measuredWidth
        val bubbleWidth = bubbleView.width
        val offsetX = (bubbleWidth - popupWidth) / 2

        // 确保不超出屏幕左边界
        val adjustedOffsetX = if (anchorX + offsetX < 0) -anchorX else offsetX
        // 确保不超出屏幕右边界
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val maxOffsetX = screenWidth - anchorX - popupWidth
        val finalOffsetX = if (adjustedOffsetX > maxOffsetX) maxOffsetX else adjustedOffsetX

        popup.showAtLocation(bubbleView, android.view.Gravity.NO_GRAVITY, anchorX + finalOffsetX, anchorY)
    }

    /**
     * 显示文件消息上下文菜单（撤回 / 分享）
     */
    fun showFileContextMenu(message: ChatUiMessage, bubbleView: View) {
        bubbleActionPopup?.dismiss()
        bubbleActionPopup = null

        val popupView = activity.layoutInflater.inflate(R.layout.popup_file_action, null)
        val actionRevoke = popupView.findViewById<TextView>(R.id.actionRevoke)
        val actionShare = popupView.findViewById<TextView>(R.id.actionShare)

        // 撤回按钮：用户消息执行撤回，Bot消息执行删除
        actionRevoke.setOnClickListener {
            bubbleActionPopup?.dismiss()
            if (message.sender == Sender.USER) {
                onRevokeMessage(message.id)
            } else {
                onDeleteMessage(message.id)
            }
        }
        actionShare.setOnClickListener {
            bubbleActionPopup?.dismiss()
            val filePath = message.filePath ?: return@setOnClickListener
            val fileName = message.fileName ?: "file"
            val fileType = message.fileType ?: "txt"
            shareFile(filePath, fileName, fileType)
        }

        val popup = PopupWindow(
            popupView,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = 4f

        bubbleActionPopup = popup

        // 定位到气泡下方
        val location = IntArray(2)
        bubbleView.getLocationOnScreen(location)
        val anchorX = location[0]
        val anchorY = location[1] + bubbleView.height + 2

        popupView.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val popupWidth = popupView.measuredWidth
        val bubbleWidth = bubbleView.width
        val offsetX = (bubbleWidth - popupWidth) / 2

        val adjustedOffsetX = if (anchorX + offsetX < 0) -anchorX else offsetX
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val maxOffsetX = screenWidth - anchorX - popupWidth
        val finalOffsetX = if (adjustedOffsetX > maxOffsetX) maxOffsetX else adjustedOffsetX

        popup.showAtLocation(bubbleView, android.view.Gravity.NO_GRAVITY, anchorX + finalOffsetX, anchorY)
    }

    /**
     * 显示语音消息上下文菜单（撤回 / 转文字）
     */
    fun showVoiceContextMenu(message: ChatUiMessage, bubbleView: View) {
        bubbleActionPopup?.dismiss()
        bubbleActionPopup = null

        val popupView = activity.layoutInflater.inflate(R.layout.popup_voice_action, null)
        val actionRevoke = popupView.findViewById<TextView>(R.id.actionRevoke)
        val actionToText = popupView.findViewById<TextView>(R.id.actionToText)

        // 撤回按钮：用户消息执行撤回，Bot消息执行删除
        actionRevoke.setOnClickListener {
            bubbleActionPopup?.dismiss()
            if (message.sender == Sender.USER) {
                onRevokeMessage(message.id)
            } else {
                onDeleteMessage(message.id)
            }
        }
        actionToText.setOnClickListener {
            bubbleActionPopup?.dismiss()
            showVoiceTextDialog(message)
        }

        val popup = PopupWindow(
            popupView,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        popup.elevation = 4f

        bubbleActionPopup = popup

        // 定位到气泡下方
        val location = IntArray(2)
        bubbleView.getLocationOnScreen(location)
        val anchorX = location[0]
        val anchorY = location[1] + bubbleView.height + 2

        popupView.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val popupWidth = popupView.measuredWidth
        val bubbleWidth = bubbleView.width
        val offsetX = (bubbleWidth - popupWidth) / 2

        val adjustedOffsetX = if (anchorX + offsetX < 0) -anchorX else offsetX
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val maxOffsetX = screenWidth - anchorX - popupWidth
        val finalOffsetX = if (adjustedOffsetX > maxOffsetX) maxOffsetX else adjustedOffsetX

        popup.showAtLocation(bubbleView, android.view.Gravity.NO_GRAVITY, anchorX + finalOffsetX, anchorY)
    }

    /**
     * 显示语音消息转文字对话框
     */
    private fun showVoiceTextDialog(message: ChatUiMessage) {
        val text = message.content.ifBlank { "无文字内容" }
        AlertDialog.Builder(activity, R.style.PixelDialog)
            .setTitle("语音转文字")
            .setMessage(text)
            .setPositiveButton("复制") { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("voice_text", text))
                ToastTop.show(rootView, "已复制")
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    /**
     * 复制消息内容到剪贴板
     */
    fun copyMessage(message: ChatUiMessage) {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("message", message.content))
        ToastTop.show(rootView, "已复制")
    }

    /**
     * 显示完整引用消息对话框
     */
    fun showQuotedDialog(quotedMessage: QuotedMessage) {
        val dialogView = activity.layoutInflater.inflate(R.layout.dialog_quoted_message, null)
        val textSender = dialogView.findViewById<TextView>(R.id.textQuoteSender)
        val textContent = dialogView.findViewById<TextView>(R.id.textQuoteContent)
        val imageContent = dialogView.findViewById<ImageView>(R.id.imageQuoteContent)

        textSender.text = quotedMessage.sender

        if (quotedMessage.isImage) {
            // 图片消息：显示图片
            textContent.visibility = View.GONE
            imageContent.visibility = View.VISIBLE

            val imageUrl = quotedMessage.imageUrl
            if (!imageUrl.isNullOrEmpty()) {
                // 加载图片
                if (imageUrl.startsWith("/") || imageUrl.startsWith("file://")) {
                    val path = if (imageUrl.startsWith("file://")) imageUrl.substring(7) else imageUrl
                    val file = java.io.File(path)
                    if (file.exists()) {
                        imageContent.load(file) {
                            crossfade(true)
                        }
                    }
                } else {
                    imageContent.load(imageUrl) {
                        crossfade(true)
                    }
                }
            }
        } else {
            // 文字消息：显示文字
            textContent.visibility = View.VISIBLE
            imageContent.visibility = View.GONE
            textContent.text = quotedMessage.content
        }

        AlertDialog.Builder(activity, R.style.PixelDialog)
            .setView(dialogView)
            .setPositiveButton("关闭", null)
            .show()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showImagePreview(imageUri: String) {
        showImagePreview(listOf(imageUri), 0)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun showImagePreview(imageUris: List<String>, initialIndex: Int) {
        val validUris = imageUris.filter { it.isNotBlank() }
        if (validUris.isEmpty()) return

        val dialog = Dialog(activity, R.style.ImagePreviewDialog)
        dialog.setContentView(R.layout.dialog_image_preview)
        dialog.setCancelable(true)

        val viewPager = dialog.findViewById<ViewPager2>(R.id.viewPagerImages)
        val dialogRootView = dialog.findViewById<View>(R.id.imagePreviewRoot)
        val textCounter = dialog.findViewById<android.widget.TextView>(R.id.textImageCounter)
        val btnPrev = dialog.findViewById<android.widget.TextView>(R.id.btnPrevImage)
        val btnNext = dialog.findViewById<android.widget.TextView>(R.id.btnNextImage)
        val startIndex = initialIndex.coerceIn(0, validUris.lastIndex)
        val hasMultipleImages = validUris.size > 1

        fun updateCounter(index: Int) {
            textCounter.visibility = if (hasMultipleImages) View.VISIBLE else View.GONE
            btnPrev.visibility = if (hasMultipleImages) View.VISIBLE else View.GONE
            btnNext.visibility = if (hasMultipleImages) View.VISIBLE else View.GONE
            textCounter.text = "${index + 1} / ${validUris.size}"
        }

        viewPager.adapter = ImagePreviewPagerAdapter(
            imageUris = validUris,
            onImageClick = {
                if (!hasMultipleImages) dialog.dismiss()
            },
            onImageLongClick = { uri ->
                downloadImage(uri)
            }
        )
        viewPager.setCurrentItem(startIndex, false)
        updateCounter(startIndex)
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateCounter(position)
            }
        })

        // 蒙版模糊背景
        dialog.window?.setDimAmount(0.85f)

        // 点击背景关闭；图片页内点击由 PhotoView 页面处理
        dialogRootView?.setOnClickListener { dialog.dismiss() }
        btnPrev.setOnClickListener {
            val previous = if (viewPager.currentItem == 0) validUris.lastIndex else viewPager.currentItem - 1
            viewPager.setCurrentItem(previous, true)
        }
        btnNext.setOnClickListener {
            val next = if (viewPager.currentItem == validUris.lastIndex) 0 else viewPager.currentItem + 1
            viewPager.setCurrentItem(next, true)
        }

        dialog.show()

        // 全屏布局
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun showFilePreview(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            ToastTop.show(rootView, "文件不存在")
            return
        }

        val dialog = Dialog(activity, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<android.widget.TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<android.widget.ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<android.widget.ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<android.webkit.WebView>(R.id.webViewPreview)
        val pdfView = dialog.findViewById<com.github.barteksc.pdfviewer.PDFView>(R.id.pdfViewPreview)

        textFileName.text = fileName
        btnClose.setOnClickListener { dialog.dismiss() }

        // HTML / HTM 文件：复用 mcpapps config 层（安全 / 性能 / CSP），跳过 preview.html 中转
        if (fileType.lowercase() in HTML_FILE_TYPES) {
            HtmlPreviewHelper.show(activity as androidx.appcompat.app.AppCompatActivity, webView, filePath, fileName)
            dialog.window?.setDimAmount(0.85f)
            dialog.show()
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            return
        }

        // PDF 文件：使用 Pdfium 原生渲染，隐藏 WebView
        if (fileType.lowercase() == "pdf") {
            webView.visibility = View.GONE
            pdfView.visibility = View.VISIBLE

            pdfView.fromFile(file)
                .enableSwipe(true)
                .swipeHorizontal(false)
                .enableDoubletap(true)
                .defaultPage(0)
                .enableAnnotationRendering(false)
                .scrollHandle(DefaultScrollHandle(activity))
                .spacing(10)
                .load()

            // 横屏/竖屏切换
            val originalOrientation = activity.requestedOrientation
            btnRotate.setOnClickListener {
                activity.requestedOrientation = if (activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
            }
            dialog.setOnDismissListener {
                activity.requestedOrientation = originalOrientation
            }

            dialog.window?.setDimAmount(0.85f)
            dialog.show()
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            return
        }

        // 横屏/竖屏切换
        val originalOrientation = activity.requestedOrientation
        btnRotate.setOnClickListener {
            activity.requestedOrientation = if (activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        dialog.setOnDismissListener {
            activity.requestedOrientation = originalOrientation
        }

        // 通过 FilePreviewRouter 统一走 AndroidDocViewer 的预览格式：
        // Office（doc/docx/xls/xlsx/ppt/pptx）+ Markdown + 文本/代码（txt/json/yaml/kt/py 等）
        // 不在此集合的格式（pdf/htm/html/图片/音视频）走原路径
        val lowerType = fileType.lowercase()
        val canPreviewByDocViewer = lowerType in setOf(
            "docx", "doc", "pptx", "ppt", "xlsx", "xls",  // Office
            "md", "markdown",  // Markdown
            // 文本/代码类（与 DocType.textExtensions 一致）
            "txt", "text", "log",
            "json", "xml", "csv", "tsv",
            "yaml", "yml", "properties", "ini", "conf", "config", "cfg",
            "java", "kt", "kts", "gradle", "js", "ts", "css", "html", "htm",
            "sql", "sh", "bat", "c", "cpp", "h", "hpp", "py", "rb", "go", "rs", "php"
        )

        if (canPreviewByDocViewer) {
            // 通过统一路由启动 DocViewerActivity,启动后立即 return,避免本地 Dialog 残留导致双重返回
            try {
                com.example.chat.infra.file.FilePreviewRouter.previewFile(activity, file.absolutePath, fileName)
                return
            } catch (e: Exception) {
                Log.e("FilePreview", "AndroidDocViewer 启动失败, 降级到 preview.html", e)
                // 降级到原有 WebView 路径（保留 FilePreviewWebView + renderContent）
            }
        }

        // PDF / HTML / 图片 / 音视频 / 降级路径：走原 WebView/Dialog 路径
        // 非 Office 文件：走 preview.html + renderContent() 注入
        var pageReady = false
        var parsedContent: String? = null
        var renderFileType: String = fileType

        fun injectIfReady() {
            val text = parsedContent ?: return
            if (!pageReady) return
            val escaped = text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            webView.evaluateJavascript("renderContent(\"$escaped\", \"$renderFileType\")", null)
        }

        FilePreviewWebView.setup(webView) {
            pageReady = true
            injectIfReady()
        }

        lifecycleScope.launch {
            parsedContent = try {
                val uri = android.net.Uri.fromFile(file)
                when (fileType.lowercase()) {
                    "pptx", "ppt" -> {
                        renderFileType = "md"
                        val parsed = com.example.chat.infra.file.FileParser.parse(activity.applicationContext, uri, fileType)
                        parsed.content
                    }
                    else -> {
                        val raw = file.readText(Charsets.UTF_8)
                        if (fileType.lowercase() == "json" && isScriptOutputArtifact(file)) {
                            renderFileType = "md"
                            JsonToMarkdownConverter.toMarkdown(raw)
                        } else {
                            raw
                        }
                    }
                }
            } catch (e: Exception) {
                "文件解析失败：${e.message}"
            }
            injectIfReady()
        }

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    fun shareFile(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            ToastTop.show(rootView, "文件不存在")
            return
        }

        val uri = androidx.core.content.FileProvider.getUriForFile(
            activity, "${activity.packageName}.fileprovider", file
        )
        val mimeType = when (fileType.lowercase()) {
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "csv" -> "text/csv"
            "md", "markdown" -> "text/markdown"
            "pdf" -> "application/pdf"
            "doc", "docx" -> "application/msword"
            "xls", "xlsx" -> "application/vnd.ms-excel"
            "ppt", "pptx" -> "application/vnd.ms-powerpoint"
            else -> "text/plain"
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(android.content.Intent.createChooser(intent, "分享文件"))
    }

    /**
     * 判断文件是否位于脚本产物目录(`filesDir/scripts-output/`)下。
     * 仅对这类文件触发 JSON → MD 自动转换,普通 JSON 文件保持原样。
     */
    private fun isScriptOutputArtifact(file: java.io.File): Boolean {
        val artifactDir = java.io.File(activity.applicationContext.filesDir, ObservationEnricher.ARTIFACT_DIR)
        return try {
            val canonicalArtifact = artifactDir.canonicalPath
            val canonicalFile = file.canonicalPath
            canonicalFile.startsWith(canonicalArtifact + java.io.File.separator) ||
                    canonicalFile == canonicalArtifact
        } catch (_: Exception) {
            false
        }
    }

    fun downloadImage(imageUrl: String?) {
        if (imageUrl.isNullOrBlank()) {
            ToastTop.show(rootView, "图片地址无效")
            return
        }

        lifecycleScope.launch {
            try {
                Log.d("ChatActivity", "Downloading image: $imageUrl")

                val imageBytes: ByteArray

                // 判断是否为本地文件路径
                if (imageUrl.startsWith("/data/") || imageUrl.startsWith("file://")) {
                    // 本地文件：直接读取文件
                    withContext(Dispatchers.IO) {
                        val file = if (imageUrl.startsWith("file://")) {
                            java.io.File(imageUrl.removePrefix("file://"))
                        } else {
                            java.io.File(imageUrl)
                        }
                        if (!file.exists()) {
                            throw Exception("文件不存在")
                        }
                        imageBytes = file.readBytes()
                    }
                } else if (imageUrl.startsWith("content://")) {
                    // Content URI：通过 ContentResolver 读取
                    withContext(Dispatchers.IO) {
                        val stream = activity.contentResolver.openInputStream(android.net.Uri.parse(imageUrl))
                            ?: throw Exception("无法读取图片")
                        stream.use { imageBytes = it.readBytes() }
                    }
                } else {
                    // 网络 URL：下载图片（复用共享 OkHttpClient）
                    val request = okhttp3.Request.Builder().url(imageUrl).build()
                    imageBytes = withContext(Dispatchers.IO) {
                        val response = sharedOkHttpClient.newCall(request).execute()
                        Log.d("ChatActivity", "Download response code: ${response.code}")

                        if (!response.isSuccessful) {
                            throw Exception("HTTP ${response.code}")
                        }

                        val body = response.body ?: throw Exception("响应为空")

                        val bytes = body.bytes()
                        if (bytes.isEmpty()) {
                            throw Exception("图片数据为空")
                        }
                        bytes
                    }
                }

                Log.d("ChatActivity", "Image size: ${imageBytes.size}")

                // Determine MIME type from URL
                val mimeType = when {
                    imageUrl.contains(".png") -> "image/png"
                    imageUrl.contains(".jpg") || imageUrl.contains(".jpeg") -> "image/jpeg"
                    imageUrl.contains(".gif") -> "image/gif"
                    imageUrl.contains(".webp") -> "image/webp"
                    else -> "image/png"
                }

                // Save to gallery using MediaStore
                val filename = "chat_image_${System.currentTimeMillis()}.jpg"
                val contentValues = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Chat")
                }

                val resolver = activity.contentResolver
                val imageUri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)

                if (imageUri == null) {
                    ToastTop.show(rootView, "保存失败: 无法创建文件")
                    return@launch
                }

                resolver.openOutputStream(imageUri)?.use { outputStream ->
                    outputStream.write(imageBytes)
                } ?: run {
                    ToastTop.show(rootView, "保存失败: 无法写入")
                    return@launch
                }

                Log.d("ChatActivity", "Image saved to: $imageUri")
                ToastTop.show(
                    rootView,
                    "图片已保存到相册",
                    actionLabel = "查看",
                    onAction = {
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                            setDataAndType(imageUri, mimeType)
                            flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        }
                        activity.startActivity(intent)
                    }
                )
            } catch (e: Exception) {
                Log.e("ChatActivity", "Download failed", e)
                val errorMsg = e.message ?: e::class.java.simpleName ?: "未知错误"
                ToastTop.show(rootView, "下载失败: $errorMsg")
            }
        }
    }

    /**
     * 显示指定消息的日志（双击Bot头像触发）
     */
    fun showLog(messageId: String) {
        Log.d("ChatActivity", "showLogForMessage called: $messageId")
        val intent = android.content.Intent(activity, MessageLogActivity::class.java)
        intent.putExtra(MessageLogActivity.EXTRA_MESSAGE_ID, messageId)
        activity.startActivity(intent)
    }

    companion object {
        /** 走 [HtmlPreviewHelper] 的文件类型（复用 mcpapps config 层） */
        private val HTML_FILE_TYPES = setOf("html", "htm")
    }
}
