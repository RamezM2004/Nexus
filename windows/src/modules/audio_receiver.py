"""Authenticated LAN PCM audio receiver playing phone audio on Windows speakers."""

from __future__ import annotations

import asyncio
import hmac
from typing import Callable, Optional

import sounddevice as sd

from ..core.config import is_private_lan_ip


AUDIO_TCP_PORT = 9446
SAMPLE_RATE = 48000
CHANNELS = 2
BYTES_PER_FRAME = CHANNELS * 2  # 16-bit signed LE stereo
READ_CHUNK_BYTES = 3840  # 20 ms at 48 kHz stereo 16-bit


class AudioReceiverServer:
    """Receives authenticated 48kHz stereo PCM from Android and plays on default Windows output."""

    def __init__(
        self,
        get_session_key: Callable[[], Optional[bytes]],
        on_status: Optional[Callable[[str], None]] = None,
    ) -> None:
        self._get_session_key = get_session_key
        self._on_status = on_status
        self._server: Optional[asyncio.base_events.Server] = None

    async def start(self, listen_host: str = "0.0.0.0", port: int = AUDIO_TCP_PORT) -> None:
        self._server = await asyncio.start_server(
            self._handle_stream, host=listen_host, port=port
        )

    async def stop(self) -> None:
        if self._server:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def _handle_stream(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        peer = writer.get_extra_info("peername")
        peer_ip = peer[0] if peer else ""
        if not is_private_lan_ip(peer_ip):
            writer.close()
            await writer.wait_closed()
            return

        stream: Optional[sd.RawOutputStream] = None
        try:
            # First 32 bytes must match the active paired session key
            client_key = await asyncio.wait_for(reader.readexactly(32), timeout=5.0)
            active_key = self._get_session_key()
            if not active_key or not hmac.compare_digest(client_key, active_key):
                return

            stream = sd.RawOutputStream(
                samplerate=SAMPLE_RATE,
                channels=CHANNELS,
                dtype="int16",
                blocksize=960,
                latency="low",
            )
            stream.start()
            if self._on_status:
                self._on_status("🔊 Streaming Phone Audio → PC Speakers")

            loop = asyncio.get_running_loop()
            leftover = b""
            while True:
                data = await reader.read(READ_CHUNK_BYTES)
                if not data:
                    break
                buf = leftover + data
                usable = (len(buf) // BYTES_PER_FRAME) * BYTES_PER_FRAME
                if usable > 0:
                    chunk = buf[:usable]
                    leftover = buf[usable:]
                    await loop.run_in_executor(None, stream.write, chunk)
                else:
                    leftover = buf
        except (asyncio.IncompleteReadError, asyncio.TimeoutError, ConnectionResetError, OSError):
            pass
        finally:
            if stream is not None:
                try:
                    stream.stop()
                    stream.close()
                except Exception:
                    pass
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            if self._on_status:
                self._on_status("Phone audio stream ended")
