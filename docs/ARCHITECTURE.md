# Link — System Architecture Specification

**Document Version:** 2.0.0  
**Target Platform:** Android (Client + Home Screen Widget) & Windows 11 (Host Companion)  
**Security Model:** Local LAN Zero-Trust • Mutual TLS 1.3 • Ephemeral QR Cryptographic Pairing  

---

## 1. System Overview & Core Philosophy

**Link** is an air-gapped, zero-cloud companion bridge connecting an Android smartphone to a Windows 11 workstation across a shared local Wi-Fi network.

```
┌────────────────────────────────────────┐         Local Wi-Fi (LAN)         ┌────────────────────────────────────────┐
│             Android Client             │                                   │          Windows 11 Companion          │
│   (Kotlin / Jetpack Compose / Glance)  │                                   │      (Python 3.12 Daemon / Tray)       │
│                                        │                                   │                                        │
│  ┌──────────────────────────────────┐  │       Encrypted TLS 1.3 TCP       │  ┌──────────────────────────────────┐  │
│  │   LinkCompanionGateway Interface │  │ ◀───────────────────────────────▶ │  │    AsyncIO TLS Control Server    │  │
│  │   • QR Pairing & Cert Pinning    │  │       (RPC, Files, Clipboard)     │  │    • Ephemeral QR / PIN Auth     │  │
│  │   • File Transfers               │  │                                   │  │    • File System Service         │  │
│  │   • Keystroke & Shortcuts        │  │                                   │  │    • SMTC Media Manager          │  │
│  │   • Media Session Telemetry      │  │                                   │  │    • Clipboard Sync Daemon       │  │
│  │   • Clipboard Sync               │  │                                   │  │    • Presentation Key Handler    │  │
│  └──────────────────────────────────┘  │                                   │  └──────────────────────────────────┘  │
│                   ▲                    │                                   │                                        │
│  ┌────────────────┴─────────────────┐  │       Fast Datagrams (UDP)        │  ┌──────────────────────────────────┐  │
│  │  Home Screen Widget (Glance)     │  │ ────────────────────────────────▶ │  │    Input Injection & Laser Engine│  │
│  │  • Media Play/Pause/Next/Mute    │  │       (Low Latency < 4 ms)        │  │    • Win32 SendInput (Non-admin) │  │
│  │  • 1-Tap Push Clipboard          │  │                                   │  │    • Transparent Click-thru OSD  │  │
│  │  • Deep-Links (Trackpad / Laser) │  │                                   │  │                                  │  │
│  └──────────────────────────────────┘  │                                   │  └──────────────────────────────────┘  │
└────────────────────────────────────────┘                                   └────────────────────────────────────────┘
```

### Key Architectural Tenets
1. **Zero External Dependencies:** No Firebase, no cloud relays, no account creation, no analytics.
2. **Standard User Privilege (Non-Admin):** Operates entirely in Windows User Space. No driver installations, no registry edits, and no Windows system services.
3. **No Bluetooth:** Completely avoids Bluetooth stack and permission hurdles by running over standard Wi-Fi LAN sockets.
4. **Clean Decoupling:** The Android UI and Home Screen Widget interact only with `LinkCompanionGateway` and a shared local session service.

---

## 2. Dual-Channel Network Transport Layer

To achieve both **ultra-low latency** for pointer controls and **reliable integrity** for files and clipboard data, Link employs a hybrid dual-channel network transport:

### 2.1 Channel 1: Authenticated TCP Control Stream (`Port 9443`)
- **Protocol:** TLS 1.3 TCP stream with pinned workstation certificate.
- **Framing:** `[4-byte Big-Endian Length][UTF-8 JSON-RPC 2.0 Payload]`
- **Capabilities:**
  - `pairing.verify`: Exchange and validate ephemeral QR pairing token.
  - `fs.listFolders`, `fs.listFiles`: Read sanitized Windows user directories.
  - `fs.uploadChunk`, `fs.downloadChunk`: Stream chunked file bytes with SHA-256 verification.
  - `media.getPlaybackState`, `media.command`: Bi-directional Windows Media Session (SMTC) controls.
  - `clipboard.push`, `clipboard.pull`: Sync text snippets.
  - `keyboard.sendShortcut`: Inject `F5`, `Esc`, `B`, `W`, `Win+D`, `Alt+Tab`, etc.

### 2.2 Channel 2: High-Rate Datagram Channel (`Port 9444`)
- **Protocol:** UDP Datagrams (32-byte binary frame).
- **Frame Layout:**
  ```
  Offset   Size   Field          Description
  00..03   4B     Magic          0x4C494E4B ("LINK")
  04..07   4B     Sequence       Monotonic packet counter (replay protection)
  08..11   4B     Type           0x01: Mouse Move, 0x02: Laser Pos, 0x03: Click
  12..19   8B     Payload        Float32 X/DeltaX + Float32 Y/DeltaY
  20..31   12B    HMAC-Auth      Truncated HMAC-SHA256 using session key
  ```
- **Performance:** Bypasses TCP Nagle/delayed-ACK algorithms, targeting `< 4 ms` pointer responsiveness on Wi-Fi 6E.

---

## 3. Offline QR Code Pairing & Zero-Trust Security

QR pairing eliminates manual IP typing and prevents man-in-the-middle (MITM) attacks on local Wi-Fi networks — entirely offline with zero cloud servers.

### Pairing Flow
1. **Windows Companion** generates a self-signed ECDSA P-256 TLS certificate (stored in `%LOCALAPPDATA%\LinkCompanion\certs\`) and a short-lived 128-bit pairing token (valid for 120 seconds).
2. **Windows Companion** displays a QR code (and fallback 6-character PIN) containing a compact JSON payload:
   ```json
   {
     "v": 1,
     "host": "192.168.1.42",
     "tcp": 9443,
     "udp": 9444,
     "fp": "SHA256:9F4A2C81...52E1",
     "tok": "ephemeral-one-time-token"
   }
   ```
3. **Android Client** scans the QR code locally on-device using **CameraX + offline ZXing / ML Kit bundled barcode scanner** (no internet required, camera permission requested only when opening the scanner).
4. **Certificate Pinning:** Android opens a TLS 1.3 connection to `host:tcp`, verifies the server certificate's SHA-256 fingerprint matches `fp` from the QR code, and submits `tok`.
5. **Trust Persistence:** On success, Android stores the pinned fingerprint, host IP, and derived HMAC session key in Android `EncryptedSharedPreferences` / Keystore-backed `DataStore`. Subsequent reconnects require zero QR scanning unless trust is revoked.

### Security Rules
- **Private Subnet Binding:** Daemon accepts connections strictly from RFC-1918 LAN subnets (`192.168.0.0/16`, `10.0.0.0/8`, `172.16.0.0/12`) and rejects WAN traffic.
- **Sandboxed File Access:** Only user-whitelisted folders (`Desktop`, `Downloads`, `Pictures`, custom workspace folders) are exposed; path traversal (`..`) and root drive access (`C:\`) are rejected.
- **Granular Permission Enforcement:** The Windows daemon enforces the user's permission toggles (Files, Input Injection, Media, Clipboard) server-side as well as client-side.

---

## 4. Android Home Screen Widget — Operation Evaluation & Design

A Home Screen Widget (built with **Jetpack Glance** / `AppWidgetProvider`) lets Ramez trigger high-frequency laptop actions directly from the Samsung Galaxy home screen without unlocking into the full app.

### 4.1 Evaluation: Which Operations Fit the Home Screen Widget?

| Operation | Fit for Widget? | Rationale |
| :--- | :---: | :--- |
| **Connection Status + 1-Tap Reconnect** | **Excellent** | Instant glanceable telemetry (Online/Offline, laptop battery %, LAN IP) with one-tap reconnect. |
| **Media Play/Pause, Next, Prev, Mute** | **Excellent** | Highest-frequency phone-to-PC action (controlling YouTube Music / system audio from across the room) with zero fine-motor input needed. |
| **1-Tap Push Clipboard → Laptop** | **Excellent** | Single tap reads current phone clipboard and pushes it over TLS to Windows 11 (huge daily workflow win for links/OTP/code snippets). |
| **Deep-Link: Open XL Trackpad** | **Excellent** | One-tap jump straight into `RemoteControlScreen`, skipping the Home hub. |
| **Deep-Link: Open Presentation & Laser** | **Excellent** | One-tap jump straight into `PresentationScreen` before walking up to a projector. |
| **Quick Slide Advance (Prev / Next)** | **Good (Optional Mode)** | Useful during casual reviews, though active presenting is better inside `PresentationScreen` (with hardware volume keys + timer). |
| **Live Touchpad / Laser Pointer Drag** | **Poor (Do Not Include)** | Android `RemoteViews` / Glance widgets cannot capture continuous `ACTION_MOVE` drag streams; dragging scrolls home-screen launcher pages instead. |
| **File Browser / Multi-File Picker** | **Poor (Deep-Link Only)** | Requires Android's `OpenDocument` / `PickVisualMedia` Activity contracts; provide a 1-tap "Send File" shortcut button that opens `FileTransferScreen` instead. |
| **Full Keyboard Input** | **Poor (Do Not Include)** | Home screen widgets cannot reliably host interactive soft-keyboard `EditText` fields. |
| **QR Pairing & Security Settings** | **Poor (Do Not Include)** | Rare setup flow requiring CameraX viewfinder; belongs strictly inside `ConnectionSecurityScreen`. |

### 4.2 Recommended Widget Layouts (Jetpack Glance)

1. **Compact Bar (`4×1`):**
   ```
   ┌──────────────────────────────────────────────────────────┐
   │ ● WIN11  │  ⏮   ⏯   ⏭   🔇  │  📋 Push  │  🖱️  │  🎯  │
   └──────────────────────────────────────────────────────────┘
   ```
   *Status dot + Media transport + Push Clipboard + Trackpad & Presentation deep-links.*

2. **Command Card (`4×2`):**
   ```
   ┌──────────────────────────────────────────────────────────┐
   │ ● WIN11-WORKSTATION • 86% ⚡ • 4ms        [Reconnect ⟳]  │
   ├──────────────────────────────────────────────────────────┤
   │ 🎵 Midnight City — M83 (YouTube Music)    ⏮  ⏯  ⏭  🔇   │
   ├──────────────────────────────────────────────────────────┤
   │ [📋 Push Clip]  [🖱️ Trackpad]  [🎯 Slides]  [📁 File]    │
   └──────────────────────────────────────────────────────────┘
   ```
   *Matches the active Link theme palette (saved in DataStore) so the widget visually matches the app.*

### 4.3 Widget Execution Path
- **Direct LAN Actions** (`Play/Pause`, `Next`, `Prev`, `Mute`, `Push Clipboard`, `Reconnect`): Trigger a lightweight `ActionCallback` / `BroadcastReceiver` that sends a single authenticated TLS RPC command via `LinkCompanionGateway` (with a 2-second timeout) and refreshes widget state — no Activity launch required.
- **Deep-Link Actions** (`Trackpad`, `Presentation`, `Send File`): Launch `MainActivity` with an Intent extra (`EXTRA_START_SCREEN = LinkScreen.REMOTE | PRESENTATION | FILES`) so `LinkViewModel` navigates directly to the target screen.

---

## 5. Windows 11 Companion Architecture

```
Link/windows/
├── src/
│   ├── core/
│   │   ├── config.py           # User preferences & allowed folder whitelist
│   │   ├── crypto.py           # Self-signed ECDSA TLS cert, QR payload & HMAC
│   │   └── server.py           # AsyncIO TLS 1.3 TCP + UDP socket server
│   ├── modules/
│   │   ├── input_manager.py    # Win32 SendInput (Mouse, Wheel, Keys — Non-admin)
│   │   ├── laser_overlay.py    # Transparent click-through topmost OSD window
│   │   ├── media_manager.py    # Windows SMTC (winsdk / System Media Controls)
│   │   ├── clipboard_sync.py   # Windows Clipboard listener & injector
│   │   └── file_service.py     # Sandboxed chunked file reader/writer
│   ├── ui/
│   │   ├── tray.py             # System Tray icon & status menu
│   │   └── pairing_dialog.py   # QR code & 6-digit PIN window
│   └── main.py                 # Application bootstrap
└── start_companion.bat         # Double-click portable user-space launcher
```
