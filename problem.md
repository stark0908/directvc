# Call Recovery and State Synchronization Problems

Work on `robustness` only. Do not touch `main`. Reproduce each issue on the S24 and AVD, inspect sanitized logs, fix it, add regression coverage, then build and verify using `test_protocol.md`.

Code fixes below are implemented on `robustness`, and the unit tests plus debug build pass. Device regression verification is tracked separately and remains pending where marked.

## Reported issues

- [x] **Recovery timeout shows contradictory presence and waiting text**
  - **Observed:** After roughly one minute of failed peer connectivity, both status dots appeared green, but the screen said it was waiting for the peer to open the app even though both apps were open. The call should leave reconnecting and return to a usable standby state.
  - **Screenshot confirmation:** The top server/peer dots are green while the standby card's peer badge is red and the text says `Waiting for User…`.
  - **Code check:** The 60-second `RECONNECTING` timeout already transitions through `RECOVERY_FAILED` to `WAITING_FOR_PEER` in `CallStateMachine.kt`; `RecoveryCoordinator.handleRecoveryFailure()` also closes the old engine and returns to standby. The standby label/button are based on the local `isPeerOnline` flag, while the peer dot is updated from separate `PEER_PRESENT` / `PEER_LEFT` events in `MainActivity.kt`. Thus standby is implemented, but presence and UI state can still disagree or become stale.
  - **Fix:** `onPeerPresent()` refreshes an existing standby snapshot even if the call state is still `CALL_ENDED`; standby is now rendered through one helper so presence text and the call action stay aligned. Unit regression coverage passes.
  - **Done when:** Both devices leave reconnecting after timeout; each shows standby; peer dot, online/offline text, and Start Call/Rejoin action agree with the latest server presence; duplicate or delayed presence events do not restore stale UI.
  - [ ] **Device verification:** Confirm the screenshot case after a real recovery timeout on both devices.

- [x] **App process death leaves the other side reconnecting; reopening starts a separate call flow**
  - **Observed:** If one user’s app closes or crashes during a call, the other can remain on Reconnecting. Reopening the closed app shows the home/standby screen while the other side still believes the old call is recovering. The reopened side may offer Start Call while the other remains in the old call state.
  - **Code check:** `MainActivity.onPermissionsReady()` reattaches to an in-memory `CallService.activeEngine` when it still exists. After process death, that engine is unavailable; `startCallFlow()` creates a fresh signaling/session flow. There is no durable call-session record or explicit Rejoin negotiation tying the restarted app to the peer’s still-recovering call.
  - **Fix:** The active call-attempt ID is retained in app storage. After process restart, standby offers **Rejoin**; tapping it sends a fresh signed invitation. A peer still connected or reconnecting accepts that explicit request and replaces the stale in-memory session with a new handshake.
  - **Done when:** After process death and relaunch, the app detects whether the peer is recovering the same call and either resumes that session automatically or presents a clear Rejoin action. It must not silently create a competing new call or leave the other side reconnecting indefinitely.
  - [ ] **Device verification:** Force-stop during a call, relaunch, and confirm the Rejoin flow succeeds without clearing app data.

- [x] **The two devices remain in different call states**
  - **Observed:** One device can show Connecting while the other shows Waiting, or one can show Reconnecting while the other offers Start Call. Users have no clear action to bring both sides back into the same session.
  - **Code check:** `CallStateMachine` is local to each process. Presence events update online state, while call invitations and handshake state are handled separately. `RecoveryCoordinator.onPeerPresent()` can start a local handshake, but there is no shared, durable call-state/session identifier that both devices reconcile after delayed, repeated, or reordered events. Recent paired logs also show repeated handshake/HELLO activity followed by signature verification failure; this is consistent with stale or overlapping handshakes, though the logs do not prove the exact cause.
  - **Fix:** The signed invitation ID now tags signaling and data-channel messages. Each side drops messages for a different attempt. Simultaneous outgoing invitations deterministically select the same ID; a fresh Rejoin invitation replaces stale recovery or a pending invitation. Regression tests cover ID matching, stale data-channel messages, and crossed-call selection.
  - **Done when:** Call attempts have a correlated session ID and idempotent transitions; both sides reconcile on signaling reconnect/relaunch; stale events cannot move one side back to an older state; Connecting/Waiting/Reconnecting states converge to connected, standby, or a clear Rejoin prompt.
  - [ ] **Device verification:** Exercise delayed/repeated events and rejoin between the S24 and AVD.

## Regression scenarios

- [ ] Both apps stay open; force ICE failure; verify recovery timeout and synchronized standby/presence UI on both devices.
- [ ] Close or crash one app during an active call; verify the peer exits reconnecting or clearly waits for rejoin; reopen and verify the fresh session succeeds without a competing session.
- [ ] Deliver duplicate and delayed peer-presence, call-accept, handshake, and reconnect events; verify both devices converge and no stale signature/handshake is accepted.
