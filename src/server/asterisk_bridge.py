"""Asterisk ARI bridge — replaces Twilio REST API.

Handles:
- Answering inbound channels
- Starting Stasis (JARVIS application)
- Sending audio to WebSocket client
- Hanging up calls
"""

import os
import json
import logging
import asyncio
import aiohttp

logger = logging.getLogger("raphAI-el.asterisk")

ASTERISK_HOST = os.getenv("ASTERISK_HOST", "localhost")
ASTERISK_PORT = int(os.getenv("ASTERISK_PORT", "8088"))
ASTERISK_USER = os.getenv("ASTERISK_USERNAME", "raphAI-el")
ASTERISK_PASS = os.getenv("ASTERISK_PASSWORD", "changeme")
ASTERISK_APP = os.getenv("ASTERISK_APP", "raphAI-el")
ASTERISK_CONTEXT = os.getenv("ASTERISK_CONTEXT", "raphAI-el-inbound")
ASTERISK_ENDPOINT = os.getenv("ASTERISK_ENDPOINT", "PJSIP/raphAI-el-bot")

BASE_URL = f"http://{ASTERISK_HOST}:{ASTERISK_PORT}"


class AsteriskBridge:
    def __init__(self):
        self.connected = False
        self._session: aiohttp.ClientSession | None = None
        self._auth = aiohttp.BasicAuth(ASTERISK_USER, ASTERISK_PASS)

    async def connect(self):
        self._session = aiohttp.ClientSession(auth=self._auth)
        try:
            async with self._session.get(f"{BASE_URL}/ari/asterisk/info") as resp:
                if resp.status == 200:
                    self.connected = True
                    logger.info("Connected to Asterisk ARI")
                else:
                    logger.warning(f"Asterisk ARI responded {resp.status}")
        except Exception as e:
            logger.warning(f"Asterisk not reachable yet: {e}")
            self.connected = False

    async def disconnect(self):
        if self._session:
            await self._session.close()
            self._session = None
        self.connected = False

    async def _request(self, method: str, path: str, **kwargs):
        if not self._session:
            await self.connect()
        url = f"{BASE_URL}{path}"
        async with self._session.request(method, url, **kwargs) as resp:
            return await resp.text()

    async def answer_channel(self, channel_id: str) -> str:
        return await self._request("POST", f"/ari/channels/{channel_id}/answer")

    async def start_stasis(self, channel_id: str, app_name: str = ASTERISK_APP, args: str = "") -> str:
        return await self._request(
            "POST",
            f"/ari/channels/{channel_id}/continue",
            params={"app": app_name, "appArgs": args},
        )

    async def hangup_channel(self, channel_id: str) -> str:
        return await self._request("DELETE", f"/ari/channels/{channel_id}")

    async def play_audio(self, channel_id: str, media_uri: str) -> str:
        return await self._request(
            "POST",
            f"/ari/channels/{channel_id}/play",
            params={"media": media_uri},
        )

    async def listen_events(self, ws_url: str):
        """Connect to Asterisk Stasis event WebSocket."""
        import base64
        import websockets

        credentials = base64.b64encode(
            f"{ASTERISK_USER}:{ASTERISK_PASS}".encode()
        ).decode()
        additional_headers = {"Authorization": f"Basic {credentials}"}

        async with websockets.connect(
            ws_url, additional_headers=additional_headers
        ) as ws:
            self.connected = True
            logger.info("Asterisk event WebSocket connected")
            async for message in ws:
                try:
                    event = json.loads(message)
                    await self._handle_event(event)
                except Exception as e:
                    logger.error(f"Error parsing Asterisk event: {e}")

    async def _handle_event(self, event: dict):
        event_type = event.get("type", "")
        channel = event.get("channel", {})
        channel_id = channel.get("id", "")

        if event_type == "StasisStart":
            logger.info(f"StasisStart: channel={channel_id}")
            await self.answer_channel(channel_id)
            await self.start_stasis(channel_id)
            # Signal the audio loop manager that a new call is active
            from src.server.audio_loop import audio_loop_manager
            await audio_loop_manager.on_stasis_start(channel_id, event)

        elif event_type == "StasisEnd":
            logger.info(f"StasisEnd: channel={channel_id}")
            from src.server.audio_loop import audio_loop_manager
            await audio_loop_manager.on_stasis_end(channel_id)

        elif event_type == "ChannelHangupRequest":
            logger.info(f"ChannelHangupRequest: channel={channel_id}")


asterisk_bridge = AsteriskBridge()
