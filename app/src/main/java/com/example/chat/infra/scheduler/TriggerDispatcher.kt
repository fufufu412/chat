package com.example.chat.infra.scheduler

import android.util.Log
import com.example.chat.infra.scheduler.model.Trigger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 触发器分发中心
 * 根据 Trigger.type 分发到不同的处理器
 *
 * 分离设计：
 * - TimeTriggerHandler: 时间触发（走 AlarmManager）
 * - LocationTriggerHandler: 位置触发（走 Geofencing API）
 */
@Singleton
class TriggerDispatcher @Inject constructor(
    private val timeTriggerHandler: TimeTriggerHandler,
    private val locationTriggerHandler: LocationTriggerHandler
) {
    private val tag = "TriggerDispatcher"

    /**
     * 分发触发器到对应处理器
     */
    fun dispatch(trigger: Trigger) {
        Log.d(tag, "Dispatching trigger: type=${trigger.type}, id=${trigger.id}")

        when (trigger.type) {
            Trigger.Type.TIME -> timeTriggerHandler.schedule(trigger)
            Trigger.Type.GEOFENCE -> locationTriggerHandler.register(trigger)
        }
    }

    /**
     * 取消触发器
     */
    fun cancel(trigger: Trigger) {
        Log.d(tag, "Cancelling trigger: type=${trigger.type}, id=${trigger.id}")

        when (trigger.type) {
            Trigger.Type.TIME -> timeTriggerHandler.cancel(trigger.id)
            Trigger.Type.GEOFENCE -> locationTriggerHandler.unregister(trigger.id)
        }
    }

    /**
     * 取消所有触发器（用于行程同步时清除旧任务）
     */
    fun cancelAll(triggers: List<Trigger>) {
        triggers.forEach { cancel(it) }
    }
}
