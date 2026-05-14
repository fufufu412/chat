package com.example.chat.ui.chat.adapter

import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.bumptech.glide.Glide
import com.example.chat.R
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ItemMessageBotBinding
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.databinding.ItemMessageUserBinding
import com.example.chat.databinding.ItemMessageImageGenLoadingBinding
import com.example.chat.databinding.ItemMessageVoiceCallBinding
import com.example.chat.databinding.ItemMessageVoiceBinding
import com.example.chat.databinding.ItemMessageMcpAppBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.player.AudioPlayerController
import com.example.chat.ui.chat.QuotedMessage
import com.example.chat.ui.chat.VoiceCallMetadata
import com.example.chat.ui.components.MCPAppFullscreenDialog
import com.example.chat.ui.chat.VoiceCallStatus
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.Date
import java.util.concurrent.TimeUnit
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.GridLayoutManager
import androidx.core.view.isNotEmpty

/**
 * Chat message adapter with pixel-style rendering
 */
class ChatMessageAdapter(
    private val onImageClick: ((String) -> Unit)? = null,
    private val onBotImageClick: ((String) -> Unit)? = null,
    private val onBotMessageDoubleClick: ((String) -> Unit)? = null,  // 双击头像显示日志
    private val onQuoteMessage: ((ChatUiMessage) -> Unit)? = null,  // 引用消息回调
    private val onQuoteClick: ((QuotedMessage) -> Unit)? = null,  // 点击引用预览回调
    private var userAvatarPath: String? = null,
    private var botAvatarPath: String? = null,
    private val audioPlayerController: AudioPlayerController? = null,  // 新增
    private val mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer? = null,  // MCP Apps 渲染器
    private val mcpManager: com.example.chat.core.protocol.MCPManager? = null,  // MCP Manager（用于缓存状态检查）
    private val onMCPAppReload: ((String, String, String) -> Unit)? = null,  // MCP App 重新加载回调 (serverId, uiUri, messageId)
    private val onMCPAppTtlRenew: ((String) -> Unit)? = null  // MCP App TTL 续期回调 (messageId)
) : ListAdapter<ChatUiMessage, RecyclerView.ViewHolder>(DiffCallback()) {

    fun setBotAvatarPath(path: String?) {
        botAvatarPath = path
    }

    /**
     * 拆分用户消息：将包含图片和文字的消息拆分成多条消息
     * 多图时：每张图片单独一条消息，文字作为最后一条消息
     * 单图时：先显示图片，再显示文字
     */
    private fun splitUserMessages(messages: List<ChatUiMessage>): List<ChatUiMessage> {
        val result = mutableListOf<ChatUiMessage>()
        for (message in messages) {
            if (message.sender == Sender.USER) {
                val imageUris = message.imageUris.filter { it.isNotBlank() }
                val hasText = message.content.isNotBlank() && !message.hideTextInBubble
                val hasImages = imageUris.isNotEmpty()

                if (hasImages && hasText) {
                    // 有图片且有文字：拆分
                    // 先添加图片消息（每张图片一条消息）
                    imageUris.forEachIndexed { index, uri ->
                        result.add(message.copy(
                            id = "${message.id}_img_$index",
                            content = "",
                            localImageUri = uri,
                            imageUris = listOf(uri),  // 单图消息
                            hideTextInBubble = true,
                            quotedMessage = null  // 图片消息不显示引用
                        ))
                    }
                    // 再添加文字消息（保留引用信息）
                    result.add(message.copy(
                        id = "${message.id}_text",
                        localImageUri = null,
                        imageUris = emptyList(),
                        type = "TEXT",
                        timestamp = message.timestamp + imageUris.size, // 确保不会触发时间戳显示
                        quotedMessage = message.quotedMessage  // 引用信息显示在文字消息上
                    ))
                } else if (hasImages && imageUris.size > 1) {
                    // 只有多图无文字：每张图片单独一条消息
                    imageUris.forEachIndexed { index, uri ->
                        result.add(message.copy(
                            id = "${message.id}_img_$index",
                            localImageUri = uri,
                            imageUris = listOf(uri),
                            hideTextInBubble = true,
                            quotedMessage = null
                        ))
                    }
                } else {
                    // 单图无文字、无图片有文字、或其他情况：保持原样
                    result.add(message)
                }
            } else {
                result.add(message)
            }
        }
        return result
    }

    override fun submitList(list: List<ChatUiMessage>?) {
        // 拆分用户消息后再提交
        super.submitList(list?.let { splitUserMessages(it) })
    }

    override fun submitList(list: List<ChatUiMessage>?, commitCallback: Runnable?) {
        // 拆分用户消息后再提交
        super.submitList(list?.let { splitUserMessages(it) }, commitCallback)
    }

    companion object {
        private const val VIEW_TYPE_USER = 0
        private const val VIEW_TYPE_BOT = 1
        private const val VIEW_TYPE_TYPING = 2
        private const val VIEW_TYPE_IMAGE_GEN_LOADING = 3
        private const val VIEW_TYPE_VOICE_CALL_USER = 4
        private const val VIEW_TYPE_VOICE_CALL_BOT = 5
        private const val VIEW_TYPE_TTS_AUDIO = 6  // TTS 音频消息
        private const val VIEW_TYPE_TTS_AUDIO_LOADING = 7  // TTS 音频加载中
        private const val VIEW_TYPE_MCP_APP = 8  // MCP App 消息

        // Payload 常量（用于部分更新）
        const val PAYLOAD_CACHE_EXPIRED = "cache_expired"
        const val PAYLOAD_CACHE_REFRESHED = "cache_refreshed"

        /**
         * Static timestamp formatter accessible from ViewHolders
         */
        fun formatTimestampStatic(timestamp: Long): String {
            val sdf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            val timeStr = sdf.format(Date(timestamp))

            val now = Calendar.getInstance()
            val msgTime = Calendar.getInstance().apply { timeInMillis = timestamp }

            return when {
                isSameDay(now, msgTime) -> timeStr
                isYesterday(now, msgTime) -> "昨天 $timeStr"
                else -> {
                    val dateSdf = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                    dateSdf.format(Date(timestamp))
                }
            }
        }

        private fun isSameDay(cal1: Calendar, cal2: Calendar): Boolean {
            return cal1.get(Calendar.YEAR) == cal2.get(Calendar.YEAR) &&
                    cal1.get(Calendar.DAY_OF_YEAR) == cal2.get(Calendar.DAY_OF_YEAR)
        }

        private fun isYesterday(today: Calendar, other: Calendar): Boolean {
            val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
            return isSameDay(yesterday, other)
        }
    }

    override fun getItemViewType(position: Int): Int {
        val message = getItem(position)
        return when {
            message.type == "IMAGE_GEN_LOADING" -> VIEW_TYPE_IMAGE_GEN_LOADING
            message.type == "VOICE_CALL" && message.sender == Sender.USER -> VIEW_TYPE_VOICE_CALL_USER
            message.type == "VOICE_CALL" && message.sender == Sender.BOT -> VIEW_TYPE_VOICE_CALL_BOT
            message.type == "TTS_AUDIO" -> VIEW_TYPE_TTS_AUDIO
            message.type == "TTS_AUDIO_LOADING" -> VIEW_TYPE_TTS_AUDIO_LOADING  // 加载中状态
            message.type == "MCP_APP" -> VIEW_TYPE_MCP_APP
            message.sender == Sender.USER -> VIEW_TYPE_USER
            message.sender == Sender.BOT -> VIEW_TYPE_BOT
            message.sender == Sender.TYPING -> VIEW_TYPE_TYPING
            else -> VIEW_TYPE_BOT
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_USER -> {
                val binding = ItemMessageUserBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                UserMessageViewHolder(binding, onImageClick, onQuoteMessage, onQuoteClick)
            }
            VIEW_TYPE_TYPING -> {
                val binding = ItemMessageTypingBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                TypingMessageViewHolder(binding)
            }
            VIEW_TYPE_IMAGE_GEN_LOADING -> {
                val binding = ItemMessageImageGenLoadingBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                ImageGenLoadingViewHolder(binding)
            }
            VIEW_TYPE_VOICE_CALL_USER -> {
                val binding = ItemMessageVoiceCallBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                VoiceCallMessageViewHolder(binding, isUser = true)
            }
            VIEW_TYPE_VOICE_CALL_BOT -> {
                val binding = ItemMessageVoiceCallBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                VoiceCallMessageViewHolder(binding, isUser = false)
            }
            VIEW_TYPE_TTS_AUDIO -> {
                val binding = ItemMessageVoiceBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                VoiceMessageViewHolder(binding, audioPlayerController, onBotMessageDoubleClick)
            }
            VIEW_TYPE_TTS_AUDIO_LOADING -> {
                // 加载中状态复用 VoiceMessageViewHolder，显示加载动画
                val binding = ItemMessageVoiceBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                VoiceMessageViewHolder(binding, audioPlayerController, onBotMessageDoubleClick)
            }
            VIEW_TYPE_MCP_APP -> {
                val binding = ItemMessageMcpAppBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                MCPAppMessageViewHolder(binding, onBotMessageDoubleClick)
            }
            else -> {
                val binding = ItemMessageBotBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                BotMessageViewHolder(binding, onBotImageClick, onBotMessageDoubleClick, onQuoteMessage, onQuoteClick)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = getItem(position)
        val showTimestamp = shouldShowTimestamp(position)

        when (holder) {
            is UserMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath)
            is BotMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)
            is TypingMessageViewHolder -> holder.bind(message)
            is ImageGenLoadingViewHolder -> holder.bind(message)
            is VoiceCallMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath, botAvatarPath)
            is VoiceMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)  // TTS_AUDIO 和 TTS_AUDIO_LOADING
            is MCPAppMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath, mcpAppsRenderer, mcpManager, onMCPAppReload, onMCPAppTtlRenew)
        }
    }

    /**
     * Payload 更新机制：只更新变化的部分，避免完整重绘
     */
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            // 无 payload，执行完整绑定
            onBindViewHolder(holder, position)
            return
        }

        val message = getItem(position)
        for (payload in payloads) {
            when (payload) {
                PAYLOAD_CACHE_EXPIRED -> {
                    // 缓存失效状态更新
                    if (holder is MCPAppMessageViewHolder) {
                        holder.updateExpiredState(message, mcpManager)
                    }
                }
                PAYLOAD_CACHE_REFRESHED -> {
                    // 缓存刷新完成
                    if (holder is MCPAppMessageViewHolder) {
                        holder.hideExpiredOverlay()
                    }
                }
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        when (holder) {
            is UserMessageViewHolder -> holder.unbind()
            is TypingMessageViewHolder -> holder.unbind()
            is ImageGenLoadingViewHolder -> holder.unbind()
            is VoiceMessageViewHolder -> holder.unbind()  // TTS_AUDIO 和 TTS_AUDIO_LOADING
            is MCPAppMessageViewHolder -> holder.unbind()  // MCP_APP
        }
    }

    /**
     * WeChat style: show timestamp only when time gap between messages is > 5 minutes
     */
    private fun shouldShowTimestamp(position: Int): Boolean {
        if (position == 0) return true
        val currentMessage = getItem(position)
        val previousMessage = getItem(position - 1)

        val timeGap = currentMessage.timestamp - previousMessage.timestamp
        return timeGap > TimeUnit.MINUTES.toMillis(5)
    }

    class UserMessageViewHolder(
        private val binding: ItemMessageUserBinding,
        private val onImageClick: ((String) -> Unit)?,
        private val onQuoteMessage: ((ChatUiMessage) -> Unit)?,
        private val onQuoteClick: ((QuotedMessage) -> Unit)?
    ) : RecyclerView.ViewHolder(binding.root) {

        private var imageAdapter: UserImageAdapter? = null

        fun unbind() {
            Glide.with(binding.imageUserContent.context).clear(binding.imageUserContent)
            binding.imageUserContent.setImageDrawable(null)
            // 清理多图 RecyclerView
            binding.recyclerImages.adapter = null
            imageAdapter = null
        }

        fun bind(message: ChatUiMessage, showTimestamp: Boolean, avatarPath: String?) {
            // 判断是否有文字内容
            val hasText = message.content.isNotBlank()
            val isEmoji = message.hideTextInBubble
            val hasVisibleBubble = hasText && !isEmoji

            // 判断图片数量
            val imageUris = message.imageUris.filter { it.isNotBlank() }
            val hasMultipleImages = imageUris.size > 1
            val hasSingleImage = imageUris.size == 1

            // 调试日志
            android.util.Log.d("ChatMessageAdapter", "bind: id=${message.id}, content=${message.content.take(20)}, imageUris=${imageUris.size}, hasMultipleImages=$hasMultipleImages")

            // 显示引用预览（在气泡上方）
            val quotedMsg = message.quotedMessage
            if (quotedMsg != null) {
                android.util.Log.d("ChatMessageAdapter", "bind: showing quote preview, sender=${quotedMsg.sender}, content=${quotedMsg.content}")
                binding.quotePreviewContainer.visibility = View.VISIBLE
                binding.textQuoteSender.text = quotedMsg.sender
                binding.textQuoteContent.text = quotedMsg.content
                // 点击引用预览查看完整内容
                binding.quotePreviewContainer.setOnClickListener {
                    onQuoteClick?.invoke(quotedMsg)
                }
            } else {
                android.util.Log.d("ChatMessageAdapter", "bind: hiding quote preview")
                binding.quotePreviewContainer.visibility = View.GONE
            }

            // 显示文字气泡：只有当文字不为空且不是表情包时才显示
            if (hasVisibleBubble) {
                binding.messageBubble.visibility = View.VISIBLE
                binding.textMessage.visibility = View.VISIBLE
                binding.textMessage.text = message.content
            } else {
                binding.messageBubble.visibility = View.GONE
                binding.textMessage.visibility = View.GONE
            }

            // 动态调整约束
            // 有引用时：气泡约束到引用预览下方
            // 无引用时：气泡约束到 textTime 下方
            val bubbleParams = binding.messageBubble.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            if (quotedMsg != null && hasVisibleBubble) {
                // 有引用时，气泡在引用预览下方
                bubbleParams.topToBottom = binding.quotePreviewContainer.id
                bubbleParams.topMargin = (4 * binding.messageBubble.resources.displayMetrics.density).toInt()
            } else if (hasVisibleBubble) {
                // 无引用时，气泡在 textTime 下方
                bubbleParams.topToBottom = binding.textTime.id
                bubbleParams.topMargin = (8 * binding.messageBubble.resources.displayMetrics.density).toInt()
            }
            binding.messageBubble.layoutParams = bubbleParams

            // WeChat style centered timestamp
            binding.textTime.isVisible = showTimestamp
            if (showTimestamp) {
                binding.textTime.text = formatTimestampStatic(message.timestamp)
            }

            // User avatar
            if (avatarPath != null) {
                val avatarFile = java.io.File(avatarPath)
                if (avatarFile.exists()) {
                    binding.imageUserAvatar.load(avatarFile) {
                        crossfade(true)
                        transformations(coil.transform.CircleCropTransformation())
                        placeholder(R.drawable.icon)
                    }
                    binding.imageUserAvatar.isVisible = true
                } else {
                    binding.imageUserAvatar.isVisible = false
                }
            } else {
                binding.imageUserAvatar.isVisible = false
            }

            // 多图显示逻辑
            binding.imageAttachmentIndicator.visibility = View.GONE

            if (hasMultipleImages) {
                // 多图模式：使用 RecyclerView 显示
                binding.imageUserContent.visibility = View.GONE
                binding.recyclerImages.visibility = View.VISIBLE

                // 动态修改约束：RecyclerView 约束到 messageBubble 下方
                val params = binding.recyclerImages.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
                params.topToBottom = binding.messageBubble.id
                params.topMargin = (4 * binding.recyclerImages.resources.displayMetrics.density).toInt()
                binding.recyclerImages.layoutParams = params

                // 设置 GridLayoutManager（最多3列）
                val spanCount = minOf(3, imageUris.size)
                binding.recyclerImages.layoutManager = GridLayoutManager(binding.root.context, spanCount)

                // 创建并设置 Adapter
                if (imageAdapter == null) {
                    imageAdapter = UserImageAdapter(onImageClick)
                }
                binding.recyclerImages.adapter = imageAdapter
                imageAdapter?.submitList(imageUris)

            } else if (hasSingleImage) {
                // 单图模式：使用原来的 ImageView 显示
                binding.recyclerImages.visibility = View.GONE
                binding.imageUserContent.visibility = View.VISIBLE

                // 动态修改约束：图片约束到 messageBubble 下方
                val params = binding.imageUserContent.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
                params.topToBottom = binding.messageBubble.id
                params.topMargin = (4 * binding.imageUserContent.resources.displayMetrics.density).toInt()
                binding.imageUserContent.layoutParams = params

                // Load local image (supports GIF animation)
                val uri = imageUris.first().toUri()
                val maxSize = (240 * binding.imageUserContent.resources.displayMetrics.density).toInt()
                Glide.with(binding.imageUserContent.context)
                    .load(uri)
                    .override(maxSize, maxSize)
                    .placeholder(R.drawable.pixel_placeholder)
                    .error(R.drawable.pixel_placeholder)
                    .into(binding.imageUserContent)
                binding.imageUserContent.setOnClickListener {
                    onImageClick?.invoke(imageUris.first())
                }
            } else {
                // 无图片
                binding.imageUserContent.visibility = View.GONE
                binding.recyclerImages.visibility = View.GONE
            }

            // 长按引用消息
            binding.root.setOnLongClickListener {
                onQuoteMessage?.invoke(message)
                true
            }
        }
    }

    class BotMessageViewHolder(
        private val binding: ItemMessageBotBinding,
        private val onBotImageClick: ((String) -> Unit)?,
        private val onBotMessageDoubleClick: ((String) -> Unit)?,
        private val onQuoteMessage: ((ChatUiMessage) -> Unit)?,
        private val onQuoteClick: ((QuotedMessage) -> Unit)?
    ) : RecyclerView.ViewHolder(binding.root) {

        private val httpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        // 双击检测相关（实例级别）
        private var lastClickTime = 0L
        private var lastClickedMessageId: String? = null
        private val doubleClickThreshold = 300L  // 双击时间阈值（毫秒）

        fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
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
            binding.textMessage.text = message.content
            // Enable URL clicking but allow touch events to pass through to parent for long press
            binding.textMessage.movementMethod = LinkMovementMethod.getInstance()
            binding.textMessage.setOnTouchListener { v, event ->
                // Allow long press to bubble up to parent (bubble)
                false
            }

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
                val currentTime = System.currentTimeMillis()
                val isDoubleClick = lastClickedMessageId == message.id &&
                    (currentTime - lastClickTime) < doubleClickThreshold

                if (isDoubleClick) {
                    // 使用 logMessageId（如果存在）来查询日志，否则使用 message.id
                    val logId = message.logMessageId ?: message.id
                    Log.d("ChatMessageAdapter", "Avatar double click triggered for message: ${message.id}, using logId: $logId")
                    onBotMessageDoubleClick?.invoke(logId)
                    lastClickedMessageId = null
                    lastClickTime = 0L
                } else {
                    lastClickedMessageId = message.id
                    lastClickTime = currentTime
                }
            }

            // 长按头像引用消息
            binding.avatar.setOnLongClickListener {
                onQuoteMessage?.invoke(message)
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
                    val fileName = com.example.chat.core.emotion.sticker.StickerEmotionMapping.getFileName(stickerName)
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
                val avatarFile = java.io.File(botAvatarPath)
                if (avatarFile.exists()) {
                    binding.avatar.load(avatarFile) {
                        crossfade(true)
                        transformations(coil.transform.CircleCropTransformation())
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

            // 长按引用消息
            binding.root.setOnLongClickListener {
                onQuoteMessage?.invoke(message)
                true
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
                    val response = httpClient.newCall(request).execute()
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

    class TypingMessageViewHolder(
        private val binding: ItemMessageTypingBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(message: ChatUiMessage) {
            binding.textTypingMessage.text = message.content.ifEmpty { "思考中..." }
            // 隐藏桌宠动画视图
            binding.imageThinkingAnimation.visibility = View.GONE
        }

        fun unbind() {
            // 不再需要停止动画
        }
    }

    class ImageGenLoadingViewHolder(
        private val binding: ItemMessageImageGenLoadingBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(message: ChatUiMessage) {
            binding.textImageGenStatus.text = message.content.ifEmpty { "绘制中..." }
            // 隐藏桌宠动画视图
            binding.imageThinkingAnimation.visibility = View.GONE
        }

        fun unbind() {
            // 不再需要停止动画
        }
    }

    /**
     * 语音通话记录 ViewHolder
     */
    class VoiceCallMessageViewHolder(
        private val binding: ItemMessageVoiceCallBinding,
        private val isUser: Boolean
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(message: ChatUiMessage, showTimestamp: Boolean, userAvatarPath: String?, botAvatarPath: String?) {
            val metadata = message.voiceCallMetadata ?: return

            // 显示/隐藏对应的卡片
            if (isUser) {
                binding.callCardUser.visibility = View.VISIBLE
                binding.callCardBot.visibility = View.GONE
                bindUserCard(metadata, userAvatarPath)
            } else {
                binding.callCardUser.visibility = View.GONE
                binding.callCardBot.visibility = View.VISIBLE
                bindBotCard(metadata, botAvatarPath)
            }

            // 时间戳
            binding.textTime.isVisible = showTimestamp
            if (showTimestamp) {
                binding.textTime.text = formatTimestampStatic(message.timestamp)
            }
        }

        private fun bindUserCard(metadata: VoiceCallMetadata, userAvatarPath: String?) {
            // 加载用户头像 - 参考 UserMessageViewHolder 的逻辑
            if (!userAvatarPath.isNullOrEmpty()) {
                val avatarFile = java.io.File(userAvatarPath)
                if (avatarFile.exists()) {
                    binding.imageUserAvatar.load(avatarFile) {
                        crossfade(true)
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                    binding.imageUserAvatar.visibility = View.VISIBLE
                } else {
                    binding.imageUserAvatar.visibility = View.GONE
                }
            } else {
                binding.imageUserAvatar.visibility = View.GONE
            }

            // 通话时长格式化
            val duration = metadata.durationSeconds
            val minutes = duration / 60
            val seconds = duration % 60

            // 状态图标和文字
            when (metadata.status) {
                VoiceCallStatus.COMPLETED -> {
                    // 通话成功：只显示时长
                    binding.imageCallIcon.setImageResource(R.drawable.ic_phone_completed)
                    binding.textCallDuration.text = String.format("%02d:%02d", minutes, seconds)
                    binding.textCallDuration.visibility = View.VISIBLE
                    binding.textCallStatus.visibility = View.GONE
                }
                VoiceCallStatus.CANCELLED -> {
                    // 已取消：只显示状态
                    binding.imageCallIcon.setImageResource(R.drawable.ic_phone_cancelled)
                    binding.textCallDuration.visibility = View.GONE
                    binding.textCallStatus.text = "已取消"
                    binding.textCallStatus.visibility = View.VISIBLE
                }
                VoiceCallStatus.MISSED -> {
                    // 未接听：只显示状态
                    binding.imageCallIcon.setImageResource(R.drawable.ic_phone_missed)
                    binding.textCallDuration.visibility = View.GONE
                    binding.textCallStatus.text = "未接听"
                    binding.textCallStatus.visibility = View.VISIBLE
                }
            }
        }

        private fun bindBotCard(metadata: VoiceCallMetadata, botAvatarPath: String?) {
            // 加载Bot头像 - 参考 BotMessageViewHolder 的逻辑
            if (!botAvatarPath.isNullOrEmpty()) {
                val avatarFile = java.io.File(botAvatarPath)
                if (avatarFile.exists()) {
                    binding.imageBotAvatar.load(avatarFile) {
                        crossfade(true)
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.ic_bot_avatar)
                        error(R.drawable.ic_bot_avatar)
                    }
                    binding.imageBotAvatar.visibility = View.VISIBLE
                } else {
                    binding.imageBotAvatar.visibility = View.GONE
                }
            } else {
                binding.imageBotAvatar.visibility = View.GONE
            }

            // 通话时长格式化
            val duration = metadata.durationSeconds
            val minutes = duration / 60
            val seconds = duration % 60

            // 状态图标和文字
            when (metadata.status) {
                VoiceCallStatus.COMPLETED -> {
                    // 通话成功：只显示时长
                    binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_completed)
                    binding.textCallDurationBot.text = String.format("%02d:%02d", minutes, seconds)
                    binding.textCallDurationBot.visibility = View.VISIBLE
                    binding.textCallStatusBot.visibility = View.GONE
                }
                VoiceCallStatus.CANCELLED -> {
                    // 已取消：只显示状态
                    binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_cancelled)
                    binding.textCallDurationBot.visibility = View.GONE
                    binding.textCallStatusBot.text = "已取消"
                    binding.textCallStatusBot.visibility = View.VISIBLE
                }
                VoiceCallStatus.MISSED -> {
                    // 未接听：只显示状态
                    binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_missed)
                    binding.textCallDurationBot.visibility = View.GONE
                    binding.textCallStatusBot.text = "未接听"
                    binding.textCallStatusBot.visibility = View.VISIBLE
                }
            }
        }
    }

    /**
     * TTS 语音消息 ViewHolder
     */
    class VoiceMessageViewHolder(
        private val binding: ItemMessageVoiceBinding,
        private val audioPlayerController: AudioPlayerController?,
        private val onBotMessageDoubleClick: ((String) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {

        companion object {
            // 当前显示文本覆盖层的 ViewHolder 引用
            private var currentTextOverlayHolder: VoiceMessageViewHolder? = null

            /**
             * 关闭当前显示的文本覆盖层
             */
            fun hideCurrentTextOverlay() {
                currentTextOverlayHolder?.let { holder ->
                    holder.binding.textOverlay.isVisible = false
                    holder.binding.root.setOnClickListener(null)
                    currentTextOverlayHolder = null
                }
            }
        }

        private var waveAnimationJob: kotlinx.coroutines.Job? = null
        private var stateCollectionJob: kotlinx.coroutines.Job? = null
        private var timerJob: kotlinx.coroutines.Job? = null  // 计时器 + 动画
        private val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob()
        )

        // 双击检测相关
        private var lastClickTime = 0L
        private var lastClickedMessageId: String? = null
        private val doubleClickThreshold = 300L  // 双击时间阈值（毫秒）
        private var currentMessage: ChatUiMessage? = null

        fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
            val audioPath = message.audioFilePath
            currentMessage = message

            // 调试日志：跟踪 bind 调用
            Log.d("VoiceMessageViewHolder", "bind: id=${message.id}, type=${message.type}, isAudioLoading=${message.isAudioLoading}, audioPath=$audioPath")

            // 先停止之前的动画和计时器，避免状态混乱
            stopTimerAndAnimation()

            // 重置状态：确保文本覆盖层默认隐藏
            binding.textOverlay.isVisible = false
            binding.root.setOnClickListener(null)

            // 时间戳
            binding.textTime.isVisible = showTimestamp
            if (showTimestamp) {
                binding.textTime.text = formatTimestampStatic(message.timestamp)
            }

            // Bot 头像
            if (botAvatarPath != null) {
                val avatarFile = java.io.File(botAvatarPath)
                if (avatarFile.exists()) {
                    binding.imageBotAvatar.load(avatarFile) {
                        crossfade(true)
                        transformations(coil.transform.CircleCropTransformation())
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                    binding.imageBotAvatar.isVisible = true
                } else {
                    binding.imageBotAvatar.isVisible = false
                }
            } else {
                binding.imageBotAvatar.isVisible = false
            }

            // 双击头像显示日志
            binding.avatarContainer.setOnClickListener {
                val currentTime = System.currentTimeMillis()
                val isDoubleClick = lastClickedMessageId == message.id &&
                    (currentTime - lastClickTime) < doubleClickThreshold

                if (isDoubleClick) {
                    // 使用 logMessageId（如果存在）来查询日志，否则使用 message.id
                    val logId = message.logMessageId ?: message.id
                    Log.d("ChatMessageAdapter", "VoiceMessage avatar double click triggered for message: ${message.id}, using logId: $logId")
                    onBotMessageDoubleClick?.invoke(logId)
                    lastClickedMessageId = null
                    lastClickTime = 0L
                } else {
                    lastClickedMessageId = message.id
                    lastClickTime = currentTime
                }
            }

            // 时长显示
            val duration = message.audioDuration

            // 加载状态（TTS_AUDIO_LOADING 或 isAudioLoading=true）- 显示计时器 + 动画
            if (message.type == "TTS_AUDIO_LOADING" || message.isAudioLoading) {
                binding.voiceContainer.isEnabled = false
                // 启动计时器和动画（合并为一个协程，同步工作）
                startTimerWithAnimation(message.timestamp)
            } else if (audioPath != null) {
                binding.voiceContainer.isEnabled = true
                binding.textDuration.text = formatDuration(duration)
                stopTimerAndAnimation()  // 停止计时器和动画

                // 点击播放/暂停
                binding.voiceContainer.setOnClickListener {
                    audioPlayerController?.togglePlay(audioPath, message.id)
                }

                // 长按显示文本
                binding.voiceContainer.setOnLongClickListener {
                    showTextOverlay(message.content)
                    true
                }
            } else {
                binding.textDuration.text = formatDuration(duration)
                stopTimerAndAnimation()  // 停止计时器和动画
            }

            // 观察播放状态
            audioPlayerController?.getState(message.id)?.let { stateFlow ->
                // 取消之前的收集任务，避免重复收集
                stateCollectionJob?.cancel()
                stateCollectionJob = scope.launch {
                    stateFlow.collect { state ->
                        if (state.isPlaying) {
                            startWaveAnimation()
                        } else {
                            stopWaveAnimation()
                        }
                    }
                }
            }
        }

        private fun formatDuration(seconds: Int): String {
            val minutes = seconds / 60
            val secs = seconds % 60
            return String.format("%02d:%02d", minutes, secs)
        }

        private fun startWaveAnimation() {
            waveAnimationJob?.cancel()
            waveAnimationJob = scope.launch {
                var index = 0
                while (true) {
                    binding.wave1.alpha = if (index == 0) 1.0f else 0.4f
                    binding.wave2.alpha = if (index == 1) 1.0f else 0.6f
                    binding.wave3.alpha = if (index == 2) 1.0f else 0.8f
                    index = (index + 1) % 3
                    kotlinx.coroutines.delay(200)
                }
            }
        }

        private fun stopWaveAnimation() {
            waveAnimationJob?.cancel()
            waveAnimationJob = null
            binding.wave1.alpha = 0.6f
            binding.wave2.alpha = 0.8f
            binding.wave3.alpha = 1.0f
        }

        /**
         * 启动计时器和动画（同步工作）
         */
        private fun startTimerWithAnimation(startTimestamp: Long) {
            Log.d("VoiceMessageViewHolder", "startTimerWithAnimation: cancelling existing timerJob=${timerJob?.isActive}")
            timerJob?.cancel()
            timerJob = scope.launch {
                Log.d("VoiceMessageViewHolder", "timerJob started")
                var waveIndex = 0
                while (true) {
                    // 更新计时器
                    val elapsedSeconds = ((System.currentTimeMillis() - startTimestamp) / 1000).toInt()
                    binding.textDuration.text = formatDuration(elapsedSeconds)

                    // 更新声波动画（三个声波依次闪烁）
                    binding.wave1.alpha = if (waveIndex == 0) 1.0f else 0.4f
                    binding.wave2.alpha = if (waveIndex == 1) 1.0f else 0.6f
                    binding.wave3.alpha = if (waveIndex == 2) 1.0f else 0.8f
                    waveIndex = (waveIndex + 1) % 3

                    kotlinx.coroutines.delay(333)  // 约 3 次动画/秒，与计时器同步
                }
            }
        }

        /**
         * 停止计时器和动画
         */
        private fun stopTimerAndAnimation() {
            Log.d("VoiceMessageViewHolder", "stopTimerAndAnimation: timerJob=${timerJob?.isActive}")
            timerJob?.cancel()
            timerJob = null
            // 恢复声波默认状态
            binding.wave1.alpha = 0.6f
            binding.wave2.alpha = 0.8f
            binding.wave3.alpha = 1.0f
        }

        private fun showTextOverlay(text: String) {
            // 关闭之前显示的覆盖层
            currentTextOverlayHolder?.let { holder ->
                holder.binding.textOverlay.isVisible = false
                holder.binding.root.setOnClickListener(null)
            }

            // 显示当前覆盖层
            binding.textContent.text = text
            binding.textOverlay.isVisible = true
            currentTextOverlayHolder = this

            binding.root.setOnClickListener {
                binding.textOverlay.isVisible = false
                binding.root.setOnClickListener(null)
                currentTextOverlayHolder = null
            }
        }

        fun unbind() {
            waveAnimationJob?.cancel()
            waveAnimationJob = null
            stateCollectionJob?.cancel()
            stateCollectionJob = null
            timerJob?.cancel()
            timerJob = null
            // 清除点击监听器，避免内存泄漏
            binding.root.setOnClickListener(null)
            binding.voiceContainer.setOnClickListener(null)
            binding.voiceContainer.setOnLongClickListener(null)
            binding.avatarContainer.setOnClickListener(null)
            currentMessage = null
        }
    }

    fun setUserAvatarPath(path: String?) {
        userAvatarPath = path
    }

    class DiffCallback : DiffUtil.ItemCallback<ChatUiMessage>() {
        override fun areItemsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
            return oldItem == newItem
        }
    }

    /**
     * 多图列表 Adapter - 用于显示用户发送的多张图片
     */
    class UserImageAdapter(
        private val onImageClick: ((String) -> Unit)?
    ) : RecyclerView.Adapter<UserImageAdapter.ImageViewHolder>() {

        private var imageUris: List<String> = emptyList()

        fun submitList(uris: List<String>) {
            imageUris = uris
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
            val imageView = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_user_image, parent, false) as ImageView
            return ImageViewHolder(imageView, onImageClick)
        }

        override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
            holder.bind(imageUris[position])
        }

        override fun getItemCount(): Int = imageUris.size

        class ImageViewHolder(
            private val imageView: ImageView,
            private val onImageClick: ((String) -> Unit)?
        ) : RecyclerView.ViewHolder(imageView) {

            fun bind(uri: String) {
                val parsedUri = uri.toUri()
                Glide.with(imageView.context)
                    .load(parsedUri)
                    .override(240, 240)
                    .centerCrop()
                    .placeholder(R.drawable.pixel_placeholder)
                    .error(R.drawable.pixel_placeholder)
                    .into(imageView)

                imageView.setOnClickListener {
                    onImageClick?.invoke(uri)
                }
            }
        }
    }

    /**
     * MCP App 消息 ViewHolder
     */
    class MCPAppMessageViewHolder(
        private val binding: ItemMessageMcpAppBinding,
        private val onDoubleClick: ((String) -> Unit)? = null
    ) : RecyclerView.ViewHolder(binding.root) {

        companion object {
            private const val DEFAULT_TTL_MS = 30 * 60 * 1000L  // 默认 TTL 30 分钟

            // 全局关闭状态跟踪：记录已关闭的 messageId
            private val closedMessageIds = mutableSetOf<String>()

            /**
             * 检查消息是否已关闭
             */
            fun isMessageClosed(messageId: String): Boolean = closedMessageIds.contains(messageId)

            /**
             * 设置消息关闭状态
             */
            fun setMessageClosed(messageId: String, closed: Boolean) {
                if (closed) {
                    closedMessageIds.add(messageId)
                } else {
                    closedMessageIds.remove(messageId)
                }
            }
        }

        private var webView: android.webkit.WebView? = null
        private var lastClickTime = 0L
        private val doubleClickThreshold = 300L
        private var currentServerId: String? = null
        private var currentUiUri: String? = null
        private var currentMessageId: String? = null

        fun bind(
            message: ChatUiMessage,
            showTimestamp: Boolean,
            botAvatarPath: String?,
            mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer?,
            mcpManager: com.example.chat.core.protocol.MCPManager?,
            onReload: ((String, String, String) -> Unit)?,
            onTtlRenew: ((String) -> Unit)?
        ) {
            // 时间戳
            binding.textTime.isVisible = showTimestamp
            if (showTimestamp) {
                binding.textTime.text = formatTimestampStatic(message.timestamp)
            }

            // Bot 头像
            if (botAvatarPath != null) {
                val avatarFile = java.io.File(botAvatarPath)
                if (avatarFile.exists()) {
                    binding.imageAvatar.load(avatarFile) {
                        transformations(CircleCropTransformation())
                    }
                }
            }

            // 应用名称：优先使用服务器名称（mcpAppToolName），否则使用 content
            val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
            binding.textAppName.text = appName
            binding.headerContainer.visibility = View.VISIBLE

            // 获取 UI URI 和 Server ID
            val uiUri = message.mcpAppUri
            val serverId = message.mcpAppServerId
            currentServerId = serverId
            currentUiUri = uiUri
            currentMessageId = message.id

            android.util.Log.d("MCPAppMessageViewHolder", "bind: uiUri=$uiUri, serverId=$serverId, mcpAppsRenderer=$mcpAppsRenderer")

            if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpAppsRenderer == null) {
                showError("无效的 MCP App 配置: uiUri=${uiUri ?: "null"}, serverId=${serverId ?: "null"}, renderer=${if (mcpAppsRenderer == null) "null" else "ok"}")
                return
            }

            // 检查是否已关闭
            if (isMessageClosed(message.id)) {
                // 显示已关闭蒙版
                showClosedOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
                // 隐藏其他容器
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.visibility = View.GONE
                binding.errorContainer.visibility = View.GONE
                binding.expiredOverlay.visibility = View.GONE
                // 仍然设置全屏按钮点击事件（用户可能想重新打开）
                binding.btnFullscreen.setOnClickListener {
                    val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                    MCPAppFullscreenDialog.show(
                        context = binding.root.context,
                        appName = appName,
                        serverId = serverId,
                        uiUri = uiUri,
                        instanceId = message.id,
                        mcpAppsRenderer = mcpAppsRenderer,
                        originalContainer = binding.webViewContainer
                    )
                }
                return
            }

            // 隐藏已关闭蒙版（如果之前显示过）
            binding.closedOverlay.visibility = View.GONE

            // 全屏按钮 - 在所有情况下都设置（包括 TTL 过期）
            binding.btnFullscreen.setOnClickListener {
                // 打开全屏对话框，传递 WebView 容器以复用
                val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                MCPAppFullscreenDialog.show(
                    context = binding.root.context,
                    appName = appName,
                    serverId = serverId,
                    uiUri = uiUri,
                    instanceId = message.id,
                    mcpAppsRenderer = mcpAppsRenderer,
                    originalContainer = binding.webViewContainer
                )
            }

            // 检查 TTL 是否过期（类似 Redis TTL 机制）
            val ttlExpiresAt = if (message.mcpAppTtlExpiresAt > 0) message.mcpAppTtlExpiresAt else (message.timestamp + DEFAULT_TTL_MS)
            val isTtlExpired = System.currentTimeMillis() > ttlExpiresAt

            android.util.Log.d("MCPAppMessageViewHolder", "ttlExpiresAt=${ttlExpiresAt}, now=${System.currentTimeMillis()}, isTtlExpired=$isTtlExpired")

            if (isTtlExpired) {
                // TTL 已过期，显示失效蒙版
                android.util.Log.d("MCPAppMessageViewHolder", "TTL expired, showing expired overlay")
                showExpiredOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
                // 隐藏骨架屏和 WebView 容器
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.visibility = View.GONE
                binding.errorContainer.visibility = View.GONE
                return
            }

            // TTL 未过期，检查缓存失效状态
            val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, message.id)
            val isCacheExpired = cacheKey != null && mcpManager.uiCache.isExpired(cacheKey)

            if (isCacheExpired) {
                // 显示失效蒙版
                showExpiredOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
            } else {
                // 正常加载，使用 message.id 作为 instanceId
                hideExpiredOverlay()
                loadWebView(mcpAppsRenderer, serverId, uiUri, message.id)
            }

            // 重试按钮（错误状态）
            binding.btnRetry.setOnClickListener {
                // 重新加载
                mcpAppsRenderer.cleanup()
                hideExpiredOverlay()
                loadWebView(mcpAppsRenderer, serverId, uiUri, message.id)
            }

            // 双击头像显示日志
            binding.imageAvatar.setOnClickListener {
                val now = System.currentTimeMillis()
                if (now - lastClickTime < doubleClickThreshold) {
                    onDoubleClick?.invoke(message.id)
                }
                lastClickTime = now
            }

            // 关闭按钮：停止资源获取与 UI 渲染
            binding.btnClose.setOnClickListener {
                android.util.Log.d("MCPAppMessageViewHolder", "Close button clicked for message: ${message.id}")
                // 标记为已关闭
                setMessageClosed(message.id, true)
                // 停止 WebView 加载
                webView?.stopLoading()
                // 销毁 WebView（从内存中移除）
                mcpAppsRenderer?.destroyWebViewByInstance(message.id)
                webView = null
                // 删除缓存
                val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, message.id)
                if (cacheKey != null) {
                    mcpManager.uiCache.remove(cacheKey)
                    android.util.Log.d("MCPAppMessageViewHolder", "Cache removed: $cacheKey")
                }
                // 显示已关闭蒙版
                showClosedOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
                // 隐藏其他容器
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.visibility = View.GONE
                binding.errorContainer.visibility = View.GONE
                binding.expiredOverlay.visibility = View.GONE
            }
        }

        /**
         * 加载 WebView（支持多实例）
         */
        private fun loadWebView(
            mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer,
            serverId: String,
            uiUri: String,
            instanceId: String
        ) {
            // 首先检查 Renderer 中是否有对应的 WebView（通过 instanceId 查找）
            val existingInfo = mcpAppsRenderer.findWebViewByInstance(instanceId)
            if (existingInfo != null) {
                val existingWebView = existingInfo.webView
                // 检查 WebView 是否已经在容器中
                if (existingWebView.parent == binding.webViewContainer) {
                    android.util.Log.d("MCPAppMessageViewHolder", "WebView already in container, instanceId=$instanceId, checking loading state")
                    // 检查 WebView 是否已完成加载（通过 alpha 判断，加载完成后 alpha=1f）
                    val isLoaded = existingWebView.alpha >= 1f && binding.skeletonContainer.visibility == View.GONE
                    if (isLoaded) {
                        android.util.Log.d("MCPAppMessageViewHolder", "WebView already loaded, skip reload")
                        // 确保 WebView 可见
                        binding.skeletonContainer.visibility = View.GONE
                        binding.webViewContainer.visibility = View.VISIBLE
                    } else {
                        android.util.Log.d("MCPAppMessageViewHolder", "WebView still loading, keep skeleton visible")
                        // WebView 还在加载中，保持骨架屏可见
                        binding.skeletonContainer.visibility = View.VISIBLE
                        binding.skeletonContainer.alpha = 1f
                        startSkeletonAnimation()
                        binding.webViewContainer.visibility = View.VISIBLE
                    }
                    return
                }
                // WebView 存在但不在当前容器中，等待移动完成
                if (existingWebView.parent != null) {
                    android.util.Log.d("MCPAppMessageViewHolder", "WebView exists but in another container, instanceId=$instanceId, waiting...")
                    // 显示 WebView 容器（即使为空），避免白屏
                    binding.skeletonContainer.visibility = View.GONE
                    binding.webViewContainer.visibility = View.VISIBLE
                    return
                }
            }

            // 检查容器中是否已有 WebView（可能是从全屏移回的）
            if (binding.webViewContainer.isNotEmpty()) {
                val childWebView = binding.webViewContainer.getChildAt(0) as? android.webkit.WebView
                if (childWebView != null && existingInfo != null && existingInfo.webView == childWebView) {
                    android.util.Log.d("MCPAppMessageViewHolder", "WebView already exists in container, skip reload")
                    binding.skeletonContainer.visibility = View.GONE
                    binding.webViewContainer.visibility = View.VISIBLE
                    return
                }
            }

            // 显示骨架屏并启动闪烁动画
            binding.skeletonContainer.visibility = View.VISIBLE
            startSkeletonAnimation()
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE

            // 创建 WebView，传入页面加载完成回调和 instanceId
            binding.webViewContainer.removeAllViews()
            webView = mcpAppsRenderer.createEmbeddedWebView(
                container = binding.webViewContainer,
                serverId = serverId,
                uiUri = uiUri,
                onPageFinished = {
                    // 页面加载完成，使用淡入淡出动画过渡
                    crossfadeToWebView()
                },
                instanceId = instanceId
            )
        }

        /**
         * 点击重新加载后加载 WebView（骨架屏已显示，跳过设置，支持多实例）
         */
        private fun loadWebViewAfterClick(
            mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer,
            serverId: String,
            uiUri: String,
            instanceId: String
        ) {
            // 确保骨架屏可见并启动动画
            binding.skeletonContainer.visibility = View.VISIBLE
            binding.skeletonContainer.alpha = 1f
            startSkeletonAnimation()
            binding.errorContainer.visibility = View.GONE

            // 创建 WebView，传入页面加载完成回调和 instanceId
            binding.webViewContainer.removeAllViews()
            webView = mcpAppsRenderer.createEmbeddedWebView(
                container = binding.webViewContainer,
                serverId = serverId,
                uiUri = uiUri,
                onPageFinished = {
                    // 页面加载完成，使用淡入淡出动画过渡
                    crossfadeToWebView()
                },
                instanceId = instanceId
            )
        }

        /**
         * 淡入淡出过渡动画：骨架屏淡出，WebView 淡入
         */
        private fun crossfadeToWebView() {
            // 停止骨架屏动画
            stopSkeletonAnimation()

            // 骨架屏淡出
            binding.skeletonContainer.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction {
                    binding.skeletonContainer.visibility = View.GONE
                    binding.skeletonContainer.alpha = 1f
                }
                .start()

            // WebView 淡入
            binding.webViewContainer.alpha = 0f
            binding.webViewContainer.visibility = View.VISIBLE
            binding.webViewContainer.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        }

        /**
         * 启动骨架屏闪烁动画
         */
        private fun startSkeletonAnimation() {
            // 重置骨架屏透明度
            binding.skeletonContainer.alpha = 1f

            val shimmerAnim = android.view.animation.AnimationUtils.loadAnimation(
                binding.root.context,
                R.anim.skeleton_shimmer
            )
            // 为骨架屏中的每个子 View 启动动画
            for (i in 0 until binding.skeletonContainer.childCount) {
                val child = binding.skeletonContainer.getChildAt(i)
                child?.clearAnimation()
                child?.startAnimation(shimmerAnim)
            }
            android.util.Log.d("MCPAppMessageViewHolder", "Skeleton animation started, childCount=${binding.skeletonContainer.childCount}")
        }

        /**
         * 停止骨架屏闪烁动画
         */
        private fun stopSkeletonAnimation() {
            for (i in 0 until binding.skeletonContainer.childCount) {
                binding.skeletonContainer.getChildAt(i)?.clearAnimation()
            }
        }

        /**
         * 显示失效蒙版
         */
        private fun showExpiredOverlay(
            serverId: String,
            uiUri: String,
            messageId: String,
            mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer?,
            mcpManager: com.example.chat.core.protocol.MCPManager?,
            onReload: ((String, String, String) -> Unit)?,
            onTtlRenew: ((String) -> Unit)?
        ) {
            binding.expiredOverlay.visibility = View.VISIBLE
            // 取消之前的动画
            binding.expiredOverlay.animate().cancel()
            // 淡入动画
            binding.expiredOverlay.alpha = 0f
            binding.expiredOverlay.animate()
                .alpha(1f)
                .setDuration(200)
                .start()

            // 重新加载按钮：TTL 续期 + 加载 WebView
            binding.btnReload.setOnClickListener {
                android.util.Log.d("MCPAppMessageViewHolder", "Reload button clicked, renewing TTL and loading WebView")

                // 1. 立即隐藏蒙版（不使用动画，避免白屏）
                binding.expiredOverlay.animate().cancel()
                binding.expiredOverlay.visibility = View.GONE

                // 2. 立即显示骨架屏（避免白屏）
                binding.skeletonContainer.visibility = View.VISIBLE
                startSkeletonAnimation()
                binding.webViewContainer.visibility = View.GONE
                binding.errorContainer.visibility = View.GONE

                // 3. 清除缓存失效状态（使用 instanceId）
                val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, messageId)
                if (cacheKey != null) {
                    mcpManager.uiCache.clearExpiredState(cacheKey)
                }

                // 4. TTL 续期（更新消息的 mcpAppTtlExpiresAt 字段）
                onTtlRenew?.invoke(messageId)

                // 5. 触发重新加载回调（刷新缓存，指定实例）
                onReload?.invoke(serverId, uiUri, messageId)

                // 6. 加载 WebView（使用 instanceId）
                if (mcpAppsRenderer != null) {
                    loadWebViewAfterClick(mcpAppsRenderer, serverId, uiUri, messageId)
                }
            }
        }

        /**
         * 隐藏失效蒙版
         */
        fun hideExpiredOverlay() {
            binding.expiredOverlay.animate().cancel()
            binding.expiredOverlay.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction {
                    binding.expiredOverlay.visibility = View.GONE
                }
                .start()
        }

        /**
         * 显示已关闭蒙版
         */
        private fun showClosedOverlay(
            serverId: String,
            uiUri: String,
            messageId: String,
            mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer?,
            mcpManager: com.example.chat.core.protocol.MCPManager?,
            onReload: ((String, String, String) -> Unit)?,
            onTtlRenew: ((String) -> Unit)?
        ) {
            binding.closedOverlay.visibility = View.VISIBLE
            // 取消之前的动画
            binding.closedOverlay.animate().cancel()
            // 淡入动画
            binding.closedOverlay.alpha = 0f
            binding.closedOverlay.animate()
                .alpha(1f)
                .setDuration(200)
                .start()

            // 重新连接按钮：清除关闭状态 + 重新加载
            binding.btnReconnect.setOnClickListener {
                android.util.Log.d("MCPAppMessageViewHolder", "Reconnect button clicked, clearing closed state")

                // 1. 清除关闭状态
                setMessageClosed(messageId, false)

                // 2. 立即隐藏关闭蒙版
                binding.closedOverlay.animate().cancel()
                binding.closedOverlay.visibility = View.GONE

                // 3. 立即显示骨架屏
                binding.skeletonContainer.visibility = View.VISIBLE
                binding.skeletonContainer.alpha = 1f
                startSkeletonAnimation()
                binding.webViewContainer.visibility = View.GONE
                binding.errorContainer.visibility = View.GONE
                binding.expiredOverlay.visibility = View.GONE

                // 4. 清除缓存失效状态
                val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, messageId)
                if (cacheKey != null) {
                    mcpManager.uiCache.clearExpiredState(cacheKey)
                }

                // 5. TTL 续期
                onTtlRenew?.invoke(messageId)

                // 6. 触发重新加载回调
                onReload?.invoke(serverId, uiUri, messageId)

                // 7. 创建 WebView（使用 loadWebViewAfterClick，它会处理骨架屏状态）
                if (mcpAppsRenderer != null) {
                    // 先检查是否已存在 WebView（避免重复创建）
                    val existingInfo = mcpAppsRenderer.findWebViewByInstance(messageId)
                    if (existingInfo == null) {
                        loadWebViewAfterClick(mcpAppsRenderer, serverId, uiUri, messageId)
                    }
                }
            }
        }

        /**
         * 更新失效状态（Payload 更新）
         * 仅显示蒙版，不处理点击事件（因为 Payload 更新时没有 renderer 参数）
         */
        fun updateExpiredState(message: ChatUiMessage, mcpManager: com.example.chat.core.protocol.MCPManager?) {
            val uiUri = message.mcpAppUri
            val serverId = message.mcpAppServerId

            if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpManager == null) {
                return
            }

            val cacheKey = mcpManager.uiCache.generateKey(serverId, uiUri, message.id)
            if (mcpManager.uiCache.isExpired(cacheKey)) {
                // 直接显示蒙版，不处理点击事件
                binding.expiredOverlay.visibility = View.VISIBLE
                binding.expiredOverlay.alpha = 1f
            }
        }

        private fun showError(message: String) {
            stopSkeletonAnimation()
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.VISIBLE
            binding.textError.text = message
        }

        fun unbind() {
            stopSkeletonAnimation()
            webView?.let {
                it.loadUrl("about:blank")
                binding.webViewContainer.removeView(it)
            }
            webView = null
            currentServerId = null
            currentUiUri = null
            currentMessageId = null
        }
    }
}
