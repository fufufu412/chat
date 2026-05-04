package com.example.chat.ui.moments

/**
 * 朋友圈列表项类型
 */
sealed class MomentsItem {
    // 头部（用户背景图和头像）
    data class Header(
        val backgroundImage: String? = null,
        val avatar: String? = null,
        val nickname: String
    ) : MomentsItem()

    // 评论
    data class Comment(
        val id: String,
        val userId: String,
        val userName: String,
        val content: String,
        val timestamp: Long = 0
    )

    // 朋友圈帖子
    data class Post(
        val id: String,
        val userId: String,
        val userName: String,
        val userAvatar: String? = null,
        val content: String,
        val images: List<String> = emptyList(),
        val video: String? = null,
        val videoThumbnail: String? = null,
        val timestamp: Long,
        val liked: Boolean = false,
        val likes: List<String> = emptyList(),  // 点赞用户列表
        val comments: List<Comment> = emptyList(),
        val location: String? = null  // 位置信息
    ) : MomentsItem()
}
