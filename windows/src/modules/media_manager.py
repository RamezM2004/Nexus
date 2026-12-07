"""Windows 11 exact Master Volume (CoreAudio/pycaw) & global media transport control."""

from __future__ import annotations

from typing import Dict, Tuple

from .input_manager import InputManager, VK_MAP

try:
    import comtypes
    from pycaw.pycaw import AudioUtilities
    PYCAW_AVAILABLE = True
except Exception:
    PYCAW_AVAILABLE = False


class MediaManager:
    """Controls exact Windows 11 Master Volume (0-100%), Mute, Output Device & Media Keys."""

    def __init__(self, input_manager: InputManager) -> None:
        self._input = input_manager
        self._is_playing = True
        self._fallback_muted = False
        self._fallback_volume = 0.65

    def _get_endpoint(self):
        if not PYCAW_AVAILABLE or self._input.dry_run:
            return None, "Windows Default Audio Output"
        try:
            comtypes.CoInitialize()
            spk = AudioUtilities.GetSpeakers()
            name = getattr(spk, "FriendlyName", None) or "Windows Speakers"
            return spk.EndpointVolume, str(name)
        except Exception:
            return None, "Windows Default Audio Output"

    def _read_volume_and_mute(self) -> Tuple[float, bool, str]:
        ep, dev_name = self._get_endpoint()
        if ep is not None:
            try:
                vol = float(ep.GetMasterVolumeLevelScalar())
                muted = bool(ep.GetMute())
                self._fallback_volume = vol
                self._fallback_muted = muted
                return vol, muted, dev_name
            except Exception:
                pass
        return self._fallback_volume, self._fallback_muted, dev_name

    def execute_command(self, action: str, value: float | None = None) -> Dict[str, object]:
        act = action.lower()
        ep, _ = self._get_endpoint()

        if act == "play_pause":
            self._input.press_vk(VK_MAP["MEDIA_PLAY_PAUSE"])
            self._is_playing = not self._is_playing
        elif act == "next":
            self._input.press_vk(VK_MAP["MEDIA_NEXT"])
            self._is_playing = True
        elif act == "previous":
            self._input.press_vk(VK_MAP["MEDIA_PREV"])
            self._is_playing = True
        elif act == "mute":
            if ep is not None:
                try:
                    cur_mute = bool(ep.GetMute())
                    ep.SetMute(0 if cur_mute else 1, None)
                except Exception:
                    self._input.press_vk(VK_MAP["VOLUME_MUTE"])
            else:
                self._input.press_vk(VK_MAP["VOLUME_MUTE"])
                self._fallback_muted = not self._fallback_muted
        elif act in ("volume_up", "volume_down"):
            step = float(value) if value is not None else 0.10
            delta = step if act == "volume_up" else -step
            if ep is not None:
                try:
                    cur = float(ep.GetMasterVolumeLevelScalar())
                    target = max(0.0, min(1.0, cur + delta))
                    ep.SetMasterVolumeLevelScalar(target, None)
                    if target > 0.01 and bool(ep.GetMute()):
                        ep.SetMute(0, None)
                except Exception:
                    self._input.press_vk(VK_MAP["VOLUME_UP" if delta > 0 else "VOLUME_DOWN"])
            else:
                self._input.press_vk(VK_MAP["VOLUME_UP" if delta > 0 else "VOLUME_DOWN"])
                self._fallback_volume = max(0.0, min(1.0, self._fallback_volume + delta))
        elif act == "set_volume" and value is not None:
            target = max(0.0, min(1.0, float(value)))
            if ep is not None:
                try:
                    ep.SetMasterVolumeLevelScalar(target, None)
                    ep.SetMute(1 if target <= 0.005 else 0, None)
                except Exception:
                    pass
            else:
                steps = int(round((target - self._fallback_volume) / 0.02))
                vk = VK_MAP["VOLUME_UP"] if steps > 0 else VK_MAP["VOLUME_DOWN"]
                for _ in range(min(abs(steps), 50)):
                    self._input.press_vk(vk)
                self._fallback_volume = target
                self._fallback_muted = target <= 0.005

        return self.get_state()

    def get_state(self) -> Dict[str, object]:
        vol, muted, dev_name = self._read_volume_and_mute()
        return {
            "isAvailable": True,
            "sourceApp": "Windows Master Sound",
            "sourceSubtitle": dev_name,
            "audioOutputDevice": dev_name,
            "isPlaying": self._is_playing,
            "volumeLevel": round(vol, 2),
            "isMuted": muted,
        }
