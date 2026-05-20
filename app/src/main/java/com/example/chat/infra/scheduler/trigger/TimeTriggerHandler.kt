package com.example.chat.infra.scheduler.trigger

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.chat.infra.notification.TaskTriggerReceiver
import com.example.chat.infra.scheduler.model.Trigger
import com.example.chat.infra.scheduler.model.TriggerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 时间触发处理器
 * 复用现有的 AlarmManager 实现
 */
@Singleton
class TimeTriggerHandler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val tag = "TimeTriggerHandler"
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    companion object {
        const val EXTRA_TRIGGER_ID = "trigger_id"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_ITINERARY_DATE = "itinerary_date"
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_IS_ITINERARY = "is_itinerary"
    }

    /**
     * 调度行程触发器（替代 TaskRuleEntity 方式）
     * @param trigger 触发器
     * @param itineraryDate 行程日期 (yyyy-MM-dd)
     * @param roleId 角色ID（用于区分AI行程和用户行程）
     */
    fun scheduleItinerary(trigger: Trigger, itineraryDate: String, roleId: String) {
        val config = trigger.config as? TriggerConfig.TimeConfig
            ?: throw IllegalArgumentException("Expected TimeConfig for TIME trigger")

        Log.d(tag, "Scheduling itinerary trigger: id=${trigger.id}, datetime=${config.datetime}, date=$itineraryDate, roleId=$roleId")

        val intent = Intent(context, TaskTriggerReceiver::class.java).apply {
            putExtra(EXTRA_TRIGGER_ID, trigger.id)
            putExtra(EXTRA_TASK_ID, trigger.taskId)
            putExtra(EXTRA_ITINERARY_DATE, itineraryDate)
            putExtra(EXTRA_ROLE_ID, roleId)
            putExtra(EXTRA_IS_ITINERARY, true)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            trigger.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    config.datetime,
                    pendingIntent
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    config.datetime,
                    pendingIntent
                )
            }
        } else {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                config.datetime,
                pendingIntent
            )
        }

        Log.d(tag, "Itinerary trigger scheduled successfully")
    }

    /**
     * 调度时间触发器
     */
    fun schedule(trigger: Trigger) {
        val config = trigger.config as? TriggerConfig.TimeConfig
            ?: throw IllegalArgumentException("Expected TimeConfig for TIME trigger")

        Log.d(tag, "Scheduling time trigger: id=${trigger.id}, datetime=${config.datetime}")

        val intent = Intent(context, TaskTriggerReceiver::class.java).apply {
            putExtra(EXTRA_TRIGGER_ID, trigger.id)
            putExtra(EXTRA_TASK_ID, trigger.taskId)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            trigger.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    config.datetime,
                    pendingIntent
                )
            } else {
                // Fallback to inexact alarm
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    config.datetime,
                    pendingIntent
                )
            }
        } else {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                config.datetime,
                pendingIntent
            )
        }

        Log.d(tag, "Time trigger scheduled successfully")
    }

    /**
     * 取消时间触发器
     */
    fun cancel(triggerId: String) {
        Log.d(tag, "Cancelling time trigger: id=$triggerId")

        val intent = Intent(context, TaskTriggerReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            triggerId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        alarmManager.cancel(pendingIntent)
    }
}
