package com.example.chat.infra.scheduler.model

import java.time.LocalDateTime

/**
 * 行程单项数据模型
 * 从LLM解析结果转换而来
 *
 * 支持三种触发模式：
 * 1. 只有时间触发 (datetime 有值, geofenceTrigger 为 null)
 * 2. 只有位置触发 (datetime 为 null, geofenceTrigger 有值)
 * 3. 时间+位置触发 (datetime 有值, geofenceTrigger 有值)
 */
data class ScheduleItem(
    val id: String,
    val datetime: LocalDateTime? = null,       // 时间（可选，为null表示只有位置触发）
    val activity: String,                // 活动描述
    val location: String? = null,        // 地点（可选）
    val needPhoto: Boolean = false,       // 是否需要拍照（LLM判断）
    val photoContext: String? = null,    // 生图上下文描述
    val dressCode: String? = null,        // 穿着打扮描述
    val roleId: String? = null,          // 关联的AI角色ID（可选）
    val geofenceTrigger: TriggerConfig.GeofenceConfig? = null  // 位置触发配置
) {
    companion object {
        fun generateId(): String = java.util.UUID.randomUUID().toString()
    }

    /**
     * 判断触发类型
     */
    fun hasTimeTrigger(): Boolean = datetime != null
    fun hasGeofenceTrigger(): Boolean = geofenceTrigger != null
    fun hasOnlyGeofenceTrigger(): Boolean = datetime == null && geofenceTrigger != null
}

/**
 * 行程记录（用于持久化）
 */
data class ItineraryRecord(
    val id: String = java.util.UUID.randomUUID().toString(),
    val rawText: String,                 // 原始输入
    val date: String,                    // 日期（yyyy-MM-dd）
    val items: List<ScheduleItem>,
    val createdAt: Long = System.currentTimeMillis()
)
