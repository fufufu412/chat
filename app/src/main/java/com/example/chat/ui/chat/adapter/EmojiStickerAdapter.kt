package com.example.chat.ui.chat.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.chat.databinding.ItemEmojiStickerBinding
import com.example.chat.ui.chat.emoji.EmojiSticker

/**
 * 表情包网格适配器
 * 选择器中只显示静态图，点击发送后才播放动图
 */
class EmojiStickerAdapter(
    private val stickers: List<EmojiSticker>,
    private val onStickerClick: (EmojiSticker) -> Unit
) : RecyclerView.Adapter<EmojiStickerAdapter.StickerViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StickerViewHolder {
        val binding = ItemEmojiStickerBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return StickerViewHolder(binding)
    }

    override fun onBindViewHolder(holder: StickerViewHolder, position: Int) {
        holder.bind(stickers[position])
    }

    override fun getItemCount(): Int = stickers.size

    inner class StickerViewHolder(
        private val binding: ItemEmojiStickerBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(sticker: EmojiSticker) {
            // 选择器中只显示 GIF 的第一帧（静态预览图），节省性能
            Glide.with(binding.root.context)
                .asBitmap()  // 只加载第一帧作为静态图
                .load("file:///android_asset/emoji/${sticker.fileName}")
                .into(binding.imageEmojiSticker)

            binding.root.setOnClickListener {
                onStickerClick(sticker)
            }
        }
    }
}
