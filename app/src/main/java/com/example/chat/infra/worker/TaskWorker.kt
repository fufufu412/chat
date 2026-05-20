package com.example.chat.infra.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.chat.core.task.TaskResult
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.scheduler.trigger.TaskScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Worker for executing scheduled tasks.
 * Runs in a separate process to avoid blocking the main thread.
 */
class TaskWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "TaskWorker"
        const val EXTRA_RULE_ID = "rule_id"
        const val EXTRA_TRIGGER_TIME = "trigger_time"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ruleId = inputData.getString(EXTRA_RULE_ID) ?: return@withContext Result.failure()
        val triggerTime = inputData.getLong(EXTRA_TRIGGER_TIME, System.currentTimeMillis())

        try {
            Log.d(TAG, "Starting task execution for rule: $ruleId")

            // Get TaskRuleManager from application context (Hilt injection)
            val taskManager = (applicationContext as TaskManagerHolder).taskRuleManager

            // Get the rule
            val rule = taskManager.getRuleById(ruleId) ?: run {
                Log.e(TAG, "Rule not found: $ruleId")
                return@withContext Result.failure()
            }

            // Check if rule is still enabled
            if (!rule.isEnabled) {
                Log.d(TAG, "Rule $ruleId is disabled, skipping")
                return@withContext Result.success()
            }

            Log.d(TAG, "Executing task: ${rule.name} (${rule.actionType})")

            // Execute the task
            val result = taskManager.executeTask(rule)

            when (result) {
                is TaskResult.Success -> {
                    Log.d(TAG, "Task $ruleId succeeded, result length: ${result.message.length}")

                    // 更新触发时间记录
                    taskManager.updateTriggerTimes(ruleId, triggerTime, rule.nextTriggerAt)

                    // 仅对循环任务计算并调度下一次触发
                    if (rule.isRecurring) {
                        val scheduler = TaskScheduler(applicationContext)
                        val nextTriggerTime = scheduler.calculateNextTriggerTime(rule)
                        if (nextTriggerTime != null && nextTriggerTime > System.currentTimeMillis()) {
                            taskManager.updateTriggerTimes(ruleId, triggerTime, nextTriggerTime)
                            scheduler.scheduleOneTime(rule, nextTriggerTime)
                            Log.d(TAG, "Scheduled next trigger for recurring task at: $nextTriggerTime")
                        }
                    } else {
                        // 非循环任务：标记为已执行，并自动禁用
                        taskManager.updateTriggerTimes(ruleId, triggerTime, null)
                        taskManager.setRuleEnabled(ruleId, false)
                        Log.d(TAG, "One-time task completed, disabled rule")
                    }

                    Result.success()
                }
                is TaskResult.Failure -> {
                    Log.e(TAG, "Task $ruleId failed: ${result.error}")
                    // Record failure and potentially retry
                    taskManager.recordFailure(ruleId, result.error)

                    // Retry up to 3 times
                    if (runAttemptCount < 3) {
                        Result.retry()
                    } else {
                        // Max retries reached
                        if (rule.isRecurring) {
                            val scheduler = TaskScheduler(applicationContext)
                            val nextTriggerTime = scheduler.calculateNextTriggerTime(rule)
                            taskManager.updateTriggerTimes(ruleId, triggerTime, nextTriggerTime)
                            if (nextTriggerTime != null && nextTriggerTime > System.currentTimeMillis()) {
                                scheduler.scheduleOneTime(rule, nextTriggerTime)
                            }
                        } else {
                            // 非循环任务：标记为已结束，并自动禁用
                            taskManager.updateTriggerTimes(ruleId, triggerTime, null)
                            taskManager.setRuleEnabled(ruleId, false)
                            Log.d(TAG, "One-time task failed after max retries, disabled rule")
                        }
                        Result.failure()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Task $ruleId exception: ${e.message}", e)
            Result.retry()
        }
    }
}

/**
 * Interface to hold TaskRuleManager reference for Worker
 */
interface TaskManagerHolder {
    val taskRuleManager: TaskRuleManager
}
