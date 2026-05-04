package com.example.chat.infra.scheduler.model

import java.time.LocalDateTime

/**
 * 行程单项数据模型
 * 从LLM解析结果转换而来
 */
data class ScheduleItem(
    val id: String,
    val datetime: LocalDateTime,        // ISO8601 格式的完整时间
    val activity: String,                // 活动描述
    val location: String? = null,        // 地点（可选）
    val needPhoto: Boolean = false,       // 是否需要拍照（LLM判断）
    val photoContext: String? = null,    // 生图上下文描述
    val dressCode: String? = null,        // 穿着打扮描述
    val roleId: String? = null           // 关联的AI角色ID（可选）
) {
    companion object {
        fun generateId(): String = java.util.UUID.randomUUID().toString()
    }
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
