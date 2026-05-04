package com.example.chat.infra.scheduler.model

/**
 * 事件总线中的事件定义
 * 用于组件间解耦通信
 */
sealed class ScheduleEvent {
    abstract val timestamp: Long
    abstract val taskId: String
}

/**
 * 任务执行完成事件
 * TaskExecutor 执行完后发布
 * PhotoWorker 订阅此事件进行异步生图判断
 */
data class TaskExecutedEvent(
    override val taskId: String,
    val ruleId: String,
    val result: String,              // LLM 执行结果
    val activity: String,            // 活动描述
    val location: String?,           // 地点
    val needPhoto: Boolean,         // 是否需要拍照（LLM预判）
    val photoContext: String?,       // 生图上下文
    override val timestamp: Long = System.currentTimeMillis()
) : ScheduleEvent()

/**
 * 照片生成完成事件
 * PhotoWorker 生图成功后发布
 */
data class PhotoGeneratedEvent(
    override val taskId: String,
    val ruleId: String,
    val imageUrl: String,
    override val timestamp: Long = System.currentTimeMillis()
) : ScheduleEvent()

/**
 * 照片生成跳过事件
 * PhotoWorker 判断不需要生图或生图失败时发布
 */
data class PhotoSkippedEvent(
    override val taskId: String,
    val ruleId: String,
    val reason: String,  // "no_photo_needed" | "generation_failed:xxx"
    override val timestamp: Long = System.currentTimeMillis()
) : ScheduleEvent()

/**
 * 行程同步完成事件
 */
data class ItinerarySyncedEvent(
    override val taskId: String,
    val date: String,
    val addedCount: Int,
    val removedCount: Int,
    override val timestamp: Long = System.currentTimeMillis()
) : ScheduleEvent()
