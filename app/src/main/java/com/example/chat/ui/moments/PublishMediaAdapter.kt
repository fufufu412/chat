package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemPublishMediaBinding
import com.example.chat.databinding.ItemPublishMediaAddBinding
import java.io.File

class PublishMediaAdapter(
    private val mediaList: MutableList<PublishMomentsActivity.PublishMedia>,
    private val onAddClick: () -> Unit,
    private val onRemoveClick: (Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_ADD = 0
        private const val TYPE_MEDIA = 1
        private const val MAX_MEDIA_COUNT = 9
    }

    override fun getItemViewType(position: Int): Int {
        return if (position == 0 && mediaList.size < MAX_MEDIA_COUNT) TYPE_ADD else TYPE_MEDIA
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_ADD -> {
                val binding = ItemPublishMediaAddBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
                AddMediaViewHolder(binding)
            }
            else -> {
                val binding = ItemPublishMediaBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
                MediaViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is AddMediaViewHolder -> holder.bind()
            is MediaViewHolder -> {
                val media = mediaList[position - 1]
                holder.bind(media, position - 1)
            }
        }
    }

    override fun getItemCount(): Int {
        return if (mediaList.size < MAX_MEDIA_COUNT) mediaList.size + 1 else mediaList.size
    }

    inner class AddMediaViewHolder(
        private val binding: ItemPublishMediaAddBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind() {
            binding.root.setOnClickListener {
                onAddClick()
            }
        }
    }

    inner class MediaViewHolder(
        private val binding: ItemPublishMediaBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(media: PublishMomentsActivity.PublishMedia, position: Int) {
            if (media.isVideo) {
                binding.imageMedia.load(File(media.path)) {
                    crossfade(true)
                }
                binding.iconVideo.visibility = View.VISIBLE
            } else {
                binding.imageMedia.load(File(media.path)) {
                    crossfade(true)
                }
                binding.iconVideo.visibility = View.GONE
            }

            binding.btnRemove.setOnClickListener {
                onRemoveClick(position)
            }
        }
    }
}
