# DirectVC System Design & Architecture Specification

**Target Hardware:**
* **Device A:** OnePlus 12R (Qualcomm Snapdragon 8 Gen 2 / SM8550-AB)
* **Device B:** Samsung Galaxy S24 (Qualcomm Snapdragon 8 Gen 3 / SM8650)

**Operating Scope:** Strictly two known individuals. No multi-user support, no public accounts, no background services when idle, no incoming call ringing. A foreground service runs only during an active call.

---

## 1. System Philosophy & Scope

### 1.1 In-Scope Capabilities
* **Remote Pairing via the Signaling Daemon:** Public-key exchange through the daemon, verified by comparing a short code, pinning exactly one peer device per phone. Users do not need to meet in person.
* **Consent-by-Launch Automatic Connect:** Opening the app represents intent to call. When both devices are open, the call establishes automatically.
* **Native 1080p Video:** Hardware-accelerated H.265 (HEVC) direct peer-to-peer streaming.
* **Low-Latency Screen Share:** Hardware-encoded display streaming maintaining native aspect ratios.
* **Essential In-Call Controls:** Mic mute, camera toggle/switch, screen-share toggle, and terminate call.

### 1.2 Out-of-Scope (Strictly Excluded)
* **No Ringing or Wake-Up:** No Google FCM, push daemons, background listeners, or start-on-boot receivers.
* **No Call Acceptance UI:** No "Incoming Call", "Accept", "Decline", or "Call" buttons.
* **No Identity Bloat:** No user accounts, passwords, databases, contacts, or chat.
* **No Telemetry:** No analytics, diagnostic reporting, or third-party tracking SDKs.
* **No Stereo Audio or Effects:** No stereo mixing, beautification filters, avatars, or virtual backgrounds.

### 1.3 Minimal Native UI
* **Plain Android Views:** The app uses one Activity with plain Android Views. Jetpack Compose and Material 3 are not used.
* **Video Surfaces:** Local and remote video render through `SurfaceView`-based renderers.
* **Controls:** A few `ImageButton`s with vector icons cover the in-call controls.
* **Dependencies:** `material-icons-extended` and `zxing` are not used. Pairing needs no QR code library.

---

## 2. Operational Call Lifecycle

```mermaid
sequenceDiagram
    autonumber
    actor U1 as User 1 (City A)
    actor U2 as User 2 (City B)
    participant P1 as Phone A (OnePlus 12R)
    participant L as Laptop (Tailscale Funnel)
    participant P2 as Phone B (Samsung S24)

    Note over U1,U2: Users agree out-of-band (Signal/WhatsApp) to call
    U1->>P1: Launches DirectVC
    U2->>P2: Launches DirectVC
    
    P1->>L: Connects via WSS (authenticates with Keystore signature)
    P2->>L: Connects via WSS (authenticates with Keystore signature)
    Note over P1,P2: App UI shows "Waiting for peer..."
    
    L->>P1: Peer Present Notification
    L->>P2: Peer Present Notification
    
    Note over P1,P2: Deterministic Offerer Selection (Lower Public Key Bytes)
    P1->>P2: Exchanges Signed Session Handshake (via Laptop relay)
    Note over P1,P2: SDP and ICE candidates sent end-to-end encrypted
    
    Note over P1,P2: Direct P2P Hole Punching (IPv6 / STUN)
    P1->>P2: Direct Bidirectional DTLS-SRTP 1080p Stream Established
    
    P1-->>L: Disconnects WSS
    P2-->>L: Disconnects WSS
    Note over L: Laptop is now idle and carries zero media
    
    alt Network Disruption (Wi-Fi to Cellular Handoff)
        P1->>L: Reconnects WSS for ICE Restart
        P2->>L: Reconnects WSS for ICE Restart
        Note over P1,P2: Each phone reconnects on its own when ICE reports disconnected
        P1->>P2: New Bidirectional P2P Path Established
        P1-->>L: Disconnects WSS
        P2-->>L: Disconnects WSS
    end
    
    alt Either User Exits / Times Out
        P1->>P2: Sends Encrypted End Call over Data Channel
        P1->>P1: Closes App -> Camera/Mic Hardware Cut Off Instantly
    end
```

### Lifecycle Rules:
1. **Out-of-Band Agreement:** Users confirm they are ready on an existing messaging channel.
2. **Launch & Rendezvous:** DirectVC opens. Both phones establish an authenticated TLS WebSocket (`wss://`) connection to the laptop signaling daemon via Tailscale Funnel.
3. **Deterministic Handshake:** The peer whose public key sorts lower in byte order acts as the dedicated WebRTC Offerer; the other acts as the Answerer.
4. **Disconnect-on-Connect:** As soon as direct peer-to-peer DTLS-SRTP media packets begin flowing, **both phones disconnect their WebSocket sessions from the laptop**. The laptop handles zero traffic during the call.
5. **Session Timeout:** If the second phone does not connect within 10 minutes, the waiting phone stops and offers Try Again.
6. **Network Recovery:** Section 2.2 defines how calls recover without user action.
7. **Call End:** A small encrypted WebRTC data channel carries End Call, camera-state, and recovery messages. If a phone disappears without sending End Call, recovery times out and the call ends.
8. **On-Demand Server:** The laptop owner runs `directvc up` before a call and keeps the daemon running until the call ends, because recovery can need it. `directvc down` takes it offline afterward.
9. **One-Time Pairing:** Pairing happens once. Later calls connect automatically.

### 2.1 Phone State Machine
Every state has a timeout, so a phone can never get stuck.

| State | Entered When | Timeout | Next State |
| :--- | :--- | :--- | :--- |
| **Waiting for Server** | App launch, or daemon unreachable | 10 minutes | Timed Out |
| **Waiting for Peer** | Daemon authentication succeeded | 10 minutes | Timed Out |
| **Handshake** | `peer_present` received | 15 seconds | Waiting for Peer |
| **Connecting** | Session keys ready, offer and answer in progress | 20 seconds | No Direct Path |
| **Connected** | First decoded video frame or audio received | None | Reconnecting if media stops |
| **Reconnecting** | Path lost or audio watchdog triggered | 60 seconds | Recovery Failed |
| **Recovery Failed** | Reconnecting timed out | None | Automatically returns to Waiting for Peer while the app stays open |
| **Call Ended** | End Call received from the peer | None | Rejoin, which returns to Waiting for Peer |
| **Timed Out** | Waiting limit reached | None | Try Again |
| **No Direct Path** | ICE failed on the first connection | None | Try Again |

**Ending a Call:** Tapping End Call sends End Call and closes the app. A phone never reconnects automatically after End Call, so the camera and mic cannot turn back on without a user action.

**Handshake Reliability:**
* Handshake messages are not resent, because signaling runs over a reliable WebSocket. If a message is lost, the 15-second handshake timeout resets the handshake, reconnects, and starts a fresh handshake. It never enters Reconnecting, which applies only to a call that was connected.
* A `hello` with a new nonce means the peer restarted its handshake. The phone discards its unfinished handshake and replies with a fresh `hello`, which prevents a transcript mismatch deadlock. A `hello` with the same nonce is ignored. An active session keeps its keys and is replaced only after the new signature verifies. Until then, the phone creates no offer and changes no WebRTC state, and messages that fail under the new handshake are still tried against the active session. Once the signature verifies, the old peer connection is closed and a new one is created.
* To save a round trip, the offerer sends its encrypted `offer` immediately after its `sig`, without waiting for the answerer's `sig`. The answerer holds the `offer` until the signature verifies, and the offerer accepts an `answer` only after verifying the answerer's signature. Any other `enc` message that arrives before the signature verifies is dropped and never ends the session.
* Repeated messages with the same `gen` are handled safely and do not change state.
* An `ice` message with an empty `cand` marks the end of candidates.
* `peer_left` during a handshake returns the phone to Waiting for Peer, and discards unused session data.
* A handshake timeout also closes and reopens the daemon connection, which clears a dead socket.

**Status Messages:** The UI clearly separates server offline, peer absent, no direct path, and reconnecting. The No Direct Path message suggests changing network.

### 2.2 Network Recovery
* **Standby Path:** Continual ICE gathering is always on. When Wi-Fi signal gets weak, at about -70 dBm, the app requests mobile data with `ConnectivityManager.requestNetwork` where available, so a backup path can take over with no signaling. The request is released when Wi-Fi recovers or the call ends, because keeping the modem active costs battery.
* **Detection:** ICE timeouts are tuned to detect a lost path in about 2 seconds.
* **Grace Period:** A phone waits 1 second for ICE to recover by itself, to avoid restarts on brief loss.
* **Peer Notification:** A phone that detects trouble sends `reconnect` over any working path. Each phone also reacts independently, because the other path may be fully lost. A phone already reconnecting ignores `reconnect`, and a phone that receives one starts recovery without sending one back.
* **Restart Path:** The offerer starts a real ICE restart with new ICE credentials and a higher `gen`, on the existing peer connection, using `enc` messages under the existing session keys. During recovery, these go over both the data channel and the daemon, because a dead path can still report its channel as open. The receiver ignores the duplicate. If the daemon is not authenticated yet, its copy is sent once it is. The phone stays in Reconnecting throughout. `peer_present` during recovery never creates a new peer connection. If no answer arrives within 5 seconds, the offerer sends a new offer with a higher `gen`, until the recovery window ends. No new Keystore signature is needed.
* **Recovery Window:** The phones keep trying for 60 seconds, then the call ends. The phone closes the peer connection, resets all session state, and returns to Waiting for Peer, where the next `peer_present` starts a fresh handshake. Nothing restarts recovery after that. Daemon-based recovery needs the laptop to be on.

### 2.3 Media Resilience
* **Audio First:** If available bandwidth falls below about 350 kbps, the sender pauses video, sends `video_paused`, and audio continues. This threshold sits above the 300 kbps video minimum, so video never exceeds the available bandwidth. Video resumes with a keyframe after bandwidth stays above about 500 kbps for 5 seconds.
* **Media Watchdog:** Connection state alone does not prove media is flowing, so the app checks WebRTC stats every second.
* **Audio Liveness:** DTX is off, so audio packets flow constantly. Missing audio is the only sign of a lost connection. No audio packets for 3 seconds moves the phone to Reconnecting, unless the peer has reported a pause.
* **Missing Video:** If the peer's camera is on, video is not paused, and no video data arrives for 3 seconds, the phone requests a keyframe, at most once every 2 seconds.
* **Decoder Stall:** If video data arrives but no frame decodes for 3 seconds, the phone reinitializes the decoder and requests a keyframe.

### 2.4 Interruption Handling

| Situation | App Behavior |
| :--- | :--- |
| App minimized | Call stays connected with camera and mic stopped, unless screen sharing. The peer sees Paused |
| App minimized while waiting | Closes the daemon connection, then reconnects when the app returns |
| Screen while waiting or in a call | Stays on with `FLAG_KEEP_SCREEN_ON` |
| Call connects | Plays a short sound, so nobody is connected without noticing |
| Volume keys | Control call volume with `setVolumeControlStream(AudioManager.STREAM_VOICE_CALL)` |
| Peer has a different protocol version | Shows Update Needed instead of failing silently |
| Device rotated | Call continues, because the call engine lives in the foreground service |
| Incoming phone call | On audio focus loss, audio and video pause and the peer sees Paused. Both resume after focus returns |
| Bluetooth or wired headset connects | Audio moves to it automatically with `AudioManager.setCommunicationDevice` |
| No headset | Audio defaults to the speaker |
| Camera or mic busy, or permission denied | Shows a clear message and continues with whatever still works |
| App crashes or is killed | When reopened, it sends a new `hello` and rejoins without pairing. The peer stays in Reconnecting |
| Peer ends the call | Shows Call Ended with Rejoin, and never reconnects automatically |
| Laptop is not on yet | Shows "Waiting for server…" and keeps retrying |

---

## 3. Cryptographic Security Architecture

```
+-------------------------------------------------------------------------------+
|                            Android Hardware Keystore                          |
|  - Private Key: Generated in hardware (StrongBox Keymaster)                   |
|  - Storage: Non-exportable, hardware-isolated silicon                          |
|  - Operations: Digital signatures only; key never enters system RAM           |
+-------------------------------------------------------------------------------+
                                    │
                                    ▼ Public Key Only
+-------------------------------------------------------------------------------+
|                      Remote Pairing via Signaling Daemon                      |
|  - Transport: Daemon relays public keys using commit-then-reveal              |
|  - Verification: Users compare an 8-digit code by voice                       |
|  - Pinning: Exactly one peer key saved; pairing locks after success           |
|  - Reset: Requires a local authenticated reset, then a new pairing            |
+-------------------------------------------------------------------------------+
```

### 3.1 Hardware Identity & Remote Pairing
* **Key Generation:** Each phone generates an EC P-256 identity keypair inside the **Android Keystore**, with `setIsStrongBoxBacked(true)` where supported and within the signing budget in section 3.6.
* **No Static Keys in APK:** The APK contains zero secrets. Extraction or decompilation reveals no credentials.
* **Trust Rule:** The laptop only relays pairing data. Pinning depends on the users comparing the code, not on trusting the laptop or Tailscale.

**Pairing Flow:**
1. **Start:** The laptop owner runs `directvc pair`, which opens one pairing slot for 10 minutes. Pairing is closed at all other times. Both users then tap Pair.
2. **Commit:** Each phone sends `Commit = SHA-256("DirectVC-commit-v1" || PublicKey || PairingNonce)`, with a random 32-byte nonce.
3. **Reveal:** Each phone reveals its public key and nonce only after receiving the other phone's commitment, then verifies the commitment it received.
4. **Compare:** Both phones compute `SHA-256("DirectVC-code-v1" || PK_low || PK_high || Nonce_low || Nonce_high)`, read the first 8 bytes as an unsigned big-endian integer, and display it modulo 100,000,000 as 8 digits with leading zeros. The users compare it on a live voice call and each taps Match.
5. **Pin:** Each phone writes exactly one trusted public key to protected storage and locks pairing.
6. **Approve:** The laptop owner runs `directvc approve <code>` with the same 8-digit code. Existing keys remain active until then.

**Pairing Rules:**
* **No Shared Secret:** The code is compared, not used as a key, so seeing it does not help an attacker after pairing.
* **Attack Limit:** Commitments stop the laptop from choosing keys after seeing the other phone's values, so one forgery attempt has about a 1 in 100 million chance of matching.
* **Rate Limit:** A mismatch or timeout aborts the attempt and stores nothing. Three failed attempts close the pairing window.
* **Locked Phones:** A paired phone refuses new pairing until reset.
* **Reset:** Reset requires the phone's screen lock, then deletes the identity key and pinned peer. To replace a lost phone, reset the remaining phone, pair the replacement remotely, and approve the new keys on the laptop.

### 3.2 Session Handshake & Replay Defense
The laptop, Tailscale Funnel, and the network are treated as untrusted during every handshake.

1. **Hello:** Each phone creates a random 32-byte nonce $N$ and an ephemeral X25519 key $E$ in memory, then sends both through the daemon.
2. **Transcript:** Each phone computes one transcript covering both identities, nonces, and ephemeral keys, sorted by public key byte order:
$$\text{Transcript} = H\big(\text{"DirectVC-v1"} \parallel PK_{\text{low}} \parallel PK_{\text{high}} \parallel N_{\text{low}} \parallel N_{\text{high}} \parallel E_{\text{low}} \parallel E_{\text{high}}\big)$$
3. **Signature:** Each phone signs once for the session and verifies the other's signature against its pinned key:
$$\text{Signature} = \text{Sign}_{K_{\text{private}}}\big(\text{"DirectVC-session-v1"} \parallel \text{Role} \parallel \text{Transcript}\big)$$
4. **Session Keys:** HKDF over the X25519 shared secret and transcript derives one AES-256-GCM key per direction.
5. **Encrypted Signaling:** All SDP, DTLS fingerprints, and ICE candidates are encrypted end-to-end under these keys. The laptop and Tailscale Funnel see only encrypted bytes, message sizes, and timing.

* **Freshness:** Each phone's own nonce proves the peer's signature is new, so a hacked laptop cannot replay an old handshake. Device clocks are not used.
* **Message Ordering:** AES-GCM nonces come from a per-direction counter, never from the time. A counter value is never used twice, even when several threads send messages. Section 7.3 defines how repeated, late, and invalid messages are handled. None of them can end a session.
* **Offer Binding:** Every offer carries an ICE generation number, and every answer includes the hash of the offer it answers. This is checked for every answer, including ICE restarts, and an answer for an older `gen` is dropped.
* **Verify Before Parsing:** Signatures and AES-GCM tags are verified **before** any SDP or ICE candidate string reaches the WebRTC parser.
* **Key Lifetime:** Session keys live in memory only and are erased when the call ends.
* **Daemon Access:** The daemon issues a random challenge on connection, and the phone signs it to prove it is an approved device. This only controls access to the daemon and is not part of end-to-end trust.

### 3.3 Media Stream Security
* **Transport Encryption:** WebRTC media is encrypted via **DTLS-SRTP**.
* **Enforced Cipher Suites:** Only `SRTP_AEAD_AES_256_GCM` is offered for media, which may require a WebRTC build patch. DTLS is capped at version 1.2, because the cipher list does not control DTLS 1.3 suites. It must use ephemeral key exchange, ECDSA certificates, and AES-256-GCM.
* **Negotiation Check:** Both phones confirm the negotiated DTLS and SRTP ciphers from WebRTC stats as soon as the connection is up, and abort if either is not allowed. A missing or unknown cipher value counts as not allowed.
* **Zero Frame-Level Bloat:** SFrame / Insertable Streams are excluded. DTLS-SRTP is strictly end-to-end between the two devices because the DTLS fingerprints travel inside SDP encrypted with the session keys, and those keys come from a handshake verified against the pinned identities. The certificates themselves are not signed by the identity keys.

### 3.4 OS-Level App Hardening
* `FLAG_SECURE` set on the window to prevent OS-level screen leaks and task switcher snapshots.
* `android:allowBackup="false"` and `android:dataExtractionRules` in manifest to prevent backup and device-to-device transfer of app data.
* Cleartext network traffic explicitly prohibited (`android:usesCleartextTraffic="false"`).
* Camera and microphone access bound strictly to active foreground execution. Zero audio/video capture when minimized (unless screen sharing is explicitly active).
* The call engine runs in a foreground service for the whole call, so minimizing the app or rotating the device cannot freeze the connection. The Activity only draws the UI. The service starts while the app is in the foreground and stops when the call ends.
* Service types are set from the permissions actually granted, because requesting `camera` or `microphone` without permission throws an error. If both are denied, no service starts and the app shows a clear message.
* Screen sharing adds the `mediaProjection` type to that service, only by a user action during a call, and removes it when sharing ends. Android 14+ requires a new user consent for each sharing session.
* A clear in-app indicator and the service notification show whenever the screen is being shared.

### 3.5 Update Policy
* WebRTC security releases are checked monthly, and the custom build is rebuilt whenever a relevant fix is available.
* Updates are delivered as signed APKs. The signing key is kept offline, and Android rejects updates signed with a different key.
* Release builds must use a dedicated release signing key and never the debug key.
* Both phones must be updated, as older builds keep their known bugs. A protocol version mismatch shows Update Needed.
* **First Install:** Android has no earlier signature to compare against, so a tampered first APK would break all security. Users compare the APK's SHA-256 on a voice call before installing.
* **Samsung Auto Blocker:** This can block sideloaded apps on the S24, so it may need to be turned off during installation.

### 3.6 Security Performance Budget
Security must not visibly slow the call:

* **Signing:** Each phone signs at most once to access the daemon and once per session handshake. Each signature must complete within 300 ms. If StrongBox exceeds this on a device, use the TEE-backed Keystore instead.
* **Parallel Startup:** Ephemeral keys and ICE gathering start at launch, so they are ready before the peer appears.
* **Signaling:** Trickle ICE candidates use fast AES-GCM session encryption instead of per-message signatures.
* **Recovery:** ICE restart reuses session keys, so network recovery needs no Keystore operation.
* **Media:** SRTP uses AES-256-GCM, which is hardware-accelerated on both chips.
* **Review:** The pairing and handshake protocol must have an independent cryptographic review before production. Use vetted libraries and do not implement primitives.

### 3.7 Device Log
Debug and release builds keep a small local log, so problems on either phone can be diagnosed later. It is a diagnostic log, not call history or telemetry.

* **Size:** Two rotating 1 MB files in app-private storage, so the total never exceeds 2 MB.
* **Age:** Entries older than 7 days are deleted.
* **Allowed Content:** Time, app version, call state changes and failure reasons, handshake step, connection and ICE state, negotiated cipher names, codec and `encoderImplementation`, a bitrate and frame-rate summary every 10 seconds during a call, and app crashes.
* **Never Logged:** Keys, nonces, signatures, session data, SDP, ICE candidates, IP addresses, the server address, the pairing code, or any message contents.
* **Fixed Events:** Log entries use fixed event names and checked values. Raw exception messages, SDP, and server data are never written directly.
* **Performance:** Writing happens on a background thread and can never block or end a call. If the log cannot be written, the app continues.
* **Sharing:** Nothing leaves the phone automatically. A Share Logs action on the Waiting and error screens uses Android's share menu, so it needs a user action.
* **Protection:** The log is excluded from backups and deleted by Reset.
* **Debug Builds:** These also write to `adb logcat` and show a short on-screen status line.

---

## 4. Hardware-Accelerated Video Pipeline

### 4.1 Silicon Architecture
* **OnePlus 12R:** Qualcomm Snapdragon 8 Gen 2 (`SM8550-AB`)
* **Samsung Galaxy S24:** Qualcomm Snapdragon 8 Gen 3 (`SM8650`)

Both chipsets house dedicated Adreno Video Processing Units (VPU) and Spectra ISPs, supporting hardware H.265 encoding via `c2.qti.hevc.encoder` and decoding via `c2.qti.hevc.decoder`.

```
[Camera2 Sensor / Screen Buffer]
             │
             ▼ Zero-Copy OpenGL Surface Texture (EGLContext)
[Qualcomm Adreno VPU (c2.qti.hevc.encoder)]
             │
             ▼ H.265 NAL Units
[WebRTC SRTP Packetizer]
             │
             ▼ Direct UDP Transport
[Remote Device Adreno VPU (c2.qti.hevc.decoder)]
```

### 4.2 WebRTC Custom Build & Codec Enforcement
* **Target Architecture:** `arm64-v8a` only. Android 13+ (`minSdk 33`) to ensure platform-native `X25519` key agreement support without external dependencies. 32-bit ARM, x86, and software video codecs (libvpx VP8/VP9, openh264, AV1 software) are stripped from the compilation build where practical. Removing libvpx may need patches; if so, it stays linked but unused.
* **Custom Build Only:** Production uses the custom WebRTC build, not a prebuilt library such as `stream-webrtc-android`.
* **Repeatable Build:** The build script pins an exact WebRTC revision, works from a clean checkout, and stops if any patch fails to apply.
* **H.265 Enablement:** H.265 support is explicitly enabled in the WebRTC build, and RTP packetization is verified on both phones before other work starts.
* **Hardware Enforcement:** Implement a custom `CustomHardwareVideoEncoderFactory` and `CustomHardwareVideoDecoderFactory` querying `MediaCodecInfo.isHardwareAccelerated`. H.265 or H.264 is offered only if the device has both a hardware encoder and a hardware decoder for that codec. Software codecs are strictly excluded.
* **Fallback Strategy:** If H.265 is supported on both devices, H.265 is used. If one device only supports hardware H.264, both fall back to hardware H.264. If a phone lacks hardware video codecs, the call operates in audio-only mode.
* **Codec Failure & Restart:** If a hardware codec fails during a call, the app reinitializes it once through the customized path, calling `initEncode` or `initDecode` with saved settings and callbacks. If that fails, audio continues and the app shows a clear video error.

### 4.3 Resolution, Bitrate, and Framing

| Stream Mode | Resolution | Target FPS | Bitrate Target | Bitrate Range | Priority Rule |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Camera Feed** | 1920 × 1080 | 24–30 FPS | 2.5 Mbps | 0.3 – 6.0 Mbps | Preserves frame rate; holds 1080p as long as quality allows, then steps down to 720p/540p under real congestion |
| **Screen Share** | Native Aspect Ratio (Even dims) | 60 FPS (motion) / 15 FPS (static) | 4.0 Mbps | 0.5 – 6.0 Mbps | Preserves resolution over frame rate to keep text razor-sharp |

* **Screen Share Dimensions:**
  * OnePlus 12R (19.8:9): Rendered at **1920 × 874**
  * Samsung S24 (19.5:9): Rendered at **1920 × 886**
  * Display dimensions are clamped to even numbers to prevent macroblock boundary artifacts on the VPU. WebRTC may round further, such as to multiples of 16, so the final output size must be verified on both phones.
* **Rotation:** Camera and screen-share streams handle portrait and landscape, with resolution recalculated for screen share when the device rotates.
* **Starting Bitrate:** Calls start at about 2.5 Mbps on Wi-Fi and strong 5G, so video is clear from the first frame. On LTE or weak signal they start at about 1.0 Mbps, to avoid an early stall.
* **Low Light:** The camera auto-exposure range is about 24–30 FPS instead of a fixed 30, because a locked frame rate limits exposure and makes dim rooms dark and noisy.
* **High-Bitrate Use:** The 6 Mbps camera limit is used only when the network allows it. It uses up to about 2.7 GB/hour of video data and adds some heat.
* **Keyframes:** Use intra-refresh where both chips support it, and send full keyframes only at call start or on request. This avoids periodic quality pulsing and bitrate spikes. It must be tested on both phones.
* **Resolution Thresholds:** Resolution scaling is tuned to be less eager than the default, while still moving to a clean 720p when 1080p would look blocky.
* **Low Latency Flags:** MediaCodec configured with `KEY_PRIORITY = 0` (Realtime) and decoder configured with `KEY_LOW_LATENCY = 1`.
* **Zero-Copy Memory Path:** Video frames flow directly from camera sensor textures to the hardware encoder via OpenGL ES texture IDs, preventing expensive frame copies through system RAM.

---

## 5. Audio Pipeline Specification

* **Codec:** **Opus (IETF RFC 6716)**
* **Channels & Frequency:** **Mono, 48 kHz** Fullband. (Stereo is omitted to save bit budget on voice calls).
* **Target Bitrate:** **32 kbps Constant Bitrate (CBR)**.
* **DTX Disabled (Traffic Analysis Defense):** Discontinuous Transmission is turned **OFF**. At 32 kbps, constant audio transmission costs only ~14 MB/hour while hiding conversational cadence in the audio stream from network eavesdroppers. Video traffic can still reveal general activity.
* **Framing & Algorithmic Delay:** 20 ms audio packets (~26.5 ms total algorithmic delay including lookahead).
* **In-Band FEC:** Enabled. Isolated packet losses can be reconstructed using predictive redundancy without requesting retransmissions. Burst losses may still be audible.
* **Echo Cancellation:** Platform hardware AEC (`android.media.audiofx.AcousticEchoCanceler`) will be benchmarked against WebRTC software `AEC3`. Exactly one implementation will be retained; dual-cancellation is strictly disabled.
* **Bandwidth Hierarchy:** During severe packet congestion, video bitrate steps down first; audio allocation (32 kbps) is strictly protected.

---

## 6. Thermals, Power, and System Resource Budget

### 6.1 Honest System Power Reality
Hardware VPU encoding significantly lowers CPU overhead, but **does not make the phone cold**. Total thermal load is distributed across multiple subsystems:
* Camera Sensor & ISP: ~0.8W – 1.2W
* Cellular 5G Modem / Wi-Fi Radio: ~0.7W – 1.5W
* Display Panel (AMOLED): ~0.8W – 1.4W
* Adreno VPU Hardware Processing: ~0.4W – 0.6W
* CPU (Audio DSP, Network Crypto, Rendering, Pacing): ~0.6W – 1.0W
* **Total Estimated System Power:** **~3.3W – 5.7W**

These are unmeasured estimates and must be confirmed on both phones.

### 6.2 Thermal Mitigation Measures
1. **Dynamic Thermal Headroom Monitoring:**
   * App registers an `OnThermalStatusChangedListener` and queries `PowerManager.getThermalHeadroom()`.
   * If thermal headroom approaches critical thresholds, the app proactively scales camera resolution (1080p $\rightarrow$ 720p) and caps frame rate before the Android kernel triggers aggressive CPU thermal throttling. 1080p is kept until the phone is close to throttling.
2. **Display Refresh Rate Clamping:**
   * Modern LTPO displays on the 12R and S24 default to 120 Hz.
   * DirectVC invokes `Surface.setFrameRate()` with `Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE` on the video rendering surface, using 30 for camera and 60 for moving screen share. This prevents the GPU from compositing identical frames at 120 Hz.
3. **Camera Sensor Shutdown on Inactivity:**
   * While waiting for the peer or while the camera is muted, the `CameraCaptureSession` is halted completely. The camera ISP draws zero power during idle waiting.
   * The camera starts as soon as Peer Present arrives, in parallel with the handshake, so the first frame is ready when the connection opens.
4. **Low-Latency Wi-Fi Lock:**
   * Holds `WifiManager.WIFI_MODE_FULL_LOW_LATENCY` during active calls to disable carrier power-save polling on the Wi-Fi chip.
5. **Lightweight Rendering:**
   * `SurfaceView` lets video use the display's hardware overlay where possible, which can reduce power and display delay. WebRTC's renderer still uses GL, so full overlay rendering would need custom work.

### 6.3 Test-Driven Optimizations
Add these only if measurements show a need:
* **`PerformanceHintManager`:** Apply to media threads if testing shows stutter under load.
* **Jitter Buffer Tuning:** Lower the delay on stable networks while keeping it adaptive, because setting it too low causes stutter.
* **Baseline Profiles:** Add last to improve launch time. The benefit is small because the app is small.

---

## 7. Signaling Daemon & Network Traversal

### 7.1 Laptop Signaling Daemon via Tailscale Funnel
* **Daemon Implementation:** A minimal Go WebSocket daemon running locally on your laptop. Section 7.3 is the exact specification.
* **Access Layer:** The daemon listens on `localhost` and is exposed over the public internet using **Tailscale Funnel**. Tailscale runs on the laptop only, so the phones need no VPN or Tailscale app.
  * No home router ports (Port Forwarding) are opened.
  * Reached via a stable `wss://<machine>.<tailnet>.ts.net` address, with no custom domain needed.
  * Funnel's current limits and WebSocket support must be confirmed in testing. If it is unsuitable, Cloudflare Tunnel with a custom domain is the alternative.
  * The server address is entered on the Pair screen and stored locally, so the daemon can move without a rebuild or a settings screen. The app has no default address and makes no connection until one is entered.
* **Availability:** The daemon runs on demand and is offline between calls. The laptop must be on, awake, and online for pairing, connecting, and any recovery that needs the daemon. An established call continues while the laptop is unavailable unless its direct path breaks, so it stays on until the call ends.
* **State & Authentication:**
  * Stores only the two approved public keys in a static configuration file, updated only by the local approval command.
  * Holds no databases, user registries, call logs, or message history.
  * Issues a random challenge to authenticate each phone connection.
  * Provides one pairing slot and relays pairing messages without being able to approve them.
  * Relays encrypted handshake messages only, and never sees SDP, ICE candidates, or fingerprints in plaintext.
  * Phones close their own connections once P2P is established.
* **Daemon Hardening:** Runs as a non-admin user with rate limiting on all connections. No router ports are opened.

### 7.2 NAT Traversal & Connectivity
1. **Direct P2P via IPv6 (Primary):**
   * Both Reliance Jio and Bharti Airtel provide native dual-stack IPv6.
   * Devices discover their global IPv6 endpoints and connect directly without NAT traversal friction.
2. **STUN over IPv4 (Secondary):**
   * Uses a public, stateless STUN endpoint (`stun.cloudflare.com:3478` or `stun.l.google.com:19302`) for UDP hole punching on IPv4 networks. Symmetric NATs can still block this path.
3. **TURN Fallback Policy:**
   * **TURN is omitted in Phase 1.** TURN will not be hosted on the laptop, as relaying 1080p video would congest residential home broadband.
   * If real-world testing between City A and City B encounters symmetric-to-symmetric carrier NAT deadlocks that IPv6 cannot bypass, a dedicated Coturn relay will be deployed on a minimal independent cloud VPS (budgeting ~$3.50/mo + IPv4 fee + ~1.1 GB/hr bandwidth egress).

### 7.3 Signaling Daemon Specification

#### Program
* **Binary:** One static Go binary named `directvc`, with source in `server/`. Its only third-party dependency is `github.com/coder/websocket`.
* **Listen Address:** `127.0.0.1:8787`, path `/ws`. It never binds to a public interface.
* **Funnel:** Turned on and off with the daemon by `directvc up` and `directvc down`, mapping public HTTPS to local port 8787.
* **Startup:** A systemd user service, `directvc.service`, runs `directvc serve` as the normal laptop user and restarts on failure. It is started on demand, not at boot.

#### Laptop Setup
* **One-Time Setup:** Install Tailscale, allow Funnel for this laptop, and allow the normal user to manage Funnel without `sudo`.
* **Key Expiry:** Tailscale key expiry is turned off for this laptop in the Tailscale admin console.
* **Before a Call:** Tailscale does not start at boot, so the laptop owner runs `sudo systemctl start tailscaled` first. If Tailscale is stopped, `directvc up` prints that command and exits without starting anything.
* **During a Call:** `directvc up` blocks sleep, including when the lid closes, until `directvc down` runs. The block uses `systemd-inhibit` with `sleep:handle-lid-switch`, and is released whenever the daemon exits, including idle shutdown.
* **Failed Steps:** If any step of `directvc up` or `directvc down` fails, the command says which step failed and exits with an error. It never reports success for a step that did not work. `directvc up` also fails if the daemon is not running or the sleep block was not taken.
* **Forgotten Server:** The daemon goes offline by itself 4 hours after the last phone connection. A shorter limit could stop it during a long direct call, because phones disconnect from it once connected.
* **Live Check:** `directvc up` reports the local daemon and `tailscale funnel status`. It cannot fully prove public access, because the laptop may resolve its Tailscale name locally. A phone showing that the server is live is the real test.

| Command | Purpose |
| :--- | :--- |
| `directvc up` | Starts the daemon service and Funnel, blocks sleep, and reports status |
| `directvc down` | Stops Funnel and the daemon, however it was started, and releases the sleep block |
| `directvc pair` | Opens the pairing slot for 10 minutes |
| `directvc serve` | Runs the daemon, used by the service |
| `directvc pending` | Shows any completed pairing waiting for approval, with its code and key fingerprints |
| `directvc approve <code>` | Replaces the approved keys with the pending pair, only if the code matches |

#### Files
Directories use mode `0700` and files use mode `0600`. Writes use a temporary file and atomic rename.

| File | Contents |
| :--- | :--- |
| `~/.config/directvc/approved_keys.json` | `{"keys": ["<key>", "<key>"]}` |
| `~/.local/state/directvc/pending.json` | `{"keys": ["<key>", "<key>"], "code": "12345678", "expires_unix": 1790000000}` |

The daemon reads `approved_keys.json` on each authentication, so approval needs no restart. A pending pair expires after 30 minutes.

#### Encoding
* **Public Keys:** X.509 SubjectPublicKeyInfo DER (the Android `PublicKey.getEncoded()` format).
* **Signatures:** ECDSA P-256 with SHA-256, ASN.1 DER format.
* **Binary Fields:** Base64url without padding.
* **Key Order:** `low` and `high` mean byte order of the DER public keys.
* **Role:** One byte: `0x01` for offerer, `0x02` for answerer.

#### Signature Labels
Every identity signature starts with a unique label, so a signature made for one purpose cannot be reused for another.

| Purpose | Signed Bytes |
| :--- | :--- |
| Daemon access | `"DirectVC-daemon-v1" \|\| Challenge` |
| Pairing confirmation | `"DirectVC-pair-confirm-v1" \|\| PK_low \|\| PK_high \|\| Nonce_low \|\| Nonce_high` |
| Session handshake | `"DirectVC-session-v1" \|\| Role \|\| Transcript` |

#### Daemon Messages
Each WebSocket message is one JSON text frame with `"v": 1` and a type field `"t"`.

| Type | Direction | Fields | Meaning |
| :--- | :--- | :--- | :--- |
| `challenge` | Daemon to phone | `nonce` | Random 32 bytes, sent on connection |
| `auth` | Phone to daemon | `mode`, `key`, `sig` | `mode` is `call` or `pair` |
| `auth_ok` | Daemon to phone | None | Authentication succeeded |
| `peer_present` | Daemon to phone | None | Both approved phones are connected |
| `peer_left` | Daemon to phone | None | The other phone disconnected |
| `pair_ready` | Daemon to phone | None | Both pairing phones are connected |
| `relay` | Both | `data` | Opaque payload forwarded unchanged to the other authenticated phone |
| `pair_confirm` | Phone to daemon | `keys`, `nonces`, `sig` | Sent after Match, with values in low then high order |
| `pair_done` | Daemon to phone | None | Pairing is pending laptop approval |
| `pair_failed` | Daemon to phone | `reason` | Pairing was aborted |

#### Phone-to-Phone Payloads
These travel inside `relay.data` as JSON, encoded as UTF-8 and then base64url. The daemon does not parse them.

| Type | Fields | Protection |
| :--- | :--- | :--- |
| `commit` | `c` | Pairing commitment |
| `reveal` | `key`, `nonce` | Checked against the commitment |
| `hello` | `n`, `e`, `proto`, `app` | `n` and `e` are covered by the session signature. A `proto` mismatch shows Update Needed |
| `sig` | `s` | Verified against the pinned key |
| `enc` | `ctr`, `ct` | AES-256-GCM |

An `enc` payload decrypts to one of these messages:

| Type | Fields |
| :--- | :--- |
| `offer` | `gen`, `sdp` |
| `answer` | `gen`, `offer_hash`, `sdp` |
| `ice` | `gen`, `mid`, `mline`, `cand` |

* **Key Derivation:** HKDF-SHA256 with the transcript as salt, and `info` set to `"DirectVC-offerer-to-answerer-v1"` or `"DirectVC-answerer-to-offerer-v1"`.
* **AES-GCM Nonce:** 4 zero bytes followed by the 8-byte big-endian counter `ctr`, starting at 1 for each direction.
* **Additional Data:** The label `"DirectVC-enc-v1"` followed by the 8-byte counter.
* **Receiving `enc`:** The receiver verifies the AES-GCM tag before it looks at or changes any counter state. Then:
  * **Invalid tag:** The message is dropped. It never ends the session, because anyone on the relay path could send one.
  * **Already accepted counter:** The message is a duplicate and is not processed again.
  * **New counter:** The message is accepted, even if it arrives late. The receiver remembers the last 64 counters, because the data channel and daemon paths can deliver out of order.
  * **Older than the 64-counter window:** The message is dropped.

**Data Channel Messages:** These are JSON messages over the DTLS-encrypted data channel: `end_call`, `camera` with `on`, `paused` with `on`, `video_paused` with `on`, and `reconnect`. ICE restart messages sent over the data channel still use `enc`.

#### Connection Rules
1. The daemon sends `challenge` as soon as a phone connects. The phone must send `auth` within 5 seconds.
2. A connection joins the call room or pairing slot only after its signature is verified.
3. `mode: call` requires the key to be in `approved_keys.json`. If the file is empty or missing, every call authentication is rejected.
4. `mode: pair` accepts any valid P-256 key, but only while the pairing window is open and its single slot is free. Otherwise the connection is rejected.
5. Only the two authenticated phones in the same room or slot can exchange `relay` messages. Unauthenticated connections receive nothing except `challenge`.
6. Relay messages are never queued. If the other phone is absent, they are dropped.
7. A new connection with the same key replaces the old one, which is closed with code `4409`.

#### Pairing Rules
1. The daemon relays `commit` and `reveal` without parsing them.
2. After both phones send `pair_confirm`, the daemon checks that keys and nonces match and verifies both signatures.
3. It computes the same 8-digit code, writes `pending.json`, and sends `pair_done`. Approval is never automatic.
4. A timeout, invalid confirmation, or early disconnect counts as a failure and sends `pair_failed`.

#### Reconnection
* During network recovery, the phones send `enc` messages with the existing session keys, a higher `gen`, and continuing counters. Both paths share one counter sequence per direction.
* If a `hello` arrives during a session, the peer has restarted. The phone runs a new handshake, and replaces the old session only after the signature verifies.
* If the daemon is unreachable, the app shows "Waiting for server…" and retries automatically after 1, 2, 4, 8, then every 10 seconds. The user does not need to reopen the app.
* Retrying stops at the existing limits: 10 minutes when waiting to connect, and 60 seconds during call recovery.
* Each retry is a new connection with a new daemon challenge.
* A pairing interrupted by a daemon restart fails and must be started again. Approved keys are unaffected.

#### Limits
Limits are global, because the daemon sits behind Funnel and does not rely on client IP addresses.

| Limit | Value |
| :--- | :--- |
| Concurrent connections | 8 |
| New connections | 30 per minute |
| Authentication timeout | 5 seconds |
| Maximum message size | 64 KiB |
| Messages per connection | 50 per second |
| WebSocket ping interval | 20 seconds, closing after 60 seconds without a response |
| Waiting in the call room | 11 minutes |
| Pairing window | 10 minutes |
| Failed pairing attempts | 3 per window, then the window closes |
| Daemon idle shutdown | 4 hours after the last phone connection |

| Close Code | Meaning |
| :--- | :--- |
| `4400` | Invalid message |
| `4401` | Authentication failed |
| `4403` | Key is not approved |
| `4408` | Timed out |
| `4409` | Replaced by a newer connection |
| `4429` | Rate limit reached |

#### Logging
The daemon logs startup and internal errors only. It never logs keys, IP addresses, connection events, message contents, or call activity.

---

## 8. Implementation Verification Targets

Before production sign-off, verify these empirical metrics on both devices across Wi-Fi and 5G cellular:

| Metric | Target | Verification Method |
| :--- | :--- | :--- |
| **Call Establishment Time** | < 2.0 seconds | Measured from both phones joining the daemon to the first decoded video frame |
| **End-to-End Latency** | < 200 ms | Direct glass-to-glass optical latency test |
| **Continuous 1080p Call Duration** | $\ge$ 30 minutes | Maintained without thermal shutdown or frame rate drop below 24 FPS |
| **Hardware Codec Verification** | 100% hardware | WebRTC `encoderImplementation` stat confirming `c2.qti.hevc.encoder` on both phones |
| **Keystore Signature Time** | < 300 ms | Timed on both phones with StrongBox, then TEE if needed |
| **Zero Idle Drain** | 0.00% background | Verify zero background services, broadcast receivers, or wake locks when closed |
| **Reconnection on Network Switch** | < 3.0 seconds | Wi-Fi toggle during active call with laptop awake |
| **Short Signal Loss** | Recovers automatically | 10-second airplane mode test during a call |
| **Weak Network** | Audio continues | Bandwidth limited below 350 kbps, video pauses then resumes |
| **Backgrounding** | Call survives 5 minutes | App minimized and screen locked during a call |
| **Crash Rejoin** | Rejoins without pairing | App force-stopped and reopened during a call |
| **End Call** | Never reconnects automatically | End Call with both apps left open on the other phone |
| **Video Pause** | No false Reconnecting | Bandwidth limited until video pauses, with audio still flowing |
