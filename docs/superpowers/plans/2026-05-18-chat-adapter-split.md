# ChatMessageAdapter 上帝类拆分 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将 ChatMessageAdapter.kt（1849 行）按消息类型拆分为独立文件，每个文件职责单一，所有交互逻辑不变。

**Architecture:** 将 7 个内部 ViewHolder 类和共享工具函数提取为同一 package 下的独立顶层类/函数。ChatMessageAdapter 仅保留 Adapter 协调逻辑。

**Tech Stack:** Kotlin, Android RecyclerView, ViewBinding, Coil, Glide, OkHttp, Coroutines

---

## 文件结构

| 操作 | 文件 | 职责 |
|------|------|------|
| 创建 | `adapter/ViewHolderUtils.kt` | formatTimestampStatic、findActivity、DiffCallback、Payload 常量 |
| 创建 | `adapter/UserMessageViewHolder.kt` | UserMessageViewHolder + UserImageAdapter |
| 创建 | `adapter/BotMessageViewHolder.kt` | BotMessageViewHolder（含 downloadAndLoadImage） |
| 创建 | `adapter/TypingMessageViewHolder.kt` | TypingMessageViewHolder |
| 创建 | `adapter/ImageGenLoadingViewHolder.kt` | ImageGenLoadingViewHolder |
| 创建 | `adapter/VoiceCallMessageViewHolder.kt` | VoiceCallMessageViewHolder |
| 创建 | `adapter/VoiceMessageViewHolder.kt` | VoiceMessageViewHolder |
| 创建 | `adapter/MCPAppMessageViewHolder.kt` | MCPAppMessageViewHolder |
| 修改 | `adapter/ChatMessageAdapter.kt` | 仅保留 Adapter 协调逻辑 |
| 修改 | `ui/chat/ChatActivity.kt` | 更新 VoiceMessageViewHolder 导入路径 |

---

### Task 1: 创建 ViewHolderUtils.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/ViewHolderUtils.kt`

- [ ] **Step 1: 创建 ViewHolderUtils.kt，包含共享工具函数**

将以下内容从 ChatMessageAdapter.kt 提取到独立文件：

```kotlin
package com.example.chat.ui.chat.adapter

import android.app.Activity
import android.content.Context
import androidx.recyclerview.widget.DiffUtil
import com.example.chat.ui.chat.ChatUiMessage
import java.util.Calendar
import java.util.Date

/**
 * 从 Context 中找到 Activity
 */
fun Context.findActivity(): Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/**
 * 静态时间戳格式化（供各 ViewHolder 使用）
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

/**
 * Chat 消息 DiffCallback
 */
class ChatDiffCallback : DiffUtil.ItemCallback<ChatUiMessage>() {
    override fun areItemsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: ChatUiMessage, newItem: ChatUiMessage): Boolean {
        return oldItem == newItem
    }
}

// Payload 常量（用于部分更新）
const val PAYLOAD_CACHE_EXPIRED = "cache_expired"
const val PAYLOAD_CACHE_REFRESHED = "cache_refreshed"
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ViewHolderUtils.kt
git commit -m "refactor: extract shared ViewHolder utilities to ViewHolderUtils.kt"
```

---

### Task 2: 创建 TypingMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/TypingMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.ui.chat.ChatUiMessage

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
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/TypingMessageViewHolder.kt
git commit -m "refactor: extract TypingMessageViewHolder to its own file"
```

---

### Task 3: 创建 ImageGenLoadingViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/ImageGenLoadingViewHolder.kt`

- [ ] **Step 1: 创建文件**

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemMessageImageGenLoadingBinding
import com.example.chat.ui.chat.ChatUiMessage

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
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ImageGenLoadingViewHolder.kt
git commit -m "refactor: extract ImageGenLoadingViewHolder to its own file"
```

---

### Task 4: 创建 UserMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/UserMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

将 ChatMessageAdapter.kt 中 `UserMessageViewHolder`（第 355-510 行）和 `UserImageAdapter`（第 1152-1195 行）提取为顶层类。将 `formatTimestampStatic` 调用改为直接调用顶层函数。

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.bumptech.glide.Glide
import com.example.chat.R
import com.example.chat.databinding.ItemMessageUserBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage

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
        val bubbleParams = binding.messageBubble.layoutParams as ConstraintLayout.LayoutParams
        if (quotedMsg != null && hasVisibleBubble) {
            bubbleParams.topToBottom = binding.quotePreviewContainer.id
            bubbleParams.topMargin = (4 * binding.messageBubble.resources.displayMetrics.density).toInt()
        } else if (hasVisibleBubble) {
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
                    transformations(CircleCropTransformation())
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
            binding.imageUserContent.visibility = View.GONE
            binding.recyclerImages.visibility = View.VISIBLE

            val params = binding.recyclerImages.layoutParams as ConstraintLayout.LayoutParams
            params.topToBottom = binding.messageBubble.id
            params.topMargin = (4 * binding.recyclerImages.resources.displayMetrics.density).toInt()
            binding.recyclerImages.layoutParams = params

            val spanCount = minOf(3, imageUris.size)
            binding.recyclerImages.layoutManager = GridLayoutManager(binding.root.context, spanCount)

            if (imageAdapter == null) {
                imageAdapter = UserImageAdapter(onImageClick)
            }
            binding.recyclerImages.adapter = imageAdapter
            imageAdapter?.submitList(imageUris)

        } else if (hasSingleImage) {
            binding.recyclerImages.visibility = View.GONE
            binding.imageUserContent.visibility = View.VISIBLE

            val params = binding.imageUserContent.layoutParams as ConstraintLayout.LayoutParams
            params.topToBottom = binding.messageBubble.id
            params.topMargin = (4 * binding.imageUserContent.resources.displayMetrics.density).toInt()
            binding.imageUserContent.layoutParams = params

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
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/UserMessageViewHolder.kt
git commit -m "refactor: extract UserMessageViewHolder and UserImageAdapter to their own file"
```

---

### Task 5: 创建 BotMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/BotMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

将 ChatMessageAdapter.kt 中 `BotMessageViewHolder`（第 512-733 行）提取为顶层类。将 `formatTimestampStatic` 调用改为顶层函数调用。

```kotlin
package com.example.chat.ui.chat.adapter

import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.View
import android.widget.ImageView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.bumptech.glide.Glide
import com.example.chat.R
import com.example.chat.core.emotion.sticker.StickerEmotionMapping
import com.example.chat.databinding.ItemMessageBotBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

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
            val bubbleParams = binding.bubble.layoutParams as ConstraintLayout.LayoutParams
            bubbleParams.topToBottom = binding.quotePreviewContainer.id
            binding.bubble.layoutParams = bubbleParams
        } else {
            binding.quotePreviewContainer.visibility = View.GONE
            // 动态调整气泡约束：无引用时约束到 textTime 下方
            val bubbleParams = binding.bubble.layoutParams as ConstraintLayout.LayoutParams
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
                    transformations(CircleCropTransformation())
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
        val imageParams = binding.imageContent.layoutParams as ConstraintLayout.LayoutParams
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
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/BotMessageViewHolder.kt
git commit -m "refactor: extract BotMessageViewHolder to its own file"
```

---

### Task 6: 创建 VoiceCallMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/VoiceCallMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

将 ChatMessageAdapter.kt 中 `VoiceCallMessageViewHolder`（第 768-893 行）提取为顶层类。将 `formatTimestampStatic` 调用改为顶层函数调用。

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ItemMessageVoiceCallBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.VoiceCallMetadata
import com.example.chat.ui.chat.VoiceCallStatus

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

        val duration = metadata.durationSeconds
        val minutes = duration / 60
        val seconds = duration % 60

        when (metadata.status) {
            VoiceCallStatus.COMPLETED -> {
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_completed)
                binding.textCallDuration.text = String.format("%02d:%02d", minutes, seconds)
                binding.textCallDuration.visibility = View.VISIBLE
                binding.textCallStatus.visibility = View.GONE
            }
            VoiceCallStatus.CANCELLED -> {
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_cancelled)
                binding.textCallDuration.visibility = View.GONE
                binding.textCallStatus.text = "已取消"
                binding.textCallStatus.visibility = View.VISIBLE
            }
            VoiceCallStatus.MISSED -> {
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_missed)
                binding.textCallDuration.visibility = View.GONE
                binding.textCallStatus.text = "未接听"
                binding.textCallStatus.visibility = View.VISIBLE
            }
        }
    }

    private fun bindBotCard(metadata: VoiceCallMetadata, botAvatarPath: String?) {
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

        val duration = metadata.durationSeconds
        val minutes = duration / 60
        val seconds = duration % 60

        when (metadata.status) {
            VoiceCallStatus.COMPLETED -> {
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_completed)
                binding.textCallDurationBot.text = String.format("%02d:%02d", minutes, seconds)
                binding.textCallDurationBot.visibility = View.VISIBLE
                binding.textCallStatusBot.visibility = View.GONE
            }
            VoiceCallStatus.CANCELLED -> {
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_cancelled)
                binding.textCallDurationBot.visibility = View.GONE
                binding.textCallStatusBot.text = "已取消"
                binding.textCallStatusBot.visibility = View.VISIBLE
            }
            VoiceCallStatus.MISSED -> {
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_missed)
                binding.textCallDurationBot.visibility = View.GONE
                binding.textCallStatusBot.text = "未接听"
                binding.textCallStatusBot.visibility = View.VISIBLE
            }
        }
    }
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/VoiceCallMessageViewHolder.kt
git commit -m "refactor: extract VoiceCallMessageViewHolder to its own file"
```

---

### Task 7: 创建 VoiceMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/VoiceMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

将 ChatMessageAdapter.kt 中 `VoiceMessageViewHolder`（第 898-1133 行）提取为顶层类。将 `formatTimestampStatic` 调用改为顶层函数调用。此类有 companion object 中的 `hideCurrentTextOverlay()` 被 ChatActivity 外部调用，提取后导入路径变化。

完整代码：将原 ChatMessageAdapter.kt 第 898-1133 行的 `VoiceMessageViewHolder` 类体原样复制，仅做以下修改：
- `package` 声明改为 `package com.example.chat.ui.chat.adapter`
- 添加必要的 import
- `formatTimestampStatic` 调用改为顶层函数调用（去掉 `ChatMessageAdapter.` 前缀）

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/VoiceMessageViewHolder.kt
git commit -m "refactor: extract VoiceMessageViewHolder to its own file"
```

---

### Task 8: 创建 MCPAppMessageViewHolder.kt

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/MCPAppMessageViewHolder.kt`

- [ ] **Step 1: 创建文件**

将 ChatMessageAdapter.kt 中 `MCPAppMessageViewHolder`（第 1200-1847 行）提取为顶层类。将 `formatTimestampStatic` 和 `findActivity` 调用改为顶层函数调用。

完整代码：将原 ChatMessageAdapter.kt 第 1200-1847 行的 `MCPAppMessageViewHolder` 类体原样复制，仅做以下修改：
- `package` 声明改为 `package com.example.chat.ui.chat.adapter`
- 添加必要的 import（包括 `com.example.chat.ui.components.MCPAppFullscreenDialog`、`com.example.chat.core.protocol.mcpapps.MCPAppsRenderer`、`com.example.chat.core.protocol.MCPManager` 等）
- `formatTimestampStatic` 调用改为顶层函数调用（去掉 `ChatMessageAdapter.` 前缀）
- `findActivity` 调用改为顶层函数调用（已在同一 package，无需前缀）

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/MCPAppMessageViewHolder.kt
git commit -m "refactor: extract MCPAppMessageViewHolder to its own file"
```

---

### Task 9: 重写 ChatMessageAdapter.kt

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt`

- [ ] **Step 1: 重写 ChatMessageAdapter.kt，仅保留 Adapter 协调逻辑**

删除所有内部 ViewHolder 类、UserImageAdapter、DiffCallback、formatTimestampStatic、findActivity。保留：
- 构造函数（不变）
- setBotAvatarPath / setUserAvatarPath
- splitUserMessages + submitList
- companion object 中的 VIEW_TYPE 常量（保留，但删除 PAYLOAD 常量和 formatTimestampStatic）
- getItemViewType
- onCreateViewHolder
- onBindViewHolder（两个重载）
- onViewRecycled
- shouldShowTimestamp

关键变更：
- `DiffCallback()` → `ChatDiffCallback()`
- `PAYLOAD_CACHE_EXPIRED` → 直接引用顶层常量
- `PAYLOAD_CACHE_REFRESHED` → 直接引用顶层常量
- ViewHolder 类现在是同 package 顶层类，无需 import

新的 ChatMessageAdapter.kt 约 200 行，结构如下：

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.*
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.player.AudioPlayerController
import com.example.chat.ui.chat.QuotedMessage
import java.util.concurrent.TimeUnit

class ChatMessageAdapter(
    private val onImageClick: ((String) -> Unit)? = null,
    private val onBotImageClick: ((String) -> Unit)? = null,
    private val onBotMessageDoubleClick: ((String) -> Unit)? = null,
    private val onQuoteMessage: ((ChatUiMessage) -> Unit)? = null,
    private val onQuoteClick: ((QuotedMessage) -> Unit)? = null,
    private var userAvatarPath: String? = null,
    private var botAvatarPath: String? = null,
    private val audioPlayerController: AudioPlayerController? = null,
    private val mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer? = null,
    private val mcpManager: com.example.chat.core.protocol.MCPManager? = null,
    private val onMCPAppReload: ((String, String, String) -> Unit)? = null,
    private val onMCPAppTtlRenew: ((String) -> Unit)? = null
) : ListAdapter<ChatUiMessage, RecyclerView.ViewHolder>(ChatDiffCallback()) {

    // ... setBotAvatarPath, setUserAvatarPath, splitUserMessages, submitList 不变 ...

    companion object {
        private const val VIEW_TYPE_USER = 0
        private const val VIEW_TYPE_BOT = 1
        private const val VIEW_TYPE_TYPING = 2
        private const val VIEW_TYPE_IMAGE_GEN_LOADING = 3
        private const val VIEW_TYPE_VOICE_CALL_USER = 4
        private const val VIEW_TYPE_VOICE_CALL_BOT = 5
        private const val VIEW_TYPE_TTS_AUDIO = 6
        private const val VIEW_TYPE_TTS_AUDIO_LOADING = 7
        private const val VIEW_TYPE_MCP_APP = 8
    }

    // ... getItemViewType, onCreateViewHolder, onBindViewHolder, onViewRecycled, shouldShowTimestamp 不变 ...
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt
git commit -m "refactor: slim ChatMessageAdapter to coordinator-only, delegate to extracted ViewHolders"
```

---

### Task 10: 更新 ChatActivity.kt 导入

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt`

- [ ] **Step 1: 更新 VoiceMessageViewHolder 导入路径**

ChatActivity.kt 第 254 行当前调用：
```kotlin
ChatMessageAdapter.VoiceMessageViewHolder.hideCurrentTextOverlay()
```

VoiceMessageViewHolder 现在是顶层类，改为：
```kotlin
VoiceMessageViewHolder.hideCurrentTextOverlay()
```

添加 import：
```kotlin
import com.example.chat.ui.chat.adapter.VoiceMessageViewHolder
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt
git commit -m "refactor: update VoiceMessageViewHolder import in ChatActivity"
```

---

### Task 11: 验证编译

- [ ] **Step 1: 运行 Gradle 编译**

```bash
./gradlew :app:compileDebugKotlin
```

Expected: BUILD SUCCESSFUL

- [ ] **Step 2: 修复编译错误（如有）**

检查常见问题：
- 缺失 import
- `formatTimestampStatic` 调用未去掉 `ChatMessageAdapter.` 前缀
- `DiffCallback` 未改为 `ChatDiffCallback`
- `PAYLOAD_CACHE_EXPIRED` / `PAYLOAD_CACHE_REFRESHED` 引用路径

- [ ] **Step 3: 提交最终修复**

```bash
git add -A
git commit -m "fix: resolve compilation errors after ChatMessageAdapter split"
```

---

### Task 12: 最终提交

- [ ] **Step 1: 确认所有文件变更正确**

```bash
git status
git diff --stat HEAD~12
```

验证：
- ChatMessageAdapter.kt 从 ~1849 行减少到 ~200 行
- 新增 8 个文件（ViewHolderUtils + 7 个 ViewHolder 文件）
- ChatActivity.kt 仅变更 1 行导入 + 1 行调用

- [ ] **Step 2: 提交设计文档**

```bash
git add docs/superpowers/specs/2026-05-18-chat-adapter-split-design.md
git commit -m "docs: add ChatMessageAdapter split design spec"
```
