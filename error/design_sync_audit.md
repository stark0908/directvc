# DESIGN.md vs code audit

**Historical audit:** The mismatches below were recorded before `DESIGN.md` was updated to describe the current implementation. They are retained as review evidence, not as a live list of document defects.

Reviewed the Android app, signaling server, build configuration, and test suite against `DESIGN.md`. This is a static implementation audit, not proof of runtime behavior on either phone. The document mixes requirements, targets, deployment proposals, and descriptions of existing behavior. It is not fully in sync with the current code. Fixing the document alone could hide missing product requirements; decide for each item whether the design or the implementation is authoritative.

## Confirmed mismatches

1. **TURN fallback is described as deployed and automatic, but is not implemented.** `DESIGN.md` sections 2.1, 7.2 and 9.2 promise TURN fallback. `WebRtcEngine.createPeerConnection` configures only two STUN servers, `server/go.mod` has no TURN implementation, and connecting timeout leads to `NO_DIRECT_PATH` with an error rather than a relay. See `app/src/main/java/com/directvc/call/WebRtcEngine.kt:221`, `app/src/main/java/com/directvc/call/CallStateMachine.kt:63`, and `app/src/main/java/com/directvc/MainActivity.kt:1828`.

2. **Call invitations are signed, not end-to-end encrypted.** The lifecycle diagram labels `call_request` and `call_accepted` encrypted. These messages are constructed as JSON, signed, base64url encoded and sent over the TLS signaling connection before the encrypted session handshake. The daemon can inspect them. The document's protocol table also omits invitation request/accept/decline/cancel payloads. See `DESIGN.md:58` and `app/src/main/java/com/directvc/MainActivity.kt:2105`, `:2156`.

3. **Invitation replay protection has limits the design does not explain.** The app accepts timestamps within ten minutes and retains at most 50 seen request IDs in memory; eviction or process restart loses replay history. The document's statement that clocks are not used applies to the session handshake, not the preceding invitation protocol. See `app/src/main/java/com/directvc/MainActivity.kt:2070` and `:2190`.

4. **Connecting and connected states are described incorrectly.** `DESIGN.md:112` says a connection timeout returns to waiting via relay fallback, while the state machine transitions to `NO_DIRECT_PATH`. `DESIGN.md:113` says connected means the first decoded frame or audio was received; code transitions on `PeerConnectionState.CONNECTED`, with cipher-stat verification started asynchronously. It does not wait for a first media packet. See `CallStateMachine.kt:63`, `WebRtcEngine.kt:292`, and `MainActivity.kt:2376`.

5. **Camera and key startup differ from the design.** `DESIGN.md:261` says ephemeral keys and ICE gathering start at launch, and `:378` says the camera starts on peer presence. After consent, the app starts the accepted-call handshake and creates the peer connection and camera as part of that flow. See `MainActivity.kt:2145`, `RecoveryCoordinator.kt:25`, and `WebRtcEngine.kt:340`. The document also promises the call ends by closing the app, whereas local termination renders the Call Ended screen with Rejoin (`MainActivity.kt:2650`).

6. **The service does not own the call engine throughout the call.** `DESIGN.md:244` and `:613` say `CallService` owns the core engines and the Activity only renders. `MainActivity` creates and controls the engine, session router, signaling client and recovery coordinator; the service receives companion-object references after connection and manages foreground notification and locks. See `MainActivity.kt:1607`, `:1740`, `:2376`, and `call/CallService.kt:33`. Survival across recreation remains a runtime question, not a guarantee established by this structure.

7. **Standby cellular is conditional, not continuously maintained.** `DESIGN.md:135` describes a cellular request during active calls. The implementation checks Wi-Fi periodically and requests cellular only when a usable reported RSSI is at or below -70 dBm; unavailable/strong signal does not trigger it. The callback merely retains the network request; it does not bind the peer connection to that network. See `net/NetworkMonitor.kt:54`, `:64`, `:83` and `MainActivity.kt:2822`.

8. **Daemon connection timers differ materially.** `DESIGN.md:99` and `:539` call the 11-minute limit inactivity cleanup for empty/abandoned rooms. The server starts a fixed timer for each authenticated call connection and closes it after 11 minutes regardless of room activity. Its four-hour timer is reset on successful authentication, not on last disconnection, so it is not precisely four hours after the last phone connection as `DESIGN.md:436` states. See `server/server.go:111`, `:235`, `:258`.

9. **Per-IP limit and proxy interpretation differ.** `DESIGN.md:549` states 10 pre-auth attempts per IP per minute; `NewRateLimiter` sets 15, global limit 30 per minute, plus 32 concurrent pre-auth connections. The server accepts the first `X-Forwarded-For` value without verifying a trusted proxy (`server/server.go:123`), so the per-IP claim depends on ingress configuration and is not a guaranteed identity boundary. See `server/ratelimit.go:25`.

10. **Pairing disconnect and timeout accounting differ.** `DESIGN.md:533` says early disconnect and timeout count as pairing failures. A peer disconnect with another peer present aborts with `recordFailure=false`; the room timer closes a client, and the subsequent disconnect follows that non-penalizing path. Invalid confirmations do increment the failure count. See `server/server.go:258`, `:362`, `:522`.

11. **Revoke is not an atomic removal of both files.** `DESIGN.md:206` says `directvc revoke` atomically removes `approved_keys.json` and `pending.json`. The server atomically replaces the approved file with an empty keys list, then separately attempts to remove the pending and pairing-window files, ignoring removal errors. These separate operations are not one atomic transaction. See `server/storage.go:299`.

12. **Screen-share static frame-rate adaptation is not implemented.** `DESIGN.md:318` specifies 30 fps for motion and 15 fps for static content. `FPS_STATIC` exists as a constant but has no production use; capture format selection and resolution updates use `FPS_MOTION` (30). See `media/ScreenShareConfig.kt:20`, `media/CodecUtils.kt:140`, and `call/WebRtcEngine.kt:611`.

13. **Network quality does not automatically select 720p.** `DESIGN.md:325` says 1080p reverts to 720p if the network degrades. Effective quality is computed only from local and peer quality preferences; network health updates the advisory dot. The watchdog separately pauses video under low bandwidth. See `MainActivity.kt:1329`, `:2519`, `:2803`.

14. **Bitrate claims need qualification.** `DESIGN.md:330` gives 1.5 Mbps starting bitrate on Wi-Fi and strong 5G. `NetworkMonitor` recommends 2.5 Mbps for good Wi-Fi, Ethernet and sufficiently high cellular downstream estimate, and 1 Mbps otherwise. The engine then clamps the recommendation to the current profile's bitrate bounds; at the initial 720p maximum this can remain 2.5 Mbps. See `net/NetworkMonitor.kt:132` and `call/WebRtcEngine.kt:391`.

15. **Bufferbloat field trials are not configured in the app.** `DESIGN.md:608` says the two AIMD/pacer field trials are set. The initialization string in `WebRtcEngine.kt:181` contains the STUN keepalive and audio RED trials, not the claimed AIMD/pacer trials. This does not establish what defaults the bundled WebRTC binary uses.

16. **The custom WebRTC build is not guaranteed pinned when a source tree already exists.** `DESIGN.md:305` describes an exact pinned revision. The build script checks out the pin only when `src` is absent; it uses an existing tree without checking its revision. The existing AAR's provenance and whether its patches are present are not proven merely by the script. See `scripts/build_webrtc_custom.sh:9`, `:22`.

17. **The UI does not exclusively render through UiState.** `DESIGN.md:638` asserts no callback directly changes text or visibility and every event is mapped through a pure renderer. The Activity also updates screen-share visibility and diagnostics text directly, including in stats callbacks. See `MainActivity.kt:2647`, `:2809`.

18. **Some guarantees are expressed more strongly than the code or tests establish.** Examples include guaranteed 100% uninterrupted audio (`DESIGN.md:601`), 0-RTT call establishment (`:65`), prevention of OEM background freezing (`:244`), and guaranteed codec/latency/thermal outcomes. These are design goals or hypotheses requiring device and network measurements, not properties proved by the repository.

## Areas with implementation support

The repository does implement the broad two-peer signed pairing and session handshake, X25519/HKDF/AES-GCM signaling primitives, P-256 keystore identity, explicit call invitations, STUN-based WebRTC, data-channel control, hardware codec selection, Wi-Fi/cellular recovery mechanisms, foreground-service notification and locks, audio-focus routing, thermal monitoring, UI states, and daemon authentication/rate limiting. The presence of implementation or unit tests does not independently prove security, Android lifecycle behavior, negotiated cipher suites, or real network performance.

## Verification and limits

- Android `testDebugUnitTest --offline`: passed (Gradle reported the test task up to date).
- Server `go test -race ./...`: passed (Go reported cached results).
- No physical-device call, Android lifecycle, carrier-network, TURN deployment, custom-AAR provenance, performance, or independent security verification was performed during this review.
- This audit records concrete mismatches found during review; it does not claim exhaustive line-by-line proof that every other statement is correct.
