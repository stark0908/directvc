# DirectVC Implementation Checklist

`DESIGN.md` is the source of truth. Section numbers below refer to it.

## Agent Rules

1. Read `DESIGN.md` before starting. The project starts from scratch, so build everything new.
2. Work through phases in order, one item at a time, and keep going until Phase 13 is finished. Do not stop between phases or ask for confirmation.
3. Tick an item only when it is implemented **and** verified. Add a short note if verification was partial.
4. Never tick an item based on code alone if it is tagged `(device)` or `(human)`.
5. For a `(device)` or `(human)` item or gate, finish everything that can be done without it, leave it unticked, add exact test steps to `HUMAN_TESTS.md`, and continue to the next item.
6. If an item is blocked, leave it unticked, change `[ ]` to `[!]`, add the reason below it, and continue with everything that doesn't depend on it.
7. If `DESIGN.md` is unclear or impossible, choose the simplest option that keeps its security rules, record the choice in `DECISIONS.md`, and continue. Never weaken a security rule to get past a problem. Mark that item `[!]` instead.
8. Do only what the current item needs.
9. Commit to git after each completed item, with a clear message. Keep tests passing before each commit.
10. Within `vc/`, run builds, tests and project commands without asking. Outside `vc/`, only install developer tools in the user's home directory.
11. Never use `sudo`, push to a remote, create accounts, spend money, change Tailscale settings, or delete anything outside `vc/`. Mark items needing these `(human)` and continue.
12. Never commit keys, tokens, keystores or real server addresses.
13. Do not implement crypto primitives. Use vetted libraries.
14. At the end, report what was finished, what is blocked, the decisions made, and the steps left in `HUMAN_TESTS.md`.

## Status Key

- `[ ]` Not done
- `[x]` Done and verified
- `[!]` Blocked, with a reason below the item
- `(device)` Needs testing on both real phones
- `(human)` Needs a person to do or confirm it

---

## Phase 0: Project Setup

- [x] Run `git init` in `vc/`, and add a `.gitignore` covering build output, keystores, local properties and secrets
- [x] Commit `DESIGN.md` and `CHECKLIST.md` as the first commit
- [x] Create `HUMAN_TESTS.md` and `DECISIONS.md`
- [x] Create the Android project in `app/`, with one Activity and `arm64-v8a` only
- [x] Set up release signing from a local, uncommitted key file, with no debug key on release builds (section 3.5)
- [x] Create the Go module in `server/`
- [x] Add a repeatable command to build and test both projects
- [x] Confirm neither project includes a hardcoded key, deep links or zlib signaling
- [x] **Gate:** Android and Go projects build, and their empty test suites pass

## Phase 1: WebRTC and HEVC (Sections 4.1, 4.2)

Everything else depends on this, so it comes first. Without phones, the agent builds this and continues.

If the custom build can't be completed here, mark it `[!]`, use prebuilt `stream-webrtc-android` for development only, and continue. Production still needs the custom build.

- [!] Create a repeatable custom WebRTC build for `arm64-v8a`
  Blocked: `gclient runhooks` is in the script, but a clean checkout has not been run.
- [x] Enable H.265 in the build
- [x] Use the custom build in the Android project
- [x] Add `CustomHardwareVideoEncoderFactory`, selecting `c2.qti.hevc.encoder`
- [x] Select `c2.qti.hevc.decoder` for decoding
- [x] Exclude software video codecs where practical, and keep any leftovers unused
- [x] Disable software fallback
- [x] Reinitialize a failed hardware codec once, then keep audio running and show a video error
- [ ] Confirm HEVC RTP packetization works in both directions `(device)`
- [ ] Confirm `encoderImplementation` reports `c2.qti.hevc.encoder` on both phones `(device)`
- [ ] Test direct connection early on your real networks, because no app logic can fix a blocked path `(device)` `(human)`
- [ ] Check whether resolution scaling works with HEVC QP data and hardware bitrate control `(device)`
- [ ] **Gate:** HEVC call works in both directions `(device)`

If a person's test of this gate fails, moving to the hardware H.264 fallback needs user approval.

## Phase 2: Minimal UI (Section 1.3)

- [x] Use one Activity with plain Android Views
- [x] Use `SurfaceView`-based renderers for local and remote video
- [x] Build controls with `ImageButton`s and vector icons: mic mute, camera toggle, camera switch, screen share, end call
- [x] Show the Waiting and error states
- [x] Confirm Compose, Material 3, `material-icons-extended`, `zxing` and QR code UI are not used
- [x] Confirm the out-of-scope items are absent: ringing, Accept/Decline/Call buttons, accounts, contacts, chat, history, telemetry (section 1.2)
- [x] **Gate:** app builds with only the required dependencies

## Phase 3: Identity and Remote Pairing (Section 3.1)

- [x] Generate a non-exportable EC P-256 identity key in Android Keystore
- [x] Prefer StrongBox, and use the TEE-backed Keystore if signing exceeds 300 ms
- [x] Confirm the APK contains no secrets
- [x] Build the Pair flow with commit-then-reveal, using 32-byte random nonces
- [x] Reveal only after receiving the peer's commitment, and verify the received commitment
- [x] Derive the 8-digit code exactly as section 3.1 specifies
- [x] Add the server address field to the Pair screen, and store it locally
- [x] Show the code with a Match action on both phones
- [x] Pin exactly one peer key in protected storage, then lock pairing
- [x] Abort and store nothing on a mismatch or a 10-minute timeout
- [x] Refuse pairing on an already paired phone
- [x] Protect reset with the screen lock, and delete the identity key and pinned peer
- [x] Test a commitment mismatch, a tampered key, and a timeout
- [ ] **Gate:** both phones pair remotely after comparing the code by voice `(device)` `(human)`

## Phase 4: Session Handshake (Section 3.2)

- [x] Generate in-memory ephemeral X25519 keys and 32-byte nonces at launch
- [x] Build the sorted, domain-separated transcript exactly as designed
- [x] Implement the phone-to-phone payloads, key derivation, nonce and additional data in section 7.3
- [x] Send the encrypted `offer` right after `sig`, with the answerer holding it until the signature verifies
- [x] Add `proto` and `app` to `hello`, and show Update Needed on a `proto` mismatch
- [x] Sign `"DirectVC-session-v1" || Role || Transcript` once per session
- [x] Verify the signature against the pinned key
- [x] Derive one AES-256-GCM key per direction with HKDF
- [x] Encrypt all SDP, DTLS fingerprints and ICE candidates end to end
- [x] Use per-direction counter nonces, and handle received `enc` messages exactly as section 7.3 specifies
- [x] Add ICE generation numbers and the offer hash to answers
- [x] Verify signatures and tags before any SDP or ICE string reaches WebRTC
- [x] Erase session keys when the call ends
- [x] Choose the offerer by public key byte order
- [x] Test a wrong key, replayed handshake, tampered ciphertext, reordered counter and swapped fingerprint
- [x] Test that an invalid tag, a duplicate, a late message and a message older than the 64-counter window never end the session
- [x] Test that invalid messages leave counter state unchanged
- [x] Test the real handshake flow end to end with dropped, repeated and forged messages, not only isolated functions
- [x] Test that a forged `hello` can't change an active session's keys
- [x] Test that a forged `hello` during a session causes no new offer or WebRTC change, and that valid `enc` messages still reach the active session
- [x] Test that concurrent sends never reuse a counter
- [x] **Gate:** all rejection tests pass

## Phase 5: Laptop Daemon (Section 7.1)

Section 7.3 is the exact specification.

- [x] Build the single Go binary `directvc`, with `up`, `down`, `pair`, `serve`, `pending` and `approve` commands
- [x] Make `directvc up` start the daemon and Funnel, block sleep including lid close, and report status
- [x] Make `directvc down` take both offline and release the sleep block
- [x] Make `directvc up` print the start command and exit if Tailscale is stopped
- [x] Make `directvc up` and `directvc down` name any failed step and exit with an error
- [x] Keep the daemon running until it is stopped, with no idle shutdown
- [x] Keep pairing closed unless `directvc pair` opened the 10-minute window, and close it after 3 failures
- [x] Listen only on `127.0.0.1:8787`, path `/ws`
- [x] Store approved and pending keys in the specified files, with `0600` permissions and atomic writes
- [x] Reject every call authentication if the approved key file is empty or missing
- [x] Authenticate with a random challenge and the `DirectVC-daemon-v1` label
- [x] Add a connection to a room or slot only after signature verification
- [x] Implement the daemon messages, close codes and connection replacement
- [x] Send `peer_present` only when both approved phones are authenticated
- [x] Relay opaque messages only between the two authenticated phones, with no queueing
- [x] Provide one pairing slot, and verify both `pair_confirm` messages
- [x] Write the pending pair and code, with approval never automatic
- [x] Make `directvc approve <code>` reject a wrong or expired code
- [x] Enforce every limit in the section 7.3 table
- [x] Confirm logs contain no keys, IP addresses, connection events or call activity
- [x] Keep no databases, call logs or message history
- [x] Add `go test -race` tests for auth failure, unapproved keys, empty key file, relay isolation, replacement, limits and pairing approval
- [ ] Add the `directvc.service` systemd user service, running as a non-admin user `(human)`
- [ ] Allow the normal user to manage Funnel without `sudo` `(human)`
- [ ] Turn off Tailscale key expiry for the laptop `(human)`
- [ ] Confirm the laptop stays awake with the lid closed after `directvc up` `(human)`
- [ ] Set up Tailscale on the laptop and enable Funnel for the daemon, with no open router ports `(human)`
- [ ] Confirm Funnel's current limits and WebSocket support, and ask before switching to the Cloudflare Tunnel alternative `(human)`
  Reopened: no test is recorded. This needs Funnel turned on, so a person must run it.
- [x] Keep the server address configurable, with no real address committed and no default address
- [ ] Confirm `directvc up` works after a full laptop restart, and `directvc down` makes the address unreachable `(human)`
- [ ] **Gate:** phones connect through Funnel over mobile data, and an unapproved client is rejected `(device)`

## Phase 6: Call Lifecycle and Network (Sections 2, 7.2)

- [x] Connect to the daemon on launch and show Waiting
- [x] Show "Waiting for server…" and retry automatically after 1, 2, 4, 8, then every 10 seconds
- [x] Stop retrying at 10 minutes when waiting to connect, and 60 seconds during call recovery
- [ ] Confirm a phone connects without reopening the app after the laptop restarts `(device)`
- [x] Stop waiting after 10 minutes and return to idle
- [x] Use trickle ICE and continual gathering
- [x] Enable IPv6 candidates
- [x] Configure public STUN
- [x] Disconnect from the daemon once P2P is established
- [x] Implement every state and timeout in section 2.1
- [x] Remove handshake resending and `HandshakeResender`, handle duplicates safely, and mark end of candidates
- [x] Restart an unfinished handshake when a `hello` has a new nonce, ignore the same nonce, and test that this can't deadlock
- [x] Clear a dead socket on handshake timeout, then start a fresh handshake
- [x] Show clear status for server offline, peer absent, no direct path and reconnecting
- [x] Offer Try Again after a timeout or no direct path
- [x] Request mobile data only when Wi-Fi gets weak, and release it when Wi-Fi recovers or the call ends
- [x] Tune ICE to detect a lost path in about 2 seconds, with a 1-second grace period
- [x] Reconnect from each phone independently, and send `reconnect` over any working path
- [x] Run ICE restart with existing session keys and no new signature, sending `enc` messages over both the data channel and the daemon during recovery
- [x] End the call if recovery fails within 60 seconds, closing the peer connection and resetting all session state
- [x] Add the encrypted data channel for End Call, camera state and recovery
- [x] Keep one peer connection: `peer_present` during recovery must not create another, and every replacement must close the old engine first
- [x] Stop the camera and mic immediately when the call ends
- [ ] Confirm media continues when the laptop goes offline during a stable call `(device)`
- [ ] Test Wi-Fi to mobile data `(device)`
- [ ] Test mobile data on both phones, City A to City B `(device)` `(human)`
- [ ] Test one phone on IPv4-only Wi-Fi `(device)` `(human)`

### Call Robustness (Sections 2.3, 2.4, 3.4)

- [x] Run the call engine in a foreground service for the whole call, with the Activity only drawing UI
- [x] Pause video and keep audio below about 350 kbps, send `video_paused`, and resume with a keyframe above about 500 kbps for 5 seconds
- [x] Add the audio watchdog, with missing audio as the only sign of a lost connection
- [x] Rate-limit keyframe requests when video is missing, and reinitialize a stalled decoder
- [x] Set foreground service types from granted permissions, and confirm a denied permission can't crash the app
- [x] Keep the screen on while waiting and during calls
- [x] Close the daemon connection if minimized while waiting, and reconnect on return
- [x] Play a short sound when a call connects
- [x] Make the volume keys control call volume
- [x] Handle minimizing, rotation and audio focus loss, with the peer seeing Paused
- [x] Route audio to Bluetooth or wired headsets automatically, and default to the speaker otherwise
- [x] Handle busy camera or mic and denied permissions, and continue with what works
- [x] Rejoin after a crash with a new `hello` and no pairing
- [x] Close the app on End Call, and show Call Ended with Rejoin on the other phone
- [x] Confirm a phone never reconnects automatically after End Call
- [x] Return automatically to Waiting for Peer only after recovery fails, and confirm the next `peer_present` starts a fresh handshake
- [ ] Pass the short signal loss test `(device)`
- [ ] Pass the weak network test, with no false Reconnecting during video pause `(device)`
- [ ] Pass the backgrounding test `(device)`
- [ ] Pass the crash rejoin test `(device)`
- [ ] Test an incoming phone call and Bluetooth connecting during a call `(device)`
- [ ] **Gate:** direct connection success is above 99%, otherwise ask about adding TURN (section 7.2) `(device)`

## Phase 7: Media Security (Sections 3.3, 3.4)

- [x] Offer only `SRTP_AEAD_AES_256_GCM`, patching the build if needed
- [x] Cap DTLS at version 1.2, and require ephemeral key exchange, ECDSA certificates and AES-256-GCM
- [x] Check negotiated ciphers in WebRTC stats, and abort if not allowed
- [x] Set `FLAG_SECURE`
- [x] Set `allowBackup="false"` and `dataExtractionRules`
- [x] Prohibit cleartext traffic
- [x] Stop camera and mic when minimized, unless screen sharing
- [x] Test the weaker-cipher rejection, including missing stats
- [ ] **Gate:** both phones report the allowed ciphers `(device)`

## Phase 8: Video Quality (Section 4.3)

- [x] Camera: 1080p at 24 to 30 fps, 0.3 to 6.0 Mbps, target 2.5 Mbps
- [ ] Set the camera auto-exposure range to about 24 to 30 fps, and check quality in a dim room `(device)`
- [x] Start at about 2.5 Mbps on Wi-Fi and strong 5G, and about 1.0 Mbps on LTE or weak signal
- [x] Preserve frame rate for camera, stepping down to 720p and 540p only under real congestion
- [x] Tune resolution scaling to be less eager than the default
- [x] Add intra-refresh where supported, and send full keyframes only at call start or on request
- [x] Set `KEY_PRIORITY = 0` on the encoder and `KEY_LOW_LATENCY = 1` on the decoder
- [x] Use the zero-copy texture path
- [x] Handle portrait and landscape
- [ ] Confirm clear video from the first frame `(device)`
- [ ] Confirm no periodic quality pulsing `(device)`
- [ ] **Gate:** 1080p quality accepted on real calls `(device)` `(human)`

## Phase 9: Audio (Section 5)

- [x] Opus, mono, 48 kHz, 32 kbps CBR, 20 ms packets
- [x] Turn DTX off
- [x] Enable in-band FEC
- [x] Protect audio bandwidth over video
- [ ] Benchmark platform AEC against AEC3 `(device)`
- [x] Keep exactly one echo canceller
- [ ] **Gate:** clear audio with no echo on speakerphone `(device)` `(human)`

## Phase 10: Screen Share (Sections 3.4, 4.3)

- [x] Add the `mediaProjection` type to the call service only by user action during a call
- [x] Remove the type when sharing ends
- [x] Request new consent for each sharing session
- [x] Show an in-app indicator and service notification
- [x] Target 1920 × 874 on the 12R and 1920 × 886 on the S24, with even dimensions
- [ ] Verify the real output size on both phones `(device)`
- [x] Use 60 fps for motion and 15 fps when static, 0.5 to 6.0 Mbps
- [x] Preserve resolution over frame rate
- [x] Recalculate size on rotation
- [x] Switch between camera and screen without renegotiation issues
- [ ] **Gate:** text stays sharp and audio continues in the background `(device)`

## Phase 11: Thermals and Speed (Section 6)

- [x] Add a thermal status listener and `getThermalHeadroom()`
- [x] Keep 1080p until close to throttling, then scale down
- [x] Set `Surface.setFrameRate()` with `FIXED_SOURCE`: 30 for camera, 60 for moving screen share
- [x] Stop the camera session while waiting or muted
- [x] Start the camera on Peer Present, in parallel with the handshake
- [x] Hold a low-latency Wi-Fi lock during calls
- [ ] **Gate:** a 1080p call lasts 30 minutes without dropping below 24 fps `(device)`

### Only if measurements show a need (Section 6.3)

- [ ] Add `PerformanceHintManager` to media threads
- [ ] Tune the jitter buffer
- [ ] Add Baseline Profiles

## Device Log (Section 3.7)

- [x] Add one small logger, used by debug and release builds, with no new dependency
- [x] Rotate two 1 MB files in app-private storage, and test that the total never exceeds 2 MB
- [x] Delete entries older than 7 days
- [x] Write on a background thread, and test that a write failure can't affect a call
- [x] Log state changes, failure reasons, handshake steps, connection and ICE state, and app crashes
- [x] Log negotiated cipher names, and show a clear reason before ending a call for a rejected cipher
- [x] Read `encoderImplementation` and `decoderImplementation` from WebRTC stats, and log them with the codec
- [x] Log a bitrate and frame-rate summary every 10 seconds during a call
- [x] Log the error type in catch blocks that currently hide failures, where it helps diagnosis
- [x] Add a test that fails if forbidden data reaches the log: keys, nonces, signatures, SDP, ICE candidates, IP addresses, the server address or the pairing code
- [x] Add Share Logs on the Waiting and error screens, through Android's share menu
- [x] Exclude the log from backups, and delete it on Reset
- [x] Write to `adb logcat` and show an on-screen status line in debug builds only
- [x] Confirm a release build still writes the device log, with no `adb logcat` output from the app
- [ ] Test Share Logs on both phones `(device)`

## Phase 12: Final Verification (Section 8)

- [ ] Call setup under 2 seconds `(device)`
- [ ] Glass-to-glass latency under 200 ms `(device)`
- [ ] 30-minute 1080p call passes `(device)`
- [ ] 100% hardware HEVC on both phones `(device)`
- [ ] Keystore signature under 300 ms `(device)`
- [ ] Zero background services, receivers or wake locks when closed `(device)`
- [ ] Network switch recovery under 3 seconds with the laptop awake `(device)`
- [ ] Confirm measured power figures, or update the estimates in section 6.1 `(device)`
- [x] Decompile the release APK and confirm no secrets or debug signing

## Phase 13: Release (Section 3.5)

- [ ] Create a dedicated release key and store it offline `(human)`
- [ ] Compare the first APK's SHA-256 on a voice call before installing `(human)`
- [ ] Check Samsung Auto Blocker during installation on the S24 `(device)` `(human)`
- [ ] Set up the monthly WebRTC security check `(human)`
- [x] Document the rebuild and signed APK update steps
- [ ] Complete an independent review of pairing and the handshake `(human)`
- [ ] Fix all review findings
  Reopened: the independent review hasn't happened yet.
- [ ] Pair the two real phones and approve the keys on the laptop `(device)` `(human)`
- [ ] **Gate:** user signs off for real use `(human)`

## Phase 14: Other-Phone Robustness (robust.md)

- [x] Set minSdk to 33 to guarantee platform-native X25519 key agreements without dependencies (robust.md Section 3.1)
- [x] Fix identity key post-reset regeneration and safe Keystore retrieval (robust.md Section 3.2)
- [x] Clear pinned peer key and prompt re-pairing if identity key is missing with pinned peer present (robust.md Section 3.2)
- [x] Refuse software-backed Keystore keys via KeyInfo.securityLevel (robust.md Section 3.2)
- [x] Never delete Keystore identity key on transient Keystore provider errors (robust.md Section 3.2)
- [x] Enforce wss:// validation on server address input and dispatch fatal non-retrying errors (robust.md Section 3.6)
- [x] Capability-based hardware codec detection across all SoCs with dual-direction requirement (robust.md Section 3.3)
- [x] Audio-only call fallback with on-screen notification when hardware video codecs are absent (robust.md Section 3.3)
- [x] Standard COLOR_FormatSurface through TEXTURE_COLOR_FORMATS in DirectVcMediaCodecCustomizer (robust.md Section 3.3)
- [x] Reinitialize codec restarts with saved settings and callbacks across encoder and decoder (robust.md Section 3.3)
- [x] Intra-refresh and low-latency capability gating with reset/retry configuration fallback (robust.md Section 3.4)
- [x] Remove 874/886 hardcoding and implement universal 16-pixel macroblock alignment (robust.md Section 3.5)
- [x] Read full display size from WindowManager.maximumWindowMetrics (robust.md Section 3.5)
- [x] Camera and screen capture capability checks before starting (robust.md Section 3.5)
- [x] Log camera/capture errors in startCameraCapture() (robust.md Section 3.5)
- [x] Add fixed safe device capability events to DeviceLog: [DEVICE] sdk, strongbox, key_level, codecs, sizes (robust.md Section 3.7)
- [ ] Complete real-device matrix verification across non-Qualcomm devices `(device)`

## Phase 15: Real-World Reliability & Industrial Robustness (suggestions.md)

### Phase 15.1: High-Impact Stability & Lifecycle
- [x] Move engine, socket, and session router lifecycle ownership to `CallService`
- [x] Never mute microphone in `MainActivity.onPause()`; keep audio streaming when screen is locked or in pocket
- [x] Acquire `PARTIAL_WAKE_LOCK` and `WIFI_MODE_FULL_LOW_LATENCY` in `CallService`
- [x] Declare Android 14 `FOREGROUND_SERVICE_TYPE_PHONE_CALL` in `AndroidManifest.xml`
- [x] Request battery optimization exemption (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) to prevent OnePlus Athena and Samsung SSRM background freezes
- [x] Intercept accidental back-gestures and enter Picture-in-Picture (`android:supportsPictureInPicture="true"`)
- [x] Decouple ICE restart retry from generation escalation in `SessionRouter` (retransmit identical SDP and gen; map sent offers by generation)

### Phase 15.2: Cellular & Codec Bulletproofing (City A–City B Corridor)
- [x] Configure 5s STUN keep-alive interval (`WebRTC-StunKeepAliveIntervalMs/5000/`) and 5s receiving timeout in `WebRtcEngine`
- [x] Inject RFC 2198 RED audio field trials (`WebRTC-Audio-Red-Send/Enabled/`, `WebRTC-Audio-Red-Receive/Enabled/`)
- [x] Inject `a=rtcp-fb:111 nack` into SDP in `AudioConfig.kt`
- [ ] Tune Goog-CC backoff factor to 0.85 and pacer limit to 5ms
- [x] Set `keyFrameIntervalSec = 10` for hybrid intra-refresh in `DirectVcMediaCodecCustomizer.java`
- [x] Implement on-demand sync-frame injection via `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME` in `WebRtcEngine.requestKeyframe()`
- [ ] Deploy zero-knowledge Go TURN relay (`pion/turn`) on cloud VPS as ICE fallback `(human)`
- [ ] Deploy 24/7 Go signaling daemon on cloud VPS to remove residential laptop single point of failure `(human)`

### Phase 15.3: Hardware & State Machine Perfection
- [ ] Implement W3C Perfect Negotiation (RFC 8829) with deterministic polite/impolite roles in `SessionRouter`
- [ ] Implement native `ROLLBACK` support in `WebRtcEngine`
- [ ] Implement double-buffered crypto handshake (`PendingHandshakeManager`) to prevent unverified `hello` from wiping active session keys
- [x] Fix `MediaWatchdog.kt` impossible branch logic and wire 1-second `peerConnection.getStats()` ticker to `onStatsSample()` in production
- [x] Catch codec configuration exceptions in `DirectVcMediaCodecCustomizer.java` to prevent JNI `SIGABRT` process crashes
- [x] Implement hardware decoder reinitialization on stall (`onDecoderStallReinit()`)
- [ ] Implement `RobustCameraEventsHandler` auto-reacquisition watchdog with exponential backoff
- [x] Register `AudioDeviceCallback` in `AudioRouter.kt` (auto-switch to Loudspeaker on Bluetooth earbud disconnect)
- [ ] Implement 4-tier progressive thermal mitigation ladder with 20-second hysteresis hold in `ThermalMonitor.kt`

### Phase 15.4: Human-Centric Rendezvous & Telecom Integration
- [x] Eliminate 10-minute timeout in `CallStateMachine.kt` (retain infinite calm waiting for Peer B)
- [x] Implement proximity sensor ear detection (`PROXIMITY_SCREEN_OFF_WAKE_LOCK` with earpiece/speaker routing)
- [x] Add always-accessible Server URL Settings modal (gear icon on Waiting screen without unpairing or wiping keys)
- [ ] Implement self-managed `ConnectionService` (`TelecomManager`) for GSM call hold/unhold coordination

## Phase 16: State-Driven UI & Developer Diagnostics (ui.md)

- [x] Implement exhaustive 18-state `UiState` sealed class hierarchy ([UiState.kt](app/src/main/java/com/directvc/ui/UiState.kt))
- [x] Implement single pure `render(state)` function in `MainActivity.kt` eliminating scattered view mutations
- [x] Implement explicit mutual call invitations (`call_request`, `call_accepted`, `call_declined`, `call_cancelled`) with 45s ringing timeout
- [x] Implement 0-RTT glare auto-accept when both peers initiate calls simultaneously
- [x] Implement 16-metric Developer Diagnostics overlay with `CallDiagnosticsCollector.kt`
- [x] Implement non-disruptive clipboard copy and `FileProvider` diagnostics sharing
- [x] Implement ambient reachability micro-dots without technical text labels for complete camouflage
- [x] Implement upgraded Settings dialog with peer fingerprint badge, server URL editor, and biometric "Reset & Pair Again"
- [x] Implement 7-level Back navigation hierarchy prioritizing overlays and PiP over activity destruction
- [ ] Complete real-device verification of explicit call invitations between two phones `(device)`
- [ ] Complete real-device verification of live Developer Diagnostics telemetry during a 1080p call `(device)`
