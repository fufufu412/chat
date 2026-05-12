package com.example.chat.ui.chat.adapter

import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemImagePreviewBinding

class ImagePreviewAdapter(
    private val onRemoveImage: (Uri) -> Unit
) : ListAdapter<Uri, ImagePreviewAdapter.ImagePreviewViewHolder>(ImagePreviewDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImagePreviewViewHolder {
        val binding = ItemImagePreviewBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ImagePreviewViewHolder(binding, onRemoveImage)
    }

    override fun onBindViewHolder(holder: ImagePreviewViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class ImagePreviewViewHolder(
        private val binding: ItemImagePreviewBinding,
        private val onRemoveImage: (Uri) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(uri: Uri) {
            binding.imagePreview.load(uri) {
                crossfade(true)
                placeholder(R.drawable.pixel_placeholder)
            }
            binding.btnRemoveImage.setOnClickListener {
                onRemoveImage(uri)
            }
        }
    }

    class ImagePreviewDiffCallback : DiffUtil.ItemCallback<Uri>() {
        override fun areItemsTheSame(oldItem: Uri, newItem: Uri): Boolean {
            return oldItem == newItem
        }

        override fun areContentsTheSame(oldItem: Uri, newItem: Uri): Boolean {
            return oldItem == newItem
        }
    }
}
