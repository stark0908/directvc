# Phone Test Plan: Call Quality (Tests A, B, optional random throttling)

## Verification on the `quality` branch

Use the same debug APK on an S24 and a second phone. Authorize USB debugging on both, keep mobile data available for the handover run, and verify they can place a direct call. Use Developer Diagnostics to see the negotiated camera target alongside actual sending and receiving stats.

For each device, start a trace before placing the call.

```sh
adb -s "$serial" logcat -v epoch -s DirectVC:D | rg --line-buffered 'CALL_QUALITY|HANDOVER|ICE_|RECOVERY' > "quality-$serial.log"
```

Write debug controls to the device app's private directory. This example applies a 500 kbps cap.

```sh
printf '%s\n' 'cap_kbps=500' | adb -s "$serial" shell -T run-as com.directvc.debug tee files/quality_test.conf
```

Use `rung=540p30` for a forced rung, `thermal=on` to force the cap, or `thermal=off` to suppress the thermal limit during isolated bandwidth tests. Use one setting per line. Write an empty file to clear the controls.

```sh
printf '' | adb -s "$serial" shell -T run-as com.directvc.debug tee files/quality_test.conf
```

| Check | Procedure and evidence |
|---|---|
| Test A | Select HD on both phones. Sweep `cap_kbps` through 2000, 1499, 849, 549, 399, 239, and 159. Wait for three valid estimates below each current rung's threshold and confirm the requested rung and actual encoded size. Clear the cap and record the climb. Compare any later QP transitions separately. |
| Modes | Start with different preferences on the phones and check that the lower mode wins while the drawer shows each local setting. Try FHD on both and observe the 3 Mbps threshold. Check portrait, landscape, and a screen share round trip. |
| Heat | With bandwidth sufficient for the current top rung, apply `thermal=on`. Confirm one lower rung at a 30 fps target, with no camera restart. Clear the override and confirm the rung climbs after fresh samples. Record actual FPS and video gaps. |
| Handover | During a Wi-Fi call, wait for `CELLULAR_STANDBY_AVAILABLE` if the Wi-Fi signal is weak. Check `ICE_PATH` for Wi-Fi selected with a nonzero `succeeded_backups`. Turn Wi-Fi off on one phone, then back on. Compare the default network event, selected ICE path, `RECOVERY` events, and the receiver's `REMOTE_VIDEO_RESUMED` event. Repeat in the opposite direction. The target is video back in under 3 s. |
| Real throttling | Clear app controls and shape the Ethernet uplink of the test hotspot with `tc` on the operator's test interface. Compare the raw WebRTC estimate, rung transitions, and video gaps. Use repeated dips and recoveries to check the climb backoff and 60 s reset. |

The debug app cap also limits the ladder's input, which makes it useful for checking threshold behavior. The Ethernet run measures behavior driven by WebRTC's estimate on the constrained path. Phone results for the `quality` branch are pending.

## Historical measurement procedure on `quality-debug`

**Goal:** real numbers for the ladder in [CALL_QUALITY_LADDER.md](CALL_QUALITY_LADDER.md) §6–7, from real phones with hardware H.265.
**Phones:** S24 (**Phone 1**) ↔ Snapdragon 8 Gen 5 phone (**Phone 2**). Each direction measures the *sending* phone's encoder.
**Video source:** the real front camera (no test video).
**Not in this round:** Test C (Wi-Fi → mobile data), FHD/1080p.
**Total time:** ~20 min prep, ~8 min Test A, ~35 min Test B, optional ~15 min random throttling.

---

## 1. Prep (before the call)

### 1.1 Code and scripts (I do this, then you review)

| # | Change | Why |
|---|---|---|
| 1 | Debug-only: when a resolution is forced (`scale=`), also set `MAINTAIN_RESOLUTION` | Otherwise WebRTC still shrinks the picture under the cap and Test B measures the wrong size. Restored when the control is turned off. |
| 2 | `scripts/quality/test_b.sh`: interactive Test B runner | Runs the steps, shows the current step in your terminal, and records your 1/2/3 rating with a timestamp. |
| 3 | `scripts/quality/report.py`: Test A + B report | Turns the traces and ratings into the threshold table for §6. |

Nothing changes in release builds.

### 1.2 Phones (you)

1. On both phones, turn on **Developer options → USB debugging**.
2. Connect **both phones to the laptop by USB** at the same time and accept the "Allow USB debugging" prompt on each.
3. Put both phones on **stands** with the front camera facing a person or a busy scene (not a blank wall), under **steady lighting**.
4. Connect both phones to the **same Wi-Fi**, keep them **charging**, and let them cool down if they're warm.
5. Turn off battery saver and leave the screens on.

### 1.3 Install and pair (together)

1. I install the debug build (`com.directvc.debug`) on both phones. It sits next to your normal app and doesn't replace it.
2. I check that no test video is left on the phones, so the camera is used.
3. Pair both phones using your own signaling server address (for example, `wss://signaling.example.com/ws`).
   - ⚠ First check how many pairs the server allows. If it holds one pair, pairing the phones replaces the emulators (or the reverse).
4. Run a 30 s check call. I confirm H.265 hardware on both sides, 720p30, and that the per-second trace is being written.

---

## 2. Test A: automatic behaviour at 720p (~8 min)

**Question:** with today's app, does the hardware encoder hold 720p30, when does WebRTC step down on its own, and how fast does it climb back?

**Setup:** normal HD call, no forced resolution or fps.

**Steps:** both phones get the same **send cap** at the same time (`scripts/quality/test_a.sh app`), 30 s per step:

```
off → 2000 → 1500 → 1300 → 1000 → 850 → 600 → 500 → 410 → 260 → 180 kbps → off (60 s)
```

**What you do:** nothing; just keep the phones in front of the camera. I run it.

**What I report (per phone as sender):**

| Measure | From the trace |
|---|---|
| Resolution and fps at each step | `tx_res`, `tx_fps` |
| Step where 720p was first dropped, and to what | resolution column |
| QP at each step (picture quality) | `qp` |
| Why it was limited | `limit` (bandwidth / cpu) |
| Freezes and fps seen by the other phone | `rx_freezes`, `rx_fps` |
| Time to climb back to 720p after the cap is removed | resolution over time |
| Thermal state | `thermal` |

**Decides:** whether WebRTC's own scaling is usable at 720p on real hardware (ladder §9 "Outcomes"), and the QP range for a clean 720p.

---

## 3. Test B: bandwidth needed for each quality (~35 min)

**Question:** for each rung (resolution × fps), what is the lowest send bandwidth that still looks clean?

### 3.1 How one rung is measured

1. I lock the rung on the **sending** phone (forced resolution + fps cap).
2. **10 s warm-up** with no cap (not rated).
3. The cap then goes down through 6 steps, **20 s each**, from high to low.
4. During each step, you watch the **receiving** phone and press a key in the terminal:
   - `1` = clean
   - `2` = slightly soft or blocky in motion
   - `3` = clearly blocky or smeared
5. The script records your rating, the median QP, the actual video bitrate and fps for each step.

**Threshold for a rung** = the lowest step still rated `1` whose QP is in the clean range (from Test A).

### 3.2 Rungs and cap steps (kbps, total send including ~100 kbps audio)

Centred on the v1 guesses in ladder §6, from about 1.6× down to about 0.7×.

| Rung | Scale | fps | Cap steps (kbps) |
|---|---|---|---|
| 720p30 | 1 | 30 | 2500 · 2000 · 1700 · 1500 · 1300 · 1100 |
| 720p24 | 1 | 24 | 2000 · 1600 · 1400 · 1300 · 1150 · 1000 |
| 540p30 | 1.333 | 30 | 1500 · 1250 · 1100 · 1000 · 900 · 800 |
| 540p24 | 1.333 | 24 | 1250 · 1050 · 950 · 850 · 750 · 650 |
| 360p30 | 2 | 30 | 900 · 750 · 650 · 575 · 500 · 425 |
| 360p24 | 2 | 24 | 750 · 625 · 550 · 500 · 440 · 380 |
| 270p30 | 2.667 | 30 | 650 · 530 · 460 · 410 · 360 · 310 |
| 180p30 | 4 | 30 | 420 · 350 · 300 · 260 · 225 · 190 |
| 144p30 | 5 | 30 | 300 · 250 · 210 · 180 · 155 · 130 |
| 144p15 | 5 | 15 | 200 · 160 · 130 · 110 · 90 · 70 |

Each rung takes ~2.2 min, so all 10 rungs take ~22 min.

### 3.3 Order

1. **Phone 1 (S24) sends, all 10 rungs** (~22 min). You watch Phone 2.
2. **2-minute break**, so the phones cool down.
3. **Phone 2 sends, 4 key rungs:** 720p30, 540p30, 360p30, 180p30 (~9 min). You watch Phone 1.
   - If Phone 2's numbers differ from Phone 1's by more than ~15 %, we run the other rungs for Phone 2 too.

Only the sending phone is capped and forced. The other phone runs normally.

### 3.4 Rules during Test B

- Keep the scene similar: a talking head, normal movement.
- If either phone reports thermal `LIGHT` or higher, pause until it's back to normal. Heat changes the encoder.
- If a step's rating is unclear, press `r` to repeat it.

**Result:** the table in ladder §6 is replaced with measured thresholds for each phone. Where the phones differ, the higher number is used.

---

## 4. Optional: random throttling (~15 min)

**Question:** do the emulator problems also happen on real phones? Those were: stuck at 180p, slow climb back, and ~4 freezes/min.

**Needs:**
- A **Wi-Fi hotspot on the laptop**, with both phones connected to it.
- A laptop internet connection for the server: Ethernet, or a Wi-Fi card that can share and connect at the same time.
- **sudo** for `tc`, which throttles the traffic to each phone separately.

**Steps:** the same random pattern as the emulator run (`SEED=42`), so the results are comparable: each phone's upload changes every 5–20 s to 150 kbps–3 Mbps, with 20–150 ms delay, 0–10 ms jitter and 0–3 % loss. That's 10 min, then 30 s of recovery.

**Result:** freezes per minute, time spent at each resolution, recovery time, compared side by side with the emulator run.

We decide on the day whether the laptop can run the hotspot.

---

## 5. Data and outputs

- **Traces:** one per-second CSV per phone per call, pulled with `scripts/quality/qt.sh pull`.
- **Run folders:** `scratch/quality_runs/phone_testA_<time>/`, `phone_testB_<time>/`, `phone_random_<time>/`, each with an `events.log` holding steps and your ratings.
- **What I deliver afterwards:**
  1. Test A summary for each phone.
  2. Measured thresholds table, plus a proposed update to ladder §6.
  3. The QP value that marks a clean picture, for the artifact guard (§7).
  4. If run: random-throttling comparison with the emulator.

## 6. What could go wrong

| Problem | What we do |
|---|---|
| Codec falls back to H.264 | Stop. Check the trace `codec` column and the logs before continuing. |
| A phone heats up (thermal `LIGHT`+) | Pause; Test B results under heat aren't valid. |
| The bandwidth estimate stays below the cap at a step | Lengthen the warm-up. The estimate needs time to climb back after a lower step. |
| adb drops (USB cable) | Re-plug. The trace on the phone keeps recording, so we pull it afterwards. |
| The other app (release) interferes | Fully close the release app during the tests. |
