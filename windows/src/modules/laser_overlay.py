"""Transparent, click-through topmost Laser Dot & Fading Ink overlay for Windows 11."""

from __future__ import annotations

import ctypes
import time
import tkinter as tk
from typing import List, Optional, Tuple


GWL_EXSTYLE = -20
WS_EX_LAYERED = 0x00080000
WS_EX_TRANSPARENT = 0x00000020
WS_EX_TOPMOST = 0x00000008
TRANSPARENT_KEY = "#010101"
INK_TTL_SECONDS = 1.4  # Ink fades away cleanly 1.4s after drawing


class LaserOverlay:
    """Draws a crisp red laser dot, spotlight ring, or quick-fading ink trail over slides."""

    def __init__(self, root: tk.Tk) -> None:
        self._root = root
        self._win: Optional[tk.Toplevel] = None
        self._canvas: Optional[tk.Canvas] = None
        self._ink_points: List[Tuple[int, int, float]] = []
        self._mode = "LASER_DOT"
        self._scale = 1.0
        self._visible = False
        self._decay_scheduled = False

    def _ensure_window(self) -> None:
        if self._win is not None:
            return
        win = tk.Toplevel(self._root)
        win.overrideredirect(True)
        win.attributes("-topmost", True)
        win.attributes("-transparentcolor", TRANSPARENT_KEY)
        sw = win.winfo_screenwidth()
        sh = win.winfo_screenheight()
        win.geometry(f"{sw}x{sh}+0+0")
        win.configure(bg=TRANSPARENT_KEY)

        canvas = tk.Canvas(
            win, width=sw, height=sh, bg=TRANSPARENT_KEY, highlightthickness=0, bd=0
        )
        canvas.pack(fill="both", expand=True)
        win.update_idletasks()

        try:
            hwnd = ctypes.windll.user32.GetParent(win.winfo_id()) or win.winfo_id()
            style = ctypes.windll.user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
            ctypes.windll.user32.SetWindowLongW(
                hwnd, GWL_EXSTYLE, style | WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOPMOST
            )
        except Exception:
            pass

        win.withdraw()
        self._win = win
        self._canvas = canvas

    def set_mode(self, mode: str, scale: float = 1.0) -> None:
        self._mode = mode.upper()
        self._scale = max(0.5, min(2.5, scale))
        if self._mode != "HIGHLIGHT_PEN":
            self._ink_points.clear()

    def update_pointer(self, norm_x: float, norm_y: float, active: bool) -> None:
        self._root.after(0, self._draw_pointer, norm_x, norm_y, active)

    def _schedule_ink_decay(self) -> None:
        if self._decay_scheduled:
            return
        self._decay_scheduled = True
        self._root.after(70, self._tick_ink_decay)

    def _tick_ink_decay(self) -> None:
        self._decay_scheduled = False
        if not self._win or not self._canvas:
            return
        now = time.monotonic()
        self._ink_points = [pt for pt in self._ink_points if (now - pt[2]) <= INK_TTL_SECONDS]
        if not self._ink_points:
            self._canvas.delete("all")
            if self._visible:
                self._win.withdraw()
                self._visible = False
            return
        self._render_ink_segments(now)
        self._schedule_ink_decay()

    def _render_ink_segments(self, now: float) -> None:
        assert self._canvas is not None
        self._canvas.delete("all")
        if len(self._ink_points) < 2:
            return
        base_width = max(2, int(4 * self._scale))
        for i in range(1, len(self._ink_points)):
            x0, y0, _ = self._ink_points[i - 1]
            x1, y1, ts = self._ink_points[i]
            age = now - ts
            # Taper width & color as stroke expires
            life = max(0.0, 1.0 - (age / INK_TTL_SECONDS))
            w = max(1, int(base_width * life))
            color = "#FF2E63" if life > 0.45 else "#9B1D4E"
            self._canvas.create_line(x0, y0, x1, y1, fill=color, width=w, capstyle=tk.ROUND)

    def _draw_pointer(self, norm_x: float, norm_y: float, active: bool) -> None:
        self._ensure_window()
        assert self._win is not None and self._canvas is not None

        if not active:
            if self._mode == "HIGHLIGHT_PEN" and self._ink_points:
                self._schedule_ink_decay()
                return
            if self._visible:
                self._canvas.delete("all")
                self._win.withdraw()
                self._visible = False
            self._ink_points.clear()
            return

        if not self._visible:
            self._win.deiconify()
            self._visible = True

        sw = self._win.winfo_screenwidth()
        sh = self._win.winfo_screenheight()
        px = int(max(0.0, min(1.0, norm_x)) * sw)
        py = int(max(0.0, min(1.0, norm_y)) * sh)

        if self._mode == "SPOTLIGHT":
            self._canvas.delete("all")
            r = int(58 * self._scale)
            self._canvas.create_oval(px - r, py - r, px + r, py + r, outline="#F59E0B", width=4)
            self._canvas.create_oval(
                px - r - 5, py - r - 5, px + r + 5, py + r + 5, outline="#E11D8F", width=2
            )
        elif self._mode == "HIGHLIGHT_PEN":
            now = time.monotonic()
            self._ink_points.append((px, py, now))
            self._ink_points = [pt for pt in self._ink_points if (now - pt[2]) <= INK_TTL_SECONDS]
            self._render_ink_segments(now)
            self._schedule_ink_decay()
        else:
            # Crisp, compact red laser beam dot
            self._canvas.delete("all")
            r_halo = max(6, int(9 * self._scale))
            r_core = max(3, int(5 * self._scale))
            self._canvas.create_oval(
                px - r_halo, py - r_halo, px + r_halo, py + r_halo,
                outline="#FF1744", width=2, fill=""
            )
            self._canvas.create_oval(
                px - r_core, py - r_core, px + r_core, py + r_core,
                fill="#FF1744", outline="#FF8A80", width=1
            )
