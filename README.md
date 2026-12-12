# OmniClip

**Zero-tap, end-to-end encrypted cross-network clipboard sync & wireless screen casting between Android, macOS, and iPad.**

[![License: MIT](https://img.shields.io/badge/License-MIT-22D3EE.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-Target%20SDK%2035%20(Kotlin%20%2B%20Compose)-10B981.svg)](#android-setup)
[![macOS](https://img.shields.io/badge/macOS-14%2B%20(Swift%206%20%2B%20SwiftUI)-10B981.svg)](#macos-setup)
[![Built with Google Antigravity](https://img.shields.io/badge/Built%20with-Google%20Antigravity-blueviolet.svg)](#built-with-google-antigravity)

> **Why OmniClip?**  
> Unlike LAN-only sync tools, OmniClip works across **any two networks** (mobile 5G + office Wi-Fi + home Wi-Fi) using your own Firebase Realtime Database, client-side **AES-256-GCM** encryption, and **WebRTC** peer-to-peer screen casting with remote mouse & touch control — while keeping Apple **Handoff / Universal Clipboard** intact so Android clips automatically reach your iPad too.

<!-- TODO: Replace this block with a 15-30s GIF or side-by-side screenshots before sharing! -->
<!-- ![OmniClip Demo](docs/demo.gif) -->

---

## Features

- **Zero-Tap Background Clipboard Sync (Android 15+):** Uses `ClipboardService` log monitoring (`READ_LOGS`) + a transient `1×1` focusable overlay window (`SYSTEM_ALERT_WINDOW`) to read new clips reliably in the background without tapping notifications.
- **Universal Clipboard Bridge (Android → Mac → iPad):** Preserves macOS Handoff when writing incoming clips to `NSPasteboard.general`, letting macOS forward them to nearby iPads automatically.
- **End-to-End AES-256-GCM Encryption:** All clipboard text and WebRTC signaling messages are encrypted locally using `SHA-256(passphrase)` + random 12-byte IV + 128-bit GCM auth tag (`javax.crypto.Cipher` ↔ Apple `CryptoKit` byte-for-byte compatible).
- **Wireless Cross-Network Screen Cast (WebRTC):** Stream your Android screen wirelessly to a native Metal-accelerated macOS window across different Wi-Fis or 5G using Google STUN and optional TURN credentials.
- **Remote Mouse & Touch Control:** Click, drag/swipe, scroll, and trigger Android Back / Home / Recents directly from your Mac via WebRTC `DataChannel` + Android `AccessibilityService`.
- **Privacy First:** Skips `ClipDescription.EXTRA_IS_SENSITIVE` (password managers/OTPs), stores Android credentials in `EncryptedSharedPreferences`, and runs strictly on your own Firebase RTDB instance with zero telemetry.

---

## Architecture

```mermaid
flowchart LR
    A["Android App<br/>(Kotlin + Compose)"] <-->|"AES-256-GCM REST PUT / SSE<br/>(/clipboard/latest.json)"| F["Your Firebase RTDB<br/>(Clipboard & Signaling)"]
    F <-->|"AES-256-GCM REST PUT / SSE<br/>(/clipboard/latest.json)"| M["macOS Menu-Bar App<br/>(SwiftUI + CryptoKit)"]
    M -->|"macOS Handoff<br/>(Universal Clipboard)"| I["iPad / iPhone"]
    A <-->|"WebRTC Video + DataChannel<br/>(STUN / Optional TURN)"| M
    A -.->|"Encrypted SDP & ICE<br/>(/cast.json)"| F
    M -.->|"Encrypted SDP & ICE<br/>(/cast.json)"| F
```

---

## Quick Start

### 1. Create Your Firebase Realtime Database
1. Create a database in [Firebase Console](https://console.firebase.google.com/) → **Build → Realtime Database**.
2. Copy your **Database URL** (e.g. `https://your-project-default-rtdb.firebaseio.com` or your regional `.firebasedatabase.app` URL).
3. Choose auth mode:
   - **Recommended:** Generate a **Database secret** under **Project Settings → Service accounts → Database secrets** and paste it into **Optional Auth Secret** on both apps (keeps RTDB rules completely locked down).
   - **Or** leave **Optional Auth Secret** blank and scope your RTDB rules to `/clipboard/latest` and `/cast`:
     ```json
     {
       "rules": {
         "clipboard": { "latest": { ".read": true, ".write": true } },
         "cast": { ".read": true, ".write": true }
       }
     }
     ```

### 2. macOS Setup
Download `OmniClip.app` from **Releases** (or [build from source](#build-from-source)), move it to `/Applications`, and launch it:
1. Click the clipboard icon in the macOS menu bar.
2. Enter your **Firebase Database URL**, **Optional Auth Secret**, and shared **Encryption Passphrase**, then click **Connect / Sync**.
3. *(For Mac → iPad)* Ensure **Handoff** is enabled in **System Settings → General → AirDrop & Handoff**.

### 3. Android Setup
Download `OmniClip-android.apk` from **Releases** (or [build from source](#build-from-source)):
1. Install the APK and grant `READ_LOGS` once via ADB:
   ```bash
   adb install -r OmniClip-android.apk
   adb shell pm grant com.omniclip.android android.permission.READ_LOGS
   ```
   *(On Xiaomi/HyperOS also enable **USB debugging (Security settings)**; on ColorOS/OxygenOS enable **Disable permission monitoring**.)*
2. Open **OmniClip** on your phone:
   - Enable **Display Over Other Apps**.
   - *(Optional, for remote touch control)* Enable **OmniClip Remote Control** in **Accessibility** settings.
   - Enter the exact same **Firebase Database URL**, **Optional Auth Secret**, and **Encryption Passphrase**.
   - Tap **Start Sync Service** (and set battery usage to **Unrestricted** for reliable background sync).
3. Tap **Cast Screen to Mac** on Android and **Open Phone Screen Cast Window** on Mac to stream wirelessly. Add a TURN server (e.g., Metered / Cloudflare / `coturn`) under **NAT / TURN Server** if your cellular carrier uses strict CGNAT.

---

## Build from Source

### Android
```bash
cd android
./gradlew testDebugUnitTest assembleDebug
# APK output: android/app/build/outputs/apk/debug/app-debug.apk
```

### macOS
```bash
cd macos
swift test
./build_app.sh
# App bundle output: macos/build/OmniClip.app
```

---

## Built with Google Antigravity

This project was designed, implemented, tested, and packaged using **[Google Antigravity](https://antigravity.google/)** — from cross-platform `AES-256-GCM` cryptographic vector verification (`javax.crypto` ↔ `CryptoKit`) to the Android 15 background clipboard reader, WebRTC signaling/streaming stack, and macOS menu-bar utility.

---

## Security & License

- See [SECURITY.md](SECURITY.md) for details on encryption, permissions, and vulnerability reporting.
- Licensed under the [MIT License](LICENSE).
