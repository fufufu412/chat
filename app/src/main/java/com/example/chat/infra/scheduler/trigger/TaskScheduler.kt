package com.example.chat.infra.scheduler.trigger

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.chat.infra.notification.TaskTriggerReceiver
import com.example.chat.infra.storage.TaskRuleEntity
import com.example.chat.infra.storage.TriggerType
import com.google.gson.Gson
import java.util.Calendar

/**
 * Task scheduler for managing alarm-based task triggers
 */
class TaskScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val gson = Gson()

    companion object {
        const val EXTRA_RULE_ID = "rule_id"
        const val EXTRA_TRIGGER_TIME = "trigger_time"
    }

    /**
     * Schedule a one-time trigger for a rule at the specified time
     * 优先使用 setAlarmClock 确保精确触发，无权限时回退到 setExactAndAllowWhileIdle
     */
    fun scheduleOneTime(rule: TaskRuleEntity, triggerTime: Long) {
        val intent = Intent(context, TaskTriggerReceiver::class.java).apply {
            putExtra(EXTRA_RULE_ID, rule.id)
            putExtra(EXTRA_TRIGGER_TIME, triggerTime)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            rule.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Android 12+ 需要检查精确闹钟权限
        val canUseExactAlarm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }

        if (canUseExactAlarm) {
            // 使用 AlarmManager.AlarmClockInfo 实现精确闹钟
            // 这会在状态栏显示闹钟图标，并且系统会优先处理，不受省电模式影响
            val alarmInfo = AlarmManager.AlarmClockInfo(
                triggerTime,
                pendingIntent  // 点击闹钟通知时触发
            )
            alarmManager.setAlarmClock(alarmInfo, pendingIntent)
        } else {
            // 无精确闹钟权限，回退到 setExactAndAllowWhileIdle
            // 仍然比普通闹钟精确，但可能受 Doze 模式影响
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerTime,
                pendingIntent
            )
        }
    }

    /**
     * Cancel a scheduled trigger for a rule
     */
    fun cancelSchedule(ruleId: String) {
        val intent = Intent(context, TaskTriggerReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            ruleId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }

    /**
     * Calculate the next trigger time based on trigger type and config
     */
    fun calculateNextTriggerTime(rule: TaskRuleEntity): Long? {
        return when (rule.triggerType) {
            TriggerType.INTERVAL.name -> calculateIntervalNextTime(rule)
            TriggerType.SPECIFIC_TIME.name -> calculateSpecificTimeNextTime(rule)
            TriggerType.CRON.name -> calculateCronNextTime(rule)
            else -> null
        }
    }

    private fun calculateIntervalNextTime(rule: TaskRuleEntity): Long? {
        return try {
            val config = gson.fromJson(rule.triggerConfig, Map::class.java)
            val intervalMinutes = (config["intervalMinutes"] as? Number)?.toInt() ?: return null
            val lastTriggered = rule.lastTriggeredAt ?: System.currentTimeMillis()
            lastTriggered + (intervalMinutes * 60 * 1000L)
        } catch (e: Exception) {
            null
        }
    }

    private fun calculateSpecificTimeNextTime(rule: TaskRuleEntity): Long? {
        return try {
            val config = gson.fromJson(rule.triggerConfig, Map::class.java)
            @Suppress("UNCHECKED_CAST")
            val times = config["times"] as? List<*> ?: return null

            val now = Calendar.getInstance()
            val todayTimes = times.mapNotNull { timeStr ->
                parseTime(timeStr as? String, now)
            }.sortedWith(compareBy({ it.first }, { it.second }))

            // Find next time today
            for (time in todayTimes) {
                val trigger = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, time.first)
                    set(Calendar.MINUTE, time.second)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (trigger.after(now)) {
                    return trigger.timeInMillis
                }
            }

            // If no time today, schedule for first time tomorrow
            if (todayTimes.isNotEmpty()) {
                val firstTime = todayTimes.first()
                val tomorrow = Calendar.getInstance().apply {
                    add(Calendar.DAY_OF_YEAR, 1)
                    set(Calendar.HOUR_OF_DAY, firstTime.first)
                    set(Calendar.MINUTE, firstTime.second)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                return tomorrow.timeInMillis
            }

            null
        } catch (e: Exception) {
            null
        }
    }

    private fun parseTime(timeStr: String?, baseCalendar: Calendar): Pair<Int, Int>? {
        if (timeStr == null) return null
        val parts = timeStr.split(":")
        if (parts.size != 2) return null
        return try {
            Pair(parts[0].toInt(), parts[1].toInt())
        } catch (e: NumberFormatException) {
            null
        }
    }

    private fun calculateCronNextTime(rule: TaskRuleEntity): Long? {
        // Simplified cron implementation - for production, consider using a proper cron library
        // For now, we treat cron as daily at the specified hour:minute
        return try {
            val config = gson.fromJson(rule.triggerConfig, Map::class.java)
            val expression = config["expression"] as? String ?: return null

            // Parse simple cron: "MM HH * * *" (minute hour day month weekday)
            val parts = expression.trim().split(" ")
            if (parts.size < 5) return null

            val minute = parts[0].toIntOrNull() ?: return null
            val hour = parts[1].toIntOrNull() ?: return null

            val now = Calendar.getInstance()
            val trigger = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }

            if (trigger.before(now)) {
                trigger.add(Calendar.DAY_OF_YEAR, 1)
            }

            trigger.timeInMillis
        } catch (e: Exception) {
            null
        }
    }
}
