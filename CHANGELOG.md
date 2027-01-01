# CHANGELOG — raphAI-el Project Log

> Maintained for context persistence across sessions. Update on every change.

---

## 2025-01-01 — Session 1: Project Audit & License Update

### Context
User asked for full project status report. Discovered raphAI-el v0.2 — self-hosted voice assistant replacing Twilio/Deepgram/ElevenLabs/GPT-4o/Tailscale with local FOSS stack.

### Project State (Pre-Changes)
- **Architecture**: SIP → Asterisk (ARI) → FastAPI (WebSocket) → STT (Faster-Whisper) → LLM (Ollama/Llama 3.2) → TTS (Piper) → WebSocket → Asterisk
- **Device Daemon**: WoL, screen unlock, system stats via HMAC-signed RPC over WireGuard
- **Mobile App**: Calendar reminders, busy-mode auto-SMS, call monitoring, calendar view (Kotlin/Gradle)
- **Docker Compose**: 6 services (PostgreSQL+pgvector, Redis, Ollama, Piper, Asterisk, FastAPI)
- **Tests**: 6 passing (health, 4 workflow intents, cache fallback)
- **Critical Gap**: No RTP→WebSocket media bridge — audio doesn't flow from Asterisk to FastAPI

### Changes Made
1. **LICENSE** → Replaced standard MIT with **MIT + No_Claude Addendum**
   - Blocks use for training Anthropic/Claude models
   - Preserves all MIT permissions otherwise
2. **README.md** → Updated license badge (`MIT+No_Claude`) and description
3. **Git commit** `d5eac32`: "license: MIT + No_Claude addendum; update README badge"
4. **Git push** → `https://github.com/ruykandoo/raphAI-el` (main branch)

### Files Modified
- `LICENSE` (new content)
- `README.md` (badge + license section)

### Next Steps Identified
- [ ] Implement RTP→WebSocket media bridge (blocking voice calls)
- [ ] Create `.env.example` (referenced in docs but missing)
- [ ] Bundle/auto-download Piper voice model
- [ ] Move hardcoded PIN (1234) to env var + hash storage
- [ ] Add systemd service for FastAPI app
- [ ] Add TLS termination for production
- [ ] CI/CD pipeline

---

## 2025-01-02 — Session 2: On-Device Android App Implementation

### Context
User requested moving the entire AI pipeline (STT→LLM→TTS) from server to Android device (Realme 16 Pro 5G, Snapdragon 7s Gen 2, 8-12GB RAM, Android 14/ColorOS 17). Dual model support: Llama 3.2 3B (GGUF) + Nemotron 3 Nano 4B (ONNX). Complete rewrite of mobile app.

### Changes Made
1. **Created `raphAI-el-mobile/` module** — New on-device Android app with:
   - Native JNI wrappers for llama.cpp, whisper.cpp, sherpa-onnx (Piper), pjsip, audio (AAudio + AEC + resampling)
   - Kotlin engines: `LlmEngine`, `SttEngine`, `TtsEngine`, `SipManager`, `AudioManager`
   - `AiPipeline` orchestrating STT→LLM→TTS with function calling
   - `ModelManager` for downloading/verifying models (WorkManager)
   - `DaemonRpcClient` for HMAC-signed RPC to device daemon over WireGuard
   - `FunctionRegistry` exposing calendar, SMS, WoL, unlock, stats as LLM tools
   - `MainActivity` with SIP config, call controls, model management, daemon testing
   - `CallService` foreground service for call audio focus + notification
   - `BootReceiver` for auto-start

2. **Native Libraries (CMake + NDK)**:
   - `llama_jni.cpp` — llama.cpp GGUF inference with Vulkan GPU layers, streaming token callback
   - `whisper_jni.cpp` — whisper.cpp STT with mu-law 8kHz → 16kHz PCM conversion
   - `piper_jni.cpp` — sherpa-onnx Piper TTS with streaming synthesis
   - `pjsip_jni.cpp` — pjsip SIP stack with call callbacks, audio media bridge
   - `audio_jni.cpp` — AAudio capture/playback, WebRTC/Speex AEC, 8kHz↔16kHz resample, mu-law codec

3. **Build Configuration**:
   - Gradle 8.5, AGP 8.4, Kotlin 1.9, NDK r26, CMake 3.22
   - arm64-v8a only (Realme 16 Pro 5G target)
   - Large heap enabled for model loading
   - WorkManager for background model downloads

4. **Updated `CHANGELOG.md`** with this session entry

### Files Created
- `raphAI-el-mobile/` (entire module structure)
  - `app/src/main/cpp/` — 5 JNI wrappers + CMakeLists.txt
  - `app/src/main/java/com/raphael/ondevice/` — 10 Kotlin classes
  - `app/src/main/res/` — Layout, colors, themes, strings, drawables, XML configs
  - `app/src/main/AndroidManifest.xml` — Permissions, services, receivers
  - `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`
  - `PLAN.md` — Detailed implementation roadmap

### Decisions / Notes
- **Dual backend**: Llama 3.2 3B (GGUF, llama.cpp) primary; Nemotron 3 Nano 4B (ONNX, sherpa-onnx) optional
- **AAudio + WebRTC AEC** for low-latency audio with echo cancellation
- **Mu-law 8kHz** SIP audio converted to 16kHz PCM for STT/TTS
- **Function calling** via JSON schema in LLM prompt (OpenAI-compatible)
- **WireGuard mesh** for daemon RPC (HMAC-SHA256 signed)
- **Foreground service** with `microphone|phoneCall` types for Android 14 compliance

### Next Steps
- [ ] Fetch native sources (llama.cpp, whisper.cpp, sherpa-onnx, pjsip) as git submodules
- [ ] Build and test on Realme 16 Pro 5G
- [ ] Verify Vulkan GPU acceleration on Adreno 710
- [ ] Optimize model load times and memory usage
- [ ] Add SIP TLS/SRTP support
- [ ] Implement proper audio media port for pjsip conference bridge
- [ ] Add model quantization options (Q4_K_M, Q5_K_M, Q8_0)
- [ ] Battery/thermal profiling for sustained calls

---

## Template for Future Entries

```markdown
## YYYY-MM-DD — Session N: Brief Title

### Context
What prompted this session.

### Changes Made
1. File/path — what changed and why
2. ...

### Files Modified
- path/to/file — brief description

### Decisions / Notes
- Key decisions, blockers, TODOs

### Next Steps
- [ ] Action items
```