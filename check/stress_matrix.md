# DirectVC — Complete Combinatorial UI State Matrix & Chaos Test Plan

To achieve 100% coverage of all rare and combinatorial UI states, we expand beyond the standard calling loop and systematically exercise all branches of [`UiState.kt`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/ui/UiState.kt).

---

### The Complete Combinatorial UI State Matrix

```
                          ┌───────────────────────────┐
                          │   UiState State Engine    │
                          └─────────────┬─────────────┘
          ┌─────────────────────────────┼─────────────────────────────┐
          ▼                             ▼                             ▼
   [Tier 1: Gates]              [Tier 2: Calling]              [Tier 3: Media]
  • PermissionRequired          • Standby (Peer Off/On)        • InCall (Baseline)
    - Cam/Mic denied              - Settings modal contention    • Picture-in-Picture
    - Permanently denied          - Server URL reconfiguration   • Screen Sharing
    - Mid-call revoke           • OutgoingCall (Dial/Cancel)   • Remote Video Paused
  • Pairing Wizard              • IncomingCall (Ring/Decline)  • Remote On Hold (GSM)
    - EnterAddress invalid      • transitional Connecting      • Audio Routing (Spk/Ear)
    - Connecting timeout        • CallEnded (Rejoin/Standby)   • Diagnostics HUD (12-tap)
    - CompareCode (SAS match)   • Error (Fatal unrecoverable)
    - Approval vs. Rejection
```

---

### 1. Tier 1: Permission Gate Chaos (`UiState.PermissionRequired`)

* **Revocation Mid-Call**: While an active 1080p call is streaming, execute:
  ```bash
  adb shell pm revoke com.directvc.debug android.permission.RECORD_AUDIO
  ```
  *Verify*: Native WebRTC audio capturer does not SIGSEGV; app catches the security exception and transitions cleanly to `UiState.PermissionRequired`.
* **Permanent Denial Flow**: Simulate permanent denial (`user-fixed`).
  *Verify*: Tapping "Grant Permissions" does not crash on empty dialog, but launches the OS Application Details Settings page.

---

### 2. Tier 2: Fresh Pairing Wizard & Local Server Chaos (`UiState.Pairing.*`)

Using the local Go server in [`server/`](https://github.com/stark0908/directvc/blob/main/server/) running on `10.0.2.2:8080`:

* **Address Validation & Error Boundary**:
  * Input invalid addresses (`abc`, `999.999.999.999`, unreachable port `10.0.2.2:19999`).
  * *Verify*: App transitions to `Pairing.Failed` with clear inline reason without freezing.
* **Mutual Approval & Code Comparison (`CompareCode` & `AwaitingApproval`)**:
  * Clear data on both emulators (`adb shell pm clear com.directvc.debug`).
  * Peer A connects to local server; Peer B connects.
  * Verify 6-digit SAS verification code matches on both devices.
  * Test **Symmetric Approval** (both tap Approve $\to$ reach Standby).
  * Test **Asymmetric Rejection** (Peer A approves, Peer B declines $\to$ verify Peer A receives "Pairing Rejected" and safely resets).

---

### 3. Tier 3: In-Call Combinatorial Feature Matrix (`UiState.InCall`)

* **Picture-in-Picture (PiP) Transitions**:
  * During active video call, inject `input keyevent 3` (HOME) to trigger Android PiP mode.
  * *Verify*: App enters PiP window with running video surface.
  * Tap PiP window to restore $\to$ verify full-screen video surfaces rebind without a black screen.
  * Inject network sever while in PiP mode $\to$ verify reconnecting state renders in PiP window without crash.
* **Screen Sharing (`isScreenSharing = true`)**:
  * Programmatically tap "Screen Share" button $\to$ accept Android `MediaProjection` prompt.
  * *Verify*: Remote peer receives device screen stream instead of camera feed.
  * Rotate device while screen sharing $\to$ verify encoder adapts aspect ratio without abort.
* **Remote Peer State Reflection**:
  * **Remote Video Paused**: Alice turns off camera $\to$ verify Bob's UI renders the remote avatar with "Camera Off" banner.
  * **Remote Cellular Hold**: Alice receives an emulated GSM call $\to$ verify Bob's UI displays the "Peer is on a phone call" (Hold overlay).
* **Audio Device Routing**:
  * Cycle audio routing between `SPEAKER` and `EARPIECE` mid-call $\to$ verify audio stream switches cleanly without audio buffer underflow.

---

### 4. Tier 4: Developer Diagnostics HUD & Fatal Error Boundary

* **12-Tap Diagnostic HUD**:
  * Dispatch 12 rapid taps to `view_dot_server` in Standby and InCall states.
  * *Verify*: Diagnostics HUD overlay expands showing real-time WebRTC FPS, bitrate, RTT, and packet loss without blocking underlying touch gestures.
* **Fatal Error Recovery (`UiState.Error`)**:
  * Inject an unrecoverable cryptographic signature mismatch.
  * *Verify*: `UiState.Error` screen renders with "Return to Standby" action button.

---

### Proposed Implementation Plan

* **What will change**:
  1. Spin up the local Go signaling server binary on host port 8080 (`server/directvc`).
  2. Create a comprehensive test harness (`scratch/harness_all_states.py`) implementing Tiers 1 through 4.
  3. Log every state transition, failure diagnosis, and verified verdict into `log.md` and a dedicated checklist.
* **Why it is needed**: Guarantees zero unhandled edge cases across 100% of the UI state machine.
* **Expected impact**: Complete mathematical closure over the entire DirectVC UI and media state engine.
