package com.raphael.ondevice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*

/**
 * TTS Engine - wraps sherpa-onnx (Piper) JNI for local text-to-speech
 */
class TtsEngine(private val context: Context) {
    private var nativeHandle: Long = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG = "TtsEngine"
        const val DEFAULT_SAMPLE_RATE = 22050  // Piper default
        const val STREAM_CHUNK_MS = 100
    }

    data class Speaker(val id: Int, val name: String)

    suspend fun loadModel(
        modelPath: String,
        tokensPath: String,
        dataDir: String = "",
        noiseScale: Float = 0.667f,
        noiseScaleW: Float = 0.8f,
        lengthScale: Float = 1.0f
    ): Boolean = withContext(Dispatchers.IO) {
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
        }

        val modelFile = java.io.File(modelPath)
        val tokensFile = java.io.File(tokensPath)
        if (!modelFile.exists() || !tokensFile.exists()) {
            Log.e(TAG, "Model or tokens not found: $modelPath / $tokensPath")
            return@withContext false
        }

        nativeHandle = nativeInit(
            modelPath,
            tokensPath,
            dataDir,
            noiseScale,
            noiseScaleW,
            lengthScale
        )

        val success = nativeHandle != 0
        if (success) Log.i(TAG, "Piper model loaded: ${modelFile.name}") else Log.e(TAG, "Failed to load Piper")
        success
    }

    /** Synthesize text to PCM audio (blocking, returns full audio) */
    suspend fun synthesize(text: String, sampleRate: Int = DEFAULT_SAMPLE_RATE): ShortArray? = withContext(Dispatchers.IO) {
        if (nativeHandle == 0 || text.isBlank()) return null
        val byteArray = nativeSynthesize(nativeHandle, text, sampleRate)
        if (byteArray == null) return null
        // Convert byte[] (int16 LE) to ShortArray
        ShortArray(byteArray.size / 2) { i ->
            (byteArray[i * 2 + 1] shl 8) or (byteArray[i * 2].toUShort())
        }
    }

    /** Stream synthesis - returns chunks as they're generated */
    suspend fun synthesizeStreaming(
        text: String,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        chunkMs: Int = STREAM_CHUNK_MS,
        onChunk: (ShortArray) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (nativeHandle == 0 || text.isBlank()) return@withContext Unit

        val chunkSize = sampleRate * chunkMs / 1000
        val chunks = nativeSynthesizeStreaming(nativeHandle, text, sampleRate, chunkSize)
        if (chunks == null) return@withContext Unit

        for (byteArray in chunks) {
            val shortArray = ShortArray(byteArray.size / 2) { i ->
                (byteArray[i * 2 + 1] shl 8) or (byteArray[i * 2].toUShort())
            }
            onChunk(shortArray)
        }
    }

    suspend fun getSpeakers(): List<Speaker> = withContext(Dispatchers.IO) {
        if (nativeHandle == 0) return@withContext emptyList()
        val names = nativeGetSpeakers(nativeHandle)
        if (names == null) return@withContext emptyList()
        names.mapIndexed { i, name -> Speaker(i, name) }
    }

    fun setSpeaker(speakerId: Int) {
        if (nativeHandle != 0) nativeSetSpeaker(nativeHandle, speakerId)
    }

    fun unload() {
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
        }
    }

    external fun nativeInit(
        modelPath: String,
        tokensPath: String,
        dataDir: String,
        noiseScale: Float,
        noiseScaleW: Float,
        lengthScale: Float
    ): Long

    external fun nativeSynthesize(handle: Long, text: String, sampleRate: Int): ByteArray?
    external fun nativeSynthesizeStreaming(
        handle: Long,
        text: String,
        sampleRate: Int,
        chunkSize: Int
    ): Array<ByteArray>?
    external fun nativeGetSpeakers(handle: Long): Array<String>?
    external fun nativeSetSpeaker(handle: Long, speakerId: Int)
    external fun nativeFree(handle: Long)

    companion object {
        init {
            System.loadLibrary("piper_jni")
        }
    }
}