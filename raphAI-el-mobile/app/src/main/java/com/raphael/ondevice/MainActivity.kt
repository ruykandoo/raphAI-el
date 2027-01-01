package com.raphael.ondevice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Main Activity - SIP setup, model management, daemon config, call UI
 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    // Services
    private lateinit var sipManager: SipManager
    private lateinit var modelManager: ModelManager
    private lateinit var daemonRpc: DaemonRpcClient
    private lateinit var audioManager: AudioManager
    private lateinit var aiPipeline: AiPipeline

    private val permissions = arrayOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.MODIFY_AUDIO_SETTINGS,
        Manifest.permission.FOREGROUND_SERVICE,
        Manifest.permission.FOREGROUND_SERVICE_MICROPHONE,
        Manifest.permission.FOREGROUND_SERVICE_PHONE_CALL,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
        Manifest.permission.ACCESS_NETWORK_STATE,
        Manifest.permission.ACCESS_WIFI_STATE
    )

    companion object {
        private const val RC_PERMISSIONS = 1001
        private const val TAG = "MainActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initServices()
        checkPermissionsAndSetup()
        setupUI()
        observeState()
    }

    private fun initServices() {
        sipManager = SipManager(this)
        modelManager = ModelManager(this)
        daemonRpc = DaemonRpcClient()
        audioManager = AudioManager(this)

        // FunctionRegistry needs daemonRpc
        val functions = FunctionRegistry(this, daemonRpc)

        // AiPipeline needs all engines
        val stt = SttEngine(this)
        val llm = LlmEngine(this)
        val tts = TtsEngine(this)
        aiPipeline = AiPipeline(this, stt, llm, tts, audioManager, sipManager, functions, daemonRpc)

        // SIP callbacks
        sipManager.callback = object : SipManager.Callback {
            override fun onCallState(callId: Int, state: SipManager.CallState, remoteUri: String) {
                runOnUiThread { updateCallUI(callId, state, remoteUri) }
            }

            override fun onIncomingCall(callId: Int, remoteUri: String) {
                runOnUiThread { showIncomingCall(callId, remoteUri) }
            }

            override fun onAudioFrame(callId: Int, pcm: ByteArray) {
                // Inject SIP audio into AI pipeline
                aiPipeline.injectSipAudio(pcm)
            }

            override fun onRegState(active: Boolean, code: Int, reason: String) {
                runOnUiThread { updateRegStatus(active, code, reason) }
            }
        }
    }

    private fun checkPermissionsAndSetup() {
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), RC_PERMISSIONS)
        } else {
            initializeApp()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_PERMISSIONS) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                initializeApp()
            } else {
                Toast.makeText(this, "Permissions required for full functionality", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun initializeApp() {
        lifecycleScope.launch {
            // Initialize SIP
            sipManager.initialize()

            // Load default models (async)
            loadDefaultModels()

            // Check daemon connectivity
            checkDaemon()

            // Schedule model update checks
            scheduleModelUpdates()
        }
    }

    private fun loadDefaultModels() {
        lifecycleScope.launch {
            // Load Whisper Tiny for STT (small, fast)
            if (modelManager.isModelReady(ModelManager.WHISPER_TINY_EN)) {
                SttEngine(this@MainActivity).loadModel(modelManager.getModelPath(ModelManager.WHISPER_TINY_EN))
            }

            // Load Llama 3.2 3B for LLM
            if (modelManager.isModelReady(ModelManager.LLAMA_3_2_3B_Q4)) {
                LlmEngine(this@MainActivity).loadModel(modelManager.getModelPath(ModelManager.LLAMA_3_2_3B_Q4))
            }

            // Load Piper for TTS
            if (modelManager.isModelReady(ModelManager.PIPER_LESSAC) &&
                modelManager.isModelReady(ModelManager.PIPER_LESSAC_TOKENS)) {
                TtsEngine(this@MainActivity).loadModel(
                    modelManager.getModelPath(ModelManager.PIPER_LESSAC),
                    modelManager.getModelPath(ModelManager.PIPER_LESSAC_TOKENS)
                )
            }
        }
    }

    private fun checkDaemon() {
        lifecycleScope.launch {
            val healthy = daemonRpc.healthCheck()
            runOnUiThread {
                binding.daemonStatus.text = if (healthy) "Daemon: Connected" else "Daemon: Disconnected"
                binding.daemonStatus.setTextColor(if (healthy) 0xFF4CAF50.toInt() else 0xFFF44336.toInt())
            }
        }
    }

    private fun scheduleModelUpdates() {
        // Check for model updates weekly
        val work = PeriodicWorkRequest.Builder(ModelManager.ModelDownloadWorker::class.java, 7, TimeUnit.DAYS)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "model_update_check",
            ExistingPeriodicWorkPolicy.REPLACE,
            work
        )
    }

    private fun setupUI() {
        // SIP config
        binding.btnSipRegister.setOnClickListener {
            val server = binding.etSipServer.text.toString()
            val user = binding.etSipUser.text.toString()
            val pass = binding.etSipPass.text.toString()
            val port = binding.etSipPort.text.toString().toIntOrNull() ?: 5060

            if (server.isNotBlank() && user.isNotBlank() && pass.isNotBlank()) {
                lifecycleScope.launch {
                    sipManager.register(server, port, user, pass)
                }
            } else {
                Toast.makeText(this, "Fill all SIP fields", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnMakeCall.setOnClickListener {
            val uri = binding.etCallUri.text.toString()
            if (uri.isNotBlank()) {
                lifecycleScope.launch {
                    val callId = sipManager.makeCall(uri)
                    if (callId > 0) {
                        aiPipeline.startCall(callId)
                    }
                }
            }
        }

        binding.btnHangup.setOnClickListener {
            aiPipeline.stopCall()
            sipManager.hangupCall(aiPipeline.currentCallId)
        }

        binding.btnTestDaemon.setOnClickListener {
            lifecycleScope.launch {
                val result = daemonRpc.healthCheck()
                Toast.makeText(this, if (result) "Daemon OK" else "Daemon unreachable", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTestWol.setOnClickListener {
            lifecycleScope.launch {
                val result = daemonRpc.wol()
                Toast.makeText(this, result.result ?: result.error ?: "Done", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTestUnlock.setOnClickListener {
            lifecycleScope.launch {
                val result = daemonRpc.unlock()
                Toast.makeText(this, result.result ?: result.error ?: "Done", Toast.LENGTH_SHORT).show()
            }
        }

        // Model management
        binding.btnDownloadModels.setOnClickListener {
            showModelDownloadDialog()
        }
    }

    private fun showModelDownloadDialog() {
        val models = modelManager.getModelsByType(ModelManager.ModelType.LLM) +
                modelManager.getModelsByType(ModelManager.ModelType.STT) +
                modelManager.getModelsByType(ModelManager.ModelType.TTS)

        val items = models.map { "${it.name} (${formatBytes(it.sizeBytes)})" }.toTypedArray()
        val checked = models.map { modelManager.isModelReady(it) }.toBooleanArray()

        AlertDialog.Builder(this)
            .setTitle("Download Models")
            .setMultiChoiceItems(items, checked) { _, which, isChecked ->
                val model = models[which]
                if (isChecked) {
                    modelManager.enqueueDownload(model)
                } else {
                    modelManager.deleteModel(model)
                }
            }
            .setPositiveButton("OK", null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            aiPipeline.state.collect { state ->
                runOnUiThread { updatePipelineState(state) }
            }
        }

        lifecycleScope.launch {
            aiPipeline.transcript.collect { text ->
                runOnUiThread { binding.tvTranscript.text = text }
            }
        }

        lifecycleScope.launch {
            aiPipeline.partialTranscript.collect { text ->
                runOnUiThread { binding.tvPartial.text = text }
            }
        }
    }

    private fun updatePipelineState(state: AiPipeline.PipelineState) {
        when (state) {
            is AiPipeline.PipelineState.Idle -> {
                binding.tvState.text = "Idle"
                binding.pbListening.visibility = android.view.View.GONE
            }
            is AiPipeline.PipelineState.Listening -> {
                binding.tvState.text = "Listening..."
                binding.pbListening.visibility = android.view.View.VISIBLE
            }
            is AiPipeline.PipelineState.Processing -> {
                binding.tvState.text = "Thinking..."
                binding.pbListening.visibility = android.view.View.VISIBLE
            }
            is AiPipeline.PipelineState.Speaking -> {
                binding.tvState.text = "Speaking..."
                binding.pbListening.visibility = android.view.View.VISIBLE
            }
            is AiPipeline.PipelineState.Error -> {
                binding.tvState.text = "Error: ${state.error}"
                binding.pbListening.visibility = android.view.View.GONE
            }
        }
    }

    private fun updateCallUI(callId: Int, state: SipManager.CallState, remoteUri: String) {
        binding.tvCallState.text = "Call: ${state.name} ($remoteUri)"
        binding.btnHangup.isEnabled = state == SipManager.CallState.CONFIRMED || state == SipManager.CallState.EARLY
    }

    private fun showIncomingCall(callId: Int, remoteUri: String) {
        AlertDialog.Builder(this)
            .setTitle("Incoming Call")
            .setMessage("From: $remoteUri")
            .setPositiveButton("Answer") { _, _ ->
                lifecycleScope.launch {
                    sipManager.answerCall(callId)
                    aiPipeline.startCall(callId)
                }
            }
            .setNegativeButton("Decline") { _, _ ->
                sipManager.hangupCall(callId)
            }
            .setCancelable(false)
            .show()
    }

    private fun updateRegStatus(active: Boolean, code: Int, reason: String) {
        binding.tvRegStatus.text = if (active) "Registered ✓" else "Not registered ($code: $reason)"
        binding.tvRegStatus.setTextColor(if (active) 0xFF4CAF50.toInt() else 0xFFF44336.toInt())
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
            bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
            else -> "%.1f KB".format(bytes / 1000.0)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        aiPipeline.shutdown()
        sipManager.shutdown()
        modelManager.shutdown()
        daemonRpc.shutdown()
        audioManager.shutdown()
    }
}