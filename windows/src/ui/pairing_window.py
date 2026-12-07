"""Dark-themed, compact, resizable Tkinter companion window with QR pairing & BT audio."""

from __future__ import annotations

import tkinter as tk
from typing import Callable, Optional

import qrcode
from PIL import Image, ImageTk

from ..core.server import LinkCompanionServer


BG = "#151421"
SURFACE = "#201F30"
ELEVATED = "#2A283E"
BORDER = "#36344E"
PRIMARY = "#E11D8F"
SECONDARY = "#F59E0B"
GREEN = "#10B981"
TEXT = "#F8FAFC"
MUTED = "#A3ADC2"


class CompanionWindow:
    """User-space dark companion window (compact 2-column layout, freely resizable/maximizable)."""

    def __init__(
        self,
        root: tk.Tk,
        server: LinkCompanionServer,
        on_quit: Callable[[], None],
        on_bt_toggle: Optional[Callable[[], None]] = None,
    ) -> None:
        self.root = root
        self.server = server
        self._on_quit = on_quit
        self._on_bt_toggle = on_bt_toggle
        self._qr_photo: Optional[ImageTk.PhotoImage] = None

        self.root.title("Nexus — Windows 11 Companion")
        self.root.configure(bg=BG)
        self.root.geometry("760x500")
        self.root.minsize(640, 440)
        self.root.resizable(True, True)
        self.root.protocol("WM_DELETE_WINDOW", self.quit_app)

        self._build_ui()
        self._render_qr()
        self._tick_countdown()

    def _build_ui(self) -> None:
        # Top Header Bar
        header = tk.Frame(self.root, bg=BG, padx=20, pady=12)
        header.pack(fill="x")

        title_col = tk.Frame(header, bg=BG)
        title_col.pack(side="left", fill="x", expand=True)

        tk.Label(
            title_col,
            text="NEXUS COMPANION",
            font=("Segoe UI", 15, "bold"),
            fg=TEXT,
            bg=BG,
        ).pack(anchor="w")
        tk.Label(
            title_col,
            text="Private Local Wi-Fi Bridge • Zero Cloud • Non-Admin",
            font=("Segoe UI", 9),
            fg=MUTED,
            bg=BG,
        ).pack(anchor="w")

        # Main 2-Column Content Grid (expands cleanly when maximized)
        body = tk.Frame(self.root, bg=BG, padx=20, pady=4)
        body.pack(fill="both", expand=True)
        body.columnconfigure(0, weight=1, uniform="col")
        body.columnconfigure(1, weight=1, uniform="col")
        body.rowconfigure(0, weight=1)

        # LEFT COLUMN: QR Code & Pairing PIN
        qr_card = tk.Frame(
            body, bg=SURFACE, highlightbackground=PRIMARY, highlightthickness=1, padx=16, pady=14
        )
        qr_card.grid(row=0, column=0, sticky="nsew", padx=(0, 8), pady=(0, 8))

        tk.Label(
            qr_card,
            text="SCAN QR WITH NEXUS ON ANDROID",
            font=("Segoe UI", 10, "bold"),
            fg=TEXT,
            bg=SURFACE,
        ).pack()

        self.qr_label = tk.Label(qr_card, bg="#FFFFFF", bd=6, relief="flat")
        self.qr_label.pack(pady=10)

        self.pin_var = tk.StringVar(value="")
        tk.Label(
            qr_card,
            textvariable=self.pin_var,
            font=("Consolas", 14, "bold"),
            fg=SECONDARY,
            bg=SURFACE,
        ).pack()

        self.ttl_var = tk.StringVar(value="")
        tk.Label(
            qr_card,
            textvariable=self.ttl_var,
            font=("Segoe UI", 9),
            fg=MUTED,
            bg=SURFACE,
        ).pack(pady=(2, 10))

        tk.Button(
            qr_card,
            text="Refresh QR & Pairing PIN",
            command=self._refresh_qr,
            bg=PRIMARY,
            fg=TEXT,
            activebackground="#C0187A",
            activeforeground=TEXT,
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=16,
            pady=7,
            cursor="hand2",
        ).pack()

        # RIGHT COLUMN: Status, Permissions, Bluetooth Audio
        right_col = tk.Frame(body, bg=BG)
        right_col.grid(row=0, column=1, sticky="nsew", padx=(8, 0), pady=(0, 8))

        # Status Card
        status_card = tk.Frame(
            right_col, bg=SURFACE, highlightbackground=BORDER, highlightthickness=1, padx=14, pady=10
        )
        status_card.pack(fill="x", pady=(0, 10))

        self.status_var = tk.StringVar(value="Starting encrypted LAN server...")
        tk.Label(
            status_card,
            textvariable=self.status_var,
            font=("Segoe UI", 10, "bold"),
            fg=GREEN,
            bg=SURFACE,
            wraplength=310,
            justify="left",
        ).pack(anchor="w")

        tk.Label(
            status_card,
            text=f"LAN: {self.server.lan_ip}:{self.server.config.tcp_port} (TLS) / {self.server.config.udp_port} (UDP)",
            font=("Consolas", 9),
            fg=SECONDARY,
            bg=SURFACE,
        ).pack(anchor="w", pady=(4, 0))

        fp_short = self.server.fingerprint[:34] + "..."
        tk.Label(
            status_card,
            text=fp_short,
            font=("Consolas", 8),
            fg=MUTED,
            bg=SURFACE,
        ).pack(anchor="w", pady=(2, 0))

        # Permissions Card
        perm_card = tk.Frame(
            right_col, bg=SURFACE, highlightbackground=BORDER, highlightthickness=1, padx=14, pady=10
        )
        perm_card.pack(fill="x", pady=(0, 10))

        tk.Label(
            perm_card,
            text="LOCAL PERMISSIONS",
            font=("Segoe UI", 9, "bold"),
            fg=MUTED,
            bg=SURFACE,
        ).pack(anchor="w", pady=(0, 4))

        perms = self.server.config.permissions
        self._add_toggle(perm_card, "Mouse, Keyboard & Laser Control", perms.allow_mouse_keyboard_control, "allow_mouse_keyboard_control")
        self._add_toggle(perm_card, "Media Session Controls", perms.allow_media_session_control, "allow_media_session_control")
        self._add_toggle(perm_card, "Clipboard Sync", perms.auto_sync_clipboard, "auto_sync_clipboard")
        self._add_toggle(perm_card, "Downloads & Folder File Bridge", perms.allow_file_system_access, "allow_file_system_access")

        # Bluetooth Phone Audio Speaker Card
        bt_card = tk.Frame(
            right_col, bg=SURFACE, highlightbackground=SECONDARY, highlightthickness=1, padx=14, pady=10
        )
        bt_card.pack(fill="x")

        self.bt_status_var = tk.StringVar(value="Phone Audio (Bluetooth Speaker): Ready")
        tk.Label(
            bt_card,
            textvariable=self.bt_status_var,
            font=("Segoe UI", 9, "bold"),
            fg=SECONDARY,
            bg=SURFACE,
            wraplength=310,
            justify="left",
        ).pack(anchor="w", pady=(0, 6))

        self.bt_btn = tk.Button(
            bt_card,
            text="🔊 Connect Phone Audio to Laptop Speakers",
            command=self._handle_bt_toggle,
            bg=ELEVATED,
            fg=TEXT,
            activebackground=PRIMARY,
            activeforeground=TEXT,
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=10,
            pady=7,
            cursor="hand2",
        )
        self.bt_btn.pack(fill="x")

        # Bottom Footer Bar
        footer = tk.Frame(self.root, bg=BG, padx=20, pady=10)
        footer.pack(fill="x")

        tk.Button(
            footer,
            text="Minimize",
            command=self.root.iconify,
            bg=ELEVATED,
            fg=TEXT,
            activebackground=BORDER,
            activeforeground=TEXT,
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=16,
            pady=7,
            cursor="hand2",
        ).pack(side="left", expand=True, fill="x", padx=(0, 6))

        tk.Button(
            footer,
            text="Quit Nexus",
            command=self.quit_app,
            bg="#3B1926",
            fg="#FCA5A5",
            activebackground="#581C2F",
            activeforeground="#FFFFFF",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=16,
            pady=7,
            cursor="hand2",
        ).pack(side="right", expand=True, fill="x", padx=(6, 0))

    def _add_toggle(self, parent: tk.Frame, label: str, initial: bool, attr: str) -> None:
        var = tk.BooleanVar(value=initial)

        def on_toggle() -> None:
            setattr(self.server.config.permissions, attr, bool(var.get()))
            self.server.config.save()

        cb = tk.Checkbutton(
            parent,
            text=label,
            variable=var,
            command=on_toggle,
            bg=SURFACE,
            fg=TEXT,
            selectcolor=ELEVATED,
            activebackground=SURFACE,
            activeforeground=TEXT,
            font=("Segoe UI", 9),
        )
        cb.pack(anchor="w")

    def set_status(self, message: str) -> None:
        self.root.after(0, lambda: self.status_var.set(message))

    def set_bt_state(self, connected: bool, message: str) -> None:
        def _apply() -> None:
            self.bt_status_var.set(message)
            if connected:
                self.bt_btn.configure(
                    text="🔇 Disconnect Phone Audio",
                    bg="#3B1926",
                    fg="#FCA5A5",
                )
            else:
                self.bt_btn.configure(
                    text="🔊 Connect Phone Audio to Laptop Speakers",
                    bg=ELEVATED,
                    fg=TEXT,
                )

        self.root.after(0, _apply)

    def _handle_bt_toggle(self) -> None:
        if self._on_bt_toggle:
            self._on_bt_toggle()

    def _render_qr(self) -> None:
        qr = qrcode.QRCode(border=2, box_size=6)
        qr.add_data(self.server.pairing.to_qr_json())
        qr.make(fit=True)
        img = qr.make_image(fill_color="#151421", back_color="#FFFFFF").convert("RGB")
        img = img.resize((190, 190), Image.Resampling.NEAREST)
        self._qr_photo = ImageTk.PhotoImage(img)
        self.qr_label.configure(image=self._qr_photo)
        self.pin_var.set(f"PIN: {self.server.pairing.pin}")

    def _refresh_qr(self) -> None:
        self.server.refresh_pairing()
        self._render_qr()

    def _tick_countdown(self) -> None:
        if self.root.state() in ("withdrawn", "iconic"):
            self.root.after(2000, self._tick_countdown)
            return
        rem = self.server.pairing.remaining_seconds()
        if rem > 0:
            self.ttl_var.set(f"Ephemeral token expires in {rem}s")
        else:
            self.ttl_var.set("Token expired — click Refresh QR to pair a new phone")
        self.root.after(1000, self._tick_countdown)

    def show_window(self) -> None:
        self.root.after(0, self._restore_window)

    def _restore_window(self) -> None:
        self.root.deiconify()
        self.root.lift()
        self.root.focus_force()
        self._tick_countdown()

    def refresh_qr_async(self) -> None:
        self.root.after(0, self._refresh_qr)

    def quit_app(self) -> None:
        self._on_quit()
        self.root.after(0, self.root.destroy)
