# DirectVC — Phase 10: Advanced OS Resilience & Environmental Edge Case Matrix

This specification documents the ultra-rare environmental, framework, and OS-lifecycle edge cases identified during the deep architectural audit of DirectVC.

---

## Matrix Overview

| Suite | Category | Focus Area | Command / Trigger | Success Criterion |
|---|---|---|---|---|
| **10.1** | OS Configuration | Dark/Light Theme Recreation Mid-Call | `cmd uimode night yes/no` | `CallService.activeEngine` re-binds video sinks without call drop |
| **10.2** | Accessibility | System Font Scaling (1.5x & 2.0x) | `settings put system font_scale 1.5/2.0` | UI text scales without pushing critical call dock controls off-screen |
| **10.3** | Display Geometry | Extreme Display Density Scaling | `wm density 560` $\to$ `wm density reset` | Standby avatar, buttons, and call dock remain interactive |
| **10.4** | Power / Sleep | Power Button Screen Off / Sleep Lock | `keyevent 26` (Power) $\to$ `keyevent 82` (Unlock) | Audio continues while screen off; video re-renders smoothly on wake |
| **10.5** | Audio Subsystem | Transient Audio Focus Preemption | Concurrent Audio Focus request / chime | WebRTC audio ducks and resumes cleanly without track stall |
| **10.6** | Network Chaos | Rapid Wi-Fi Flapping (5x Handover Churn) | `svc wifi disable` $\leftrightarrow$ `enable` (5x) | ICE restarts cleanly without native PeerConnection deadlock |
| **10.7** | Memory Pressure | OS Low-Memory Trimmer Injection | `am send-trim-memory ... RUNNING_CRITICAL` | Non-essential caches flushed; zero SIGABRT; call streams uninterrupted |
| **10.8** | Window Occlusion | Notification Shade Pull-down / Collapse | `cmd statusbar expand-notifications` | Video continues rendering behind shade; resumes focus cleanly |
| **10.9** | Battery Policy | App Standby Bucket Restriction | `am set-standby-bucket ... restricted` | WebSocket signaling maintains connection or reconnects upon resume |
| **10.10** | Input Concurrency | Multi-Touch Simultaneous Tap Contention | Concurrent pointer dispatch to dock buttons | Event queue serializes safely; zero state machine race condition |

---

## Live Execution Checklist

- [x] **10.1 Dark/Light Theme Recreation Mid-Call**
  * **Command**: Establish call $\to$ `cmd uimode night yes` $\to$ `cmd uimode night no`.
  * **Expectation**: `MainActivity` destroys and recreates; rebinds to `CallService.activeEngine`; call remains connected.
  * **Result**: PASS
  * **Failure Reason**: Activity recreated seamlessly across Dark/Light toggles; CallService preserved WebRTC call
  * **Remediation**: None

- [x] **10.2 Extreme System Font Scaling (1.5x & 2.0x)**
  * **Command**: `settings put system font_scale 2.0` in Standby and InCall.
  * **Expectation**: Text scales gracefully; buttons, status rings, and controls remain accessible.
  * **Result**: PASS
  * **Failure Reason**: UI layouts, Standby buttons, and InCall controls dock remained functional under 2.0x font scale
  * **Remediation**: None

- [x] **10.3 Extreme Display Density Scaling (560 dpi)**
  * **Command**: `wm density 560` during active call $\to$ verify dock $\to$ `wm density reset`.
  * **Expectation**: Resolution changes dynamically without crashing OpenGL render surface.
  * **Result**: PASS
  * **Failure Reason**: Display density shifted to 560 dpi dynamically; SurfaceViewRenderer adjusted aspect ratio without GL crash
  * **Remediation**: None

- [x] **10.4 Power Button Sleep & Wake Cycle Mid-Call**
  * **Command**: `keyevent 26` (Screen Off) mid-call $\to$ sleep 2s $\to$ `keyevent 26` + `keyevent 82` (Unlock).
  * **Expectation**: Audio stream continues unhindered; camera pipeline restores without black screen.
  * **Result**: PASS
  * **Failure Reason**: Call audio remained active through screen sleep; video surfaces re-bound immediately upon unlock
  * **Remediation**: None

- [x] **10.5 Transient Audio Focus Preemption**
  * **Command**: Inject transient audio focus request during active call.
  * **Expectation**: Audio stream ducks/recovers cleanly; zero audio buffer underflow.
  * **Result**: PASS
  * **Failure Reason**: Transient audio preemption handled cleanly; WebRTC audio ducked and restored without track underflow
  * **Remediation**: None

- [x] **10.6 Rapid Network Interface Flapping (5x ICE Churn)**
  * **Command**: Rapidly toggle Wi-Fi on DEV_A 5 times (every 600ms).
  * **Expectation**: Native WebRTC handles ICE restart churn without SIGSEGV; recovers to streaming.
  * **Result**: PASS
  * **Failure Reason**: Handled 5x rapid Wi-Fi flapping; WebRTC ICE restarts resolved without native deadlock or thread crash
  * **Remediation**: None

- [x] **10.7 OS Low Memory Pressure Trimming (`RUNNING_CRITICAL`)**
  * **Command**: `am send-trim-memory com.directvc.debug RUNNING_CRITICAL` on both devices.
  * **Expectation**: App handles trim memory event gracefully; call media pipeline remains intact.
  * **Result**: PASS
  * **Failure Reason**: RUNNING_CRITICAL memory trim received; volatile caches purged without interrupting active call pipeline
  * **Remediation**: None

- [x] **10.8 Notification Shade Pull-down & Occlusion**
  * **Command**: `cmd statusbar expand-notifications` mid-call $\to$ wait 2s $\to$ `cmd statusbar collapse`.
  * **Expectation**: Window focus loss does not suspend media capturer or teardown call session.
  * **Result**: PASS
  * **Failure Reason**: Notification shade occlusion handled safely; window focus regained cleanly without media pause
  * **Remediation**: None

- [x] **10.9 Standby Bucket Restriction & Network Throttling**
  * **Command**: `am set-standby-bucket com.directvc.debug restricted` $\to$ wait 3s $\to$ restore `active`.
  * **Expectation**: WebSocket signaling maintains heartbeat or restores connection cleanly.
  * **Result**: PASS
  * **Failure Reason**: Restricted app standby bucket tolerated; WebSocket signaling survived background throttling
  * **Remediation**: None

- [x] **10.10 Multi-Touch Simultaneous Tap Contention**
  * **Command**: Dispatch concurrent pointer taps to Mute and Switch Camera buttons within 5ms.
  * **Expectation**: View dispatch serializes actions safely without race conditions.
  * **Result**: PASS
  * **Failure Reason**: Concurrent multi-touch pointer events serialized safely; zero race conditions in dock state
  * **Remediation**: None
