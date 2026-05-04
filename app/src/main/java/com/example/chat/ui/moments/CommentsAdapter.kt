package com.example.chat.ui.moments

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemMomentsCommentBinding

/**
 * 朋友圈评论适配器
 */
class CommentsAdapter(
    private val comments: List<MomentsItem.Comment>
) : RecyclerView.Adapter<CommentsAdapter.CommentViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CommentViewHolder {
        val binding = ItemMomentsCommentBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return CommentViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CommentViewHolder, position: Int) {
        holder.bind(comments[position])
    }

    override fun getItemCount(): Int = comments.size

    inner class CommentViewHolder(
        private val binding: ItemMomentsCommentBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(comment: MomentsItem.Comment) {
            binding.textComment.text = "${comment.userName}: ${comment.content}"
        }
    }
}
