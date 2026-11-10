# Device Test Protocol

## Working branch and commits

- Keep `robustness` as the normal working branch. Return to it after any temporary emulator-branch work.
- Do not touch `main`: do not switch to it, edit it, merge into it, or move its branch pointer during this testing workflow.
- if possible add or update a regression test, then commit the fix locally.
- Do not push during this testing cycle.

## Preserve pairing and device state

- Keep using the same debug application package (`com.directvc.debug`) and signing configuration on both devices.
- Upgrade installs with `adb install -r`; do not uninstall the app, clear its data, reset pairing, or recreate the AVD during routine testing. Those actions can discard the identity keys and force pairing again.
- Check that both devices are idle before replacing an installed APK. Installing over an active call can terminate it.
- Record the installed version and commit before each test run.

## Stage 1: validate on the Samsung S24

1. Stay on `robustness` while collecting logs and fixing the current set of bugs.
2. After each fix, run the relevant Android unit tests and confirm the debug build compiles. Commit the fix locally; do not push.
3. When the current bug list is resolved, build the debug APK and upgrade-install it on the S24 if phone is connected or skip:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   adb -s RZCY81J6EBT install -r app/build/outputs/apk/debug/app-debug.apk
   ```

4. Verify the installed version, launch the app, place test calls, and inspect S24 logs. Cover connection, two-way audio/video, camera pause/resume and overlay, call end, and reconnect behavior.
5. Fix any newly found general app bugs on `robustness`, commit them locally, rebuild, and repeat the S24 checks. Do not begin the emulator-specific stage until the S24 checks for the current bug list pass.

## Stage 2: fork and validate emulator support

1. Start from the latest tested `robustness` commit. Preserve any useful emulator-only commits before moving an existing local `emulator` branch pointer.
2. Create or refresh the local `emulator` branch from that `robustness` commit, then add only the compatibility changes needed by the AVD. Keep the patch small. Expected areas are emulator keystore/hardware-security handling and software codec selection; add crypto-provider fallback only if the AVD logs show it is required.
3. Commit emulator-only changes on `emulator`; do not push.
4. Build and upgrade-install the same debug package on the existing AVD, preserving its app data and pairing keys:

   ```bash
   ./gradlew testDebugUnitTest assembleDebug
   adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
   ```

5. Test calls between the AVD and S24. Inspect both devices' logs and verify video in both directions, camera-off/pause overlays, audio, hangup, and recovery.
6. If testing reveals a general app bug, port the fix to `robustness`, commit it there, and rerun the S24 stage before refreshing `emulator`. Keep AVD-only accommodations isolated to `emulator`.
7. Return the checkout to `robustness` after emulator testing:

   ```bash
   git switch robustness
   ```

## Test record

For each test run, record the commit, APK version, device, scenario, observed result, relevant sanitized log events, and any follow-up fix. Never include pairing secrets, keys, server URLs, SDP, ICE candidates, or addresses in the record.

### 2026-11-10 local build and install

- `robustness` commit `ab4093c`; `emulator` commit `63deff4`; APK version `1.3.2`, version code `11`, package `com.directvc.debug`.
- `./gradlew testDebugUnitTest assembleDebug` passed on both branches.
- Upgrade-installed on S24 (`RZCY81J6EBT`) from `robustness` and AVD (`emulator-5554`) from `emulator`; both reported version `1.3.2`. Existing app data was preserved.
- No fresh paired call was run after installation. The S24 was foregrounded in another app, so it was left undisturbed. The AVD was idle with no active DirectVC call service.
- Prior sanitized logs from the older build showed Wi-Fi ICE reaching `CONNECTED`. In a later cellular attempt the handshake completed, ICE remained `CHECKING`, then failed; an ICE restart also failed. Those logs did not include candidate-pair details, so they do not establish the precise carrier/network cause.
- Follow-up: the current build logs candidate type, transport, address family, active network type, and aggregate ICE check results without addresses, SDP, or candidate strings. Re-run the fresh-cellular and Wi-Fi-to-cellular cases on both phones and compare `ICE_CANDIDATE`, `ICE_CANDIDATES_COMPLETE`, `ICE_NETWORK`, and `ICE_PAIR_SUMMARY` events.

### 2026-11-10 video focus black-edge fix

- `robustness` fix swaps the local and remote tracks between the fixed-size renderers when the local preview is expanded. It avoids resizing `SurfaceViewRenderer` and changing its media-overlay z-order during a call.
- Added a regression check for fixed renderer sizing and swapped sink routing.
- `./gradlew testDebugUnitTest assembleDebug --no-daemon` passed.
- The S24 call had ended and returned to `WAITING_FOR_PEER`; then the `robustness` debug APK was rebuilt and upgrade-installed on `RZCY81J6EBT` with `adb install -r`. Package version is `1.3.2`, code `11`. Device-level visual verification remains pending on a new call.

### 2026-11-10 Wi-Fi call health and emulator focus fix

- Inspected sanitized logs on S24 and AVD. The S24 session reached `CONNECTED`, but RTT rose to about 4 seconds, receive FPS fell to 0, then ICE went `DISCONNECTED`/`FAILED` with no nominated pair. After the configured 60-second recovery timeout, S24 returned to `WAITING_FOR_PEER`. The AVD log showed its prior session ending and standby; no active call remained before install.
- No `APP_CRASH` event was found in the current DirectVC logs. The saved crash record from Nov 9 was Android's `uiautomator` shell failing to register its automation service; it was not a DirectVC process crash.
- Merged `robustness` fix `a6ec7af` into `emulator`, producing `d12ae3e`. `./gradlew testDebugUnitTest assembleDebug --no-daemon` passed. The branch still differs from `robustness` only in `IdentityKeyManager.kt`, `CodecUtils.kt`, and `SessionCrypto.kt` (AVD compatibility).
- Upgrade-installed on `emulator-5554` with `adb install -r`; package version remains `1.3.2` / code `11`, and app data was preserved. Checkout returned to `robustness`. The updated AVD UI has not yet been interactively tested in a new call.

### 2026-11-10 latest paired log review

- The S24 and AVD latest attempt reached `HANDSHAKE` but did not reach ICE. Both logged a `SessionRouter` `SecurityException`; source confirms `handlePeerSig` throws when the peer's signature does not verify against the session transcript and pinned key. The events were about 43 seconds apart in device timestamps, so this is one attempt with clock skew. Repeated `START_HANDSHAKE`/`HELLO` activity suggests a concurrent or stale handshake exchange, but logs do not establish which endpoint caused it.
- S24 process exit history records an ANR at 00:55:09 IST: MainActivity stopped handling input for 10 seconds after the handshake error. Its current process is not running. No Java crash was recorded for this event.
- AVD process exit history records an ANR at 00:45:33 IST and a native app crash at 00:48:43 IST. The native abort occurred on `VideoDecoderQueue`; its stack is mostly in `libndk_translation`. At 00:48:27, Android's software HEVC encoder process also aborted in `libcodec2_soft_hevcenc.so` with a UBSan signed-underflow report. The preceding call reached ICE connected, then reported zero receive FPS/decoder stall before the native crash. AVD subsequently restarted and returned to `WAITING_FOR_PEER`.
- At the time of review, no call was active: S24 had exited after the ANR; AVD was alive in `WAITING_FOR_PEER`. These are outstanding handshake/UI and emulator codec stability issues; no new source change was made during log review.

### 2026-11-10 presence-card reconciliation fix

- Screenshot confirmed the peer status dot can be green while the standby card still says `Waiting for User…` with a red peer badge.
- On `robustness`, `onPeerPresent()` now refreshes an existing standby UI snapshot even if the call state is still `CALL_ENDED`; added a regression check.
- `./gradlew testDebugUnitTest assembleDebug --no-daemon` passed. The fix has not been installed on devices yet; the reported issues in `problem.md` remain under investigation.

### 2026-11-10 interrupted-call recovery and attempt correlation

- On `robustness`, commit `982f7ed` retains the active call-attempt ID, offers a **Rejoin** action after process restart, accepts an explicit fresh rejoin while the peer is connected/reconnecting, tags signaling and data-channel events with the attempt ID, and deterministically resolves crossed invitations.
- Added regression coverage for attempt tagging/matching, crossed invitations, stale data-channel events, persisted attempt state, standby reconciliation, and the rejoin UI path.
- `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest assembleDebug --no-daemon` passed. Debug APK is version `1.3.2`, code `11`.
- Upgrade-installed on S24 (`RZCY81J6EBT`) with `adb install -r`, preserving app data. Launched once through ADB for a standby check: logs show `AUTH_OK`, `PEER_PRESENT`, and `WAITING_FOR_PEER`; the UI hierarchy reports `User is Online`, `Ready for a new direct call.`, and `START CALL`. The app process remained alive and recent Logcat showed no DirectVC crash or ANR. No call was placed.
- The AVD has not been upgraded to this attempt-correlation protocol yet. Do not test a call between the updated S24 and old AVD build: the updated client intentionally drops untagged session relays. Per the protocol, complete the S24 call/recovery checks before refreshing the emulator branch and AVD.
- Device recovery-timeout, app-process-death/rejoin, and delayed/duplicate-event scenarios remain unchecked in `problem.md`; unit tests and compilation do not replace those two-device checks.

### 2026-11-10 emulator branch refresh and install

- Merged `robustness` into `emulator` as `36aabf9`. The merge includes robustness commits through `46e7ea4`; `git diff robustness..emulator` contains only the existing AVD compatibility changes in `IdentityKeyManager.kt`, `CodecUtils.kt`, and `SessionCrypto.kt`.
- On `emulator`, `./gradlew testDebugUnitTest assembleDebug --no-daemon` passed.
- Confirmed the AVD had returned to `WAITING_FOR_PEER` and had no active `CallService`, then upgrade-installed with `adb -s emulator-5554 install -r`. App data was preserved; package reports version `1.3.2`, code `11`.
- The app was not launched after install and no call was placed. This was an installation check only; the process-restart/rejoin and failure-recovery scenarios still need paired device verification.
- Checkout returned to `robustness`; no push was made and `main` was not touched.

### 2026-11-10 persistent hang-up and movable preview

- On `robustness`, the red hang-up action is available throughout outgoing invitation, accepted handshake/connection, active call, and reconnecting states. During handshake and connected/reconnecting stages it sends a signed cancellation tied to the current call-attempt ID; the peer ends only the matching attempt.
- The local video preview can be dragged, snaps to the nearest safe corner, and can be tucked partly off either side and restored by tapping. Tapping while visible still swaps local and remote feeds.
- Added regression checks for hang-up coverage, matching remote cancellation, and preview gestures.
- `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest assembleDebug --no-daemon` passed: 146 unit tests and debug APK compilation.
- ADB currently sees only `emulator-5554`; S24 install and call validation were skipped. Following the protocol, emulator-branch validation remains pending until S24 checks can run. No device was installed or launched in this test run; no push or `main` changes.

### 2026-11-10 S24 and emulator upgrade install

- S24 (`RZCY81J6EBT`) was idle with Instagram foreground and no DirectVC call service. Upgraded `com.directvc.debug` using `adb install -r` from `robustness` commit `a8a611b`; installed version is `1.3.2`, code `11`. The app was not launched.
- Refreshed `emulator` with merge commit `7506525` from `robustness` `a8a611b`. Its only diff from robustness is the AVD compatibility handling in `IdentityKeyManager.kt`, `CodecUtils.kt`, and `SessionCrypto.kt`.
- `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest assembleDebug --no-daemon` passed all 146 unit tests and compiled the debug APK on `emulator`.
- AVD (`emulator-5554`) was idle at the launcher with no active `CallService`; upgraded it using `adb install -r`. Installed version is `1.3.2`, code `11`. The app was not launched and no call was placed.
- Returned checkout to `robustness`. No push or `main` changes. Paired call checks remain pending.

### 2026-11-10 preview/dock positioning and connected hang-up visibility

- On `robustness`, bottom-snapped local preview now moves lower when in-call controls hide and shifts above the dock when controls show. The standalone red action is limited to outgoing/setup states; connected calls retain the red hang-up control in the in-call dock.
- Added regression checks for dock-aware preview placement and standalone hang-up visibility. `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest assembleDebug --no-daemon` passed all 147 unit tests and built the debug APK.
- Committed on `robustness` as `2e6ae1a`. S24 (`RZCY81J6EBT`) was backgrounded with no active call service and was upgraded using `adb install -r`; package reports version `1.3.2`, code `11`. It was not launched.
- Merged `robustness` into `emulator` as `659bb67`; its only differences remain the three AVD compatibility files. The same test/build command passed on `emulator`. With no active call service, the AVD (`emulator-5554`) was upgraded using `adb install -r`; package reports version `1.3.2`, code `11`. It was not relaunched after installation.
- Returned checkout to `robustness`; no push or `main` changes. Paired call and visual checks remain pending.

### 2026-11-10 adaptive top preview and control dock motion

- On `robustness`, top-anchored local preview now uses the upper safe inset when in-call controls are hidden and moves below the settings area when controls are visible. Bottom anchoring remains dock-aware.
- The preview glides between its anchored positions; the control dock uses a short fade and 10dp slide when shown or hidden. Direct preview dragging remains immediate.
- Added regression assertions for top/bottom anchor behavior and both animations.
- `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest assembleDebug --no-daemon` passed all 147 unit tests and built the debug APK (version `1.3.3`, code `12`).
- No device install or launch was performed, per request. No push or `main` changes.
