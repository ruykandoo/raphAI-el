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