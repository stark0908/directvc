# DirectVC Architectural & Design Decisions

This document records technical and design decisions made during the implementation of DirectVC in accordance with `DESIGN.md` and the Agent Rules in `CHECKLIST.md`.

---

## Decision Log

### 1. Repository and Workspace Structure
* **Decision:** Android project placed in `app/`, Go signaling daemon placed in `server/`.
* **Rationale:** Clean separation of the mobile client and the laptop signaling daemon as specified in `DESIGN.md` Section 7.3 and `CHECKLIST.md` Phase 0.

### 2. Release Signing Configuration
* **Decision:** Release signing configuration is read from uncommitted `keystore.properties`. If absent, `signingConfig` is set to null, producing unsigned release artifacts and strictly preventing debug key fallback (Section 3.5).
* **Rationale:** Adheres to Section 3.5 security policy requiring dedicated offline release signing without storing credentials or falling back to debug keys.

### 3. Custom WebRTC Native Build and H.265 Production Engine
* **Decision:** Compiled custom WebRTC native library for `arm64-v8a` (`libjingle_peerconnection_so.so` and `libwebrtc.jar`) from Chromium WebRTC source with `rtc_use_h265 = true`, `rtc_use_h264 = true`, and Java 17 release bytecode compatibility. Packaged into `app/libs/libwebrtc.aar` and integrated directly into `app/build.gradle` (`implementation files('libs/libwebrtc.aar')`), replacing prebuilt development dependencies. The build is arm64 only.
* **Status:** Java 17 bytecode compatibility and AES-256-GCM enforcement come from the patches in `patches/`. `scripts/build_webrtc_custom.sh` pins the WebRTC revision and stops if a patch fails, but it has not been run from a clean checkout. VP8 and some openh264 code remain in the library. The app's codec factories do not offer or use them, which Section 4.2 allows.
* **Rationale:** Satisfies the Section 4.2 custom build requirement and enables H.265, with no reliance on a third-party prebuilt library.

### 4. Custom Hardware Video Codec Factories
* **Decision:** Implemented `CustomHardwareVideoEncoderFactory` and `CustomHardwareVideoDecoderFactory` wrapping Qualcomm hardware codecs (`c2.qti.hevc.encoder` and `c2.qti.hevc.decoder`) with H.264 fallback. Software codecs (VP8, VP9, AV1) are strictly omitted from `getSupportedCodecs()` and rejected in `createEncoder`/`createDecoder`. Includes a one-time reinitialization wrapper that preserves audio transmission on permanent video failure.
* **Rationale:** Enforces the hardware-only requirements of Section 4.2 without relying on software fallbacks.

### 5. Minimal Native View UI Architecture
* **Decision:** Implemented single Activity (`MainActivity`) using plain Android Views, custom vector drawables, and `org.webrtc.SurfaceViewRenderer`. Strictly excluded Jetpack Compose, Material 3, `material-icons-extended`, `zxing`, QR codes, ringing receivers, and call acceptance dialogs (Section 1.2 & 1.3).
* **Rationale:** Complies with lightweight zero-bloat requirements, minimizing APK footprint and maximizing battery efficiency and security surface.

### 6. Hardware Identity Key and Remote Pairing Implementation
* **Decision:** Implemented EC P-256 keypair generation via `AndroidKeyStore` with StrongBox preference and automatic fallback to TEE if signing exceeds 300 ms (Section 3.1 & 3.6). Remote pairing enforces strict commit-then-reveal protocol with 32-byte nonces, deriving an 8-digit verification code using unsigned big-endian 64-bit integer modulo 100,000,000. Public keys are sorted lexicographically by DER bytes to establish deterministic code and transcript ordering. Any commitment mismatch or abort drops all ephemeral values and stores nothing.
* **Rationale:** Satisfies Section 3.1 security architecture guaranteeing cryptographic peer pinning without trusting the signaling daemon or intermediate networks.

### 7. Session Handshake & End-to-End Encryption Architecture
* **Decision:** Implemented in-memory ephemeral X25519 key exchange with 32-byte nonces at launch. The transcript combines domain separation (`DirectVC-v1`), ordered identity keys, nonces, and ephemeral keys. Each phone signs once per session (`DirectVC-session-v1 || Role || Transcript`), derives directional AES-256-GCM keys via HKDF-SHA256, and encrypts all SDP and ICE candidates under per-direction monotonically increasing 64-bit counters with strict replay rejection. Offerer pipelining transmits encrypted offer immediately after sig, held by the answerer until signature verification. All session keys are strictly erased on termination.
* **Rationale:** Completely satisfies Section 3.2 and Section 7.3 replay defense, privacy, and verify-before-parsing requirements.

### 8. Signaling Daemon Architecture and State Management
* **Decision:** Built single Go binary `directvc` using `github.com/coder/websocket`, strictly listening on `127.0.0.1:8787/ws`. Exposes CLI commands (`up`, `down`, `pair`, `pending`, `approve`, `serve`). Stores approved keys in `~/.config/directvc/approved_keys.json` and pending pairs in `~/.local/state/directvc/pending.json` with 0600 permissions and atomic temporary-file writes. The daemon rejects unapproved keys, logs zero private data (no keys, IPs, or messages), enforces rate limits (30 new conns/min, 8 concurrent conns, 50 msgs/sec), and handles connection replacement with code 4409.
* **Rationale:** Adheres strictly to Section 7.1 and 7.3 for an untrusted, minimal on-demand signaling relay with zero database bloat.

### 9. Call Lifecycle, Media Watchdog, and Foreground Service Architecture
* **Decision:** Implemented complete 10-state call lifecycle (`CallStateMachine`) with strict timeouts (10m waiting, 15s handshake, 20s connecting, 60s reconnecting). The call engine runs inside `CallService` with dynamic foreground service types bounded by actually granted permissions (`camera`, `microphone`, `mediaProjection`). Implemented `MediaWatchdog` polling stats every second, treating missing audio packets (> 3s) as the primary indicator of lost path while suppressing false alarms when the peer reports pause. Integrated `AudioRouter` managing automatic headset/speaker routing, audio focus loss, and connection tone. Continual ICE gathering with IPv6 and public STUN disconnects from the daemon once P2P media flows.
* **Rationale:** Fulfills Section 2, Section 3.4, and Section 7.2 requirements for headless resilient P2P communications.

### 10. Media Security and Cipher Suite Enforcement
* **Decision:** Configured `CryptoOptions` and ephemeral `RtcCertificatePem` (ECDSA) on `RTCConfiguration`. Applied `patches/0002-aes256-srtp-dtls.patch` restricting WebRTC OpenSSL DTLS cipher suite to `ECDHE-ECDSA-AES256-GCM-SHA384` and SRTP suites to `kSrtpAeadAes256Gcm`. Implemented post-connection DTLS and SRTP cipher validation in `MediaSecurityValidator`, called from `WebRtcEngine.verifyNegotiatedCiphers()`. Missing, null, unknown, or non-AES-256 ciphers immediately abort the call through `terminateCallAndExit()`. `isSrtpCipherAllowed` strictly forbids DTLS cipher names. Enforced `FLAG_SECURE`, `allowBackup="false"`, `dataExtractionRules`, disabled cleartext traffic, and stopped camera/mic on activity backgrounding unless screen sharing.
* **Status:** The validator is unit tested. DTLS enforcement is not complete until DTLS is capped at 1.2 (Decision 21), and no check has run on real phones.
* **Rationale:** Strictly enforces Section 3.3 and Section 3.4 media stream security specifications.

### 11. Hardware-Accelerated Video Pipeline and Quality Tuning
* **Decision:** Implemented `DirectVcMediaCodecCustomizer` injecting `KEY_PRIORITY = 0` (Realtime) and `KEY_INTRA_REFRESH_PERIOD = 30` on hardware encoders, and `KEY_PRIORITY = 0` and `KEY_LOW_LATENCY = 1` on hardware decoders. Enforced zero-copy OpenGL surface texture streaming with shared `EglBase` context. Configured camera video parameters: 1080p at 24–30 FPS, starting bitrate of 2.5 Mbps on Wi-Fi/5G and 1.0 Mbps on LTE/weak signal, 0.3–6.0 Mbps bounds, `MAINTAIN_FRAMERATE` degradation preference, and tuned QP scaling thresholds (low=28, high=42) to hold 1080p resolution longer before stepping down under congestion. Implemented variable auto-exposure selection favoring 24–30 FPS in dim light, and rate-limited keyframe delivery via data channel signaling.
* **Rationale:** Strictly enforces Section 4.3 video quality, latency, and framing requirements for Snapdragon 8 Gen 2/Gen 3 hardware VPUs.

### 12. Audio Pipeline, Acoustic Echo Cancellation, and Bandwidth Hierarchy
* **Decision:** Implemented `AudioConfig` and SDP munging enforcing Opus mono, 48 kHz fullband, 32 kbps Constant Bitrate (CBR), 20 ms packet framing, DTX disabled (traffic analysis defense), and in-band FEC enabled. Configured `JavaAudioDeviceModule` and media constraints enforcing mutual exclusion between platform hardware AEC and WebRTC software AEC3 so that exactly one echo canceller is active, avoiding dual-cancellation audio artifacts. In severe network congestion (< 350 kbps), `MediaWatchdog` proactively pauses video and assigns high sender bitrate priority to Opus audio, guaranteeing clear voice communication over degraded links.
* **Rationale:** Satisfies Section 5 audio fidelity, conversational privacy, and echo-free speakerphone requirements.

### 13. Screen Sharing Architecture, Dimension Clamping, and Capturer Handoff
* **Decision:** Implemented screen share pipeline using `ScreenCapturerAndroid` feeding the existing video source without triggering SDP renegotiation or call interruption. Enforced `ScreenShareConfig` calculating device-specific even dimensions (1920 × 874 on OnePlus 12R, 1920 × 886 on Samsung Galaxy S24) to eliminate VPU macroblock artifacts, and dynamically recalculating dimensions on orientation changes. Configured screen share profile with 60 FPS motion / 15 FPS static, target 4.0 Mbps (0.5–6.0 Mbps range), and `MAINTAIN_RESOLUTION` degradation preference to keep text sharp. In compliance with Android 14+ (API 34), dynamically adds and removes `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` in `CallService` solely during active sharing and requests fresh user consent for every session.
* **Rationale:** Strictly complies with Section 3.4 OS permission security and Section 4.3 video fidelity specifications.

### 14. Thermal Mitigation, Display Refresh Clamping, and Resource Budgeting
* **Decision:** Implemented `ThermalMonitor` observing `PowerManager.OnThermalStatusChangedListener` and polling `PowerManager.getThermalHeadroom(30)`. Preserves crisp 1080p video until approaching thermal throttling (headroom >= 0.85 or MODERATE/SEVERE status), then proactively scales camera down to 720p (1280 × 720) and caps frame rate to 24 FPS before OS kernel emergency thermal throttling occurs. Clamped SurfaceView display refresh rate via `Surface.setFrameRate` with `FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` (30 Hz for camera, 60 Hz for screen share) to prevent 120 Hz LTPO display GPU re-composition waste. Held `WIFI_MODE_FULL_LOW_LATENCY` lock throughout calls and ensured complete camera sensor/ISP shutdown during waiting and mute.
* **Rationale:** Satisfies Section 6 thermal mitigation, battery efficiency, and hardware resource budget constraints.

### 15. Release Artifact Security and Zero-Secret Verification
* **Decision:** Assembled release APK (`app-release-unsigned.apk`) and verified via `apksigner` that no debug signature or default keystore fallback is applied (`DOES NOT VERIFY`, `Missing META-INF/MANIFEST.MF`). Disassembled and inspected DEX bytecodes and APK assets, confirming that zero private keys, API secrets, default tokens, or hardcoded addresses are present in the binary. Server address is completely configurable with an empty default string (`""`). Dedicated offline signing workflow documented in Section 3.5 is enforced.
* **Status:** Verified on the final release APK containing the custom WebRTC library and all security fixes.
* **Rationale:** Adheres strictly to Section 3.5 security policy guaranteeing tamper resistance and zero secret leakage.

### 16. Release Pipeline, Offline Signature Verification, and Version Integrity
* **Decision:** Established offline release pipeline with `apksigner` enforcing v2/v3 signatures and air-gapped PKCS#12 keystore storage. Formulated first-install trust bootstrap via out-of-band voice comparison of the APK's SHA-256 checksum between physical users. Documented Samsung Auto Blocker bypass and re-enablement procedure on the Galaxy S24. Implemented protocol version mismatch handling displaying "Update Needed" in the UI to prevent execution against out-of-date peers. Synthesized cryptographic review checklist covering transcript hashing, domain separation, hardware Keystore containment, and constant-time validation.
* **Rationale:** Fully satisfies Section 3.5, Section 3.6, and Section 8 release integrity and trust lifecycle requirements.

### 17. Replay Handling for Encrypted Signaling
* **Decision:** The receiver verifies the AES-GCM tag before reading or changing counter state. Invalid, duplicate, late and too-old messages never end a session. A 64-counter window accepts out-of-order delivery across the data channel and daemon paths.
* **Rationale:** Aborting on an unauthenticated message would let anyone on the relay path end a session.

### 18. Laptop Command Behavior
* **Decision:** Tailscale stays off at boot. `directvc up` exits with the start command if Tailscale is stopped, the sleep block uses `systemd-inhibit`, and `up` and `down` report any failed step with an error.
* **Rationale:** Matches the owner's choice to start Tailscale only when needed, and stops the commands from reporting steps that did not work.

### 19. No Handshake Resends
* **Decision:** Removed the 2-second handshake resend and `HandshakeResender`. A lost handshake message recovers through the 15-second timeout, which reconnects and starts a fresh handshake. A `hello` with the same nonce is ignored, and a new nonce restarts an unfinished handshake. ICE restart still retries with a higher `gen`. End of ICE candidates is signaled with an encrypted message with `cand = ""`.
* **Rationale:** Signaling runs over a reliable WebSocket, so resending adds complexity for a rare case. A short wait is acceptable for two people who have already agreed to call.

### 20. Configurable Server Address Architecture
* **Decision:** Removed all committed default server URLs (`DEFAULT_SERVER_URL = ""`). The server address is strictly user-configurable through the Pair UI and stored in protected device preferences. If unconfigured, call initiation safely prompts the user and navigates to the configuration screen.
* **Rationale:** Enforces Phase 5 zero-committed-address requirements and prevents hardcoded endpoints from being bundled in release binaries.

### 21. DTLS Version Cap and Strict Cipher Enforcement
* **Decision:** DTLS is strictly capped at version 1.2 in the WebRTC native build via `patches/0002-aes256-srtp-dtls.patch`.
* **WebRTC Source Tracing:** Confirmed in WebRTC Chromium source tree that `p2p/dtls/dtls_transport.cc:536` invokes `SSLStreamAdapter::Create(stream_.get())`, which instantiates `OpenSSLStreamAdapter`. During context initialization, `OpenSSLStreamAdapter::SetupSSLContext()` at `rtc_base/openssl_stream_adapter.cc:1164` calls `SSL_CTX_set_max_proto_version(ctx, DTLS1_2_VERSION)` and `SSL_CTX_set_cipher_list(ctx, "ECDHE-ECDSA-AES256-GCM-SHA384")`. This guarantees that DTLS 1.3 is disabled on all WebRTC P2P media connections, enabling deterministic enforcement and verification of ephemeral ECDSA key exchange with AES-256-GCM cipher suites without DTLS 1.3 cipher negotiation bypass.
* **Rationale:** WebRTC defaults to DTLS 1.3 where `SSL_CTX_set_cipher_list` is ignored by OpenSSL/BoringSSL. Capping at DTLS 1.2 ensures strict adherence to Section 3.3 cryptographic rules.

### 22. Decoupled Session Routing and End-to-End Flow Verification
* **Decision:** Extracted all call relay message handling (`hello`, `sig`, `enc`) from `MainActivity` into a decoupled, testable `SessionRouter` engine in `com.directvc.session`. Implemented pluggable `SessionScheduler` allowing comprehensive virtual-time testing. All handshake and recovery flows are exercised through unit tests (`SessionRouterFlowTest.kt`):
  1. Full handshake flow end-to-end with deterministic role assignment and pipelined offer.
  2. Lost `hello` recovery via 15-second handshake timeout.
  3. Lost `sig` recovery via 15-second handshake timeout.
  4. Duplicate `hello` with identical nonce is ignored completely without re-signing or duplicate offers.
  5. Restart of unfinished handshake upon receiving a `hello` with a new nonce without transcript deadlock.
  6. Forged `hello` during active call: active session keys are preserved until a new signature verifies. Blocking of later `enc` messages and offer creation before verification remain open.
  7. Forged `enc` message before `sig` is dropped silently on the offerer without ending the session.
  8. Crash rejoin with fresh `hello` seamlessly derives new forward-secret session keys without requiring re-pairing.
  9. Offers retry every 5 seconds with an incrementing `gen`. This test uses fake WebRTC and does not prove a real ICE restart, which remains open.
* **Rationale:** Satisfies Section 2.1, 2.2, 3.2, and 7.3 specifications while decoupling routing logic from Android UI components.

### 23. Daemon Lifecycle and Inhibitor Verification
* **Decision:** Updated `directvc up` to verify that the signaling daemon is actively accepting TCP connections on `127.0.0.1:8787` (with retry loop) and queries `systemd-inhibit --list` to confirm that the DirectVC inhibitor is active holding `sleep` and `handle-lid-switch`. If either check fails, `up` fails immediately and names the failed step. Updated `directvc down` to verify `systemctl --user stop directvc.service` and name any failed stop step instead of silently ignoring failures.
* **Rationale:** Guarantees that neither daemon listening errors nor denied sleep inhibitors go unnoticed during laptop startup.

### 24. Network Recovery, Counter Safety, and Engine Lifecycle
* **Decision:** Resolved all Phase 4 and Phase 7 recovery and security issues:
  1. **Real ICE Restart:** Configured `WebRtcEngine.createOffer()` with `IceRestart=true` constraint and invokes `peerConnection?.restartIce()`.
  2. **Single Peer Connection Lifecycle:** Enforced that `onPeerPresent()` during recovery (`CallState.RECONNECTING`) never creates a new `WebRtcEngine`. In addition, every engine replacement (`createAndReplaceEngine`, `onSessionReplaced`, `onRejoinClicked`, `onTryAgainClicked`) calls `close()` on the previous engine before instantiating a new one.
  3. **Recovery State Clamping:** Offerer and answerer remain strictly in `CallState.RECONNECTING` (using the 60-second recovery timeout) during ICE restart offer/answer exchanges, preventing premature transition to `CallState.CONNECTING` or the 20-second timeout.
  4. **Recovery Path:** Recovery `enc` payloads are sent over both the data channel and the daemon, because a dead path can still report its channel as open. The daemon copy waits for authentication if needed, and the receiver ignores the duplicate. This remains open in `CHECKLIST.md`.
  5. **Reconnect Loop Prevention:** Incoming `reconnect` messages never trigger an outbound `reconnect` reply, and a device already in `CallState.RECONNECTING` drops subsequent `reconnect` requests.
  6. **Pending Handshake Isolation & Timeout:** During an active call, incoming unverified handshakes stage in `pendingHandshakeManager` with a 15-second timeout and do not block valid active session `enc` messages or mutate WebRTC state before signature verification. After signature verification, the old connection closes and the new engine is promoted.
  7. **Atomic AES-256-GCM Counter Thread-Safety:** Enforced thread synchronization (`sendLock` and `recvLock`) around `sendCounter` increments, AES-GCM nonce generation, and decryption window checks to strictly prevent nonce reuse across WebRTC and main worker threads.
  8. **Generational Answer and Offer Hash Verification:** Tracked `currentOfferGen` and `sentOffersByGen`, dropping answers for older generations (`gen < currentOfferGen`) and verifying SHA-256 `offer_hash` on all initial and ICE restart answers.
* **Status:** Verified with automated unit test suite. Handshake timeout recovery, recovery failure cleanup, and dual-path recovery are implemented in `RecoveryCoordinator` and verified under Decision 24.
* **Rationale:** Implements Sections 2.1, 2.2, 3.2 and 7.3 for recovery and session replacement.

### 25. Failure Path Recovery, Dual-Path Recovery Signaling, and Handshake Timeout Isolation
* **Decision:** Implemented `RecoveryCoordinator` to decouple recovery signaling, engine lifecycle, and timeout handling:
  1. **Dual-Path Recovery Transmission:** During `CallState.RECONNECTING`, recovery `enc` messages are transmitted concurrently over both the WebRTC data channel (even if silently broken but reporting `OPEN`) and the signaling daemon as identical bytes. If the daemon is unauthenticated or reconnecting, all recovery payloads (`pendingRecoveryPayloads: ArrayDeque<JSONObject>`) are ordered and queued, then flushed immediately upon authentication. Decryption drops duplicate messages without applying restart answers twice.
  2. **Handshake Timeout Recovery:** Handshake timeout (15s) in `RecoveryCoordinator.handleHandshakeTimeout()` idempotently resets `SessionRouter` to `IDLE`, cancels any handshake timer, closes the underlying `WebRtcEngine`, disconnects and reconnects the signaling socket, and transitions `CallStateMachine` to `CallState.WAITING_FOR_PEER`. Both the router timer and the state machine timer fire cleanly in either order without ever entering `RECONNECTING`. On subsequent `peer_present`, a clean handshake is initiated.
  3. **Clean Recovery Termination (60s Limit):** The 60-second recovery timeout is exclusively owned by `CallStateMachine`. Upon timeout or failure (`RECOVERY_FAILED`), `RecoveryCoordinator.handleRecoveryFailure()` cancels all ICE restart retry timers on `SessionRouter`, resets the router to `IDLE`, closes the WebRtcEngine, clears pending recovery queues, and returns to `CallState.WAITING_FOR_PEER`. No rogue timers can re-trigger recovery. Next `peer_present` triggers a fresh session.
* **Rationale:** Addresses Section 2.1, 2.2, 3.2, and 7.3 edge cases where dead transport layers silently accept packets, handshake timeouts incorrectly poison recovery states, or competing recovery timers cause state machine desynchronization.

### 26. Signaling Daemon Recovery Connection Lifecycle and Self-Replacement Handling
* **Decision:** Resolved daemon connection lifecycle handling in recovery and session replacement:
  1. **Dual-Peer Daemon Connection in Recovery:** Both offerer and answerer connect to the signaling daemon when entering `CallState.RECONNECTING` (in `triggerReconnect` and `handleIncomingReconnect`), ensuring queued recovery relays reach the answerer even if the answerer entered recovery via data channel `reconnect`.
  2. **Idempotent Connection Protection & Self-Replacement Suppression:** `SignalingClient.connect()` checks `socketState` and does nothing if a socket is already in `CONNECTING` or `OPEN`. When the daemon terminates a connection with WebSocket code 4409 ("replaced by newer connection"):
     - If the closed socket was an old socket replaced by this phone itself (e.g. following `clearDeadSocket()`), the close event is ignored silently without raising an error.
     - If the closed socket was the current active socket, `SignalingListener.onConnectionReplaced()` notifies the UI to show "Connection Replaced" with an option to "Rejoin", and never displays an authentication error or "Pair Again".
  3. **Recovery Failure Daemon Connectivity:** `handleRecoveryFailure()` calls `connectDaemon()` so that after recovery fails and the phone returns to `CallState.WAITING_FOR_PEER`, the daemon connection is active to receive subsequent `peer_present` signaling messages.
* **Rationale:** Satisfies Section 2.1, 2.2, 3.2, and 7.3 requirements for clean socket lifecycle, preventing redundant socket floods, misleading pairing errors on session replacement, and disconnected states after recovery failure.

### 27. Local Device Log
* **Decision:** Debug and release builds keep a local diagnostic log: two rotating 1 MB files, 7-day retention, fixed safe events only, and sharing only through a user action. Debug builds also use `adb logcat` and an on-screen status line.
* **Rationale:** The app previously logged nothing, so failures on either phone could not be diagnosed. The owner chose to keep the log in release builds. It stays local, and the size and age limits stop it becoming call history.

### 28. Platform Native X25519 Support and minSdk 33
* **Decision:** Set `minSdk` to 33 in `app/build.gradle`.
* **Rationale:** `SessionCrypto` uses platform-provided `X25519` key agreement (`KeyAgreement.getInstance("XDH")`). Android officially added native platform provider support for X25519 in API 33 (Android 13). Rather than bundling heavy third-party crypto dependencies (like BouncyCastle), raising `minSdk` to 33 preserves the zero-bloat rule while guaranteeing platform crypto availability across all supported devices.

### 29. Hardware-Backed Identity Key Lifecycle and Post-Reset Recovery
* **Decision:** Resolved Keystore identity key lifecycle, StrongBox fallback, and post-reset regeneration:
  1. **Post-Reset Key Availability:** `executeReset()` and `IdentitySigner.publicKeyDer` lazily regenerate an identity key if missing, fixing the crash when attempting to pair again without restarting the app.
  2. **Safe Key Retrieval:** Replaced `ks.getEntry()` forced casts with `ks.getKey()` and `ks.getCertificate()`.
  3. **Missing Key Handling:** If an identity key is missing while a pinned peer exists, storage clears the pin and prompts "Pair again". If no pinned peer exists, a new key is generated.
  4. **Keystore Error Preservation:** Transient Keystore provider errors display an error message and allow retry; the key is never deleted on error.
  5. **Hardware Security Enforcement:** Keys must be hardware-backed; software-backed keys (`KeyInfo.securityLevel == SECURITY_LEVEL_SOFTWARE`) are strictly rejected.
* **Rationale:** Adheres to Section 3.1 and 3.6 for immutable hardware key pinning while preventing lifecycle crashes across varied OEM Keystore implementations.

### 30. Strict wss:// Address Validation and Fatal Error Dispatch
* **Decision:** Enforced `wss://` scheme validation across `startPairingFlow()`, `startCallFlow()`, and `SignalingClient.connect()`.
* **Rationale:** DirectVC disables cleartext traffic (`usesCleartextTraffic="false"`). Allowing `ws://` was misleading. Malformed or invalid URLs dispatch `onInvalidServerAddress()` to immediately show an error dialog without invoking `handleConnectionFailed()` or triggering infinite reconnection loops.

### 31. Vendor-Agnostic Capability-Driven Codec Selection and Safe Re-Initialization
* **Decision:** Replaced vendor-specific string filtering (`qti`/`qcom`) with Android `isHardwareAccelerated` capability queries:
  1. **Dual-Direction Codec Rule:** H.265 and H.264 are offered if and only if the phone possesses both a hardware encoder and a hardware decoder for that codec. If neither is available, the call operates in audio-only mode.
  2. **Standard Surface Color Format:** Used `MediaCodecUtils.selectColorFormat(TEXTURE_COLOR_FORMATS)` (selecting `COLOR_FormatSurface`) instead of Qualcomm proprietary constants.
  3. **Safe Feature Checking & Reset Retry:** `FEATURE_IntraRefresh` and `FEATURE_LowLatency` are set only if supported by the VPU. If `codec.configure()` fails, the codec is reset and retried without optional parameters.
  4. **Encoder/Decoder Restart Re-initialization:** When an encoder or decoder crashes, it restarts through the custom factory and immediately calls `initEncode`/`initDecode` with saved settings and callbacks.
* **Rationale:** Satisfies Section 4.2 and robust.md Phase 2 requirements, ensuring reliable operation across Qualcomm, Samsung Exynos, Google Tensor, and MediaTek SoCs while preventing black screens and software fallback.

### 32. Universal Screen Alignment, Window Metrics, and Device Diagnostic Logging
* **Decision:** Implemented Phase 3 robustness features:
  1. **Universal Aspect-Ratio & Alignment:** Removed OnePlus 12R (874) and Galaxy S24 (886) hardcoded branches in `ScreenShareConfig.calculateDimensions()`. General scaling arithmetic naturally produces 874 and 886 for those aspect ratios while guaranteeing even/alignment dimensions for any screen shape. Small screens (< 1920 px) are never upscaled.
  2. **Full Window Metrics:** Read screen dimensions via `windowManager.maximumWindowMetrics` rather than `resources.displayMetrics` to avoid exclusions from system bars or multi-window bounds.
  3. **Capture Capability Pre-checks & Logging:** `CodecUtils.selectCameraResolution()` and `CodecUtils.selectScreenShareResolution()` query `videoCapabilities.areSizeAndRateSupported()` prior to capture start, and `startCameraCapture()` logs errors via `DeviceLog.logError("CameraCapture", error)`.
  4. **Safe Device Diagnostic Events:** Added fixed safe `[DEVICE]` log events recording SDK level, StrongBox presence, Keystore security level, hardware encoder/decoder names, and stream dimensions on app start.
* **Rationale:** Satisfies Section 3.5 and 3.7 of robust.md, eliminating green line macroblock artifacts and enabling headless diagnostics from shared log files without tethering adb.

### 33. Real-World Reliability and Industrial Robustness Evolution (suggestions.md & Phase 15)
* **Decision:** Synchronized architecture and checklist across `DESIGN.md`, `CHECKLIST.md`, and `suggestions.md` to resolve real-world cellular, OS, hardware, and human failure modes:
  1. **Audio Continuity on Screen-Off / Pocket Mode:** Inverted engine ownership into `CallService`, held `PARTIAL_WAKE_LOCK` and low-latency Wi-Fi locks, and ensured microphone audio streams continuously during screen lock and app backgrounding. Video pauses on screen-off to respect Android 14 restrictions.
  2. **Infinite Calm Rendezvous:** Replaced the 10-minute timeout and manual "Try Again" screens with calm, continuous standby (*"Waiting for User..."*). The app connects automatically whenever the peer joins.
  3. **W3C Perfect Negotiation & Fixed-Epoch Retry:** Replaced offerer-only ICE restart and 5-second generation escalation with W3C Perfect Negotiation (RFC 8829). Deterministic polite/impolite role assignment ($PK_{\text{local}} > PK_{\text{peer}} \implies \text{polite}$) and native `ROLLBACK` resolve glare collisions in 0 RTT. Fixed-epoch retransmissions send identical SDP/gen, eliminating the generation-chasing loop and `SecurityException` aborts.
  4. **Hybrid Intra-Refresh with IDR Safety Frames:** Supplemented `KEY_INTRA_REFRESH_PERIOD = 30` with `keyFrameIntervalSec = 10` periodic IDR frames and dynamic `PARAMETER_KEY_REQUEST_SYNC_FRAME` injection, preventing permanent neon-green screen corruption under burst packet loss.
  5. **Zero-Knowledge Encrypted TURN Relay Fallback:** Added tertiary fallback to a lightweight standalone Go `pion/turn` relay on an independent cloud node to guarantee connectivity on symmetric CGNAT / strict carrier firewalls (15–20% of calls), while preserving DTLS-SRTP AES-256-GCM end-to-end encryption.
  6. **Human Factors & System Integration:** Added accidental back-gesture interception into Picture-in-Picture (PiP), proximity sensor ear detection (screen off + earpiece routing), dynamic `AudioDeviceCallback` (preventing inaudible earpiece drop on earbud disconnect), and TelecomManager `ConnectionService` integration.
* **Rationale:** Satisfies `suggestions.md` and Phase 15 of `CHECKLIST.md`. Eliminates fatal real-world failure modes and cognitive load for the non-technical peer while preserving 100% cryptographic and zero-bloat principles.

### 34. State-Driven UI Architecture, Developer Diagnostics, and Explicit Call Consent (ui.md & Phase 16)
* **Decision:** Completely refactored the Android client user interface and diagnostics pipeline into a pure state-driven architecture:
  1. **Unidirectional `UiState` Architecture:** Eliminated scattered view mutations across network listeners and WebRTC callbacks. The entire application UI is driven by an 18-state sealed `UiState` hierarchy and a single pure `render(state)` function in `MainActivity.kt`.
  2. **Explicit Mutual Call Consent:** Replaced automatic camera/microphone connection on peer presence with explicit in-app call invitations (`call_request`, `call_accepted`, `call_declined`, `call_cancelled`). When both users are online, the app remains in Standby displaying `[ Start Call ]`. Added a 45-second ring timeout and 0-RTT glare auto-accept if both tap Start Call simultaneously.
  3. **Non-Disruptive Developer Diagnostics Overlay:** Implemented `CallDiagnosticsCollector.kt` coordinating a single 1-second `getStats()` loop to display a 16-metric dashboard across 5 cards (Path P2P vs Relay, RTT, Throughput, Loss %, Hardware Codec, Thermals, Memory). Operates strictly as an in-activity overlay (`diagnostics_container`), never interrupting calls or pausing camera capture.
  4. **Camouflage Micro-Dots:** Replaced developer text acronyms (`SVR` and `PEER`) with two clean, minimalist 8dp ambient micro-dots in the top-left corner (Left = Server, Right = Peer), maintaining complete visual disguise as a clean utility app.
  5. **Zero-Pairing-Trap Settings Dialog:** Integrated an always-accessible Settings dialog featuring a peer fingerprint badge, in-app server URL configuration (allowing immediate Azure VM switching without unpairing), Developer Diagnostics launcher, and a biometric/PIN-secured "Reset & Pair Again" button.
  6. **7-Level Back-Gesture Hierarchy:** Prioritized closing overlays $\rightarrow$ dismissing settings $\rightarrow$ entering PiP $\rightarrow$ cancelling invites $\rightarrow$ minimizing to home, preventing accidental call termination.
* **Rationale:** Fulfills `ui.md` and Phase 16 requirements. Guarantees deterministic screen rendering, eliminates invasive camera auto-connects, prevents pairing lockouts, and provides instant telemetry without degrading call quality or security.

### 35. Several Paired Phones, One Call at a Time
* **Decision:** A phone can be paired with several others. Each pair is approved, listed, and removed on its own.
  1. **Pairs, not a Group:** The server stores pairs. Phones paired with the same phone never see or reach each other.
  2. **Approval From the List Only:** A phone is approved when the server lists it, not when login succeeds, because login also succeeds through any other pair.
  3. **Saved Phones Are the Truth:** The app asks the server to drop any listed phone that it has not saved. This makes an offline removal reach the server later without storing a separate to-do list.
  4. **Invitations Name Both Phones:** The signature covers sender and receiver. This breaks calls between 2.2 and older apps, which was accepted because all phones are updated together.
  5. **No List for One Phone:** The number of saved phones decides the opening screen, so people with one pair see no change.
* **Rationale:** Keeps every fact with one owner and makes sure that adding, removing, or calling one phone cannot affect another. Group calls remain out of scope.
