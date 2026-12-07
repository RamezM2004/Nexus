# Nexus — Private Android-to-Windows 11 Companion

**Nexus** is a zero-cloud, local-Wi-Fi companion bridge connecting an Android smartphone to a Windows 11 laptop. Built with **Kotlin + Jetpack Compose** on Android and a **standalone user-space Python daemon** on Windows 11, Nexus delivers low-latency remote input, a live presentation laser & fading ink overlay, verified LAN file transfers, bidirectional clipboard sync, precision Windows master audio control, and a home screen quick-controls widget — with **no cloud relays, no accounts, no Windows drivers, and no administrator privileges**.

---

## Quick Download & Setup (No Coding Required)

Download the latest ready-to-run files from [**GitHub Releases (`v1.0.0`)**](https://github.com/RamezM2004/Nexus/releases):

| Platform | File | Setup |
| :--- | :--- | :--- |
| **Android (7.0+)** | `Nexus.apk` | Transfer to phone → tap to install (allow *Install unknown apps* once). |
| **Windows 11** | `Nexus.exe` | Double-click to run — no Python or installer needed. Click **Allow** on Windows Firewall once. |

### Connect in 3 Steps (Both on the Same Wi-Fi)
1. Open **`Nexus.exe`** on your Windows 11 laptop.
2. Open **Nexus** on your Android phone → tap the **Shield icon** (top-right).
3. Tap **Find PCs on Wi-Fi (No QR Needed)** → tap your PC → enter the 4-digit **`NEXUS-XXXX`** PIN shown on your laptop *(or tap **Scan Windows QR Code**)*.

---

## Key Features

* **Offline Cryptographic Pairing (QR Code or Wi-Fi Discovery + PIN):**
  * **1-Tap LAN Discovery (`UDP 9445`):** Broadcasts on the local subnet to find Nexus PCs on the same Wi-Fi without typing IP addresses.
  * **Offline QR Scanner (CameraX + ZXing):** Scans the PC's ephemeral 120-second QR payload and pins its self-signed **ECDSA P-256 TLS 1.3** certificate SHA-256 fingerprint locally.
  * **Manual-Only Trust:** Never auto-connects to unknown devices; connections are restricted strictly to RFC-1918 private LAN subnets.
* **XL Precision Multi-Touch Trackpad & Keyboard (`< 4 ms` UDP):**
  * 410dp multi-touch pad with scroll-lock ergonomics, dedicated vertical scroll strip, sensitivity slider, modifier keys (`Win`, `Ctrl`, `Alt`, `Shift`), quick desktop shortcuts, and full Unicode text injection via non-admin Win32 `SendInput`.
* **Presentation & Live Laser Pointer Stage:**
  * Circular presentation timer ring, slide counter, `F5` / Blackout (`B`) / Whiteout (`W`) toggles, and **blind hardware Volume-key slide navigation** (`Volume Up` = Next, `Volume Down` = Prev).
  * **Click-Through Windows Overlay:** Projects a crisp red **Laser Dot**, **Spotlight Ring**, or **1.4s Auto-Fading Ink Trail** directly over PowerPoint/PDF slides without blocking mouse clicks.
* **Precision Sound & Phone Audio Control:**
  * Exact 0–100% Windows Master Volume, Mute, and active output speaker sync via Windows CoreAudio (`pycaw`), with `-10% / -5% / Mute / +5% / +10%` steps and `25% / 50% / 75% / 100%` presets.
  * **Windows 11 Bluetooth Speaker Mode (`AudioPlaybackConnection`):** Live connection badge and 1-tap remote toggle to play phone audio through laptop speakers.
  * **Wi-Fi PCM Audio Stream (`TCP 9446`):** Optional low-latency 48 kHz stereo PCM audio streaming over local Wi-Fi.
* **Verified Sandboxed File Bridge:**
  * Chunked TLS upload from Android Photo/Document pickers directly into Windows **Downloads** (with exact on-disk verification, **`ON LAPTOP`** badge, and 1-tap **`Show on PC`** in Windows Explorer).
  * Chunked TLS download from whitelisted PC folders (`Downloads`, `Desktop`, `Pictures`, `Documents`) straight into Android's public **Downloads** (`MediaStore.Downloads`), plus folder search, refresh, open-on-PC, and 2-tap delete.
  * Strict server-side path-traversal blocking (`..`, separators, and non-whitelisted directories rejected).
* **Bidirectional Clipboard Sync:**
  * Push text from phone to Windows clipboard and pull Windows clipboard text (with automatic copy to Android's clipboard).
* **Android Home Screen Widget (`4×2`, resizable) & Theme Color Studio:**
  * 1-tap Ping, Media transport (`Prev`, `Play/Pause`, `Next`, `Mute`), Push Clipboard, and direct deep-links to Trackpad, Presentation/Laser, and Files.
  * 5 curated dark-velvet gradient themes + custom HSL hue sliders + AMOLED dark toggle persisted locally.

---

## Architecture Overview

Nexus uses a **dual-channel local-LAN architecture** to combine reliable integrity with sub-4 ms pointer responsiveness:

```text
Android Client (Kotlin / Jetpack Compose)          Windows 11 Companion (Python 3.12 / Nexus.exe)
─────────────────────────────────────────          ──────────────────────────────────────────────
  • TLS 1.3 TCP JSON-RPC (Port 9443)  ◀──────────▶   • AsyncIO TLS 1.3 Server + Cert Pinning
    (Pairing, Files, Clipboard, Media, Keys)           • SandboxedFileService / MediaManager (pycaw)
                                                       • BtAudioSinkManager (WinRT A2DP Sink)
  • HMAC-SHA256 UDP Frames (Port 9444) ──────────▶   • 32-byte Binary Input Engine (Replay-Protected)
    (Mouse Deltas, Scroll, Clicks, Laser X/Y)          • Win32 SendInput + Transparent Laser Overlay

  • LAN Subnet Discovery (Port 9445)  ◀──────────▶   • RFC-1918 Private Subnet Responder
  • Authenticated PCM Audio (Port 9446) ─────────▶   • sounddevice 48 kHz Stereo Output Receiver
```

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), [`docs/PROJECT_AUDIT.md`](docs/PROJECT_AUDIT.md), and [`docs/DEVELOPMENT_ROADMAP.md`](docs/DEVELOPMENT_ROADMAP.md) for full technical specifications.

---

## Project Structure

```text
Link/
├── app/                         # Android client (Kotlin, Jetpack Compose, Material 3)
│   └── src/main/java/com/example/
│       ├── audio/               # PhoneAudioStreamService (AudioPlaybackCapture)
│       ├── data/                # LanTransportClient (TLS 1.3 + UDP HMAC), LinkLocalPrefs
│       ├── model/               # Immutable UI & protocol state models
│       ├── ui/                  # 7 Compose screens, CameraX/ZXing QR scanner, Theme Studio
│       ├── viewmodel/           # LinkViewModel (UDF state & LAN orchestration)
│       └── widget/              # LinkQuickWidgetProvider (Home Screen Widget)
├── windows/                     # Windows 11 user-space companion (Python 3.12)
│   ├── src/
│   │   ├── core/                # config.py, crypto.py (ECDSA + HMAC), server.py (AsyncIO)
│   │   ├── modules/             # input_manager, laser_overlay, media_manager, bt_audio_sink,
│   │   │                        # audio_receiver, clipboard_sync, file_service
│   │   └── ui/                  # Resizable dark Tkinter companion window & icon generator
│   ├── tests/                   # Pytest suite (LAN filtering, HMAC replay, sandbox, TLS RPC)
│   └── nexus_entry.py           # PyInstaller entrypoint for standalone Nexus.exe
└── docs/                        # Audit report, system architecture & roadmap
```

---

## Build & Run

### 1. Android App (Kotlin / Gradle 9.3.1)
Requires Android Studio / JDK 17+ and Android SDK 36.1.
```powershell
.\gradlew.bat assembleDebug testDebugUnitTest
# Output APK: app\build\outputs\apk\debug\app-debug.apk
```

### 2. Windows 11 Companion (Python 3.12)
Runs strictly in user space (no admin privileges, no registry edits, no system services):
```powershell
cd windows
python -m venv .venv
.\.venv\Scripts\pip.exe install -r requirements.txt

# Run automated tests
.\.venv\Scripts\python.exe -m pytest -v

# Run from source
.\.venv\Scripts\python.exe -m src.main

# Or package standalone Nexus.exe (no Python required for end users)
.\.venv\Scripts\pyinstaller.exe --noconfirm --clean --onefile --windowed --icon=assets\nexus.ico --name=Nexus --hidden-import=pycaw.pycaw --hidden-import=comtypes --collect-all=_sounddevice_data --collect-all=winrt nexus_entry.py
```

---

## Security & Privacy Design

* **Zero Cloud / Zero Telemetry:** No Firebase, analytics, or external servers — all traffic stays inside your local Wi-Fi subnet.
* **Certificate Pinning + Replay Protection:** TLS 1.3 SHA-256 certificate pinning on TCP; 32-byte UDP input packets authenticated with truncated HMAC-SHA256 and monotonic sequence numbers.
* **Folder Sandboxing:** Only explicitly whitelisted user folders are exposed; path traversal attempts (`..`, absolute paths, illegal characters) are rejected server-side.
* **User-Space Only:** Zero kernel drivers, zero registry modifications, zero UAC elevation.

---

## Author

Built by **Ramez Al-Masadeh** — Mechatronics Engineering student (GJU / THWS Schweinfurt).
