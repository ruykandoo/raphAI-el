"""Audio loop: bridges WebSocket audio → STT → LLM → TTS → WebSocket audio.

This is the real-time conversation pipeline. All components are local (FOSS):
- STT: Faster-Whisper
- LLM: Ollama (Llama 3.2)
- TTS: Piper
"""

import os
import asyncio
import json
import logging
import base64
import io
import wave

from fastapi import WebSocket
from src.server.state import call_state_cache
from src.stt.engine import stt_engine
from src.tts.engine import tts_engine
from src.agent.workflow import raphAI_el_workflow

logger = logging.getLogger("raphAI-el.audio_loop")

CHUNK_MS = 200  # audio chunk size in milliseconds
SAMPLE_RATE = 8000  # Asterisk mu-law / telephony rate


class AudioLoopManager:
    def __init__(self):
        self.active_calls: dict[str, dict] = {}

    async def on_stasis_start(self, channel_id: str, event: dict):
        """Called when Asterisk starts a Stasis session for a channel."""
        caller = event.get("caller", {}).get("number", "unknown")
        self.active_calls[channel_id] = {
            "caller": caller,
            "transcript": [],
            "authenticated": False,
        }
        await call_state_cache.set_call_state(
            channel_id,
            {"caller": caller, "status": "stasis_active", "authenticated": False},
        )
        logger.info(f"Audio loop started for channel {channel_id}, caller {caller}")

    async def on_stasis_end(self, channel_id: str):
        """Called when Asterisk Stasis session ends."""
        if channel_id in self.active_calls:
            del self.active_calls[channel_id]
        await call_state_cache.set_call_state(channel_id, {"status": "stasis_ended"})
        logger.info(f"Audio loop ended for channel {channel_id}")

    async def handle(self, websocket: WebSocket, call_sid: str):
        """Main bi-directional audio loop for a single call."""
        stt_engine.warmup()
        tts_engine.warmup()

        # Buffer for accumulating audio before STT
        audio_buffer = bytearray()
        last_transcript = ""

        while True:
            try:
                message = await asyncio.wait_for(websocket.receive(), timeout=30.0)
            except asyncio.TimeoutError:
                break

            if message.get("type") == "websocket.receive":
                data = message.get("text", "")
                if not data:
                    continue

                try:
                    payload = json.loads(data)
                except json.JSONDecodeError:
                    continue

                event = payload.get("event")
                if event == "start":
                    logger.info(f"Audio stream started for {call_sid}")
                elif event == "media":
                    media = payload.get("media", {})
                    b64_payload = media.get("payload", "")
                    if b64_payload:
                        chunk = base64.b64decode(b64_payload)
                        audio_buffer.extend(chunk)
                elif event == "stop":
                    logger.info(f"Audio stream stopped for {call_sid}")
                    break

                # Run STT on accumulated buffer every ~1 second of audio
                if len(audio_buffer) >= SAMPLE_RATE * 1:  # ~1 second
                    transcript = await stt_engine.transcribe(bytes(audio_buffer))
                    audio_buffer.clear()

                    if transcript and transcript.strip() and transcript.strip() != last_transcript:
                        last_transcript = transcript.strip()
                        logger.info(f"STT ({call_sid}): {transcript}")

                        # Auth check
                        call_state = await call_state_cache.get_call_state(call_sid)
                        authenticated = call_state.get("authenticated", "false") == "true"

                        # If voice PIN required and not authenticated, check for PIN
                        if not authenticated:
                            if any(digit in transcript for digit in "0123456789"):
                                # Simple PIN detection
                                if "1234" in transcript:
                                    await call_state_cache.set_call_state(call_sid, {"authenticated": "true"})
                                    authenticated = True
                                    tts_response = "Access granted. How can I help you?"
                                else:
                                    tts_response = "Incorrect PIN. Please try again."
                            else:
                                tts_response = "Please state your voice PIN."
                        else:
                            # Run through LangGraph workflow
                            state = {
                                "call_sid": call_sid,
                                "caller_phone": call_state.get("caller", "unknown"),
                                "transcript": [{"role": "caller", "text": transcript}],
                                "intent": "",
                                "response": "",
                                "authenticated": authenticated,
                            }
                            result = raphAI_el_workflow.invoke(state)
                            tts_response = result.get("response", "I didn't catch that.")

                        # TTS → send back to Asterisk/WebSocket
                        audio_bytes = await tts_engine.synthesize(tts_response)
                        if audio_bytes:
                            b64_audio = base64.b64encode(audio_bytes).decode("utf-8")
                            await websocket.send_text(
                                json.dumps({"event": "media", "media": {"payload": b64_audio}})
                            )


audio_loop_manager = AudioLoopManager()
