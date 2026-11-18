# Fix plan: feedback from the 32-minute call (v2.1.0, S24)

Written 2026-11-18 for the agent that implements it. Source: user feedback plus the S24 release log (`directvc-diagnostics(1).txt`).

## Rules for the implementing agent

- Follow `AGENTS.md` and the user's rules: keep explanations short, do only what is listed here; suggest anything extra and ask first.
- Work on branch **`call-feedback`** (already created from `main` at `bede002`, v2.1.0). Don't touch `main` or `quality`.
- Commit each step separately. Ask before pushing, merging or releasing.
- This plan file itself is a working note: commit it on `call-feedback` only, never merge it into `main` (same as the other working notes).
- Build: `JAVA_HOME=/path/to/jdk ./gradlew -q assembleDebug testDebugUnitTest`. Phone: S24 is `RZCY81J6EBT`; ask the user before installing or running anything on a phone. Debug app id `com.directvc.debug`; logs `adb -s RZCY81J6EBT logcat -s DirectVC`.
- All decisions are final (below). If something in the code contradicts this plan, stop and ask.

Not an issue: the Wi-Fi drop in call B of the log was caused by a manual network switch.

---

## Issues and causes

| # | Issue | Cause found in code | Confidence |
|---|---|---|---|
| 1 | Ladder moves too often; drops on short dips, slow (6–10 s) to climb back | `LadderController` drops after 3 low samples (3 s) and climbs one rung per climb wait. Per-rung thresholds are tight (540p needs ≥ 850 kbps), so normal estimate noise crosses them | Confirmed |
| 2 | Want: hold the resolution, drop only when the network is really bad | Policy change (decisions D1–D3) | — |
| 3 | Each resolution switch shows a stutter / shake | Codec side: every switch re-inits the hardware encoder (send fps dips to ~24), forces a large keyframe, and the receiver recreates its decoder (R11 in the quality notes). Can't be removed fully; the fix is far fewer switches (Step 1) | Confirmed earlier from logs |
| 4 | Whole screen flashes black for a moment on a switch | Display side, see "Hardware scaler" below: the remote `SurfaceViewRenderer` reallocates its surface buffer on every incoming size change | Very likely; verify on phone |
| 5 | Self-view tile turns oval/round at 144p | Hardware scaler + rounded-corner shader radius in buffer pixels, see "Why 144p looks oval" below | Confirmed by code |
| 6 | When video is paused/on hold, the full rectangle shows behind the rounded self-view tile | The tile is a `SurfaceView` (`setZOrderMediaOverlay(true)`, translucent). A SurfaceView punches a hole through the app window, so its transparent corners show the *remote video surface* underneath, not the "paused" overlay view drawn in the window → a rectangle edge around the rounded tile | Confirmed by how SurfaceView works |
| 7 | Own view appears mirrored; user wants it "normal" (selfie mirror, D4) | WebRTC's Camera2 output is un-mirrored (as the other person sees you). The local renderer never calls `setMirror`, so the tile shows the un-mirrored image | Confirmed by code |
| 8 | During screen share there is no floating window with the other person's video | `MainActivity` back handler and `onUserLeaveHint` skip Picture-in-Picture while sharing and call `moveTaskToBack` | Confirmed |
| 9 | First screen share sometimes doesn't start after going Home; works after reopening the app and going Home again | Share phases are `CONSENT → STARTING → ACTIVE` (`MediaController`); the UI only counts `ACTIVE` as sharing. Home during `STARTING` enters PiP (UI thinks not sharing) and `onPause` marks the camera background-paused and sends "video paused" to the peer. Also `LocalMediaPolicy.applyTo` disables the shared video track via the camera flag before re-enabling it for sharing | Likely; reproduce first |
| 10 | Allow screenshots and screen recording/sharing of the app | `FLAG_SECURE` is set in `MainActivity.onCreate` (`DESIGN.md` §3.4) | Confirmed |

### Hardware scaler (background for issues 4 and 5)

`MainActivity.initVideoRenderers` calls `setEnableHardwareScaler(true)` on both `SurfaceViewRenderer`s. With it on, `SurfaceViewRenderer.updateSurfaceSize` sizes the surface's image buffer to the video frame (cropped to the view's aspect ratio, never bigger than the view) via `holder.setFixedSize(w, h)`, and the display hardware stretches that buffer to the view. It saves a little GPU work, but:
- every time the incoming frame size changes, the buffer is reallocated → one black/garbled frame (issue 4);
- when the frame is smaller than the view, everything drawn into the buffer is scaled up, including the rounded corners (issue 5).

With it off, the buffer always stays the view's size and the GPU draws the video scaled into it. Extra GPU cost is negligible.

### Why 144p looks oval (issue 5)

- The tile is a fixed 100 × 178 dp (`preview_width` / `preview_height` in `dimens.xml`), about 263 × 467 px on the S24.
- At 540p / 270p the frame is bigger than the tile, so the buffer is the tile's size (≈ 263 × 467). At 144p the frame (144 × 256 portrait) is smaller, so the buffer is only 144 × 256.
- `roundedVideoDrawer` (`app/src/main/java/org/webrtc/RoundedVideoDrawer.kt`) cuts a fixed 16 dp radius (≈ 42 px) in *buffer* pixels (`gl_FragCoord`, `u_size` = viewport). On a 144 px wide buffer each corner takes ~30 % of the width, leaving ~60 px of straight edge.
- The display then stretches 144 → 263 px, so the corners become ~29 dp instead of 16 dp → the tile looks like a pill/oval. It also makes the 144p image blurrier.

Issues 3 and 4 happen at the same moment, so they feel like one glitch, but they are separate: 4 is the receiver's display (fixed in Step 2), 3 is the codec restart (reduced by Step 1).

---

## Decisions (final)

> **Round 2 (2026-11-19):** D2's drop/climb rules are **replaced by D6** below. D1, D3, D4, D5 still apply.

- **D1:** SD, HD and FHD all hold their top rung and drop only on real network trouble.
- **D2:** Rungs are **1080p30, 720p30, 540p30, 270p30, 144p15** (remove 180p30, 360p30, 144p30).
  - From 1080p: network trouble drops straight to 540p, then the 540p rules apply.
  - From 720p or 540p: drop straight to 270p30 or 144p15 (whichever the estimate supports).
  - From 270p: drop to 144p15.
  - "Network trouble" = the estimate's average is below the rung's floor for **10 s** (5 s when it's below the 144p threshold). Short dips cause no switch; within a rung WebRTC adjusts the bitrate on its own.
  - Upgrade as soon as the network has been good for **3 s**, **straight to the highest rung the estimate supports** (capped by the mode and heat).
  - Keep the anti-bounce: if it drops again within 60 s of a climb, the 3 s wait doubles (max 12 s); 60 s calm resets it.
- **D3:** **Remove the QP guard** (it adds switches; from 720p it would now fall to 270p).
- **D4:** Mirror the front-camera self-view (selfie style, like WhatsApp): raising your right hand shows on the right of your tile. The sent video stays un-mirrored.
- **D5:** Remove `FLAG_SECURE` completely, also while sharing. The peer may see themselves in the PiP inside the shared screen; accepted.

---

## Checklist

### Step 1: Self-view oval fix — issue 5 (do first; user priority)

- [ ] In `MainActivity.initVideoRenderers`, set `views.localVideoView.setEnableHardwareScaler(false)` (or remove the `true` call). The buffer then stays the tile's size and the 16 dp radius is correct at every resolution.
- [ ] Phone check: force 144p with the debug `quality_test.conf` (`rung=144p15`, in the app's files dir) and confirm the tile stays a normal rounded rectangle; also at 270p and 540p.
- [ ] Note: Step 3 later replaces this view with a `TextureView`; this one-line fix is still worth committing on its own first.

### Step 2: No black flash on a switch — issue 4

- [ ] Turn off the hardware scaler on the remote renderer too (`views.remoteVideoView.setEnableHardwareScaler(false)`).
- [ ] Phone check: force rung changes with `quality_test.conf` (`rung=`) on the sender and watch the receiver: no black frame. Rough GPU/battery comparison (expected negligible).
- [ ] If a short stall remains, check the double keyframe: WebRTC sends its own keyframe after an encoder re-init, and `CustomHardwareVideoEncoderFactory.encode` also forces one on the first frame of each new size. Drop ours if WebRTC already sends one. Don't patch libwebrtc for the receiver decoder recreation (R11).

### Step 3: Self-view tile as a TextureView — issue 6

- [ ] Add a small `TextureView`-based renderer (WebRTC `EglRenderer` drawing into the `TextureView`'s `SurfaceTexture`; implements `VideoSink`; supports `setMirror`, aspect-fill via `setLayoutAspectRatio`, `pauseVideo` / `disableFpsReduction` as used today, `release`).
- [ ] Use it for `local_video_view` in `res/layout/environment_call.xml` and `ScreenViews.localVideoView`.
- [ ] Rounded corners from the view itself: `outlineProvider` round rect 16 dp + `clipToOutline = true`. Remove `roundedVideoDrawer`, `PixelFormat.TRANSLUCENT`, `setZOrderMediaOverlay` for this view.
- [ ] Update every use: `initVideoRenderers`, `clampDisplayRefreshRate` (TextureView has no `holder.surface`; skip it for this view), `onDestroy` release, `CallChromeRenderer.freezeRemoteFrame` (`pauseVideo` / `disableFpsReduction`), touch/drag/snap, tap to swap.
- [ ] The swap: when the local video is expanded, the remote video draws into the small tile and the local video into the big `remoteVideoView` (`MainActivity.attachCurrentVideoSinks`). Both must keep working.
- [ ] Phone check: tile is a rounded rectangle at 144p / 270p / 540p; peer pauses camera → no rectangle edge around the tile; swap big/small; drag; PiP.

### Step 4: Mirror — issue 7

- [ ] Mirror whichever view shows the *local* camera, only for the front camera (`setMirror(true)`); not for the back camera; not for screen share.
- [ ] Follow swaps (big/small) and camera switches (`switchCamera` handler reports front/back). The sent video stays un-mirrored.
- [ ] Phone check: raise your right hand → it appears on the right side of your own tile; the other phone sees text readable.

### Step 5: Calm ladder — issues 1, 2, 3

- [ ] `QualityRung`: 1080p30, 720p30, 540p30, 270p30, 144p15. Keep `outputSize` and the `CameraFloorProcessor` path for 144p.
- [ ] Rung floors and climb thresholds in one place (`QualityLadder`), marked provisional. Starting values:
  - 1080p30 floor 1.8 Mbps; 720p30 / 540p30 floor 450 kbps; 270p30 floor 200 kbps; 144p15 floor 0.
  - Climb "supports" thresholds: 270p ≥ 300 kbps, 540p ≥ 600 kbps, 720p ≥ 1 Mbps, 1080p ≥ 2.5 Mbps.
  - Keep them reachable: WebRTC's estimate only grows to ~1.5× what is being sent (R5). Calibrate on cellular.
- [ ] Drop logic per D2 (10 s average below floor; 5 s below the 144p threshold; drop targets 1080p → 540p, 720p/540p → 270p or 144p15, 270p → 144p15).
- [ ] Climb logic per D2 (3 s good → straight to the highest supported rung; anti-bounce doubling, 60 s calm reset).
- [ ] Remove the QP guard (D3) from `LadderController` and the `QualityReason.QP` path; keep logging QP in diagnostics.
- [ ] Heat ceiling: one rung below the top (FHD → 720p, HD → 540p, SD → 270p), 30 fps.
- [ ] Keep: pause on disconnect / camera inactive / stats gap ≥ 2 s; debug test controls (`cap_kbps`, `rung`, `thermal`).
- [ ] Rewrite tests (`LadderControllerTest`, `QualityLadderTest`, `CallVideoQualityTest`, `VideoOutputControllerTest` where rungs are named): dips ≤ 9 s cause no switch; sustained low gives exactly one drop to the right target; 1080p → 540p; 3 s upgrade straight to the supported rung; anti-bounce; heat ceiling per mode.
- [ ] Update the debug `CALL_QUALITY` line / diagnostics "Camera target" reasons (no `qp`).

### Step 6: Screen sharing — issues 8, 9

- [ ] Reproduce issue 9 first with the debug build + logcat (tap share → Start → Home immediately; first share after app start) to confirm the cause.
- [ ] Treat `STARTING` as sharing for UI/back/home decisions (e.g. `UiState.InCall` uses `sharePhase != IDLE`), so Home during start doesn't take the camera path or send "video paused".
- [ ] `LocalMediaPolicy.applyTo`: decide the video track state once — sharing → `screenEnabled`, otherwise → `cameraEnabled` — so the camera flag never disables the shared track.
- [ ] PiP while sharing (issue 8): Home/back while sharing enters Picture-in-Picture with the other person's video (remote video only, no self tile, no controls). Leaving PiP returns to the normal call screen with sharing still on. Update back-gesture priority 3.
- [ ] Phone check: share → Home immediately ×5 (each the first share after app start): peer sees the screen every time; PiP shows the peer; stop sharing from the app and from the notification.

### Step 7: Screenshots allowed — issue 10

- [ ] Remove the `FLAG_SECURE` block from `MainActivity` completely (D5).
- [ ] Phone check: screenshot works in a call; screen recording shows the app.

### Step 8: Docs, verification, report

- [ ] `DESIGN.md`: §4.3 ladder (rungs, drop/climb rules, no QP guard), §6.2 heat ceiling per mode, §10.7 call screen (TextureView tile, mirror, no hardware scaler), §3.4 (no FLAG_SECURE; the call is visible in the recent-apps preview and in screenshots), §10.6 back-gesture priority 3 (PiP while sharing), §8 test targets if affected.
- [ ] `README.md` call behavior lines.
- [ ] `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon`: all green, lint 0 errors.
- [ ] ⛔ Ask the user for a long phone test (≥ 20 min, cellular and Wi-Fi, debug build): count rung switches in `CALL_QUALITY` (expect only a few), no black flash, tile shape, mirror, screen share.
- [ ] ⛔ Release 2.1.1 only when the user asks (same signing key `~/.directvc-keys/`, process as v2.1.0).
- [ ] Report to the user briefly: commits per step, test/lint results, what was phone-checked, anything skipped.

## Round 2 (2026-11-19): review fixes and the ladder redesign

Round 1 (Steps 1–8 above) is implemented on `call-feedback` (`84a2738` … `ffaa926`; 328 unit tests pass, lint 0 errors). Its phone checks are still open. Round 2 changes that work. Same rules as above: commit each step separately, ask before anything on a phone, push or release.

Goal from the user: **as few resolution switches as possible, while holding the best quality the network can sustain for long stretches.** A blockier picture (QP around 36) is preferred over a switch.

### Decision D6: the new ladder (replaces D2)

Rungs: **1080p30, 720p30, 540p30, 360p30 (re-added), 270p30, 144p15.** Each mode uses only its own path:

| Mode | Top | "Bad" step | "Still bad" step | Floor |
|---|---|---|---|---|
| FHD | 1080p30 | 540p30 | 270p30 | 144p15 |
| HD | 720p30 | 360p30 | — (goes to floor) | 144p15 |
| SD | 540p30 | 270p30 | — (goes to floor) | 144p15 |

- **Drop** (one step along the mode's path) when the **average estimate over the last 10 s of real time** is below the current step's drop level. Use a time-based rolling window (timestamps), not "N samples in a row"; one good sample must not reset it. The window restarts after any switch, pause or stats gap.
- **Emergency:** average below **120 kbps over 5 s** → straight to 144p15 from any step.
- **Climb straight back to the mode's top** when the average over **5 s** is at least the top's climb level. No intermediate steps on the way up, except one:
- **Floor exit (Q2):** from 144p15 only, climb to the mode's "bad" step (FHD 540p, HD 360p, SD 270p) when the average over **10 s** is at least that step's climb level. Without this, a call can stay at 144p for a long time on a medium network.
- **Anti-bounce:** keep it. A drop within 60 s of a climb doubles the climb wait (5 → 10 → 20 s, max 20 s); 60 s without a drop resets it.
- **Start and mode changes (review point 4):** start at the mode's top. When the ceiling **rises because of a mode change** (e.g. the peer confirms FHD after the HD fallback), move straight to the new top; the normal drop rule protects it. When the heat limit lifts, use the normal climb rule instead.
- **Heat (Q3):** at thermal SEVERE the ceiling is the mode's "bad" step: FHD → 540p30, HD → 360p30, SD → 270p30. Released below SEVERE via the normal climb rule.
- **No QP guard** (D3 stays).
- **Not now (user):** no WebRTC probing field trial and no "try the top again" safety net. Known risk, record it in `DESIGN.md`: because WebRTC's estimate only grows to about 1.5× what is sent (R5), a call that dropped may not reach the top's climb level again. Watch for it in the phone test.

Starting levels (provisional, Q4; one table in `QualityLadder`):

| Step | Drop below (10 s average) | Climb to it at (average) |
|---|---|---|
| 1080p30 | 1.5 Mbps | 3.0 Mbps (5 s) |
| 720p30 | 700 kbps | 1.5 Mbps (5 s) |
| 540p30 | 400 kbps | 900 kbps as SD top (5 s); 1.0 Mbps as FHD floor exit (10 s) |
| 360p30 | 250 kbps | 600 kbps as HD floor exit (10 s) |
| 270p30 | 150 kbps | 400 kbps as SD floor exit (10 s) |
| 144p15 | — | — |

Camera sizes: in HD (720p capture) 360p is an exact 1/2 scale. In FHD (1080p capture) the path uses 1080 / 540 / 270 / 144 only (all exact or via `CameraFloorProcessor`), so 720p and 360p never occur in FHD. Keep the existing `outputSize`; add a unit test that every rung on each mode's path gives the expected size from that mode's capture size.

Q1–Q4 confirmed by the user (2026-11-19): HD still bad at 360p → 144p15; one floor-exit climb allowed; heat ceiling = the mode's "bad" step; the levels above as starting values (calibrate in the phone test).

### Step 9: New ladder (D6) — review points 3 and 4

- [ ] `QualityRung`: add `P360_30` back; keep 1080/720/540/270/144p15.
- [ ] `QualityLadder`: per-mode path (top, bad step, still-bad step for FHD, floor), drop levels, climb levels, floor-exit levels, heat ceiling = bad step. All values in one place, marked provisional.
- [ ] `LadderController`: time-based rolling average windows (10 s drop, 5 s emergency, 5 s top climb, 10 s floor exit); drop one step along the mode path; emergency to floor; climb only to the top or (from the floor) to the bad step; anti-bounce 5 → 10 → 20 s; pause/gap handling unchanged.
- [ ] `CallVideoQuality` / `LadderController.setCeiling`: a ceiling raised by `QualityReason.MODE` moves the rung to the new top; raised by `HEAT` release does not.
- [ ] `VideoOutputController` heat cap uses the new heat ceiling.
- [ ] Tests (rewrite where needed):
  - a 9-of-10 pattern (350 kbps ×9, 451 kbps ×1, repeated) at 720p **does** drop (review point 3);
  - dips shorter than 10 s with a high average don't switch;
  - FHD: 1080p → 540p → 270p → 144p; HD: 720p → 360p → 144p; SD: 540p → 270p → 144p;
  - emergency: < 120 kbps for 5 s → 144p15 from 1080p in one switch;
  - climb from any step straight to the top at the top's level; no intermediate climbs except the floor exit;
  - floor exit goes to the bad step only, after 10 s;
  - FHD confirmed after the HD fallback → 1080p at once (review point 4); heat release climbs normally;
  - heat ceilings FHD 540p / HD 360p / SD 270p;
  - anti-bounce 5 → 10 → 20 s and the 60 s reset;
  - rung sizes per mode capture size.
- [ ] Debug test controls: `rung=360p30` must parse.
- [ ] `CALL_QUALITY` log and diagnostics "Camera target" still show mode, rung, reason, climb wait.

### Step 10: Back when Picture-in-Picture is refused — review point 2

- [ ] `MainActivity.enterCallPictureInPicture()` returns whether PiP was entered (`enterPictureInPictureMode(params)` returns a Boolean; also false on exception or API < 26).
- [ ] Back during a call: if PiP was not entered, call `moveTaskToBack(true)`. Applies to every call, sharing or not. Home (`onUserLeaveHint`) needs no fallback; the app is already leaving.
- [ ] Unit test if the back logic is testable on the host; otherwise note it for the phone check (turn PiP off for the app in Android settings, press Back in a call → app goes to background, call continues).

### Step 11: Camera loss while the self-view is expanded — review point 5

- [ ] Move the "swap back first" rule from `MainActivity.toggleCamera` so it applies to every camera-off path, including `AppGraph.onCameraLost`: when the camera turns off while `isLocalVideoExpanded`, reset the swap and reattach sinks so the peer is back in the full-screen view. Simplest: when rendering `InCall` with `isCameraOff` and `isLocalVideoExpanded`, clear the expansion and reattach (one place, covers all paths).
- [ ] Test: camera lost while expanded → full-screen view shows the peer, preview hidden.

### Step 12: Docs and verification

- [ ] `DESIGN.md` §4.3 (new ladder table and rules, known climb risk), §6.2 heat ceilings, §10.6 Back fallback, §8 test targets (count switches per hour and time at each step).
- [ ] `README.md` call-behaviour lines.
- [ ] `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon`: green, lint 0 errors.
- [ ] Report briefly: commits, test/lint results, anything skipped.
- [ ] ⛔ Then ask the user for the phone check (Round 1 checks plus: number of switches in a 20-minute call, time at each step, whether it climbs back after a dip, PiP-refused Back, camera loss while expanded).

Not in this round: review point 1 (screen capture reporting success without a display) is unproven; leave it unless the phone test shows the first-share failure again.

## Round 3 (2026-11-19): tune the ladder for SD and HD

Round 2 (Steps 9–12) is implemented (`e89998c` … `ba8789e`; 331 unit tests pass, lint 0 errors). Phone checks still open.

The user will be in **SD (540p) about 95 % of the time**, otherwise HD (720p). Optimise those two; FHD stays as is (rarely used, untested).

A rough replay of the 32-minute S24 log (one estimate per 10 s) through the Round 2 ladders gave:

| Ladder | Cellular, 24 min | Wi-Fi, 34 min |
|---|---|---|
| SD now (drop 400 / climb 900) | 10 switches, 82 % at 540p | 5 switches, 92 % at 540p |
| SD proposed (drop 300 / climb 800) | 10 switches, 87 % at 540p | 5 switches, 97 % at 540p |
| HD now (drop 700 / climb 1500) | 20 switches, 59 % at 720p | 12 switches, 77 % at 720p |
| HD proposed (drop 450 / climb 1000) | 12 switches, 75 % at 720p | 9 switches, 90 % at 720p |

The logic does not change. Only the levels change, and the drop levels move from the rung to each mode's path, so the same rung (540p) can have a different level in SD (top) and FHD (middle step).

### Decision D7: levels per mode (provisional, calibrate in the phone test)

| Mode | Path | Drop below (10 s avg): top / middle | Climb to top (5 s avg) | Floor exit to middle (10 s avg) |
|---|---|---|---|---|
| **SD** | 540p30 → 270p30 → 144p15 | **300** / 150 kbps | **800 kbps** | 400 kbps |
| **HD** | 720p30 → 360p30 → 144p15 | **450** / 250 kbps | **1.0 Mbps** | 600 kbps |
| FHD | 1080p30 → 540p30 → 270p30 → 144p15 | 1.5 Mbps / 400 / 150 kbps (unchanged) | 3.0 Mbps (unchanged) | 1.0 Mbps (unchanged) |

Unchanged: emergency (< 120 kbps for 5 s → 144p15), anti-bounce 5 → 10 → 20 s with 60 s reset, start at the top, MODE raise jumps to the new top, heat ceiling = the middle step, no QP guard, no probing / no retry safety net.

### Step 13: Per-mode levels

- [ ] `app/src/main/java/com/directvc/media/QualityLadder.kt`:
  - remove `dropKbps` from `QualityRung` (keep `height`, `fps`, `outputSize`);
  - give `Path` its drop levels per rung (e.g. a `Map<QualityRung, Int>` or a list parallel to `descending`) and a `dropKbps(rung)` function; the floor has none;
  - set the D7 values for SD, HD and FHD in the `paths` table. All values in this one place, marked provisional.
- [ ] `app/src/main/java/com/directvc/media/LadderController.kt`: in `nextRung`, use `path.dropKbps(rung)` instead of `rung.dropKbps`. No other logic change.
- [ ] Tests:
  - `QualityLadderTest.kt`: replace the per-rung level check (line ~31) with per-mode checks of every D7 value;
  - `LadderControllerTest.kt`: update the SD/HD numbers; add: SD at 540p holds at a 350 kbps average but drops at 290 kbps; FHD at 540p drops at 390 kbps (different level for the same rung); HD at 720p holds at 500 kbps, drops at 440 kbps; SD climbs 270p → 540p at an 800 kbps 5 s average; HD climbs 360p → 720p at 1.0 Mbps.
  - Keep all other Round 2 tests passing unchanged.
- [ ] `DESIGN.md` §4.3: replace the single "Drop below" row with the per-mode table from D7; mention the levels are tuned for SD/HD and FHD is untested.
- [ ] `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest lintDebug assembleDebug --no-daemon`: green, lint 0 errors.
- [ ] Commit: `fix(media): tune SD and HD ladder levels per mode`.
- [ ] Report briefly: commit, test/lint results.

### Step 14: Phone calibration ⛔ (ask the user first)

- [ ] Debug build on the S24 (`RZCY81J6EBT`) and the second phone; the user starts the calls.
- [ ] One SD call and one HD call on cellular, about 15–20 minutes each; optionally one on Wi-Fi.
- [ ] From `adb logcat -s DirectVC | grep CALL_QUALITY` (one line per second): count switches, time at each rung, whether it climbs back after a dip, and how long it stays at the middle step.
- [ ] Also check the Round 1–2 phone items (self-view shape, no black flash, mirror, PiP while sharing, Back with PiP refused, camera loss while swapped).
- [ ] Report the numbers to the user; any further level change is the user's decision. Then release 2.1.1 only when the user asks.

## Order

Round 1: Step 1 → Step 8 (done, phone checks open).
Round 2: Step 9 → Step 10 → Step 11 → Step 12 (done, phone checks open).
Round 3: Step 13 → Step 14 ⛔.
