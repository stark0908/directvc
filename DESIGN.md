# DirectVC System Design & Architecture Specification

**Target Hardware:**
* **Device A:** OnePlus 12R (Qualcomm Snapdragon 8 Gen 2 / SM8550-AB)
* **Device B:** Samsung Galaxy S24 (Qualcomm Snapdragon 8 Gen 3 / SM8650)

**Operating Scope:** A few people who know each other. Each pair of devices is approved on the server, and calls are always between two. No group calls, no public accounts, no background services when idle, no incoming call ringing. A foreground service runs only during an active call.

---

> **Status:** Re-verified against the code on the `quality` branch (v2.0.1 plus the call quality ladder, planned for v2.0.2; 2026-11-18). Support for several paired phones and the Linux app were added in v2.2 (2027-01-01), checked by automated tests and a first call between a phone and a laptop. It describes what the app does today; verification targets and future work are labelled explicitly. Background and calibration for the quality ladder live in `docs/CALL_QUALITY_LADDER.md`. Device-specific performance, security, and lifecycle behavior require the tests in section 8.

## 1. System Philosophy & Scope

### 1.1 In-Scope Capabilities
* **Remote Pairing via the Signaling Daemon:** Public-key exchange through the daemon, verified by comparing a short code, pinning each peer device. A phone can be paired with several others and calls them one at a time. Users do not need to meet in person.
* **Calm Standby & Explicit Mutual Call Consent:** Opening the app establishes an authenticated signaling session and enters calm standby (*"Waiting for the other person…"*) with subtle ambient micro-dots. When both devices are online, the UI displays `[ Start Call ]`. Calls connect only after mutual consent via in-app invitations (`call_request` / `call_accepted`), preventing unexpected camera/mic exposure. If both peers tap `[ Start Call ]` simultaneously, glare handling accepts the incoming invitation and begins the handshake without an extra confirmation.
* **Adaptive Video:** Hardware-accelerated H.265 (HEVC) direct peer-to-peer streaming. The user picks SD (up to 540p30, the default), HD (up to 720p30), or FHD (up to 1080p30); the lower choice of the two phones applies. Within that limit an app-level quality ladder picks the camera resolution from 144p to the top (section 4.3). Hardware H.264 is the fallback.
* **Low-Latency Screen Share:** Hardware-encoded display streaming maintaining native aspect ratios.
* **Essential In-Call Controls:** Mic mute, camera toggle/switch, screen-share toggle, and terminate call.

### 1.2 Out-of-Scope (Strictly Excluded)
* **No Background Ringing or Wake-Up:** No Google FCM, push daemons, background listeners, or start-on-boot receivers. Invitations are in-app only while both devices are actively open.
* **No Identity Bloat:** No user accounts, passwords, databases, contacts, or chat.
* **No Telemetry:** No analytics, diagnostic reporting, or third-party tracking SDKs.
* **No Stereo Audio or Effects:** No stereo mixing, beautification filters, avatars, or virtual backgrounds.

### 1.3 Minimal Native UI & Disguise
* **Plain Android Views:** The app uses one Activity with plain Android Views. Jetpack Compose and Material 3 are not used.
* **Camouflage:** Publicly labeled as "Reminder" with neutral system styling and two 8dp ambient micro-dots (left = Server, right = Peer) replacing technical text labels.
* **Video Surfaces:** Local and remote video render through `SurfaceView`-based renderers.
* **Controls:** A few `ImageButton`s with vector icons cover the in-call controls.
* **Dependencies:** Only `androidx.core`, `appcompat`, `annotation`, OkHttp (WebSocket client), and the bundled `libwebrtc.aar`. `material-icons-extended` and `zxing` are not used. Pairing needs no QR code library.

---

## 2. Operational Call Lifecycle

```mermaid
sequenceDiagram
    autonumber
    actor U1 as User 1 (City A)
    actor U2 as User 2 (City B)
    participant P1 as Phone A (OnePlus 12R)
    participant L as Laptop/Server (WSS Relay)
    participant P2 as Phone B (Samsung S24)

    Note over U1,U2: Users open app; ambient micro-dots reflect connection
    U1->>P1: Launches DirectVC (Disguised as "Reminder")
    U2->>P2: Launches DirectVC (Disguised as "Reminder")
    
    P1->>L: Connects via WSS (authenticates with Keystore signature)
    P2->>L: Connects via WSS (authenticates with Keystore signature)
    L->>P1: Peer Present Notification (Green micro-dot)
    L->>P2: Peer Present Notification (Green micro-dot)
    Note over P1,P2: App enters Standby showing [ Start Call ]
    
    alt Explicit Mutual Invitation
        U1->>P1: Taps [ Start Call ]
        P1->>L: Signed call_request (TLS transport)
        L->>P2: Relays call_request
        P2->>P2: Shows Incoming Call [ Accept ] / [ Decline ]
        U2->>P2: Taps [ Accept ]
        P2->>L: Signed call_accepted (TLS transport)
        L->>P1: Relays call_accepted
    else Simultaneous Invitation Auto-Accept
        Note over U1,U2: Both users tap [ Start Call ] simultaneously -> Auto-Accepted
    end
    
    Note over P1,P2: Deterministic Offerer Selection (Lower Public Key Bytes)
    P1->>P2: Exchanges Signed Session Handshake (via Relay)
    Note over P1,P2: SDP and ICE candidates sent end-to-end encrypted
    
    Note over P1,P2: Direct P2P Hole Punching (IPv6 / STUN)
    P1->>P2: Direct Bidirectional DTLS-SRTP Stream (quality ladder, 144p up to the lower of both phones' modes)
    
    Note over P1,L: WSS stays open as an encrypted control path; it carries zero media
    
    alt Network Disruption (Wi-Fi to Cellular Handoff)
        P1->>P2: reconnect (data channel and daemon relay, identical bytes)
        Note over P1,P2: Dedicated Offerer (Lower PK) initiates ICE Restart Offer
        P1->>P2: New Bidirectional P2P Path Established
    end
    
    alt Either User Ends the Call
        P1->>P2: Sends End Call over Data Channel
        P1->>P1: Ends call and releases media; shows Call Ended
    end
```

### Lifecycle Rules:
1. **Out-of-Band Agreement:** Users confirm they are ready on an existing messaging channel.
2. **Launch & Rendezvous:** DirectVC opens. Both phones establish an authenticated TLS WebSocket (`wss://`) connection to the signaling daemon.
3. **Deterministic Asymmetric Role Pinning:** The peer whose public key sorts lower in byte order ($PK_{\text{low}}$) acts as the dedicated WebRTC Offerer for both initial handshake and ICE restarts; the other ($PK_{\text{high}}$) acts as the Answerer.
4. **Connected & Control Path:** When WebRTC reports the peer connection as connected, the app verifies the negotiated ciphers (section 3.3) and enters Connected. The signaling WebSocket is **kept open** during the call as a second control path for hang-up and recovery messages; media never touches it. (The daemon closes the connections of apps before 2.2 after 11 minutes; newer apps stay connected.) When a call attempt is cleaned up, the shared signaling connection is kept for rejoin and closed only if the app is no longer in the foreground.
5. **Infinite Calm Standby:** Waiting states have no 10-minute client timeout. The app waits calmly and indefinitely (*"Waiting for the other person…"*) without prompting "Try Again". (The daemon closes only the connections of apps before 2.2 after 11 minutes; they can reconnect.)
6. **Network Recovery:** Section 2.2 defines how calls recover without user action.
7. **Call End:** A small encrypted WebRTC data channel carries End Call, camera-state, and recovery messages. If a phone disappears without sending End Call, recovery times out and the call ends.
8. **Signaling Server:** The signaling daemon can run on-demand on a laptop via Tailscale Funnel or continuously 24/7 as a systemd service on an independent cloud VPS.
9. **Explicit Mutual Consent:** Pairing happens once for each pair of phones. Subsequent sessions enter Standby and connect when both users initiate/accept a call via the UI.

### 2.1 Phone State Machine
`CallStateMachine` tracks the connection state; `CallController` owns the attempt-scoped deadlines for production calls (`CallDeadline`: invitation 45 s, handshake 15 s, connecting 20 s, recovery 60 s) and maps failures to a call outcome screen. Runtime recovery and liveness still require validation.

| State | Entered When | Timeout | Next State |
| :--- | :--- | :--- | :--- |
| **Waiting for Server** | App launch, or daemon unreachable | None (reconnects with exponential backoff 1s, 2s, 4s.. 10s) | Waiting for Peer once authenticated |
| **Waiting for Peer** | Daemon authentication succeeded | None (infinite calm standby: "Waiting for the other person…") | Standby with `[ Start Call ]` once peer appears |
| **Outgoing / Incoming invitation** | `[ Start Call ]` tapped / `call_request` received | 45 seconds | No Answer / Missed Call |
| **Handshake** | Call invitation accepted or glare auto-accepted | 15 seconds | Call Setup Failed outcome |
| **Connecting** | Session keys ready, offer and answer in progress | 20 seconds | No Direct Path outcome |
| **Connected** | WebRTC reports peer connection `CONNECTED` and ciphers verified | None | Reconnecting if the path or audio stops |
| **Reconnecting** | Path lost or audio watchdog triggered | 60 seconds | Recovery Failed outcome (Call disconnected, Rejoin) |
| **Call Ended** | End Call sent or received | None | Rejoin, which starts a new invitation |
| **Timed Out** | Legacy state; the 10-minute waiting timeouts are disabled | None | Not reached in production waiting states |
| **No Direct Path** | Direct P2P failed | None | Shows an error with a retry action; TURN is not configured |

**Ending a Call:** Tapping End Call sends End Call, releases call resources, and displays Call Ended with a Rejoin action. Starting another call requires user action.

**Handshake Reliability & Double-Buffered Crypto:**
* Handshake messages are not resent, because signaling runs over a reliable WebSocket. If a message is lost, the 15-second handshake timeout resets the handshake, reconnects, and starts a fresh handshake. It never enters Reconnecting, which applies only to a call that was connected.
* A `hello` with a new nonce means the peer restarted its handshake. To prevent rogue or out-of-order packets from destroying an active call, incoming handshakes are double-buffered in a `PendingHandshakeManager`. The active session keeps its keys intact. Once the new signature verifies against the pinned identity key, an atomic key swap occurs, the old peer connection is closed, and a new one is created.
* To save a round trip, the offerer sends its encrypted `offer` immediately after its `sig`, without waiting for the answerer's `sig`. The answerer holds the `offer` until the signature verifies, and the offerer accepts an `answer` only after verifying the answerer's signature. Any other `enc` message that arrives before the signature verifies is dropped and never ends the session.
* Repeated messages with the same `gen` are handled safely and do not change state.
* An `ice` message with an empty `cand` marks the end of candidates.
* `peer_left` during a handshake returns the phone to Waiting for Peer, and discards unused session data.
* A handshake timeout also closes and reopens the daemon connection, which clears a dead socket.

**Status Messages:** The UI displays calm, human-friendly guidance rather than developer jargon. Waiting states reassure the user (*"Waiting for the other person…" with "You can call when you both have the app open."*). The app is labelled "Reminder" and never names the person.

### 2.2 Network Recovery & Glare-Free Negotiation
* **Standby Path:** Continual ICE gathering is enabled for the peer connection. During connected calls, the app checks Wi-Fi signal and requests a cellular network when a usable signal reading is at or below -70 dBm. The request is conditional (it needs `CHANGE_NETWORK_STATE`) and does not explicitly bind the peer connection to that network. Debug builds also log default-network changes, the cellular standby path, the selected ICE path, and remote video gaps as `HANDOVER` events.
* **Detection & STUN Keep-Alive:** `iceConnectionReceivingTimeout = 2500` and `iceBackupCandidatePairPingInterval = 2000` (`CallIceConfig.kt`), so a lost path is detected in about 2.5 seconds. To prevent aggressive 20–30s mobile carrier NAT pinhole collapse on Jio and Airtel, active STUN binding keep-alives are sent every 5 seconds (`WebRTC-StunKeepAliveIntervalMs/5000/`).
* **Grace Period:** On ICE `DISCONNECTED` a phone waits 1 second for ICE to recover by itself; `FAILED` reacts immediately.
* **Peer Notification:** A phone that detects trouble sends `reconnect`. Control messages are sent as identical bytes over both the data channel and the daemon relay; if the daemon is not authenticated, its copy is queued and the daemon is reconnected. Each phone also reacts independently.
* **ICE Restart Retry:** The offerer retransmits an unanswered ICE-restart offer every 5 seconds (`ICE_RESTART_RETRY_MS`).
* **Deterministic Asymmetric Role Pinning (Glare-Free Recovery):** Roles are deterministically assigned by public key byte comparison ($PK_{\text{low}} = \text{Offerer}$, $PK_{\text{high}} = \text{Answerer}$) for both initial connection and network recovery:
  * **Dedicated Offerer ($PK_{\text{low}}$):** The only peer permitted to generate session offers and initiate ICE restarts via `startIceRestart()`.
  * **Dedicated Answerer ($PK_{\text{high}}$):** Awaits incoming offers, verifies their generation and offer-hash binding, and replies with encrypted answers.
  * **Zero WebRTC Glare:** Because offer initiation is strictly asymmetric, offer collisions cannot occur at the WebRTC signaling layer, completely bypassing the need for native `ROLLBACK`.
* **Fixed-Epoch Retransmission:** Retransmissions send the **identical SDP and generation number**. The generation number increments only when an epoch terminates (on valid answer), eliminating generation-chasing loops. Offers are mapped by generation so late answers reconcile without throwing exceptions.
* **Recovery Window:** The phones keep trying for 60 seconds, then the attempt ends with the Recovery Failed outcome ("Call disconnected" with Rejoin). The phone closes the peer connection and resets session state; a new call needs Rejoin or Start Call.
* **End of Recovery:** A call returns to Connected when WebRTC reports `CONNECTED`, or when received sound packets grow in two one-second checks in a row. The second way is needed after a short gap that WebRTC itself did not notice, because it then reports no change. The other side may still hear nothing, so after that the phone sends its connection messages over both paths for the rest of the call.
* **Repeated Offers and Answers:** During recovery each message travels over both paths. An offer is answered once; its second copy gets the same answer. An answer is applied once per generation, because WebRTC refuses a second one.
* **Stats During Recovery:** The call statistics run only while Connected, so the watchdog, network advisory, and quality ladder receive no new samples during Reconnecting. The ladder clears its estimate windows and starts them again when fresh samples arrive.

### 2.3 Media Resilience
* **Quality Ladder:** WebRTC's congestion control sets the bitrate; the app picks the camera resolution and frame rate from WebRTC's estimate (`availableOutgoingBitrate`) using the ladder in section 4.3. The sender uses `MAINTAIN_RESOLUTION`, so WebRTC does not change the resolution itself.
* **Video Never Pauses for Bandwidth:** The floor is 144p at 15 fps; the call never drops to audio only because of a weak network. `MediaWatchdog` still contains the old 350/500 kbps video pause, but `AppGraph` creates it with `bandwidthVideoPauseEnabled = false`. Audio keeps its fixed 32 kbps allocation and higher priority (section 5).
* **Camera Lost:** If another app takes the camera or the camera errors (`CameraEventsHandler.onCameraError` / `onCameraDisconnected`), the app turns the camera off as if the user had, so the peer sees camera-off instead of a frozen frame.
* **Media Watchdog:** Connection state alone does not prove media is flowing, so the app checks WebRTC stats every second. Watchdog state and packet counters are explicitly reset (`mediaWatchdog.reset()`) on connection and re-establishment, with wrap-around protection guarding against counter decreases between subsequent calls.
* **Audio Liveness:** DTX is configured off. After initial audio arrives, three consecutive samples without new audio packets trigger reconnection unless the peer has reported a pause. Startup, reconnection, and packet-counter resets re-arm a six-sample grace period.
* **Missing Video:** If the peer's camera is on, video is not paused, and no video data arrives for 3 seconds, the phone requests a keyframe, at most once every 2 seconds.
* **Decoder Stall:** If video data arrives but no frame decodes for 3 seconds, the phone requests a decoder restart and a keyframe. The restart runs on WebRTC's decoder thread at the next frame, because the decoder is bound to the thread that initialized it.
* **Remote Video Paused:** While the peer's video is paused (not on hold), the last remote frame stays on screen, dimmed, with the pause message on top.

### 2.4 Interruption Handling

| Situation | App Behavior |
| :--- | :--- |
| App minimized | Home enters Picture-in-Picture during a call. The camera pauses outside PiP or when the screen is off. Screen sharing can continue in PiP, including while projection starts. The microphone stays active. |
| App minimized while waiting | Closes the daemon connection, then reconnects when the app returns |
| Screen while waiting or in a call | Stays on with `FLAG_KEEP_SCREEN_ON`. The proximity sensor (screen off at the ear) is held only during a call when all video is off: own camera, screen share, and the peer's camera |
| Call connects | Plays a short sound, so nobody is connected without noticing. The call notification then shows a running call timer (Android's chronometer, matching the in-app timer) |
| Volume keys | Control call volume (`volumeControlStream = AudioManager.STREAM_VOICE_CALL`) |
| Peer has a different protocol version | The handshake fails and the attempt ends with Call Setup Failed. There is no dedicated Update Needed screen. `APP_VERSION` is sent in `hello` for information only and is not checked |
| Device rotated | Call continues, because the call engine lives in the foreground service |
| Incoming phone call | Handled via `AudioManager.OnAudioFocusChangeListener`. `AUDIOFOCUS_LOSS_TRANSIENT` pauses audio and `AUDIOFOCUS_GAIN` restores `MODE_IN_COMMUNICATION` and hardware AEC. During screen sharing, audio interruption pauses or resumes the shared track, and the camera preference takes effect when sharing stops. |
| Bluetooth or wired headset connects | Audio moves automatically via `AudioDeviceCallback` in priority Bluetooth → wired/USB → speaker; disconnecting headphones returns audio to the loudspeaker. The user can also pick a route (speaker, earpiece, Bluetooth, wired) in settings |
| No headset | Audio defaults to the speaker |
| Camera taken by another app or camera error | Treated as camera off (section 2.3) |
| Mic busy or permission denied | Shows a clear message and continues with whatever still works |
| App crashes or is killed | When reopened, it reconnects without pairing; a new call needs Start Call or Rejoin. The peer stays in Reconnecting until its 60-second recovery window ends |
| Peer ends the call | Shows Call Ended with Rejoin, and never reconnects automatically |
| Laptop/Server is not on yet | Shows "Connecting…" and keeps retrying with exponential backoff |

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
* **Key Generation & Security Level:** Each phone generates an EC P-256 identity keypair inside the **Android Keystore**, with `setIsStrongBoxBacked(true)` where supported and within the signing budget in section 3.6. On physical devices, key validation strictly requires `KeyProperties.SECURITY_LEVEL_STRONGBOX` or `KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT`, rejecting software or unknown keys. Generic and Google APIs emulators are permitted for local development and CI testing via hardware/fingerprint detection (`isEmulatorOrTest`).
* **No Static Keys in APK:** The APK contains zero secrets. Extraction or decompilation reveals no credentials.
* **Trust Rule:** The laptop only relays pairing data. Pinning depends on the users comparing the code, not on trusting the laptop or Tailscale.

**Pairing Flow:**
1. **Start:** The laptop owner runs `directvc pair`, which opens one pairing slot for 10 minutes. Pairing is closed at all other times. Both users then tap Pair.
2. **Commit:** Each phone sends `Commit = SHA-256("DirectVC-commit-v1" || PublicKey || PairingNonce)`, with a random 32-byte nonce.
3. **Reveal:** Each phone reveals its public key and nonce only after receiving the other phone's commitment, then verifies the commitment it received.
4. **Compare:** Both phones compute `SHA-256("DirectVC-code-v1" || PK_low || PK_high || Nonce_low || Nonce_high)`, read the first 8 bytes as an unsigned big-endian integer, and display it modulo 100,000,000 as 8 digits with leading zeros. The users compare it on a live voice call and each taps Match.
5. **Pin:** Each phone adds the other's public key to its phone list in protected storage, as "Person N", waiting for approval. The other phones in the list do not change. The app then shows the code to approve on the server.
6. **Approve:** The laptop owner runs `directvc approve <code>` with the same 8-digit code. This adds one pair and leaves every other pair alone. A phone treats another as approved only when the daemon lists it, never because login succeeded.
7. **Revoke:** To remove a pair on the server (for example after losing a phone), the administrator runs `directvc list` and then `directvc revoke <pair-id>`. `directvc revoke` alone removes every pair, `pending.json`, and the pairing-window state. These file operations are not one atomic transaction. This stops signaling and new calls within about 2 seconds. It does not end a call already in progress, because its media does not pass through the daemon.

**Pairing Rules:**
* **No Shared Secret:** The code is compared, not used as a key, so seeing it does not help an attacker after pairing.
* **Attack Limit:** Commitments stop the laptop from choosing keys after seeing the other phone's values, so one forgery attempt has about a 1 in 100 million chance of matching.
* **Rate Limit:** Invalid server-side confirmations count as failures; three recorded failures close the pairing window. A peer disconnect or pairing timeout aborts the attempt without counting as a failure.
* **Several Phones:** Pairing can start with phones already paired, but not during a call or while another phone waits for approval. The exception is a first pairing that is still waiting: starting again from the setup screen replaces it. The call connection closes while pairing runs, so the other phones see this one as offline, and it reconnects afterwards. Pairing a saved phone again keeps its name. Once the server approves a phone that is not the only one, the app asks for its name, and once for the first phone's name if it still has the default one. It does not ask during a call.
* **Remove One Phone:** Requires the screen lock. The phone's record is deleted and the daemon is told to end that pair (`unpair`). The saved list is the truth: whenever the daemon lists a phone that is not saved, the app sends `unpair` for it, so a removal made offline takes effect at the next connection.
* **Reset:** Reset requires the phone's screen lock, then deletes the identity key and every paired phone, so all of them must pair again. The old pairs stay on the daemon until the owner removes them. To replace a lost phone, run `directvc revoke <pair-id>` for each of its pairs and then pair the replacement. With two or more saved phones, the lost one can be removed in settings; a single saved phone has a Remove button only once the server has dropped the pair.

### 3.2 Session Handshake & Replay Defense
The laptop, Tailscale Funnel, and the network are treated as untrusted during every handshake.

1. **Hello:** Each phone creates a random 32-byte nonce $N$ and an ephemeral X25519 key $E$ in memory, then sends both through the daemon. The JCA algorithm is requested as `"X25519"` and falls back to the generic `"XDH"` name, because Android 13/14 expose the same curve only under `XDH` (`SessionCrypto.x25519`). Keys from both names interoperate.
2. **Transcript:** Each phone computes one transcript covering both identities, nonces, and ephemeral keys, sorted by public key byte order:
$$\text{Transcript} = H\big(\text{"DirectVC-v1"} \parallel PK_{\text{low}} \parallel PK_{\text{high}} \parallel N_{\text{low}} \parallel N_{\text{high}} \parallel E_{\text{low}} \parallel E_{\text{high}}\big)$$
3. **Signature:** Each phone signs once for the session and verifies the other's signature against its pinned key:
$$\text{Signature} = \text{Sign}_{K_{\text{private}}}\big(\text{"DirectVC-session-v1"} \parallel \text{Role} \parallel \text{Transcript}\big)$$
4. **Session Keys:** HKDF over the X25519 shared secret and transcript derives one AES-256-GCM key per direction.
5. **Encrypted Signaling:** All SDP, DTLS fingerprints, and ICE candidates are encrypted end-to-end under these keys. For these session messages, the laptop and Tailscale Funnel see encrypted payloads, sizes, and timing; pairing and signed invitation payloads are separate.

* **Freshness:** Each phone's nonce binds the peer signature to the current handshake without using device clocks. Invitations are separate: each signs the label, the hashes of the sender's and receiver's keys, the call ID and the time (section 7.3) with the identity key, so an invitation to one phone is worthless to another. `call_request`, `call_accepted`, `call_cancelled`, and `call_busy` must be within ±10 minutes of the receiver's clock; `call_declined` has no freshness check. A `call_request` whose ID equals the previous attempt or is in a process-local cache of that phone's last 50 request IDs is dropped. Replays after eviction or process restart are not prevented by that cache.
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
* The call window allows screenshots, screen recordings, and screen sharing. The call can appear in Android's recent-apps preview. A shared screen can include the Picture-in-Picture window with the peer's video.
* `android:allowBackup="false"` and `android:dataExtractionRules` in manifest to prevent backup and device-to-device transfer of app data.
* Cleartext network traffic explicitly prohibited (`android:usesCleartextTraffic="false"`).
* Camera capture pauses when the app is minimized outside PiP or the screen is off. Microphone streaming continues via the foreground service (`FOREGROUND_SERVICE_TYPE_MICROPHONE` / `PHONE_CALL`) so pocket and screen-off calls remain audible.
* `AppGraph` (one per process, created lazily by `DirectVcApplication`) owns the call engine, session router, signaling client, recovery coordinator, media controller, and watchdogs. `MainActivity` only attaches and detaches the UI and video sinks, so activity recreation does not touch the call. `CallService` is the foreground service for the call and acquires a `PARTIAL_WAKE_LOCK` and a `WIFI_MODE_FULL_LOW_LATENCY` Wi-Fi lock. Survival under OEM background restrictions requires device testing.
* Service types are set from the permissions actually granted, because requesting `camera` or `microphone` without permission throws an error. If both are denied, no service starts and the app shows a clear message.
* Screen sharing adds the `mediaProjection` type to that service, only by a user action during a call, and removes it when sharing ends. Android 14+ requires a new user consent for each sharing session.
* Camera and screen sharing use separate `SurfaceTextureHelper` instances. Engine teardown stops capture and detaches renderer sinks before disposing tracks, sources, and the peer connection. The Activity owns the shared EGL context; `CallService` clears its reference without releasing that context.
* The in-app indicator appears once screen sharing starts up, and the service notification identifies the active projection. The app can stop sharing from the call screen and handles Android's projection stop callback.

### 3.5 Update Policy
* WebRTC security releases are checked monthly, and the custom build is rebuilt whenever a relevant fix is available.
* Updates are delivered as signed APKs. The signing key is kept offline, and Android rejects updates signed with a different key.
* Release builds must use a dedicated release signing key and never the debug key.
* Both phones must be updated, as older builds keep their known bugs. A protocol version mismatch fails the handshake (Call Setup Failed).
* **First Install:** Android has no earlier signature to compare against, so a tampered first APK would break all security. Users compare the APK's SHA-256 on a voice call before installing.
* **Samsung Auto Blocker:** This can block sideloaded apps on the S24, so it may need to be turned off during installation.

### 3.6 Security Performance Budget
Security must not visibly slow the call:

* **Signing:** Each phone signs at most once to access the daemon and once per session handshake. Each signature must complete within 300 ms. If StrongBox exceeds this on a device, use the TEE-backed Keystore instead.
* **Startup:** Ephemeral session keys and the peer connection are created as part of the accepted-call handshake, not at app launch.
* **Signaling:** Trickle ICE candidates use fast AES-GCM session encryption instead of per-message signatures.
* **Recovery:** ICE restart reuses session keys, so network recovery needs no Keystore operation.
* **Media:** SRTP uses AES-256-GCM, which is hardware-accelerated on both chips.
* **Review:** The pairing and handshake protocol must have an independent cryptographic review before production. Use vetted libraries and do not implement primitives.

### 3.7 Device Log
Debug and release builds keep a small local log, so problems on either phone can be diagnosed later. It is a diagnostic log, not call history or telemetry.

* **Size:** Two rotating 1 MB files in app-private storage, so the total never exceeds 2 MB.
* **Age:** Entries older than 7 days are deleted.
* **Allowed Content:** Time, app version, call state changes and failure reasons, handshake step, connection and ICE state, active network type, failed ICE pair summary, negotiated cipher names, codec and `encoderImplementation`, every 10 seconds during a call a summary of Tx/Rx kbps and FPS plus the receive pipeline (packets, decoded frames, decoder, RTT, bandwidth estimate, loss), and app crashes. Debug builds also log a `CALL_QUALITY` line every second (mode, rung, reason, climb wait, estimate, video kbps, sizes, FPS, QP, loss, limitation, network type) and the `HANDOVER` events from section 2.2.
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
* **Target Architecture:** `arm64-v8a` only. Android 13+ (`minSdk 33`, `targetSdk 34`) for platform-native X25519 key agreement without external dependencies (requested as `X25519`, falling back to `XDH`). 32-bit ARM, x86, and software video codecs (libvpx VP8/VP9, openh264, AV1 software) are stripped from the compilation build where practical. Removing libvpx may need patches; if so, it stays linked but unused.
* **Custom Build Only:** Production uses the custom WebRTC build, not a prebuilt library such as `stream-webrtc-android`.
* **Custom Build Script:** A fresh source checkout uses the configured WebRTC revision and patch failures stop the build. An existing source tree is reused without verifying its revision; the bundled AAR provenance must be verified separately.
* **H.265 Enablement:** The custom WebRTC build script enables H.265. RTP packetization and hardware behavior on both phones remain device-verification tasks.
* **Hardware Enforcement:** Implement a custom `CustomHardwareVideoEncoderFactory` and `CustomHardwareVideoDecoderFactory` querying `MediaCodecInfo.isHardwareAccelerated`. H.265 or H.264 is offered only if the device has both a hardware encoder and a hardware decoder for that codec. Software codecs are strictly excluded.
* **Fallback Strategy:** H.265 is listed first, so it is used if both devices support it. If one device only supports hardware H.264, both fall back to hardware H.264 (offered as Constrained Baseline, `profile-level-id=42e01f`, packetization mode 1). If a phone lacks hardware video codecs, the call operates in audio-only mode.
* **Codec Failure & Restart:** If a hardware codec fails during a call, the app reinitializes it once through the customized path (`DirectVcMediaCodecCustomizer`), calling `initEncode` or `initDecode` with saved settings and callbacks. Decoder restarts always run on the decoder thread. If that fails, audio continues and the app shows a clear video error.

### 4.3 Resolution, Bitrate, and Framing

**Quality Modes** (`VideoQualityMode`):

| Mode | Top Rung | Max Video Bitrate | Starting Bitrate (call start only) | Wire Value |
| :--- | :--- | :--- | :--- | :--- |
| **SD** (default) | 540p30 | 1.5 Mbps | Network hint clamped to 0 – 1.5 Mbps | `540p` |
| **HD** | 720p30 | 2.5 Mbps | Network hint clamped to 0.6 – 2.5 Mbps | `720p` |
| **FHD** | 1080p30 | 6.0 Mbps | Network hint clamped to 1.5 – 6.0 Mbps | `1080p` |
| **Screen Share** | Native aspect ratio (even dims), long side ≤ 1920 | 6.0 Mbps | Keeps the current estimate | — |

During congestion the minimum video bitrate is always `CONGESTION_MIN_BITRATE_BPS = 0`. Camera and screen share use `MAINTAIN_RESOLUTION`; the camera's resolution comes from the ladder, and screen share keeps text sharp.

**Camera Ladder** (`QualityLadder.kt`). The camera starts at the mode's top rung and holds it through short dips. WebRTC adjusts bitrate within the current rung. The provisional levels are tuned for SD and HD. FHD keeps its previous levels and still needs phone testing.

| Mode | Descending path | Drop below in path order (kbps, 10 s avg) | Top climb (kbps, 5 s avg) | 144p exit (kbps, 10 s avg) |
| :--- | :--- | :--- | ---: | :--- |
| SD | 540p30 → 270p30 → 144p15 | 300 / 150 / — | 800 | 400 → 270p30 |
| HD | 720p30 → 360p30 → 144p15 | 450 / 250 / — | 1000 | 600 → 360p30 |
| FHD | 1080p30 → 540p30 → 270p30 → 144p15 | 1500 / 400 / 150 / — | 3000 | 1000 → 540p30 |

* **Mode Negotiation ($\min(A, B)$):**
  * The setting is stored locally (`video_quality_mode`) and defaults to SD. The old boolean setting migrates as `hd = true` → FHD and `hd = false` → SD.
  * Preferences are exchanged over the data channel (`quality_pref`). The effective mode is the lower of the two; until the peer's choice arrives, the remote side counts as HD. An unknown wire value is read as HD.
  * A mode change that raises the ceiling selects the new ceiling immediately. For example, when both peers confirm FHD, the caller moves directly from the HD fallback to 1080p30. Removing the thermal limit uses the normal climb rule.
* **Ladder Rules** (`LadderController` uses timestamped estimates from the one-second stats loop)
  * **Drop.** Move down one step on the mode's path when the average over the last ten seconds falls below the current step's drop level. If the last five seconds average below 120 kbps, drop directly to 144p15.
  * **Climb.** Jump to the mode's top when the average over the last five seconds reaches its climb level and heat permits it.
  * **Exit from 144p.** The average over the last ten seconds can also qualify for the mode's second rung. This is the only intermediate recovery step.
  * **Anti-bounce.** A drop within 60 active seconds of a climb doubles the top climb window from 5 to 10 to 20 seconds. The 144p exit uses its ten-second average and waits at least the current backoff from the start of the window. After 60 active seconds without a drop, the wait returns to five seconds.
  * **QP:** Encoder QP is collected for diagnostics only.
  * **Window reset.** A rung switch starts a fresh window. Disconnecting, deactivating the camera, or a stats gap of at least two seconds also clears the history.
* **Applying a Rung** (`VideoOutputController`, the only owner of output format and sender settings):
  * The camera keeps capturing at 720p (1080p in FHD), chosen from the encoder's capabilities (`CodecUtils.selectCameraResolution`). The rung is applied with `VideoSource.adaptOutputFormat`, so most changes need no camera restart. The camera restarts only when the mode crosses to or from FHD.
  * The 144p15 rung uses `CameraFloorProcessor`, which crops and scales to exactly 256 × 144 in landscape or 144 × 256 in portrait.
  * `setBitrate` passes a starting bitrate only at call start (from `NetworkMonitor.getRecommendedStartingBitrateBps`); later changes pass none, so WebRTC's current estimate is kept.
  * The encoder wrapper forces a keyframe on the first frame of each new size.
  * No SDP renegotiation is needed for any change.
* **Network Advisory:** Network health drives only the advisory dot (section 10.8). It never changes the mode or rung.
* **Debug Test Controls.** Debug builds read `quality_test.conf` from the app's files directory every second (`cap_kbps=`, `rung=<height>p<fps>`, `thermal=on|off`). A forced rung is fitted to the current mode's path and thermal ceiling. Release builds ignore these controls.
* **Recovery Calibration.** Prior S24 tests observed that WebRTC's upload estimate could plateau at roughly 1.5× the send bitrate. After a drop, the lower send rate may keep the estimate below the top's climb threshold even when the link can sustain more. Check recovery on cellular.
* **Encoder Scaling Settings:** The encoder wrapper reports `ScalingSettings(QP 24, 36)`; with `MAINTAIN_RESOLUTION` WebRTC does not use them to change resolution.
* **Screen Share Dimensions:**
  * OnePlus 12R (19.8:9): Rendered at **1920 × 874**
  * Samsung S24 (19.5:9): Rendered at **1920 × 886**
  * Display dimensions are derived dynamically via universal aspect-ratio arithmetic in `ScreenShareConfig.kt` (scaling the longer dimension to $\le 1920$ and clamping the shorter dimension to even numbers without device-specific branches, never upscaling smaller screens). WebRTC rounds further as needed for VPU macroblock alignment.
* **Rotation:** Camera and screen-share streams handle portrait and landscape, with resolution recalculated for screen share when the device rotates.
* **Starting Bitrate:** The network monitor recommends 2.5 Mbps on good Wi-Fi, Ethernet, or high-estimated-bandwidth cellular, and 1.0 Mbps otherwise. At call start this is clamped to the mode's starting range (table above) before congestion control adjusts it.
* **Low Light:** The app prefers a camera FPS range of 24–30 (`CameraConfigUtils.selectBestFpsRange`) instead of a fixed 30, because a locked frame rate limits exposure and makes dim rooms dark and noisy.
* **Data Use (estimate):** On a good network WebRTC ramps toward the mode maximum, so per direction video can approach 1.5 Mbps in SD, 2.5 Mbps in HD, and 6 Mbps in FHD (about 0.7, 1.1, and 2.7 GB/hour of video each way). Not yet measured.
* **Keyframes & Rate Control:**
  * Uses an 8-second periodic IDR keyframe interval (`KEY_I_FRAME_INTERVAL = 8`, `KEYFRAME_INTERVAL_SEC = 8`) to support recovery from burst packet loss.
  * Intra-refresh is explicitly disabled (`INTRA_REFRESH_PERIOD_FRAMES = 0`) to prevent hardware rate-controller macroblocking on Qualcomm Snapdragon and Exynos SoCs. Full sync frames are injected dynamically via `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME` on decoder stalls or keyframe requests.
  * Rate-control QP thresholds tuned for cellular HEVC: `QP_SCALE_LOW = 24`, `QP_SCALE_HIGH = 36`.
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
* **RED & NACK:** RFC 2198 audio redundancy is enabled through field trials (`WebRTC-Audio-Red-Send/Enabled/`, `WebRTC-Audio-Red-Receive/Enabled/`), and `a=rtcp-fb:<opus> nack` is injected into the SDP. The Opus `fmtp` line is rewritten to enforce the values above (`cbr=1`, `useinbandfec=1`, `usedtx=0`, mono, 20 ms). With RED and packet headers, audio uses roughly 100 kbps on the wire, not 32.
* **Echo Cancellation & Noise Suppression:** Master constraints `googEchoCancellation` and `googNoiseSuppression` are set to `true`. WebRTC automatically delegates to platform hardware AEC/NS through `JavaAudioDeviceModule` when hardware effects are available, and falls back cleanly to software APM (`AEC3`) without duplicate cancellation or howling.
* **Hardware Sidetone Elimination:** Muting the microphone disables the WebRTC `AudioTrack` and cuts hardware Qualcomm HAL sidetone by invoking `JavaAudioDeviceModule.setMicrophoneMute(true)`. Global `AudioManager.isMicrophoneMute` is strictly avoided to prevent altering OS-wide microphone state across other applications. Settings are safely restored on call termination.
* **Bandwidth Hierarchy:** The audio sender uses `minBitrateBps = maxBitrateBps = 32000` and `bitratePriority = 2.0`, so under congestion video bitrate steps down first and the audio allocation is protected.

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
1. **Thermal Limit Through the Ladder:**
   * `ThermalMonitor` registers an `OnThermalStatusChangedListener` during a call (no polling, no headroom query).
   * The limit starts at `THERMAL_STATUS_SEVERE` and ends when the status falls below `SEVERE` (`ThermalLimit`).
   * While limited, the ceiling is the second rung on the mode's path (SD → 270p30, HD → 360p30, FHD → 540p30), still at 30 FPS. Cooling restores the normal ceiling and the ladder climbs using fresh bandwidth estimates.
   * The latest status is also shown in diagnostics.
2. **Display Refresh Rate Clamping:**
   * Modern LTPO displays on the 12R and S24 default to 120 Hz.
   * DirectVC requests 30 Hz for camera calls and 60 Hz while sharing on the full-screen `SurfaceView` using `Surface.setFrameRate()` with `Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE`. The `TextureView` preview is composited in the window.
3. **Camera Sensor Shutdown on Inactivity:**
   * While waiting for the peer or while the camera is muted, the `CameraCaptureSession` is halted completely. The camera ISP draws zero power during idle waiting.
   * The camera is started when a peer connection is created during the accepted-call handshake, subject to permissions and video support.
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

### 7.1 Signaling Daemon & Ingress
* **Daemon Implementation:** A minimal Go WebSocket daemon (`server/server.go`). Section 7.3 is the exact specification.
* **Access Layer & Hosting Options:**
  * **Option A (Local Laptop via Tailscale Funnel):** The daemon listens on `localhost:8787` and is exposed over the public internet via Tailscale Funnel (`wss://<machine>.<tailnet>.ts.net`).
  * **Option B (24/7 Cloud VPS Deployment):** To decouple signaling from residential laptop power management and eliminate sleep bottlenecks during network recovery, the Go daemon can run as a persistent systemd service on an independent cloud VPS (e.g. AWS Lightsail / Hetzner in Mumbai).
  * The server address is entered on the Pair screen and stored locally, and can be updated anytime via the in-app settings gear without unpairing or wiping identity keys.
* **Availability:** With Option A, the laptop must be awake during call initiation and network recovery. With Option B, signaling is available 24/7. An established direct P2P call continues even if signaling is momentarily unreachable.
* **State & Authentication:**
  * Stores only the approved pairs of public keys in a static configuration file. Pairs are added only by the local approval command, and removed by the revoke command or by a phone in that pair.
  * Holds no databases, user registries, call logs, or message history.
  * Issues a random challenge to authenticate each phone connection.
  * Provides one pairing slot and relays pairing messages without being able to approve them.
  * Relays pairing and signed invitation payloads as well as encrypted session payloads. SDP, ICE candidates, and fingerprints are carried inside encrypted session payloads; invitation metadata is visible to the daemon.
  * Phones keep their connection open during a call as a second control path (section 2, rule 4); it never carries media.
* **Daemon Hardening:** Runs as a non-admin user with rate limiting on all connections. No router ports are opened.

### 7.2 NAT Traversal & Connectivity
1. **Direct P2P via IPv6 (Primary):**
   * Both Reliance Jio and Bharti Airtel provide native dual-stack IPv6.
   * Devices discover their global IPv6 endpoints and connect directly without NAT traversal friction, kept alive by 5-second STUN binding keep-alives.
2. **STUN over IPv4 (Secondary):**
   * Uses public, stateless STUN endpoints (`stun.cloudflare.com:3478` or `stun.l.google.com:19302`) for UDP hole punching on IPv4 networks.
3. **TURN Fallback (not implemented):**
   * The current client configures STUN servers only; no TURN server or TURN credentials are configured and this repository does not provide a TURN daemon.
   * If direct connectivity fails, the app shows No Direct Path. A TURN relay remains a possible future deployment and implementation task.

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
* **During a Call:** `directvc up` blocks sleep, including when the lid closes, until `directvc down` runs. The block uses `systemd-inhibit` with `sleep:handle-lid-switch`, and is released whenever the daemon exits.
* **Failed Steps:** If any step of `directvc up` or `directvc down` fails, the command says which step failed and exits with an error. It never reports success for a step that did not work. `directvc up` also fails if the daemon is not running or the sleep block was not taken.
* **Daemon Lifetime:** The daemon has no idle shutdown. It runs until it is stopped, so on a laptop the sleep block and Funnel stay on until `directvc down` runs.
* **Live Check:** `directvc up` reports the local daemon and `tailscale funnel status`. It cannot fully prove public access, because the laptop may resolve its Tailscale name locally. A phone showing that the server is live is the real test.

| Command | Purpose |
| :--- | :--- |
| `directvc up` | Starts the daemon service and Funnel, blocks sleep, and reports status |
| `directvc down` | Stops Funnel and the daemon, however it was started, and releases the sleep block |
| `directvc pair` | Opens the pairing slot for 10 minutes |
| `directvc serve` | Runs the daemon, used by the service |
| `directvc pending` | Shows any completed pairing waiting for approval, with its code and key fingerprints |
| `directvc approve <code>` | Adds the pending pair to the approved pairs, only if the code matches |
| `directvc list` | Shows the approved pairs with their IDs and key fingerprints |
| `directvc revoke <pair-id>` | Removes one pair |
| `directvc revoke` | Removes every pair, and removes pending pairing and pairing-window state |

#### Files
Directories use mode `0700` and files use mode `0600`. Writes use a temporary file and atomic rename.

| File | Contents |
| :--- | :--- |
| `~/.config/directvc/approved_pairs.json` | `{"version": 1, "pairs": [["<key>", "<key>"]]}` |
| `~/.config/directvc/approved_keys.json` | Only from versions before 2.2: `{"keys": ["<key>", "<key>"]}`. Copied into the pairs file at first start and kept for a rollback until a pair is removed |
| `~/.local/state/directvc/pending.json` | `{"keys": ["<key>", "<key>"], "code": "12345678", "expires_unix": 1790000000}` |

The daemon notices a changed pairs file within about 2 seconds and applies it to connected phones, so approval and removal need no restart. Every change takes a file lock. A pending pair expires after 30 minutes.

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
| Call invitation | `"DirectVC-invite-v2"`, `"DirectVC-invite-accept-v2"`, `"DirectVC-invite-decline-v2"`, `"DirectVC-invite-cancel-v2"`, or `"DirectVC-invite-busy-v2"` `\|\| SHA-256(PK_sender) \|\| SHA-256(PK_receiver) \|\| int32(length) \|\| call_id \|\| int64(ts)` |

#### Daemon Messages
Each WebSocket message is one JSON text frame with `"v": 1` and a type field `"t"`.

| Type | Direction | Fields | Meaning |
| :--- | :--- | :--- | :--- |
| `challenge` | Daemon to phone | `nonce` | Random 32 bytes, sent on connection |
| `auth` | Phone to daemon | `mode`, `key`, `sig`, `proto`, `busy` | `mode` is `call` or `pair`. `proto` is 2 from version 2.2; without it the phone is treated as an older app |
| `auth_ok` | Daemon to phone | None | Authentication succeeded |
| `peers` | Daemon to phone | `rev`, `peers` | Every phone paired with this one, each with `key` and `state` (`ready`, `busy`, or `offline`). Sent after login and at every change; an older `rev` is ignored |
| `status` | Phone to daemon | `busy` | Whether this phone is on a call |
| `unpair` | Phone to daemon | `key` | Ends this phone's pair with that key. Safe to repeat |
| `peer_present`, `peer_left` | Daemon to phone | None | Sent only to apps before 2.2, while they are in exactly one pair |
| `pair_ready` | Daemon to phone | None | Both pairing phones are connected |
| `relay` | Both | `data`, `to` or `from` | Opaque payload forwarded unchanged. In call mode it goes only to the phone named in `to`, only within an approved pair, and arrives with `from` |
| `pair_confirm` | Phone to daemon | `keys`, `nonces`, `sig` | Sent after Match, with values in low then high order |
| `pair_done` | Daemon to phone | None | Pairing is pending laptop approval |
| `pair_failed` | Daemon to phone | `reason` | Pairing was aborted |

#### Phone-to-Phone Payloads
These travel inside `relay.data` as JSON, encoded as UTF-8 and then base64url. The daemon does not parse them.

| Type | Fields | Protection |
| :--- | :--- | :--- |
| `commit` | `c` | Pairing commitment |
| `reveal` | `key`, `nonce` | Checked against the commitment |
| `hello` | `n`, `e`, `proto`, `app` | `n` and `e` are covered by the session signature. A `proto` mismatch fails the handshake (Call Setup Failed) |
| `sig` | `s` | Verified against the pinned key |
| `call_request`, `call_accepted`, `call_declined`, `call_cancelled`, `call_busy` | `call_id`, `ts`, `sig` | Signed by the sender; visible to the signaling daemon |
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

**Data Channel Messages:** These are JSON messages over the DTLS-encrypted data channel: `end_call`, `camera` with `on`, `mute` (microphone state), `paused` with `on`, `video_paused` with `on`, `reconnect`, `request_keyframe`, and `quality_pref`. ICE restart messages sent over the data channel still use `enc`.

#### Connection Rules
1. The daemon sends `challenge` as soon as a phone connects. The phone must send `auth` within 5 seconds.
2. A connection joins the call room or pairing slot only after its signature is verified.
3. `mode: call` requires the key to be in an approved pair. Without any pairs, every call authentication is rejected.
4. `mode: pair` accepts any valid P-256 key, but only while the pairing window is open and its single slot is free. Otherwise the connection is rejected.
5. Only two authenticated phones in an approved pair, or in the same pairing slot, can exchange `relay` messages. Phones never see each other through a shared third phone. Unauthenticated connections receive nothing except `challenge`. Pre-auth connections are tracked in a dedicated rate-limiter bucket with a 5-second authentication timeout, and pairing rooms strictly enforce a two-client cap (`len(room) < 2`) to prevent slot-exhaustion DoS.
6. Relay messages are never queued. If the other phone is absent, they are dropped.
7. A new connection with the same key replaces the old one, which is closed with code `4409`.

#### Pairing Rules
1. The daemon relays `commit` and `reveal` without parsing them.
2. After both phones send `pair_confirm`, the daemon checks that keys and nonces match and verifies both signatures against each client's authenticated key.
3. It computes the same 8-digit code, writes `pending.json`, and sends `pair_done`. Approval is never automatic.
4. Invalid confirmations abort pairing and count as failures. An early disconnect aborts pairing and sends `pair_failed` to any remaining peer without counting as a failed attempt; the pairing-room timeout closes the timed-out connection. Once pairing is complete, a phone leaving no longer aborts it for the other phone, and further relay messages from a completed client are ignored.

#### Reconnection
* During network recovery, the phones send `enc` messages with the existing session keys, a higher `gen`, and continuing counters. Both paths share one counter sequence per direction.
* If a `hello` arrives during a session, the peer has restarted. The phone runs a new handshake, and replaces the old session only after the signature verifies.
* If the daemon is unreachable, the app shows calm waiting status and retries automatically with exponential backoff (1, 2, 4, 8, then every 10 seconds), waiting indefinitely while open without terminal lockout. Call recovery retries for up to 60 seconds before resetting cleanly to standby.
* The daemon closes each authenticated call connection of an app before 2.2 after 11 minutes, regardless of activity. Newer apps stay connected; pings find the dead ones.
* Each retry is a new connection with a new daemon challenge.
* A pairing interrupted by a daemon restart fails and must be started again. Approved keys are unaffected.

#### Limits
Pre-auth connection limits use a per-IP bucket and a global aggregate safety cap. The server accepts the first `X-Forwarded-For` value when present; ingress must sanitize this header for the per-IP limit to be meaningful. IPv6 addresses are counted per /64. An address where an approved phone logged in during the last 24 hours skips the two global pre-auth limits, so strangers cannot use them up and lock it out; its per-IP limit still applies.

| Limit | Value |
| :--- | :--- |
| Concurrent connections | 16 |
| Pre-auth connections (per IP) | 15 per minute; 60 for an IPv6 /64 or a known address |
| Concurrent pre-auth connections | 64 |
| Pre-auth connections (global aggregate) | 300 per minute |
| Authentication timeout | 5 seconds |
| Maximum message size | 64 KiB |
| Messages per connection | 50 per second |
| WebSocket ping interval | 20 seconds; an individual ping has a 5-second timeout |
| HTTP read timeout | 60 seconds |
| Call connection lifetime, apps before 2.2 only | 11 minutes, regardless of activity |
| Pairing window | 10 minutes |
| Failed pairing attempts | 3 per window, then the window closes |

| Close Code | Meaning |
| :--- | :--- |
| `4400` | Invalid message |
| `4401` | Authentication failed |
| `4403` | Key is not approved |
| `4404` | Pairing slot is full (already 2 devices connected) |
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
| **Weak Network** | Camera holds through brief dips, drops on sustained low bandwidth, and recovers when the estimate meets the climb criteria | During a debug call of at least 20 minutes on Wi-Fi and cellular, use `CALL_QUALITY` to record switches per hour and time at each rung. Apply and lift bandwidth limits and record whether the call returns to its top rung. |
| **Backgrounding** | Call survives 5 minutes | App minimized and screen locked during a call |
| **Crash Rejoin** | Rejoins without pairing | App force-stopped and reopened during a call |
| **End Call** | Never reconnects automatically | End Call with both apps left open on the other phone |
| **Low Rung** | Audio continues without a false Reconnecting indication | Limit bandwidth until the camera settles at 144p15. |
| **Resolution Changes** | Stable rounded preview and no black flash at the receiver | In SD, force 144p15, 270p30, and 540p30 via `rung=` in `quality_test.conf`. Check the preview, pause overlay, drag and swap, front-camera mirroring, and receiver playback. |
| **Screen Share and PiP** | Share starts on the first attempt and the floating window shows the peer | On five fresh app launches, start sharing and press Home immediately. Stop sharing from the app and from Android's projection controls. Check screenshots and recordings during a call. |
| **PiP Refused** | Back moves the activity to the background and the call continues | Disable PiP for the app in Android settings and press Back during a call, including while sharing. |
| **Camera Loss** | The peer's video returns to full screen | Expand the self-view and interrupt the camera. Check that the preview hides and the peer moves to the full-screen view. |
| **Heat Limit** | Ceiling drops to the mode's second rung | `thermal=on` in the debug `quality_test.conf`, or a real `SEVERE` status |

---

## 9. Real-World Reliability & Industrial Robustness Architecture (suggestions.md)

### 9.1 Zero-Cognitive-Load Self-Healing Laws
For a technical developer (Peer A on OnePlus 12R), error logs and manual retries are manageable. For a non-technical user (Peer B on Samsung Galaxy S24), any screen requiring manual intervention or showing technical error states represents an application failure.
1. **Audio Priority (target):** Audio has a fixed allocation and higher priority, and video steps down the ladder to 144p instead of pausing. Uninterrupted audio is not guaranteed and requires device and network testing.
2. **Calm Waiting:** Waiting states retry without a client waiting timeout; error screens can still appear for terminal failures such as No Direct Path.
3. **Autonomous Recovery (target):** Attempt recovery during network changes for up to 60 seconds. Successful recovery is not guaranteed.

### 9.2 Pillar 1: Cellular Network Volatility & Carrier Realities (Jio & Airtel)
1. **5-Second STUN Keep-Alives (Anti-NAT Collapse):** Mobile carrier gateways (Jio UPF and Airtel PGW) enforce 20–30s UDP binding timeouts. The app sets `iceBackupCandidatePairPingInterval = 2000`, `iceConnectionReceivingTimeout = 2500`, and injects field trial `"WebRTC-StunKeepAliveIntervalMs/5000/"` to keep reverse carrier pinholes permanently open.
2. **RFC 2198 RED & Audio NACK:** Cellular packet loss is bursty (2–6 consecutive packets lost during beamforming or handovers). In-band FEC is reinforced with RFC 2198 RED (`WebRTC-Audio-Red-Send/Enabled/`, `WebRTC-Audio-Red-Receive/Enabled/`) carrying redundant frames $N-1$ and $N-2$, plus `a=rtcp-fb:111 nack` in SDP to recover lost packets within the NetEQ 80 ms jitter buffer.
3. **Bufferbloat Tuning:** The app does not currently set the previously proposed AIMD backoff and pacer field trials; effective behavior depends on the bundled WebRTC build.
4. **TURN Fallback:** Not implemented or configured; see section 7.2.
5. **Cloud Signaling:** The daemon can be deployed on a VPS. Availability depends on deployment configuration and has not been established by the codebase.

### 9.3 Pillar 2: Android OS & OEM Survivability (OxygenOS & One UI)
1. **AppGraph and CallService:** `AppGraph` owns the engines for the process lifetime; `CallService` is the call's foreground service and holds a `PARTIAL_WAKE_LOCK` and `WIFI_MODE_FULL_LOW_LATENCY`. `MainActivity.onPause()` allows the camera only when the screen is interactive and the app is in Picture-in-Picture; it does not mute the microphone. Actual background survival needs device testing.
2. **Exception-Safe Camera Capturer Lifecycle:** Wraps WebRTC `Camera2Capturer` and `Camera2Enumerator` with comprehensive exception handling, state logging (`DeviceLog.logError`), and lifecycle management coordinated by the Activity and engine. Camera release and call continuity need device validation.
3. **Audio Focus Interruption Handling:** Handles cellular and third-party call interruptions cleanly via `AudioManager.OnAudioFocusChangeListener`. An incoming call triggers `AUDIOFOCUS_LOSS_TRANSIENT`, pausing audio safely, while call termination triggers `AUDIOFOCUS_GAIN`, restoring `MODE_IN_COMMUNICATION` and hardware AEC without dropping the peer session.

### 9.4 Pillar 3: Distributed State Machine & Glare-Free Self-Healing
1. **Deterministic Asymmetric Role Pinning:** Eliminates WebRTC offer collisions (glare) during dual simultaneous reconnections. Deterministically assigns roles based on identity public key byte comparison ($PK_{\text{low}} = \text{Offerer}$, $PK_{\text{high}} = \text{Answerer}$). The dedicated offerer is the sole party that initiates offers for initial handshakes and ICE restarts via `startIceRestart()`, completely bypassing the need for native `ROLLBACK`.
2. **Generation-Epoch Decoupling:** In `SessionRouter`, retransmitting an unacknowledged ICE restart offer retransmits the identical generation number and SDP, incrementing generation only on epoch termination. Sent offers are indexed by generation to reconcile late answers safely.
3. **Double-Buffered Crypto Handshake:** Buffers incoming handshakes during reconnection in a `PendingHandshakeManager`. Media continues flowing under active session keys until the new peer signature verifies against the pinned identity key, executing an atomic key swap.

### 9.5 Pillar 4: Silicon & Thermal Budgeting (Snapdragon 8 Gen 2 / 8 Gen 3)
1. **Thermal Ceiling:** At thermal status $\ge \text{SEVERE}$ the quality ladder's ceiling drops one rung below the mode's top at 30 FPS; it is released below `SEVERE` (section 6.2).
2. **Periodic IDR Keyframe Interval & Sync-Frame Injection:** Configures an 8-second periodic IDR keyframe interval (`KEYFRAME_INTERVAL_SEC = 8`) in `VideoConfig.kt` to support reference buffer recovery under burst packet loss. Intra-refresh is explicitly disabled (`INTRA_REFRESH_PERIOD_FRAMES = 0`) to prevent hardware rate-controller macroblocking on Qualcomm Snapdragon and Exynos SoCs. Dynamic sync frames are injected on demand via `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME` on decoder stalls or keyframe requests.

### 9.6 Pillar 5: Non-Technical Human Factors & UX
1. **Infinite Calm Waiting:** Eliminates the 10-minute client timeout in `CallStateMachine` waiting states. The waiting screen shows *"Waiting for the other person…"* and *"You can call when you both have the app open."*
2. **Back-Gesture Interception & PiP:** `MainActivity` registers an `OnBackPressedCallback` to transition an active call into Android Picture-in-Picture (`android:supportsPictureInPicture="true"`).
3. **Proximity Sensor Ear Detection:** Acquires `PROXIMITY_SCREEN_OFF_WAKE_LOCK` only during a call while all video is off (`UiState.InCall.usesProximitySensor`). Raising the phone to the ear then turns off the screen to prevent accidental touches; with any video on, the sensor is released.
4. **Dynamic AudioDeviceCallback:** Registers `AudioDeviceCallback` and routes automatically in priority Bluetooth → wired/USB → speaker. When Bluetooth earbuds disconnect, audio returns to the speaker.
5. **Always-Accessible Settings:** A settings button on the waiting, pairing, connecting, and call screens opens the settings sheet to edit the server URL without unpairing or wiping Keystore identity keys.

---

## 10. State-Driven UI & Developer Diagnostics Architecture (ui.md)

### 10.1 Deterministic Unidirectional Data Flow (UiState)
* **State-driven UI:** Most screen transitions use the `UiState` sealed class. Some callbacks directly update individual views, including the screen-share indicator and diagnostics.
* **Main Renderer:** `MainActivity.render(state)` renders the main UI states across permission gates, pairing, server connection, standby, invitations, active call, call ended, and error screens. It is complemented by direct view updates.
* **Recovery Controls:** The reconnecting in-call state retains the in-call controls, including End Call; responsiveness requires runtime validation.

### 10.2 Explicit Mutual Call Consent (No Auto-Connect)
* **Privacy & Consent Invariant:** When both devices are online, camera and microphone hardware are never opened automatically. The app enters a calm Standby state displaying `[ Start Call ]`.
* **In-App Call Invitations:** Initiating a call sends `call_request`, transitioning to `UiState.OutgoingCall` with a 45-second timeout. The callee receives `UiState.IncomingCall` with `[ Accept ]` and `[ Decline ]`.
* **Glare Auto-Accept:** If both peers tap `[ Start Call ]` simultaneously, an incoming invitation is auto-accepted while an outgoing invitation is pending; the signaling and media handshake still follow.

* **One Call, One Phone:** A call keeps the phone it started with, whatever is shown meanwhile. Accept, decline, cancel, busy, and session messages must come from that phone and carry that call's ID.
* **Second Caller:** While a call is ringing, being set up, active, or ending, another phone gets a signed `call_busy` and sees "On another call". Nothing changes on the phone that sends it.

### 10.2.1 Several Phones
* **Opening Screen:** Without saved phones, the setup screen. With one, that phone's screen, with no list and no name. With two or more, including one waiting for approval, a list. This is worked out from the saved phones each time and is never a setting.
* **List:** Each row is a name, a dot, and its meaning in words: green "Ready", amber "On another call", red "Not available", grey "Waiting for approval". The app's own right dot is hidden there.
* **Server Unreachable:** Idle screens say "Can't connect right now", so the other person is not blamed.
* **Motion:** Opening a person slides in from the right and the list from the left. The settings sheet and the self preview move with springs (`Spring.kt`), follow the finger, can be caught midway, and do not block taps while closing. All of it stops when Android's animations are turned off.
* **After a Call:** The app shows the screen of the phone it was with. Back leads from a phone's screen to the list.
* **Names:** Up to 24 characters. They stay on the phone and are never sent to the server or written to logs.
* **Owners:** `PeerBook` holds the saved phones, `ConnectionController` the server's list, `CallController` the call's phone, `PhoneNavigation` the opened phone. `IdleScreens` only reads them.

### 10.3 Non-Disruptive Developer Diagnostics Overlay
* **Available in All Builds:** Opened from "Developer diagnostics" in settings, in debug and release builds.
* **Zero Lifecycle Disruption:** Operates as an in-activity overlay (`diagnostics_container`). Opening, closing, copying, or sharing telemetry never triggers Activity lifecycle pauses, never stops camera capture, and never interrupts active WebRTC streams.
* **Metrics:** `AppGraph` requests `getStats` once per second while Connected. `CallDiagnosticsCollector.parse` runs on a background thread (`directvc-stats`), and only the parsed sample is applied on the UI thread:
  1. Path & Connection: direct vs relay from the selected candidate pair, local network type, RTT ms, transport (DTLS) state, DTLS and SRTP cipher.
  2. Network Quality: bandwidth estimate (`availableOutgoingBitrate`), Tx/Rx Mbps, video-only send bitrate, video/audio packet loss %, video/audio jitter ms.
  3. Video Pipeline: codec, encoder implementation and whether it is hardware, decoder implementation, outgoing/incoming resolution & FPS, `qualityLimitationReason` and resolution changes, average QP, received packets, decoded frames, dropped frames, freeze count.
  4. Camera Target: mode, current rung, reason (`net`, `heat`, `mode`, or `debug`), climb wait, and any debug cap.
  5. Device: thermal status (last value from `ThermalMonitor`), memory PSS MB.
  6. Recovery Events: ICE restarts, watchdog triggers.
* **Display:** Styled text with section headings and a health colour per value (green / amber / red) for RTT (<150 / <300 ms), loss (<2 / <5 %), FPS (≥24 / ≥12), freezes, and thermal status.
* **Copy & Share:** Plain-text clipboard copy and `FileProvider` export (the exported file is deleted on the next resume). Zero private keys, IPs, or candidate strings are exposed.

### 10.4 Ambient Reachability Micro-Dots
* **Minimalist Dual-Dot Indicator:** In the top-left corner, a subtle translucent dock displays two 8dp micro-dots (`●  ●`):
  * Left Dot: Server WebSocket connection (🟢 Green / 🔴 Red).
  * Right Dot: The call's phone, otherwise the phone shown (🟢 ready / 🟠 on another call / 🔴 not available). Hidden on the list.
* **Zero Jargon:** Technical labels (`SVR`, `PEER`) are omitted from the UI to preserve complete visual camouflage as a clean "Reminder" app.

### 10.5 Settings Bottom Sheet (Zero-Pairing-Trap)
* Opened from the settings button; a bottom sheet that closes on swipe-down from its header (beyond 25 % of its height or a fast flick), on back, or on tap outside.
* With one phone, displays paired status and peer key fingerprint; with several, the phones with Rename and Remove. "Pair new person" appears when no phone is waiting for approval and no call is running. Also has the server WebSocket URL editor (switch servers without unpairing; locked during an active call), audio output route, video quality (section 10.8), "Developer diagnostics" launcher, and a screen-lock-secured "Reset pairing" button, which affects every phone.

### 10.6 8-Level Back-Gesture Hierarchy
* Priority 1: Close Developer Diagnostics Overlay.
* Priority 2: Dismiss Settings Bottom Sheet.
* Priority 3: Active Call $\rightarrow$ Try Picture-in-Picture (PiP), including while screen sharing starts or is active. If Android refuses PiP, Back moves the call to the background. Home also requests PiP during a call.
* Priority 4: Outgoing Call Ringing $\rightarrow$ Cancel Call.
* Priority 5: Incoming Call Ringing $\rightarrow$ Decline Call.
* Priority 6: One Phone's Screen $\rightarrow$ Phone List, with two or more saved phones.
* Priority 7: Naming or Pairing $\rightarrow$ Back to the saved phones, or to setup when none is approved.
* Priority 8: Standby, Permissions, or Idle $\rightarrow$ Minimize to Home (`moveTaskToBack`).

### 10.7 Call Screen (v2.0.0)
Full UI rules live in `docs/ui/ui.md`; the implemented behaviour is:
* **Full Screen:** Edge-to-edge (`setDecorFitsSystemWindows(false)`, cutout mode short edges). During a call the status bar is hidden (swipe to reveal it briefly) and the remote video bleeds under the system bars.
* **Self Preview:** A `TextureView` renders the 100 × 178 dp preview using WebRTC's `EglRenderer`. The view's outline clips it to a 16 dp radius regardless of video resolution. It can be dragged and snaps to the nearer long edge or to a corner when close to the top or bottom.
* **Rendering and Focus:** The full-screen `SurfaceView` has hardware scaling disabled so camera rung changes keep the same surface size. The `TextureView` uses aspect-fill. Swapping the views redirects the tracks and mirrors whichever renderer shows the local front camera. The back camera, screen share, and transmitted video keep their original orientation. Turning the camera off or losing it returns the peer's video to full screen.
* **Picture-in-Picture:** The full-screen renderer shows the peer. The preview and controls are hidden. Opening the app restores the call UI with any active screen share still running.
* **Controls Dock:** Button size scales with screen width (`(shortSide − 80 dp) / 5`, at least the touch target), icons scale with it, and the dock fades with an alpha animator.
* **Top Chrome:** Timer pill sized to its content and scaled by screen width; when controls are hidden and the peer is muted, only a bare mute icon remains.
* **Remote Video Paused / Camera Off:** The cover follows the peer video, filling the screen or clipping to the rounded preview. On pause, it dims the last frame. Swapping while paused shows a solid cover until the peer video resumes.
* **Connecting:** Spinner drawn as a ring around the avatar.

### 10.8 Minimalist Video Quality Selector & Network Telemetry Dot
* **Header Row:** Positioned inside the Settings Bottom Sheet, displaying `Video Quality` on the left, followed by the current mode label (`SD`, `HD`, or `FHD`) and a single colored advisory dot (`●`) on the right. Down-arrows, chevrons, ticks, and explanatory text are strictly omitted to maintain a clean aesthetic.
* **Side-by-Side Three-Box Control:** Tapping the row expands a horizontal container with three side-by-side buttons `[ SD ]`, `[ HD ]`, and `[ FHD ]` in the same row.
  * **Selected Option:** Success-button style (`bg_success_button`, `positive` green) with white text.
  * **Unselected Option:** Secondary-button style (`bg_secondary_button`) with `text_primary` text, so no option looks disabled.
* **Effect:** The selection is saved, applied to the current call, and sent to the peer (`quality_pref`); the lower of the two phones' modes applies (section 4.3).
* **Real-Time Network Advisory Dot:** Evaluated at 1 Hz by `NetworkHealthEvaluator` applying Liebig's Law of the Minimum across 4 sub-scores (BWE, Loss, RTT, Jitter), smoothed with dual-rate asymmetric EMA and 4-point deadband hysteresis:
  * 🔴 **Red:** Degraded / Unsuitable for 1080p (< 1.8 Mbps, $\ge 5\%$ loss, $\ge 250$ ms RTT, $\ge 60$ ms jitter, or circuit-breaker emergency).
  * 🟡 **Yellow:** Borderline (1.8–3.2 Mbps, 2–5% loss, 120–250 ms RTT, 30–60 ms jitter).
  * 🟢 **Green:** Good / Recommended for 1080p (3.2–6.0 Mbps, < 2% loss, < 120 ms RTT, < 30 ms jitter).
  * 🟢 **Dark Green:** Pristine / Broadcast-grade ($\ge 6.0$ Mbps, < 0.5% loss, < 60 ms RTT, < 12 ms jitter).
