# Security Policy

## Architecture & Privacy Guarantees

OmniClip is designed so that you control your own infrastructure and encryption keys:

1. **End-to-End Encryption (AES-256-GCM):**
   - All clipboard payloads and WebRTC signaling messages (`offer`, `answer`, ICE candidates, control messages) are encrypted client-side before leaving your device.
   - Keys are derived via `SHA-256` from your shared passphrase, using a fresh random 12-byte IV and a 128-bit authentication tag per message.
   - Your Firebase Realtime Database never sees plaintext clipboard contents or SDP payloads.

2. **Sensitive Clipboard Filtering (Android):**
   - Clips flagged with `ClipDescription.EXTRA_IS_SENSITIVE` (such as passwords or OTPs from password managers) are skipped and never uploaded.

3. **Scoped `READ_LOGS` Usage (Android):**
   - `READ_LOGS` is filtered strictly to `logcat -T 1 ClipboardService:* *:S` to detect background clipboard events on Android 10–15 without storing or transmitting system logs.

4. **Local Credential Storage:**
   - **Android:** Firebase URL, auth secret, TURN credentials, and encryption passphrase are stored in `EncryptedSharedPreferences` backed by Android Keystore (`AES256_GCM`).
   - **macOS:** Settings are persisted locally in `UserDefaults`.

5. **Zero Telemetry:**
   - OmniClip contains no analytics, crash reporters, or third-party tracking SDKs.

## Reporting a Vulnerability

If you discover a security vulnerability, please **do not** open a public GitHub issue with exploit details. Instead, use GitHub's **Private Vulnerability Reporting** (Security → Advisories → Report a vulnerability) on this repository.
