package com.example.chat.core.response

import java.util.UUID

/**
 * 参考图配置 - 用于图片生成时的参考图
 *
 * @param id 唯一标识
 * @param localPath 本地存储路径
 * @param description 用户添加的文字说明（如：身材照、面部特写等）
 * @param order 排序顺序
 * @param createdAt 创建时间
 */
data class ReferenceImageConfig(
    val id: String = UUID.randomUUID().toString(),
    val localPath: String,
    val description: String = "",
    val order: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 角色的参考图配置集合
 *
 * @param images 参考图列表
 */
data class ReferenceImagesConfig(
    val images: List<ReferenceImageConfig> = emptyList()
) {
    companion object {
        /**
         * 最大参考图数量
         */
        const val MAX_COUNT = 15
    }

    /**
     * 是否可以添加更多图片
     */
    fun canAddMore(): Boolean = images.size < MAX_COUNT

    /**
     * 添加新的参考图
     */
    fun addImage(image: ReferenceImageConfig): ReferenceImagesConfig {
        if (!canAddMore()) return this
        val newOrder = images.size
        return copy(images = images + image.copy(order = newOrder))
    }

    /**
     * 删除参考图
     */
    fun removeImage(imageId: String): ReferenceImagesConfig {
        val filtered = images.filterNot { it.id == imageId }
        // 重新排序
        val reordered = filtered.mapIndexed { index, img -> img.copy(order = index) }
        return copy(images = reordered)
    }

    /**
     * 更新参考图说明
     */
    fun updateDescription(imageId: String, description: String): ReferenceImagesConfig {
        return copy(
            images = images.map { img ->
                if (img.id == imageId) img.copy(description = description) else img
            }
        )
    }

    /**
     * 重新排序
     */
    fun reorder(fromPosition: Int, toPosition: Int): ReferenceImagesConfig {
        if (fromPosition == toPosition) return this
        if (fromPosition < 0 || fromPosition >= images.size) return this
        if (toPosition < 0 || toPosition >= images.size) return this

        val mutableList = images.toMutableList()
        val item = mutableList.removeAt(fromPosition)
        mutableList.add(toPosition, item)

        // 更新所有 order
        val reordered = mutableList.mapIndexed { index, img -> img.copy(order = index) }
        return copy(images = reordered)
    }

    /**
     * 获取排序后的图片列表
     */
    fun getSortedImages(): List<ReferenceImageConfig> {
        return images.sortedBy { it.order }
    }
}
