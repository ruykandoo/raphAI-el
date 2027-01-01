package com.raphael.ondevice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Audio Manager - handles mic capture, speaker playback, AEC, resampling
 * Uses both JNI (AAudio low-latency) and Android AudioRecord/Track (fallback)
 */
class AudioManager(private val context: Context) {
    private var captureHandle: Long = 0
    private var playbackHandle: Long = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val captureChannel = Channel<ShortArray>(100)
    private var useJni = true  // Try JNI AAudio first, fallback to AudioRecord

    companion object {
        private const val TAG = "AudioManager"
        const val CAPTURE_SAMPLE_RATE = 16000
        const val PLAYBACK_SAMPLE_RATE = 16000
        const val FRAME_MS = 20
        const val FRAME_SIZE = CAPTURE_SAMPLE_RATE * FRAME_MS / 1000  // 320 samples
        const val SIP_SAMPLE_RATE = 8000
        const val SIP_FRAME_SIZE = SIP_SAMPLE_RATE * FRAME_MS / 1000  // 160 samples
    }

    // Start microphone capture -> STT
    fun startCapture(): ReceiveChannel<ShortArray> {
        if (captureHandle != 0) return captureChannel

        scope.launch {
            if (useJni) {
                startCaptureJni()
            } else {
                startCaptureAudioRecord()
            }
        }
        return captureChannel
    }

    private fun startCaptureJni() = withContext(Dispatchers.IO) {
        captureHandle = nativeStartCapture(
            object : CaptureCallback {
                override fun onAudioCaptured(pcm: FloatArray, length: Int) {
                    // Convert float to short and send to channel
                    val shorts = ShortArray(length)
                    for (i in 0 until length) {
                        shorts[i] = (pcm[i] * 32767f).coerceIn(-32768f, 32767f).toShort()
                    }
                    scope.launch { captureChannel.send(shorts) }
                }
            },
            CAPTURE_SAMPLE_RATE,
            FRAME_SIZE
        )
        if (captureHandle == 0) {
            Log.w(TAG, "JNI capture failed, falling back to AudioRecord")
            useJni = false
            startCaptureAudioRecord()
        }
    }

    private fun startCaptureAudioRecord() = withContext(Dispatchers.IO) {
        val minBuffer = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuffer.coerceAtLeast(FRAME_SIZE * 4)
        )

        record.startRecording()
        val buffer = ShortArray(FRAME_SIZE)

        while (!scope.isCancelled) {
            val read = record.read(buffer, 0, FRAME_SIZE)
            if (read == FRAME_SIZE) {
                scope.launch { captureChannel.send(buffer.copyOf()) }
            } else if (read < 0) {
                Log.e(TAG, "AudioRecord read error: $read")
            }
        }
        record.stop()
        record.release()
    }

    fun stopCapture() {
        if (captureHandle != 0) {
            nativeStopCapture(captureHandle)
            captureHandle = 0
        }
        captureChannel.close()
    }

    // Start speaker playback <- TTS
    fun startPlayback() {
        if (playbackHandle != 0) return

        scope.launch {
            if (useJni) {
                playbackHandle = nativeStartPlayback(PLAYBACK_SAMPLE_RATE, FRAME_SIZE)
                if (playbackHandle == 0) {
                    Log.w(TAG, "JNI playback failed")
                    // TODO: AudioTrack fallback
                }
            }
        }
    }

    fun writePlayback(pcm: ShortArray) {
        if (playbackHandle != 0) {
            val floats = FloatArray(pcm.size) { pcm[it] / 32768f }
            nativeWritePlayback(playbackHandle, floats, floats.size)
        }
    }

    fun stopPlayback() {
        if (playbackHandle != 0) {
            nativeStopPlayback(playbackHandle)
            playbackHandle = 0
        }
    }

    // Feed reference (playback) for AEC
    fun feedReference(pcm: ShortArray) {
        if (captureHandle != 0) {
            val floats = FloatArray(pcm.size) { pcm[it] / 32768f }
            nativeFeedReference(captureHandle, floats, floats.size)
        }
    }

    // Resampling utilities
    fun resample16kTo8k(pcm16k: ShortArray): ShortArray = nativeResample16kTo8k(pcm16k, pcm16k.size)
    fun resample8kTo16k(pcm8k: ShortArray): ShortArray = nativeResample8kTo16k(pcm8k, pcm8k.size)

    // Mu-law conversion for SIP
    fun pcmToMuLaw(pcm: ShortArray): ByteArray = nativePcmToMuLaw(pcm)
    fun muLawToPcm(mulaw: ByteArray): ShortArray = nativeMuLawToPcm(mulaw)

    fun shutdown() {
        stopCapture()
        stopPlayback()
        scope.cancel()
    }

    // Native declarations
    external fun nativeStartCapture(
        callback: CaptureCallback,
        sampleRate: Int,
        framesPerBuffer: Int
    ): Long

    external fun nativeStopCapture(handle: Long)

    external fun nativeStartPlayback(sampleRate: Int, framesPerBuffer: Int): Long

    external fun nativeWritePlayback(handle: Long, pcm: FloatArray, length: Int)

    external fun nativeStopPlayback(handle: Long)

    external fun nativeFeedReference(handle: Long, reference: FloatArray, length: Int)

    external fun nativeResample16kTo8k(pcm16k: ShortArray, length: Int): ShortArray
    external fun nativeResample8kTo16k(pcm8k: ShortArray, length: Int): ShortArray
    external fun nativePcmToMuLaw(pcm: ShortArray): ByteArray
    external fun nativeMuLawToPcm(mulaw: ByteArray): ShortArray

    interface CaptureCallback {
        fun onAudioCaptured(pcm: FloatArray, length: Int)
    }

    companion object {
        init {
            System.loadLibrary("audio_jni")
        }
    }
}