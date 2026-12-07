"""TLS 1.3 certificate management, ephemeral QR pairing tokens, and UDP HMAC frames."""

from __future__ import annotations

import datetime
import hashlib
import hmac
import ipaddress
import json
import secrets
import ssl
import struct
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Optional, Tuple

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from .config import CERTS_DIR


UDP_MAGIC = b"LINK"
UDP_FRAME_STRUCT = struct.Struct("!4sIIff12s")  # 32 bytes total
UDP_TYPE_MOUSE_MOVE = 0x01
UDP_TYPE_LASER_POS = 0x02
UDP_TYPE_MOUSE_CLICK = 0x03
UDP_TYPE_SCROLL = 0x04

PAIRING_TOKEN_TTL_SECONDS = 120


@dataclass
class PairingSession:
    token: str
    pin: str
    expires_at: float
    host_ip: str
    tcp_port: int
    udp_port: int
    fingerprint: str

    def is_expired(self) -> bool:
        return time.time() > self.expires_at

    def remaining_seconds(self) -> int:
        return max(0, int(self.expires_at - time.time()))

    def to_qr_json(self) -> str:
        return json.dumps(
            {
                "v": 1,
                "host": self.host_ip,
                "tcp": self.tcp_port,
                "udp": self.udp_port,
                "fp": self.fingerprint,
                "tok": self.token,
            },
            separators=(",", ":"),
        )


def ensure_tls_certificate(
    cert_dir: Path = CERTS_DIR, host_ip: str = "127.0.0.1"
) -> Tuple[Path, Path, str]:
    """Ensure a local self-signed ECDSA P-256 certificate exists; return (cert, key, SHA-256 fp)."""
    cert_dir.mkdir(parents=True, exist_ok=True)
    cert_path = cert_dir / "link_server.crt"
    key_path = cert_dir / "link_server.key"

    if not cert_path.exists() or not key_path.exists():
        private_key = ec.generate_private_key(ec.SECP256R1())
        subject = issuer = x509.Name(
            [
                x509.NameAttribute(NameOID.COMMON_NAME, "Link Windows 11 Companion"),
                x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Link Local LAN"),
            ]
        )
        san_entries = [
            x509.DNSName("localhost"),
            x509.IPAddress(ipaddress.ip_address("127.0.0.1")),
        ]
        try:
            san_entries.append(x509.IPAddress(ipaddress.ip_address(host_ip)))
        except ValueError:
            pass

        now = datetime.datetime.now(datetime.timezone.utc)
        cert = (
            x509.CertificateBuilder()
            .subject_name(subject)
            .issuer_name(issuer)
            .public_key(private_key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(minutes=5))
            .not_valid_after(now + datetime.timedelta(days=3650))
            .add_extension(x509.SubjectAlternativeName(san_entries), critical=False)
            .sign(private_key, hashes.SHA256())
        )

        key_path.write_bytes(
            private_key.private_bytes(
                encoding=serialization.Encoding.PEM,
                format=serialization.PrivateFormat.PKCS8,
                encryption_algorithm=serialization.NoEncryption(),
            )
        )
        cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))

    cert_obj = x509.load_pem_x509_certificate(cert_path.read_bytes())
    raw_fp = cert_obj.fingerprint(hashes.SHA256()).hex().upper()
    formatted_fp = ":".join(raw_fp[i : i + 2] for i in range(0, len(raw_fp), 2))
    return cert_path, key_path, f"SHA-256: {formatted_fp}"


def build_server_ssl_context(cert_path: Path, key_path: Path) -> ssl.SSLContext:
    """Create a TLS 1.3-preferring SSLContext for the local companion server."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(certfile=str(cert_path), keyfile=str(key_path))
    return ctx


def create_pairing_session(
    host_ip: str, tcp_port: int, udp_port: int, fingerprint: str
) -> PairingSession:
    token = secrets.token_urlsafe(18)
    digits = "".join(secrets.choice("0123456789") for _ in range(4))
    pin = f"NEXUS-{digits}"
    return PairingSession(
        token=token,
        pin=pin,
        expires_at=time.time() + PAIRING_TOKEN_TTL_SECONDS,
        host_ip=host_ip,
        tcp_port=tcp_port,
        udp_port=udp_port,
        fingerprint=fingerprint,
    )


def generate_session_key() -> bytes:
    return secrets.token_bytes(32)


def pack_udp_frame(
    seq: int, frame_type: int, x: float, y: float, session_key: bytes
) -> bytes:
    header_and_payload = struct.pack("!4sIIff", UDP_MAGIC, seq, frame_type, x, y)
    tag = hmac.new(session_key, header_and_payload, hashlib.sha256).digest()[:12]
    return header_and_payload + tag


def unpack_and_verify_udp_frame(
    data: bytes, session_key: bytes, last_seq: int
) -> Optional[Tuple[int, int, float, float]]:
    """Verify magic, HMAC-SHA256 tag, and monotonic sequence number."""
    if len(data) != UDP_FRAME_STRUCT.size:
        return None
    magic, seq, frame_type, x, y, tag = UDP_FRAME_STRUCT.unpack(data)
    if magic != UDP_MAGIC:
        return None
    if seq <= last_seq:
        return None
    expected_tag = hmac.new(session_key, data[:20], hashlib.sha256).digest()[:12]
    if not hmac.compare_digest(tag, expected_tag):
        return None
    return seq, frame_type, x, y
