"""AsyncIO Dual-Channel LAN Server (TLS 1.3 TCP JSON-RPC + HMAC UDP Input)."""

from __future__ import annotations

import asyncio
import datetime
import json
from pathlib import Path
import struct
from typing import Any, Callable, Dict, Optional

import psutil

from .config import CompanionConfig, TrustedDevice, detect_lan_ip, is_private_lan_ip
from .crypto import (
    PairingSession,
    UDP_TYPE_LASER_POS,
    UDP_TYPE_MOUSE_CLICK,
    UDP_TYPE_MOUSE_MOVE,
    UDP_TYPE_SCROLL,
    build_server_ssl_context,
    create_pairing_session,
    ensure_tls_certificate,
    generate_session_key,
    unpack_and_verify_udp_frame,
)
from ..modules.audio_receiver import AUDIO_TCP_PORT, AudioReceiverServer
from ..modules.bt_audio_sink import BtAudioSinkManager
from ..modules.clipboard_sync import get_clipboard_text, set_clipboard_text
from ..modules.file_service import SandboxedFileService
from ..modules.input_manager import InputManager
from ..modules.media_manager import MediaManager


HEADER_STRUCT = struct.Struct("!I")
MAX_RPC_FRAME_BYTES = 2 * 1024 * 1024  # 2 MB
DISCOVERY_UDP_PORT = 9445
DISCOVERY_MAGIC = b"NEXUS_DISCOVER"


class _DiscoveryProtocol(asyncio.DatagramProtocol):
    """Responds to local LAN discovery pings so friends never need to type an IP address."""

    def __init__(self, server: "LinkCompanionServer") -> None:
        self._server = server
        self._transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self._transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        if not is_private_lan_ip(addr[0]):
            return
        if data.strip() != DISCOVERY_MAGIC or not self._transport:
            return
        reply = json.dumps(
            {
                "v": 1,
                "name": self._server.config.device_name,
                "host": self._server.lan_ip,
                "tcp": self._server.config.tcp_port,
                "udp": self._server.config.udp_port,
            },
            separators=(",", ":"),
        ).encode("utf-8")
        self._transport.sendto(reply, addr)


class _UdpInputProtocol(asyncio.DatagramProtocol):
    def __init__(self, server: "LinkCompanionServer") -> None:
        self._server = server

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        self._server.handle_udp_datagram(data, addr[0])


class LinkCompanionServer:
    """Local-LAN-only encrypted companion server for Windows 11."""

    def __init__(
        self,
        config: Optional[CompanionConfig] = None,
        config_path: Optional[Path] = None,
        bind_host: Optional[str] = None,
        dry_run_input: bool = False,
        bt_audio: Optional[BtAudioSinkManager] = None,
        on_bt_ui_sync: Optional[Callable[[bool, str], None]] = None,
        on_status_change: Optional[Callable[[str], None]] = None,
        on_laser_update: Optional[Callable[[float, float, bool], None]] = None,
        on_laser_mode: Optional[Callable[[str, float], None]] = None,
    ) -> None:
        self.config = config or CompanionConfig.load()
        self._config_path = config_path
        self.lan_ip = bind_host or detect_lan_ip()
        self.cert_path, self.key_path, self.fingerprint = ensure_tls_certificate(
            host_ip=self.lan_ip
        )
        self.ssl_context = build_server_ssl_context(self.cert_path, self.key_path)
        self.pairing: PairingSession = create_pairing_session(
            self.lan_ip, self.config.tcp_port, self.config.udp_port, self.fingerprint
        )

        self.input_manager = InputManager(dry_run=dry_run_input)
        self.media_manager = MediaManager(self.input_manager)
        self.file_service = SandboxedFileService(self.config.shared_folders)
        self.bt_audio = bt_audio
        self._on_bt_ui_sync = on_bt_ui_sync

        self._on_status_change = on_status_change
        self._on_laser_update = on_laser_update
        self._on_laser_mode = on_laser_mode

        self._active_session_key: Optional[bytes] = None
        self._active_device_name: Optional[str] = None
        self._last_udp_seq: int = 0
        self._tcp_server: Optional[asyncio.base_events.Server] = None
        self._udp_transport: Optional[asyncio.DatagramTransport] = None
        self._discovery_transport: Optional[asyncio.DatagramTransport] = None
        self._audio_server = AudioReceiverServer(
            get_session_key=lambda: self._active_session_key,
            on_status=self._notify_status,
        )

    def refresh_pairing(self) -> PairingSession:
        self.pairing = create_pairing_session(
            self.lan_ip, self.config.tcp_port, self.config.udp_port, self.fingerprint
        )
        return self.pairing

    def _notify_status(self, msg: str) -> None:
        if self._on_status_change:
            self._on_status_change(msg)

    async def start(self) -> None:
        loop = asyncio.get_running_loop()
        # Bind to detected LAN IP (or 0.0.0.0 with strict RFC-1918 peer check)
        listen_host = self.lan_ip if self.lan_ip == "127.0.0.1" else "0.0.0.0"
        self._tcp_server = await asyncio.start_server(
            self._handle_tcp_client,
            host=listen_host,
            port=self.config.tcp_port,
            ssl=self.ssl_context,
        )
        self._udp_transport, _ = await loop.create_datagram_endpoint(
            lambda: _UdpInputProtocol(self),
            local_addr=(listen_host, self.config.udp_port),
        )
        try:
            self._discovery_transport, _ = await loop.create_datagram_endpoint(
                lambda: _DiscoveryProtocol(self),
                local_addr=(listen_host, DISCOVERY_UDP_PORT),
            )
        except OSError:
            self._discovery_transport = None
        try:
            if self.config.tcp_port == 9443:
                await self._audio_server.start(listen_host=listen_host, port=AUDIO_TCP_PORT)
        except OSError:
            pass
        self._notify_status(
            f"Listening on {self.lan_ip}:{self.config.tcp_port} (TLS) / {self.config.udp_port} (UDP)"
        )

    async def stop(self) -> None:
        await self._audio_server.stop()
        if self._discovery_transport:
            self._discovery_transport.close()
            self._discovery_transport = None
        if self._udp_transport:
            self._udp_transport.close()
            self._udp_transport = None
        if self._tcp_server:
            self._tcp_server.close()
            await self._tcp_server.wait_closed()
            self._tcp_server = None
        self._notify_status("Server stopped")

    def handle_udp_datagram(self, data: bytes, peer_ip: str) -> None:
        if not is_private_lan_ip(peer_ip):
            return
        if not self._active_session_key or not self.config.permissions.allow_mouse_keyboard_control:
            return
        parsed = unpack_and_verify_udp_frame(data, self._active_session_key, self._last_udp_seq)
        if not parsed:
            return
        seq, frame_type, x, y = parsed
        self._last_udp_seq = seq

        if frame_type == UDP_TYPE_MOUSE_MOVE:
            self.input_manager.move_mouse_relative(x, y)
        elif frame_type == UDP_TYPE_SCROLL:
            self.input_manager.scroll_vertical(y)
        elif frame_type == UDP_TYPE_MOUSE_CLICK:
            btn_map = {1: "LEFT_CLICK", 2: "RIGHT_CLICK", 3: "MIDDLE_CLICK", 4: "DOUBLE_CLICK"}
            btn = btn_map.get(int(round(x)))
            if btn:
                self.input_manager.click(btn)
        elif frame_type == UDP_TYPE_LASER_POS:
            if self._on_laser_update:
                active = x >= 0.0 and y >= 0.0
                self._on_laser_update(x, y, active)

    async def _handle_tcp_client(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        peer = writer.get_extra_info("peername")
        peer_ip = peer[0] if peer else ""
        if not is_private_lan_ip(peer_ip):
            writer.close()
            await writer.wait_closed()
            return

        authenticated = False
        try:
            while True:
                header = await reader.readexactly(HEADER_STRUCT.size)
                (length,) = HEADER_STRUCT.unpack(header)
                if length == 0 or length > MAX_RPC_FRAME_BYTES:
                    break
                raw = await reader.readexactly(length)
                req = json.loads(raw.decode("utf-8"))
                resp, newly_authed = await self._dispatch_rpc_async(req, authenticated)
                if newly_authed:
                    authenticated = True
                encoded = json.dumps(resp, separators=(",", ":")).encode("utf-8")
                writer.write(HEADER_STRUCT.pack(len(encoded)) + encoded)
                await writer.drain()
        except (asyncio.IncompleteReadError, ConnectionResetError, json.JSONDecodeError):
            pass
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            if authenticated:
                self._notify_status(f"Disconnected ({peer_ip})")

    def _get_telemetry(self) -> Dict[str, Any]:
        batt = psutil.sensors_battery()
        media = self.media_manager.get_state()
        return {
            "deviceName": self.config.device_name,
            "ipAddress": f"{self.lan_ip}:{self.config.tcp_port}",
            "udpPort": self.config.udp_port,
            "tlsFingerprint": self.fingerprint,
            "laptopBatteryPercent": int(batt.percent) if batt else 100,
            "isCharging": bool(batt.power_plugged) if batt else True,
            "volumeLevel": media.get("volumeLevel", 0.65),
            "isMuted": media.get("isMuted", False),
            "audioOutputDevice": media.get("audioOutputDevice", "Windows Speakers"),
            "btConnected": bool(self.bt_audio and self.bt_audio.is_connected),
            "btDeviceName": (self.bt_audio.connected_name or "") if self.bt_audio else "",
        }

    async def _build_bt_status(self) -> Dict[str, Any]:
        if not self.bt_audio:
            return {"connected": False, "deviceName": "", "pairedDevices": []}
        devs = await self.bt_audio.list_devices()
        paired_names = [d.name for d in devs]
        active_name = self.bt_audio.connected_name or (paired_names[0] if paired_names else "")
        return {
            "connected": self.bt_audio.is_connected,
            "deviceName": active_name,
            "pairedDevices": paired_names,
        }

    async def _dispatch_rpc_async(
        self, req: Dict[str, Any], authenticated: bool
    ) -> tuple[Dict[str, Any], bool]:
        req_id = req.get("id")
        method = str(req.get("method", ""))
        params = req.get("params") or {}

        def ok(result: Any, authed: bool = False) -> tuple[Dict[str, Any], bool]:
            return {"jsonrpc": "2.0", "id": req_id, "result": result}, authed

        def err(code: int, message: str) -> tuple[Dict[str, Any], bool]:
            return {"jsonrpc": "2.0", "id": req_id, "error": {"code": code, "message": message}}, False

        # Pairing / authentication methods (allowed before auth)
        if method == "pairing.verify":
            token = str(params.get("token", ""))
            pin = str(params.get("pin", "")).strip().upper()
            device_id = str(params.get("deviceId", "android-device"))
            device_name = str(params.get("deviceName", "Android Phone"))

            if self.pairing.is_expired():
                return err(401, "Pairing QR/PIN expired. Refresh on Windows companion.")
            if token != self.pairing.token and pin != self.pairing.pin:
                return err(403, "Invalid pairing token or PIN.")

            session_key = generate_session_key()
            self._active_session_key = session_key
            self._active_device_name = device_name
            self._last_udp_seq = 0
            self.config.trusted_devices[device_id] = TrustedDevice(
                device_id=device_id,
                device_name=device_name,
                session_key_hex=session_key.hex(),
                paired_at_iso=datetime.datetime.now(datetime.timezone.utc).isoformat(),
            )
            if self._config_path is not None:
                self.config.save(self._config_path)
            else:
                self.config.save()
            self._notify_status(f"Paired & Connected: {device_name}")
            return ok(
                {
                    "sessionKeyHex": session_key.hex(),
                    "telemetry": self._get_telemetry(),
                },
                authed=True,
            )

        if method == "session.resume":
            device_id = str(params.get("deviceId", ""))
            session_key_hex = str(params.get("sessionKeyHex", ""))
            trusted = self.config.trusted_devices.get(device_id)
            if not trusted or trusted.session_key_hex != session_key_hex:
                return err(403, "Unknown or revoked device session.")
            self._active_session_key = bytes.fromhex(trusted.session_key_hex)
            self._active_device_name = trusted.device_name
            self._last_udp_seq = 0
            self._notify_status(f"Connected: {trusted.device_name}")
            return ok({"telemetry": self._get_telemetry()}, authed=True)

        if not authenticated:
            return err(401, "Authentication required.")

        # Authenticated methods
        if method == "system.ping":
            return ok({"pong": True, "telemetry": self._get_telemetry()})

        if method == "keyboard.shortcut":
            if not self.config.permissions.allow_mouse_keyboard_control:
                return err(403, "Keyboard control disabled by user.")
            combo = str(params.get("combo", ""))
            sent = self.input_manager.send_shortcut(combo)
            return ok({"sent": sent, "combo": combo})

        if method == "keyboard.type":
            if not self.config.permissions.allow_mouse_keyboard_control:
                return err(403, "Keyboard control disabled by user.")
            text = str(params.get("text", ""))
            self.input_manager.type_text(text)
            return ok({"typed": len(text)})

        if method == "mouse.click":
            if not self.config.permissions.allow_mouse_keyboard_control:
                return err(403, "Mouse control disabled by user.")
            self.input_manager.click(str(params.get("button", "LEFT_CLICK")))
            return ok({"ok": True})

        if method == "presentation.laserMode":
            mode = str(params.get("mode", "LASER_DOT"))
            scale = float(params.get("scale", 1.2))
            if self._on_laser_mode:
                self._on_laser_mode(mode, scale)
            return ok({"mode": mode, "scale": scale})

        if method == "media.command":
            if not self.config.permissions.allow_media_session_control:
                return err(403, "Media control disabled by user.")
            state = self.media_manager.execute_command(
                str(params.get("action", "")), params.get("value")
            )
            state["bt"] = await self._build_bt_status()
            return ok(state)

        if method == "media.state":
            state = self.media_manager.get_state()
            state["bt"] = await self._build_bt_status()
            return ok(state)

        if method == "bluetooth.status":
            return ok(await self._build_bt_status())

        if method == "bluetooth.toggle":
            if not self.bt_audio:
                return err(501, "Bluetooth Audio module unavailable on host.")
            if self.bt_audio.is_connected:
                await self.bt_audio.disconnect()
                if self._on_bt_ui_sync:
                    self._on_bt_ui_sync(False, "Phone Audio (Bluetooth Speaker): Disconnected")
                st = await self._build_bt_status()
                st["message"] = "Bluetooth audio disconnected"
                return ok(st)
            else:
                success, msg = await self.bt_audio.connect()
                if self._on_bt_ui_sync:
                    self._on_bt_ui_sync(success, msg)
                st = await self._build_bt_status()
                st["message"] = msg
                return ok(st)

        if method == "clipboard.push":
            if not self.config.permissions.auto_sync_clipboard:
                return err(403, "Clipboard sync disabled by user.")
            text = str(params.get("text", ""))
            success = set_clipboard_text(text)
            return ok({"copied": success, "charCount": len(text)})

        if method == "clipboard.pull":
            if not self.config.permissions.auto_sync_clipboard:
                return err(403, "Clipboard sync disabled by user.")
            text = get_clipboard_text()
            return ok({"text": text, "charCount": len(text)})

        if method == "fs.listFolders":
            if not self.config.permissions.allow_file_system_access:
                return err(403, "File system access disabled by user.")
            return ok({"folders": self.file_service.list_folders()})

        if method == "fs.uploadChunk":
            if not self.config.permissions.allow_file_system_access:
                return err(403, "File system access disabled by user.")
            try:
                res = self.file_service.write_chunk(
                    str(params.get("folderId", "")),
                    str(params.get("fileName", "")),
                    str(params.get("chunkB64", "")),
                    bool(params.get("append", False)),
                )
                return ok(res)
            except (PermissionError, ValueError) as exc:
                return err(403, str(exc))

        if method == "fs.downloadChunk":
            if not self.config.permissions.allow_file_system_access:
                return err(403, "File system access disabled by user.")
            try:
                res = self.file_service.read_chunk(
                    str(params.get("folderId", "")),
                    str(params.get("fileName", "")),
                    int(params.get("offset", 0)),
                    int(params.get("length", 512 * 1024)),
                )
                return ok(res)
            except (PermissionError, FileNotFoundError) as exc:
                return err(404, str(exc))

        if method == "fs.openOnPc":
            if not self.config.permissions.allow_file_system_access:
                return err(403, "File system access disabled by user.")
            try:
                res = self.file_service.open_on_pc(
                    str(params.get("folderId", "")),
                    str(params.get("fileName", "")),
                    bool(params.get("reveal", True)),
                )
                return ok(res)
            except (PermissionError, FileNotFoundError) as exc:
                return err(404, str(exc))

        if method == "fs.deleteFile":
            if not self.config.permissions.allow_file_system_access:
                return err(403, "File system access disabled by user.")
            try:
                res = self.file_service.delete_file(
                    str(params.get("folderId", "")),
                    str(params.get("fileName", "")),
                )
                return ok(res)
            except (PermissionError, FileNotFoundError) as exc:
                return err(404, str(exc))

        return err(404, f"Unknown method: {method}")
