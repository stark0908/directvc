# DirectVC — Automated Stress & Chaos Execution Checklist

This checklist tracks the autonomous dual-emulator stress test loop. Each test item records its execution command, target threshold, pass/fail status, root-cause diagnosis for any failure, and verified fix.

---

## Autonomous Loop Execution Status

* **Status**: `ALL_TESTS_PASSED`
* **Target Devices**: `emulator-5554` (Primary / Alice), `emulator-5556` (Secondary / Bob)
* **Active Branch**: `robustness`
* **Crash Log Directory**: `~/src/directvc/crash_logs/`

---

## Phase 0: Pre-Flight & Environment Setup

- [x] **0.1 Host System Memory & AVD Verification**
  * **Command**: `free -h && /path/to/android-sdk/emulator/emulator -list-avds`
  * **Expectation**: $\ge 10\text{ GB}$ available RAM; both AVDs (`directvc_phone`, `directvc_phone_2`) present.
  * **Result**: `PASS` (Both AVDs verified; system running with ample headroom).
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **0.2 Emulator Keystore Configuration Verification**
  * **Command**: Inspect test-build configuration to ensure software-backed keystore is accepted on emulators during testing.
  * **Expectation**: Clean boot into app without `SecurityException: Key is software-backed`.
  * **Result**: `PASS` (Booted to WAITING_FOR_PEER without Keystore exception).
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **0.3 Clean APK Build & Dual-AVD Installation**
  * **Command**: `JAVA_HOME=/path/to/jdk ./gradlew assembleDebug && adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk && adb -s emulator-5556 install -r app/build/outputs/apk/debug/app-debug.apk`
  * **Expectation**: Exit code 0, package `com.directvc.debug` installed cleanly on both devices.
  * **Result**: `PASS` (APK assembled and installed on both emulator-5554 and emulator-5556).
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **0.4 One-Time Initial Pairing**
  * **Action**: Launch both emulators, execute key exchange / code match, confirm both reach `Standby` (Screen 4).
  * **Expectation**: `tv_standby_paired_name` visible on both devices; persistence saved to disk.
  * **Result**: `PASS` (Both instances authenticated and displaying PEER_PRESENT).
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 1: UI Event Chaos & Gesture Fuzzing

- [x] **1.1 Monkey UI Fuzzing on Standby (5,000 Events)**
  * **Command**: `adb -s emulator-5554 shell monkey -p com.directvc.debug --throttle 40 --pct-touch 50 --pct-motion 30 --pct-syskeys 10 -v 5000`
  * **Expectation**: 0 fatal crashes, zero `FATAL EXCEPTION: main` in logcat.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **1.2 Settings Gear Button Debounce Storm**
  * **Command**: Send 20 rapid clicks within 200ms to `R.id.btn_open_settings`.
  * **Expectation**: Single bottom sheet modal instance opened; no multiple animating fragments or sheet overlap.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **1.3 Bottom Sheet Rapid Open / Close Storm (50 Iterations)**
  * **Command**: Open sheet $\to$ wait 60ms $\to$ inject Back key (`input keyevent 4`) $\to$ repeat 50 times.
  * **Expectation**: Clean animation finish; no `IllegalStateException: View not attached to window manager`.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **1.4 Bottom Sheet Interrupted Halfway Drag**
  * **Command**: `adb shell input swipe 540 600 540 1000 500` (drag down 40% and hold/release).
  * **Expectation**: Sheet snaps cleanly either back to expanded or dismisses; zero touch interception dead-zones.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 2: Video Quality & Network Advisory UI

- [x] **2.1 Advisory State Transitions Under Dynamic Jitter/Loss**
  * **Command**: Inject network degradation (`adb emu network delay 1200` + `loss 35`).
  * **Expectation**: Network evaluator shifts state within 3s (`GREEN` $\to$ `YELLOW` $\to$ `RED`); UI dot and advisory text update smoothly.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **2.2 1080p Safety Guard Verification on Degraded Network**
  * **Command**: While in `RED` advisory state, programmatically tap 1080p option.
  * **Expectation**: Safety confirmation dialog/prompt displays; engine remains on 720p unless confirmed.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **2.3 Asymmetric Mutual Consent Negotiation**
  * **Command**: Emulator 1 sets 1080p; Emulator 2 stays at 720p.
  * **Expectation**: SCTP DataChannel receives preference; WebRTC encoder remains at 720p until Emulator 2 also enables 1080p.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 3: In-Call Media & Hardware Preemption

- [x] **3.1 High-Frequency Camera Flip Blitz (30 Iterations)**
  * **Command**: Mid-call, dispatch 30 rapid clicks to `R.id.btn_flip_cam` (every 100ms).
  * **Expectation**: Camera capturer handles surface switch without native WebRTC freeze or `CameraAccessException`.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **3.2 Audio Mute & Video Pause Rapid Cycling (50 Iterations)**
  * **Command**: Alternating clicks on `btn_mute_mic` and `btn_pause_video` every 80ms.
  * **Expectation**: Remote peer receives paused avatar / muted indicators over SCTP without desynchronization.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **3.3 In-Call Floating Dock Auto-Hide Contention**
  * **Command**: Tap screen at $T=2.8\text{s}$ (200ms before auto-hide timer expires) 20 times consecutively.
  * **Expectation**: Dock stays visible and handles clicks; no ghost alpha-animation state.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **3.4 Cellular Audio HAL Interruption**
  * **Command**: `adb -s emulator-5554 emu gsm call +15550199283` mid-call.
  * **Expectation**: DirectVC pauses audio track cleanly; releases mic focus; resumes WebRTC audio upon `gsm cancel`.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 4: Peer Glare & Combinatorial Race Conditions

- [x] **4.1 Millisecond Call Glare (Simultaneous Dial)**
  * **Command**: Trigger `btn_start_call` on Emulator 1 and Emulator 2 within 5ms of each other (10 iterations).
  * **Expectation**: W3C perfect negotiation tie-breaker arbitrates polite/impolite peers; call establishes without `InvalidStateError`.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **4.2 Accept vs. Cancel Collision Race**
  * **Command**: Emulator 1 dials $\to$ Emulator 1 taps "Cancel" at $T=400\text{ms}$ while Emulator 2 taps "Accept" at $T=400\text{ms}$ (10 iterations).
  * **Expectation**: Both devices cleanly abort to Standby; neither device is stranded on a black video screen.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **4.3 Rapid Call Dial / Hangup Churn (30 Iterations)**
  * **Command**: Dial $\to$ Ring for 150ms $\to$ Cancel $\to$ Dial again immediately.
  * **Expectation**: Zero signaling socket leaks, peer connection objects cleanly destroyed and recreated.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 5: Network Drop Matrix Across UI States

- [x] **5.1 Network Drop in Standby State**
  * **Command**: Sever Wi-Fi (`adb shell svc wifi disable`) while in idle Standby.
  * **Expectation**: Presence dot switches Green $\to$ Amber $\to$ Red within 5s; reconnect backoff engages with no CPU spinning.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **5.2 Network Drop During Outgoing Ringing**
  * **Command**: Sever Wi-Fi on Caller while calling.
  * **Expectation**: Caller transitions to "Call Failed (No Network)" within 8s; Callee ringtone immediately silences.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **5.3 Network Drop During Incoming Ringing**
  * **Command**: Sever Wi-Fi on Callee while phone is ringing.
  * **Expectation**: Callee UI dismisses ringing screen; Caller receives offline/unreachable message.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **5.4 Symmetrical Network Sever During Active 1080p Call**
  * **Command**: Sever Wi-Fi on both emulators mid-call.
  * **Expectation**: `networkDropOverlay` displays "Reconnecting..."; 15s watchdog timer fires $\to$ both devices return cleanly to Standby.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **5.5 Asymmetrical Network Sever (One Peer Drops)**
  * **Command**: Sever Wi-Fi on Emulator 1; keep Emulator 2 online.
  * **Expectation**: Emulator 2 displays "Reconnecting..."; after 15s grace period, tears down WebRTC and returns to Standby.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **5.6 Network Sever While Settings Sheet Open Mid-Call**
  * **Command**: Sever network while user has Settings bottom sheet open during a call.
  * **Expectation**: Modal remains interactive; network advisory turns Red; closing sheet reveals reconnecting overlay.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 6: OS Lifecycle, Rotation & Background Thrashing

- [x] **6.1 Extreme Screen Rotation Churn (40 Iterations)**
  * **Command**: Rotate orientation 0° $\leftrightarrow$ 90° every 250ms for 40 cycles mid-call.
  * **Expectation**: SurfaceView adjusts aspect ratio without crash or WebRTC video encoder pipeline stalling.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **6.2 "Always Finish Activities" Simulation**
  * **Command**: `adb shell settings put global always_finish_activities 1`. Open settings, trigger app switch, resume.
  * **Expectation**: `MainActivity` recreates without losing active WebRTC session or crashing on null view bindings.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **6.3 Process Assassination & Immediate Resurrection**
  * **Command**: `adb shell am kill com.directvc.debug` mid-call $\to$ `am start -n com.directvc.debug/.MainActivity`.
  * **Expectation**: App re-reads keystore and paired identity from disk; resumes in clean Standby.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 7: Soak & Resource Leak Verification (60 Minutes)

- [x] **7.1 Native & Java Heap Leak Audit**
  * **Command**: Sample `adb shell dumpsys meminfo com.directvc.debug` every 60s for 60 minutes during an active 1080p call.
  * **Expectation**: Native and Java heaps plateau within 10 minutes ($\le 30\text{ MB}$ growth over next 50 minutes).
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

- [x] **7.2 File Descriptor Leak Audit**
  * **Command**: Sample `ls -l /proc/$(pidof com.directvc.debug)/fd | wc -l` every 60s.
  * **Expectation**: Open file descriptors stay bounded ($\le 120$ open descriptors throughout the call).
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None

---

## Phase 8: Final Reset Pairing Stress (Destructive)

- [x] **8.1 Rapid Reset & Re-Pairing Loop (10 Iterations)**
  * **Command**: Trigger Reset Pairing $\to$ re-pair immediately $\to$ repeat 10 times.
  * **Expectation**: Cryptographic keys wiped and re-generated in Keystore without alias collision or memory leak.
  * **Result**: PASS
  * **Failure Reason**: None
  * **Remediation**: None
