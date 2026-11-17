# Call Quality Plan: Resolution, FPS and Stability

**Status:** Plan. Nothing implemented yet. Thresholds are v1 and must be calibrated (§9).
**Scope:** Camera video during calls. Screen share keeps its own resolution-first policy.

---

## 1. Goals

1. **Smooth over sharp.** Keep motion (24–30 fps) as long as possible; give up resolution first.
2. **Clean over big.** Never show a blocky higher resolution. Clean 540p beats artifact-heavy 720p.
3. **No self-inflicted freezes.** Network and heat changes must never restart the camera.
4. **Calm.** Ignore short dips, don't bounce between qualities.

---

## 2. Current behaviour (as of v2.0.0)

| Area | Today | Code |
|---|---|---|
| Modes | 720p30 (target 1.5, max 2.5 Mbps); 1080p30 (target 3.5, max 6) only if both phones choose FHD. Default is HD (720p). | `VideoConfig.kt`, `StorageManager.kt:131`, `AppGraph.kt:1401` |
| Camera capture | 720p in HD, 1080p in FHD at call start | `WebRtcEngine.kt:460` |
| HD ↔ FHD switch | `changeCaptureFormat` → camera restarts (~1 s freeze) + `setBitrate(min, target, max)` | `WebRtcEngine.kt:511` |
| Thermal | `changeCaptureFormat` to 720p24 → camera restarts; encoder limits stay at 30 fps | `WebRtcEngine.kt:548` |
| Network drop | No app action. The watchdog's audio-only pause exists but is off (`bandwidthVideoPauseEnabled = false`), so video keeps going and WebRTC adapts | `AppGraph.kt:97`, `MediaWatchdog.kt:179` |
| Adaptation | WebRTC only, `MAINTAIN_FRAMERATE`, `minBitrate = 0`. Unknown whether resolution scaling works on H.265 (see §3) | `WebRtcEngine.kt:408` |
| Audio | Opus 32 kbps CBR, RED, FEC, NACK, `bitratePriority = 2.0` | `WebRtcEngine.kt:185, 399` |
| Codec | Hardware H.265 preferred (if both phones have HW encoder + decoder), hardware H.264 fallback (Constrained Baseline `42e01f`), never software. S24 ↔ 12R = H.265 both ways. | `CustomHardwareVideoEncoderFactory.kt:18` |
| Network | Continual gathering, IPv6 on, cellular standby while on Wi-Fi, Wi-Fi low-latency lock, STUN keepalive 5 s, `iceConnectionReceivingTimeout = 5000`, no TURN | `WebRtcEngine.kt:227`, `NetworkMonitor.kt` |

---

## 3. What WebRTC does not do for us

1. **Never turns video off.** That suits us: we never go audio-only (§6).
2. **No FPS floor.** The encoder drops frames when bitrate is short, even with `MAINTAIN_FRAMERATE` → slideshow.
3. **No resolution floor.** Keeps shrinking (270p seen on the emulator at 200 kbps). Our floor is 144p.
4. **No hysteresis.** Resolution can flap; every change costs a keyframe.
5. **Doesn't combine our limits** (user setting, thermal).
6. **Possibly no resolution scaling on H.265 (unverified, most important).** WebRTC scales via encoder QP. If our `libwebrtc.aar` can't parse H.265 QP, resolution never drops and a weak link gives blocky/choppy 720p. `getScalingSettings(24, 36)` only works if QP is readable.

---

## 4. Camera capture rule

**Only the user's setting changes camera capture.** Network and thermal only change the encoder.

| Mode | Camera | Rung | Encoder `scaleResolutionDownBy` |
|---|---|---|---|
| HD (default, ~99 % of calls) | 720p | 720p / 540p / 360p / 270p / 180p / 144p | 1 / 1.333 / 2 / 2.667 / 4 / 5 |
| FHD (both phones) | 1080p | 1080p / 720p / 540p / 360p / 270p / 180p / 144p | 1 / 1.5 / 2 / 3 / 4 / 6 / 7.5 |

- HD ↔ FHD switch keeps the camera restart (~1 s freeze). Rare, user-triggered, acceptable.
- In FHD on a weak network the camera stays at 1080p while sending 720p (≈ +3–8 % battery). Acceptable: FHD is rare and chosen.
- FPS via `encoding.maxFramerate`. Camera keeps capturing at 30.

---

## 5. Bandwidth model

The bandwidth estimate (`availableOutgoingBitrate`) is **per direction** and covers the whole path:

```
sender upload → internet → receiver download
```

The receiver's feedback drives the sender's estimate, so a weak download on the other phone lowers *your* sending quality.

| Other person's weak network | You see (their video) | They see (your video) |
|---|---|---|
| Weak upload (most common on mobile) | Low | Full |
| Weak download | Full | Low |
| Both | Low | Low |

Each phone runs its own ladder for what it sends. The two directions can be on different rungs.

### Budget formula

The estimate is total send: audio + video + overhead.

- Audio ≈ **100 kbps** (Opus 32 + RED ~32 + packet headers ~30–36 at 50 pkt/s).
- Video overhead ≈ 6 % (headers, retransmissions); keep ≈ 15 % headroom for keyframe bursts.

```
video budget  V ≈ 0.8 × (upload − 100 kbps)
upload needed B ≈ V / 0.8 + 100 kbps
```

### Bits per pixel (H.265 hardware, face, clean picture)

| Resolution | bpp at 30 fps |
|---|---|
| 1080p | 0.035 |
| 720p | 0.040 |
| 540p | 0.045 |
| 360p | 0.055 |
| 270p | 0.065 |
| 180p | 0.075 |
| 144p | 0.090 |

FPS cost is not linear (more motion per frame): 24 fps ≈ 0.85 ×, 15 fps ≈ 0.62 × the 30 fps bitrate.

Each threshold is the point where the higher resolution would need such heavy compression that its artifacts look worse than the lower resolution's softness.

**Codec factor:** table is for H.265. H.264 needs ≈ 1.3 × the video budget.

---

## 6. The ladder (v1)

| Upload (per direction) | Video budget | Quality |
|---|---|---|
| ≥ 3.0 Mbps | ≥ 2.3 Mbps | 1080p30 *(FHD only)* |
| 2.6 – 3.0 Mbps | 2.0 – 2.3 Mbps | 1080p24 *(FHD only)* |
| **≥ 1.5 Mbps** | ≥ 1.1 Mbps | **720p30** |
| 1.3 – 1.5 Mbps | 0.96 – 1.1 Mbps | 720p24 |
| 1.0 – 1.3 Mbps | 0.72 – 0.96 Mbps | 540p30 |
| 850 kbps – 1.0 Mbps | 0.60 – 0.72 Mbps | 540p24 |
| 575 – 850 kbps | 0.38 – 0.60 Mbps | 360p30 |
| 500 – 575 kbps | 0.32 – 0.38 Mbps | 360p24 |
| 410 – 500 kbps | 0.25 – 0.32 Mbps | 270p30 |
| 260 – 410 kbps | 0.13 – 0.25 Mbps | 180p30 |
| 180 – 260 kbps | 0.06 – 0.13 Mbps | 144p30 |
| **< 180 kbps** | < 0.06 Mbps | **144p15** *(floor; audio always kept, video never turned off)* |

- **No 480p:** each rung should roughly halve the pixels (1080→720 2.25×, 720→540 1.78×, 540→360 2.25×). 480p would save only 1.27× over 540p for an extra keyframe switch.
- **24 fps on every rung:** changing `maxFramerate` needs no keyframe, so it is invisible. It's a cushion before a resolution change, not a replacement.
- **15 fps only at 144p**, the last step. Below it the encoder drops frames; video is never turned off.
- **No audio-only mode** (decided 2026-11-17): some video beats none. Audio stays protected by `bitratePriority = 2.0`.
- Rungs below 360p are v1 estimates from the bpp model; calibrate on the phones like the rest.
- WebRTC's own minimums are lower (720p 600, 540p 350, 360p 150 kbps). Ours are higher on purpose: they mark where a quality looks *clean*, not where it barely works.

---

## 7. Switching rules

### Drop
- Only after **3 consecutive seconds** below the current quality's threshold. A 1–2 s dip does nothing (WebRTC softens bitrate inside the rung; audio stays protected).
- Jump **directly** to the quality supported by the 3 s average (720p at 500 kbps → 360p30, one keyframe).

### Climb
1. Bandwidth steady for **3 s**.
2. Find the highest quality it supports at 30 fps.
3. Go **one step below** that, at 30 fps (e.g. 3 s at 1.5 Mbps → 540p30).
4. If it still holds **3 s later**, go up one step. Then at most one step per 3 s.

Why one step lower: the estimate is least reliable right after recovery (probe overshoot), and the first keyframe at the new size is the biggest burst. The extra 3 s confirms the bandwidth.

Examples:

| Situation | +3 s | +6 s |
|---|---|---|
| 360p30, upload recovers to 2.5 Mbps | 540p30 | 720p30 |
| FHD, upload recovers to 4 Mbps | 720p30 | 1080p30 |
| Upload recovers to only 1.0 Mbps | 360p30 | 540p30 (stays) |

### Anti-bounce
- A drop within 30 s of a climb doubles the climb wait: 3 → 6 → 12 s (max).
- 60 s without a drop resets it to 3 s.

### Artifact guard (if H.265 reports QP)
If the encoder's average QP stays high for 3 s, step down even when bandwidth says the current quality is fine. Bandwidth only predicts artifacts; QP measures them. Threshold set during calibration.

### Other
- **Ceiling = min(user setting, thermal cap 720p24, network rung).**
- **During reconnect: hold the rung.** No stats ≠ zero bandwidth.
- **At 144p**, set degradation to `MAINTAIN_RESOLUTION` so the encoder drops frames instead of going below 144p.
- **Never lower the bitrate cap per rung.** WebRTC only discovers more bandwidth by sending more; WebRTC still picks the exact bitrate inside the rung.

---

## 8. Independent fixes (do before or with the ladder)

| # | Fix | Why |
|---|---|---|
| 1 | `setBitrate(min, null, max)` in all 3 places (`WebRtcEngine.kt:413, 527, 673`) | Passing a target resets WebRTC's measured bandwidth → overshoot on weak links → loss → freeze after a switch. Part of the "1 s stuck" on quality switch. |
| 2 | Thermal via encoder (`scaleResolutionDownBy` + `maxFramerate`), not `changeCaptureFormat` | Removes the camera restart freeze; actually applies the 24 fps cap to the encoder. |
| 3 | `iceConnectionReceivingTimeout` 5000 → 2500 | Wi-Fi death switches to the cellular backup pair twice as fast. Switching to a working backup needs no ICE restart. |
| 4 | Verify the cellular standby actually produces a backup candidate pair | Otherwise every Wi-Fi drop becomes a full "Reconnecting". |
| 5 | Check if ICE restarts immediately on Android network change; add if not | Faster recovery than waiting for ICE to notice. |

### The "1 s stuck" on quality switch — causes

1. Camera restart (`changeCaptureFormat`): 300–1000 ms with no frames. **Main cause.** Kept only for HD ↔ FHD.
2. Bandwidth estimate reset by `setBitrate(…, target, …)` → fix #1.
3. Encoder rebuild + keyframe at new size: ~100–200 ms, mostly unavoidable. The `requestKeyframe()` right after `changeCaptureFormat` is wasted (sent before new frames exist).

---

## 9. Diagnostics and calibration (step 1)

### New fields (from per-second `getStats`)

| Field | Source | Tells us |
|---|---|---|
| Limited by | `qualityLimitationReason` | bandwidth / cpu / none |
| Resolution changes | `qualityLimitationResolutionChanges` | Does WebRTC scale on its own (the H.265 question) |
| Avg QP | Δ`qpSum` / Δ`framesEncoded` (outbound) | Artifact level. Missing → H.265 QP not reported |
| Video sent | video-only send bitrate + `targetBitrate` | Real video share of the upload |
| Path | local candidate network type + candidate type of selected pair | Wi-Fi vs cellular; direct vs NAT |

One extra overlay line, e.g. `Limit: bandwidth · QP 31 · video 1.12/1.20 Mbps · wifi/host`.

### Per-second call log
`t, upload est., video kbps, resolution, fps, QP, limited-by, loss %, RTT` → DeviceLog, pulled with `adb` after a test.

### Debug-only test controls
- **Bitrate cap:** off / 2.0 / 1.5 / 1.3 / 1.0 / 0.85 / 0.6 / 0.5 / 0.41 / 0.26 / 0.18 Mbps (via `setBitrate` max).
- **Force resolution:** auto / 720 / 540 / 360 / 270 / 180 / 144 (via `scaleResolutionDownBy`).

Nothing changes call behaviour unless a control is switched on.

### Tests (both directions, S24 ↔ 12R)

| Test | How | Answers |
|---|---|---|
| A. Does H.265 scale? | Auto resolution, step the cap 1.5 → 0.3 | Does resolution drop by itself; is QP reported → ladder size, artifact guard |
| B. Calibration | At each threshold, alternate neighbours (e.g. 720p24 vs 540p30 at 1.3 Mbps); judge by eye on the receiver + QP | Real thresholds under the "no visible artifacts" rule (expect ±20 %) |
| C. Network switch | Walk out of Wi-Fi mid-call | Cellular failover, freeze length, reconnect or not |

### Emulator results (2026-11-17)

Two emulators, software H.265 (`c2.android.hevc.encoder`), looping face video, app bitrate cap stepped 2.0 → 0.2 Mbps. Data: `scratch/quality_runs/`.

- **H.265 QP is reported** (~22 on a good link, ~33 at 300 kbps) → artifact guard is possible.
- **Resolution drops and recovers on its own** (540p → 360p → 270p and back); 30 fps held down to 200 kbps.
- **Not answered:** 720p behaviour. The emulator's software encoder is CPU-bound (540p ≈ 18 fps), so it never sent 720p. Needs the phones.
- `qualityLimitationResolutionChanges` is always 0 in this libwebrtc build; use the resolution column instead.
- The emulator's software HEVC encoder rejects portrait buffers (720×1280) and WebRTC silently falls back to H.264. Test video is fed as landscape + rotation, like a camera.
- After removing a 200 kbps cap the estimate is back at ~2.5 Mbps within ~3 s.

### Outcomes

| Test A result | Build |
|---|---|
| Resolution drops smoothly on its own | Smaller layer: 144p floor, 24/15 fps steps, rules from §7 |
| Stays 720p while QP/FPS collapse | Full ladder from §6–7 — the main fix |

---

## 10. Data usage (720p30, send + receive)

| Situation | Per direction | Both, per hour |
|---|---|---|
| Lowest 720p30 | ~1.3 Mbps | ~1.15 GB |
| Start target (1.5 Mbps video) | ~1.7 Mbps | ~1.5 GB |
| Good network (2.5 Mbps cap) | ~2.75 Mbps | ~2.5 GB |

On a good network WebRTC ramps to the 2.5 Mbps cap, so Wi-Fi calls likely use ≈ 2.5 GB/h. Diagnostics will confirm. Option: lower the 720p cap to ~1.8 Mbps; above ~1.5 Mbps the visible gain at 720p is small.

### Resource comparison (estimates, not measured)

| | 1080p native | 720p native | 720p captured at 1080p |
|---|---|---|---|
| Camera output | 2.25× | 1× | 2.25× |
| Encoder work | 2.25× | 1× | 1× |
| Scaling cost | — | — | ~free (in existing GPU copy) |
| Upload | 3.5 Mbps | 1.5 Mbps | 1.5 Mbps |
| Whole-phone battery | +15–30 % | baseline | +3–8 % |

---

## 11. Decided against

- **TURN relay.** Accepted cost: calls between two strict IPv4-only NATs can't connect. IPv6 covers most mobile cases.
- **480p rung.**
- **Audio-only mode.** Video shrinks to 144p15 instead; audio is never dropped.
- **Full resolution × FPS matrix.**
- **Replacing WebRTC's congestion control.** It stays the primary controller; we only set ceilings.

## 12. Open items

- H.264 fallback: High profile instead of Constrained Baseline (~10–20 % better at the same bitrate) — fallback calls only.
- Lower 720p max bitrate (2.5 → ~1.8 Mbps) — decide after measuring.
- Visible "Poor connection" label instead of only the coloured dot (FaceTime does this).

## 13. Order

1. Diagnostics: fields, per-second log, debug controls (§9).
2. Tests A–C.
3. Independent fixes (§8).
4. Ladder with calibrated numbers (§6–7).

## 14. Reference: FaceTime

Apple publishes little. Documented: direct P2P via ICE with Apple relay fallback, end-to-end encryption, hardware H.264/HEVC. Observed: motion over sharpness, smooth large resolution drops, audio first, "Poor connection" shown, fast network handover. Our plan matches its priorities; the main differences are the relay (we decided against) and verified scaling on H.265.
