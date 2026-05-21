package com.example.chat.infra.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.chat.infra.scheduler.executor.ItineraryTaskExecutor
import com.example.chat.infra.scheduler.trigger.TaskScheduler
import com.example.chat.infra.scheduler.trigger.TimeTriggerHandler
import com.example.chat.infra.worker.TaskWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Broadcast receiver for task trigger alarms.
 * Quickly delegates work to WorkManager to avoid blocking the main thread.
 */
class TaskTriggerReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface TaskTriggerReceiverEntryPoint {
        fun itineraryTaskExecutor(): ItineraryTaskExecutor
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Check if this is an itinerary trigger
        val isItinerary = intent.getBooleanExtra(TimeTriggerHandler.EXTRA_IS_ITINERARY, false)

        if (isItinerary) {
            handleItineraryTrigger(context, intent)
        } else {
            handleRegularTrigger(context, intent)
        }
    }

    private fun handleItineraryTrigger(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra(TimeTriggerHandler.EXTRA_TASK_ID)
        val itineraryDate = intent.getStringExtra(TimeTriggerHandler.EXTRA_ITINERARY_DATE)
        var roleId = intent.getStringExtra(TimeTriggerHandler.EXTRA_ROLE_ID)

        if (taskId == null || itineraryDate == null) {
            android.util.Log.e("TaskTriggerReceiver", "Missing taskId or itineraryDate for itinerary trigger")
            return
        }

        // 兼容处理：如果 roleId 为空，尝试从 taskId 推断（旧的触发器可能没有 roleId）
        // 但由于无法准确推断，这里记录警告并继续执行（ItineraryTaskExecutor 会尝试查找）
        if (roleId.isNullOrBlank()) {
            android.util.Log.w("TaskTriggerReceiver", "roleId is empty for taskId=$taskId, this may be an old trigger. ItineraryTaskExecutor will try to find the itinerary.")
            roleId = null
        }

        android.util.Log.d("TaskTriggerReceiver", "Handling itinerary trigger: taskId=$taskId, date=$itineraryDate, roleId=$roleId")

        // Get ItineraryTaskExecutor via EntryPoint
        val entryPoint = EntryPointAccessors.fromApplication(
            context.applicationContext,
            TaskTriggerReceiverEntryPoint::class.java
        )
        val executor = entryPoint.itineraryTaskExecutor()

        // Execute the itinerary task directly (pass roleId for proper lookup)
        executor.execute(context, taskId, itineraryDate, roleId)
    }

    private fun handleRegularTrigger(context: Context, intent: Intent) {
        val ruleId = intent.getStringExtra(TaskScheduler.EXTRA_RULE_ID) ?: return
        val triggerTime = intent.getLongExtra(TaskScheduler.EXTRA_TRIGGER_TIME, System.currentTimeMillis())

        // Enqueue work to be done by TaskWorker
        val workRequest = OneTimeWorkRequestBuilder<TaskWorker>()
            .setInputData(
                workDataOf(
                    TaskWorker.EXTRA_RULE_ID to ruleId,
                    TaskWorker.EXTRA_TRIGGER_TIME to triggerTime
                )
            )
            .addTag("task_trigger_$ruleId")
            .build()

        WorkManager.getInstance(context).enqueue(workRequest)
    }
}
