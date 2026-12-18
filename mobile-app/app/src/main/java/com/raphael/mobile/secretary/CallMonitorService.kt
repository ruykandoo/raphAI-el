package com.raphael.mobile.secretary

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.IBinder
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * CallMonitorService runs as a foreground service only while Busy Mode is active.
 * It listens for incoming calls. If a call rings and ends without being answered,
 * it sends an auto-reply SMS with your busy reason + end time.
 */
class CallMonitorService : Service() {

    companion object {
        const val ACTION_START_MONITORING = "com.raphael.mobile.secretary.action.START"
        const val ACTION_STOP_MONITORING = "com.raphael.mobile.secretary.action.STOP"
    }

    private lateinit var telephonyManager: TelephonyManager
    private lateinit var phoneStateListener: PhoneStateListener
    private var lastRingingNumber: String? = null
    private var wasRinging = false

    private val notificationId = 1001
    private val channelId = "raphael_call_monitor"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_START_MONITORING -> startMonitoring()
            ACTION_STOP_MONITORING -> stopMonitoring()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startMonitoring() {
        telephonyManager = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager

        phoneStateListener = object : PhoneStateListener() {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                super.onCallStateChanged(state, phoneNumber)
                when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> {
                        lastRingingNumber = phoneNumber
                        wasRinging = true
                    }
                    TelephonyManager.CALL_STATE_OFFHOOK -> {
                        // Call was answered — cancel any pending missed-call SMS
                        wasRinging = false
                        lastRingingNumber = null
                    }
                    TelephonyManager.CALL_STATE_IDLE -> {
                        if (wasRinging && lastRingingNumber != null) {
                            // Call ended without being answered -> missed call
                            sendBusySms(lastRingingNumber!!)
                        }
                        wasRinging = false
                        lastRingingNumber = null
                    }
                }
            }
        }

        telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE)

        createNotificationChannelIfNeeded()
        startForeground(notificationId, buildForegroundNotification())
        Toast.makeText(this, "Call monitoring active (busy mode)", Toast.LENGTH_SHORT).show()
    }

    private fun stopMonitoring() {
        try {
            telephonyManager.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE)
        } catch (e: Exception) {
            // ignore
        }
        stopForeground(true)
        stopSelf()
    }

    private fun sendBusySms(phoneNumber: String) {
        val prefs: SharedPreferences = getSharedPreferences("secretary_prefs", Context.MODE_PRIVATE)
        val reason = prefs.getString("busyReason", "Busy")
        val endTime = prefs.getString("busyEndTime", "later")

        val message = "I'm in a $reason until $endTime. I can't take calls right now. " +
            "Please call me back after $endTime or leave a message. - raphAI-el"

        SmsHelper.sendSms(phoneNumber, message) { success ->
            if (success) {
                Toast.makeText(this, "Auto-reply SMS sent to $phoneNumber", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Failed to send auto-reply SMS", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildForegroundNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("raphAI-el Secretary")
            .setContentText("Busy mode active — monitoring calls")
            .setSmallIcon(android.R.drawable.ic_notification_overlay)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannelIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return

        val channel = android.app.NotificationChannel(
            channelId,
            "Call Monitor",
            android.app.NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows that busy mode call monitoring is active"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.createNotificationChannel(channel)
    }
}
