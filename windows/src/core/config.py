"""User-space configuration and folder sandboxing for Link Windows Companion."""

from __future__ import annotations

import ipaddress
import json
import os
import socket
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Dict, List


APP_DATA_DIR = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "LinkCompanion"
CERTS_DIR = APP_DATA_DIR / "certs"
CONFIG_FILE = APP_DATA_DIR / "config.json"


@dataclass
class PermissionSettings:
    allow_file_system_access: bool = True
    allow_mouse_keyboard_control: bool = True
    allow_media_session_control: bool = True
    auto_sync_clipboard: bool = True


@dataclass
class SharedFolderConfig:
    id: str
    name: str
    path: str


@dataclass
class TrustedDevice:
    device_id: str
    device_name: str
    session_key_hex: str
    paired_at_iso: str


@dataclass
class CompanionConfig:
    device_name: str = field(default_factory=socket.gethostname)
    tcp_port: int = 9443
    udp_port: int = 9444
    permissions: PermissionSettings = field(default_factory=PermissionSettings)
    shared_folders: List[SharedFolderConfig] = field(default_factory=list)
    trusted_devices: Dict[str, TrustedDevice] = field(default_factory=dict)

    @classmethod
    def default_shared_folders(cls) -> List[SharedFolderConfig]:
        home = Path.home()
        # Downloads is always first so phone-to-PC transfers land in Downloads on every device.
        candidates = [
            ("folder_downloads", "Downloads", home / "Downloads"),
            ("folder_desktop", "Desktop", home / "Desktop"),
            ("folder_pictures", "Pictures", home / "Pictures"),
            ("folder_documents", "Documents", home / "Documents"),
        ]
        folders: List[SharedFolderConfig] = []
        for fid, name, p in candidates:
            if p.exists() and p.is_dir():
                folders.append(SharedFolderConfig(id=fid, name=name, path=str(p.resolve())))
        return folders

    @classmethod
    def load(cls, path: Path = CONFIG_FILE) -> "CompanionConfig":
        APP_DATA_DIR.mkdir(parents=True, exist_ok=True)
        CERTS_DIR.mkdir(parents=True, exist_ok=True)
        if not path.exists():
            cfg = cls(shared_folders=cls.default_shared_folders())
            cfg.save(path)
            return cfg
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
            perms = PermissionSettings(**raw.get("permissions", {}))
            folders = [SharedFolderConfig(**f) for f in raw.get("shared_folders", [])]
            if not folders:
                folders = cls.default_shared_folders()
            trusted = {
                k: TrustedDevice(**v) for k, v in raw.get("trusted_devices", {}).items()
            }
            return cls(
                device_name=raw.get("device_name", socket.gethostname()),
                tcp_port=int(raw.get("tcp_port", 9443)),
                udp_port=int(raw.get("udp_port", 9444)),
                permissions=perms,
                shared_folders=folders,
                trusted_devices=trusted,
            )
        except Exception:
            cfg = cls(shared_folders=cls.default_shared_folders())
            cfg.save(path)
            return cfg

    def save(self, path: Path = CONFIG_FILE) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "device_name": self.device_name,
            "tcp_port": self.tcp_port,
            "udp_port": self.udp_port,
            "permissions": asdict(self.permissions),
            "shared_folders": [asdict(f) for f in self.shared_folders],
            "trusted_devices": {k: asdict(v) for k, v in self.trusted_devices.items()},
        }
        path.write_text(json.dumps(payload, indent=2), encoding="utf-8")


def is_private_lan_ip(ip_str: str) -> bool:
    """Return True strictly for RFC-1918 private IPv4 or loopback addresses."""
    try:
        ip = ipaddress.ip_address(ip_str)
        return ip.version == 4 and (ip.is_private or ip.is_loopback) and not ip.is_link_local
    except ValueError:
        return False


def detect_lan_ip() -> str:
    """Detect the active local Wi-Fi/LAN IPv4 address without sending external packets."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))
            candidate = s.getsockname()[0]
            if is_private_lan_ip(candidate) and not candidate.startswith("127."):
                return candidate
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if is_private_lan_ip(ip) and not ip.startswith("127."):
                return ip
    except OSError:
        pass
    return "127.0.0.1"
