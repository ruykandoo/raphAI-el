package com.raphael.ondevice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.telecom.CallAudioState
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.*

/**
 * CallService - Foreground service for active SIP calls
 * Handles audio focus, call UI notification, and call lifecycle
 */
class CallService : LifecycleService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var notificationManager: NotificationManager? = null
    private var currentCallId = -1
    private var callState = SipManager.CallState.NULL

    companion object {
        const val CHANNEL_ID = "call_channel"
        const val NOTIFICATION_ID = 1
        const val ACTION_HANGUP = "com.raphael.ondevice.ACTION_HANGUP"
        const val ACTION_MUTE = "com.raphael.ondevice.ACTION_MUTE"
        const val ACTION_KEYPAD = "com.raphael.ondevice.ACTION_KEYPAD"
        private const val TAG = "CallService"
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_HANGUP -> hangupCall()
            ACTION_MUTE -> toggleMute()
            ACTION_KEYPAD -> showKeypad()
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Call",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Ongoing voice call"
                setSound(null, null)
                enableVibration(false)
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    /** Start foreground service for a call */
    fun startCall(callId: Int, remoteUri: String, isIncoming: Boolean) {
        currentCallId = callId
        callState = if (isIncoming) SipManager.CallState.INCOMING else SipManager.CallState.CALLING

        // Request audio focus
        requestAudioFocus()

        // Show notification
        showCallNotification(remoteUri, isIncoming)

        // Start foreground
        val notification = buildCallNotification(remoteUri, isIncoming)
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
    }

    /** Update call state */
    fun updateCallState(state: SipManager.CallState, remoteUri: String) {
        callState = state
        showCallNotification(remoteUri, false)
    }

    /** End call and stop service */
    fun endCall() {
        abandonAudioFocus()
        stopForeground(true)
        stopSelf()
    }

    private fun hangupCall() {
        // Signal to MainActivity/AiPipeline to hangup
        // This would be via shared ViewModel or event bus
        endCall()
    }

    private fun toggleMute() {
        // TODO: Implement mute
    }

    private fun showKeypad() {
        // TODO: Show keypad overlay
    }

    private fun requestAudioFocus() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setFlags(AudioAttributes.FLAG_AUDIBILITY_ENFORCED)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener { focusChange ->
                    // Handle focus loss/gain
                }
                .build()
            audioManager?.requestAudioFocus(audioFocusRequest!!)
        } else {
            audioManager?.requestAudioFocus(
                null,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }

        // Set mode for voice call
        audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        } else {
            audioManager?.abandonAudioFocus(null)
        }
        audioManager?.mode = AudioManager.MODE_NORMAL
    }

    private fun showCallNotification(remoteUri: String, isIncoming: Boolean) {
        val notification = buildCallNotification(remoteUri, isIncoming)
        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    private fun buildCallNotification(remoteUri: String, isIncoming: Boolean): Notification {
        val hangupIntent = Intent(this, CallService::class.java).apply {
            action = ACTION_HANGUP
        }
        val hangupPending = PendingIntent.getService(
            this, 0, hangupIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val muteIntent = Intent(this, CallService::class.java).apply {
            action = ACTION_MUTE
        }
        val mutePending = PendingIntent.getService(
            this, 1, muteIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val keypadIntent = Intent(this, CallService::class.java).apply {
            action = ACTION_KEYPAD
        }
        val keypadPending = PendingIntent.getService(
            this, 2, keypadIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Main activity intent for tapping notification
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val mainPending = PendingIntent.getActivity(
            this, 0, mainIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phone)
            .setContentTitle(if (isIncoming) "Incoming: $remoteUri" else "Calling: $remoteUri")
            .setContentText(callState.name)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(mainPending)
            .addAction(R.drawable.ic_mute, "Mute", mutePending)
            .addAction(R.drawable.ic_keypad, "Keypad", keypadPending)
            .addAction(R.drawable.ic_hangup, "Hangup", hangupPending)
            .setFullScreenIntent(mainPending, true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        abandonAudioFocus()
        scope.cancel()
    }
}