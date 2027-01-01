package com.raphael.ondevice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*

/**
 * STT Engine - wraps whisper.cpp JNI for local speech-to-text
 */
class SttEngine(private val context: Context) {
    private var nativeHandle: Long = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG = "SttEngine"
        const val SAMPLE_RATE = 16000
        const val FRAME_MS = 200  // Process every 200ms
    }

    suspend fun loadModel(modelPath: String): Boolean = withContext(Dispatchers.IO) {
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
        }

        val file = java.io.File(modelPath)
        if (!file.exists()) {
            Log.e(TAG, "Model not found: $modelPath")
            return@withContext false
        }

        // Use 4 threads for STT (balance speed/battery)
        nativeHandle = nativeInit(modelPath, 4)
        val success = nativeHandle != 0
        if (success) Log.i(TAG, "Whisper model loaded: ${file.name}") else Log.e(TAG, "Failed to load Whisper")
        success
    }

    /** Transcribe 16kHz PCM audio (short array) */
    suspend fun transcribe(pcm16k: ShortArray): String = withContext(Dispatchers.IO) {
        if (nativeHandle == 0) return ""
        nativeTranscribe(nativeHandle, pcm16k, pcm16k.size)
    }

    /** Transcribe 8kHz mu-law audio directly from SIP (byte array) */
    suspend fun transcribeMuLaw(mulaw8k: ByteArray): String = withContext(Dispatchers.IO) {
        if (nativeHandle == 0) return ""
        nativeTranscribeMuLaw(nativeHandle, mulaw8k, mulaw8k.size)
    }

    fun setLanguage(lang: String) {
        if (nativeHandle != 0) nativeSetLanguage(nativeHandle, lang)
    }

    fun unload() {
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
        }
    }

    external fun nativeInit(modelPath: String, nThreads: Int): Long
    external fun nativeTranscribe(handle: Long, pcm16k: ShortArray, length: Int): String
    external fun nativeTranscribeMuLaw(handle: Long, mulaw8k: ByteArray, length: Int): String
    external fun nativeSetLanguage(handle: Long, lang: String)
    external fun nativeFree(handle: Long)

    companion object {
        init {
            System.loadLibrary("whisper_jni")
        }
    }
}