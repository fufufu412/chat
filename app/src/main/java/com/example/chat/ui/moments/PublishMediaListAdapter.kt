package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemPublishMediaListBinding
import java.io.File

class PublishMediaListAdapter(
    private val mediaList: MutableList<PublishMomentsActivity.PublishMedia>,
    private val onRemoveClick: (Int) -> Unit
) : RecyclerView.Adapter<PublishMediaListAdapter.MediaViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaViewHolder {
        val binding = ItemPublishMediaListBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return MediaViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MediaViewHolder, position: Int) {
        holder.bind(mediaList[position], position)
    }

    override fun getItemCount(): Int = mediaList.size

    inner class MediaViewHolder(
        private val binding: ItemPublishMediaListBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(media: PublishMomentsActivity.PublishMedia, position: Int) {
            val file = File(media.path)
            val fileName = file.name
            val fileSize = formatFileSize(file.length())

            binding.textMediaName.text = if (media.isVideo) "视频: $fileName" else "图片: $fileName"
            binding.textMediaSize.text = fileSize

            binding.imageMedia.load(File(media.path)) {
                crossfade(true)
            }

            binding.iconVideo.visibility = if (media.isVideo) View.VISIBLE else View.GONE

            binding.btnRemove.setOnClickListener {
                onRemoveClick(position)
            }
        }

        private fun formatFileSize(size: Long): String {
            return when {
                size < 1024 -> "$size B"
                size < 1024 * 1024 -> "${size / 1024} KB"
                else -> String.format("%.1f MB", size / (1024.0 * 1024.0))
            }
        }
    }
}
