# raphAI-el-FOSS — How to Run & Check

100% free, open-source, self-hosted. No Twilio, no Deepgram, no ElevenLabs, no Gemini/Claude/GPT.
No API keys. No cloud dependencies. Everything runs locally or on your own VPS.

---

## Prerequisites

- Docker + Docker Compose
- NVIDIA GPU (optional — Whisper/Ollama work on CPU too, just slower)
- ~8 GB RAM minimum (16 GB recommended)

---

## Step 1: Clone / enter the project

```bash
cd /home/ruykandoo/projects/raphAI-el
```

---

## Step 2: Configure environment

```bash
cp .env.example .env
# Edit .env if you want to change WoL MAC, PIN, session ID, etc.
```

Default values work out of the box for testing.

---

## Step 3: Start all infrastructure (Docker Compose)

```bash
docker compose up -d
```

This starts:
- **PostgreSQL + pgvector** (memory store) on port 5432
- **Redis** (call state cache) on port 6379
- **Ollama** (local LLM) on port 11434
- **Piper TTS** (local text-to-speech) on port 5000
- **Asterisk** (self-hosted PBX, replaces Twilio) on ports 5060 (SIP) + 8088 (ARI)
- **raphAI-el-FOSS app** (FastAPI) on port 8000

Wait for all containers to be healthy:

```bash
docker compose ps
```

---

## Step 4: Download models (first run only)

Ollama needs a model. Pull a small, fast one:

```bash
docker compose exec ollama ollama pull llama3.2:3b
```

Piper needs a voice model. Download one into `config/piper/` (mounted via volume):

```bash
# Example: download a lightweight English voice
docker compose exec piper sh -c "curl -L -o /root/.local/share/piper/en_US-lessac-medium.onnx \
  https://github.com/rhasspy/piper/releases/download/v0.1.0/en_US-lessac-medium.onnx"
```

Update `.env` with the model filename you downloaded.

---

## Step 5: Run the tests

```bash
pip install -r requirements.txt
pytest tests/ -v
```

Expected passing tests:
- `test_health_check` — FastAPI /health endpoint
- `test_langgraph_workflow_urgent` — intent classification
- `test_langgraph_workflow_spam` — spam detection
- `test_langgraph_workflow_report` — report check-in detection
- `test_langgraph_workflow_auth` — voice PIN authentication
- `test_call_state_cache_fallback` — Redis/in-memory cache

---

## Step 6: Verify the app is running

```bash
curl http://localhost:8000/health
```

Response: `{"status":"ok","asterisk":true,"redis":true}`

---

## Step 7: Make a test call (SIP softphone)

Install any SIP softphone (Linphone, Zoiper, PJSuaP) and register:

| Setting | Value |
|---|---|
| Server / Registrar | `localhost` (or your VPS IP) |
| Port | 5060 |
| Username | `raphAI-el` |
| Password | `changeme` |
| Transport | UDP |

Call extension `s` to reach raphAI-el. Asterisk routes it to the Stasis app, which connects to the FastAPI WebSocket audio loop.

**Conversation flow:**
1. You say "Hello" → raphAI-el greets you
2. You say "What's the status?" → raphAI-el checks and replies
3. You say "My PIN is 1234" → raphAI-el authenticates you
4. You say "Unlock my workstation" → raphAI-el sends RPC to the device daemon

---

## Step 8: Run the device daemon (on your workstation)

On the workstation you want to control (must be on the same WireGuard network as the server):

```bash
# Install systemd service
sudo cp src/daemon/systemd.service /etc/systemd/system/raphAI-el-daemon.service
sudo systemctl daemon-reload
sudo systemctl enable --now raphAI-el-daemon.service
```

Or run directly:

```bash
cd /home/ruykandoo/projects/raphAI-el
python -m src.daemon.main
```

The daemon listens on port 8443 (over WireGuard only — no public ports).

**WireGuard setup (FOSS replacement for Tailscale):**
- Install WireGuard on both server and workstation
- Generate keypairs: `wg genkey | tee privatekey | wg pubkey > publickey`
- Configure `/etc/wireguard/wg0.conf` on both ends
- Alternatively, self-host **Headscale** (open-source Tailscale control plane) for easier mesh management

---

## Architecture Summary

```
┌─────────────────────────────────────────────────────────────┐
│  CALLER (SIP softphone)                                     │
└──────────────┬──────────────────────────────────────────────┘
               │ SIP / RTP (UDP 5060 / 10000-10010)
               ▼
┌─────────────────────────────────────────────────────────────┐
│  ASTERISK (self-hosted PBX)  ← replaces Twilio              │
│  - chan_pjsip, res_ari, res_stasis                          │
└──────────────┬──────────────────────────────────────────────┘
               │ WebSocket / HTTP (ARI)
               ▼
┌─────────────────────────────────────────────────────────────┐
│  JARVIS-FOSS APP (FastAPI, port 8000)                       │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────┐   │
│  │  STT        │  │  LLM        │  │  TTS            │   │
│  │ Faster-Whisper│→│ Ollama      │→│ Piper           │   │
│  │   (local)   │  │ Llama 3.2   │  │   (local)       │   │
│  └─────────────┘  └─────────────┘  └─────────────────┘   │
│  LangGraph workflow + Redis call state + PostgreSQL memory │
└──────────────┬──────────────────────────────────────────────┘
               │ RPC over WireGuard (HMAC-signed)
               ▼
┌─────────────────────────────────────────────────────────────┐
│  DEVICE DAEMON (systemd, port 8443)                         │
│  - Wake-on-LAN, screen unlock, app launch, system stats     │
└─────────────────────────────────────────────────────────────┘
```

---

## Known limitations

- **Audio bridge:** Asterisk receives calls and enters Stasis, but there is no built-in RTP→WebSocket media bridge yet. Audio does not flow from Asterisk to the app's `/ws/audio/{call_sid}` WebSocket without an external media relay. You will need to add an Asterisk media bridge (e.g., via `res_pjsip` media handling or an external RTP proxy) for full voice conversation.

---

## What was removed (the "slop")

| Removed | Why |
|---|---|
| Twilio / Telnyx | Paid per-minute; replaced by self-hosted Asterisk |
| Deepgram Nova-2 | Paid API; replaced by local Faster-Whisper |
| ElevenLabs / Cartesia | Paid API; replaced by local Piper TTS |
| Gemini / Claude / GPT-4o | Paid API; replaced by local Ollama + Llama 3.2 |
| Tailscale | Proprietary control plane; replaced by WireGuard + Headscale |
| LangChain bloat | Kept LangGraph only (lean, MIT-licensed) |

---

## What still costs money (optional)

- Your VPS / server electricity (you already pay for this)
- A phone number/DID if you want external PSTN calls (use a cheap VoIP provider or a GSM gateway)
- Nothing else — every software component is FOSS
