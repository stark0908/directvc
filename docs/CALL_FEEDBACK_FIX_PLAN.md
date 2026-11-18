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

## Order

Step 1 (user priority) → Step 2 → Step 3 → Step 4 → Step 5 → Step 6 → Step 7 → Step 8.
