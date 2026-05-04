package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.FragmentMomentsPostBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 朋友圈列表适配器
 */
class MomentsAdapter(
    private val items: List<MomentsItem>,
    private val onHeaderBackgroundClick: (() -> Unit)? = null,
    private val onLikeClick: ((MomentsItem.Post) -> Unit)? = null,
    private val onCommentClick: ((MomentsItem.Post) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_POST = 1
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is MomentsItem.Header -> TYPE_HEADER
            is MomentsItem.Post -> TYPE_POST
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_HEADER -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_moments_header, parent, false)
                HeaderViewHolder(view)
            }
            else -> {
                val binding = FragmentMomentsPostBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
                PostViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is MomentsItem.Header -> (holder as HeaderViewHolder).bind(item)
            is MomentsItem.Post -> (holder as PostViewHolder).bind(item)
        }
    }

    override fun getItemCount(): Int = items.size

    inner class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val imageBackground: android.widget.ImageView =
            itemView.findViewById(R.id.imageBackground)
        private val imageAvatar: android.widget.ImageView =
            itemView.findViewById(R.id.imageAvatar)
        private val textNickname: android.widget.TextView =
            itemView.findViewById(R.id.textNickname)

        fun bind(header: MomentsItem.Header) {
            // 背景图 - 如果没有设置背景图，则不显示图片
            imageBackground.setImageDrawable(null)
            if (!header.backgroundImage.isNullOrEmpty()) {
                if (header.backgroundImage.startsWith("http")) {
                    imageBackground.load(header.backgroundImage) {
                        crossfade(true)
                    }
                } else {
                    imageBackground.load(File(header.backgroundImage)) {
                        crossfade(true)
                    }
                }
            }

            // 背景图点击事件
            imageBackground.setOnClickListener {
                onHeaderBackgroundClick?.invoke()
            }

            // 头像
            if (!header.avatar.isNullOrEmpty()) {
                imageAvatar.load(java.io.File(header.avatar)) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            } else {
                imageAvatar.setImageResource(R.drawable.icon)
            }

            textNickname.text = header.nickname
        }
    }

    inner class PostViewHolder(
        private val binding: FragmentMomentsPostBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(post: MomentsItem.Post) {
            // 用户头像
            if (!post.userAvatar.isNullOrEmpty()) {
                binding.imageAvatar.load(java.io.File(post.userAvatar)) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.icon)
            }

            // 昵称
            binding.textNickname.text = post.userName

            // 内容
            binding.textContent.text = post.content
            binding.textContent.visibility = if (post.content.isNotEmpty()) View.VISIBLE else View.GONE

            // 图片
            if (post.images.isNotEmpty()) {
                binding.recyclerImages.visibility = View.VISIBLE
                binding.recyclerImages.layoutManager = GridLayoutManager(
                    binding.root.context,
                    if (post.images.size == 1) 1 else 3
                )
                binding.recyclerImages.adapter = MomentsImageAdapter(post.images)
            } else {
                binding.recyclerImages.visibility = View.GONE
            }

            // 视频
            if (!post.video.isNullOrEmpty()) {
                binding.videoContainer.visibility = View.VISIBLE
                if (!post.videoThumbnail.isNullOrEmpty()) {
                    binding.imageVideoThumbnail.load(post.videoThumbnail) {
                        crossfade(true)
                    }
                }
            } else {
                binding.videoContainer.visibility = View.GONE
            }

            // 时间
            binding.textTime.text = formatTime(post.timestamp)

            // 位置信息
            if (!post.location.isNullOrEmpty()) {
                binding.textLocation.visibility = View.VISIBLE
                binding.textLocation.text = post.location
            } else {
                binding.textLocation.visibility = View.GONE
            }

            // 点赞按钮
            binding.btnLike.setOnClickListener {
                onLikeClick?.invoke(post)
            }

            // 评论按钮
            binding.btnComment.setOnClickListener {
                onCommentClick?.invoke(post)
            }

            // 点赞列表
            if (post.likes.isNotEmpty()) {
                binding.likeContainer.visibility = View.VISIBLE
                binding.textLikes.text = post.likes.joinToString("、")
            } else {
                binding.likeContainer.visibility = View.GONE
            }

            // 评论列表
            if (post.comments.isNotEmpty()) {
                binding.recyclerComments.visibility = View.VISIBLE
                binding.recyclerComments.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(binding.root.context)
                binding.recyclerComments.adapter = CommentsAdapter(post.comments)
            } else {
                binding.recyclerComments.visibility = View.GONE
            }
        }

        private fun formatTime(timestamp: Long): String {
            val now = System.currentTimeMillis()
            val diff = now - timestamp
            return when {
                diff < 60000 -> "刚刚"
                diff < 3600000 -> "${diff / 60000}分钟前"
                diff < 86400000 -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
                else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
            }
        }
    }
}
