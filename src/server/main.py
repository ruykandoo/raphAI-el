"""JARVIS-FOSS Voice Gateway — FastAPI entry point.

Replaces Twilio with self-hosted Asterisk ARI.
Replaces cloud STT/TTS/LLM with local Faster-Whisper + Piper + Ollama.
"""

import os
import logging
from dotenv import load_dotenv
from contextlib import asynccontextmanager

load_dotenv()
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import PlainTextResponse

from src.server.state import call_state_cache
from src.server.asterisk_bridge import asterisk_bridge
from src.server.audio_loop import audio_loop_manager

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
logger = logging.getLogger("raphAI-el")

ASTERISK_WS_URL = os.getenv("ASTERISK_WS_URL", "ws://asterisk:8088/ari/events")


@asynccontextmanager
async def lifespan(app: FastAPI):
    # Startup
    await call_state_cache.connect()
    await asterisk_bridge.connect()
    asyncio_task = None
    try:
        import asyncio
        asyncio_task = asyncio.create_task(asterisk_bridge.listen_events(ASTERISK_WS_URL))
    except Exception as e:
        logger.warning(f"Asterisk event listener deferred: {e}")
    yield
    # Shutdown
    if asyncio_task:
        asyncio_task.cancel()
    await asterisk_bridge.disconnect()
    await call_state_cache.close()


app = FastAPI(title="JARVIS-FOSS Voice Gateway", lifespan=lifespan)


@app.get("/health")
async def health_check():
    return {"status": "ok", "asterisk": asterisk_bridge.connected, "redis": call_state_cache.client is not None}


@app.websocket("/ws/audio/{call_sid}")
async def audio_websocket(websocket: WebSocket, call_sid: str):
    """Bi-directional audio bridge between Asterisk channel and JARVIS STT/TTS/LLM pipeline."""
    await websocket.accept()
    logger.info(f"Audio WS connected for call {call_sid}")
    await call_state_cache.set_call_state(call_sid, {"status": "audio_connected", "ws": "open"})

    try:
        await audio_loop_manager.handle(websocket, call_sid)
    except WebSocketDisconnect:
        logger.info(f"Audio WS disconnected for call {call_sid}")
    except Exception as e:
        logger.error(f"Audio loop error for call {call_sid}: {e}", exc_info=True)
    finally:
        await call_state_cache.set_call_state(call_sid, {"status": "audio_closed"})
        logger.info(f"Audio WS cleanup for call {call_sid}")


@app.post("/asterisk/event", response_class=PlainTextResponse)
async def asterisk_event(request_body: str):
    """Asterisk ARI webhook for inbound call events (StasisStart, etc.)."""
    logger.info(f"Asterisk event received: {request_body[:200]}")
    return "OK"
