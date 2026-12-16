"""Faster-Whisper STT engine — 100% local, no API keys."""

import os
import logging
import io
import wave

import numpy as np
from faster_whisper import WhisperModel

logger = logging.getLogger("raphAI-el.stt")

MODEL_SIZE = os.getenv("WHISPER_MODEL", "base")
COMPUTE_TYPE = os.getenv("WHISPER_COMPUTE_TYPE", "int8")
DEVICE = os.getenv("WHISPER_DEVICE", "cpu")
CPU_THREADS = int(os.getenv("WHISPER_CPU_THREADS", "4"))


class STTEngine:
    def __init__(self):
        self.model: WhisperModel | None = None
        self._warmed_up = False

    def warmup(self):
        if self._warmed_up:
            return
        logger.info(f"Loading Faster-Whisper model: {MODEL_SIZE} on {DEVICE}")
        self.model = WhisperModel(
            MODEL_SIZE,
            device=DEVICE,
            compute_type=COMPUTE_TYPE,
            cpu_threads=CPU_THREADS,
        )
        self._warmed_up = True
        logger.info("STT model loaded")

    def transcribe(self, audio_bytes: bytes) -> str:
        """Transcribe raw audio bytes (mu-law 8kHz from Asterisk) to text."""
        if not self._warmed_up:
            self.warmup()

        try:
            # Convert mu-law 8kHz to WAV format for Whisper
            audio_array = self._mulaw_to_float(audio_bytes)
            if len(audio_array) == 0:
                return ""

            # Write to in-memory WAV
            wav_buffer = io.BytesIO()
            with wave.open(wav_buffer, "wb") as wf:
                wf.setnchannels(1)
                wf.setsampwidth(2)
                wf.setframerate(8000)
                pcm = (audio_array * 32767).astype(np.int16)
                wf.writeframes(pcm.tobytes())
            wav_buffer.seek(0)

            segments, _ = self.model.transcribe(wav_buffer, language="en", beam_size=1)
            text = " ".join(seg.text for seg in segments)
            return text.strip()
        except Exception as e:
            logger.error(f"STT transcription error: {e}")
            return ""

    @staticmethod
    def _mulaw_to_float(mulaw_bytes: bytes) -> np.ndarray:
        """Convert 8-bit mu-law to float32 array."""
        # mu-law decoding
        mu = np.frombuffer(mulaw_bytes, dtype=np.uint8).astype(np.int16)
        # Sign bit
        sign = (mu & 0x80)
        mu = mu ^ 0xFF  # complement
        exp = (mu >> 4) & 0x07
        mant = mu & 0x0F
        sample = ((mant << 3) + 0x84) << exp
        sample = sample if sign == 0 else -sample
        # Normalize to [-1, 1]
        return (sample / 32768.0).astype(np.float32)


stt_engine = STTEngine()
