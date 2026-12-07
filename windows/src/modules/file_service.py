"""Strictly sandboxed LAN file service for whitelisted Windows user folders."""

from __future__ import annotations

import base64
import datetime
import hashlib
import os
import re
import subprocess
import time
from pathlib import Path
from typing import Dict, List

from ..core.config import SharedFolderConfig


MAX_SINGLE_CHUNK_BYTES = 512 * 1024  # 512 KB per JSON-RPC chunk
_ILLEGAL_WIN_CHARS = re.compile(r'[<>:"|?*\x00-\x1f]')


def _format_size(num_bytes: int) -> str:
    if num_bytes >= 1_000_000_000:
        return f"{num_bytes / 1_000_000_000:.1f} GB"
    if num_bytes >= 1_000_000:
        return f"{num_bytes / 1_000_000:.1f} MB"
    if num_bytes >= 1_000:
        return f"{num_bytes / 1_000:.1f} KB"
    return f"{num_bytes} B"


def _format_mtime(mtime: float) -> str:
    diff = max(0.0, time.time() - mtime)
    if diff < 60:
        return "Just now"
    if diff < 3600:
        return f"{int(diff // 60)}m ago"
    dt = datetime.datetime.fromtimestamp(mtime)
    today = datetime.date.today()
    if dt.date() == today:
        return dt.strftime("Today %H:%M")
    return dt.strftime("%d %b %H:%M")


def _classify_extension(name: str) -> str:
    ext = Path(name).suffix.lower()
    if ext in (".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif"):
        return "IMAGE"
    if ext == ".pdf":
        return "PDF"
    if ext in (".mp4", ".mkv", ".mov", ".avi"):
        return "VIDEO"
    if ext in (".zip", ".7z", ".rar", ".tar", ".gz"):
        return "ARCHIVE"
    if ext in (".py", ".kt", ".java", ".json", ".xml", ".js", ".ts", ".c", ".cpp"):
        return "CODE"
    return "DOC"


class SandboxedFileService:
    """Exposes ONLY explicitly whitelisted folders; blocks all path traversal."""

    def __init__(self, folders: List[SharedFolderConfig]) -> None:
        self._folders: Dict[str, SharedFolderConfig] = {f.id: f for f in folders}

    def _resolve_safe_path(self, folder_id: str, relative_name: str, sanitize: bool = False) -> Path:
        if not folder_id or folder_id == "default":
            folder = self._folders.get("folder_downloads") or next(iter(self._folders.values()), None)
        else:
            folder = self._folders.get(folder_id)
        if not folder:
            raise PermissionError(f"Folder '{folder_id}' is not whitelisted.")
        base = Path(folder.path).resolve()
        if "/" in relative_name or "\\" in relative_name or ".." in relative_name:
            raise PermissionError("Path traversal or nested path rejected by sandbox.")
        cleaned = _ILLEGAL_WIN_CHARS.sub("_", relative_name).strip() if sanitize else relative_name
        if not cleaned or cleaned in (".", ".."):
            raise PermissionError("Invalid filename rejected by sandbox.")
        target = (base / cleaned).resolve()
        if not target.is_relative_to(base):
            raise PermissionError("Resolved path escapes whitelisted folder.")
        return target

    def list_folders(self) -> List[Dict[str, object]]:
        result: List[Dict[str, object]] = []
        for f in self._folders.values():
            root = Path(f.path)
            if not root.exists():
                continue
            files_out = []
            total_bytes = 0
            try:
                all_files = [p for p in root.iterdir() if p.is_file()]
                entries = sorted(all_files, key=lambda p: p.stat().st_mtime, reverse=True)[:60]
            except OSError:
                all_files = []
                entries = []
            for p in entries:
                try:
                    st = p.stat()
                    total_bytes += st.st_size
                    files_out.append(
                        {
                            "id": f"{f.id}:{p.name}",
                            "name": p.name,
                            "sizeLabel": _format_size(st.st_size),
                            "sizeBytes": st.st_size,
                            "modifiedLabel": _format_mtime(st.st_mtime),
                            "fileType": _classify_extension(p.name),
                        }
                    )
                except OSError:
                    continue
            result.append(
                {
                    "id": f.id,
                    "name": f.name,
                    "windowsPath": f.path,
                    "itemCount": len(all_files),
                    "totalSizeLabel": _format_size(total_bytes),
                    "files": files_out,
                }
            )
        return result

    def write_chunk(
        self, folder_id: str, file_name: str, chunk_b64: str, append: bool = False
    ) -> Dict[str, object]:
        target = self._resolve_safe_path(folder_id, file_name, sanitize=True)
        raw = base64.b64decode(chunk_b64)
        if len(raw) > MAX_SINGLE_CHUNK_BYTES:
            raise ValueError("Chunk exceeds 512 KB limit.")
        mode = "ab" if append else "wb"
        with target.open(mode) as fh:
            fh.write(raw)
        disk_size = target.stat().st_size
        return {
            "ok": True,
            "savedName": target.name,
            "path": str(target),
            "bytesWritten": len(raw),
            "totalBytesOnDisk": disk_size,
            "sizeLabel": _format_size(disk_size),
        }

    def read_chunk(
        self, folder_id: str, file_name: str, offset: int = 0, length: int = MAX_SINGLE_CHUNK_BYTES
    ) -> Dict[str, object]:
        target = self._resolve_safe_path(folder_id, file_name)
        if not target.exists() or not target.is_file():
            raise FileNotFoundError(file_name)
        size = target.stat().st_size
        clamped_len = min(max(1, length), MAX_SINGLE_CHUNK_BYTES)
        with target.open("rb") as fh:
            fh.seek(max(0, offset))
            chunk = fh.read(clamped_len)
        return {
            "fileName": target.name,
            "totalSize": size,
            "offset": offset,
            "eof": (offset + len(chunk)) >= size,
            "chunkB64": base64.b64encode(chunk).decode("ascii"),
            "sha256": hashlib.sha256(chunk).hexdigest(),
        }

    def open_on_pc(self, folder_id: str, file_name: str, reveal_in_explorer: bool = True) -> Dict[str, object]:
        target = self._resolve_safe_path(folder_id, file_name)
        if not target.exists():
            raise FileNotFoundError(file_name)
        if reveal_in_explorer:
            subprocess.Popen(["explorer.exe", f"/select,{target}"])
        else:
            os.startfile(str(target))  # type: ignore[attr-defined]
        return {"ok": True, "path": str(target)}

    def delete_file(self, folder_id: str, file_name: str) -> Dict[str, object]:
        target = self._resolve_safe_path(folder_id, file_name)
        if not target.exists() or not target.is_file():
            raise FileNotFoundError(file_name)
        target.unlink()
        return {"ok": True, "deleted": file_name}
