# Call Quality: Implementation Checklist

Branch: `quality`. Source of the numbers: `CALL_QUALITY_FINDINGS.md`, `CALL_QUALITY_LADDER.md`.
Build + unit tests after every step: `./gradlew -q assembleDebug testDebugUnitTest`.
One commit per step.

Order rule: pure logic first (fully unit-testable), wiring after, phone checks last.

Checked items have been implemented or covered by the listed tests. At `07c978b`, the debug build and 310 unit tests passed. The four screenshot tests passed separately at `a95b299`. [R5–R8](#code-review-findings) and [phone verification](#step-10-phone-verification-s24--one-more-phone) are deferred.

---

## Step 1: Small independent fixes (§8)

- [x] 1.1 `setBitrate` start point only at call start, with a per-mode start value
      (SD ≤ 1.5 Mbps). Every later call passes `null`, including mode changes and screen share start and stop.
      Screen share then ramps from the measured speed instead of jumping to 4 Mbps (text may be soft for a few seconds).
- [x] 1.2 `iceConnectionReceivingTimeout` 5000 → 2500 (`CallIceConfig.kt`).
- [x] 1.3 Move both values into `VideoConfig` / a config constant, so tests can read them.

Tests
- [x] Unit: `BitrateBounds.start(mode)` returns `(min, start, max)`, start inside the mode's cap. One test per mode.
- [x] Unit: `BitrateBounds.update(mode)` and the screen share bounds return a `null` start.
- [x] Unit: the ICE config builder sets the receiving timeout to 2500.

## Step 2: Quality mode model (SD / HD / FHD)

- [x] 2.1 `enum class VideoQualityMode { SD, HD, FHD }` with the top rung and bitrate cap:
      SD = 540p30, ~1.5 Mbps · HD = 720p30, 2.5 Mbps · FHD = 1080p30, 6 Mbps.
- [x] 2.2 Storage: `getVideoQualityMode()` / `setVideoQualityMode()`.
      Migrate the old boolean: `hd=true` → FHD, `hd=false` → the default mode (Q1).
- [x] 2.3 Protocol: `quality_pref` accepts `"540p" | "720p" | "1080p"`. Unknown or missing value → `"720p"`.
- [x] 2.4 Negotiation: effective mode = `min(local, remote)` (the lower choice wins).
      Before the remote value arrives, use `min(local, HD)`.

Tests
- [x] Unit `BitrateBoundsTest`: the caps and top rung height of each mode.
- [x] Unit: the migration from the old boolean, for both values and when the setting is missing.
- [x] Unit `DataChannelController`: send and parse all three values, including an unknown value and a missing field.
- [x] Unit: the negotiation table (3×3 combinations, plus "remote not known yet").

## Step 3: Ladder table (pure)

- [x] 3.1 `QualityLadder`: the rungs and upload thresholds (kbps, total upload including audio):
      720p30 ≥1500 · 540p30 850–1500 · 360p30 550–850 · 270p30 400–550 · 180p30 240–400 · 144p30 160–240 · 144p15 <160.
      FHD adds 1080p30 above 720p30. Its threshold is an estimate (Q4).
- [x] 3.2 `rungFor(kbps, mode)`: the highest rung whose threshold fits, capped by the mode's top rung.
- [x] 3.3 Compute the requested output size from the camera size (720p or 1080p capture), with even dimensions in both orientations.

Tests
- [x] Unit `QualityLadderTest`: every threshold edge (1499/1500, 849/850, …, 159/160), 0 kbps → 144p15.
- [x] Unit: the mode cap (SD never above 540p, HD never above 720p).
- [x] Unit: the output size from a 720p and a 1080p camera, landscape and portrait, every rung even.

## Step 4: Ladder controller (pure state machine, fake clock)

Input once per second: `upload kbps` (`availableOutgoingBitrate`), `avg QP`, `connected?`. Output: the target rung.

- [x] 4.1 Drop: 3 s in a row below the current rung's threshold → jump straight to `rungFor(3 s average)`.
- [x] 4.2 Climb: 3 s steady → go one rung *below* what the bandwidth supports, then up one step per 3 s. An interruption resets the cautious climb window (R3).
- [x] 4.3 Anti-bounce: a drop within 30 s of a climb doubles the climb wait (3 → 6 → 12 s, max).
      60 s with no drop resets it to 3 s.
- [x] 4.4 QP guard: average QP ≥ 36 for 5 s → down one rung, even if bandwidth says it's fine (Q5).
      Skip it when QP isn't reported (-1). The dropped rung is blocked for 30 s (no climb back).
- [x] 4.5 While reconnecting or with no stats: hold the rung. No timers advance.
- [x] 4.6 The ceiling changes (mode or heat): apply it at once, downward. Upward follows the climb rules.

Tests (`LadderControllerTest`, a fake clock, scripted sample lists)
- [x] 1–2 s dip → no change. 3 s dip → one direct jump (720p at 500 kbps → 270p30; at 550 → 360p30; at 549 → 270p30).
- [x] Recovery 360p → 2.5 Mbps: 540p30 at +3 s, 720p30 at +6 s (the table in §7).
- [x] Recovery to only 1.0 Mbps: 360p30, then 540p30, then stays.
- [x] Anti-bounce: climb then drop within 30 s → the next climb waits 6 s, then 12 s; 60 s calm → 3 s.
- [x] QP guard: QP 36 for 5 s at good bandwidth → one rung down. QP 36 for 4 s → nothing. QP -1 → ignored.
- [x] QP guard block: no climb back to the dropped rung for 30 s; allowed after.
- [x] Reconnect: samples missing for 10 s → rung unchanged, and no climb right after.
- [x] The ceiling drops mid-climb → clamped at once.
- [x] The ladder decision never goes below the 144p15 rung. Phone verification tracks actual encoded dimensions.
- [x] Noisy random input (seeded) → never more than one climb per 3 s.
- [x] Interrupted recovery restarts the cautious climb window (R3).

## Step 5: One owner of the video output

- [x] 5.1 `VideoOutputController`: final rung = `min(mode top, heat cap, ladder rung)`. It is the only code that calls
      `adaptOutputFormat(w, h, fps)` and sets `MAINTAIN_RESOLUTION` + `maxFramerate`.
- [x] 5.2 The camera restarts (`changeCaptureFormat`) only on an HD/SD ↔ FHD change. Network and heat never restart it.
- [x] 5.3 Send only on a change (no repeated calls with the same size). Request a keyframe *after* the new size is applied.
- [x] 5.4 Remove the old paths: the `applyThermalMitigation` camera change, and the size changes inside `setVideoQualityMode`.
- [x] 5.5 Send exact 144p frames to the encoder at both floor rungs and keep `MAINTAIN_RESOLUTION`. Phone verification checks the encoded output (R1).

Tests
- [x] Unit with a fake `VideoSink` interface (records calls): the min() combination for each of mode × heat × ladder.
- [x] Unit: no duplicate `adaptOutputFormat` calls for the same result.
- [x] Unit: the camera restart is called only on a crossing between SD/HD and FHD.
- [x] Unit: the heat on → off → on sequence restores the right rung (the B9 class of bug).
- [x] Unit: the floor processor produces 256×144 or 144×256 and honors frames dropped for FPS control (R1).
- [x] Unit: rejected bitrate and sender updates retry independently and the startup hint is sent once (R2).
- [x] Unit: screen share starts and rotates using the selected encoder format (R4).

## Step 6: Heat limit through the owner

- [x] 6.1 The heat cap becomes a ceiling on the owner (no camera restart, no fps request to the camera). This replaces the
      B1 20 fps path (Q2).
- [x] 6.2 Trigger at SEVERE, release at MODERATE or lower. Cap = one rung below the current top, 30 fps (Q3, B7).
      Drop the headroom ≥ 0.85 trigger, or move it to match SEVERE.

Tests
- [x] Unit `ThermalMonitorTest`: MODERATE → no trigger; SEVERE → trigger; SEVERE → MODERATE → release; LIGHT ↔ MODERATE flapping → nothing.
- [x] Unit: a heat event → the owner gets the ceiling; release → the ceiling is lifted, and the ladder climbs by its rules.

## Step 7: Wire into the call

- [x] 7.1 The stats loop feeds `LadderController` once per second (upload kbps, QP, connected).
- [x] 7.2 The mode from the settings sheet: three choices SD / HD / FHD (Q6). Sent over `quality_pref`; re-evaluated on receive.
- [x] 7.3 Debug test controls (cap / force resolution) go through the owner too, so they can't fight the ladder.
- [x] 7.4 Diagnostics: show `mode`, `rung`, `reason` (net / heat / qp / mode) and the climb wait.

Tests
- [x] Unit `CallDiagnosticsCollectorTest`: the new fields.
- [x] Unit `AppPresenterTest` / `MainActivityMediaTest`: the sheet shows three options and stores the choice.
- [x] Unit: AppGraph passes a received `quality_pref` into the negotiation and then into the owner (a fake engine).

## Step 8: Network handover checks (§8 #4, #5)

- [x] Log cellular standby availability, selected ICE paths, successful backup pairs, and decoded video gaps.
- [ ] 8.1 Check that mobile data produces a backup candidate pair while on Wi-Fi (read the logs from a call).
- [ ] 8.2 Measure native ICE handover on an Android network change. If the phone traces show that a restart is needed and the existing recovery path reacts too late, route the network event through `RecoveryCoordinator`.

Tests
- [x] `IceDiagnosticsTest` distinguishes selected cellular paths from successful standby pairs.
- [ ] If a callback fallback is needed, verify that successive network events share one restart through `RecoveryCoordinator`.
- [ ] Phone: Wi-Fi off during a call → video back in < 3 s, logged.

## Step 9: Docs

- [x] 9.1 `CALL_QUALITY_LADDER.md`: the measured ladder, no 24 fps rungs, `adaptOutputFormat` instead of
      `scaleResolutionDownBy`, the modes.
- [x] 9.2 `CALL_QUALITY_FINDINGS.md`: B1 fixed only on `quality-debug`; this branch replaces it with Step 6.

## Step 10: Phone verification (S24 + one more phone)

Deferred. Use the [phone verification procedure](CALL_QUALITY_PHONE_TESTS.md) when both devices are available.

- [ ] 10.1 Rerun Test A with the ladder on: the steps match the table, no 24 fps, recovery times logged. Check encoded dimensions at both 144p rungs in portrait and landscape.
- [ ] 10.2 SD / HD / FHD on each side: the lower mode wins, no camera restart except at FHD.
- [ ] 10.3 Heat: force the heat cap → no freeze, the rung drops, fps stays 30.
- [ ] 10.4 Wi-Fi off / on mid-call (Step 8).
- [ ] 10.5 Throttle test (Ethernet + `tc`, needs sudo) to tune the 3 s / 30 s / 60 s timers.

## Code review findings

- [x] **R1 · High · Enforce the 144p output floor.** Historical S24 traces showed 240×132 because `adaptOutputFormat` can round down. The camera floor processor now sizes frames to 256×144 or 144×256 before encoding and preserves WebRTC's FPS drops. Encoded output verification remains in 10.1. Commit `32d2101`. [Camera floor processor](../app/src/main/java/com/directvc/media/CameraFloorProcessor.kt) · [S24 trace](../scratch/quality_runs/ladder_data.csv#L62)
- [x] **R2 · Medium · Handle rejected sender updates.** The output controller records the bitrate limits and sender parameters separately when WebRTC accepts them. Failed updates retry without a second startup hint. Commit `2ca4261`. [Profile cache](../app/src/main/java/com/directvc/media/VideoOutputController.kt)
- [x] **R3 · Medium · Restart the cautious climb after an interruption.** Falling back to the current rung clears the cautious window. The regression test checks the 360p → 1 Mbps → 550 kbps → 1 Mbps sequence. Commit `6432955`. [Ladder controller](../app/src/main/java/com/directvc/media/LadderController.kt#L89)
- [x] **R4 · Medium · Keep the codec-safe screen share format after rotation.** Startup and rotation use the same selector and pass the selected dimensions to both the capturer and output controller. Commit `07c978b`. [Engine screen share path](../app/src/main/java/com/directvc/call/WebRtcEngine.kt#L596)

R5–R8 are deferred.

- [ ] **R5 · Medium · Not fixing now · Climb may stall after a real drop.** The ladder climbs on `availableOutgoingBitrate`. WebRTC only raises that estimate to about 1.5× what is actually sent, and no probing field trial is enabled. At a low rung the phone sends little, so recovery may crawl one rung at a time or stop.
      Test: real network limit (laptop hotspot + `tc`, 150 kbit for 30 s, then lift), timing 144p → top rung from the `CALL_QUALITY` log. Not the debug `cap_kbps`: raising the max back triggers a WebRTC probe and hides the problem. Fine if < ~15 s.
      Fix if needed: (1) enable WebRTC ALR probing via `setFieldTrials` (check the custom `libwebrtc.aar` supports it and that probes appear in the logs), else (2) the ladder tries one rung up when the estimate ≈ the send rate, backing off on loss/QP. Cost: little data, CPU and heat; possible short stutters on weak links.
- [ ] **R6 · Low · Cipher check moved off the stats thread.** The media cipher verification in `WebRtcEngine.kt` now runs inside `handler.post`. Not part of the plan; it touches security code. Review and cover it with a test.
- [ ] **R7 · Low · Late stats replies pause the ladder.** A `getStats` reply that arrives after the next 1 s tick is dropped and pauses the ladder. On a slow phone the ladder could keep pausing and never react.
- [ ] **R8 · Low · Debug only · Test controls read from disk every second on the main thread.** `CameraQualityTestControls.read` runs in the stats tick.
- [ ] **R9 · Medium · FHD only · Lower rungs land at the wrong size from a 1080p camera.** WebRTC's source adapter only scales by fixed steps (3/4, 1/2, 3/8, 1/4, 3/16, 1/8) and picks the nearest step at or below the request. From a 720p camera every rung is a clean step except 144p (the R1 case: 240×132 on the S24). From 1080p: 720p → 540p, 360p → 270p, 180p → 135p, so one FHD drop goes straight to 540p. Inferred from the adapter behaviour and the 144p trace; FHD was never phone-tested.
      Fix: use the R1 exact-size processor for every rung that is not a clean step, not only 144p. Test: unit test for the step check per camera size; phone check of `tx_res` in FHD at each rung.
- [ ] **R10 · Info · Emulator only · 13 s freeze after the emulator climbed to 360p (2026-11-18 test).** Small loss broke the reference chain; the S24 watchdog requested keyframes, but the emulator's software encoder (`c2.android.hevc.encoder`) rejects `request-sync-frame` (`BAD_INDEX`) and only sends a keyframe on encoder restart. Video resumed when it dropped to 180p. Phones' hardware encoders honour keyframe requests, so no app change. Avoid judging freezes from emulator-sent video.
- [ ] **R11 · Low · Idea · Receiver gap on every resolution change.** WebRTC's `AndroidVideoDecoder` releases and recreates the hardware decoder on each size change (~100–300 ms without frames), on top of the sender's encoder restart and large keyframe (send fps dips to ~24 for that second). Keeping the decoder alive (adaptive playback with a max size) needs a libwebrtc patch or a forked decoder class, a per-device support check with fallback, and more decoder memory; the sender-side jump remains. Not worth it now; reconsider together with R5 if the library is rebuilt.

---

## Decisions (2026-11-18)

- Q1 Default mode: **SD**. Migration: old `hd=true` → FHD, `hd=false` → SD.
- Q2 Heat path: **Option A**. Heat only lowers the rung through the owner; the camera stays at 30 fps. The B1 path is removed.
- Q3 Heat guard: trigger at **SEVERE**, release when back at **MODERATE** or lower. On trigger: one rung down, 30 fps kept.
- Q4 FHD threshold: **≥ 3.0 Mbps** to start, tune later.
- Q5 QP guard: **yes**. QP ≥ 36 for 5 s → one rung down; ignored when QP isn't reported; that rung is blocked for 30 s.
- Q6 Mode picker: settings sheet only, like today.
- Q7 HD cap: keep **2.5 Mbps**.
- Q8 B2/B3/B4/B9: **not** part of this branch.
- 500 kbps → 270p30 (the measured table wins; the old §7 example said 360p30).
- Both apps will be updated, so no compatibility code for old versions. An old app would read "540p" as "720p".
- `setBitrate` start point only at call start; `null` on every later call (see 1.1).
