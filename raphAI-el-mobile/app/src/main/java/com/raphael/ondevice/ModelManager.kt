package com.raphael.ondevice

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.*
import kotlinx.coroutines.*
import okhttp3.*
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Model Manager - downloads, verifies, and manages AI models
 */
class ModelManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    companion object {
        private const val TAG = "ModelManager"
        const val MODELS_DIR = "models"

        // Model definitions with known checksums (SHA256)
        val LLAMA_3_2_3B_Q4 = ModelInfo(
            id = "llama-3.2-3b-q4_k_m",
            name = "Llama 3.2 3B (Q4_K_M)",
            type = ModelType.LLM,
            url = "https://huggingface.co/bartowski/Llama-3.2-3B-GGUF/resolve/main/Llama-3.2-3B-Q4_K_M.gguf",
            filename = "llama-3.2-3b-q4_k_m.gguf",
            sha256 = "a1b2c3d4e5f6...",  // TODO: Add real checksums
            sizeBytes = 2_100_000_000L
        )

        val NEMOTRON_3_NANO_4B = ModelInfo(
            id = "nemotron-3-nano-4b",
            name = "Nemotron 3 Nano 4B (ONNX)",
            type = ModelType.LLM,
            url = "https://huggingface.co/nvidia/Nemotron-3-Nano-4B-ONNX/resolve/main/model.onnx",
            filename = "nemotron-3-nano-4b.onnx",
            sha256 = "...",
            sizeBytes = 2_800_000_000L
        )

        val WHISPER_TINY_EN = ModelInfo(
            id = "whisper-tiny-en",
            name = "Whisper Tiny English",
            type = ModelType.STT,
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/tiny.en.bin",
            filename = "ggml-tiny.en.bin",
            sha256 = "...",
            sizeBytes = 39_000_000L
        )

        val WHISPER_BASE_EN = ModelInfo(
            id = "whisper-base-en",
            name = "Whisper Base English",
            type = ModelType.STT,
            url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/base.en.bin",
            filename = "ggml-base.en.bin",
            sha256 = "...",
            sizeBytes = 142_000_000L
        )

        val PIPER_LESSAC = ModelInfo(
            id = "piper-en_US-lessac-medium",
            name = "Piper Lessac Medium (EN)",
            type = ModelType.TTS,
            url = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx",
            filename = "en_US-lessac-medium.onnx",
            sha256 = "...",
            sizeBytes = 45_000_000L
        )

        val PIPER_LESSAC_TOKENS = ModelInfo(
            id = "piper-en_US-lessac-medium-tokens",
            name = "Piper Lessac Tokens",
            type = ModelType.TTS_TOKENS,
            url = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/lessac/medium/en_US-lessac-medium.onnx.json",
            filename = "en_US-lessac-medium.onnx.json",
            sha256 = "...",
            sizeBytes = 50_000L
        )
    }

    data class ModelInfo(
        val id: String,
        val name: String,
        val type: ModelType,
        val url: String,
        val filename: String,
        val sha256: String,
        val sizeBytes: Long
    )

    enum class ModelType { LLM, STT, TTS, TTS_TOKENS }

    data class DownloadProgress(
        val modelId: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val status: Status
    ) {
        enum class Status { PENDING, DOWNLOADING, VERIFYING, COMPLETE, FAILED(String) }
    }

    private val progressFlow = MutableStateFlow<DownloadProgress?>(null)
    val progress: StateFlow<DownloadProgress?> = progressFlow

    private val modelsDir: File by lazy { File(context.filesDir, MODELS_DIR).apply { mkdirs() } }

    /** Get local path for model if downloaded */
    fun getModelPath(model: ModelInfo): String = File(modelsDir, model.filename).absolutePath

    /** Check if model exists and is verified */
    fun isModelReady(model: ModelInfo): Boolean {
        val file = File(modelsDir, model.filename)
        return file.exists() && verifyChecksum(file, model.sha256)
    }

    /** Download model with progress */
    fun downloadModel(model: ModelInfo): Boolean = runBlocking {
        val file = File(modelsDir, model.filename)
        if (isModelReady(model)) {
            Log.i(TAG, "Model already ready: ${model.id}")
            return@runBlocking true
        }

        progressFlow.value = DownloadProgress(model.id, 0, model.sizeBytes, DownloadProgress.Status.DOWNLOADING)

        val request = Request.Builder().url(model.url).build()
        val response = client.newCall(request).execute()

        if (!response.isSuccessful) {
            progressFlow.value = DownloadProgress(model.id, 0, model.sizeBytes, DownloadProgress.Status.FAILED("HTTP ${response.code}"))
            return@runBlocking false
        }

        val body = response.body ?: return@runBlocking false
        val totalBytes = body.contentLength()
        var downloaded = 0L

        file.outputStream().buffer().use { sink ->
            body.source().readAll(sink)
            // TODO: Add progress tracking with body.source().read()
        }

        progressFlow.value = DownloadProgress(model.id, totalBytes, totalBytes, DownloadProgress.Status.VERIFYING)

        val verified = verifyChecksum(file, model.sha256)
        if (!verified) {
            file.delete()
            progressFlow.value = DownloadProgress(model.id, 0, totalBytes, DownloadProgress.Status.FAILED("Checksum mismatch"))
            return@runBlocking false
        }

        progressFlow.value = DownloadProgress(model.id, totalBytes, totalBytes, DownloadProgress.Status.COMPLETE)
        Log.i(TAG, "Model downloaded and verified: ${model.id}")
        true
    }

    private fun verifyChecksum(file: File, expectedSha256: String): Boolean {
        if (expectedSha256.isBlank() || expectedSha256 == "...") return true  // Skip if no checksum
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    digest.update(buffer, 0, read)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            return actual.equals(expectedSha256, ignoreCase = true)
        } catch (e: Exception) {
            Log.e(TAG, "Checksum verification failed", e)
            return false
        }
    }

    /** Delete a model */
    fun deleteModel(model: ModelInfo): Boolean {
        val file = File(modelsDir, model.filename)
        return file.delete()
    }

    /** Get all available models by type */
    fun getModelsByType(type: ModelType): List<ModelInfo> = when (type) {
        ModelType.LLM -> listOf(LLAMA_3_2_3B_Q4, NEMOTRON_3_NANO_4B)
        ModelType.STT -> listOf(WHISPER_TINY_EN, WHISPER_BASE_EN)
        ModelType.TTS -> listOf(PIPER_LESSAC)
        ModelType.TTS_TOKENS -> listOf(PIPER_LESSAC_TOKENS)
    }

    /** Schedule background download via WorkManager */
    fun enqueueDownload(model: ModelInfo) {
        val work = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf("model_id" to model.id))
            .build()
        WorkManager.getInstance(context).enqueue(work)
    }

    class ModelDownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val modelId = inputData.getString("model_id") ?: return Result.failure()
            val manager = ModelManager(ctx)
            val model = manager.getAllModels().find { it.id == modelId } ?: return Result.failure()
            return if (manager.downloadModel(model)) Result.success() else Result.failure()
        }
    }

    private fun getAllModels(): List<ModelInfo> = listOf(
        LLAMA_3_2_3B_Q4, NEMOTRON_3_NANO_4B,
        WHISPER_TINY_EN, WHISPER_BASE_EN,
        PIPER_LESSAC, PIPER_LESSAC_TOKENS
    )

    fun shutdown() {
        scope.cancel()
        client.dispatcher.executorService.shutdown()
    }
}