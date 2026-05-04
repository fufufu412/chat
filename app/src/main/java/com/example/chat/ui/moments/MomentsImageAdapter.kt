package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMomentsImageBinding

/**
 * 朋友圈图片适配器
 */
class MomentsImageAdapter(
    private val images: List<String>
) : RecyclerView.Adapter<MomentsImageAdapter.ImageViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val binding = ItemMomentsImageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ImageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
        holder.bind(images[position])
    }

    override fun getItemCount(): Int = images.size

    inner class ImageViewHolder(
        private val binding: ItemMomentsImageBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(imageUrl: String) {
            binding.imageContent.load(imageUrl) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
            }
        }
    }
}
