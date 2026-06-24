package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.core.memory.Sender
import com.example.chat.databinding.ItemMessageBotBinding
import com.example.chat.databinding.ItemMessageTypingBinding
import com.example.chat.databinding.ItemMessageUserBinding
import com.example.chat.databinding.ItemMessageImageGenLoadingBinding
import com.example.chat.databinding.ItemMessageVoiceCallBinding
import com.example.chat.databinding.ItemMessageVoiceBinding
import com.example.chat.databinding.ItemMessageMcpAppBinding
import com.example.chat.databinding.ItemMessageFileBinding
import com.example.chat.databinding.ItemMessageFileUserBinding
import com.example.chat.databinding.ItemMessageRevokedBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.player.AudioPlayerController
import com.example.chat.ui.chat.QuotedMessage
import com.example.chat.ui.chat.widget.TaskStateManager
import java.util.concurrent.TimeUnit

/**
 * Chat message adapter with pixel-style rendering
 */
class ChatMessageAdapter(
    private val listener: MessageInteractionListener,
    private var userAvatarPath: String? = null,
    private var botAvatarPath: String? = null,
    private val audioPlayerController: AudioPlayerController? = null,
    private val mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer? = null,
    private val mcpManager: com.example.chat.core.protocol.MCPManager? = null,
    /**
     * 灵动岛任务实时拉取器：bind TypingMessageViewHolder 时取一次，
     * 用于 Activity 重建后让新 ViewHolder 立即同步到当前真实的工具状态。
     * 默认空列表，保持旧调用方零改动。
     */
    private val islandTasksSupplier: () -> List<TaskStateManager.TaskState> = { emptyList() }
) : ListAdapter<ChatUiMessage, RecyclerView.ViewHolder>(ChatDiffCallback()) {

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
        private const val VIEW_TYPE_FILE = 9  // 文件消息（AI/bot）
        private const val VIEW_TYPE_FILE_USER = 10  // 文件消息（用户）
        private const val VIEW_TYPE_REVOKED = 11  // 撤回消息（居中系统消息样式）
    }

    override fun getItemViewType(position: Int): Int {
        val message = getItem(position)
        return when {
            message.isRevoked -> VIEW_TYPE_REVOKED  // 撤回消息使用独立布局
            message.type == "IMAGE_GEN_LOADING" -> VIEW_TYPE_IMAGE_GEN_LOADING
            message.type == "VOICE_CALL" && message.sender == Sender.USER -> VIEW_TYPE_VOICE_CALL_USER
            message.type == "VOICE_CALL" && message.sender == Sender.BOT -> VIEW_TYPE_VOICE_CALL_BOT
            message.type == "TTS_AUDIO" -> VIEW_TYPE_TTS_AUDIO
            message.type == "TTS_AUDIO_LOADING" -> VIEW_TYPE_TTS_AUDIO_LOADING  // 加载中状态
            message.type == "MCP_APP" -> VIEW_TYPE_MCP_APP
            message.type == "FILE" && message.sender == Sender.USER -> VIEW_TYPE_FILE_USER
            message.type == "FILE" -> VIEW_TYPE_FILE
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
                UserMessageViewHolder(binding, listener::onImageClick, listener::onMessageLongClick, listener::onQuoteClick)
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
                VoiceMessageViewHolder(binding, audioPlayerController, listener::onBotMessageDoubleClick, listener::onVoiceMessageLongClick)
            }
            VIEW_TYPE_TTS_AUDIO_LOADING -> {
                // 加载中状态复用 VoiceMessageViewHolder，显示加载动画
                val binding = ItemMessageVoiceBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                VoiceMessageViewHolder(binding, audioPlayerController, listener::onBotMessageDoubleClick, listener::onVoiceMessageLongClick)
            }
            VIEW_TYPE_MCP_APP -> {
                val binding = ItemMessageMcpAppBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                MCPAppMessageViewHolder(binding, listener::onBotMessageDoubleClick)
            }
            VIEW_TYPE_FILE -> {
                val binding = ItemMessageFileBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                FileMessageViewHolder(
                    binding,
                    listener::onFileClick,
                    listener::onFileLongPress,
                    listener::onSkillFileLongPress,
                    listener::onFileMessageLongClick,
                )
            }
            VIEW_TYPE_FILE_USER -> {
                val binding = ItemMessageFileUserBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                UserFileMessageViewHolder(
                    binding,
                    listener::onFileClick,
                    listener::onFileLongPress,
                    listener::onSkillFileLongPress,
                    listener::onFileMessageLongClick,
                )
            }
            VIEW_TYPE_REVOKED -> {
                RevokedMessageViewHolder.create(parent)
            }
            else -> {
                val binding = ItemMessageBotBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                BotMessageViewHolder(binding, listener::onBotImageClick, listener::onBotMessageDoubleClick, listener::onMessageLongClick, listener::onQuoteClick)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = getItem(position)
        val showTimestamp = shouldShowTimestamp(position)

        when (holder) {
            is UserMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath)
            is BotMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)
            is TypingMessageViewHolder -> {
                holder.bind(message, botAvatarPath)
                // bind 后立即同步当前真实的灵动岛任务，避免 Activity 重建后
                // 新 ViewHolder 的 cachedTasks 为空导致终端日志/视频区缺失工具状态。
                val tasks = islandTasksSupplier()
                if (tasks.isNotEmpty()) {
                    holder.updateIsland(tasks)
                }
            }
            is ImageGenLoadingViewHolder -> holder.bind(message)
            is VoiceCallMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath, botAvatarPath)
            is VoiceMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)  // TTS_AUDIO 和 TTS_AUDIO_LOADING
            is MCPAppMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath, mcpAppsRenderer, mcpManager, listener::onMCPAppReload, listener::onMCPAppTtlRenew)
            is FileMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)
            is UserFileMessageViewHolder -> holder.bind(message, showTimestamp, userAvatarPath)
            is RevokedMessageViewHolder -> holder.bind(message, showTimestamp)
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
                PAYLOAD_CONTENT_CHANGED -> {
                    // 流式文本内容增量更新：仅重渲染 Markdown，不重载头像/布局
                    if (holder is BotMessageViewHolder) {
                        holder.updateContent(message)
                    }
                }
                PAYLOAD_AUDIO_CHANGED -> {
                    // 音频状态变化：仅更新播放控件
                    if (holder is VoiceMessageViewHolder) {
                        holder.updateAudioState(message)
                    }
                }
                PAYLOAD_TTL_CHANGED -> {
                    // MCP App TTL 变化
                    if (holder is MCPAppMessageViewHolder) {
                        holder.updateExpiredState(message, mcpManager)
                    }
                }
                PAYLOAD_REVOKED_CHANGED -> {
                    // 撤回状态变化：需要重新绑定（因为布局完全不同）
                    // 注意：撤回消息的 ViewHolder 类型不同，此处 payload 不会触发
                    // 实际撤回会触发 notifyDataSetChanged 或 submitList
                    when (holder) {
                        is UserMessageViewHolder -> holder.updateRevokedState(message)
                        is BotMessageViewHolder -> holder.updateRevokedState(message)
                    }
                }
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        when (holder) {
            is UserMessageViewHolder -> holder.unbind()
            is BotMessageViewHolder -> holder.unbind()  // 清理头像/气泡监听器，避免复用串扰
            is TypingMessageViewHolder -> holder.unbind()
            is ImageGenLoadingViewHolder -> holder.unbind()
            is VoiceMessageViewHolder -> holder.unbind()  // TTS_AUDIO 和 TTS_AUDIO_LOADING
            is MCPAppMessageViewHolder -> holder.destroy()  // MCP_APP: 真正销毁 WebView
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

    fun setUserAvatarPath(path: String?) {
        userAvatarPath = path
    }

    fun fadeOutTyping(recyclerView: RecyclerView, onEnd: () -> Unit) {
        val count = itemCount
        if (count == 0) {
            onEnd()
            return
        }
        val lastPos = count - 1
        val holder = recyclerView.findViewHolderForAdapterPosition(lastPos)
        if (holder is TypingMessageViewHolder) {
            holder.fadeOut(onEnd)
        } else {
            onEnd()
        }
    }
}