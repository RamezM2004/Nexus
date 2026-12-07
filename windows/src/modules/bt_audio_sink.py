"""Windows 11 Native Bluetooth A2DP Audio Sink via WinRT AudioPlaybackConnection."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
from typing import Callable, List, Optional

try:
    from winrt.windows.devices.enumeration import DeviceInformation
    from winrt.windows.media.audio import (
        AudioPlaybackConnection,
        AudioPlaybackConnectionOpenResultStatus,
        AudioPlaybackConnectionState,
    )
    WINRT_AUDIO_AVAILABLE = True
except Exception:
    WINRT_AUDIO_AVAILABLE = False


@dataclass
class BtAudioDevice:
    name: str
    device_id: str


class BtAudioSinkManager:
    """Opens Windows 11 native A2DP audio sink so a paired phone plays through laptop speakers."""

    def __init__(self, on_status: Optional[Callable[[str], None]] = None) -> None:
        self._on_status = on_status
        self._conn: Optional[object] = None
        self.connected_name: Optional[str] = None

    @property
    def is_connected(self) -> bool:
        return self._conn is not None and self.connected_name is not None

    def _emit(self, msg: str) -> None:
        if self._on_status:
            self._on_status(msg)

    async def list_devices(self) -> List[BtAudioDevice]:
        if not WINRT_AUDIO_AVAILABLE:
            return []
        try:
            selector = AudioPlaybackConnection.get_device_selector()
            devs = await DeviceInformation.find_all_async_aqs_filter(selector)
            return [BtAudioDevice(name=str(d.name), device_id=str(d.id)) for d in devs]
        except Exception:
            return []

    async def connect(self, device: Optional[BtAudioDevice] = None) -> tuple[bool, str]:
        if not WINRT_AUDIO_AVAILABLE:
            return False, "WinRT Bluetooth Audio API unavailable"

        await self.disconnect()

        target = device
        if target is None:
            devices = await self.list_devices()
            if not devices:
                msg = "No paired phone found. Pair your phone once in Windows Bluetooth Settings."
                self._emit(msg)
                return False, msg
            target = devices[0]

        try:
            conn = AudioPlaybackConnection.try_create_from_id(target.device_id)
            if conn is None:
                msg = f"Could not create audio link to {target.name}"
                self._emit(msg)
                return False, msg

            await conn.start_async()
            result = await conn.open_async()
            if result.status == AudioPlaybackConnectionOpenResultStatus.SUCCESS:
                await asyncio.sleep(0.3)
                self._conn = conn
                self.connected_name = target.name
                if conn.state == AudioPlaybackConnectionState.OPENED:
                    msg = f"🔊 Playing audio from {target.name}"
                else:
                    msg = f"🔊 Linked to {target.name} (close other BT Audio Receiver apps if silent)"
                self._emit(msg)
                return True, msg
            else:
                try:
                    conn.close()
                except Exception:
                    pass
                msg = f"Could not open audio ({result.status.name}). Make sure Bluetooth is ON on {target.name}."
                self._emit(msg)
                return False, msg
        except Exception as exc:
            msg = f"Bluetooth audio error: {exc}"
            self._emit(msg)
            return False, msg

    async def disconnect(self) -> None:
        conn = self._conn
        self._conn = None
        prev = self.connected_name
        self.connected_name = None
        if conn is not None:
            try:
                conn.close()  # type: ignore[attr-defined]
            except Exception:
                pass
            if prev:
                self._emit(f"Disconnected audio from {prev}")
