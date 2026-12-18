package com.raphael.mobile.secretary

import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * ReminderWorker runs every 15 minutes via WorkManager.
 * It queries CalendarContract for events starting in the next 15-20 minutes
 * and shows a local notification so you are reminded even if the app is closed.
 */
class ReminderWorker(context: Context, workerParams: WorkerParameters) : Worker(context, workerParams) {

    override fun doWork(): Result {
        val events = CalendarHelper.getUpcomingEvents(applicationContext, 20)
        val now = System.currentTimeMillis()

        for (event in events) {
            val start = event["begin"] as? Long ?: continue
            val title = event["title"] as? String ?: "Event"
            val minutesUntil = (start - now) / (60 * 1000)

            // Notify if event starts within next 15-20 min window
            if (minutesUntil >= 14 && minutesUntil <= 20) {
                showReminderNotification(applicationContext, title, minutesUntil.toInt())
            }
        }

        return Result.success()
    }

    private fun showReminderNotification(context: Context, title: String, minutesUntil: Int) {
        val channelId = "raphael_reminders"
        val notificationManager = NotificationManagerCompat.from(context)

        // Create notification channel (Android 8+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = android.app.NotificationChannel(
                channelId,
                "raphAI-el Reminders",
                android.app.NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "15-minute-before calendar reminders"
                enableLights(true)
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("raphAI-el Reminder")
            .setContentText("$title starts in $minutesUntil minutes")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(java.lang.Math.abs(channelId.hashCode()), notification)
    }
}
