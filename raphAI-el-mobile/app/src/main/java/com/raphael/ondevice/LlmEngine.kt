package com.raphael.ondevice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import java.io.File

/**
 * LLM Engine - wraps llama.cpp JNI for GGUF models (Llama 3.2, Nemotron, etc.)
 */
class LlmEngine(private val context: Context) {
    private var nativeHandle: Long = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentModel: String = ""
    private var isGenerating = false

    companion object {
        private const val TAG = "LlmEngine"
        // Model config defaults
        const val DEFAULT_N_CTX = 4096
        const val DEFAULT_N_GPU_LAYERS = 32  // Vulkan layers for Adreno 710
        const val DEFAULT_N_THREADS = 4
        const val DEFAULT_TEMPERATURE = 0.7f
        const val DEFAULT_MAX_TOKENS = 512
    }

    // Token callback interface
    interface TokenCallback {
        fun onToken(token: String, isLast: Boolean)
    }

    /** Load a GGUF model */
    suspend fun loadModel(modelPath: String): Boolean = withContext(Dispatchers.IO) {
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
        }

        val file = File(modelPath)
        if (!file.exists()) {
            Log.e(TAG, "Model not found: $modelPath")
            return@withContext false
        }

        nativeHandle = nativeInit(
            modelPath,
            DEFAULT_N_CTX,
            DEFAULT_N_GPU_LAYERS,
            DEFAULT_N_THREADS
        )

        val success = nativeHandle != 0
        if (success) {
            currentModel = modelPath
            Log.i(TAG, "Model loaded: ${file.name} (handle=$nativeHandle)")
            val info = nativeGetModelInfo(nativeHandle)
            Log.d(TAG, "Model info: $info")
        } else {
            Log.e(TAG, "Failed to load model: $modelPath")
        }
        success
    }

    /** Generate tokens from prompt (streaming via callback) */
    fun generate(prompt: String, callback: TokenCallback) {
        if (nativeHandle == 0) {
            callback.onToken("[Error: No model loaded]", true)
            return
        }
        if (isGenerating) {
            callback.onToken("[Error: Already generating]", true)
            return
        }

        isGenerating = true
        scope.launch {
            try {
                val tokens = nativeTokenize(nativeHandle, prompt)
                if (tokens.isEmpty()) {
                    callback.onToken("[Error: Tokenization failed]", true)
                    return@launch
                }

                nativeGenerate(
                    nativeHandle,
                    tokens,
                    DEFAULT_TEMPERATURE,
                    DEFAULT_MAX_TOKENS,
                    object : TokenCallback {
                        override fun onToken(token: String, isLast: Boolean) {
                            // Ensure callback on main thread for UI updates
                            withContext(Dispatchers.Main) {
                                callback.onToken(token, isLast)
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Generation error", e)
                withContext(Dispatchers.Main) {
                    callback.onToken("[Error: ${e.message}]", true)
                }
            } finally {
                isGenerating = false
            }
        }
    }

    /** Cancel ongoing generation */
    fun cancel() {
        if (isGenerating && nativeHandle != 0) {
            nativeCancel(nativeHandle)
        }
    }

    /** Simple intent classification (for routing) */
    suspend fun classifyIntent(text: String): Intent = withContext(Dispatchers.IO) {
        // Fast keyword-based classification (no LLM needed for obvious cases)
        val lower = text.lowercase()
        return@withContext when {
            lower.contains("urgent") || lower.contains("emergency") || lower.contains("help") -> Intent.URGENT
            lower.contains("sell") || lower.contains("spam") || lower.contains("insurance") -> Intent.SPAM
            lower.contains("report") || lower.contains("status") || lower.contains("deadline") -> Intent.REPORT
            lower.contains("pin") || lower.contains("password") || lower.contains("unlock") -> Intent.AUTH
            lower.contains("hello") || lower.contains("hi ") || lower.contains("hey") -> Intent.GREETING
            else -> Intent.GENERAL
        }
    }

    /** Generate with function calling support */
    suspend fun generateWithTools(
        prompt: String,
        functions: List<FunctionDef>,
        callback: TokenCallback
    ) {
        // Build system prompt with function definitions
        val functionPrompt = buildFunctionPrompt(functions)
        val fullPrompt = """$functionPrompt

User: $prompt
Assistant:""".trimIndent()

        generate(fullPrompt, callback)
    }

    private fun buildFunctionPrompt(functions: List<FunctionDef>): String {
        val sb = StringBuilder("You are JARVIS, a local voice assistant. Available functions:\n")
        for (fn in functions) {
            sb.append("• ${fn.name}: ${fn.description}\n")
            sb.append("  Parameters: ${fn.parameters}\n")
        }
        sb.append("To call a function, respond with: FUNCTION_CALL: {\"name\": \"...\", \"args\": {...}}\n")
        return sb.toString()
    }

    fun unload() {
        cancel()
        if (nativeHandle != 0) {
            nativeFree(nativeHandle)
            nativeHandle = 0
            currentModel = ""
        }
    }

    // Native declarations
    external fun nativeInit(modelPath: String, nCtx: Int, nGpuLayers: Int, nThreads: Int): Long
    external fun nativeTokenize(handle: Long, text: String): IntArray
    external fun nativeGenerate(
        handle: Long,
        tokens: IntArray,
        temperature: Float,
        maxTokens: Int,
        callback: TokenCallback
    )
    external fun nativeCancel(handle: Long)
    external fun nativeFree(handle: Long)
    external fun nativeGetModelInfo(handle: Long): String

    companion object {
        init {
            System.loadLibrary("llama_jni")
        }
    }

    data class Intent(val type: Type) {
        enum class Type { URGENT, SPAM, REPORT, AUTH, GREETING, GENERAL }
    }

    data class FunctionDef(
        val name: String,
        val description: String,
        val parameters: String  // JSON schema
    )
}