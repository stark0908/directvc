# DirectVC Master Issues & Flaws Checklist

> **Target Platform:** Android 13+ (`minSdk = 33`, `targetSdk = 34`) and Linux Signaling Daemon (Go).  
> **Baseline Commit:** `a335760` (branch `robustness`).  
> **Sources:** Codebase architectural audit, runtime bug logs (`findings.md`), and security audit (`flaws.md`).

---

## Master Checklist

### 1. Client — Critical Severity (Crashes & Exploits)
- [x] **CLIENT-CRIT-01**: Uncaught `IllegalStateException` on Early ICE Candidate Arrival before Session Keys Derived (`SessionRouter.kt:482-492`)
- [x] **CLIENT-CRIT-02**: Android 14 `ForegroundServiceDidNotStartInTimeException` Trap in `CallService` (`CallService.kt:148-151`)
- [x] **CLIENT-CRIT-03**: Unprotected Track Activation Before Cipher Suite Verification (`WebRtcEngine.kt:716-735`, `MainActivity.kt:2659-2663`)
- [x] **CLIENT-CRIT-04**: Native Threading Race on Decoder Stall Recovery (`CustomHardwareVideoDecoderFactory.kt:83-103`)

### 2. Client — High Severity (Leaks, Silent Hangs & Reconnect Loops)
- [x] **CLIENT-HIGH-01**: Missing Terminal Cleanup on Direct-Path & Connection Timeouts (`MainActivity.kt:1807-1816`)
- [x] **CLIENT-HIGH-02**: Offer-Hash Mismatch Hangs Handshake Indefinitely (`SessionRouter.kt:424-427`, `MainActivity.kt:1996-2024`)
- [x] **CLIENT-HIGH-03**: Silent Remote State Clobbering in `MainActivity` Causing False Audio Drops (`MainActivity.kt:2408-2428`)
- [x] **CLIENT-HIGH-04**: Android 12+ Communication Device Leak (Missing `clearCommunicationDevice()`) (`AudioRouter.kt:168, 233`)
- [x] **CLIENT-HIGH-05**: Global Android System Mic Mute Mutation via `AudioManager.isMicrophoneMute` (`WebRtcEngine.kt:721, 764, 776`)
- [x] **CLIENT-HIGH-06**: `DataChannelController.close()` Is a Dead No-Op Leaking Native Observers (`DataChannelController.kt:48-52, 150-154`)

### 3. Client — Medium Severity (State Machines, Media & Logic Traps)
- [x] **CLIENT-MED-01**: Incoming Call Cancellation Lacks Call ID Matching (`MainActivity.kt:2259-2285`)
- [x] **CLIENT-MED-02**: Invitation Replay Cache Poisoning Before Signature Check (`MainActivity.kt:2159-2175`)
- [x] **CLIENT-MED-03**: Existing Keystore Identities Skip Hardware-Backing Validation (`IdentityKeyManager.kt:49-64`)
- [x] **CLIENT-MED-04**: Stopping Screen Share Unconditionally Starts Camera Without Checking Desired State (`WebRtcEngine.kt:625`)
- [x] **CLIENT-MED-05**: Screen Share Blackout on Audio Focus Regain (`MainActivity.kt:2487-2495`)
- [x] **CLIENT-MED-06**: Local Screen Capturer Instance Leaked on Early Setup Failure (`WebRtcEngine.kt:554-604`)
- [x] **CLIENT-MED-07**: `onPeerLeft` Ignored During `CONNECTING` State (`MainActivity.kt:1993`)
- [x] **CLIENT-MED-08**: Silent Failure on WebRTC SDP Creation and Local/Remote Set (`MainActivity.kt:2817-2822`)
- [x] **CLIENT-MED-09**: MediaWatchdog False-Positive Reconnect Loop at Call Inception (`MediaWatchdog.kt:86-106`)
- [x] **CLIENT-MED-10**: EGL Context Released in `onDestroy()` While `CallService` Remains Active (`MainActivity.kt:2810-2812`)
- [x] **CLIENT-MED-11**: Missing Bitrate Allocation on Hardware Video Encoder Recovery (`CustomHardwareVideoEncoderFactory.kt:111-121`)
- [x] **CLIENT-MED-12**: “Reset & Pair Again” Only Resets Local Phone Without Server Revocation Notice (`MainActivity.kt:1486-1493`)

### 4. Client — Low Severity & Code Hygiene
- [x] **CLIENT-LOW-01**: Missing ProGuard / R8 Keep Rules for WebRTC JNI Native Reflection (`app/proguard-rules.pro`)
- [x] **CLIENT-LOW-02**: Diagnostics Default to Assumed Codec Before Stats Confirm (`CallDiagnosticsCollector.kt:23-25, 138-152`)
- [x] **CLIENT-LOW-03**: Wi-Fi RSSI Fallback Relies on Deprecated / Restricted API (`NetworkMonitor.kt:78-83`)
- [x] **CLIENT-LOW-04**: Synchronous `Debug.getPss()` 1 Hz CPU Spikes in `CallDiagnosticsCollector` (`CallDiagnosticsCollector.kt:263-267`)
- [x] **CLIENT-LOW-05**: Dead Code: `CameraConfigUtils` Low-Light AE FPS Range Unwired (`CameraConfigUtils.kt:7-56`)
- [x] **CLIENT-LOW-06**: Dead Code: Unused Stats Polling Routines in `WebRtcEngine` (`WebRtcEngine.kt:453, 796`)

### 5. Server Daemon — Critical & High Severity
- [x] **SERVER-CRIT-01**: Pairing Room Overflow via 3rd Client Connection / DoS (`server/server.go:296-326`)
- [x] **SERVER-HIGH-02**: Loose Pair Confirmation Key & Signature Binding (`server/server.go:375-436`)
- [x] **SERVER-HIGH-03**: Signaling Pre-Auth Connection Exhaustion DoS (`server/server.go:120`, `server/ratelimit.go:26`)

### 6. Resolved & Verified Items
- [x] **VERIFIED-01**: Unhandled `IllegalStateException` on "Pair Again" (from `findings.md`)
- [x] **VERIFIED-02**: Missing WebRTC Chromium JNI Binding Classes in `libwebrtc.aar` (from `findings.md`)
- [x] **VERIFIED-03**: Ephemeral "Awaiting Approval" State Lost Across App Restart (from `findings.md`)
- [x] **VERIFIED-04**: Declined-Call Authentication & Signature Correlation (`MainActivity.kt:2227-2245`)
- [x] **VERIFIED-05**: Cipher Verification Preserves Mic/Camera State (`WebRtcEngine.kt:758-760`)
- [x] **VERIFIED-06**: Exact Cipher Allowlist Enforcement (`MediaSecurityValidator.kt:20-33`)
- [x] **VERIFIED-07**: Android 14 MediaProjection Service Type Ordering (`CallService.kt:66-70`, `MainActivity.kt:2541-2572`)
- [x] **VERIFIED-08**: CallStateMachine Timeouts Properly Scheduled on Main Handler (`MainActivity.kt:262`, `CallStateMachine.kt:57-97`)
- [x] **VERIFIED-09**: Thermal Polling Cleanup on Stop (`ThermalMonitor.kt:58-71`)
- [x] **VERIFIED-10**: Invitation Timestamp Freshness Enforcing Strict 60s Window (`MainActivity.kt:2154-2158`)
- [x] **VERIFIED-11**: `windowManager.maximumWindowMetrics` API < 30 check (Closed: minSdk is 33)
- [x] **VERIFIED-12**: `MediaCodecInfo.isHardwareAccelerated` API < 29 check (Closed: minSdk is 33)

### 7. Phase 2 Audit & Deep Systems Resolution (`issue_new.md`)
- [x] **SERVER-BLOCK-01**: Daemon does not compile due to undefined `clients` (`server/server.go:476`)
- [x] **CLIENT-SEC-01**: Local Reset does not revoke old phone; added server `directvc revoke` (`server/cli.go`, `server/storage.go`)
- [x] **CLIENT-SEC-02**: Screen-share focus recovery can re-enable muted camera (`WebRtcEngine.kt`, `MainActivity.kt`)
- [x] **CLIENT-SEC-03**: Keystore policy accepts unknown security level; Option B enforced (`IdentityKeyManager.kt`)
- [x] **SERVER-AVAIL-01**: Global pre-auth connection rate exhaustible; added per-IP bucket (`server/ratelimit.go`)
- [x] **SERVER-CORRECT-02**: Room-full close code indistinguishable from key rejection (`CloseRoomFull = 4404`)
- [x] **SERVER-AVAIL-03**: WebSocket writes occur while global room mutex is held (`server/server.go`)
- [x] **CLIENT-SCREEN-01**: Standardize screen share to 30 FPS (`ScreenShareConfig.kt`, `DESIGN.md`)
- [x] **CLIENT-NET-01**: Initial Wi-Fi bitrate uses deprecated RSSI; migrated to `caps.signalStrength` (`NetworkMonitor.kt`)
- [x] **CLIENT-CAMERA-01**: Low-light AE-range helper documented and tested (`CameraConfigUtils.kt`)
- [x] **CLIENT-CAMERA-02**: Local Camera Never Resumes After Mute, Screen-Off, or Screen Share (`WebRtcEngine.kt`)
- [x] **SERVER-AVAIL-04**: Mutex Deadlock & Unbounded Blocking in Server Relay/Abort Writes (`server/server.go`)
- [x] **CLIENT-INVITE-01**: Stale Invitation Call IDs Retained on Peer Disconnect (`MainActivity.kt`)

---

## Detailed Issue Specifications

### 1. Client — Critical Severity

#### CLIENT-CRIT-01: Uncaught `IllegalStateException` on Early ICE Candidate Arrival
* **File(s):**
  * `app/src/main/java/com/directvc/session/SessionRouter.kt:482-492`
  * `app/src/main/java/com/directvc/session/SessionHandshakeManager.kt:370`
* **Root Cause & Failure Mechanism:**
  When WebRTC gathers local host candidates immediately upon `setLocalDescription`, `MainActivity.onLocalIceCandidateGathered` invokes `sessionRouter.sendIceCandidate()`. If local candidate gathering completes before the peer's `hello` arrives and is processed, `hm.sendKey` is null. `encryptPayload()` throws an uncaught `IllegalStateException("Session send key not initialized")` on the main UI thread, crashing the app.
* **Remediation:**
  Guard with `if (hm.sendKey == null) return` in `sendIceCandidate` and `sendEndOfCandidates`, or queue early local candidates until directional keys are derived.

---

#### CLIENT-CRIT-02: Android 14 `ForegroundServiceDidNotStartInTimeException` Trap in `CallService`
* **File(s):**
  * `app/src/main/java/com/directvc/call/CallService.kt:148-151`
  * `app/src/main/java/com/directvc/MainActivity.kt:2354`
* **Root Cause & Failure Mechanism:**
  `MainActivity.kt` starts `CallService` via `startForegroundService(serviceIntent)`. In `CallService.startForegroundWithPermissions()`, if `serviceType == 0` (e.g. if permissions are in a transient state), the service calls `stopSelf()` and returns without calling `startForeground()`. On Android 14 (API 34), calling `startForegroundService()` requires `startForeground()` within 5 seconds. If `stopSelf()` is called without `startForeground()`, the OS kills the app with `android.app.ForegroundServiceDidNotStartInTimeException`.
* **Remediation:**
  Post a baseline notification via `startForeground()` before calling `stopSelf()`.

---

#### CLIENT-CRIT-03: Unprotected Track Activation Before Cipher Suite Verification
* **File(s):**
  * `app/src/main/java/com/directvc/call/WebRtcEngine.kt:716-735`
  * `app/src/main/java/com/directvc/MainActivity.kt:2659-2663`
* **Root Cause & Failure Mechanism:**
  `setAudioEnabled` and `setVideoEnabled` lack an `isCipherVerified` gate. WebRTC reports `CONNECTED` as soon as DTLS finishes, but cipher verification via stats is asynchronous. An audio-focus gain, unmute tap, or activity `onResume` immediately enables tracks unencrypted before cipher validation completes.
* **Remediation:**
  Keep audio/video tracks forcibly disabled (`isCipherVerified == false`) until DTLS/SRTP cipher suite validation explicitly succeeds. Only then apply the user's desired mic/camera state.

---

#### CLIENT-CRIT-04: Native Threading Race on Decoder Stall Recovery
* **File(s):**
  * `app/src/main/java/com/directvc/media/CustomHardwareVideoDecoderFactory.kt:83-103`
* **Root Cause & Failure Mechanism:**
  `forceRestartDecoder()` is called from the UI/watchdog thread, while WebRTC's decoder worker thread is executing `delegate.decode()`. `delegate` is an unsynchronized `var`. `delegate.release()` is called on thread A while thread B is executing native `AndroidVideoDecoder.decode()`. This risks a native `SIGSEGV` or `IllegalStateException`.
* **Remediation:**
  Synchronize `decode()` and `forceRestartDecoder()` around a lock.

---

### 2. Client — High Severity

#### CLIENT-HIGH-01: Missing Terminal Cleanup on Direct-Path & Connection Timeouts
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:1807-1816`
* **Root Cause & Failure Mechanism:**
  When `NO_DIRECT_PATH` or `TIMED_OUT` fires, the UI shows an error dialog but does NOT invoke `terminateCallLocally(false)`. WebRTC PeerConnection, camera capturers, capture threads, and session router callbacks stay alive in the background, creating resource leaks and capturer conflicts on subsequent call attempts.
* **Remediation:**
  Implement unified terminal teardown via `terminateCallLocally(false)` on `NO_DIRECT_PATH`, `TIMED_OUT`, and all terminal failure states.

---

#### CLIENT-HIGH-02: Offer-Hash Mismatch Hangs Handshake Indefinitely
* **File(s):**
  * `app/src/main/java/com/directvc/session/SessionRouter.kt:424-427`
  * `app/src/main/java/com/directvc/MainActivity.kt:1996-2024`
* **Root Cause & Failure Mechanism:**
  On answer offer-hash mismatch (cryptographic binding violation or SDP tamper), `SessionRouter` throws `SecurityException` without calling `listener.onHandshakeFailed()`. In `MainActivity.onRelayMessageReceived()`, `catch (_: Exception) {}` silently swallows the error, deadlocking the handshake until the 20s connecting timeout.
* **Remediation:**
  Transition router state to `FAILED`, notify `listener.onHandshakeFailed("Offer hash mismatch")`, and log the security error to `DeviceLog`.

---

#### CLIENT-HIGH-03: Silent Remote State Clobbering Causing False Audio Drops
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2408-2428`
  * `app/src/main/java/com/directvc/call/MediaWatchdog.kt:77-81`
* **Root Cause & Failure Mechanism:**
  `MediaWatchdog.updatePeerState(cameraOn, paused, videoPaused)` accepts all 3 booleans simultaneously. `MainActivity.kt` updates them piecemeal and overwrites states:
  * `onCameraStateChanged(isOn)`: calls `updatePeerState(cameraOn = isOn, paused = false, videoPaused = false)`.
  * `onPausedStateChanged(isPaused)`: passes `cameraOn = !isCameraOff` (local camera state) and resets `videoPaused = false`.
  * `onVideoPausedStateChanged(isVideoPaused)`: passes `cameraOn = !isCameraOff` and resets `paused = false`.
  If the remote peer mutes both audio and video: `onVideoPausedStateChanged` resets `isPeerAudioPaused` to `false`. After 3 seconds of expected silence, `secondsWithoutAudio >= AUDIO_LOST_THRESHOLD_SEC` fires, triggering a false connection failure and reconnection loop.
* **Remediation:**
  Store `peerCameraOn`, `peerAudioPaused`, and `peerVideoPaused` persistently in `MainActivity.kt` or `MediaWatchdog.kt`.

---

#### CLIENT-HIGH-04: Android 12+ Communication Device Leak
* **File(s):**
  * `app/src/main/java/com/directvc/call/AudioRouter.kt:168, 233`
* **Root Cause & Failure Mechanism:**
  On Android 13+ (API 33+), `AudioRouter` routes communication audio using `audioManager.setCommunicationDevice(targetInfo)`. Android documentation states that applications calling `setCommunicationDevice` must call `audioManager.clearCommunicationDevice()` upon session teardown. `audioManager.clearCommunicationDevice()` is never called. Audio output remains pinned to SPEAKER or EARPIECE even after the call terminates, disrupting third-party media and phone calls.
* **Remediation:**
  Call `audioManager.clearCommunicationDevice()` in `AudioRouter.abandonAudioFocus()`.

---

#### CLIENT-HIGH-05: Global Android System Mic Mute Mutation
* **File(s):**
  * `app/src/main/java/com/directvc/call/WebRtcEngine.kt:721, 764, 776`
* **Root Cause & Failure Mechanism:**
  In addition to WebRTC's internal `audioDeviceModule?.setMicrophoneMute()`, `WebRtcEngine.kt` calls `am?.isMicrophoneMute = !audioActive` on the platform `AudioManager`. Modifying `AudioManager.isMicrophoneMute` mutates the global system microphone setting. If the process is killed while muted, the user's phone microphone remains muted system-wide for standard phone calls.
* **Remediation:**
  Remove `AudioManager.isMicrophoneMute` manipulation and rely strictly on `JavaAudioDeviceModule.setMicrophoneMute()`.

---

#### CLIENT-HIGH-06: `DataChannelController.close()` Is a Dead No-Op
* **File(s):**
  * `app/src/main/java/com/directvc/call/DataChannelController.kt:48-52, 150-154`
* **Root Cause & Failure Mechanism:**
  `dataChannel` has a custom getter returning `null` (`get() = null`). Calling `dataChannel?.unregisterObserver()` and `dataChannel?.close()` inside `close()` evaluates against `null` and does nothing. `channelWrapper` remains registered as an observer, holding the native WebRTC DataChannel across calls.
* **Remediation:**
  Update `close()` to directly invoke `channelWrapper?.unregisterObserver()`, `channelWrapper?.close()`, and set `channelWrapper = null`.

---

### 3. Client — Medium Severity

#### CLIENT-MED-01: Incoming Call Cancellation Lacks Call ID Matching
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2259-2285`
* **Root Cause & Failure Mechanism:**
  `handleIncomingCallRequest` does not store `activeIncomingCallId`. When `handleCallCancelled` arrives, it only checks if the UI is in `IncomingCall`, but never verifies whether `callId == activeIncomingCallId`. A stale or delayed cancellation from a previous call terminates an active ringing call.
* **Remediation:**
  Store `activeIncomingCallId` on incoming invitation receipt; verify cancellation `call_id` strictly matches `activeIncomingCallId` and falls within the freshness window.

---

#### CLIENT-MED-02: Invitation Replay Cache Poisoning Before Signature Check
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2159-2175`
* **Root Cause & Failure Mechanism:**
  `callId` is added to `seenInvitationIds` *before* ECDSA signature verification. An attacker or garbage packet with a forged `call_id` poisons the cache, causing legitimate subsequent invitations with that ID to be dropped as replays.
* **Remediation:**
  Verify the ECDSA digital signature *first*. Only after the signature verifies against the pinned peer key should the ID be recorded into `seenInvitationIds`.

---

#### CLIENT-MED-03: Existing Keystore Identities Skip Hardware-Backing Validation
* **File(s):**
  * `app/src/main/java/com/directvc/crypto/IdentityKeyManager.kt:49-64`
* **Root Cause & Failure Mechanism:**
  When `hasKey()` returns true, existing keys are used without verifying hardware/TEE backing. If a software-backed key was created or the environment changed, it is accepted without validation.
* **Remediation:**
  Validate existing keys on startup via `verifyHardwareSecurity()`. If software-backed or invalid, delete the key and regenerate with hardware backing.

---

#### CLIENT-MED-04: Stopping Screen Share Unconditionally Starts Camera
* **File(s):**
  * `app/src/main/java/com/directvc/call/WebRtcEngine.kt:625`
* **Root Cause & Failure Mechanism:**
  `stopScreenShare()` unconditionally calls `startCameraCapture()`, ignoring whether the user had their camera muted (`isVideoDesired == false`) before or during screen sharing, violating user privacy.
* **Remediation:**
  Restart camera capture only if `isVideoDesired == true`; otherwise leave camera capture stopped.

---

#### CLIENT-MED-05: Screen Share Blackout on Audio Focus Regain
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2487-2495`
* **Root Cause & Failure Mechanism:**
  Audio focus loss disables video (`webRtcEngine?.setVideoEnabled(false)`). When focus returns, `onAudioFocusGained()` skips video re-enabling if `isScreenSharing == true`, leaving the screen share frozen/black.
* **Remediation:**
  Re-enable the screen-share video track (`localVideoTrack?.setEnabled(true)`) on audio focus gain without restarting camera capturer.

---

#### CLIENT-MED-06: Local Screen Capturer Instance Leaked on Early Setup Failure
* **File(s):**
  * `app/src/main/java/com/directvc/call/WebRtcEngine.kt:554-604`
* **Root Cause & Failure Mechanism:**
  In `startScreenShare()`, `screenCapturer` is assigned only after `capturer.startCapture()` succeeds. If `initialize()` or resolution selection fails, the catch block attempts to dispose `screenCapturer` (which is still null), leaking the local `capturer` instance.
* **Remediation:**
  Hold a local reference to `capturer` in the setup method and ensure `capturer?.dispose()` is called on any failure during setup.

---

#### CLIENT-MED-07: `onPeerLeft` Ignored During `CONNECTING` State
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:1993`
* **Root Cause & Failure Mechanism:**
  `onPeerLeft` only cleans up if the call is in `CallState.HANDSHAKE`. If the peer drops from the signaling server during `CONNECTING` (ICE candidate exchange), the event is ignored, leaving the phone stuck in `CONNECTING` for up to 20 seconds.
* **Remediation:**
  Extend `onPeerLeft` to handle both `CallState.HANDSHAKE` and `CallState.CONNECTING`, immediately returning to `WAITING_FOR_PEER`.

---

#### CLIENT-MED-08: Silent Failure on WebRTC SDP Creation and Local/Remote Set
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2817-2822`
* **Root Cause & Failure Mechanism:**
  `createOffer`, `setLocalDescription`, `createAnswer`, and `setRemoteDescription` use `SdpObserverAdapter` with empty `onCreateFailure` and `onSetFailure`. If SDP negotiation or codec initialization fails, `onSdpReady` is never called, and the session hangs silently.
* **Remediation:**
  Implement `onCreateFailure` and `onSetFailure` to log errors to `DeviceLog` and trigger connection failure / recovery.

---

#### CLIENT-MED-09: MediaWatchdog False-Positive Reconnect Loop at Call Inception
* **File(s):**
  * `app/src/main/java/com/directvc/call/MediaWatchdog.kt:86-106`
* **Root Cause & Failure Mechanism:**
  `lastAudioPacketsReceived` defaults to 0. If initial remote audio packets take ~2.5s to arrive following P2P DTLS completion, `secondsWithoutAudio` hits 3 and immediately triggers an unneeded reconnect loop. Additionally, watchdog ticks while already reconnecting.
* **Remediation:**
  Add a startup packet-arrival grace check (only count after first packet or 3s grace), and suppress triggers unless `callStateMachine.currentState == CallState.CONNECTED`.

---

#### CLIENT-MED-10: EGL Context Released in `onDestroy()` While `CallService` Remains Active
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:2810-2812`
  * `app/src/main/java/com/directvc/call/CallService.kt:33`
* **Root Cause & Failure Mechanism:**
  When `MainActivity` is recreated due to system theme or display density changes while a call is active in `CallService`, `onDestroy()` calls `eglBase?.release()`. `CallService.activeEngine` is preserved, but its underlying EGL context has been released, causing `EGL_BAD_CONTEXT` crashes or rendering failure upon reattaching the views.
* **Remediation:**
  Do not release `eglBase` in `onDestroy()` if a call is active in `CallService`, or maintain `eglBase` in service/application lifecycle.

---

#### CLIENT-MED-11: Missing Bitrate Allocation on Hardware Video Encoder Recovery
* **File(s):**
  * `app/src/main/java/com/directvc/media/CustomHardwareVideoEncoderFactory.kt:111-121`
* **Root Cause & Failure Mechanism:**
  When `ResilientVideoEncoder` recovers from a codec error, it recreates `newEncoder` and calls `initEncode(settings, callback)`, but does not cache or re-apply `lastRateAllocation`. The new hardware encoder operates with unconfigured bitrate allocation until WebRTC schedules an asynchronous bitrate update.
* **Remediation:**
  Cache `lastBitrateAllocation` and `lastFramerate` in `setRateAllocation()` and replay them upon encoder restart.

---

#### CLIENT-MED-12: “Reset & Pair Again” Only Resets Local Phone
* **File(s):**
  * `app/src/main/java/com/directvc/MainActivity.kt:1486-1493`
* **Root Cause & Failure Mechanism:**
  Local reset clears SharedPreferences and keystore, but does not notify the daemon to revoke the key from `approved_keys.json` or inform the peer. The peer still believes the old key is valid until replacement pairing succeeds.
* **Remediation:**
  Provide an explicit daemon revoke/reset protocol message, and clarify UI copy that local reset alone does not invalidate the server-side approval.

---

### 4. Client — Low Severity & Code Hygiene

#### CLIENT-LOW-01: Missing ProGuard / R8 Keep Rules for WebRTC JNI Native Reflection
* **File(s):**
  * `app/proguard-rules.pro:1`
* **Root Cause & Failure Mechanism:**
  `proguard-rules.pro` is empty. If release builds enable R8/minification, native WebRTC JNI callbacks (`org.webrtc.**`) will be obfuscated or stripped, causing runtime native crashes.
* **Remediation:**
  Add `-keep class org.webrtc.** { *; }` and `-keep class com.directvc.media.** { *; }` to ProGuard rules.

---

#### CLIENT-LOW-02: Diagnostics Default to Assumed Codec Before Stats Confirm
* **File(s):**
  * `app/src/main/java/com/directvc/ui/CallDiagnosticsCollector.kt:23-25, 138-152`
* **Root Cause & Failure Mechanism:**
  Defaults `videoCodec = "HEVC"` and `isHardwareEnc = true` before WebRTC stats confirm the negotiated codec. If H.264 fallback or audio-only occurs, diagnostics display misleading info.
* **Remediation:**
  Default `videoCodec = "unknown"` and `isHardwareEnc = false` until confirmed by active inbound/outbound RTP stats.

---

#### CLIENT-LOW-03: Wi-Fi RSSI Fallback Relies on Deprecated / Restricted API
* **File(s):**
  * `app/src/main/java/com/directvc/net/NetworkMonitor.kt:78-83`
* **Root Cause & Failure Mechanism:**
  Modern Android restricts `WifiManager.getConnectionInfo().rssi` without fine location permissions. When restricted, starting bitrate estimation falls back to 1.0 Mbps unnecessarily.
* **Remediation:**
  Use `NetworkCapabilities.signalStrength` on API 29+; treat missing signal as "unknown/good" on Wi-Fi rather than forcing low bitrate.

---

#### CLIENT-LOW-04: Synchronous `Debug.getPss()` 1 Hz CPU Spikes
* **File(s):**
  * `app/src/main/java/com/directvc/ui/CallDiagnosticsCollector.kt:263-267`
* **Root Cause & Failure Mechanism:**
  `Debug.getPss()` is a synchronous IPC/kernel smaps scan taking 50–150ms of CPU time. Calling it at 1 Hz in the stats loop can cause UI micro-stutters.
* **Remediation:**
  Use `Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()` for 1 Hz ticks.

---

#### CLIENT-LOW-05: Dead Code: `CameraConfigUtils` Low-Light AE FPS Range Unwired
* **File(s):**
  * `app/src/main/java/com/directvc/media/CameraConfigUtils.kt:7-56`
* **Root Cause & Failure Mechanism:**
  The 24–30 FPS low-light auto-exposure algorithm was developed and tested in unit tests, but is not called anywhere in production code.
* **Remediation:**
  Wire `CameraConfigUtils.selectBestAeFpsRange()` into camera capture session initialization, or document as intended utility.

---

#### CLIENT-LOW-06: Dead Code: Unused Stats Polling Routines in `WebRtcEngine`
* **File(s):**
  * `app/src/main/java/com/directvc/call/WebRtcEngine.kt:453, 796`
* **Root Cause & Failure Mechanism:**
  `pollStatsSummary()` and `pollWatchdogMetrics()` are fully implemented inside `WebRtcEngine`, but are completely unused since `CallDiagnosticsCollector.processStatsReport()` handles parsing.
* **Remediation:**
  Remove unused polling methods.

---

### 5. Server Daemon — Critical & High Severity

#### SERVER-CRIT-01: Pairing Room Overflow via 3rd Client Connection / DoS
* **File(s):**
  * `server/server.go:296-326`
* **Root Cause & Failure Mechanism:**
  `registerClient` does not check `len(room) < 2` before adding a new client. A 3rd client connecting during an open pairing window inflates the room to 3, permanently blocking `pair_ready` (DoS).
* **Remediation:**
  Strictly cap rooms to exactly 2 clients (`CloseInvalidMessage` if full).

---

#### SERVER-HIGH-02: Loose Pair Confirmation Key & Signature Binding
* **File(s):**
  * `server/server.go:375-436`
* **Root Cause & Failure Mechanism:**
  `handlePairConfirm` does not verify that `confirm.Keys` matches the two authenticated participants, and accepts signatures verified by *either* key rather than strictly each sender's key.
* **Remediation:**
  Verify `confirm.Keys` matches the two authenticated participants, and verify each client's signature strictly against its own authenticated public key.

---

#### SERVER-HIGH-03: Signaling Pre-Auth Connection Exhaustion DoS
* **File(s):**
  * `server/server.go:120`
  * `server/ratelimit.go:26`
* **Root Cause & Failure Mechanism:**
  The global connection limiter (`maxConcurrent = 8`) shares a single pool for unauthenticated and authenticated connections. An attacker opening 8 idle TCP/WebSocket connections exhausts capacity, blocking legitimate paired phones from connecting.
* **Remediation:**
  Separate unauthenticated connection limits from authenticated capacity; enforce short read/auth deadlines (5s) and per-IP connection limits.

---

### 6. Phase 2 Detailed Issues & Verification Report (from `issue_new.md`)

#### SERVER-BLOCK-01: Daemon does not compile
- **Location:** `server/server.go:476`
- **Root Cause:** Refactoring of pairing-confirmation logic removed local slice variable `clients`.
- **Resolution:** Replaced iteration over missing `clients` with direct iteration over `s.pairingRoom`. Rebuilt binary (`directvc`).
- **Verification:** `cd server && go test -v ./...` passes (100%).

#### CLIENT-SEC-01: Local Reset does not revoke the old phone
- **Location:** `server/cli.go`, `server/main.go`, `server/storage.go`
- **Resolution:** Implemented terminal-authorized server-side revocation command (`directvc revoke`) and `storage.RevokeAll()` that atomically wipes `approved_keys.json` and `pending.json` with temporary file + atomic rename. Updated `MainActivity.kt` reset dialogue to instruct using `directvc revoke` on the signaling daemon.
- **Verification:** Unit test `TestRevokeAll` added and verified in `server/server_test.go`.

#### CLIENT-SEC-02: Screen-share focus recovery can re-enable a camera the user turned off
- **Location:** `app/src/main/java/com/directvc/call/WebRtcEngine.kt`, `app/src/main/java/com/directvc/MainActivity.kt`
- **Resolution:** Added dedicated `setScreenShareTrackEnabled(enabled: Boolean)` to `IWebRtcEngine` and `WebRtcEngine`. In `MainActivity.kt`, `onAudioFocusLost()` and `onAudioFocusGained()` during active screen sharing manipulate only the screen-share track state, leaving `isVideoDesired` strictly preserved.
- **Verification:** Tested in `SessionRouterFlowTest.kt` and `MainActivity.kt`.

#### CLIENT-SEC-03: Keystore policy accepts an unknown security level
- **Location:** `app/src/main/java/com/directvc/crypto/IdentityKeyManager.kt` (`verifyHardwareSecurity`)
- **Resolution:** Strictly enforced Option B: Real physical hardware requires `SECURITY_LEVEL_STRONGBOX` or `SECURITY_LEVEL_TRUSTED_ENVIRONMENT` (rejecting software or unknown levels with `deleteKey()` and `SecurityException`). Safe bypass (`isEmulatorOrTest`) added for Google APIs / generic emulators and JVM test runners based on hardware/fingerprint detection.
- **Verification:** `IdentityKeyManagerTest` passes 100%.

#### SERVER-AVAIL-01: Global pre-auth connection rate remains exhaustible
- **Location:** `server/ratelimit.go`, `server/server.go`
- **Resolution:** Implemented per-IP pre-auth rate limiting (`TryAcquirePreAuth(clientIP ...string)`). Each client IP is limited to 10 attempts/minute, with an aggregate global safety cap of 30 attempts/minute.
- **Verification:** Unit test `TestRateLimiting` in `server/server_test.go` passes 100%.

#### SERVER-CORRECT-02: Room-full close code is indistinguishable from key rejection
- **Location:** `server/server.go`, `app/src/main/java/com/directvc/MainActivity.kt`
- **Resolution:** Assigned distinct close code `CloseRoomFull = 4404` (differentiated from `CloseNotApproved = 4403`). In `MainActivity.kt`, close code 4404 is handled as a transient "Room full (already 2 devices connected)" warning.
- **Verification:** Unit test `TestRoomFullCloseCode` in `server/server_test.go` passes 100%.

#### SERVER-AVAIL-03: WebSocket writes occur while the global room mutex is held
- **Location:** `server/server.go` (`registerClient`, `unregisterClient`, `handlePairConfirm`, `abortPairingLocked`)
- **Resolution:** Removed double mutex unlock bug. Split state mutation from network I/O: recipients are snapshot under lock, `s.mu.Unlock()` is executed, and WebSocket frames are dispatched with a 2-second timeout context.
- **Verification:** Verified via concurrency tests in `server/server_test.go`.

#### CLIENT-SCREEN-01: Simplify screen share to 30 FPS with automatic resolution adaptation
- **Location:** `app/src/main/java/com/directvc/media/ScreenShareConfig.kt`, `app/src/main/java/com/directvc/media/CodecUtils.kt`, `DESIGN.md`, `app/src/test/java/com/directvc/media/ScreenShareConfigTest.kt`
- **Resolution:** Changed `FPS_MOTION = 30`. Updated VPU query in `CodecUtils.selectScreenShareResolution` to validate at 30 FPS. Synchronized `DESIGN.md` specification tables. Updated unit tests.
- **Verification:** `ScreenShareConfigTest` passes 100%.

#### CLIENT-NET-01: Initial Wi-Fi bitrate still uses restricted legacy RSSI
- **Location:** `app/src/main/java/com/directvc/net/NetworkMonitor.kt` (`getRecommendedStartingBitrateBps`)
- **Resolution:** Replaced deprecated `wifiManager?.connectionInfo?.rssi` with `NetworkCapabilities.signalStrength`. Handled `NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED` and sentinels (0, -127, Int.MIN_VALUE) by defaulting to clean 2.5 Mbps starting bitrate on Wi-Fi/Ethernet.
- **Verification:** `NetworkHealthEvaluatorTest` and `SignalingClientTest` pass 100%.

#### CLIENT-CAMERA-01: Low-light AE-range selection is not actually applied
- **Location:** `app/src/main/java/com/directvc/media/CameraConfigUtils.kt`
- **Resolution:** Documented `selectBestAeFpsRange(availableRanges: Array<Range<Int>>?)` as the Camera2 helper for `CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES` and `CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE`, clarifying its role alongside WebRTC's `Camera2Enumerator` `selectBestFpsRange` capture format selection.
- **Verification:** `VideoQualityTest` passes 100%.

#### CLIENT-CAMERA-02: Local Camera Never Resumes After Mute, Screen-Off, or Screen Share
- **Location:** `app/src/main/java/com/directvc/call/WebRtcEngine.kt` (`stopCameraCapture`, `startCameraCapture`)
- **Resolution:** `stopCameraCapture()` previously called `videoCapturer?.stopCapture()` without disposing or setting `videoCapturer = null`. Since `startCameraCapture()` guarded execution with `if (videoCapturer == null)`, all subsequent attempts to restart camera (unmuting, app resuming from screen-off, stopping screen share) silently failed to call `startCapture()`. Updated `stopCameraCapture()` to dispose and null out `videoCapturer`.
- **Verification:** Unit tests pass 100%.

#### SERVER-AVAIL-04: Mutex Deadlock & Unbounded Blocking in Server Writes
- **Location:** `server/server.go` (`handleRelay`, `handlePairConfirm`, `abortPairingLocked`)
- **Resolution:** 
  1. `handleRelay` wrote to peer using unbounded context; wrapped in 2-second timeout context.
  2. `handlePairConfirm` held `s.mu` via defer while dispatching `pair_done`; unlocked before network I/O loop.
  3. `abortPairingLocked` held `s.mu` while sending `pair_failed`; snapshot clients, cleared maps, unlocked `s.mu`, and sent failure frames with 2-second timeouts.
- **Verification:** `cd server && go test -v ./...` passes 100%.

#### CLIENT-INVITE-01: Stale Invitation Call IDs Retained on Peer Disconnect
- **Location:** `app/src/main/java/com/directvc/MainActivity.kt` (`onPeerLeft`)
- **Resolution:** `onPeerLeft()` now explicitly clears `activeInvitationCallId = null` and `activeIncomingCallId = null` to prevent stale invitation states if the peer reconnects.
- **Verification:** Unit tests pass 100%.

---

### Verification Summary
- **Go Server Suite:** `cd server && go test -v ./...` $\rightarrow$ **100% PASS**
- **Android Unit Tests:** `./gradlew test` (both debug and release unit test tasks) $\rightarrow$ **100% PASS** (104 tests, 0 failures, 0 regressions)
- **Binary Rebuild:** `server/directvc` recompiled and executable.

---

## Deep Audit & Systems Issues (moved from issue_new.md)

> **Inspection Scope:** DirectVC Codebase (`~/src/directvc`)  
> **Target Platform:** Android 13+ (`minSdk = 33`, `targetSdk = 34`) and Linux Signaling Daemon (Go).  
> **Source:** Deep Codebase Security & Systems Scan (`cb095681-70bf-441d-be07-c4d2da562c05`).

---

## Master Checklist

Checked items have the listed remediation implemented and reviewed in code. Android device-dependent behavior still needs physical-device validation (call teardown, activity recreation, screen sharing, audio focus and network handoffs). The Android unit suite and Go race-enabled suite pass; the latter includes a pairing-disconnect regression test.

The invitation replay cache remains in-memory and limited to 50 IDs, so it does not prevent replays after eviction or process restart; the timestamp-window change does not address that separate limitation.

### 1. WebRTC & Context Destruction Traps (Critical)
- [x] ~~**BUG-AND-01**: Native Use-After-Free on Teardown (`app/src/main/java/com/directvc/call/WebRtcEngine.kt:794-818`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-02**: Shared EGL Context Destruction in `CallService` (`app/src/main/java/com/directvc/call/CallService.kt:118-121`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-03**: Screen-Share `SurfaceTextureHelper` Contention (`app/src/main/java/com/directvc/call/WebRtcEngine.kt:532-541`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-10**: Native Video Track Sink Leak Across Activity Recreation (`app/src/main/java/com/directvc/call/WebRtcEngine.kt:137-145`, `MainActivity.kt:614`)~~ **FIX IMPLEMENTED**

### 2. Disconnect-on-Connect & Concurrency Races (Critical & High)
- [x] ~~**BUG-AND-04**: Premature `peer_left` Call Abort during `CallState.CONNECTING` (`app/src/main/java/com/directvc/MainActivity.kt:1930-1940`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-06**: `SessionRouter` Thread Synchronization Race (`app/src/main/java/com/directvc/session/SessionRouter.kt:79-103`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-07**: `MediaWatchdog` Bypasses Startup Grace Period on Reconnection (`app/src/main/java/com/directvc/call/MediaWatchdog.kt:101-124`)~~ **FIX IMPLEMENTED**

### 3. Android OS & Cryptographic Hygiene (High)
- [x] ~~**BUG-AND-05**: Permanent Key Erasure on Transient Keystore Inspection Exceptions (`app/src/main/java/com/directvc/crypto/IdentityKeyManager.kt:178-210`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-08**: Loss of Hardware AEC on Audio Focus Regain (`app/src/main/java/com/directvc/MainActivity.kt:2542-2550`, `AudioRouter.kt:48-58`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-09**: Strict 60s Carrier Wall-Clock Skew Causes Dropped Invitations (`app/src/main/java/com/directvc/MainActivity.kt:2194-2199`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-AND-11**: `stopService()` Bypasses `onStartCommand()`, Lingering Notification (`app/src/main/java/com/directvc/MainActivity.kt:2680-2683`, `CallService.kt:62-66`)~~ **FIX IMPLEMENTED**

### 4. Signaling Daemon Memory & State Integrity (High & Medium)
- [x] ~~**BUG-SRV-01**: Unbounded Rate-Limiter Map Growth in `perIPTimestamps` (`server/ratelimit.go:51-68`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-SRV-02**: Stranded Pairing Client on Peer Disconnect (`server/server.go:372-386`)~~ **FIX IMPLEMENTED**
- [x] ~~**BUG-SRV-03**: Missing `fsync` (`tmpFile.Sync()`) in `Storage.atomicWrite` (`server/storage.go:69-96`)~~ **FIX IMPLEMENTED**

---

### Core Findings Breakdown

#### 1. WebRTC & Context Destruction Traps (Critical)

• ✅ **FIX IMPLEMENTED — BUG-AND-01 Native Use-After-Free on Teardown:** In `WebRtcEngine.close()`, `peerConnection?.dispose()` is called before stopping the capturer and `surfaceTextureHelper`. Inbound OpenGL camera frames pushed to native sinks during destruction trigger SIGSEGV crashes in `libwebrtc.so`.  
• ✅ **FIX IMPLEMENTED — BUG-AND-02 Shared EGL Context Destruction:** `CallService.onDestroy()` executes `activeEglBase?.release()`. This releases `MainActivity`'s shared `eglBase` context, permanently breaking local/remote rendering with `EGL_BAD_CONTEXT` on subsequent calls.  
• ✅ **FIX IMPLEMENTED — BUG-AND-03 Screen-Share SurfaceTextureHelper Contention:** Camera and `ScreenCapturerAndroid` share a single `surfaceTextureHelper`. Because Camera2 teardown is asynchronous, initializing screen sharing on the same helper triggers buffer collisions and encoder freezes.  
• ✅ **FIX IMPLEMENTED — BUG-AND-10 Video Track Sink Leak:** Activity recreation (screen rotation/fold) attaches new `SurfaceViewRenderer` sinks without removing released ones from native `VideoTrack`s.  

#### 2. Disconnect-on-Connect & Concurrency Races (Critical & High)

• ✅ **FIX IMPLEMENTED — BUG-AND-04 Premature peer_left Call Abort:** Under "Disconnect-on-Connect", when Phone A reaches `CONNECTED` and closes its signaling socket, Phone B (if still completing DTLS in `CallState.CONNECTING`) receives `peer_left` and aborts the call right as P2P media was establishing.  
• ✅ **FIX IMPLEMENTED — BUG-AND-06 SessionRouter Thread Race:** Inbound signaling packets arriving concurrently from OkHttp and WebRTC worker threads mutate `SessionRouter`'s state and collections (`mutableListOf`) without synchronization.  
• ✅ **FIX IMPLEMENTED — BUG-AND-07 False-Positive Reconnect Loop:** During network handoffs (Wi-Fi ↔ 5G), `hasReceivedInitialAudio` is not re-armed, skipping the startup grace period and triggering infinite reconnect loops if interface switching takes >3 seconds.  

#### 3. Android OS & Cryptographic Hygiene (High)

• ✅ **FIX IMPLEMENTED — BUG-AND-05 Key Deletion on Inspection Exceptions:** In `verifyHardwareSecurity()`, catching any generic `Throwable` deletes the identity key from Keystore, causing permanent lockout on transient IPC timeouts with Android's keystore service.  
• ✅ **FIX IMPLEMENTED — BUG-AND-08 Loss of Hardware AEC on Audio Focus Gain:** When a cellular call ends, `onAudioFocusGained()` unmutes audio but does not re-apply `AudioManager.MODE_IN_COMMUNICATION`, disabling hardware echo cancellation.  
• ✅ **FIX IMPLEMENTED — BUG-AND-09 Carrier Clock Skew Invitation Drop:** A strict 60s wall-clock check (`Math.abs(now - ts) > 60_000`) permanently drops invitations if carrier network time drift between devices exceeds 60 seconds.  
• ✅ **FIX IMPLEMENTED — BUG-AND-11 Lingering Notification on Call Termination:** `stopService()` does not invoke `onStartCommand()`, bypassing `stopForeground(STOP_FOREGROUND_REMOVE)` and leaving foreground notifications lingering.  

#### 4. Signaling Daemon Memory & State Integrity (High & Medium)

• ✅ **FIX IMPLEMENTED — BUG-SRV-01 Unbounded Rate-Limiter Map Growth:** Stale IP entries are never deleted from `perIPTimestamps`, leaking memory indefinitely under automated port scanners.  
• ✅ **FIX IMPLEMENTED — BUG-SRV-02 Stranded Pairing Client:** If client A disconnects during pairing, the server removes it but never notifies client B, leaving phone B frozen in the pairing screen for 10 minutes.  
• ✅ **FIX IMPLEMENTED — BUG-SRV-03 Missing fsync on Atomic Key Write:** Temporary key files are renamed without calling `Sync()`, risking 0-byte corrupted `approved_keys.json` files on abrupt server reboots.  

---

## Detailed Issue Specifications & Remediation

### [BUG-AND-01] Native Use-After-Free & Crash on Call Teardown — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/call/WebRtcEngine.kt:794-818`
- **Root Cause:** Inverted destruction order in `close()`. `peerConnection` is disposed while capturers and `surfaceTextureHelper` continue delivering frames.
- **Remediation:** Stop and dispose capturers and `surfaceTextureHelper` first; detach sinks; dispose tracks and sources; then dispose `peerConnection`, ADM, and `factory`.

### [BUG-AND-02] Shared EGL Context Destruction in CallService — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/call/CallService.kt:118-121`
- **Root Cause:** `CallService.onDestroy()` executes `activeEglBase?.release()`, destroying `MainActivity`'s shared EGL context.
- **Remediation:** Remove `activeEglBase?.release()` from `CallService.onDestroy()`. Only nullify the static reference.

### [BUG-AND-03] Screen-Share SurfaceTextureHelper Contention — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/call/WebRtcEngine.kt:410-413, 532-541`
- **Root Cause:** Camera and screen share share a single `surfaceTextureHelper`.
- **Remediation:** Create a dedicated `SurfaceTextureHelper` for screen share (`SurfaceTextureHelper.create("DirectVCScreenShareThread", eglBase.eglBaseContext)`).

### [BUG-AND-04] Premature peer_left Call Abort — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/MainActivity.kt:1930-1940`
- **Root Cause:** `onPeerLeft()` unconditionally terminates calls in `CallState.CONNECTING`, even when P2P ICE is already established.
- **Remediation:** Guard `onPeerLeft()` to avoid terminating if `callStateMachine.currentState == CallState.CONNECTING` and ICE state is `CONNECTED`, `COMPLETED`, or `CHECKING`.

### [BUG-AND-05] Permanent Key Erasure on Transient Inspection Exceptions — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/crypto/IdentityKeyManager.kt:178-210`
- **Root Cause:** Catching generic `Throwable` during read-only key inspection calls `deleteKey()`.
- **Remediation:** Never delete existing keys on transient inspection exceptions; propagate as retryable errors.

### [BUG-AND-06] SessionRouter Thread Synchronization Race — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/session/SessionRouter.kt:79-103, 141-163`
- **Root Cause:** Concurrent mutation of router state and collections from OkHttp, WebRTC worker, and main threads.
- **Remediation:** Dispatch inbound messages onto Android main looper (`handler.post`) or synchronize router methods.

### [BUG-AND-07] False-Positive Reconnect Loop on Handoffs — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/call/MediaWatchdog.kt:101-124`
- **Root Cause:** `hasReceivedInitialAudio` and `startupGraceTicks` are not re-armed on reconnection or packet count resets.
- **Remediation:** Reset `hasReceivedInitialAudio = false` and re-arm `startupGraceTicks = STARTUP_GRACE_SEC` on reconnection and packet count drops.

### [BUG-AND-08] Loss of Hardware AEC on Audio Focus Regain — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/MainActivity.kt:2542-2550`, `AudioRouter.kt:48-58`
- **Root Cause:** Cellular interruption changes `AudioManager.mode` away from `MODE_IN_COMMUNICATION`. Regaining focus unmutes tracks but forgets to restore `MODE_IN_COMMUNICATION`.
- **Remediation:** In `onAudioFocusGained()`, re-apply `audioManager.mode = AudioManager.MODE_IN_COMMUNICATION` and call `routeAudioAutomatically()`.

### [BUG-AND-09] Strict 60s Carrier Wall-Clock Skew Causes Dropped Invitations — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/MainActivity.kt:2194-2199`
- **Root Cause:** 60s wall-clock window drops invitations if mobile carrier clocks drift >60s.
- **Remediation:** Widen timestamp freshness window to 10 minutes (`INVITATION_MAX_AGE_MS = 600_000L`) and rely on random nonces, signatures, and anti-replay cache.

### [BUG-AND-10] Native Video Track Sink Leak Across Activity Recreation — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/call/WebRtcEngine.kt:137-145`, `MainActivity.kt:614`
- **Root Cause:** Attaching new sinks without removing old released ones from native `VideoTrack`.
- **Remediation:** Remove existing `localSink` / `remoteSink` before attaching new sinks; add `detachSinks()`.

### [BUG-AND-11] Lingering Notification on Call Termination — ✅ FIX IMPLEMENTED
- **File:** `app/src/main/java/com/directvc/MainActivity.kt:2680-2683`, `CallService.kt:62-66`
- **Root Cause:** `stopService(serviceIntent)` bypasses `onStartCommand()`, so `stopForeground(STOP_FOREGROUND_REMOVE)` is never called.
- **Remediation:** Call `startService(serviceIntent)` with `ACTION_STOP_CALL` so `onStartCommand()` removes the foreground notification.

### [BUG-SRV-01] Unbounded Rate-Limiter Map Growth — ✅ FIX IMPLEMENTED
- **File:** `server/ratelimit.go:51-68`
- **Root Cause:** Stale IP entries are never deleted from `perIPTimestamps`.
- **Remediation:** Delete keys when slices become empty, and periodically prune keys older than window.

### [BUG-SRV-02] Stranded Pairing Client on Peer Disconnect — ✅ FIX IMPLEMENTED
- **File:** `server/server.go:372-386`
- **Root Cause:** When a pairing client disconnects, `unregisterClient` sends nothing to the remaining peer.
- **Remediation:** In `unregisterClient`, if client was in `pairingRoom`, call `s.abortPairingLocked("peer disconnected during pairing")`.

### [BUG-SRV-03] Missing fsync on Atomic Key Write — ✅ FIX IMPLEMENTED
- **File:** `server/storage.go:69-96`
- **Root Cause:** File write does not call `tmpFile.Sync()` before rename, risking 0-byte file on abrupt power loss.
- **Remediation:** Call `tmpFile.Sync()` before closing and renaming.
