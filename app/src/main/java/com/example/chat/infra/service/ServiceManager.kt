package com.example.chat.infra.service

import android.content.Context
import android.util.Log
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.scheduler.trigger.TaskScheduler
import com.example.chat.infra.service.fitness.FitnessNotificationService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manager for ChatBackgroundService lifecycle.
 * Handles starting, stopping, and ensuring the service keeps running.
 */
@Singleton
class ServiceManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val taskRuleManager: TaskRuleManager
) {
    companion object {
        private const val TAG = "ServiceManager"
    }

    /**
     * Start the background service
     */
    fun startService() {
        Log.d(TAG, "Starting background service")
        ChatBackgroundService.start(context)
    }

    /**
     * Stop the background service
     */
    fun stopService() {
        Log.d(TAG, "Stopping background service")
        ChatBackgroundService.stop(context)
    }

    /**
     * Schedule all enabled task rules
     * Uses coroutine scope internally to avoid blocking the main thread
     */
    fun scheduleAllTasks() {
        // Launch coroutine to avoid blocking main thread
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val scheduler = TaskScheduler(context)

                // Get enabled rules using coroutine
                val rules = taskRuleManager.getEnabledRulesOnce()
                rules.forEach { rule ->
                    val nextTriggerTime = scheduler.calculateNextTriggerTime(rule)
                    if (nextTriggerTime != null && nextTriggerTime > System.currentTimeMillis()) {
                        scheduler.scheduleOneTime(rule, nextTriggerTime)
                        Log.d(TAG, "Scheduled task ${rule.id} for ${nextTriggerTime}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule tasks: ${e.message}")
            }
        }
    }

    /**
     * Handle boot completed - reschedule all tasks
     */
    fun onBootCompleted() {
        Log.d(TAG, "Boot completed, rescheduling tasks")
        scheduleAllTasks()
        // Optionally start the background service as well
        startService()
    }

    /**
     * Start the fitness notification service
     */
    fun startFitnessService() {
        Log.d(TAG, "Starting fitness notification service")
        FitnessNotificationService.start(context)
    }

    /**
     * Stop the fitness notification service
     */
    fun stopFitnessService() {
        Log.d(TAG, "Stopping fitness notification service")
        FitnessNotificationService.stop(context)
    }

    /**
     * Update fitness notification data
     */
    fun updateFitnessNotification() {
        FitnessNotificationService.updateNotification(context)
    }
}
