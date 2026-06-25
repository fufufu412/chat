package com.example.chat.ui.chat.adapter

import android.view.ViewGroup
import androidx.core.net.toUri
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.example.chat.R
import com.github.chrisbanes.photoview.PhotoView

class ImagePreviewPagerAdapter(
    private val imageUris: List<String>,
    private val onImageClick: (() -> Unit)? = null,
    private val onImageLongClick: ((String) -> Unit)? = null
) : RecyclerView.Adapter<ImagePreviewPagerAdapter.ImageViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ImageViewHolder {
        val photoView = PhotoView(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            maximumScale = 5f
            mediumScale = 2.5f
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        return ImageViewHolder(photoView, onImageClick, onImageLongClick)
    }

    override fun onBindViewHolder(holder: ImageViewHolder, position: Int) {
        holder.bind(imageUris[position])
    }

    override fun getItemCount(): Int = imageUris.size

    override fun onViewRecycled(holder: ImageViewHolder) {
        super.onViewRecycled(holder)
        holder.unbind()
    }

    class ImageViewHolder(
        private val photoView: PhotoView,
        private val onImageClick: (() -> Unit)?,
        private val onImageLongClick: ((String) -> Unit)?
    ) : RecyclerView.ViewHolder(photoView) {

        fun bind(uri: String) {
            photoView.setOnClickListener { onImageClick?.invoke() }
            photoView.setOnLongClickListener {
                onImageLongClick?.invoke(uri)
                true
            }
            Glide.with(photoView.context)
                .load(uri.toUri())
                .placeholder(R.drawable.pixel_placeholder)
                .error(R.drawable.pixel_placeholder)
                .into(photoView)
        }

        fun unbind() {
            Glide.with(photoView.context).clear(photoView)
            photoView.setOnClickListener(null)
            photoView.setOnLongClickListener(null)
        }
    }
}
