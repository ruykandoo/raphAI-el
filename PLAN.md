# raphAI-el On-Device — Implementation Plan

**Target Device:** Realme 16 Pro 5G (Snapdragon 7s Gen 2, Adreno 710, 8-12GB RAM, Android 14 / ColorOS 17)
**Models:** Nemotron 3 Nano 4B (ONNX) + Llama 3.2 3B (GGUF) — dual backend, runtime switchable
**Architecture:** Full on-device SIP + STT + LLM + TTS + Audio I/O

---

## Phase 0: Foundation (Week 1)

### 0.1 Project Structure
```
raphAI-el-mobile/
├── app/
│   ├── src/main/
│   │   ├── cpp/                    # JNI bridges
│   │   │   ├── llama_jni.cpp       # llama.cpp wrapper
│   │   │   ├── whisper_jni.cpp     # whisper.cpp wrapper
│   │   │   ├── piper_jni.cpp       # sherpa-onnx (Piper) wrapper
│   │   │   ├── pjsip_jni.cpp       # pjsip SIP + audio wrapper
│   │   │   └── audio_jni.cpp       # AudioRecord/Track + AEC
│   │   ├── java/com/raphael/ondevice/
│   │   │   ├── MainActivity.kt
│   │   │   ├── CallService.kt      # Foreground service for calls
│   │   │   ├── AiPipeline.kt       # STT→LLM→TTS orchestration
│   │   │   ├── ModelManager.kt     # Download/verify/switch models
│   │   │   ├── SipManager.kt       # pjsip lifecycle
│   │   │   ├── AudioManager.kt     # Audio routing, AEC
│   │   │   ├── DaemonRpcClient.kt  # WireGuard RPC to device daemon
│   │   │   └── FunctionRegistry.kt # Tool calling: calendar, SMS, WoL, unlock
│   │   └── assets/models/          # Bundled small models (optional)
│   ├── CMakeLists.txt
│   └── build.gradle.kts
├── native/                         # Git submodules or fetched sources
│   ├── llama.cpp/
│   ├── whisper.cpp/
│   ├── sherpa-onnx/
│   └── pjsip/
├── gradle/
├── settings.gradle.kts
└── build.gradle.kts
```

### 0.2 Build System
- **Gradle 8.5+**, **AGP 8.4+**, **Kotlin 1.9+**
- **CMake 3.22+**, **NDK r26+**
- **C++17** for all native code
- **Git submodules** for native libs (pinned commits)

### 0.3 Permissions (Android 14)
```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_PHONE_CALL" />
<uses-permission android:name="android.permission.READ_PHONE_STATE" />
<uses-permission android:name="android.permission.CALL_PHONE" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.SEND_SMS" />
<uses-permission android:name="android.permission.READ_CALENDAR" />
<uses-permission android:name="android.permission.WRITE_CALENDAR" />
```

---

## Phase 1: Native Library Integration (Week 1-2)

### 1.1 llama.cpp (GGUF) — Primary LLM Backend
- **Source:** `ggml-org/llama.cpp` (pinned to `b4401` or latest stable)
- **Build:** `ggml` + `llama` static libs → `libllama_jni.so`
- **JNI API:**
  ```cpp
  // Initialize with model path, n_ctx, n_gpu_layers
  jlong llamaInit(String modelPath, int nCtx, int nGpuLayers);
  // Tokenize
  jintArray llamaTokenize(jlong ctx, String text);
  // Generate (streaming callback)
  void llamaGenerate(jlong ctx, jintArray tokens, jfloat temp, jint maxTokens, GenerateCallback cb);
  // Free
  void llamaFree(jlong ctx);
  ```
- **GPU:** Vulkan compute shaders via `ggml-vulkan` (Adreno 710 supported)
- **Quantization:** Q4_K_M default (~2.1 GB for 3B)

### 1.2 whisper.cpp — STT Backend
- **Source:** Same repo (`ggml-org/whisper.cpp`)
- **Build:** `whisper` static lib → `libwhisper_jni.so`
- **Models:** `tiny.en` (39 MB), `base.en` (142 MB) — bundled or downloaded
- **JNI API:**
  ```cpp
  jlong whisperInit(String modelPath, int nThreads);
  String whisperTranscribe(jlong ctx, byte[] pcm16k, int len);
  void whisperFree(jlong ctx);
  ```
- **Audio:** 16 kHz mono PCM input (resample from 8 kHz mu-law)

### 1.3 sherpa-onnx — Piper TTS Backend
- **Source:** `k2-fsa/sherpa-onnx` (supports Piper ONNX models)
- **Build:** `sherpa-onnx` static lib → `libpiper_jni.so`
- **Models:** `en_US-lessac-medium.onnx` (~45 MB) + tokens.txt
- **JNI API:**
  ```cpp
  jlong piperInit(String modelPath, String tokensPath, float noiseScale);
  byte[] piperSynthesize(jlong ctx, String text); // Returns WAV PCM
  void piperFree(jlong ctx);
  ```
- **Output:** 22.05 kHz or 16 kHz mono PCM

### 1.4 pjsip — SIP Stack
- **Source:** `pjsip/pjproject` (v2.15+)
- **Build:** Static libs (`pjsua2`, `pjsip`, `pjmedia`, `pjnat`, `pjlib-util`, `pjlib`) → `libpjsip_jni.so`
- **JNI API:**
  ```cpp
  // Account registration
  void sipRegister(String server, int port, String user, String pass);
  // Call control
  void sipMakeCall(String uri);
  void sipAnswerCall(int callId);
  void sipHangupCall(int callId);
  // Audio media
  void sipSetAudioDevices(int captureId, int playbackId);
  byte[] sipReadAudio(int callId, int maxBytes);  // Pull from pjsip conference bridge
  void sipWriteAudio(int callId, byte[] pcm);     // Push to pjsip conference bridge
  // Callbacks (Java → Kotlin)
  onCallState(int callId, int state);      // EARLY, CONNECTED, DISCONNECTED
  onIncomingCall(int callId, String from);
  onAudioFrame(int callId, byte[] pcm);    // 8 kHz mu-law from remote
  ```

### 1.5 Audio Pipeline (Custom JNI)
- **AudioRecord** (16 kHz, 16-bit, mono) for mic input → STT
- **AudioTrack** (16 kHz/22.05 kHz, 16-bit, mono) for TTS output → speaker
- **WebRTC AEC** (Acoustic Echo Cancellation) — `webrtc-audio-processing` or `webrtc-android`
- **Resampling:** 8 kHz mu-law (SIP) ↔ 16 kHz PCM (STT/TTS) via `soxr` or `speexdsp`

---

## Phase 2: Kotlin Orchestration (Week 2-3)

### 2.1 ModelManager
- Download models from HTTPS (with resume, checksum verification)
- Store in `filesDir/models/`
- Support: `llama-3.2-3b-q4_k_m.gguf`, `nemotron-3-nano-4b.onnx`, `whisper-tiny.en.bin`, `piper-en_US-lessac-medium.onnx`
- Runtime model switching (unload old, load new)

### 2.2 AiPipeline (STT → LLM → TTS)
```kotlin
class AiPipeline(
    private val stt: SttEngine,
    private val llm: LlmEngine,
    private val tts: TtsEngine,
    private val functionRegistry: FunctionRegistry
) {
    suspend fun processVoiceInput(audio: ByteArray): VoiceResponse {
        val text = stt.transcribe(audio)
        val intent = llm.classifyIntent(text)
        val response = if (intent.needsTools) {
            llm.generateWithTools(text, functionRegistry)
        } else {
            llm.generate(text)
        }
        val audioOut = tts.synthesize(response)
        return VoiceResponse(response, audioOut)
    }
}
```

### 2.3 FunctionRegistry (Tool Calling)
| Function | Implementation |
|----------|----------------|
| `get_calendar_events` | CalendarHelper → CalendarContract |
| `send_sms` | SmsHelper → SmsManager |
| `wake_on_lan` | DaemonRpcClient → RPC "wol" |
| `unlock_screen` | DaemonRpcClient → RPC "unlock" |
| `get_system_stats` | DaemonRpcClient → RPC "stats" |
| `launch_app` | DaemonRpcClient → RPC "apps" |

- **Schema:** OpenAI-compatible function calling format
- **LLM Prompt:** Inject function definitions in system prompt

### 2.4 CallService (Foreground Service)
- `Service` with `FOREGROUND_SERVICE_MICROPHONE` + `FOREGROUND_SERVICE_PHONE_CALL`
- Manages: SIP registration, call state, audio routing, AI pipeline
- Notification: Ongoing call UI with hangup/mute/keypad
- Handles: Headset/Bluetooth routing, audio focus

### 2.5 SipManager
- pjsip account registration (UDP/TCP/TLS)
- Call state machine: IDLE → INCOMING/OUTGOING → CONNECTED → DISCONNECTED
- Audio conference bridge integration (pjsip `conf_connect`)

### 2.6 DaemonRpcClient
- HMAC-SHA256 signed HTTP/JSON over WireGuard
- Retry + exponential backoff
- Certificate pinning for daemon HTTPS

---

## Phase 3: UI & Polish (Week 3-4)

### 3.1 MainActivity
- SIP account setup (server, user, pass, transport)
- Model selection (Llama vs Nemotron) + download progress
- Daemon connection (WireGuard IP, shared secret)
- Permissions dashboard
- Call history + logs

### 3.2 Call UI
- Incoming call screen (full-screen intent)
- In-call screen: mute, speaker, keypad, hangup, transcript
- Real-time transcript display (STT partial results)

### 3.3 Settings
- Model management (delete, re-download, switch)
- Audio: gain, AEC strength, sample rate
- Network: STUN/TURN, WireGuard toggle
- Battery: CPU threads, GPU layers, wake lock policy

---

## Phase 4: Testing & Optimization (Week 4+)

### 4.1 On-Device Testing (Realme 16 Pro 5G)
- [ ] SIP register + incoming/outgoing call
- [ ] Audio loopback (mic → STT → LLM → TTS → speaker)
- [ ] Latency measurement: STT ~500ms, LLM ~1-2s, TTS ~300ms
- [ ] Battery drain: target <10%/hr active call
- [ ] Thermal: sustained 30-min call without throttling

### 4.2 Model Benchmarks
| Model | Load Time | Inference (tok/s) | RAM | Quality |
|-------|-----------|-------------------|-----|---------|
| Llama 3.2 3B Q4_K_M | ~3s | 18-22 | 2.3 GB | ★★★★☆ |
| Nemotron 3 Nano 4B ONNX | ~4s | 12-16 | 2.8 GB | ★★★★★ |

### 4.3 Fallback & Reliability
- [ ] Model load failure → graceful degrade
- [ ] SIP re-registration on network change
- [ ] Audio focus loss/gain (interruption handling)
- [ ] Crash recovery (Service restart + call restore)

---

## Dependencies & Tools Needed

| Tool | Version | Purpose |
|------|---------|---------|
| Android Studio | Koala / Ladybug | IDE, emulator, profiler |
| NDK | r26c | Native compilation |
| CMake | 3.22+ | Native build |
| Git | 2.40+ | Submodules |
| Python 3.11+ | Model conversion scripts |
| adb | Platform tools | Device debugging |
| WireGuard | Android app | VPN for daemon RPC |

---

## Git Strategy

```
raphAI-el/ (existing repo)
├── mobile-app/           # Old app (archive)
└── raphAI-el-mobile/     # NEW on-device app (this plan)
```

- New module `raphAI-el-mobile/` in same repo
- Or separate repo: `raphAI-el-android`
- **Decision needed:** Keep in monorepo or split?

---

## Open Questions for You

1. **Monorepo vs separate repo?** (Current: `mobile-app/` exists)
2. **Model hosting:** Where to host GGUF/ONNX files? (GitHub Releases, HF, self-hosted)
3. **Nemotron ONNX:** Do you have export pipeline, or use Llama 3.2 only initially?
4. **Daemon RPC:** Keep existing Python daemon, or rewrite in Rust/Go for Android compatibility?
5. **STUN/TURN:** Need TURN server for NAT traversal, or assume WireGuard mesh?

---

## Next Immediate Steps (When You Wake)

1. **Confirm repo structure** (monorepo vs split)
2. **Create `raphAI-el-mobile/` module** with Gradle + CMake
3. **Add git submodules** for llama.cpp, whisper.cpp, sherpa-onnx, pjsip
4. **Build `libllama_jni.so`** — verify on Realme 16 Pro 5G
5. **Wire JNI → Kotlin** — minimal "Hello LLM" test