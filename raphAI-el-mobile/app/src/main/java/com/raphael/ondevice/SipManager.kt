package com.raphael.ondevice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*

/**
 * SIP Manager - wraps pjsip JNI for SIP signaling and call control
 */
class SipManager(private val context: Context) {
    private val listener = SipListener()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var initialized = false

    companion object {
        private const val TAG = "SipManager"
        const val DEFAULT_PORT = 5060
    }

    // Call state enum matching pjsip
    enum class CallState(val code: Int) {
        NULL(0), CALLING(1), INCOMING(2), EARLY(3), CONNECTING(4),
        CONFIRMED(5), DISCONNECTED(6), END(7)
    }

    interface Callback {
        fun onCallState(callId: Int, state: CallState, remoteUri: String)
        fun onIncomingCall(callId: Int, remoteUri: String)
        fun onAudioFrame(callId: Int, pcm: ByteArray)  // 8kHz mu-law
        fun onRegState(active: Boolean, code: Int, reason: String)
    }

    private inner class SipListener {
        @Suppress("UNUSED_PARAMETER")
        fun onCallState(callId: Int, stateCode: Int, remoteUri: String) {
            val state = CallState.values().find { it.code == stateCode } ?: CallState.NULL
            scope.launch { callback?.onCallState(callId, state, remoteUri) }
        }

        @Suppress("UNUSED_PARAMETER")
        fun onIncomingCall(callId: Int, remoteUri: String) {
            scope.launch { callback?.onIncomingCall(callId, remoteUri) }
        }

        @Suppress("UNUSED_PARAMETER")
        fun onAudioFrame(callId: Int, pcm: ByteArray) {
            scope.launch { callback?.onAudioFrame(callId, pcm) }
        }

        @Suppress("UNUSED_PARAMETER")
        fun onRegState(active: Boolean, code: Int, reason: String) {
            scope.launch { callback?.onRegState(active, code, reason) }
        }
    }

    var callback: Callback? = null

    suspend fun initialize(): Boolean = withContext(Dispatchers.IO) {
        if (initialized) return@withContext true
        nativeInit(listener)
        initialized = true
        Log.i(TAG, "PJSIP initialized")
        true
    }

    suspend fun register(
        server: String,
        port: Int = DEFAULT_PORT,
        user: String,
        password: String,
        transport: String = "udp"
    ): Boolean = withContext(Dispatchers.IO) {
        if (!initialized) return@withContext false
        nativeRegister(server, port, user, password, transport)
        true
    }

    /** Make outbound call, returns callId */
    suspend fun makeCall(uri: String): Int = withContext(Dispatchers.IO) {
        if (!initialized) return@withContext -1
        nativeMakeCall(uri)
    }

    suspend fun answerCall(callId: Int) = withContext(Dispatchers.IO) {
        nativeAnswerCall(callId)
    }

    suspend fun hangupCall(callId: Int) = withContext(Dispatchers.IO) {
        nativeHangupCall(callId)
    }

    /** Write 16kHz PCM to call (will be resampled to 8kHz mu-law internally) */
    suspend fun writeAudio(callId: Int, pcm16k: ShortArray) = withContext(Dispatchers.IO) {
        // Convert to bytes for JNI
        val bytes = ByteArray(pcm16k.size * 2)
        for (i in pcm16k.indices) {
            bytes[i * 2] = (pcm16k[i] and 0xFF).toByte()
            bytes[i * 2 + 1] = (pcm16k[i] shr 8).toByte()
        }
        nativeWriteAudio(callId, bytes)
    }

    /** Read 8kHz mu-law from call */
    suspend fun readAudio(callId: Int, maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
        nativeReadAudio(callId, maxBytes)
    }

    fun setAudioDevices(captureId: Int, playbackId: Int) {
        nativeSetAudioDevices(captureId, playbackId)
    }

    fun shutdown() {
        if (initialized) {
            nativeShutdown()
            initialized = false
            scope.cancel()
        }
    }

    external fun nativeInit(listener: SipListener)
    external fun nativeRegister(server: String, port: Int, user: String, pass: String, transport: String)
    external fun nativeMakeCall(uri: String): Int
    external fun nativeAnswerCall(callId: Int)
    external fun nativeHangupCall(callId: Int)
    external fun nativeWriteAudio(callId: Int, pcm: ByteArray)
    external fun nativeReadAudio(callId: Int, maxBytes: Int): ByteArray?
    external fun nativeSetAudioDevices(captureId: Int, playbackId: Int)
    external fun nativeShutdown()

    companion object {
        init {
            System.loadLibrary("pjsip_jni")
        }
    }
}