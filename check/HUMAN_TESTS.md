# DirectVC Human and Device Test Procedures

This document tracks all test procedures that require physical devices (OnePlus 12R and Samsung Galaxy S24) or human actions (such as out-of-band code comparison, Tailscale administration, and network switching).

---

## Index of Tests by Phase

### Phase 1: WebRTC and HEVC Verification
1. **HEVC RTP Packetization (Device):**
   - Install DirectVC debug/release APK on both the OnePlus 12R (SM8550-AB) and Samsung Galaxy S24 (SM8650).
   - Initiate a call between both phones.
   - Using `adb logcat | grep -i "webrtc\|hevc\|h265"`, verify outgoing and incoming RTP payload type corresponding to H.265.
2. **Hardware Encoder Implementation & Diagnostic Log (Device):**
   - Conduct or complete a call between OnePlus 12R (SM8550-AB) and Samsung Galaxy S24 (SM8650).
   - Tap "Share Logs" on the Waiting, Error, or Call Ended screen on both phones.
   - Open the shared `directvc-diagnostics.txt` file and find the fixed event:
     `[CODEC_INFO] codec=video/H265 encoder=c2.qti.hevc.encoder decoder=c2.qti.hevc.decoder`
   - Confirm `c2.qti.hevc.encoder` is reported as the hardware encoder and `c2.qti.hevc.decoder` as the hardware decoder on both phones.
   - Also locate the fixed event `[MEDIA_SECURITY]` and confirm negotiated cipher names:
     `[MEDIA_SECURITY] dtls=TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384 srtp=SRTP_AEAD_AES_256_GCM`
3. **Direct P2P Traversal on Real Networks (Device & Human):**
   - Connect Phone A (City A) to cellular (Jio/Airtel 5G) and Phone B (City B) to cellular/Wi-Fi.
   - Confirm direct hole punching over native IPv6 or STUN without TURN relay.
4. **Resolution Scaling with HEVC QP & Hardware Bitrate Control (Device):**
   - Simulate network throttling or signal reduction.
   - Verify VPU scales resolution from 1080p to 720p/540p smoothly based on QP thresholds without freezing.
5. **Phase 1 Gate: HEVC Bidirectional Call (Device):**
   - Conduct a 5-minute call between Device A and Device B.
   - Verify hardware 1080p video flows in both directions with low latency and audio in sync.

### Phase 3: Identity and Remote Pairing Verification
1. **StrongBox vs TEE Keystore Verification (Device):**
   - Run the identity key benchmark on both OnePlus 12R (SM8550-AB) and Samsung Galaxy S24 (SM8650).
   - Check logcat to verify key creation in StrongBox Keymaster. If signing latency is > 300 ms, verify automatic fallback to standard TEE.
2. **Device Screen Lock Authentication on Reset (Device & Human):**
   - On a paired device, tap "Reset Identity / Pairing".
   - Confirm that the system displays the device lock screen prompt (PIN/pattern/biometric).
   - Authenticate with valid screen lock credentials.
   - Confirm identity key is deleted from Keystore and pinned peer key is wiped from storage.
3. **Phase 3 Gate: Remote Pairing Over Daemon (Device & Human):**
   - Step 1 (Laptop): Run `directvc pair` to open a 10-minute pairing window.
   - Step 2 (Phone A & Phone B): Launch DirectVC, enter `wss://<laptop>.<tailnet>.ts.net/ws`, and tap "Start Pairing".
   - Step 3: Observe both phones display the same 8-digit verification code.
   - Step 4 (Users): Compare the 8 digits verbally on an out-of-band voice call (e.g. Signal).
   - Step 5: Both users tap "Match".
   - Step 6: Verify app transitions to Waiting state and locks pairing against future modifications.
   - Step 7 (Laptop): Run `directvc approve <code>` to authorize the new key pair on the signaling server.

### Phase 5: Laptop Signaling Daemon & Tailscale Funnel Verification
1. **Systemd User Service Setup (Human):**
   - Copy `server/directvc.service` to `~/.config/systemd/user/directvc.service`.
   - Build binary: `cd server && go build -o ~/.local/bin/directvc .`
   - Reload and verify: `systemctl --user daemon-reload && systemctl --user status directvc.service`.
2. **Tailscale Funnel Permissions (Human):**
   - Ensure the normal non-root user can manage Tailscale without `sudo`:
     `tailscale set --operator=$USER`
3. **Tailscale Key Expiry (Human):**
   - In the Tailscale Admin Console (login from browser), navigate to Machines -> Select laptop -> Machine Settings -> Disable Key Expiry.
4. **Sleep & Lid-Close Inhibit Verification (Human):**
   - Run `directvc up` on the laptop.
   - Close the laptop lid while on AC power / battery.
   - Confirm that the laptop remains awake and reachable over the network.
5. **Tailscale Funnel Activation & Limits Verification (Human):**
   - Confirm Funnel command syntax: `tailscale funnel --bg --yes 8787` (start) and `tailscale funnel reset` (stop).
   - Activate Funnel: verify with `tailscale funnel status` that port 8787 is exposed over HTTPS.
   - Confirm public endpoint `https://<laptop>.<tailnet>.ts.net` is live with no open router ports.
   - Confirm Tailscale Funnel's current throughput limits and WebSocket upgrade support for `directvc`. If Funnel WebSocket limits or performance are insufficient, consult the user before switching to Cloudflare Tunnel alternative.
6. **Daemon Lifecycle on Laptop Restart (Human):**
   - Reboot the laptop.
   - Run `directvc up` and verify the daemon starts cleanly.
   - Run `directvc down` and confirm the public endpoint becomes unreachable.
7. **Phase 5 Gate: Mobile Data Connection & Rejection (Device):**
   - On Phone A (cellular data), launch DirectVC pointing to `wss://<laptop>.<tailnet>.ts.net/ws`.
   - Verify connection succeeds and transitions to "Waiting for peer...".
   - Using an unapproved phone (with an unapproved identity key), attempt connection in call mode.
   - Verify connection is rejected immediately with close code 4403.

### Phase 6: Call Lifecycle and Network Traversal Verification
1. **Daemon Reconnection After Server Restart (Device):**
   - Start app on Phone A while daemon is offline.
   - Verify UI displays "Waiting for server…".
   - Start daemon with `directvc up` on laptop.
   - Verify Phone A automatically connects without reopening the app.
2. **Laptop Offline Independence (Device):**
   - Establish active P2P call between Phone A and Phone B.
   - Stop daemon on laptop (`directvc down`).
   - Confirm video and audio stream continue uninterrupted between the phones.
3. **Wi-Fi to Cellular Handoff (Device):**
   - During an active call on Phone A, toggle Wi-Fi off to force cellular handover.
   - Verify connection switches to cellular and resumes in < 3.0 seconds.
4. **Inter-city 5G Direct Traversal (City A to City B) (Device & Human):**
   - Phone A in City A on Airtel/Jio 5G; Phone B in City B on Airtel/Jio 5G.
   - Verify direct P2P hole punching over native IPv6 endpoints.
5. **IPv4-Only Symmetric NAT Traversal (Device & Human):**
   - Connect Phone A to an IPv4-only Wi-Fi network with symmetric NAT.
   - Verify STUN connectivity and measure connection establishment time.
6. **10-Second Airplane Mode Recovery (Device):**
   - Toggle Airplane Mode on Phone A for 10 seconds during an active call.
   - Toggle Airplane Mode off; verify automatic recovery without user action.
7. **Weak Network Audio Protection (Device):**
   - Throttle bandwidth below 350 kbps.
   - Verify sender pauses video, peer displays Paused, and 32 kbps CBR Opus voice continues cleanly.
8. **Backgrounding & Incoming Phone Call (Device):**
   - Minimize DirectVC during an active call; verify call engine stays alive in CallService.
   - Simulate incoming cellular call: verify audio focus loss pauses DirectVC and resumes when cellular call ends.
9. **Crash Rejoin Test (Device):**
   - Force-stop DirectVC on Phone A during a call.
   - Reopen DirectVC; verify it generates fresh hello and rejoins without re-pairing.
10. **Phase 6 Gate: Traversal Success Rate (Device):**
    - Perform 20 calls across diverse network combinations (Wi-Fi, LTE, 5G).
    - Verify direct connection rate is >= 99%. If symmetric NAT deadlocks occur, evaluate cloud TURN fallback.
11. **Phase 7 Gate: Cipher Suite Verification on Real Devices (Device):**
    - Connect Phone A and Phone B in a direct call.
    - Inspect WebRTC stats / logcat filter `WebRtcEngine` for `srtpCipher` and `dtlsCipher`.
    - Verify both phones negotiate `SRTP_AEAD_AES_256_GCM` and DTLS `TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384`.
    - Minimize Phone A (without screen share active) and verify Phone A stops sending camera/mic and Phone B displays 'Peer paused'.
    - Verify Android recent apps switcher shows a blank/hidden preview due to `FLAG_SECURE`.
12. **Camera Auto-Exposure in Dim Room (Device):**
    - Move Phone A to a dimly lit room (< 10 lux).
    - Inspect camera AE frame rate via `adb shell dumpsys media.camera`.
    - Verify frame rate drops to ~24 FPS rather than locking at 30 FPS, avoiding underexposed, noisy frames.
13. **First-Frame Video Clarity (Device):**
    - Connect a call on Wi-Fi/5G.
    - Confirm video is sharp 1080p from the very first frame without an initial low-bitrate blocky ramp-up.
14. **Intra-Refresh & No Periodic Quality Pulsing (Device):**
    - Observe a static or slow-moving camera scene for 60 seconds.
    - Verify video stream bitrate is smooth and devoid of 1-second or 2-second periodic I-frame bitrate spikes and visual pulsing artifacts.
15. **Phase 8 Gate: 1080p Quality Verification on Real Calls (Device & Human):**
    - Conduct a 10-minute 1080p call between OnePlus 12R and Samsung Galaxy S24 over Wi-Fi and 5G.
    - Verify hardware encoding via Adreno VPU (`c2.qti.hevc.encoder`) and decoding (`c2.qti.hevc.decoder`) via logcat.
    - Verify frame rate stays 24–30 FPS and average bitrate is ~2.5 Mbps.
    - Confirm both callers accept video quality as crisp and natural.
16. **Platform AEC vs WebRTC AEC3 Benchmark (Device & Human):**
    - Place Phone A and Phone B in a call with speakerphone volume at 100%.
    - Test Run 1 (Platform AEC): Verify `AudioConfig.usePlatformHardwareAec = true`. Speak into Phone A; confirm Phone B speaker audio does not echo back into Phone A mic. Record CPU load via `adb shell top`.
    - Test Run 2 (Software AEC3): Set `AudioConfig.usePlatformHardwareAec = false`. Repeat echo test and compare echo cancellation quality and latency.
    - Confirm exactly one canceller is used with zero dual-canceller artifacts.
17. **Phase 9 Gate: Speakerphone Echo and Full-Duplex Audio (Device & Human):**
    - Place both devices on speakerphone at maximum volume.
    - Perform simultaneous speech (double-talk test) for 2 minutes.
    - Confirm zero acoustic feedback, zero audible echo, and pristine full-duplex Opus voice clarity at 32 kbps CBR.
18. **Screen Share Output Dimensions and Macroblock Boundary Verification (Device):**
    - Phone A (OnePlus 12R) starts screen share.
    - Inspect WebRTC getStats / logcat filter `ScreenCapturer` for frame dimensions. Verify output is clamped to even dimensions: 1920 × 874 in landscape, 874 × 1920 in portrait.
    - Phone B (Samsung Galaxy S24) starts screen share.
    - Verify output is clamped to even dimensions: 1920 × 886 in landscape, 886 × 1920 in portrait.
    - Confirm zero VPU macroblock boundary artifacts or green padding lines.
19. **Screen Share Text Crispness & Motion 60 FPS (Device & Human):**
    - Open a terminal or code editor on Phone A with small text (8pt font).
    - Observe Phone B: confirm text is razor sharp due to `MAINTAIN_RESOLUTION` degradation preference and 4.0 Mbps target.
    - Scroll quickly or play a video: verify motion renders smoothly up to 60 FPS.
20. **Phase 10 Gate: Screen Sharing Quality and Seamless Camera Switching (Device & Human):**
    - During an active call, toggle between Camera and Screen Share 3 times in each direction.
    - Confirm zero call freezes, zero SDP renegotiations, and instant transition without audio drop.
    - Verify stopping screen share removes `mediaProjection` from CallService and removes the in-app indicator.
21. **Cold Start Latency Profile (Device):**
    - Run `adb shell am start-W -n com.directvc/.MainActivity`.
    - Record `TotalTime` on OnePlus 12R and Samsung Galaxy S24.
    - Verify cold start completes in < 500 ms to Waiting for Peer screen.
22. **System Power Consumption Verification (Device):**
    - Run an active 1080p call for 30 minutes over Wi-Fi.
    - Measure battery drain via `adb shell dumpsys batterystats --charged com.directvc`.
    - Confirm total system power draws within estimated ~3.3W to 5.7W envelope (~15–22% battery drop per hour).
23. **PerformanceHintManager & Jitter Buffer Tuning (Device):**
    - If video stutter occurs under heavy background load, inspect PerformanceHintManager work durations via logcat.
    - On stable local Wi-Fi, test lowering jitter buffer minimum delay from WebRTC default to 20ms and confirm audio stays stutter-free.
24. **Phase 11 Gate: 30-Minute Thermal Throttling Test (Device):**
    - Conduct a continuous 30-minute 1080p call in a 25°C room.
    - Monitor `adb shell dumpsys thermalservice` and `PowerManager.getThermalHeadroom()`.
    - Confirm `thermalStatus` stays below `THERMAL_STATUS_SEVERE` and kernel never triggers CPU/GPU emergency thermal throttling.
25. **Phase 12 Gate: Section 8 Empirical Metric Targets Test Suite (Device & Human):**
    - Perform end-to-end testing between Phone A (OnePlus 12R) and Phone B (Samsung Galaxy S24) to verify:
      1. **Call Establishment Time:** Measure time from opening DirectVC on both devices to first decoded video frame. Target: < 2.0 seconds.
      2. **End-to-End Latency:** Perform optical glass-to-glass stopwatch test. Point Phone A camera at stopwatch screen, display on Phone B, film both screens with a high-speed camera. Target: < 200 ms.
      3. **Inter-city 5G Latency (City A to City B):** Measure round-trip time between City A (Airtel/Jio 5G) and City B (Airtel/Jio 5G). Target: < 250 ms.
      4. **Hardware Codec & Cipher Verification via Share Logs:**
         - After establishing a call, tap "End Call" on Phone A, returning both devices to Waiting / Call Ended.
         - Tap "Share Logs" on both phones and export `directvc-diagnostics.txt` via Android's share menu.
         - Open `directvc-diagnostics.txt` on Phone A and Phone B:
           - Search for `[CODEC_INFO]`: verify `codec=video/H265 encoder=c2.qti.hevc.encoder decoder=c2.qti.hevc.decoder`. Confirm Phone A and Phone B both utilize Qualcomm Adreno VPU hardware (`c2.qti.hevc.encoder` and `c2.qti.hevc.decoder`).
           - Search for `[MEDIA_SECURITY]`: verify `dtls=TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384 srtp=SRTP_AEAD_AES_256_GCM`. Confirm AES-256-GCM is active on both DTLS and SRTP layers.
           - Search for `[STATS_SUMMARY]`: verify 10-second summaries report `tx_kbps`, `rx_kbps`, and `tx_fps`/`rx_fps` around 24–30 FPS with expected ~2.5 Mbps bitrate target.
      5. **Keystore Signing Speed:** Measure StrongBox/TEE signing duration. Target: < 300 ms.
      6. **Zero Idle Drain:** Close DirectVC; inspect `adb shell dumpsys alarm` and `adb shell dumpsys jobscheduler`. Confirm zero background wake locks, zero jobs, zero alarm triggers.
      7. **Reconnection on Network Switch:** During active call, toggle Wi-Fi to cellular. Target: < 3.0 seconds recovery.
      8. **10-Second Airplane Mode Loss:** Toggle Airplane mode for 10s. Confirm automatic session resumption.
      9. **Weak Network Audio Protection:** Throttle bandwidth < 350 kbps. Verify video pauses while 32 kbps voice continues cleanly.
      10. **5-Minute Background Survival:** Minimize DirectVC and lock screen. Verify call survives 5 minutes in CallService.
      11. **Crash Rejoin:** Force kill app via `adb shell am force-stop com.directvc` and reopen. Verify automatic reconnection without re-pairing.
      12. **End Call:** Tap End Call. Confirm phone never reconnects automatically.
26. **Offline Release Signing & First-Install Voice SHA-256 Verification (Human):**
    - Generate an offline release keystore on an air-gapped machine using `keytool` (see `REBUILD_AND_UPDATE.md`).
    - Sign the aligned release APK using `apksigner` with APK Signature Scheme v2 and v3.
    - Compute `sha256sum DirectVC.apk`.
    - Prior to installation, conduct a phone call between users over a separate, trusted voice channel (cellular PSTN). Read and confirm the 64-character SHA-256 hash on both ends.
27. **Samsung Galaxy S24 Auto Blocker Handling (Device & Human):**
    - On the Samsung Galaxy S24 (SM8650, One UI 6.0+), open `Settings` -> `Security and privacy` -> `Auto Blocker`.
    - If Auto Blocker prevents sideloading `DirectVC.apk`, temporarily disable it or permit installation from the target source (ADB / My Files).
    - Execute `adb install -r DirectVC.apk` and confirm successful installation.
    - Re-enable Auto Blocker and confirm the app opens and functions without OS policy interference.
28. **Monthly WebRTC Security Maintenance & Rebuild Verification (Human):**
    - On the 1st of each calendar month, inspect Chrome Releases Stable updates (`chromereleases.googleblog.com`) and WebRTC Git changelogs (`webrtc.googlesource.com/src`) for security advisories and CVEs.
    - When a patch is required, rebuild according to `REBUILD_AND_UPDATE.md`, bump `PROTO_VERSION` in `SessionCrypto.kt`, and distribute signed APKs.
    - Confirm that connecting a patched build to an unpatched peer triggers the "Update Needed" screen.
29. **Independent Cryptographic Review Checklist (Human):**
    - Perform an independent expert cryptographic audit of `SessionCrypto.kt`, `SessionHandshakeManager.kt`, and `PairingCrypto.kt`:
      1. Confirm ephemeral X25519 keypairs are generated with cryptographically secure random entropy (`SecureRandom`) and zero key reuse across calls.
      2. Verify domain separation labels (`"DirectVC-daemon-v1"`, `"DirectVC-pair-confirm-v1"`, `"DirectVC-session-v1"`) prevent cross-protocol signature reuse.
      3. Verify transcript hashing: $H(\text{"DirectVC-v1"} \parallel PK_{low} \parallel PK_{high} \parallel N_{low} \parallel N_{high} \parallel E_{low} \parallel E_{high})$ is strictly collision-resistant and ordered by canonical DER byte order.
      4. Verify ECDSA P-256 signatures over transcript and role prove freshness and mutual identity binding.
      5. Verify AES-256-GCM AEAD encryption uses strict 64-bit monotonically increasing counter nonces, preventing replay or message reordering.
      6. Confirm Constant-Time byte comparison on authentication tags and signature verification routines.
      7. Verify hardware Keystore isolation (StrongBox / TEE) prevents private key extraction.
30. **Physical Device Pairing and Laptop Approval (Device & Human):**
    - Start the daemon on the laptop: `directvc up` and open pairing with `directvc pair`.
    - Launch DirectVC on the OnePlus 12R and Samsung Galaxy S24.
    - Enter `wss://<machine>.<tailnet>.ts.net/ws` in the Server URL field and tap `Pair New Device`.
    - Verify that both devices display identical 8-digit confirmation codes. Tap `Match` on both screens.
    - On the laptop, run `directvc pending` to inspect the two ECDSA public key fingerprints.
    - Run `directvc approve <code>` using the 8-digit code. Confirm the keys are atomically saved to `~/.config/directvc/approved_keys.json`.
    - Verify both phones transition to "Waiting for peer…" and Keystore pairing lock is engaged.
31. **Real ICE Restart on Physical Network Switch (Device):**
    - Place OnePlus 12R and Samsung Galaxy S24 in an active call.
    - Disconnect Wi-Fi on Phone A, triggering ICE disconnection.
    - Verify logcat confirms:
      1. WebRtcEngine creates offer with `IceRestart=true` constraint and `peerConnection.restartIce()`.
      2. Offer generation increments (`gen >= 2`).
      3. Offer and answer exchange occurs over the encrypted data channel (if open) or authenticated daemon relay without recreating `WebRtcEngine` or opening a second peer connection.
      4. Call remains in `RECONNECTING` state throughout recovery, and returns to `CONNECTED` upon renegotiated media flow.
32. **Phase 13 Gate: User Sign-Off for Real Use (Human Gate):**
    - Complete tests 1 through 31 on physical hardware between OnePlus 12R and Samsung Galaxy S24.
    - Verify a continuous 30-minute 1080p call between City A and City B over 5G.
    - Sign off for production daily communication.
33. **Device Log, Share Logs, and Reset Verification (Device):**
    - Install release APK on both physical devices.
    - Launch DirectVC: verify "Share Logs" button is visible on the Waiting screen.
    - Tap "Share Logs": verify Android system share sheet appears, allowing exporting `directvc-diagnostics.txt`.
    - Inspect exported log:
      1. Confirm entries contain UTC timestamps and fixed event names (`APP_START`, `SIGNALING`, `STATE_CHANGE`).
      2. Confirm ZERO sensitive information is logged: no IP addresses, no server URLs, no SDP, no candidate strings, no pairing codes, and no cryptographic keys or nonces.
      3. Confirm `adb logcat` on release APK produces zero application logs (`Log.d`).
    - Tap "Reset Identity / Pairing" after authenticating with lock screen:
      - Confirm `directvc.log` and `directvc.log.1` are completely deleted from device storage.
      - Confirm tapping "Share Logs" shows an empty or freshly reset log.

### Several Paired Phones (2.2)
Needs three phones, and four for test 5. None of these have been run yet.
1. Update the server, then both current phones: no new pairing is needed, the app opens on the phone screen with no list, and calls work.
2. Pair a third phone: the list appears on the phone that now has two, and the first pair keeps working before, during, and after approval.
3. A calls B, ends the call, then calls C.
4. During an A-B call, C sees A as amber and has no Start Call button. Then let C tap Start Call at the same moment as A calls B: C gets "On another call" and the A-B call is not disturbed.
5. A-B and C-D calls at the same time.
6. An A-B call survives a switch from Wi-Fi to mobile while C opens and closes the app.
7. Force-stop A during a call with B: Rejoin appears only for B.
8. Remove C: A returns to B's screen with no list, A and B still work, and C can no longer see or call A.
9. A ringing call and a call longer than 11 minutes: no dot flickers and nothing drops.
