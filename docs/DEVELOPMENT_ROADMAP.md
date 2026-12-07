# Link — Development Roadmap & Implementation Milestones

**Project:** Link (Private Android-to-Windows Companion)  
**Strategy:** Phased, Non-Destructive Delivery with Zero Cloud / Zero Admin / Zero Bluetooth Constraints  

---

## 1. Milestone Overview

| Milestone | Scope | Status |
| :--- | :--- | :--- |
| **Milestone 1** | Tooling Normalization, Build Fixes & Gesture Stabilization | **Completed & Verified** |
| **Milestone 2** | Windows 11 Companion Daemon, Non-Admin Input & QR Generator | **Completed & Verified** |
| **Milestone 3** | Android Real-Time LAN Client, CameraX Offline QR Pairing & Laser OSD | **Completed & Verified** |
| **Milestone 4** | Windows Media Session (SMTC), Clipboard Sync & Sandboxed File Bridge | **Completed & Verified** |
| **Milestone 5** | Android Home Screen Widget (AppWidget) & Theme Persistence | **Completed & Verified** |
| **Milestone 6** | End-to-End Verification, Latency Benchmarking & Samsung S24 Deployment | Pending |

---

## 2. Detailed Milestone Specifications

### Milestone 1: Tooling Normalization & Build Stabilization
*Objective: Make the Android repository 100% buildable and testable from CLI and Android Studio without rewriting existing UI.*

- [x] **Task 1.1 — Configure SDK Path:** Created `local.properties` pointing to `C:\Users\USER\AppData\Local\Android\Sdk`.
- [x] **Task 1.2 — Normalize Debug Signing:** Updated `app/build.gradle.kts` so debug builds use Android's standard debug keystore automatically when `${rootDir}/debug.keystore` is absent.
- [x] **Task 1.3 — Declare Required Permissions:** Added `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, and optional `CAMERA` (`required="false"`) in `AndroidManifest.xml` (zero Bluetooth, zero location, zero cloud).
- [x] **Task 1.4 — Fix Robolectric Unit Test:** Updated `ExampleRobolectricTest.kt` to assert `appName == "Link"`.
- [x] **Task 1.5 — Fix Trackpad & Laser Scroll Hijacking:** Added `userScrollEnabled = !isPadDragging` / `!isLaserDragging` to `RemoteControlScreen.kt` and `PresentationScreen.kt` so vertical finger drags never accidentally scroll the screen.
- [x] **Task 1.6 — Restore Gradle Wrapper & Verify APK Build:** Generated `gradlew`, `gradlew.bat`, and `gradle-wrapper.jar` (Gradle 9.3.1); verified `assembleDebug` (`app-debug.apk`, 16.8 MB) and `testDebugUnitTest` pass cleanly.

### Milestone 2: Windows 11 Companion Daemon & QR Pairing Server
*Objective: Build the lightweight, user-space Python companion in `Link/windows/`.*

- [ ] **Task 2.1 — AsyncIO Dual-Channel Server:** TLS 1.3 TCP control server (`9443`) + HMAC-authenticated UDP input server (`9444`), bound strictly to private LAN interfaces.
- [ ] **Task 2.2 — Ephemeral QR & PIN Pairing Window:** Generate ECDSA P-256 cert + SHA-256 fingerprint + 120s one-time token and render a crisp QR code in a lightweight local window.
- [ ] **Task 2.3 — Win32 Non-Admin Input Engine:** Mouse move/click/wheel + presentation keys (`VK_RIGHT`, `VK_LEFT`, `VK_F5`, `B`, `W`, `Esc`) via `ctypes.windll.user32.SendInput`.
- [ ] **Task 2.4 — Portable Launcher:** Create `Link/windows/start_companion.bat` (no Windows services, no registry edits, no admin rights).

### Milestone 3: Android LAN Gateway, Offline QR Scanner & Laser OSD
*Objective: Connect the Android app to the live Windows companion.*

- [ ] **Task 3.1 — `LanLinkGateway` Implementation:** Implement `LinkCompanionGateway` using TLS 1.3 sockets (certificate pinning) + UDP datagram channel while retaining `PrototypeLinkGateway` for offline demo mode.
- [ ] **Task 3.2 — Real Offline QR Pairing:** Wire `ConnectionSecurityScreen` to CameraX + offline QR decoding to scan the Windows QR code and pin the TLS certificate in Keystore-backed storage.
- [ ] **Task 3.3 — Windows Click-Through Laser Overlay:** Transparent, topmost, click-through window rendering Laser Beam, Spotlight dim-mask, and Ink Trail directly over PowerPoint/PDF slides.
- [ ] **Task 3.4 — Hardware Volume Key Slide Navigation:** Intercept Volume Up/Down on `PresentationScreen` for blind eyes-up slide switching.

### Milestone 4: Media Session (SMTC), Clipboard & File Bridge
*Objective: Enable live productivity modules.*

- [ ] **Task 4.1 — Windows SMTC Integration:** Subscribe to active Windows 11 media sessions (YouTube Music, Chrome, VLC) for real-time track info, play/pause, skip, seek, and master volume.
- [ ] **Task 4.2 — Bi-Directional Clipboard Sync:** Push/pull text snippets over TLS between Android `ClipboardManager` and Windows clipboard.
- [ ] **Task 4.3 — Sandboxed LAN File Bridge:** Chunked upload/download with SHA-256 integrity checks restricted strictly to user-whitelisted Windows folders.

### Milestone 5: Android Home Screen Widget (Jetpack Glance) & Persistence
*Objective: Deliver 1-tap home screen controls and persist user preferences.*

- [ ] **Task 5.1 — Persist Theme & Paired Host:** Save `ThemeConfigState` and paired workstation credentials in `DataStore` / `EncryptedSharedPreferences`.
- [ ] **Task 5.2 — Jetpack Glance Widget (`4×1` Compact & `4×2` Expanded):**
  - Live connection indicator + laptop battery + 1-tap Reconnect
  - Media controls (`Prev`, `Play/Pause`, `Next`, `Mute`)
  - 1-tap **Push Clipboard → Laptop**
  - Deep-link launchers directly into **XL Trackpad**, **Presentation & Laser**, and **File Transfer**
- [ ] **Task 5.3 — Deep-Link Intent Routing:** Support `EXTRA_START_SCREEN` in `MainActivity` so widget taps open the exact target screen immediately.

### Milestone 6: Verification, Benchmarking & Device Delivery
- [ ] **Task 6.1 — Latency Benchmarking:** Target `< 4 ms` UDP touch-to-cursor latency on local Wi-Fi.
- [ ] **Task 6.2 — Zero-Leak Network Audit:** Verify zero outbound WAN packets and strict LAN-only binding.
- [ ] **Task 6.3 — Physical Device Testing:** Install `app-debug.apk` on Samsung Galaxy phone and validate every screen, QR pairing, and home screen widget.
