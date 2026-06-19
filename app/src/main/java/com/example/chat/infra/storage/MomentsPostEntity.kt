package com.example.chat.infra.storage

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * 朋友圈帖子实体
 */
@Entity(tableName = "moments_posts")
data class MomentsPostEntity(
    @PrimaryKey
    val id: String,
    val userId: String,
    val userName: String,
    val userAvatar: String? = null,
    val content: String,
    /** 图片对象名列表，JSON 数组格式，如 ["moments/user1/uuid1.jpg","moments/user1/uuid2.jpg"] */
    val imageObjects: String = "[]",
    /** 视频对象名，如 "moments/user1/uuid.mp4" */
    val videoObject: String? = null,
    val location: String? = null,
    val timestamp: Long,
    val liked: Boolean = false,
    /** 点赞用户列表，JSON 数组格式 */
    val likes: String = "[]"
)

/**
 * 朋友圈帖子 DAO
 */
@Dao
interface MomentsPostDao {
    @Query("SELECT * FROM moments_posts ORDER BY timestamp DESC")
    fun getAllPosts(): Flow<List<MomentsPostEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPost(post: MomentsPostEntity)

    @Query("DELETE FROM moments_posts WHERE id = :id")
    suspend fun deletePost(id: String)

    @Query("UPDATE moments_posts SET liked = :liked, likes = :likes WHERE id = :id")
    suspend fun updateLike(id: String, liked: Boolean, likes: String)
}
