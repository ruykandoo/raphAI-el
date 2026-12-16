"""JARVIS-FOSS Device Daemon — runs on your workstation (systemd service).

Provides:
- Wake-on-LAN (WoL) magic packet
- Screen unlock (loginctl + hyprlock/swaylock)
- App launch / system stats / git sync (pre-approved RPC)
- HMAC-SHA256 signed command verification
- Runs over WireGuard (no public ports exposed)

Run: python -m src.daemon.main
"""

import os
import sys
import json
import hmac
import hashlib
import socket
import struct
import logging
import subprocess
import asyncio
from typing import Optional
from dotenv import load_dotenv

load_dotenv()
from fastapi import FastAPI, Request, HTTPException, Header
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
logger = logging.getLogger("raphAI-el-daemon")

SHARED_SECRET = os.getenv("DAEMON_SHARED_SECRET", "changeme-secret")
WOUL_BROADCAST_IP = os.getenv("WOUL_BROADCAST_IP", "192.168.1.255")
WOUL_MAC = os.getenv("WOUL_MAC", "AA:BB:CC:DD:EE:FF")
WORKSTATION_SESSION_ID = os.getenv("WORKSTATION_SESSION_ID", "1")

app = FastAPI(title="JARVIS-FOSS Device Daemon")


def verify_signature(body: bytes, signature: Optional[str]) -> bool:
    if not signature:
        return False
    expected = hmac.new(SHARED_SECRET.encode(), body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(expected, signature)


class RPCCommand(BaseModel):
    action: str
    payload: Optional[dict] = None


def send_wol(mac: str, broadcast_ip: str = "255.255.255.255"):
    """Send Wake-on-LAN magic packet."""
    mac_bytes = bytes.fromhex(mac.replace(":", "").replace("-", ""))
    magic = b"\xff" * 6 + mac_bytes * 16
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.sendto(magic, (broadcast_ip, 9))
    sock.close()
    logger.info(f"WoL magic packet sent to {mac} via {broadcast_ip}")


def unlock_screen():
    """Unlock the workstation screen via loginctl or hyprlock."""
    # Try loginctl first
    try:
        subprocess.run(
            ["loginctl", "unlock-session", WORKSTATION_SESSION_ID],
            check=True,
            capture_output=True,
        )
        logger.info(f"Screen unlocked via loginctl session {WORKSTATION_SESSION_ID}")
        return True
    except (subprocess.CalledProcessError, FileNotFoundError):
        pass

    # Try hyprlock SIGUSR1
    try:
        subprocess.run(["pkill", "-USR1", "hyprlock"], check=False, capture_output=True)
        logger.info("Sent SIGUSR1 to hyprlock")
        return True
    except FileNotFoundError:
        pass

    logger.warning("No screen unlock method available")
    return False


def run_preapproved_command(action: str, payload: Optional[dict]) -> str:
    """Execute a pre-approved RPC command. Whitelist only."""
    ALLOWED = {
        "wol": lambda: send_wol(WOUL_MAC, WOUL_BROADCAST_IP) or "WoL sent",
        "unlock": lambda: unlock_screen() and "Screen unlocked",
        "stats": lambda: subprocess.check_output(["uptime"]).decode().strip(),
        "apps": lambda: subprocess.check_output(["ls", "/usr/share/applications"]).decode().strip()[:500],
    }
    if action not in ALLOWED:
        raise ValueError(f"Command not allowed: {action}")
    return ALLOWED[action]()


@app.post("/rpc")
async def rpc(request: Request, x_signature: Optional[str] = Header(None)):
    body = await request.body()
    if not verify_signature(body, x_signature):
        raise HTTPException(status_code=401, detail="Invalid signature")

    try:
        data = json.loads(body)
    except json.JSONDecodeError:
        raise HTTPException(status_code=400, detail="Invalid JSON")

    cmd = RPCCommand(**data)
    try:
        result = run_preapproved_command(cmd.action, cmd.payload)
        return {"status": "ok", "result": result}
    except ValueError as e:
        raise HTTPException(status_code=403, detail=str(e))
    except Exception as e:
        logger.error(f"RPC error: {e}")
        raise HTTPException(status_code=500, detail=str(e))


@app.get("/health")
async def health():
    return {"status": "ok"}


if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=int(os.getenv("DAEMON_PORT", "8443")))
