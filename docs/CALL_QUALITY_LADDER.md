# Call Quality Plan: Resolution, FPS and Stability

**Status** · Implemented on `quality`. The ladder uses the phone measurements in [Call Quality Findings](CALL_QUALITY_FINDINGS.md) as its starting point. FHD and handover still need phone verification.
**Scope:** Camera video during calls. Screen share keeps its own resolution-first policy.

---

## 1. Goals

1. **Smooth over sharp.** Aim for 30 fps as long as the connection can support it. Lower resolution first.
2. **Clean over big.** Never show a blocky higher resolution. Clean 540p beats artifact-heavy 720p.
3. **No self-inflicted freezes.** Network and heat changes must never restart the camera.
4. **Calm.** Ignore short dips, don't bounce between qualities.

---

## 2. Baseline before the ladder (v2.0.0)

| Area | Baseline | Code at the time |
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

## 3. Why the app sets the output size

The phone tests found that WebRTC could hold 720p as QP rose and picture quality fell. The bundled library also ignored `scaleResolutionDownBy` in forced resolution tests. The app applies the selected rung with `VideoSource.adaptOutputFormat` and `MAINTAIN_RESOLUTION`. WebRTC still controls how many bits to send. The encoder can send fewer frames than the requested FPS on a constrained link.

---

## 4. Camera capture rule

| Mode | Requested capture | Top rung | Bitrate cap |
|---|---|---|---|
| SD (default) | 720p30 | 540p30 | 1.5 Mbps |
| HD | 720p30 | 720p30 | 2.5 Mbps |
| FHD | 1080p30 | 1080p30 | 6 Mbps |

- Settings holds the local preference. The lower of the two phones' preferences sets the call ceiling. Until the peer value arrives, the call uses the lower of the local preference and HD.
- Only a negotiated mode change across the FHD boundary can restart the running camera. Bandwidth and heat change the source output and sender settings. The camera still requests 30 fps.
- Screen share applies its own source and sender profile, then restores the latest camera profile when sharing ends.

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

| Estimated outgoing bandwidth (kbps, includes audio) | Rung |
|---|---|
| ≥ 3,000 | 1080p30 (FHD only, provisional threshold) |
| 1,500–2,999 | 720p30 |
| 850–1,499 | 540p30 |
| 550–849 | 360p30 |
| 400–549 | 270p30 |
| 240–399 | 180p30 |
| 160–239 | 144p30 |
| 0–159 | 144p15 (floor) |

Use the highest supported rung at or below both ceilings. All entries above the floor request 30 fps. The floor keeps video enabled and lets the encoder drop frames as needed, with audio protected by `bitratePriority = 2.0`.

---

## 7. Switching rules

### Drop
- Only after **3 consecutive seconds** below the current quality's threshold. A 1–2 s dip does nothing (WebRTC softens bitrate inside the rung; audio stays protected).
- Jump directly to the quality supported by the 3 s average. At 500 kbps, 720p drops to 270p30.

### Climb
1. Bandwidth steady for **3 s**.
2. Use the lowest supported rung seen during the climb window.
3. Move to one step below that rung, or hold if already there.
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

### Artifact guard

Five consecutive valid average QP samples at 36 or above drop one rung. A 30 second block prevents returning to the dropped rung. Missing QP breaks the streak.

### Other
- **Heat:** at SEVERE, cap the output one rung below the negotiated mode's top. At MODERATE or lower, remove the cap and let the ladder climb with fresh samples.
- **Paused samples:** reconnecting, missing bandwidth, screen sharing, or a paused camera hold the rung and reset consecutive sample windows. A lower heat or mode ceiling still applies immediately.
- **Bitrate cap:** stays at the negotiated mode's cap across rungs so the bandwidth estimator can recover.

---

## 8. Bitrate startup and handover

| # | Fix | Why |
|---|---|---|
| 1 | Supply a starting bitrate only on the first peer connection of the call. Updates use `setBitrate(min, null, max)`. | Lets mode and screen share updates keep the current estimate. |
| 2 | Apply thermal changes through `VideoOutputController`. | The source changes resolution without a camera restart. |
| 3 | `iceConnectionReceivingTimeout` is 2,500 ms. | Shortens ICE's receiving timeout. The time until a decoded frame returns must be measured on phones. |
| 4 | Record cellular standby and selected ICE paths. | Check that a cellular pair succeeded while Wi-Fi was selected. |
| 5 | Measure native handover first. | Use call recovery for a fallback only if the phone traces show it is needed. |

### The "1 s stuck" on quality switch — causes

1. Camera restart (`changeCaptureFormat`): 300–1000 ms with no frames in the earlier implementation. Kept only when crossing the FHD mode boundary.
2. Bandwidth estimate reset by `setBitrate(…, target, …)` → fix #1.
3. Encoder rebuild and keyframe at the new size. The encoder requests a keyframe when it sees the first frame at that size.

---

## 9. Diagnostics and calibration

### New fields (from per-second `getStats`)

| Field | Source | Tells us |
|---|---|---|
| Limited by | `qualityLimitationReason` | bandwidth / cpu / none |
| Resolution changes | `qualityLimitationResolutionChanges` | Does WebRTC scale on its own (the H.265 question) |
| Avg QP | Δ`qpSum` / Δ`framesEncoded` (outbound) | Artifact level. Missing → H.265 QP not reported |
| Video sent | video-only send bitrate + `targetBitrate` | Real video share of the upload |
| Path | local candidate network type + candidate type of selected pair | Wi-Fi vs cellular; direct vs NAT |

Developer Diagnostics shows the actual outgoing size and FPS, plus a camera target such as `HD · 360p30 · net · climb 6 s`.

### Per-second call log
Debug calls emit `CALL_QUALITY` every accepted stats tick. `HANDOVER` logs record path changes and decoded video gaps. See [Phone verification](CALL_QUALITY_PHONE_TESTS.md) for the commands and acceptance checks.

### Debug-only test controls
- `cap_kbps` caps the sender and the ladder's input. The raw WebRTC estimate remains visible in the log.
- `rung` forces a supported rung such as `540p30`, subject to the mode and heat ceilings.
- `thermal=on` forces the heat limit. `thermal=off` suppresses it for calibration. Clearing the setting restores platform status.

### Tests (both directions, S24 ↔ 12R)

| Test | How | Answers |
|---|---|---|
| A. Verify the ladder | Step the cap down, then clear it | Compare camera target with encoded size and FPS |
| B. Calibration | Compare adjacent 30 fps rungs at the same cap | Compare artifacts on the receiver and outgoing QP |
| C. Network switch | Turn Wi-Fi off during a call with mobile data available | Record the selected ICE path, decoded video gap, and recovery events |

### Emulator results (2026-11-17)

Two emulators, software H.265 (`c2.android.hevc.encoder`), looping face video, app bitrate cap stepped 2.0 → 0.2 Mbps. Data: `scratch/quality_runs/`.

- **H.265 QP is reported** (~22 on a good link, ~33 at 300 kbps) → artifact guard is possible.
- **Resolution drops and recovers on its own** (540p → 360p → 270p and back); 30 fps held down to 200 kbps.
- **Not answered:** 720p behaviour. The emulator's software encoder is CPU-bound (540p ≈ 18 fps), so it never sent 720p. Needs the phones.
- `qualityLimitationResolutionChanges` is always 0 in this libwebrtc build; use the resolution column instead.
- The emulator's software HEVC encoder rejects portrait buffers (720×1280) and WebRTC silently falls back to H.264. Test video is fed as landscape + rotation, like a camera.
- After removing a 200 kbps cap the estimate is back at ~2.5 Mbps within ~3 s.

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
- Verify the 3 Mbps FHD threshold and the 3, 30, and 60 second ladder timers on real links.
- Visible "Poor connection" label instead of only the coloured dot (FaceTime does this).

## 13. Verification order

Run the Gradle build and unit suite for each implementation slice. Then use two phones to verify the mode picker, ladder, heat, screen share, and handover. Use Ethernet throttling to calibrate timer behavior on a constrained path.

## 14. Reference: FaceTime

Apple publishes little. Documented: direct P2P via ICE with Apple relay fallback, end-to-end encryption, hardware H.264/HEVC. Observed: motion over sharpness, smooth large resolution drops, audio first, "Poor connection" shown, fast network handover. Our plan matches its priorities; the main differences are the relay (we decided against) and verified scaling on H.265.
