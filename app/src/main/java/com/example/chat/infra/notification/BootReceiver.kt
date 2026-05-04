package com.example.chat.infra.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.chat.infra.service.ChatBackgroundService
import com.example.chat.infra.service.ServiceManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Broadcast receiver for handling device boot completed.
 * Restarts the background service and reschedules all tasks after device reboot.
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
    }

    @Inject
    lateinit var serviceManager: ServiceManager

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.d(TAG, "Boot completed, starting background service")

            // Start the background service
            ChatBackgroundService.start(context)

            // Reschedule all tasks (this needs to be done after Hilt injection is ready)
            // For simplicity, we use a direct approach here
            try {
                serviceManager.scheduleAllTasks()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to schedule tasks on boot: ${e.message}")
            }
        }
    }
}
