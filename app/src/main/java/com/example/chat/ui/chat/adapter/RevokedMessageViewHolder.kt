package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemMessageRevokedBinding
import com.example.chat.ui.chat.ChatUiMessage

/**
 * 撤回消息 ViewHolder
 *
 * 居中显示撤回提示，类似微信的系统消息样式：
 * - 用户撤回：显示 "你撤回了一条消息"
 * - AI撤回：显示 "消息已撤回"
 */
class RevokedMessageViewHolder(
    private val binding: ItemMessageRevokedBinding
) : RecyclerView.ViewHolder(binding.root) {

    companion object {
        /**
         * 创建 ViewHolder
         */
        fun create(parent: ViewGroup): RevokedMessageViewHolder {
            val binding = ItemMessageRevokedBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return RevokedMessageViewHolder(binding)
        }
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean) {
        // 时间戳显示
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // 撤回提示文字
        val revokedText = if (message.sender == com.example.chat.core.memory.Sender.USER) {
            "你撤回了一条消息"
        } else {
            "消息已撤回"
        }
        binding.textRevokedMessage.text = revokedText
    }
}