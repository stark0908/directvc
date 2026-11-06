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
  Blocked: WebRTC source checkout requires ~40+ GB disk space, but only 18 GB is available on /home. Repeatable build script provided in scripts/build_webrtc_custom.sh; using stream-webrtc-android for development per checklist rule.
- [!] Enable H.265 in the build
  Blocked: Requires full WebRTC source compilation; hardware H.265 encoder and decoder are selected via custom factories.
- [!] Use the custom build in the Android project
  Blocked: Using prebuilt stream-webrtc-android:1.3.8 for development per checklist instructions.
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

- [ ] Generate a non-exportable EC P-256 identity key in Android Keystore
- [ ] Prefer StrongBox, and use the TEE-backed Keystore if signing exceeds 300 ms
- [ ] Confirm the APK contains no secrets
- [ ] Build the Pair flow with commit-then-reveal, using 32-byte random nonces
- [ ] Reveal only after receiving the peer's commitment, and verify the received commitment
- [ ] Derive the 8-digit code exactly as section 3.1 specifies
- [ ] Add the server address field to the Pair screen, and store it locally
- [ ] Show the code with a Match action on both phones
- [ ] Pin exactly one peer key in protected storage, then lock pairing
- [ ] Abort and store nothing on a mismatch or a 10-minute timeout
- [ ] Refuse pairing on an already paired phone
- [ ] Protect reset with the screen lock, and delete the identity key and pinned peer
- [ ] Test a commitment mismatch, a tampered key, and a timeout
- [ ] **Gate:** both phones pair remotely after comparing the code by voice `(device)` `(human)`

## Phase 4: Session Handshake (Section 3.2)

- [ ] Generate in-memory ephemeral X25519 keys and 32-byte nonces at launch
- [ ] Build the sorted, domain-separated transcript exactly as designed
- [ ] Implement the phone-to-phone payloads, key derivation, nonce and additional data in section 7.3
- [ ] Send the encrypted `offer` right after `sig`, with the answerer holding it until the signature verifies
- [ ] Add `proto` and `app` to `hello`, and show Update Needed on a `proto` mismatch
- [ ] Sign `"DirectVC-session-v1" || Role || Transcript` once per session
- [ ] Verify the signature against the pinned key
- [ ] Derive one AES-256-GCM key per direction with HKDF
- [ ] Encrypt all SDP, DTLS fingerprints and ICE candidates end to end
- [ ] Use per-direction counter nonces, and reject repeated or older counters
- [ ] Add ICE generation numbers and the offer hash to answers
- [ ] Verify signatures and tags before any SDP or ICE string reaches WebRTC
- [ ] Erase session keys when the call ends
- [ ] Choose the offerer by public key byte order
- [ ] Test a wrong key, replayed handshake, tampered ciphertext, reordered counter and swapped fingerprint
- [ ] **Gate:** all rejection tests pass

## Phase 5: Laptop Daemon (Section 7.1)

Section 7.3 is the exact specification.

- [ ] Build the single Go binary `directvc`, with `up`, `down`, `pair`, `serve`, `pending` and `approve` commands
- [ ] Make `directvc up` start the daemon and Funnel, block sleep including lid close, and report status
- [ ] Make `directvc down` take both offline and release the sleep block
- [ ] Shut the daemon down 4 hours after the last phone connection
- [ ] Keep pairing closed unless `directvc pair` opened the 10-minute window, and close it after 3 failures
- [ ] Listen only on `127.0.0.1:8787`, path `/ws`
- [ ] Store approved and pending keys in the specified files, with `0600` permissions and atomic writes
- [ ] Reject every call authentication if the approved key file is empty or missing
- [ ] Authenticate with a random challenge and the `DirectVC-daemon-v1` label
- [ ] Add a connection to a room or slot only after signature verification
- [ ] Implement the daemon messages, close codes and connection replacement
- [ ] Send `peer_present` only when both approved phones are authenticated
- [ ] Relay opaque messages only between the two authenticated phones, with no queueing
- [ ] Provide one pairing slot, and verify both `pair_confirm` messages
- [ ] Write the pending pair and code, with approval never automatic
- [ ] Make `directvc approve <code>` reject a wrong or expired code
- [ ] Enforce every limit in the section 7.3 table
- [ ] Confirm logs contain no keys, IP addresses, connection events or call activity
- [ ] Keep no databases, call logs or message history
- [ ] Add `go test -race` tests for auth failure, unapproved keys, empty key file, relay isolation, replacement, limits and pairing approval
- [ ] Add the `directvc.service` systemd user service, running as a non-admin user `(human)`
- [ ] Allow the normal user to manage Funnel without `sudo` `(human)`
- [ ] Turn off Tailscale key expiry for the laptop `(human)`
- [ ] Confirm the laptop stays awake with the lid closed after `directvc up` `(human)`
- [ ] Set up Tailscale on the laptop and enable Funnel for the daemon, with no open router ports `(human)`
- [ ] Confirm Funnel's current limits and WebSocket support, and ask before switching to the Cloudflare Tunnel alternative
- [ ] Keep the server address configurable, with no real address committed
- [ ] Confirm `directvc up` works after a full laptop restart, and `directvc down` makes the address unreachable `(human)`
- [ ] **Gate:** phones connect through Funnel over mobile data, and an unapproved client is rejected `(device)`

## Phase 6: Call Lifecycle and Network (Sections 2, 7.2)

- [ ] Connect to the daemon on launch and show Waiting
- [ ] Show "Waiting for server…" and retry automatically after 1, 2, 4, 8, then every 10 seconds
- [ ] Stop retrying at 10 minutes when waiting to connect, and 60 seconds during call recovery
- [ ] Confirm a phone connects without reopening the app after the laptop restarts `(device)`
- [ ] Stop waiting after 10 minutes and return to idle
- [ ] Use trickle ICE and continual gathering
- [ ] Enable IPv6 candidates
- [ ] Configure public STUN
- [ ] Disconnect from the daemon once P2P is established
- [ ] Implement every state and timeout in section 2.1
- [ ] Resend handshake messages every 2 seconds as identical bytes, handle duplicates safely, and mark end of candidates
- [ ] Restart an unfinished handshake when a `hello` has a new nonce, and test that this can't deadlock
- [ ] Clear a dead socket on handshake timeout
- [ ] Show clear status for server offline, peer absent, no direct path and reconnecting
- [ ] Offer Try Again after a timeout or no direct path
- [ ] Request mobile data only when Wi-Fi gets weak, and release it when Wi-Fi recovers or the call ends
- [ ] Tune ICE to detect a lost path in about 2 seconds, with a 1-second grace period
- [ ] Reconnect from each phone independently, and send `reconnect` over any working path
- [ ] Run ICE restart with existing session keys and no new signature, over the data channel if possible, otherwise the daemon
- [ ] End the call if recovery fails within 60 seconds
- [ ] Add the encrypted data channel for End Call, camera state and recovery
- [ ] Stop the camera and mic immediately when the call ends
- [ ] Confirm media continues when the laptop goes offline during a stable call `(device)`
- [ ] Test Wi-Fi to mobile data `(device)`
- [ ] Test mobile data on both phones, City A to City B `(device)` `(human)`
- [ ] Test one phone on IPv4-only Wi-Fi `(device)` `(human)`

### Call Robustness (Sections 2.3, 2.4, 3.4)

- [ ] Run the call engine in a foreground service for the whole call, with the Activity only drawing UI
- [ ] Pause video and keep audio below about 350 kbps, send `video_paused`, and resume with a keyframe above about 500 kbps for 5 seconds
- [ ] Add the audio watchdog, with missing audio as the only sign of a lost connection
- [ ] Rate-limit keyframe requests when video is missing, and reinitialize a stalled decoder
- [ ] Set foreground service types from granted permissions, and confirm a denied permission can't crash the app
- [ ] Keep the screen on while waiting and during calls
- [ ] Close the daemon connection if minimized while waiting, and reconnect on return
- [ ] Play a short sound when a call connects
- [ ] Make the volume keys control call volume
- [ ] Handle minimizing, rotation and audio focus loss, with the peer seeing Paused
- [ ] Route audio to Bluetooth or wired headsets automatically, and default to the speaker otherwise
- [ ] Handle busy camera or mic and denied permissions, and continue with what works
- [ ] Rejoin after a crash with a new `hello` and no pairing
- [ ] Close the app on End Call, and show Call Ended with Rejoin on the other phone
- [ ] Confirm a phone never reconnects automatically after End Call
- [ ] Return automatically to Waiting for Peer only after recovery fails
- [ ] Pass the short signal loss test `(device)`
- [ ] Pass the weak network test, with no false Reconnecting during video pause `(device)`
- [ ] Pass the backgrounding test `(device)`
- [ ] Pass the crash rejoin test `(device)`
- [ ] Test an incoming phone call and Bluetooth connecting during a call `(device)`
- [ ] **Gate:** direct connection success is above 99%, otherwise ask about adding TURN (section 7.2) `(device)`

## Phase 7: Media Security (Sections 3.3, 3.4)

- [ ] Offer only `SRTP_AEAD_AES_256_GCM`, patching the build if needed
- [ ] Require ephemeral DTLS key exchange, ECDSA certificates and AES-256-GCM
- [ ] Check negotiated ciphers in WebRTC stats, and abort if not allowed
- [ ] Set `FLAG_SECURE`
- [ ] Set `allowBackup="false"` and `dataExtractionRules`
- [ ] Prohibit cleartext traffic
- [ ] Stop camera and mic when minimized, unless screen sharing
- [ ] Test the weaker-cipher rejection
- [ ] **Gate:** both phones report the allowed ciphers `(device)`

## Phase 8: Video Quality (Section 4.3)

- [ ] Camera: 1080p at 24 to 30 fps, 0.3 to 6.0 Mbps, target 2.5 Mbps
- [ ] Set the camera auto-exposure range to about 24 to 30 fps, and check quality in a dim room `(device)`
- [ ] Start at about 2.5 Mbps on Wi-Fi and strong 5G, and about 1.0 Mbps on LTE or weak signal
- [ ] Preserve frame rate for camera, stepping down to 720p and 540p only under real congestion
- [ ] Tune resolution scaling to be less eager than the default
- [ ] Add intra-refresh where supported, and send full keyframes only at call start or on request
- [ ] Set `KEY_PRIORITY = 0` on the encoder and `KEY_LOW_LATENCY = 1` on the decoder
- [ ] Use the zero-copy texture path
- [ ] Handle portrait and landscape
- [ ] Confirm clear video from the first frame `(device)`
- [ ] Confirm no periodic quality pulsing `(device)`
- [ ] **Gate:** 1080p quality accepted on real calls `(device)` `(human)`

## Phase 9: Audio (Section 5)

- [ ] Opus, mono, 48 kHz, 32 kbps CBR, 20 ms packets
- [ ] Turn DTX off
- [ ] Enable in-band FEC
- [ ] Protect audio bandwidth over video
- [ ] Benchmark platform AEC against AEC3 `(device)`
- [ ] Keep exactly one echo canceller
- [ ] **Gate:** clear audio with no echo on speakerphone `(device)` `(human)`

## Phase 10: Screen Share (Sections 3.4, 4.3)

- [ ] Add the `mediaProjection` type to the call service only by user action during a call
- [ ] Remove the type when sharing ends
- [ ] Request new consent for each sharing session
- [ ] Show an in-app indicator and service notification
- [ ] Target 1920 × 874 on the 12R and 1920 × 886 on the S24, with even dimensions
- [ ] Verify the real output size on both phones `(device)`
- [ ] Use 60 fps for motion and 15 fps when static, 0.5 to 6.0 Mbps
- [ ] Preserve resolution over frame rate
- [ ] Recalculate size on rotation
- [ ] Switch between camera and screen without renegotiation issues
- [ ] **Gate:** text stays sharp and audio continues in the background `(device)`

## Phase 11: Thermals and Speed (Section 6)

- [ ] Add a thermal status listener and `getThermalHeadroom()`
- [ ] Keep 1080p until close to throttling, then scale down
- [ ] Set `Surface.setFrameRate()` with `FIXED_SOURCE`: 30 for camera, 60 for moving screen share
- [ ] Stop the camera session while waiting or muted
- [ ] Start the camera on Peer Present, in parallel with the handshake
- [ ] Hold a low-latency Wi-Fi lock during calls
- [ ] **Gate:** a 1080p call lasts 30 minutes without dropping below 24 fps `(device)`

### Only if measurements show a need (Section 6.3)

- [ ] Add `PerformanceHintManager` to media threads
- [ ] Tune the jitter buffer
- [ ] Add Baseline Profiles

## Phase 12: Final Verification (Section 8)

- [ ] Call setup under 2 seconds `(device)`
- [ ] Glass-to-glass latency under 200 ms `(device)`
- [ ] 30-minute 1080p call passes `(device)`
- [ ] 100% hardware HEVC on both phones `(device)`
- [ ] Keystore signature under 300 ms `(device)`
- [ ] Zero background services, receivers or wake locks when closed `(device)`
- [ ] Network switch recovery under 3 seconds with the laptop awake `(device)`
- [ ] Confirm measured power figures, or update the estimates in section 6.1 `(device)`
- [ ] Decompile the release APK and confirm no secrets or debug signing

## Phase 13: Release (Section 3.5)

- [ ] Create a dedicated release key and store it offline `(human)`
- [ ] Compare the first APK's SHA-256 on a voice call before installing `(human)`
- [ ] Check Samsung Auto Blocker during installation on the S24 `(device)` `(human)`
- [ ] Set up the monthly WebRTC security check `(human)`
- [ ] Document the rebuild and signed APK update steps
- [ ] Complete an independent review of pairing and the handshake `(human)`
- [ ] Fix all review findings
- [ ] Pair the two real phones and approve the keys on the laptop `(device)` `(human)`
- [ ] **Gate:** user signs off for real use `(human)`
