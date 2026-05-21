package com.example.chat.infra.scheduler.model

/**
 * 触发器配置
 * 用于 TriggerDispatcher 分发到不同的触发处理器
 */
data class Trigger(
    val id: String = java.util.UUID.randomUUID().toString(),
    val type: Type,
    val config: TriggerConfig,
    val taskId: String  // 关联的 ItineraryTask id
) {
    enum class Type {
        TIME,       // 时间触发（走 AlarmManager ）
        GEOFENCE    // 位置触发（走 Geofencing API）
    }
}

/**
 * 触发器配置基类
 */
sealed class TriggerConfig {
    /**
     * 时间触发配置
     */
    data class TimeConfig(
        val datetime: Long  // 毫秒时间戳
    ) : TriggerConfig()

    /**
     * 位置触发配置
     */
    data class GeofenceConfig(
        val latitude: Double,
        val longitude: Double,
        val radiusMeters: Float = 100f,
        val enter: Boolean = true,       // 进入时触发
        val exit: Boolean = false,       // 离开时触发
        val name: String? = null         // 位置名称（用于显示）
    ) : TriggerConfig()
}
