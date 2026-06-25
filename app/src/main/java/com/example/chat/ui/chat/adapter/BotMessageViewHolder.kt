package com.example.chat.ui.chat.adapter

import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.View
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.bumptech.glide.Glide
import com.example.chat.R
import com.example.chat.core.emotion.sticker.StickerEmotionMapping
import com.example.chat.databinding.ItemMessageBotBinding
import com.example.chat.infra.llm.SharedHttpClient
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

class BotMessageViewHolder(
    private val binding: ItemMessageBotBinding,
    private val onBotImageClick: ((String) -> Unit)?,
    private val onImageResourcesClick: ((List<String>, Int) -> Unit)?,
    private val onBotMessageDoubleClick: ((String) -> Unit)?,
    private val onMessageLongClick: ((ChatUiMessage, View) -> Unit)?,
    private val onQuoteClick: ((QuotedMessage) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    // 双击检测
    private val doubleClickDetector = DoubleClickDetector()

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.avatar)
    }

    /**
     * 流式增量更新：仅重渲染 Markdown 文本。
     * 用于 PAYLOAD_CONTENT_CHANGED 场景，避免全量 rebind 时的头像重载、布局重算等开销。
     */
    fun updateContent(message: ChatUiMessage) {
        bindTextAndLinkImages(message)
    }

    /**
     * 清理 ViewHolder 上的监听器与图片加载任务，避免 RecyclerView 回收后
     * 旧消息的回调继续作用到新 bind 的消息上（长按引用、引用预览、头像双击等）。
     */
    fun unbind() {
        binding.avatar.setOnClickListener(null)
        binding.avatar.setOnLongClickListener(null)
        binding.imageContent.setOnClickListener(null)
        binding.quotePreviewContainer.setOnClickListener(null)
        binding.textImageResources.setOnClickListener(null)
        binding.root.setOnLongClickListener(null)
        // 取消头像/图片未完成的 Glide/Coil 加载，避免旧图片在回收 ViewHolder 上闪烁
        Glide.with(binding.imageEmojiSticker).clear(binding.imageEmojiSticker)
        binding.avatar.let { Glide.with(it).clear(it) }
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        // 撤回状态渲染（Bot 消息正常不会被撤回，但做防御处理）
        if (message.isRevoked) {
            bindRevoked(message, showTimestamp, botAvatarPath)
            return
        }

        // 调试日志：检查 logMessageId
        Log.d("ChatMessageAdapter", "========== bind BotMessage ==========")
        Log.d("ChatMessageAdapter", "message.id: ${message.id}")
        Log.d("ChatMessageAdapter", "message.logMessageId: ${message.logMessageId}")
        Log.d("ChatMessageAdapter", "message.type: ${message.type}")

        // For IMAGE type messages, hide the text bubble and show only image
        val isImageMessage = message.type == "IMAGE"
        val isEmojiMessage = message.type == "EMOJI"
        Log.d("ChatMessageAdapter", "bind called: type=${message.type}, isImageMessage=$isImageMessage, isEmojiMessage=$isEmojiMessage, imageUrl=${message.imageUrl}")
        binding.bubble.visibility = if (isImageMessage || isEmojiMessage) View.GONE else View.VISIBLE
        // 使用 Markwon 渲染 Markdown / LaTeX（标题、代码块、公式、表格等）
        bindTextAndLinkImages(message)
        // 覆盖 Material3 运行时默认的蓝色选中效果
        binding.textMessage.highlightColor = android.graphics.Color.TRANSPARENT
        // Markwon 的 LinkifyPlugin 会处理 URL 链接，LinkMovementMethod 让链接可点击
        binding.textMessage.movementMethod = LinkMovementMethod.getInstance()

        // 确保 bubble 可点击且可聚焦
        binding.bubble.isClickable = true
        binding.bubble.isFocusable = true

        // 显示引用预览（在气泡上方）
        val quotedMsg = message.quotedMessage
        if (quotedMsg != null) {
            binding.quotePreviewContainer.visibility = View.VISIBLE
            binding.textQuoteSender.text = quotedMsg.sender
            binding.textQuoteContent.text = quotedMsg.content
            // 点击引用预览查看完整内容
            binding.quotePreviewContainer.setOnClickListener {
                onQuoteClick?.invoke(quotedMsg)
            }
            // 动态调整气泡约束：有引用时约束到引用预览下方
            val bubbleParams = binding.bubble.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            bubbleParams.topToBottom = binding.quotePreviewContainer.id
            binding.bubble.layoutParams = bubbleParams
        } else {
            binding.quotePreviewContainer.visibility = View.GONE
            // 动态调整气泡约束：无引用时约束到 textTime 下方
            val bubbleParams = binding.bubble.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            bubbleParams.topToBottom = binding.textTime.id
            binding.bubble.layoutParams = bubbleParams
        }

        // 双击头像显示日志
        binding.avatar.setOnClickListener {
            if (doubleClickDetector.isDoubleClick(message.id)) {
                // 使用 logMessageId（如果存在）来查询日志，否则使用 message.id
                val logId = message.logMessageId ?: message.id
                Log.d("ChatMessageAdapter", "Avatar double click triggered for message: ${message.id}, using logId: $logId")
                onBotMessageDoubleClick?.invoke(logId)
            }
        }

        // 长按头像显示上下文菜单
        binding.avatar.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.bubble)
            true
        }

        // For EMOJI type messages, load and display the GIF sticker
        if (isEmojiMessage) {
            binding.imageEmojiSticker.visibility = View.VISIBLE
            val emojiUri = when {
                message.localImageUri != null -> message.localImageUri
                message.imageUrl != null -> message.imageUrl
                else -> null
            }

            if (emojiUri != null) {
                Log.d("ChatMessageAdapter", "Loading emoji from: $emojiUri")
                Glide.with(binding.imageEmojiSticker.context)
                    .asGif()
                    .load(emojiUri)
                    .dontTransform()
                    .into(binding.imageEmojiSticker)
            } else if (!message.emojis.isNullOrEmpty()) {
                // Fallback: load from assets using sticker name
                val stickerName = message.emojis.first()
                val fileName = StickerEmotionMapping.getFileName(stickerName)
                if (fileName != null) {
                    val assetUri = "file:///android_asset/emoji/$fileName"
                    Log.d("ChatMessageAdapter", "Loading emoji from assets: $assetUri")
                    Glide.with(binding.imageEmojiSticker.context)
                        .asGif()
                        .load(assetUri)
                        .dontTransform()
                        .into(binding.imageEmojiSticker)
                }
            } else {
                binding.imageEmojiSticker.visibility = View.GONE
            }
        } else {
            binding.imageEmojiSticker.visibility = View.GONE
        }

        // Bot avatar - circular crop
        if (botAvatarPath != null) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.avatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            }
        }

        // WeChat style centered timestamp
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // Image - download first then load
        val hasImageUrl = message.imageUrl != null
        Log.d("ChatMessageAdapter", "imageContent visibility: $hasImageUrl, url=$hasImageUrl")
        binding.imageContent.visibility = if (hasImageUrl) View.VISIBLE else View.GONE

        // 动态修改约束：图片消息时约束到 textTime，否则约束到 bubble
        val imageParams = binding.imageContent.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (isImageMessage) {
            imageParams.topToBottom = binding.textTime.id
            // 与文本气泡保持一致的间隔 (8dp)
            imageParams.topMargin = (8 * binding.imageContent.resources.displayMetrics.density).toInt()
        } else {
            imageParams.topToBottom = binding.bubble.id
            // 图片在气泡下方时使用较小的间隔 (4dp)
            imageParams.topMargin = (4 * binding.imageContent.resources.displayMetrics.density).toInt()
        }
        binding.imageContent.layoutParams = imageParams

        message.imageUrl?.let { url ->
            // Download image to cache
            downloadAndLoadImage(url, binding.imageContent) { localPath ->
                Log.d("ChatMessageAdapter", "Image loaded from: $localPath")
                // 与用户消息图片保持相同的大小限制
                val maxSize = (240 * binding.imageContent.resources.displayMetrics.density).toInt()
                // 直接使用 File 加载本地文件（更可靠）
                binding.imageContent.load(File(localPath)) {
                    crossfade(true)
                    size(maxSize, maxSize)
                }
            }
            binding.imageContent.setOnClickListener {
                onBotImageClick?.invoke(url)
            }
        }

        // Emojis
        binding.textEmojis.isVisible = !message.emojis.isNullOrEmpty()
        binding.textEmojis.text = message.emojis?.joinToString(" ") ?: ""

        // 长按显示上下文菜单
        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.bubble)
            true
        }
    }

    private fun bindTextAndLinkImages(message: ChatUiMessage) {
        val imageUrls = ImageLinkExtractor.extract(message.content)
        val text = if (imageUrls.isEmpty()) {
            message.content
        } else {
            ImageLinkExtractor.removeStandaloneImageLinks(message.content)
        }
        MarkdownRenderer.setMarkdown(binding.textMessage, text)
        bindLinkImages(imageUrls)
    }

    private fun bindLinkImages(imageUrls: List<String>) {
        if (imageUrls.isEmpty()) {
            binding.textImageResources.visibility = View.GONE
            binding.textImageResources.setOnClickListener(null)
            return
        }

        binding.textImageResources.visibility = View.VISIBLE
        binding.textImageResources.text = "📷 有 ${imageUrls.size} 条图片资源，点击查看"
        binding.textImageResources.setOnClickListener {
            onImageResourcesClick?.invoke(imageUrls, 0)
        }
    }

    /**
     * 撤回状态渲染
     */
    private fun bindRevoked(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        binding.quotePreviewContainer.visibility = View.GONE
        binding.imageContent.visibility = View.GONE
        binding.textImageResources.visibility = View.GONE
        binding.textImageResources.setOnClickListener(null)
        binding.imageEmojiSticker.visibility = View.GONE
        binding.textEmojis.visibility = View.GONE

        binding.bubble.visibility = View.VISIBLE
        binding.textMessage.visibility = View.VISIBLE
        binding.textMessage.text = "消息已撤回"
        binding.textMessage.setTextColor(binding.textMessage.context.getColor(R.color.miku_text_secondary))
        binding.textMessage.textSize = 13f
        binding.textMessage.setTypeface(null, android.graphics.Typeface.ITALIC)

        val bubbleParams = binding.bubble.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        bubbleParams.topToBottom = binding.textTime.id
        binding.bubble.layoutParams = bubbleParams

        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        if (botAvatarPath != null) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.avatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            }
        }

        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.bubble)
            true
        }
    }

    /**
     * 增量更新撤回状态
     */
    fun updateRevokedState(message: ChatUiMessage) {
        if (message.isRevoked) {
            bindRevoked(message, binding.textTime.isVisible, null)
        }
    }

    private fun downloadAndLoadImage(url: String, imageView: ImageView, onLoaded: (String) -> Unit) {
        val context = imageView.context
        Thread {
            try {
                // 判断是否为本地文件路径
                if (url.startsWith("/data/") || url.startsWith("file://")) {
                    Handler(Looper.getMainLooper()).post {
                        onLoaded(url)
                    }
                    return@Thread
                }
                val request = Request.Builder().url(url).build()
                val response = SharedHttpClient.client.newCall(request).execute()
                if (response.isSuccessful) {
                    val inputStream = response.body?.byteStream()
                    val tempFile = File(context.cacheDir, "img_${System.currentTimeMillis()}.jpg")
                    FileOutputStream(tempFile).use { fos ->
                        inputStream?.copyTo(fos)
                    }
                    Handler(Looper.getMainLooper()).post {
                        Log.d("ChatMessageAdapter", "Image downloaded to: ${tempFile.absolutePath}")
                        onLoaded(tempFile.absolutePath)
                    }
                } else {
                    Log.e("ChatMessageAdapter", "Download failed: ${response.code}")
                }
            } catch (e: Exception) {
                Log.e("ChatMessageAdapter", "Download error: ${e.message}")
            }
        }.start()
    }
}
