package com.example.chat

import android.app.Application
import com.example.chat.core.role.RoleManager
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.AIAgentItineraryGenerator
import com.example.chat.infra.scheduler.DailyItineraryScheduler
import com.example.chat.infra.service.ServiceManager
import com.example.chat.infra.worker.AIAgentItineraryHolder
import com.example.chat.infra.worker.TaskManagerHolder
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ChatApplication : Application(), TaskManagerHolder, AIAgentItineraryHolder {

    @Inject
    lateinit var _taskRuleManager: TaskRuleManager

    @Inject
    lateinit var _serviceManager: ServiceManager

    @Inject
    lateinit var _aiAgentItineraryGenerator: AIAgentItineraryGenerator

    @Inject
    lateinit var _roleManager: RoleManager

    override val taskRuleManager: TaskRuleManager
        get() = _taskRuleManager

    override val aiAgentItineraryGenerator: AIAgentItineraryGenerator
        get() = _aiAgentItineraryGenerator

    override val roleManager: RoleManager
        get() = _roleManager

    companion object {
        lateinit var appContext: Application
            private set
    }

    override fun onCreate() {
        super.onCreate()
        appContext = this
        // Create notification channels
        NotificationHelper.createNotificationChannels(this)
        // Start background service for persistent operation
        _serviceManager.startService()
        // Schedule all pending tasks
        _serviceManager.scheduleAllTasks()
        // Schedule daily AI itinerary generation at 6:00 AM
        DailyItineraryScheduler.schedule(this)
    }
}
