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