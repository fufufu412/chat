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