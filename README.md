# raphAI-el v0.2

> Self-hosted personal voice assistant for Android. Calendar reminders, busy-mode auto-reply, and integrated call management.

[![License: MIT + No_Claude](https://img.shields.io/badge/License-MIT%2BNo__Claude-yellow.svg)](LICENSE)
[![Python 3.11+](https://img.shields.io/badge/Python-3.11+-blue.svg)](https://www.python.org/)
[![Docker Compose](https://img.shields.io/badge/Docker%20Compose-supported-blue)](https://docs.docker.com/compose/)

## Overview

**raphAI-el** is a personal voice assistant for Android with calendar reminders, busy-mode auto-reply, and integrated call management.

| Paid service | raphAI-el replacement |
|---|---|
| Twilio / Telnyx | Self-hosted Asterisk PBX |
| Deepgram Nova-2 | Faster-Whisper (local STT) |
| ElevenLabs / Cartesia | Piper TTS (local) |
| Gemini / Claude / GPT-4o | Ollama + Llama 3.2 (local LLM) |
| Tailscale | WireGuard (+ optional Headscale) |
| LangChain bloat | LangGraph only (lean, MIT-licensed) |

## Architecture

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
│  raphAI-el APP (FastAPI, port 8000)                    │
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

## Quick start

```bash
# Clone the repo
git clone https://github.com/ruykandoo/raphAI-el.git
cd raphAI-el

# Configure environment
cp .env.example .env
# Edit .env if you want to change WoL MAC, PIN, session ID, etc.

# Start all infrastructure
docker compose up -d

# Wait for healthy containers
docker compose ps

# Pull the Ollama model (first run only)
docker compose exec ollama ollama pull llama3.2:3b

# Download a Piper voice model
docker compose exec piper sh -c "curl -L -o /root/.local/share/piper/en_US-lessac-medium.onnx \
  https://github.com/rhasspy/piper/releases/download/v0.1.0/en_US-lessac-medium.onnx"

# Verify
curl http://localhost:8000/health

# Run tests
pip install -r requirements.txt
pytest tests/ -v
```

## Prerequisites

- Docker + Docker Compose
- NVIDIA GPU (optional — Whisper/Ollama work on CPU too, just slower)
- ~8 GB RAM minimum (16 GB recommended)

## Documentation

- **[RUN.md](RUN.md)** — Detailed run & check guide, including SIP softphone setup and device daemon installation
- **[Dockerfile](Dockerfile)** — FastAPI app container build
- **[docker-compose.yml](docker-compose.yml)** — Full infrastructure orchestration

## Project structure

```
raphAI-el/
├── README.md              # This file
├── RUN.md                 # Detailed run & check guide
├── Dockerfile             # App container
├── docker-compose.yml     # Infrastructure orchestration
├── requirements.txt       # Python dependencies
├── .env.example           # Environment template
├── .gitignore             # Git ignore rules
├── LICENSE                # MIT License
├── config/
│   └── asterisk/          # Asterisk PBX configuration
├── src/
│   ├── server/            # FastAPI app (STT → LLM → TTS pipeline)
│   ├── agent/             # LangGraph workflow + intent classification
│   ├── stt/               # Faster-Whisper STT engine
│   ├── tts/               # Piper TTS engine
│   └── daemon/            # Device daemon (WoL, unlock, RPC)
└── tests/                 # Test suite
```

## License

**MIT License + No_Claude Addendum**. See [LICENSE](LICENSE) for details.

This project is free and open-source under MIT terms, with an additional restriction
prohibiting use for training proprietary Anthropic/Claude models.

## Contributing

Pull requests are welcome. For major changes, please open an issue first to discuss what you would like to change.

---

<<<<<<< HEAD
**raphAI-el** — Your voice, your data, your infrastructure.
=======
**raphAI-el-FOSS** — Your voice, your data, your infrastructure.
>>>>>>> 05edd0a8938d06eb12601d89adbdf6dbcba43b78
