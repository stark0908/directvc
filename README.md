# DirectVC

DirectVC is a minimal, cryptographically hardened, peer-to-peer video calling system designed strictly for two known individuals. It provides direct 1080p HEVC video and low-latency screen sharing between two pinned devices with zero intermediate media relays and zero telemetry.

---

## Target Hardware & Scope

* **Device A:** OnePlus 12R (Qualcomm Snapdragon 8 Gen 2 / SM8550-AB)
* **Device B:** Samsung Galaxy S24 (Qualcomm Snapdragon 8 Gen 3 / SM8650)
* **Signaling Host:** Laptop running Tailscale Funnel on port 8787
* **Operating Scope:** Strictly two pinned devices. No multi-user support, no public accounts, no push notifications (FCM), and no background services when idle. A foreground service runs only during an active call.

---

## Core Architecture & Philosophy

1. **Consent-by-Launch Automatic Connect:**
   Opening the app represents intent to call. When both devices launch DirectVC, the call establishes automatically. There are no ringtones, push notifications, or "Accept/Decline" dialogs.
2. **Zero Intermediate Media (Disconnect-on-Connect):**
   The laptop signaling daemon is used solely to exchange initial session descriptions and ICE candidates. Once the WebRTC peer connection is established, both phones immediately disconnect from the daemon. Media flows strictly peer-to-peer over direct IPv6 or STUN hole punching—no TURN relay or cloud media server is ever in the path.
3. **Hardware-Accelerated 1080p HEVC:**
   Video is encoded using Qualcomm hardware VPUs (`c2.qti.hevc.encoder`) with periodic intra-refresh to avoid keyframe pulsing. Display refresh rates are clamped (30 Hz for camera, 60 Hz for screen share) to prevent GPU compositing waste on 120 Hz LTPO panels.
4. **End-to-End Cryptographic Security:**
   * **Pinned Identity:** Hardware Keystore-backed Ed25519 identity keys paired out-of-band via an 8-digit Short Authentication String (SAS).
   * **Encrypted Signaling:** Ephemeral X25519 Diffie-Hellman handshakes signed by identity keys, encrypting all signaling payloads with ChaCha20-Poly1305.
   * **Enforced Ciphers:** WebRTC peer connection strictly enforces DTLS 1.2 (`TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384`) and SRTP (`SRTP_AEAD_AES_256_GCM`). Calls terminate immediately if any weaker cipher suite is negotiated.
5. **Private Local Diagnostics:**
   Diagnostic logs are kept strictly on-device in a rotating 2 MB file (`directvc.log`). All IP addresses, URLs, SDP strings, and cryptographic secrets are sanitized before writing. Logs are never uploaded automatically.

---

## Repository Structure

```
├── app/                  # Android native client (Kotlin, View-based, custom WebRTC)
│   ├── src/main/         # Application source, assets, and AndroidManifest
│   └── src/test/         # Unit test suite (81 tests covering crypto, state machine, codecs)
├── server/               # Go signaling daemon & laptop CLI
│   ├── main.go           # CLI entry point (up, down, pair, approve)
│   ├── daemon.go         # Ephemeral relay and authentication daemon
│   └── directvc.service  # Systemd user service unit
├── icon.svg              # Official DirectVC tactile embossed checkmark logo
├── DESIGN.md             # Complete system design & architecture specification
├── CHECKLIST.md          # Implementation and phase gating checklist
├── DECISIONS.md          # Architectural decisions and rationale log
├── HUMAN_TESTS.md        # Physical device and multi-network test procedures
└── ONE_PHONE_TEST.md     # Single-device laptop & mobile data verification guide
```

---

## Getting Started

### 1. Signaling Daemon (Laptop)

Build and install the Go CLI tool:

```bash
cd server
mkdir -p ~/.local/bin ~/.config/systemd/user
go build -o ~/.local/bin/directvc .
cp directvc.service ~/.config/systemd/user/
systemctl --user daemon-reload
```

Start the signaling server and Tailscale Funnel:

```bash
directvc up
```

Check server status:
```bash
directvc status
```

### 2. Android Client

Build debug and release APKs:

```bash
# Debug APK (signed with local debug key, ready to install)
./gradlew assembleDebug

# Release APK (optimized, unsigned until signed with production keystore)
./gradlew assembleRelease
```

Install the debug APK to a connected phone:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Remote Pairing Procedure

Pairing establishes cryptographic identity pinning between both phones:

1. **Open Pairing Window (Laptop):**
   ```bash
   directvc pair
   ```
2. **Start Pairing (Phones):**
   Launch DirectVC on Phone A and Phone B, enter the daemon WebSocket URL (`wss://<laptop>.<tailnet>.ts.net/ws`), and tap **Start Pairing**.
3. **Verify SAS Code:**
   Both phones display the same 8-digit verification code. Compare the digits over an out-of-band channel (e.g. Signal audio).
4. **Confirm Match:**
   Tap **Match** on both phones.
5. **Approve (Laptop):**
   ```bash
   directvc approve <8-digit-code>
   ```
   Both phones lock pairing permanently against future modifications.

---

## Testing & Verification

* **Android Unit Tests:**
  ```bash
  ./gradlew testDebugUnitTest
  ```
* **Go Server Race Detector Tests:**
  ```bash
  cd server && go test -count=1 -race -v ./...
  ```
* **Single-Phone Verification:** Follow [ONE_PHONE_TEST.md](ONE_PHONE_TEST.md) to verify server and mobile data path before multi-device calls.
* **Two-Device Acceptance Testing:** Follow [HUMAN_TESTS.md](HUMAN_TESTS.md) for 5G inter-city traversal, Wi-Fi handoff, and HEVC hardware VPU confirmation.

---

## License

Private and confidential. Designed for personal peer-to-peer use.
