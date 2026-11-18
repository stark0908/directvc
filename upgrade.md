# DirectVC Efficiency Upgrade

Goal: make calls lighter on CPU without hurting smoothness, animations or call quality, and show the call timer in the notification.

Rules:
- Remove only work that is truly unnecessary. If something helps in any way, it stays.
- **Rich animations and user experience come first.** No change may lower the refresh rate or make the UI less smooth.

All gains are **estimates, not measurements**. Section 5 explains how to measure them.

Paths are relative to `app/src/main/java/com/directvc/` unless they start with `app/`.

---

## 1. Decided plan

| # | Change | Area | Gain | Risk |
|---|---|---|---|---|
| 8 | Call timer in the notification | Feature | No extra CPU; Android counts it | Very low |
| 1a | Stats work off the UI thread; drop the duplicate thermal query | Smoothness, CPU | A few ms per second freed on the UI thread; helps slower phones most | Very low |

Everything else is in section 6 (Decided against), with the reasons.

**Status (branch `efficiency`):**

| # | Commit | Unit tests | Builds |
|---|---|---|---|
| 8 | `fc2df37` | ✅ | debug ✅, release ✅ |
| 1a | `ec34a5d` | ✅ | debug ✅, release ✅ |

- **Unit tests:** 285 pass, 0 fail, 4 skipped. The baseline before the changes was 276 passing.
- **Still to do:** the two-phone test and the before/after numbers (sections 4 and 5).

---

## 2. Exact code changes

### 8. Call timer in the notification

Before this change, the notification showed only "Reminder" / "Reminder Call Active". Now it shows a timer, and Android's built-in chronometer counts it, so the app does no work per second.

**`call/CallService.kt`** (the only file changed)

1. A small calculation in the `companion object`: when the timer started, as wall-clock time. It returns `null` before the call connects.
   ```kotlin
   fun timerStartWallMs(call: CallModel, durationMs: Long, nowWallMs: Long): Long? =
       if (call.startedAtMs != null) nowWallMs - durationMs else null
   ```
2. `buildCallNotification()` uses it:
   ```kotlin
   val call = graph.callController
   val startWallMs = timerStartWallMs(call.state, call.durationMs(), System.currentTimeMillis())
   if (startWallMs != null) builder.setWhen(startWallMs).setUsesChronometer(true).setShowWhen(true)
   else builder.setShowWhen(false)
   ```

**Why no other change was needed.** The original plan sent an extra "call connected" message from `AppGraph`. Two things found during implementation made it unnecessary:

- **The service starts after the call connects.** `AppGraph.onP2PMediaConnected()` starts `CallService` only after the call reaches CONNECTED. So the first notification already has the start time. The extra message would also have reached the service *before* it was started.
- **Reconnects and rejoins keep the original start time** (`CallController.kt:111` and `:146`). The in-app timer keeps counting through both, and the notification shows the same start time. Screen-share start and stop rebuild the notification through the same function, so the timer stays.

### 1a. Stats work off the UI thread

The check stays at 1 second. It feeds:
- `MediaWatchdog`: reconnect after 3 s without audio, decoder restart when video stalls
- the network indicator
- the diagnostics screen
- the 10-second log line

**Only the reading of the report moves** to a background thread. Everything that acts on it stays on the UI thread.

**`ui/CallDiagnosticsCollector.kt`**

1. Add an audio packet counter to `Snapshot`; the watchdog needs it on the UI thread:
   ```kotlin
   val receivedAudioPackets: Long = 0,
   ```
2. Make `latestSnapshot` safe to read from another thread:
   ```kotlin
   @Volatile var latestSnapshot: Snapshot = Snapshot()
       private set
   ```
3. Split `processStatsReport()` into two functions:
   ```kotlin
   /** Reads the report and updates rate counters. Runs on the stats thread only. */
   fun parse(report: RTCStatsReport, thermalStatus: Int?, nowMs: Long = System.nanoTime() / 1_000_000L): Snapshot
   // = today's steps 1–4 and 7 (path, streams, rates, thermal text, memory, build Snapshot)
   // and it also fills receivedAudioPackets = audioPacketsRecv

   /** Feeds the watchdog and writes the 10 s log line. Runs on the UI thread. */
   fun applySample(s: Snapshot, watchdog: MediaWatchdog, secondsCount: Int) {
       watchdog.onStatsSample(s.receivedAudioPackets, s.receivedVideoPackets, s.decodedVideoFrames, s.bweKbps)
       if (secondsCount > 0 && secondsCount % 10 == 0) {
           DeviceLog.logStatsSummary((s.txVideoMbps * 1000).toLong(), (s.rxVideoMbps * 1000).toLong(), s.txFps, s.rxFps)
           DeviceLog.logReceivePipeline(s.receivedVideoPackets, s.decodedVideoFrames, s.decoderImpl,
               s.rttMs, s.bweKbps, s.videoLossPct, s.audioLossPct)
       }
   }
   ```
4. Keep `processStatsReport()` as a thin wrapper so existing tests keep working:
   ```kotlin
   fun processStatsReport(report: RTCStatsReport, thermalStatus: Int?, watchdog: MediaWatchdog,
                          secondsCount: Int, nowMs: Long = System.nanoTime() / 1_000_000L): Snapshot =
       parse(report, thermalStatus, nowMs).also { applySample(it, watchdog, secondsCount) }
   ```
   The second parameter changes from `context: Context?` to `thermalStatus: Int?`. Tests pass `null` there today, so they still compile.
5. Delete the `PowerManager` block in step 4 (about 15 lines) and the `PowerManager` import. The thermal text is built from `thermalStatus` with the same `when` mapping. `null` gives `"NORMAL"`, as today.

**`thermal/ThermalMonitor.kt`**

```kotlin
@Volatile var lastStatus: Int? = null
    private set

fun evaluateThermalState(status: Int, headroom: Float) {
    lastStatus = status
    // ... unchanged ...
}

fun stop() {
    // ... unchanged ...
    lastStatus = null
}
```

`ThermalMonitor` already gets pushed changes through `onThermalStatusChanged`, so the value stays as fresh as today's per-second query.

**`app/AppGraph.kt`**: `startStatsLogging()` / `stopStatsLogging()`

```kotlin
/** Reads stats reports off the UI thread. One thread for the app, so readings never overlap. */
private val statsHandler: Handler by lazy { Handler(HandlerThread("directvc-stats").apply { start() }.looper) }
/** Changes on every stats start/stop, so readings from an earlier run are dropped. */
@Volatile private var statsGeneration = 0

fun startStatsLogging() {
    stopStatsLogging()
    val generation = statsGeneration
    ...
    statsHandler.post { CallDiagnosticsCollector.reset() } // the counters belong to the stats thread
    // every second while CONNECTED:
    val thermal = thermalMonitor.lastStatus
    webRtcEngine?.pollStatsReport { report -> statsHandler.post {
        if (generation != statsGeneration) return@post
        val snapshot = CallDiagnosticsCollector.parse(report, thermal)          // stats thread
        callCallbacks.post(token) {                                             // UI thread
            CallDiagnosticsCollector.applySample(snapshot, mediaWatchdog, second)
            advisory.set(networkHealthEvaluator.update(...))
        }
    } }
}

fun stopStatsLogging() {
    statsGeneration++
    ...
}
```

**Why one thread for the whole app**, instead of the per-call thread first planned: with a new thread per call, an old reading could still be in progress on the old thread while the new thread resets the counters. A single thread rules that out. It sleeps between calls and costs a few dozen KB.

What stays the same:
- The watchdog, the network indicator and the 10 s log still run on the UI thread, in the same order.
- `callCallbacks.post(token)` still drops results from an old call.

Differences:
- A reading that arrives after the stats loop has stopped (or restarted) is now dropped. Before, it could still feed the watchdog once while the call was no longer connected, so dropping it is the safer behaviour.
- The watchdog receives each sample a few milliseconds later. Its thresholds are 3 s, so this has no effect.

---

## 3. Checked, no change needed

| Question | Answer |
|---|---|
| Does the proximity sensor block video? | No. Fixed in `c655700`. The sensor is held only when your camera is off, you are not screen sharing, and the peer's camera is off (`ui/UiState.kt:78`). With any video on, it is released. If the screen still goes dark during video, that phone has an older build. |

Known edge case: a phone without hardware video runs audio-only calls and never uses the sensor. The OnePlus 12R and S24 both have hardware HEVC, so they are not affected.

### Open question: existing 30 fps hint vs. rich animations

The current code **already** asks Android for a 30 fps refresh rate on the video surfaces during calls (60 fps while screen sharing), in `MainActivity.clampDisplayRefreshRate()` (line 883). Today it applies only sometimes.

When it does apply, the screen may run at a lower rate while the call controls fade out by themselves (the 5 s auto-hide, with no touch). That fade could look less smooth.

**Check during the two-phone test:** with Developer options → "Show refresh rate" on, watch the controls fade in a call.

If it looks choppy, there are two options. Both are separate decisions and not part of this plan:
- raise the hint from 30 to 60
- remove the hint

---

## 4. How to make sure nothing breaks

### Level 1: Unit tests

1. **Baseline:** run `./gradlew testDebugUnitTest` on the unchanged code and record the result.
2. **Per change:**

| # | Tests |
|---|---|
| 8 | `CallNotificationTimerTest`: no timer before connect; the start matches the in-app timer; a reconnect keeps the original start. `CallRejoinLifetimeTest`: the connected-call notification shows the chronometer from the call start; after a rejoin, the notification and in-app timers still match. |
| 1a | `CallDiagnosticsCollectorTest`: the split `parse` gives the same `Snapshot` as the combined path. Reading a report never drives the watchdog, and `applySample` still triggers a reconnect after 3 s without audio. The thermal text maps correctly, and `null` gives `NORMAL`. `ThermalMonitorStatusTest`: `lastStatus` follows evaluations and pushed changes, and clears on stop. |

3. **After each change:** run the full unit test suite.

### Level 2: Builds

After each change, build the debug and release APKs.

Work on branch `efficiency`, with **one commit per change**, so either change can be reverted alone.

### Level 3: Two-phone calls (OnePlus 12R ↔ S24, release build)

**Call flow and controls**
- [ ] Start, accept, decline, end
- [ ] Mute/unmute, camera off/on, switch camera, HD on/off
- [ ] Screen share start/stop: the notification timer stays (#8)
- [ ] Picture-in-picture in/out; background and return

**Video and network**
- [ ] Peer turns their camera off and the overlay shows
- [ ] Wi-Fi off mid-call: the call recovers and the notification timer does not reset (#8)
- [ ] Audio stopped on one side: the watchdog still reconnects (#1a)

**Diagnostics and timers**
- [ ] Diagnostics show the correct path, latency, bandwidth, codec, resolution and temperature (#1a)
- [ ] The notification timer matches the in-app timer (#8)

**Smoothness and endurance**
- [ ] Animations are smooth: controls fade in/out, settings sheet, preview drag
- [ ] One call of at least 10 minutes

---

## 5. Measure before and after

Use one call between the OnePlus 12R and the S24 on a **release** build. Debug builds are slower.

- RAM: `adb shell dumpsys meminfo com.directvc`
- CPU: `adb shell top`
- Janky frames: `adb shell dumpsys gfxinfo com.directvc`

The in-app diagnostics "Memory" value shows only the Java heap. Use `dumpsys meminfo` for total app RAM.

---

## 6. Decided against

| Suggestion | Reason |
|---|---|
| **1b** Filtered stats requests | WebRTC builds the full report internally even for filtered requests. It caches it for about 50 ms, so 3–4 filtered requests usually cost the same native work as one. If they straddle the cache expiry, the report is built twice. That could cost **more** CPU on slower phones. |
| **2** Re-send mic/camera settings only on change | Zero measurable gain. The per-second re-send may act as a hidden safety net for timing problems. It is the only change that could break mic or camera behaviour. |
| **3** Re-apply the 30 fps refresh hint on surface rebuild | Would make the lower refresh rate apply all the time, which can make animations less smooth. Rich animations come first. |
| **4** One shared network client | Under 1 MB, temporary, only after reconnects. Not worth a change. |
| **6** Reuse the log formatter and patterns | Near-zero gain (about 1 log line per 10 s during calls). The obvious fix, a shared `SimpleDateFormat`, would corrupt timestamps across threads. |
| **7** Skip timer updates while hidden | Under 0.5 ms per second. Not worth a change. |
| Release build shrinking (R8) | Startup speed is already fine. The RAM gain is small (an estimated 1–5 MB). It could strip classes WebRTC's native code calls by name, causing crashes only in release builds. |

---

## 7. Already efficient (do not touch)

| Area | Why |
|---|---|
| Camera → encoder | Frames stay GPU textures, with no copy. |
| Video codecs | Hardware HEVC, with hardware H.264 fallback. |
| Echo cancellation | Hardware echo canceller and noise suppressor. WebRTC turns off its software echo canceller when the hardware one is active. |
| Renderers | Hardware scaler on both video views. |
| Camera off / background | The camera stops. |
| Background | Video sinks detach in `onStop`. |
| Peer camera off | Remote rendering is paused. |

**Costs kept on purpose, for call stability:**
- Low-latency Wi-Fi lock
- Cellular standby on weak Wi-Fi
- Backup-path pings every 2 s
- Continuous network scanning
- Audio RED and in-band FEC

---

## 8. Order of work

1. ✅ Create branch `efficiency` and run the baseline tests (276 pass).
2. ✅ #8 notification timer: `fc2df37`, tests and builds pass.
3. ✅ #1a stats off the UI thread: `ec34a5d`, tests and builds pass.
4. ⏳ Before/after numbers (section 5): measure the `quality` branch, then `efficiency`.
5. ⏳ Two-phone test (section 4, Level 3).
6. If anything fails or gets worse, revert that commit (`git revert <commit>`).
