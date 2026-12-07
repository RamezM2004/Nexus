"""Main entrypoint for the Nexus Windows 11 Companion (Zero-Lag Native App)."""

from __future__ import annotations

import asyncio
import ctypes
import threading
import tkinter as tk
from tkinter import messagebox

from .core.server import LinkCompanionServer
from .modules.bt_audio_sink import BtAudioSinkManager
from .modules.laser_overlay import LaserOverlay
from .ui.pairing_window import CompanionWindow


ERROR_ALREADY_EXISTS = 183


def _acquire_single_instance_mutex() -> object | None:
    """Prevent accidental duplicate Nexus instances fighting over LAN ports."""
    try:
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        handle = kernel32.CreateMutexW(None, False, "Local\\NexusCompanionSingleInstance")
        if ctypes.get_last_error() == ERROR_ALREADY_EXISTS:
            return None
        return handle
    except Exception:
        return True


def main() -> None:
    mutex = _acquire_single_instance_mutex()
    if mutex is None:
        tmp = tk.Tk()
        tmp.withdraw()
        messagebox.showinfo(
            "Nexus Already Running",
            "Nexus Companion is already running on your taskbar.",
        )
        tmp.destroy()
        return

    root = tk.Tk()
    overlay = LaserOverlay(root)

    loop = asyncio.new_event_loop()
    window_ref: list[CompanionWindow] = []

    def on_status(msg: str) -> None:
        if window_ref:
            window_ref[0].set_status(msg)

    bt_audio = BtAudioSinkManager(on_status=on_status)

    def toggle_bt_audio() -> None:
        async def _do() -> None:
            if bt_audio.is_connected:
                await bt_audio.disconnect()
                if window_ref:
                    window_ref[0].set_bt_state(False, "Phone Audio (Bluetooth Speaker): Disconnected")
            else:
                if window_ref:
                    window_ref[0].set_bt_state(False, "Connecting to paired phone audio…")
                ok, msg = await bt_audio.connect()
                if window_ref:
                    window_ref[0].set_bt_state(ok, msg)

        if loop.is_running():
            asyncio.run_coroutine_threadsafe(_do(), loop)

    def sync_bt_ui(connected: bool, msg: str) -> None:
        if window_ref:
            window_ref[0].set_bt_state(connected, msg)

    server = LinkCompanionServer(
        bt_audio=bt_audio,
        on_bt_ui_sync=sync_bt_ui,
        on_status_change=on_status,
        on_laser_update=overlay.update_pointer,
        on_laser_mode=overlay.set_mode,
    )

    def run_server() -> None:
        asyncio.set_event_loop(loop)
        loop.run_until_complete(server.start())
        loop.run_forever()

    def shutdown() -> None:
        if loop.is_running():
            try:
                asyncio.run_coroutine_threadsafe(bt_audio.disconnect(), loop).result(timeout=2)
            except Exception:
                pass
            fut = asyncio.run_coroutine_threadsafe(server.stop(), loop)
            try:
                fut.result(timeout=2)
            except Exception:
                pass
            loop.call_soon_threadsafe(loop.stop)

    window = CompanionWindow(
        root=root,
        server=server,
        on_quit=shutdown,
        on_bt_toggle=toggle_bt_audio,
    )
    window_ref.append(window)

    # Start encrypted LAN server in background thread (0% idle CPU)
    threading.Thread(target=run_server, daemon=True).start()

    root.mainloop()


if __name__ == "__main__":
    main()
