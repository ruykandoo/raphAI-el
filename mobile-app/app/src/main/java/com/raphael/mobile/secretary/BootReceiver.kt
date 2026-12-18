package com.raphael.mobile.secretary

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * BootReceiver re-schedules the ReminderWorker after the device reboots
 * so 15-minute calendar reminders continue to work.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            val reminderRequest = PeriodicWorkRequest.Builder(
                ReminderWorker::class.java,
                15, TimeUnit.MINUTES
            ).build()

            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    "calendarReminder",
                    ExistingPeriodicWorkPolicy.REPLACE,
                    reminderRequest
                )
        }
    }
}
