package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.bumptech.glide.Glide
import com.example.chat.R
import com.example.chat.databinding.ItemMessageUserBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage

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

class UserMessageViewHolder(
    private val binding: ItemMessageUserBinding,
    private val onImageClick: ((String) -> Unit)?,
    private val onMessageLongClick: ((ChatUiMessage, View) -> Unit)?,
    private val onQuoteClick: ((QuotedMessage) -> Unit)?
) : RecyclerView.ViewHolder(binding.root) {

    private var imageAdapter: UserImageAdapter? = null

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.imageUserAvatar)
    }

    fun unbind() {
        Glide.with(binding.imageUserContent.context).clear(binding.imageUserContent)
        binding.imageUserContent.setImageDrawable(null)
        // 清理多图 RecyclerView
        binding.recyclerImages.adapter = null
        imageAdapter = null
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, avatarPath: String?) {
        // 撤回状态渲染
        if (message.isRevoked) {
            bindRevoked(message, showTimestamp, avatarPath)
            return
        }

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
            // 覆盖 Material3 运行时默认的蓝色选中效果
            binding.textMessage.highlightColor = android.graphics.Color.TRANSPARENT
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

        // 长按显示上下文菜单
        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.messageBubble)
            true
        }
    }

    /**
     * 撤回状态渲染
     */
    private fun bindRevoked(message: ChatUiMessage, showTimestamp: Boolean, avatarPath: String?) {
        // 隐藏引用、图片等富内容
        binding.quotePreviewContainer.visibility = View.GONE
        binding.imageUserContent.visibility = View.GONE
        binding.recyclerImages.visibility = View.GONE
        binding.imageAttachmentIndicator.visibility = View.GONE

        // 显示撤回提示文字
        binding.messageBubble.visibility = View.VISIBLE
        binding.textMessage.visibility = View.VISIBLE
        binding.textMessage.text = "你撤回了一条消息"
        binding.textMessage.setTextColor(binding.textMessage.context.getColor(R.color.miku_text_secondary))
        binding.textMessage.textSize = 13f
        binding.textMessage.setTypeface(null, android.graphics.Typeface.ITALIC)

        // 气泡约束到 textTime 下方
        val bubbleParams = binding.messageBubble.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        bubbleParams.topToBottom = binding.textTime.id
        bubbleParams.topMargin = (8 * binding.messageBubble.resources.displayMetrics.density).toInt()
        binding.messageBubble.layoutParams = bubbleParams

        // 时间戳
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // 头像
        if (avatarPath != null) {
            val avatarFile = java.io.File(avatarPath)
            if (avatarFile.exists()) {
                binding.imageUserAvatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                }
                binding.imageUserAvatar.isVisible = true
            } else {
                binding.imageUserAvatar.isVisible = false
            }
        } else {
            binding.imageUserAvatar.isVisible = false
        }

        // 长按仍可弹出菜单
        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.messageBubble)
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
}
