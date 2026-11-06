# DirectVC Human and Device Test Procedures

This document tracks all test procedures that require physical devices (OnePlus 12R and Samsung Galaxy S24) or human actions (such as out-of-band code comparison, Tailscale administration, and network switching).

---

## Index of Tests by Phase

### Phase 1: WebRTC and HEVC Verification
1. **HEVC RTP Packetization (Device):**
   - Install DirectVC debug/release APK on both the OnePlus 12R (SM8550-AB) and Samsung Galaxy S24 (SM8650).
   - Initiate a call between both phones.
   - Using `adb logcat | grep -i "webrtc\|hevc\|h265"`, verify outgoing and incoming RTP payload type corresponding to H.265.
2. **Hardware Encoder Implementation (Device):**
   - Query WebRTC getStats during an active call.
   - Inspect the outbound video stream stat `encoderImplementation`.
   - Confirm it reports `c2.qti.hevc.encoder` on both OnePlus 12R and Samsung Galaxy S24.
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
5. **Tailscale Funnel Activation (Human):**
   - Confirm Funnel is active on port 8787: `tailscale funnel status`.
   - Confirm public endpoint `https://<laptop>.<tailnet>.ts.net` is live with no open router ports.
6. **Daemon Lifecycle on Laptop Restart (Human):**
   - Reboot the laptop.
   - Run `directvc up` and verify the daemon starts cleanly.
   - Run `directvc down` and confirm the public endpoint becomes unreachable.
7. **Phase 5 Gate: Mobile Data Connection & Rejection (Device):**
   - On Phone A (cellular data), launch DirectVC pointing to `wss://<laptop>.<tailnet>.ts.net/ws`.
   - Verify connection succeeds and transitions to "Waiting for peer...".
   - Using an unapproved phone (with an unapproved identity key), attempt connection in call mode.
   - Verify connection is rejected immediately with close code 4403.
