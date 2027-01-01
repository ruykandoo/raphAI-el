package com.raphael.ondevice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AI Pipeline - orchestrates STT -> LLM -> TTS for voice conversations
 */
class AiPipeline(
    private val context: Context,
    private val stt: SttEngine,
    private val llm: LlmEngine,
    private val tts: TtsEngine,
    private val audio: AudioManager,
    private val sip: SipManager,
    private val functions: FunctionRegistry,
    private val daemonRpc: DaemonRpcClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCall = AtomicBoolean(false)
    private var currentCallId = -1
    private val audioBuffer = mutableListOf<Short>()

    // State exposed to UI
    val state = MutableStateFlow<PipelineState>(PipelineState.Idle)
    val transcript = MutableStateFlow<String>("")
    val partialTranscript = MutableStateFlow<String>("")

    enum class PipelineState {
        Idle, Listening, Processing, Speaking, Error(String)
    }

    /** Start handling a SIP call */
    fun startCall(callId: Int) {
        if (activeCall.getAndSet(true)) return
        currentCallId = callId
        state.value = PipelineState.Listening
        Log.i("AiPipeline", "Starting call $callId")

        scope.launch {
            // 1. Start audio capture
            val captureChannel = audio.startCapture()

            // 2. Start playback
            audio.startPlayback()

            // 3. Process audio loop
            processAudioLoop(captureChannel)
        }
    }

    /** Stop handling the call */
    fun stopCall() {
        if (!activeCall.getAndSet(false)) return
        Log.i("AiPipeline", "Stopping call $currentCallId")

        audio.stopCapture()
        audio.stopPlayback()
        audioBuffer.clear()
        state.value = PipelineState.Idle
        currentCallId = -1
    }

    private suspend fun processAudioLoop(captureChannel: ReceiveChannel<ShortArray>) {
        var silenceFrames = 0
        val silenceThreshold = 500  // RMS threshold
        val maxSilenceFrames = 30  // ~600ms at 20ms frames

        for (frame in captureChannel) {
            if (!activeCall.get()) break

            // Accumulate audio
            audioBuffer.addAll(frame.asIterable())

            // Voice activity detection (simple RMS)
            val rms = calculateRms(frame)
            if (rms < silenceThreshold) {
                silenceFrames++
            } else {
                silenceFrames = 0
            }

            // Process when we have enough audio and silence detected
            if (audioBuffer.size >= 16000 && silenceFrames >= maxSilenceFrames) {  // ~1 second
                val utterance = audioBuffer.toShortArray()
                audioBuffer.clear()
                silenceFrames = 0

                scope.launch { processUtterance(utterance) }
            }
        }
    }

    private fun calculateRms(frame: ShortArray): Int {
        var sum = 0L
        for (s in frame) sum += (s * s.toLong())
        return Math.sqrt(sum / frame.size).toInt()
    }

    private suspend fun processUtterance(audio: ShortArray) {
        state.value = PipelineState.Processing

        // 1. STT
        val text = stt.transcribe(audio)
        if (text.isBlank()) {
            state.value = PipelineState.Listening
            return
        }

        Log.i("AiPipeline", "STT: $text")
        partialTranscript.value = ""
        transcript.value = text

        // 2. Intent classification
        val intent = llm.classifyIntent(text)

        // 3. Generate response (with tools if needed)
        state.value = PipelineState.Speaking
        val response = StringBuilder()

        llm.generateWithTools(
            text,
            functions.getAvailableFunctions(),
            object : LlmEngine.TokenCallback {
                override fun onToken(token: String, isLast: Boolean) {
                    response.append(token)
                    partialTranscript.value = response.toString()
                    if (isLast) {
                        speakResponse(response.toString())
                    }
                }
            }
        )
    }

    private suspend fun speakResponse(text: String) {
        Log.i("AiPipeline", "TTS: $text")
        transcript.value = text

        // Stream TTS to playback
        tts.synthesizeStreaming(text) { chunk ->
            // Feed to AEC reference
            audio.feedReference(chunk)

            // Convert to 8kHz mu-law for SIP
            val sipPcm = audio.resample16kTo8k(chunk)
            val mulaw = audio.pcmToMuLaw(sipPcm)

            // Send to SIP call
            if (currentCallId >= 0) {
                sip.writeAudio(currentCallId, sipPcm)
            }

            // Play locally
            audio.writePlayback(chunk)
        }

        state.value = PipelineState.Listening
    }

    /** Inject SIP audio (from remote caller) into pipeline */
    fun injectSipAudio(mulaw: ByteArray) {
        // Convert to 16kHz PCM for STT
        val pcm8k = audio.muLawToPcm(mulaw)
        val pcm16k = audio.resample8kTo16k(pcm8k)

        // Feed to AEC reference (remote voice cancels our mic pickup)
        audio.feedReference(pcm16k)

        // Accumulate for STT
        audioBuffer.addAll(pcm16k.asIterable())
    }

    fun shutdown() {
        stopCall()
        scope.cancel()
    }

    companion object {
        private const val TAG = "AiPipeline"
    }
}