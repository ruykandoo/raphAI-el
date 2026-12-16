"""Redis call state cache with graceful in-memory fallback."""

import os
import logging
from typing import Optional, Dict, Any

try:
    import redis.asyncio as redis
    REDIS_AVAILABLE = True
except ImportError:
    REDIS_AVAILABLE = False

logger = logging.getLogger("raphAI-el.state")

REDIS_URL = os.getenv("REDIS_URL", "redis://localhost:6379/0")


class CallStateCache:
    def __init__(self, redis_url: str = REDIS_URL):
        self.redis_url = redis_url
        self.client: Optional[Any] = None
        self._fallback: Dict[str, Dict[str, Any]] = {}

    async def connect(self):
        if not REDIS_AVAILABLE:
            logger.warning("redis package not installed, using in-memory fallback")
            return
        try:
            self.client = redis.from_url(self.redis_url, decode_responses=True)
            await self.client.ping()
            logger.info("Connected to Redis session cache")
        except Exception as e:
            logger.warning(f"Redis unavailable ({e}), using in-memory fallback")
            self.client = None

    async def close(self):
        if self.client:
            await self.client.close()

    async def set_call_state(self, call_sid: str, state: Dict[str, Any], expire: int = 3600):
        flat = {k: str(v) for k, v in state.items()}
        self._fallback[call_sid] = flat
        if self.client:
            try:
                await self.client.hset(f"call:{call_sid}", mapping=flat)
                await self.client.expire(f"call:{call_sid}", expire)
            except Exception:
                pass

    async def get_call_state(self, call_sid: str) -> Dict[str, str]:
        if call_sid in self._fallback:
            return self._fallback[call_sid]
        if self.client:
            try:
                return await self.client.hgetall(f"call:{call_sid}")
            except Exception:
                return {}
        return {}


call_state_cache = CallStateCache()
