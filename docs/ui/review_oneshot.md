# DirectVC oneshot review

Reviewed `git diff 66adc15 15dda9c`, following call setup/end/recovery, pairing, media, application/service lifetime and rendering into their callers. Compared behavior with `main` (`147a7ef`) and decisions D1–D20. Production sources in the working tree match the reviewed commit. Existing local changes to `app/build.gradle` and the untracked `ScreenGalleryTest.kt` were preserved; verification used that working tree.

**Result: six findings — five high, one medium; no critical findings.** “Confirmed” below means the failure follows from the production code trace, not that it was reproduced on phones. No phone testing was available.

## 1. Returning from screen lock leaves the peer's video hidden

**High · Confirmed · `app/src/main/java/com/directvc/MainActivity.kt:767`**

**Trigger → wrong result:** Establish a video call with the camera enabled. Phone A locks its screen, while B stays in the call. A unlocks and returns to DirectVC. A's camera resumes, but B continues showing the full-size “Peer's Video Paused” overlay over the received video until another action sends a new video-status message.

**Evidence:** `onPause()` updates foreground eligibility and calls `sendEffectiveVideoState()` (lines 760–764), sending `video_paused=true`. `onResume()` restores foreground eligibility (line 771), which reapplies camera policy, but never sends the corresponding status. B retains that flag through `AppGraph.onVideoPausedStateChanged()` (AppGraph lines 1166–1172). `CallChromeRenderer.renderRemoteVideoOverlay()` displays the covering overlay whenever it is true (lines 335–354). Ordinary video frames do not clear it.

**Regression from main:** Yes. MainActivity on `main` explicitly sent the effective camera pause state on both pause and resume. No spec decision removes that behavior.

**Fix direction:** Publish the effective video state after restoring foreground eligibility on resume.

## 2. Turning the camera off while the local video is expanded hides the peer

**High · Confirmed · `app/src/main/java/com/directvc/ui/screens/InCallRenderer.kt:69`**

**Trigger → wrong result:** During a video call, tap the local preview to expand your own video, then tap Camera Off. The peer video disappears too: it is attached to the small surface that the renderer hides, while the large surface remains attached to the disabled local camera.

**Evidence:** `MainActivity.attachCurrentVideoSinks()` swaps track destinations when `local.isLocalVideoExpanded` is true (lines 109–115). The camera action now only updates media policy and peer status (`AppGraph.toggleCamera()`, lines 1262–1265). Neither it nor the resulting render clears the expansion flag. `InCallRenderer` hides `localVideoView` when `isCameraOff` is true, even though that surface currently carries the remote track. Further focus toggling is blocked while the camera is off (`CallChromeRenderer.toggleVideoFocus()`, lines 292–297).

**Regression from main:** Yes. The old `toggleCamera()` explicitly reset `isLocalVideoExpanded` when switching the camera off.

**Fix direction:** Reconcile focus and sink destinations when disabling the local camera before hiding its preview surface.

## 3. A rejoin that ends before connecting leaks the previous foreground service

**High · Confirmed · `app/src/main/java/com/directvc/app/AppGraph.kt:1335`**

**Trigger → wrong result:** Establish call A. One phone restarts its app and sends a fresh invitation B while the other still owns A or is recovering it. The receiving phone accepts the rejoin. B then fails to establish a direct path, or is cancelled during setup. The receiving phone reaches the ended screen with its engine released, but the foreground call notification, service and service-held locks remain running.

**Evidence:** The active/recovering invitation transition adopts B and requests cleanup of A (`CallController.kt:110–114`). Rejoin cleanup deliberately skips the stop-service command at AppGraph line 1335. The retained service therefore still has `ForegroundCallScope.attemptId=A`. Its ID is updated only by `ACTION_START_CALL`, which AppGraph sends after successful media connection (lines 1081–1089). If B ends first, cleanup sends `ACTION_STOP_CALL(B)`. `ForegroundCallScope.stop()` rejects B because the stored ID is A (lines 14–16), and `CallService` returns without stopping because its scope is non-null (lines 75–85). No later cleanup command targets A.

**Regression from main:** Yes. The old service stop was untagged and stopped the retained service when replacement setup terminated. Retaining a service outside a call contradicts D3 and the termination contract.

**Coverage claim:** `WorkflowLifetimeTest.foregroundServiceRejectsStaleStartAndStopAfterReplacement()` manually calls `service.start("new", ...)` before stopping the replacement (lines 241–250). That fixture cannot catch this bug: production never sends that start when replacement setup fails. The test establishes ID transfer itself instead of exercising its production timing.

**Fix direction:** Transfer the retained service's ownership at rejoin, so replacement termination can release it even before media connects.

## 4. Rejoining a background screen-sharing call drops acceptance and the handshake

**High · Confirmed · `app/src/main/java/com/directvc/app/AppGraph.kt:1327`**

**Trigger → wrong result:** Phone B is in a call, shares its screen, and backgrounds DirectVC to show another app. Phone A restarts DirectVC and taps Rejoin while B's retained call is active/recovering. B receives the invitation but cannot complete the rejoin: its replacement setup fails and A never receives acceptance.

**Evidence:** Background screen sharing keeps the call and authenticated signaling alive, but `MainActivity.onStop()` detaches the foreground lease, setting `graph.foreground=false`. On the incoming rejoin, effects execute in this order: old-resource cleanup, persist new ID, accept, begin handshake (`CallController.kt:110–114`). Despite `coordinator.stop(keepConnection=true)`, cleanup immediately disconnects the captured shared connection whenever `!foreground` (AppGraph lines 1326–1327). `SEND_ACCEPT` then reaches `ConnectionController.sendRelay()` with `client=null` and is discarded. The initial unencrypted hello also cannot be sent; `RecoveryCoordinator.sendRelayOrRecoveryPayload()` reconnects but queues only encrypted payloads (lines 93–99). Reauthentication does not resend acceptance or restart the handshake.

**Regression from main:** Yes. The old active-call invitation path accepted the new ID without disconnecting the shared signaling connection. D2a explicitly retains rejoin behavior; background screen sharing remains supported.

**Fix direction:** Preserve the shared signaling connection throughout rejoin cleanup even when the activity is backgrounded.

## 5. Pairing reconnect resumes an exchange the server has already discarded

**High · Confirmed · `app/src/main/java/com/directvc/pairing/PairingWorkflow.kt:73`**

**Trigger → wrong result:** Both phones reach code comparison. A loses its network connection long enough for the socket failure/disconnection to be detected. B receives the server's pairing failure. A's network returns and it reconnects automatically; B taps Try Again while the pairing window is still open. The server sends a fresh `pair_ready`, but A remains on its old comparison exchange and ignores B's fresh commitment. Pairing cannot finish until A also cancels and starts again.

**Evidence:** Server disconnection aborts the incomplete exchange and removes its room/confirmations (`server/server.go:374–380`, `abortPairingLocked()`). On A, `Unreachable` only sets `retrying=true`; `Authenticated` clears that flag while preserving the previous phase (PairingWorkflow lines 69–72, 94). `Ready` is accepted only in CONNECTING/WAITING (lines 73–74), so the fresh server rendezvous is ignored in COMPARE. New commitments are accepted only in COMMIT (lines 77–78). There is no timer or subsequent event that restarts A's exchange.

**Regression from main:** Yes. The old `onPairReady()` called `manager.startPairing()` and sent a fresh commitment, including after a transport reconnect. D14 requires indefinite transient retry, not resuming stale protocol state against a fresh server exchange.

**Coverage claim:** `PairingWorkflowTest.transientFailureHasNoPairingDeadlineAndKeepsAttemptAndNonce()` repeatedly invokes unreachable/auth callbacks (lines 92–106), but never supplies the server's new `pair_ready` or a fresh peer commitment. It cannot fail for this broken recovery sequence; retaining the old nonce is its asserted result.

**Fix direction:** Distinguish a fresh server rendezvous after reconnect from a duplicate ready event, and restart the ephemeral exchange for that rendezvous.

## 6. Screen-lock confirmation can invalidate its own pairing reset

**Medium · Likely · `app/src/main/java/com/directvc/app/AppGraph.kt:202`**

**Trigger → wrong result:** Complete pairing and server approval, remain in the same app process without first backgrounding it, then choose Reset pairing in standby settings. On a phone where the full-screen Android credential activity stops DirectVC, successfully enter the PIN/password. Reset silently does nothing: pairing and identity remain. This does not require activity recreation or concurrent peer activity.

**Evidence:** Successful pairing leaves `PairingController` in APPROVAL with its attempt ID and `protocolId` retained; its Disconnect effect only removes the client (`PairingController.kt:88–96`, `PairingWorkflow.kt:91–92`). `beginReset()` snapshots the manager's PAIRED state and nonce (`PairingConnectionController.kt:22–26`). The credential activity causes `onStop()` → foreground detach → `AppGraph.setForeground(false)`; because the call owner is idle, this cancels the retained pairing attempt (AppGraph lines 201–204). `PairingController.cleanup()` then calls `manager.abortPairing()` (lines 75–79), changing the phase to FAILED and clearing the nonce (`PairingManager.kt:233–241`). `completeReset(true)` consequently rejects its own snapshot at PairingConnectionController lines 33–34. MainActivity's failure path only checks for a storage problem and returns (lines 706–710), providing no reset result.

**Regression from main:** Yes. The old successful credential result directly reset identity/pairing; background cleanup did not invalidate a saved phase/nonce credential snapshot. D13's stale-request protection does not require rejecting an unchanged durable pairing because the credential UI itself backgrounded the app. Confidence is likely because the trigger depends on the phone's credential-activity lifecycle.

**Fix direction:** Retire completed ephemeral pairing ownership so routine background cleanup cannot mutate the reset request's completed exchange.

## Verification performed

- Ran `JAVA_HOME=/path/to/jdk ANDROID_HOME=/path/to/android-sdk ./gradlew testDebugUnitTest lintDebug assembleDebug --console=plain --max-workers=2`: **BUILD SUCCESSFUL**, exit 0. `testDebugUnitTest` and `assembleDebug` were **UP-TO-DATE**; JVM tests and APK assembly did not execute again. Unit-test lint analysis executed; the reused lint report says **0 errors, 147 warnings**. This is a successful incremental command, not a fresh execution of the author's claimed 260-test suite.
- Ran `cd server && go test -race ./...`: **passed**, `ok directvc 13.394s`, exit 0.
- Did not edit production code, tests or existing local work; did not stage, commit or change Git history. The only authored file is this report.

## Things only real phones can verify here

- Screen lock/unlock and local-video expansion/camera-off behavior with actual SurfaceViews and two-phone status delivery.
- Rejoin failure and background screen-sharing rejoin with actual service notifications, locks and Android foreground restrictions.
- Credential activity stop/resume ordering for finding 6, plus dark-mode recreation during pairing, setup, recovery and capture consent.
- Incoming cellular-call audio focus, Bluetooth/wired route changes, and system projection-stop behavior.

## Maintainability problems

- Call phase is owned by both `CallController` and `CallStateMachine`, with AppGraph manually synchronizing their transitions and side effects.
- AppGraph combines pairing, transport, session protocol, media, platform services and screen selection in one coordinator, so feature changes cross several mutable lifetimes.
- Displayed video depends jointly on renderer state, activity-local focus and external sink bindings, so rendering one state alone does not establish which track is visible.
