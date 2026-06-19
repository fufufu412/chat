package com.example.chat.infra.moments

import com.example.chat.infra.minio.MinioService
import com.example.chat.infra.storage.MomentsPostDao
import com.example.chat.infra.storage.MomentsPostEntity
import com.example.chat.ui.moments.MomentsItem
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 朋友圈数据仓库。
 *
 * <p>统一封装 Room 实体 → 视图模型 `MomentsItem.Post` 的转换逻辑：
 * <ul>
 *   <li>解析 `imageObjects` / `likes` 字段的 JSON 数组</li>
 *   <li>为每个图片/视频 object 生成 MinIO 签名 URL</li>
 * </ul>
 *
 * <p>调用方只需要订阅 [observePosts] 即可拿到可直接用于列表渲染的 `Post` 列表。
 * 头部（用户昵称/头像/背景图）由调用方根据 `PreferencesStorage` / `SecureStorage` 自行拼装，
 * 不放在仓库里，避免与具体用户上下文耦合。
 */
@Singleton
class MomentsRepository @Inject constructor(
    private val dao: MomentsPostDao,
    private val minioService: MinioService,
    private val gson: Gson
) {

    /**
     * 订阅所有朋友圈帖子（按时间倒序），自动转成 [MomentsItem.Post]。
     */
    fun observePosts(): Flow<List<MomentsItem.Post>> =
        dao.getAllPosts().map { entities -> entities.map { it.toPost() } }

    private suspend fun MomentsPostEntity.toPost(): MomentsItem.Post {
        val imageObjects: List<String> = parseJsonList(imageObjects)
        val likesList: List<String> = parseJsonList(likes)

        val imageUrls = imageObjects.mapNotNull { objName ->
            runCatching { minioService.getPresignedUrl(objName) }.getOrNull()
        }

        val videoUrl = videoObject?.takeIf { it.isNotEmpty() }?.let { objName ->
            runCatching { minioService.getPresignedUrl(objName) }.getOrNull()
        }

        return MomentsItem.Post(
            id = id,
            userId = userId,
            userName = userName,
            userAvatar = userAvatar,
            content = content,
            images = imageUrls,
            video = videoUrl,
            videoThumbnail = null,
            timestamp = timestamp,
            liked = liked,
            likes = likesList,
            location = location
        )
    }

    private fun parseJsonList(json: String): List<String> = runCatching {
        gson.fromJson<List<String>>(json, object : TypeToken<List<String>>() {}.type)
    }.getOrDefault(emptyList())
}
