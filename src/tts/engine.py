"""Piper TTS engine — 100% local, no API keys.

Calls the Piper HTTP server (self-hosted via Docker).
"""

import os
import logging
import aiohttp

logger = logging.getLogger("raphAI-el.tts")

PIPER_HOST = os.getenv("PIPER_HOST", "localhost")
PIPER_PORT = int(os.getenv("PIPER_PORT", "5000"))
PIPER_MODEL = os.getenv("PIPER_MODEL", "en_US-lessac-medium.onnx")

PIPER_URL = f"http://{PIPER_HOST}:{PIPER_PORT}/synthesize"


class TTSEngine:
    def __init__(self):
        self._session: aiohttp.ClientSession | None = None
        self._warmed_up = False

    def warmup(self):
        self._warmed_up = True

    async def _get_session(self) -> aiohttp.ClientSession:
        if self._session is None or self._session.closed:
            self._session = aiohttp.ClientSession()
        return self._session

    async def synthesize(self, text: str) -> bytes:
        """Synthesize text to audio bytes (WAV format)."""
        if not text or not text.strip():
            return b""

        try:
            session = await self._get_session()
            async with session.post(
                PIPER_URL,
                json={
                    "text": text,
                    "model": PIPER_MODEL,
                    "output_format": "riff",
                },
                timeout=aiohttp.ClientTimeout(total=10),
            ) as resp:
                if resp.status == 200:
                    return await resp.read()
                else:
                    logger.warning(f"Piper returned {resp.status}")
                    return b""
        except Exception as e:
            logger.error(f"TTS synthesis error: {e}")
            return b""

    async def close(self):
        if self._session and not self._session.closed:
            await self._session.close()


tts_engine = TTSEngine()
