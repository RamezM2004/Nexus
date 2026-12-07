"""Non-admin Windows 11 user-space input injection using Win32 SendInput."""

from __future__ import annotations

import ctypes
from ctypes import wintypes
from typing import Dict, List


INPUT_MOUSE = 0
INPUT_KEYBOARD = 1

MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_UNICODE = 0x0004

EXTENDED_VKS = {0x25, 0x26, 0x27, 0x28, 0x5B, 0xAD, 0xAE, 0xAF, 0xB0, 0xB1, 0xB3}

ULONG_PTR = ctypes.c_uint64 if ctypes.sizeof(ctypes.c_void_p) == 8 else ctypes.c_uint32


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", wintypes.LONG),
        ("dy", wintypes.LONG),
        ("mouseData", wintypes.DWORD),
        ("dwFlags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", wintypes.WORD),
        ("wScan", wintypes.WORD),
        ("dwFlags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ULONG_PTR),
    ]


class HARDWAREINPUT(ctypes.Structure):
    _fields_ = [
        ("uMsg", wintypes.DWORD),
        ("wParamL", wintypes.WORD),
        ("wParamH", wintypes.WORD),
    ]


class _INPUT_UNION(ctypes.Union):
    _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]


class INPUT(ctypes.Structure):
    _anonymous_ = ("_union",)
    _fields_ = [("type", wintypes.DWORD), ("_union", _INPUT_UNION)]


VK_MAP: Dict[str, int] = {
    "WIN": 0x5B,
    "CTRL": 0x11,
    "ALT": 0x12,
    "SHIFT": 0x10,
    "ESC": 0x1B,
    "TAB": 0x09,
    "ENTER": 0x0D,
    "BACKSPACE": 0x08,
    "SPACE": 0x20,
    "LEFT": 0x25,
    "UP": 0x26,
    "RIGHT": 0x27,
    "DOWN": 0x28,
    "F5": 0x74,
    "MEDIA_NEXT": 0xB0,
    "MEDIA_PREV": 0xB1,
    "MEDIA_PLAY_PAUSE": 0xB3,
    "VOLUME_MUTE": 0xAD,
    "VOLUME_DOWN": 0xAE,
    "VOLUME_UP": 0xAF,
}


class InputManager:
    """Injects mouse and keyboard events in standard user space without admin rights."""

    def __init__(self, dry_run: bool = False) -> None:
        self.dry_run = dry_run
        self._user32 = ctypes.WinDLL("user32", use_last_error=True)

    def _send(self, inputs: List[INPUT]) -> int:
        if self.dry_run or not inputs:
            return len(inputs)
        arr = (INPUT * len(inputs))(*inputs)
        return int(self._user32.SendInput(len(inputs), ctypes.byref(arr), ctypes.sizeof(INPUT)))

    def move_mouse_relative(self, dx: float, dy: float) -> None:
        ix, iy = int(round(dx)), int(round(dy))
        if ix == 0 and iy == 0:
            return
        self._send([INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dx=ix, dy=iy, dwFlags=MOUSEEVENTF_MOVE))])

    def click(self, button: str) -> None:
        btn = button.upper()
        if btn in ("LEFT", "LEFT_CLICK", "TAP_LEFT_CLICK"):
            self._send([
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_LEFTDOWN)),
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_LEFTUP)),
            ])
        elif btn == "DOUBLE_CLICK":
            for _ in range(2):
                self._send([
                    INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_LEFTDOWN)),
                    INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_LEFTUP)),
                ])
        elif btn in ("RIGHT", "RIGHT_CLICK", "LONG_PRESS_RIGHT_CLICK"):
            self._send([
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_RIGHTDOWN)),
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_RIGHTUP)),
            ])
        elif btn in ("MIDDLE", "MIDDLE_CLICK"):
            self._send([
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_MIDDLEDOWN)),
                INPUT(type=INPUT_MOUSE, mi=MOUSEINPUT(dwFlags=MOUSEEVENTF_MIDDLEUP)),
            ])

    def scroll_vertical(self, delta: float) -> None:
        # Windows wheel delta: 120 = 1 notch. Invert drag sign for natural touch scrolling.
        amount = int(round(-delta * 4))
        if amount == 0:
            return
        self._send([
            INPUT(
                type=INPUT_MOUSE,
                mi=MOUSEINPUT(mouseData=amount & 0xFFFFFFFF, dwFlags=MOUSEEVENTF_WHEEL),
            )
        ])

    def press_vk(self, vk: int) -> None:
        ext = KEYEVENTF_EXTENDEDKEY if vk in EXTENDED_VKS else 0
        self._send([
            INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, dwFlags=ext)),
            INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, dwFlags=ext | KEYEVENTF_KEYUP)),
        ])

    def send_shortcut(self, combo: str) -> bool:
        """Send a key or modifier combo like 'Win+D', 'Alt+Tab', 'F5', 'RIGHT', 'B'."""
        parts = [p.strip().upper() for p in combo.replace(" ", "").split("+") if p.strip()]
        vks: List[int] = []
        for p in parts:
            if p in VK_MAP:
                vks.append(VK_MAP[p])
            elif len(p) == 1 and ("A" <= p <= "Z" or "0" <= p <= "9"):
                vks.append(ord(p))
            else:
                return False
        if not vks:
            return False
        events: List[INPUT] = []
        for vk in vks:
            events.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, dwFlags=0)))
        for vk in reversed(vks):
            events.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=vk, dwFlags=KEYEVENTF_KEYUP)))
        self._send(events)
        return True

    def type_text(self, text: str) -> None:
        """Type arbitrary Unicode text into the focused Windows application."""
        events: List[INPUT] = []
        for ch in text:
            if ch == "\n":
                events.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=VK_MAP["ENTER"], dwFlags=0)))
                events.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wVk=VK_MAP["ENTER"], dwFlags=KEYEVENTF_KEYUP)))
            else:
                code = ord(ch)
                events.append(INPUT(type=INPUT_KEYBOARD, ki=KEYBDINPUT(wScan=code, dwFlags=KEYEVENTF_UNICODE)))
                events.append(
                    INPUT(
                        type=INPUT_KEYBOARD,
                        ki=KEYBDINPUT(wScan=code, dwFlags=KEYEVENTF_UNICODE | KEYEVENTF_KEYUP),
                    )
                )
        self._send(events)
