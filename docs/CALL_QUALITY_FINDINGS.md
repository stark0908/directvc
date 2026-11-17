# Call Quality Findings (Nov 2026)

What we measured before building the quality ladder ([CALL_QUALITY_LADDER.md](CALL_QUALITY_LADDER.md)), what we learned, which bugs we found, and what we decided.
Test plan: [CALL_QUALITY_PHONE_TESTS.md](CALL_QUALITY_PHONE_TESTS.md). Raw data: `scratch/quality_runs/` (see §12).

---

## 1. Summary

1. **On real phones, WebRTC holds 720p far too long.** When bandwidth drops it keeps 720p and lets QP rise to ~35 (blocky), instead of moving to 540p, which looks cleaner at the same bandwidth.
2. **540p looks as good as 720p on a phone screen** at 600–1500 kbps, and uses ~40 % less upload. Below ~1300 kbps it's clearly the better picture (QP 27–31 vs 34–36).
3. **Lowering fps doesn't pay.** 24 fps saves only ~150 kbps at 720p, and 540p24 needed *more* bandwidth than 540p30. The ladder lowers resolution and keeps 30 fps; 15 fps is used only at the floor.
4. **Each resolution has a sharp cliff.** Just below its limit, QP jumps 3–5 points in one step. That gives clear, measurable thresholds.
5. **Final ladder (720p mode):** 720p30 ≥ 1500 · 540p30 850–1500 · 360p30 550–850 · 270p30 400–550 · 180p30 240–400 · 144p30 160–240 · 144p15 < 160 kbps.
6. **Heat is a bigger limit than bandwidth on the S24.** It reaches MODERATE about 3 minutes into any call, and the app's heat guard then caps it at 24 fps.
7. **Proposed:** three modes (SD 540p / HD 720p / FHD 1080p) that set the top rung, with SD as the likely default.
8. **Bugs:** one app bug fixed (heat guard gave 20 fps instead of 24). Several found and still open: freezes on a good network, caller stuck on "Calling…" after a network change, and `scaleResolutionDownBy` ignored by our WebRTC build.

---

## 2. Setup

| Item | Details |
|---|---|
| Phone 1 | Samsung S24 (SM-S921E), Snapdragon 8 Gen 3, Android 15, serial `RZCY81J6EBT` |
| Phone 2 | vivo I2508 (iQOO), Snapdragon 8 Gen 5, Android 16, serial `10BG2J1RZ7000LU` |
| Codec | H.265 hardware encoder on both (`c2.qti.hevc.encoder`); never fell back to H.264 on phones |
| App | debug build `com.directvc.debug` 2.0.0 (14), branch `quality` |
| Server | Azure signaling server (`wss://…/ws`) |
| Network | same Wi-Fi ("BH3"), direct host↔host path, RTT 5–8 ms, 0 % loss |
| Video source | real front cameras (no test video) |
| Clocks | both phone clocks ~49 s behind the laptop (corrected in the analysis) |

**How bandwidth was limited:** the app's debug send cap (`setBitrate` max), applied on the sending phone. It's a clean limit with **no** loss, delay or jitter. Real bad networks were only tested on emulators (§3).

**Forcing a resolution:** `videoSource.adaptOutputFormat(...)` plus `MAINTAIN_RESOLUTION`. Our WebRTC build ignores `scaleResolutionDownBy` (§10, bug B5).

**Quality signal:** median HEVC QP per step (lower = less compression). For reference: ~22–26 at plenty of bandwidth, ≤ ~32 clean, ≥ ~35 visibly blocky.

---

## 3. Emulator results (2026-11-17)

Two emulators with software HEVC, a looping recorded video, and `tc netem` inside the emulators.

- The software HEVC encoder rejected portrait 720×1280, and WebRTC **silently fell back to H.264**. Fixed for testing by sending landscape frames with rotation.
- The emulators couldn't reach 720p/540p at 30 fps (CPU limited), so their resolution numbers don't transfer to phones.
- `qualityLimitationResolutionChanges` was always 0 in this build.
- **Random throttling (11.7 min, SEED=42; rate 150–3000 kbps, delay 20–150 ms, loss 0–3 %):**
  - median receive fps 29, but ~80 % of the time at 180p, even when the link allowed 1.5–2.8 Mbps;
  - the bandwidth estimate climbs slowly (20–30 s), and 2–3 % loss holds it at ~300–500 kbps;
  - WebRTC didn't step up even at 650 kbps with QP 23–25;
  - ~50 freezes per direction, including a 4 s freeze on a good link;
  - still at 180p 30 s after the throttling ended.

These loss/recovery problems are **not yet checked on phones** (needs the hotspot test, §11).

---

## 4. Phone Test A: today's automatic behaviour (720p, no forcing)

Both phones capped together, 30 s per step, then the cap removed for 60 s. Data: `scratch/quality_runs/phone_testA_2218/` (full table in its `RESULTS.md`).

| Cap (kbps) | S24 sends | vivo sends |
|---|---|---|
| off / 2000 | 720p, QP 25 | 720p, QP 23–24 |
| 1500 – 1300 | 720p, QP 31 | 720p, QP 25–27 |
| 1000 | **540p**, QP 33 | 720p, QP 31 |
| 850 – 260 | 540p, QP 28–31 | 720p, QP 30–32 |
| 180 | **270p**, QP 36 | **360p**, QP 34 |
| back to 720p after the cap is removed | **11 s** | **7 s** |

- WebRTC keeps resolution and lets QP rise; it shrinks only when it can't fit at all. The vivo kept **720p down to 260 kbps**.
- **QP stays flat around 30–31** across a wide bandwidth range. On these phones, QP alone is a rough guide.
- Recovery on a clean link is fast (7–11 s). The emulators' slow recovery came with loss and delay.
- **Freezes on a good link:** the receivers counted 13 and 25 freezes in ~400 s, including at 1000–1300 kbps (bug B2).
- **fps:** the S24 dropped to ~25 fps after ~60 s (heat guard, §8). The vivo sent 20 fps for the whole call (bug B1, now fixed).

---

## 5. Phone Test B: bandwidth needed per rung

The sending phone was locked to a rung (resolution × fps), then the cap stepped down. Sender: **S24 only**. Its heat guard was off during these runs (debug control), so fps only dropped from the phone's own throttling.

### 5.1 Live rated (720p only)

Data: `scratch/quality_runs/phone_testB_s24/`.

- 720p30 clean down to 1300 kbps, artifacts visible at 1100.
- 720p24 clean down to 1400, soft/blocky at 1150.
- The 540p steps in this run were invalid: they were really sent at 720p (bug B5, found here).

### 5.2 Clip runs: all rungs, decided from measured data

Each step: ~6 s to settle, then a 3–4 s recording of the receiving phone's screen. Decided from the traces (QP, bitrate, fps, freezes), not from eye ratings.
Data: `scratch/quality_runs/phone_clips_s24/` (all 10 rungs, phones on a stand, room scene) and `phone_face_s24/` (720p/540p × 30/24/15 fps at the same caps, handheld, face close-up). Combined per-step table: `scratch/quality_runs/ladder_data.csv`.

**The cliff at each rung** (median QP; *cap* = total send including ~32 kbps audio):

| Rung | Last clean cap → QP | Below it → QP |
|---|---|---|
| 720p30 | 1300 → 31.4 | 1100 → 36.0 (face run: 1200 → 34.7) |
| 720p24 | 1300 → 31.2 | 1000 → 34.1 |
| 540p30 | 800 → 32.1 (face run: 600 → 28.0) | not reached |
| 540p24 | 1050 → 30.6 | 950 → 34.0 |
| 360p30 | 500 → 32.0 | 425 → 33.5 |
| 360p24 | 440 → 32.0 | 380 → 33.2 |
| 270p30 | 410 → 30.9 | 360 → 32.9, 310 → 34.9 |
| 180p30 | 260 → 32.1 | 225 → 33.5, 190 → 37.3 |
| 144p30 | 210 → 32.5 | 180 → 35.1 |
| 144p15 | 200 → 29.4 | 160 → 34.8; at 90 the receiver drops to 5 fps |

**Bits per pixel at the threshold** rise as the picture shrinks, matching the ladder doc's §5 model: 720p ≈ 0.039 · 540p ≈ 0.042 · 360p ≈ 0.058 · 270p ≈ 0.075 · 180p ≈ 0.087 · 144p ≈ 0.095.

### 5.3 Same bandwidth, different rungs (face run)

| Cap | 720p30 QP | 540p30 QP | 720p24 QP | 540p24 QP | 720p15 QP | 540p15 QP |
|---|---|---|---|---|---|---|
| 1200 | 34.7 | **26.6** | 24.0 | 25.6 | 27.1 | 28.0 |
| 1000 | 35.7 | **26.7** | 25.6 | 29.7 | 29.9 | 33.4 |
| 800 | 34.1 | **27.9** | 32.3 | 31.9 | 29.5 | 29.8 |
| 600 | 35.3 | **28.0** | 29.1 | 28.8 | 35.6 | 32.9 |

- **540p30 beats 720p30 below ~1300 kbps.** Above that, both sit at QP ~30–31 and 720p's extra pixels win.
- **By eye: no visible difference between 720p and 540p** at 600–1500 kbps on a phone screen. Lighting changes mattered more than resolution.
- Results between steps are noisy (handheld, light changing, 4–7 samples per step). The 24 fps rows in particular swing from step to step.

### 5.4 Why the 24 fps and 15 fps rungs are dropped

- 720p24 saves only ~150–200 kbps over 720p30.
- 540p24 needed *more* than 540p30 in the clip run (QP 34.0 at 950).
- 360p24 saves only ~50–70 kbps over 360p30.
- 720p15 and 540p15 are clean at ~800, the same as 540p30, but with half the motion.
- In every case, the next lower 30 fps rung is the better choice. 15 fps helps only at the very bottom: at ~130 kbps, 144p15 is QP 34.9 vs 144p30's 37.3.

---

## 6. Final ladder (decided 2026-11-18)

720p (HD) mode; estimated upload per direction, audio included.

| Estimated upload | Quality | Measured clean need |
|---|---|---|
| **≥ 1500 kbps** | **720p30** | 1300 static scene; > 1200 with motion |
| 850 – 1500 | 540p30 | ~800 |
| 550 – 850 | 360p30 | ~500 |
| 400 – 550 | 270p30 | ~410 |
| 240 – 400 | 180p30 | ~260 |
| 160 – 240 | 144p30 | ~210 |
| **< 160** | **144p15** (floor; video is never turned off) | ≤ 200 clean; degrades gracefully below |

- **30 fps on every rung except the floor.** When bandwidth drops, the ladder lowers resolution, not fps.
- Each band starts 5–15 % above its rung's clean need, because the estimate fluctuates.
- 1080p (FHD) wasn't tested; the v1 numbers stay for now.
- Switching rules (how fast to step down/up, hysteresis) still need loss/jitter data from the hotspot test (§11).
- **Implementation note:** the ladder must change resolution with `videoSource.adaptOutputFormat`, not `scaleResolutionDownBy` (bug B5).

---

## 7. Proposed: SD / HD / FHD modes

Each mode sets the **top** rung; below it, all modes share the ladder in §6.

| Mode | Top quality | Clean need | Max upload |
|---|---|---|---|
| **SD** (new) | 540p30 | ~850 kbps | ~1.5 Mbps |
| HD | 720p30 | ~1500 kbps | 2.5 Mbps (today) |
| FHD | 1080p30 | ~2.6–3 Mbps (v1 estimate, untested) | 6 Mbps (today) |

- Why SD: 540p looked the same as 720p on a phone, needs ~40 % less upload, and means less encoder work, so less heat.
- SD's max of ~1.5 Mbps: a still face stops improving around 800 kbps (QP ~27). A busy scene still improves up to 1500 (QP 31 → 28). Past that, extra bits only cost data and heat.
- **Shared choice:** today FHD is used only when both phones choose it (`AppGraph.evaluateVideoQualityMode`). With three modes, the lower choice of the two wins.
- Work: the setting goes from a boolean to SD/HD/FHD (keeping old saved values), a third button in the quality sheet, a `"540p"` value in the `quality_pref` data-channel message (backward compatible), and the engine change. Best built as the first step of the ladder, since mode, heat guard and ladder all need one place that sets the output size.
- **Open decision:** which mode is the default (SD suggested).

---

## 8. Heat

| | S24 | vivo |
|---|---|---|
| Skin thresholds (LIGHT / MODERATE) | 36 °C / 38 °C | 37 °C / 39 °C |
| During calls | LIGHT at start, **MODERATE after ~3 min**, SEVERE (42 °C) during long tests | LIGHT within seconds, MODERATE later |
| Effect | app heat guard caps at 24 fps from ~60 s into the call | heat guard fired ~8 s into the call |

- The app's heat guard (`ThermalMonitor`) fires at MODERATE **or** when the predicted headroom is ≥ 0.85. A warm phone crosses 0.85 almost at once, so in practice **S24 users rarely get 30 fps**.
- It releases only when the headroom falls into a narrow band (`0.01..0.70`, `ThermalMonitor.kt:104`). Suspected: it can stay on long after the phone cools (not confirmed).
- During clip runs the S24 sat at SEVERE and still sent the forced rungs at ~25–30 fps. Compression quality at a given bitrate didn't visibly suffer.
- **Open decision:** what the heat guard should do (threshold, and whether to lower resolution, e.g. to SD, before lowering fps).

---

## 9. Other observations

- **The two phones behave alike as encoders** (same Qualcomm HEVC family). Where both were measured (Test A), the vivo held resolution longer. Only the S24 was measured per rung.
- **Each pause in the cap steps showed the estimate dropping fast and climbing back in 7–11 s** on a clean link.
- **Clip recordings** (`adb screenrecord` on the receiver) work for blind comparison once FLAG_SECURE is off. The received video appears rotated when the phones lie sideways.
- **S24 upload dropped to ~300 kbps** at one point late in the session (720p forced), with ~4 % loss. The cause wasn't found (heat or Wi-Fi).

---

## 10. Bugs

### Fixed in the app

| # | Bug | Fix | Verified |
|---|---|---|---|
| B1 | **Heat guard gave 20 fps instead of 24.** It restarted the camera at 24 fps; the vivo camera has no clean 24 fps range and fell back to `[5:20]` → 20 fps. | Camera stays at 30 fps; frames are dropped to the target fps with `adaptOutputFormat` (`WebRtcEngine.applyThermalMitigation`). The camera is restarted only when the size changes. | vivo: camera stayed `[5:30]`, 30 fps at start, exactly 24 after the guard fired. Installed on the vivo only. |

### Found, still open

| # | Bug | Cause (known or suspected) | Plan |
|---|---|---|---|
| B2 | **Freezes on a good network:** 13–25 per ~7 min in Test A, even at 1000–1300 kbps, 0 % loss, and right after the cap was lifted. | Unknown; maybe keyframe bursts hitting the cap, or resolution switches. | Investigate. |
| B3 | **Caller stuck on "Calling…" after the other phone's network changed** (other phone's Wi-Fi off, then mobile data on). | The call request is sent once; the server doesn't queue for an absent phone; a dead connection is noticed only at the next ping (≤ ~25 s); when the peer comes back, the caller doesn't resend (`AppGraph.onPeerPresent` ignores an outgoing call). | Resend the request when the peer comes back during "Calling…". With Test C. |
| B4 | **The other phone showed "Waiting for the other person…"** after reconnecting, until the caller ended the call. | Not found; a presence message lost or out of order around the reconnect. vivo logs saved. | Reproduce with logs. |
| B5 | **`scaleResolutionDownBy` is ignored** by our `libwebrtc.aar`. The setting is accepted (fps changes in the same call work), but the resolution stays. | Library behaviour. | The ladder uses `adaptOutputFormat`. |
| B6 | **`qualityLimitationResolutionChanges` is always 0** (emulators). | Library behaviour. | Count switches from `frameWidth` instead. |
| B7 | **Heat guard fires very early** (headroom ≥ 0.85) and may not release after cooling. | Design of `ThermalMonitor`. | Heat decision (§8). |
| B8 | **Emulators: software HEVC rejects portrait, and WebRTC falls back to H.264 silently.** | Encoder limitation; the fallback raises no error. | Phones unaffected. Consider logging codec fallbacks. |
| B9 | *(debug tool)* Turning the heat guard off after forcing a resolution resets it to 720p. | The heat restore runs after the test override (order in `AppGraph`). | 2-line reorder; pending. |

---

## 11. Not done yet

- **Random throttling on phones** (loss, delay, sudden drops). Needs a laptop hotspot with an Ethernet uplink and sudo for `tc`. This tunes the switching rules.
- **Test C:** Wi-Fi ↔ mobile data switching (together with B3/B4).
- **vivo per-rung measurement**, to confirm the S24 thresholds on a second phone.
- **1080p (FHD)** thresholds.
- **Heat guard redesign** (§8) and the **default mode** (§7).

---

## 12. Test tools and data

### Tools (debug builds only; release unchanged)

| Tool | Purpose |
|---|---|
| `app/.../diag/QualityTest.kt` | per-second CSV trace during calls (`files/quality_traces/`), and test controls read from `files/quality_test.conf`: `cap_kbps`, `scale`, `fps`, `label`, `thermal=off` |
| `app/.../diag/LoopingFileCapturer.kt` | plays a looping video file instead of the camera (emulators) |
| `CallDiagnosticsCollector` additions | quality-limit reason, QP, video/target bitrate, sent loss, NACK/PLI, network/candidate types |
| `scripts/quality/qt.sh` | push a video, set controls, `netem` (emulators), pull traces, mark events |
| `scripts/quality/test_a.sh` | Test A: step a cap on several phones together |
| `scripts/quality/test_b.sh` | Test B with live 1/2/3 ratings in the terminal |
| `scripts/quality/test_clips.sh` | Test B with screen-recorded clips of the receiver (`CAPS_ALL` for same-cap comparisons) |
| `scripts/quality/random_net.sh` | random `netem` throttling (emulators/rooted) |
| `scripts/quality/summarize.py`, `report.py` | per-step medians and Test A/B reports |
| `scripts/quality/make_rating_page.py`, `make_compare_page.py` | local pages to rate clips and compare rungs side by side |
| `MainActivity` | FLAG_SECURE off in debug builds, so the receiver's screen can be recorded |

### Data (`scratch/quality_runs/`)

| Folder / file | Contents |
|---|---|
| `emu_testA_app_0133/`, `emu_random_0204/` | emulator Test A and random throttling |
| `phone_testA_2218/` | phone Test A, with `RESULTS.md` |
| `phone_testB_s24/` | live-rated 720p30/24 (540p steps there are invalid) |
| `phone_clips_s24/` | 60 clips, all rungs, plus traces and eye ratings |
| `phone_clips_vivo/` | 12 clips, vivo sending (run stopped early) |
| `phone_face_s24/` | 30 clips, 720p vs 540p × 30/24/15 fps |
| `vivo_dump_20261117_2340/` | everything copied from the vivo: app log, traces, logcat, camera and thermal info |
| `ladder_data.csv`, `LADDER_DECISION.md` | combined per-step metrics and the ladder decision |
