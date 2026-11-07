# DirectVC: Comprehensive Real-World Reliability & Industrial Robustness Specification (`suggestions.md`)

**Target Environment:** 
* **Peer A (Technical / Developer):** OnePlus 12R (Qualcomm Snapdragon 8 Gen 2 / `SM8550-AB`, OxygenOS 14)
* **Peer B (Non-Technical / User):** Samsung Galaxy S24 (Qualcomm Snapdragon 8 Gen 3 / `SM8650`, One UI 6+)
* **Operational Route:** Inter-city cellular (Reliance Jio 5G SA / 4G and Bharti Airtel 5G NSA / 4G between City A and City B) and asymmetric home broadband Wi-Fi.

---

## 1. System Philosophy: Zero-Cognitive-Load Self-Healing

For a technical user, error codes, logs, and manual "Try Again" buttons are manageable. For a non-technical peer, **any screen requiring manual intervention, showing technical jargon, or leaving them in an unrecoverable state represents an application failure**.

DirectVC's architecture must enforce three non-negotiable real-world reliability laws:
1. **Audio Never Dies:** If the hardware video decoder crashes, packet loss spikes to 30%, or available bandwidth drops below 350 kbps, video must gracefully pause or step down, but **Opus audio remains 100% active and uninterrupted**.
2. **Never Show Terminal Error Screens to Peer B:** Screens with "Try Again", "Timed Out", or "No Direct Path" are eliminated while the app is in the foreground. If the peer or server is temporarily missing, the app continues waiting quietly with calm, human reassurance (*"Waiting for User..."*).
3. **Autonomous Recovery (Zero Manual Re-Dialing):** Elevators, Wi-Fi $\leftrightarrow$ 5G handovers, or laptop sleep states must recover automatically within milliseconds to seconds once IP packets resume.

```
+---------------------------------------------------------------------------------------------------+
|                                  DIRECTVC 5-PILLAR ROBUSTNESS ARCHITECTURE                        |
+---------------------------------------------------------------------------------------------------+
|  [Pillar 1: Cellular Network Layer]                                                               |
|  - 5s STUN Binding Keep-Alives (prevents 20s carrier NAT pinhole collapse on Jio/Airtel)          |
|  - RFC 2198 RED + Audio NACK (protects against 2–6 packet burst losses; zero syllable drops)      |
|  - E2E Zero-Knowledge Go Relay (pion/turn fallback solves 15–20% symmetric CGNAT deadlocks)       |
|  - Active Dual-Radio Binding (ConnectivityManager.requestNetwork warms 5G cellular modem)         |
|                                                                                                   |
|  [Pillar 2: Android OS & OEM Survivability]                                                       |
|  - Engine Ownership in CallService (prevents process freeze/kill by Samsung SSRM & OnePlus Athena)|
|  - Partial WakeLock + Low-Latency Wi-Fi Lock (keeps native media threads alive in pocket)         |
|  - Robust Camera HAL Watchdog (auto-rebinds camera on crash or preemption; no permanent blackouts)|
|  - TelecomManager ConnectionService Integration (native hold/unhold on incoming GSM phone calls)  |
|                                                                                                   |
|  [Pillar 3: Distributed State Machine & Glare-Free Self-Healing]                                  |
|  - W3C Perfect Negotiation (RFC 8829): Deterministic polite/impolite role assignment              |
|  - Native ROLLBACK Support (0-RTT collision resolution on simultaneous dual reconnection)         |
|  - Fixed-Epoch Retransmission (retransmits identical SDP/gen; eliminates generation chasing loop) |
|  - Double-Buffered Crypto Handshake (hot-to-cold session rejoin without dropping active calls)    |
|                                                                                                   |
|  [Pillar 4: Silicon & Thermal Budgeting]                                                          |
|  - Hybrid Intra-Refresh: KEY_INTRA_REFRESH_PERIOD = 30 + 10s periodic IDR (clears green screens)  |
|  - 4-Tier Progressive Thermal Ladder (1080p30 -> 1080p24 -> 720p20 -> Preview Off) with 20s hold |
|  - Dynamic IDR Sync-Frame Injection (clears DPB macroblock corruption under packet loss in <100ms)|
|                                                                                                   |
|  [Pillar 5: Non-Technical Human Factors & Lifecycle]                                              |
|  - Accidental Back Gesture Interception: Shrinks to Picture-in-Picture (PiP), never kills call    |
|  - Audio Continuity on Screen Off / Pocket Mode: Never mute microphone on onPause()               |
|  - Proximity Sensor Ear Detection: Screen off + Earpiece routing; Speaker when pulled away        |
|  - Dynamic AudioDeviceCallback: Earbud disconnect switches to Loudspeaker, not inaudible Earpiece |
|  - Always-Accessible Settings Modal: Edit server URL without wiping Keystore identity keys        |
+---------------------------------------------------------------------------------------------------+
```

---

## 2. Pillar 1: Cellular Network Volatility & Carrier Realities (Jio & Airtel)

### 2.1 The 20-Second UDP NAT Timeout (Silent Connection Death)
* **Real-World Mechanism:** Mobile carrier gateways (PGW/UPF on Reliance Jio and Bharti Airtel) enforce aggressive UDP NAT binding table timeouts of **20 to 30 seconds**. On IPv6, stateful carrier firewalls drop unsolicited inbound UDP packets after 30 seconds of silence.
* **Failure Mode:** When video pauses (due to low bandwidth or camera mute), only 32 kbps audio flows. If audio packets suffer momentary asymmetry or packet suppression, the reverse NAT pinhole collapses silently. Packets sent by Peer A are dropped by Peer B's carrier gateway without sending an ICMP error.
* **Actionable Fix:**
  1. Set WebRTC's ICE candidate pair ping intervals:
     ```kotlin
     rtcConfig.iceBackupCandidatePairPingInterval = 2000
     rtcConfig.iceConnectionReceivingTimeout = 5000 // Raise from 2000ms to 5000ms to tolerate 3GPP DRX
     ```
  2. Enforce active 5-second STUN binding keep-alives via WebRTC field trials during initialization:
     `"WebRTC-StunKeepAliveIntervalMs/5000/"`.

### 2.2 Burst Packet Loss vs. Opus FEC (Audio Syllable Dropouts)
* **Real-World Mechanism:** Cellular physical layers (PHY/MAC) utilize HARQ to correct single-bit errors. Application-layer packet drops on mobile networks are therefore **bursty** (consecutive loss of 2 to 6 packets, or 40–120 ms of audio, during beamforming adjustments or cell handovers).
* **Failure Mode:** Opus in-band FEC (`useinbandfec=1`) only embeds a single low-bitrate copy of packet $N-1$ into packet $N$. When a 2-packet burst is lost, in-band FEC fails completely, causing robotic speech or dropped syllables.
* **Actionable Fix:**
  1. **RFC 2198 RED (Redundant Audio Data):** Enable WebRTC native audio RED via field trials:
     `"WebRTC-Audio-Red-Send/Enabled/"` and `"WebRTC-Audio-Red-Receive/Enabled/"`. Each packet carries primary frame $N$ along with redundant frames $N-1$ and $N-2$. Even if two consecutive packets are lost, packet $N$ reconstructs both missing frames. At 32 kbps mono, this adds only ~32 kbps overhead.
  2. **Audio NACK (Negative Acknowledgement):** Inject `a=rtcp-fb:111 nack` into SDP in `AudioConfig.kt`. Because the City A–City B fiber RTT is only 25–50 ms, NetEQ's 80 ms jitter buffer allows lost audio packets to be retransmitted over RTP before playout time.

### 2.3 Bufferbloat Mitigation on City A–City B Mobile Corridor
* **Real-World Mechanism:** Mobile base stations (eNodeB/gNodeB) maintain large RLC queues. During handovers, packets queue for 200–600 ms and then flush at maximum line rate. Transport-Wide Congestion Control (TWCC / Goog-CC) misinterprets this sudden delay spike as severe network congestion and violently cuts bandwidth from 2.5 Mbps to 300 kbps, triggering a sawtooth collapse.
* **Actionable Fix:**
  1. Clamp Goog-CC backoff factor to 0.85 via field trials:
     `"WebRTC-Bwe-AimdRateControlConfig/initial_backoff_factor:0.85/"` (cuts bitrate by only 15% instead of 50% on transient delay spikes).
  2. Clamp pacer burst interval to 5 ms:
     `"WebRTC-Pacer-MinPacketLimitMs/min_packet_limit_ms:5/"`.

### 2.4 The 15–20% NAT Deadlock & Zero-Knowledge Relay Architecture
* **Real-World Mechanism:** In India, millions of home broadband and FTTH connections (Airtel Xstream, local fiber ISPs) use low-cost GPON ONT routers configured strictly with **IPv4 CGNAT (100.64.0.0/10)** without IPv6 enabled. Furthermore, carrier firewalls on 5G frequently block unsolicited inbound IPv6 UDP.
* **Failure Mode:** When both endpoints are behind symmetric NAT or strict firewalls, direct STUN hole-punching deadlocks. Pure P2P guarantees that **15% to 22% of all calls terminate in `NO_DIRECT_PATH`**.
* **Actionable Fix:**
  1. Deploy a standalone, zero-maintenance Go TURN relay using `pion/turn` on a $0–$3.50/mo cloud instance in Mumbai or City B.
  2. WebRTC ICE priorities ensure that `relay` candidates are used **only** when direct P2P fails. For 80–85% of calls, relay egress is 0 bytes.
  3. **Zero-Knowledge Security:** All media is encrypted with `SRTP_AEAD_AES_256_GCM` derived from hardware Keystore keys. The relay sees only opaque encrypted UDP packets.

### 2.5 Decoupling Signaling from the Laptop
* **Failure Mode:** Binding the signaling daemon to a residential laptop via Tailscale Funnel creates a single point of failure: if the laptop sleeps, drops home Wi-Fi, or closes its lid, mid-call ICE recovery is impossible.
* **Actionable Fix:** Run the static Go signaling binary (`server/server.go`) as a systemd service on the same Mumbai cloud VPS as the relay. City A $\leftrightarrow$ Mumbai $\leftrightarrow$ City B round-trip is < 30 ms, providing 100% 24/7 uptime with zero laptop dependency.

---

## 3. Pillar 2: Android OS & OEM Survivability (OxygenOS & One UI)

### 3.1 Architectural Inversion: Moving Engine Ownership to `CallService`
* **Vulnerability:** In `MainActivity.kt`, `webRtcEngine`, `signalingClient`, and `recoveryCoordinator` are owned by the Activity. In `MainActivity.onPause()`, `webRtcEngine?.setAudioEnabled(false)` is actively invoked.
* **Failure Mode:** When the non-technical peer locks the screen or puts the phone in their pocket, `onPause()` is called: **the microphone is muted and the call is paralyzed**. If Android reclaims `MainActivity`, `onDestroy()` kills the call.
* **Actionable Fix:**
  1. Migrate the lifecycle and instances of `WebRtcEngine`, `SessionRouter`, and `SignalingClient` into `CallService`. `MainActivity` merely binds to `CallService` to render video surfaces.
  2. In `MainActivity.onPause()`, **never disable audio**. Only pause camera capture if the screen is off.
  3. Acquire a `PowerManager.PARTIAL_WAKE_LOCK` and `WifiManager.WIFI_MODE_FULL_LOW_LATENCY` inside `CallService.onCreate()` to prevent Linux kernel autosleep and Wi-Fi DTIM throttling.
  4. Declare Android 14 `FOREGROUND_SERVICE_TYPE_PHONE_CALL` in `AndroidManifest.xml`.
  5. Verify battery optimization exemption (`Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) during initial pairing to prevent Samsung SSRM and OnePlus Athena from freezing background threads.

### 3.2 Robust Camera HAL Preemption & Crash Watchdog
* **Vulnerability:** `WebRtcEngine.kt` passes `null` as the `CameraEventsHandler` argument in `createCapturer()`.
* **Failure Mode:** If another app requests the camera (e.g. flashlight, quick camera shortcut) or the Qualcomm camera daemon crashes, WebRTC closes the session. DirectVC never reopens the camera; the peer sees a permanent frozen green or black screen.
* **Actionable Fix:**
  Implement `RobustCameraEventsHandler` implementing `CameraVideoCapturer.CameraEventsHandler`:
  1. On `onCameraError` or `onCameraDisconnected`, keep the `VideoTrack` and `PeerConnection` alive.
  2. Execute an exponential backoff watchdog (1s, 2s, 4s, 8s, 10s) polling `CameraManager.getCameraIdList()`.
  3. As soon as the Camera HAL recovers, re-instantiate `Camera2Capturer` and restart capture without tearing down the call.

### 3.3 TelecomManager & System Phone Call Coordination
* **Vulnerability:** If an incoming cellular phone call (VoLTE/GSM) rings during a DirectVC call, telephony grabs exclusive hardware priority. When the user rejects the call, Android resets audio mode to `MODE_NORMAL`, disabling Qualcomm hardware AEC in the Hexagon DSP and causing howling acoustic feedback.
* **Actionable Fix:**
  1. Integrate Android's `TelecomManager` via a self-managed `ConnectionService` (`CAPABILITY_SELF_MANAGED`). DirectVC registers as an official system call.
  2. When an incoming cellular call arrives, the system UI displays native "Hold DirectVC and Answer" options.
  3. When declined or finished, `Connection.onUnhold()` automatically restores `MODE_IN_COMMUNICATION` and reclaims audio hardware cleanly.

---

## 4. Pillar 3: Distributed State Machine & Glare-Free Self-Healing

### 4.1 W3C Perfect Negotiation (RFC 8829)
* **The Problem (Glare):** When a network drop occurs, both phones detect connection interruption simultaneously and generate competing ICE restart offers. Receiving an offer while in `HAVE_LOCAL_OFFER` throws an unrecoverable `InvalidStateError`.
* **The Mathematical Solution:** Assign roles deterministically using the pinned identity public keys:
  $$\text{isPolite} = (PK_{\text{local}} > PK_{\text{peer}}) \quad (\text{unsigned lexicographical byte comparison})$$
  * **Impolite Peer ($PK_{\text{low}}$):** Ignores colliding offers; awaits the polite peer's answer.
  * **Polite Peer ($PK_{\text{high}}$):** Rolls back its pending offer using native `SessionDescription.Type.ROLLBACK`, transitions signaling state back to `STABLE`, and accepts the incoming offer.
  * **Result:** Resolves glare in 0 RTT without dropping the cryptographic session.

```kotlin
// Native Rollback implementation in WebRtcEngine.kt:
fun rollbackLocalDescription(onSuccess: () -> Unit, onFailure: (String) -> Unit) {
    val rollbackDesc = SessionDescription(SessionDescription.Type.ROLLBACK, "")
    peerConnection?.setLocalDescription(object : SdpObserverAdapter() {
        override fun onSetSuccess() { onSuccess() }
        override fun onSetFailure(error: String?) { onFailure(error ?: "Rollback failed") }
    }, rollbackDesc)
}
```

### 4.2 Decoupling Retransmission from Generation Escalation
* **Vulnerability:** In `SessionRouter.kt`, `sendIceRestartOfferWithRetry` retries every 5 seconds, incrementing `iceGeneration` ($gen = 1 \to 2 \to 3$). If an answer for $gen=1$ arrives at 5.2 seconds, it is rejected as stale or throws:
  `hm.abortSession("Offer hash mismatch on answer! Handshake binding violated.")`
  triggering an unhandled `SecurityException` and killing the session.
* **Actionable Fix:**
  1. Separate retransmission from epoch generation: retrying an unacknowledged offer must **retransmit the IDENTICAL SDP and generation number**.
  2. The generation number increments *only* when an epoch terminates (on valid answer or rollback).
  3. Store `sentOfferSdp` per generation in a map (`mapOf<Int, String>()`) so late answers are reconciled safely without throwing exceptions.

### 4.3 Double-Buffered Crypto Handshake Manager
* **Vulnerability:** When a phone restarts after process death (cold start), it sends a fresh `hello`. A dirty peer must not prematurely wipe its active session keys upon receiving an unverified `hello`, or rogue packets could sever an active call.
* **Actionable Fix:** Buffer incoming handshake attempts in a `PendingHandshakeManager`. Media continues flowing under active session keys until the new peer signature verifies against the pinned identity key. Once verified, execute an atomic key swap and recreate the PeerConnection.

---

## 5. Pillar 4: Silicon & Thermal Budgeting (Snapdragon 8 Gen 2 / 8 Gen 3)

### 5.1 Thermal Reality Under Sustained 1080p HEVC Encode
* **Power Dissipated:**
  * Qualcomm Spectra ISP (1080p YUV generation): ~1.2 W
  * Qualcomm Adreno VPU (`c2.qti.hevc.encoder`): ~1.4 W
  * LPDDR5X Memory Bus (raw frame transfer): ~0.8 W
  * AMOLED Display Panel (120 Hz LTPO compositing): ~1.6 W
  * RF Baseband (2.5 Mbps UDP): ~0.6 W
  * **Total Heat Generated:** **~5.6 W**
* **Chassis Dissipation Limit:** A sealed smartphone chassis dissipates **~3.5 W to 4.0 W** at ambient temperature (25°C). Unmanaged, the device accumulates +1.6 W to +2.1 W of net heat, reaching 49°C skin temp within 15–20 minutes and triggering kernel thermal throttling or camera sensor shutdown.

### 5.2 The 4-Tier Progressive Mitigation Ladder (with 20s Hysteresis)
Replace the binary 720p switch with a 4-tier progressive ladder:
* **Tier 0 (Normal, Thermal Headroom < 0.75):** 1080p @ 30 fps, 2.5 Mbps target.
* **Tier 1 (Preventive, Thermal Headroom ≥ 0.75):** 1080p @ 24 fps, 1.6 Mbps target (cuts VPU/ISP power by 30% while keeping 1080p resolution).
* **Tier 2 (Moderate, Thermal Headroom ≥ 0.85):** 720p @ 20 fps, 900 kbps target (cuts pixel count by 56%).
* **Tier 3 (Severe, Thermal Headroom ≥ 0.95):** 480p @ 15 fps, 400 kbps target; pause local camera preview rendering on the display (instantly saving ~1.5 W of GPU compositing heat).
* **Hysteresis Hold:** Escalation to a higher tier is immediate to protect silicon; de-escalation requires remaining below the lower threshold for at least **20 seconds** to prevent thermal oscillation.

### 5.3 Hybrid Intra-Refresh & Dynamic IDR Keyframe Injection
* **Vulnerability:** `DirectVcMediaCodecCustomizer.java` sets `KEY_INTRA_REFRESH_PERIOD = 30` with `keyFrameIntervalSec = 3600` (periodic keyframes disabled), but `WebRtcEngine.requestKeyframe()` is currently an empty stub. If packet loss corrupts an intra-refresh cycle, the Adreno VPU DPB (Decoded Picture Buffer) stays corrupted, leaving the peer with a **permanent frozen green screen ($Y=0, U=0, V=0$)**.
* **Actionable Fix:**
  1. Set `keyFrameIntervalSec = 10` in `DirectVcMediaCodecCustomizer.java`. Periodic 10s IDR frames add <1.5% bitrate overhead but guarantee automatic recovery from reference buffer corruption.
  2. Implement functional keyframe injection via `MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME` on `c2.qti.hevc.encoder`:
     ```kotlin
     val bundle = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
     mediaCodec?.setParameters(bundle)
     ```
  3. When packet loss or decoder stall is detected, trigger an immediate hardware sync frame.

---

## 6. Pillar 5: Zero-Cognitive-Load Non-Technical UX

### 6.1 Eliminate Terminal Dead-End Screens
* **Vulnerability:** `CallStateMachine.kt` sets a 10-minute timeout on `WAITING_FOR_PEER` and `WAITING_FOR_SERVER`, transitioning to `TIMED_OUT` with a "Try Again" button.
* **Failure Mode:** If Peer B opens the app 15 minutes early, they land on a scary error screen. When Peer A opens the app, Peer B is stuck and will not auto-connect.
* **Actionable Fix:** Remove `CallState.TIMED_OUT` from waiting states. Retain calm, infinite waiting with human reassurance (*"Waiting for User... The call will start automatically when User opens DirectVC"*).

### 6.2 Accidental Back-Press Interception & Picture-in-Picture (PiP)
* **Vulnerability:** Accidental back gestures or taps invoke `Activity.onDestroy()`, terminating the call immediately.
* **Actionable Fix:** Register an `OnBackPressedCallback`:
  - When in `CONNECTED` state, back press minimizes the app into Android Picture-in-Picture (`android:supportsPictureInPicture="true"`).
  - The call continues uninterrupted in a floating window.

### 6.3 Proximity Sensor Ear Detection
* **Vulnerability:** DirectVC defaults to loudspeaker without proximity sensor handling. If Peer B raises the phone to their ear like a traditional call, their cheek triggers buttons, and loudspeaker audio blasts their ear.
* **Actionable Fix:** Acquire `PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK`. When raised to the ear:
  - Display turns off automatically (preventing mis-touches).
  - Audio dynamically switches from Loudspeaker (`TYPE_BUILTIN_SPEAKER`) to Earpiece (`TYPE_BUILTIN_EARPIECE`).
  - When pulled away from ear, display turns back on and audio returns to Loudspeaker.

### 6.4 Dynamic AudioDeviceCallback (Mid-Call Earbud Disconnect)
* **Vulnerability:** `AudioRouter.kt` routes audio once at startup and never registers an `AudioDeviceCallback`. When Bluetooth earbuds disconnect, Android defaults to `TYPE_BUILTIN_EARPIECE`. At arm's length, the earpiece is inaudible (30 dB drop); Peer B assumes the call dropped and hangs up.
* **Actionable Fix:** Register an `AudioDeviceCallback`:
  - When earbuds disconnect (`onAudioDevicesRemoved`): Instantly route audio to **`TYPE_BUILTIN_SPEAKER`**.
  - When earbuds connect (`onAudioDevicesAdded`): Auto-route to the earbuds.
  - Exclude `TYPE_BLUETOOTH_A2DP` from communication routing (A2DP lacks microphone support).

### 6.5 Always-Accessible Server Settings
* **Vulnerability:** `pairing_container` is hidden once paired. If the signaling address changes, Peer B is locked out in `WAITING_FOR_SERVER` forever, unable to edit the address without clearing all app storage in Android settings.
* **Actionable Fix:** Add a discrete Settings Gear (⚙) icon on the Waiting screen to allow editing the server URL without wiping Keystore identity keys or unpairing the peer.

---

## 7. Phased Implementation Roadmap

```mermaid
flowchart TD
    subgraph Phase 1: High-Impact Stability & Lifecycle
        P1A["Migrate Call Engine ownership to CallService"]
        P1B["Prevent accidental Back-press termination (Enable PiP)"]
        P1C["Audio continuity on screen off / pocket mode"]
        P1D["Fix ICE restart retry race & generation mapping"]
    end

    subgraph Phase 2: Cellular & Codec Bulletproofing
        P2A["5s STUN keep-alive + 5s receiving timeout"]
        P2B["RFC 2198 RED + Audio NACK in SDP"]
        P2C["Deploy zero-knowledge Go TURN relay on cloud VPS"]
        P2D["Hybrid Intra-Refresh (10s periodic IDR + sync-frame injection)"]
    end

    subgraph Phase 3: Hardware & State Machine Perfection
        P3A["W3C Perfect Negotiation (Polite Rollback) in WebRtcEngine"]
        P3B["Robust CameraEventsHandler auto-reacquisition watchdog"]
        P3C["Dynamic AudioDeviceCallback (earbud disconnect -> Loudspeaker)"]
        P3D["4-Tier Progressive Thermal Ladder with 20s hysteresis hold"]
    end

    subgraph Phase 4: Human-Centric Rendezvous & Telecom
        P4A["Remove 10m Timed Out screen (infinite calm waiting)"]
        P4B["Proximity sensor ear detection (earpiece/screen off)"]
        P4C["TelecomManager ConnectionService integration"]
        P4D["Always-accessible Server URL Settings modal"]
    end

    Phase 1 --> Phase 2 --> Phase 3 --> Phase 4
```

---
*Specification compiled for DirectVC Core Engineering.*
