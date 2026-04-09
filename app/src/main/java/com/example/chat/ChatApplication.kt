package com.example.chat

import android.app.Application
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.worker.TaskManagerHolder
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ChatApplication : Application(), TaskManagerHolder {

    @Inject
    lateinit var _taskRuleManager: TaskRuleManager

    override val taskRuleManager: TaskRuleManager
        get() = _taskRuleManager

    companion object {
        lateinit var appContext: Application
            private set
    }

    override fun onCreate() {
        super.onCreate()
        appContext = this
        // Create notification channels
        NotificationHelper.createNotificationChannels(this)
    }
}
