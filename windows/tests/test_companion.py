"""Automated verification suite for Link Windows 11 Companion."""

from __future__ import annotations

import asyncio
import base64
import json
import ssl
import struct
from pathlib import Path

import pytest

from src.core.config import CompanionConfig, SharedFolderConfig, is_private_lan_ip
from src.core.crypto import (
    UDP_TYPE_MOUSE_MOVE,
    ensure_tls_certificate,
    generate_session_key,
    pack_udp_frame,
    unpack_and_verify_udp_frame,
)
from src.core.server import HEADER_STRUCT, LinkCompanionServer
from src.modules.file_service import SandboxedFileService


def test_private_lan_ip_filtering() -> None:
    assert is_private_lan_ip("192.168.1.42") is True
    assert is_private_lan_ip("10.0.0.15") is True
    assert is_private_lan_ip("172.16.5.9") is True
    assert is_private_lan_ip("127.0.0.1") is True
    assert is_private_lan_ip("8.8.8.8") is False
    assert is_private_lan_ip("1.1.1.1") is False
    assert is_private_lan_ip("not-an-ip") is False


def test_udp_hmac_and_replay_protection() -> None:
    key = generate_session_key()
    frame1 = pack_udp_frame(seq=1, frame_type=UDP_TYPE_MOUSE_MOVE, x=12.5, y=-4.0, session_key=key)
    assert len(frame1) == 32

    parsed = unpack_and_verify_udp_frame(frame1, key, last_seq=0)
    assert parsed is not None
    seq, ftype, x, y = parsed
    assert seq == 1
    assert ftype == UDP_TYPE_MOUSE_MOVE
    assert x == pytest.approx(12.5)
    assert y == pytest.approx(-4.0)

    # Replay of seq=1 must be rejected
    assert unpack_and_verify_udp_frame(frame1, key, last_seq=1) is None

    # Tampered payload must be rejected
    tampered = frame1[:-1] + bytes([frame1[-1] ^ 0xFF])
    assert unpack_and_verify_udp_frame(tampered, key, last_seq=0) is None


def test_file_service_sandbox_blocks_traversal(tmp_path: Path) -> None:
    allowed = tmp_path / "SharedDrop"
    allowed.mkdir()
    svc = SandboxedFileService([SharedFolderConfig(id="f1", name="Drop", path=str(allowed))])

    # Valid upload + download roundtrip
    payload = b"Link LAN Test Data 12345"
    b64 = base64.b64encode(payload).decode("ascii")
    res = svc.write_chunk("f1", "notes.txt", b64, append=False)
    assert res["ok"] is True

    dl = svc.read_chunk("f1", "notes.txt")
    assert base64.b64decode(dl["chunkB64"]) == payload
    assert dl["eof"] is True

    # Traversal attempts must raise PermissionError
    with pytest.raises(PermissionError):
        svc.write_chunk("f1", "../evil.txt", b64)
    with pytest.raises(PermissionError):
        svc.read_chunk("f1", r"..\..\Windows\win.ini")
    with pytest.raises(PermissionError):
        svc.read_chunk("unknown_folder", "notes.txt")


def test_tls_rpc_pairing_and_commands(tmp_path: Path) -> None:
    async def _run() -> None:
        drop = tmp_path / "Drop"
        drop.mkdir()
        cfg = CompanionConfig(
            device_name="TEST-WIN11",
            tcp_port=19443,
            udp_port=19444,
            shared_folders=[SharedFolderConfig(id="drop", name="Drop", path=str(drop))],
        )
        server = LinkCompanionServer(
            config=cfg,
            config_path=tmp_path / "test_config.json",
            bind_host="127.0.0.1",
            dry_run_input=True,
        )
        await server.start()
        try:
            qr_data = json.loads(server.pairing.to_qr_json())
            assert qr_data["tcp"] == 19443
            assert qr_data["fp"].startswith("SHA-256: ")

            client_ssl = ssl.create_default_context()
            client_ssl.check_hostname = False
            client_ssl.verify_mode = ssl.CERT_NONE

            reader, writer = await asyncio.open_connection("127.0.0.1", 19443, ssl=client_ssl)

            async def rpc(method: str, params: dict) -> dict:
                req = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode("utf-8")
                writer.write(HEADER_STRUCT.pack(len(req)) + req)
                await writer.drain()
                hdr = await reader.readexactly(4)
                (n,) = HEADER_STRUCT.unpack(hdr)
                body = await reader.readexactly(n)
                return json.loads(body.decode("utf-8"))

            # Unauthenticated ping must be rejected with 401
            unauth = await rpc("system.ping", {})
            assert unauth["error"]["code"] == 401

            # Pair using QR ephemeral token
            paired = await rpc(
                "pairing.verify",
                {"token": qr_data["tok"], "deviceId": "s24-test", "deviceName": "Galaxy S24"},
            )
            assert "result" in paired
            assert len(paired["result"]["sessionKeyHex"]) == 64

            # Authenticated ping & shortcut
            pong = await rpc("system.ping", {})
            assert pong["result"]["pong"] is True

            slide = await rpc("keyboard.shortcut", {"combo": "F5"})
            assert slide["result"]["sent"] is True

            folders = await rpc("fs.listFolders", {})
            assert len(folders["result"]["folders"]) == 1

            writer.close()
            await writer.wait_closed()
        finally:
            await server.stop()

    asyncio.run(_run())
