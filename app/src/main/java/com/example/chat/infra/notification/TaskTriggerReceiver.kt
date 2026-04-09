package com.example.chat.infra.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.chat.infra.scheduler.TaskScheduler
import com.example.chat.infra.worker.TaskWorker

/**
 * Broadcast receiver for task trigger alarms.
 * Quickly delegates work to WorkManager to avoid blocking the main thread.
 */
class TaskTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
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
