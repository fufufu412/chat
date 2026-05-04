package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.databinding.ItemPublishMediaGridBinding
import java.io.File

class PublishMediaGridAdapter(
    private val mediaList: MutableList<PublishMomentsActivity.PublishMedia>,
    private val onRemoveClick: (Int) -> Unit
) : RecyclerView.Adapter<PublishMediaGridAdapter.MediaViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaViewHolder {
        val binding = ItemPublishMediaGridBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        // 计算正方形尺寸：屏幕宽度除以3，减去padding
        val screenWidth = parent.context.resources.displayMetrics.widthPixels
        val squareSize = (screenWidth - 16 * 4) / 3 // 16dp padding * 2 边距，4dp item间距
        binding.imageMedia.layoutParams.height = squareSize
        return MediaViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MediaViewHolder, position: Int) {
        holder.bind(mediaList[position], position)
    }

    override fun getItemCount(): Int = mediaList.size

    inner class MediaViewHolder(
        private val binding: ItemPublishMediaGridBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(media: PublishMomentsActivity.PublishMedia, position: Int) {
            binding.imageMedia.load(File(media.path)) {
                crossfade(true)
            }

            binding.iconVideo.visibility = if (media.isVideo) View.VISIBLE else View.GONE

            binding.btnRemove.setOnClickListener {
                onRemoveClick(position)
            }
        }
    }
}
