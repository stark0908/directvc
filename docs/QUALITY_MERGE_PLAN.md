# Merge plan: `quality` → `main`, release 2.0.2

For the agent that implements this. Written 2026-11-18.

## Rules

- Follow `AGENTS.md` and the user's rules: keep explanations short, do only what is listed here.
- **Stop and ask the user** at every gate marked ⛔. Never push, merge into `main` or publish a release without that answer.
- Preserve unrelated work. Don't delete branches, rewrite history or force-push.

## Starting state

| Branch | Head | Notes |
|---|---|---|
| `main` | `6825181` release: prepare version 2.0.1 | pushed, tag `v2.0.1`, GitHub release published |
| `quality` | `07c978b` (or later) | ~19 commits ahead of `main`, **not pushed** |

`main` has 3 commits that `quality` lacks:
- `870b5c4` feat(call): show the call timer in the call notification
- `91dc826` perf(call): read per-second call stats off the UI thread
- `6825181` release: prepare version 2.0.1 (versionCode 15, versionName 2.0.1)

A dry run (`git merge-tree --write-tree --name-only main quality`) gives 4 conflicts, all caused by `91dc826`:
- `app/src/main/java/com/directvc/app/AppGraph.kt`
- `app/src/main/java/com/directvc/thermal/ThermalMonitor.kt`
- `app/src/main/java/com/directvc/ui/CallDiagnosticsCollector.kt`
- `app/src/test/java/com/directvc/ui/CallDiagnosticsCollectorTest.kt`

Background docs: `docs/CALL_QUALITY_IMPLEMENTATION.md` (checklist, R1–R9), `docs/CALL_QUALITY_LADDER.md`, `docs/CALL_QUALITY_FINDINGS.md`, `docs/CALL_QUALITY_PHONE_TESTS.md`.

---

## Step 1: Prepare `quality`

- [ ] ⛔ Confirm with the user that no other session is still committing on `quality`.
- [ ] `git status` on `quality`. Expected untracked: `docs/CALL_QUALITY_IMPLEMENTATION.md`, `docs/QUALITY_MERGE_PLAN.md`, `upgrade.md`.
- [ ] Already done: `upgrade.md`, `docs/CALL_QUALITY_IMPLEMENTATION.md` and this plan are committed on `quality` in one
      commit (`docs: add working notes ...`). These 3 files are **`quality`-only**: they must not reach `main` (see Step 5).
- [ ] Build + unit tests pass on `quality` before merging:
      `JAVA_HOME=/path/to/jdk ./gradlew -q assembleDebug testDebugUnitTest`

## Step 2: Merge `main` into `quality`

Merge in this direction so `main` stays clean and releasable while conflicts are resolved.

- [ ] On `quality`: `git merge main` (a normal merge commit; no rebase, no squash).
- [ ] Resolve the 4 conflicts as below. **Keep both behaviours** in every file.

### 2.1 `CallDiagnosticsCollector.kt`

`main` split `processStatsReport(...)` into:
- `parse(report, thermalStatus)`: runs on the stats thread (`directvc-stats` HandlerThread), returns a `Snapshot`.
- `applySample(snapshot, watchdog, second)`: runs on the UI thread (watchdog, 10 s log).
- The temperature comes from `ThermalMonitor.lastStatus` instead of a PowerManager query each second.

`quality` added to the old single function:
- `availableOutgoingKbps` (nullable, from `availableOutgoingBitrate`, finite and ≥ 0 check);
- per-stream QP baseline (`QpSample(streamId, sum, frames)`, `resetQpBaseline()`, `dtSec < 2` guard);
- the `sampleTime` parameter;
- `CameraQuality`, `publishCameraQuality()`, `cameraQualityLine()`, and the "Camera target" rows in both text formats.

Resolution:
- [ ] Use `main`'s `parse` / `applySample` split. Port every `quality` addition into it. QP and bitrate parsing go in `parse`.
- [ ] **Threading:**
  - The QP baseline and the other "last…" counters belong to the stats thread.
  - `resetQpBaseline()` and `reset()` calls that `quality` makes from the UI thread must be posted to `statsHandler`, the same way `main` posts `reset()`.
  - `latestSnapshot` and `publishCameraQuality()` stay on the UI thread.
- [ ] Keep `bweKbps` for `NetworkHealthEvaluator` and the watchdog (`availableOutgoingKbps ?: 0`).

### 2.2 `CallDiagnosticsCollectorTest.kt`

- [ ] Keep all tests from both sides. Adapt the `quality` tests to the `parse` / `applySample` API.
- [ ] Add one test: the QP baseline reset requested between two samples gives `avgQp = -1` on the next sample.

### 2.3 `ThermalMonitor.kt`

`quality` rewrote it:
- `ThermalLimit`: limit at `THERMAL_STATUS_SEVERE` or above, release below SEVERE;
- `ThermalListener.onThermalLimitChanged(limited)`, posted on the call handler;
- no headroom polling.

`main` added `@Volatile var lastStatus: Int?` to the **old** class, set in `evaluateThermalState`, cleared in `stop()`.

Resolution:
- [ ] Take `quality`'s version.
- [ ] Add `lastStatus`: set on every platform status callback (including the initial `currentThermalStatus` replay in `start()`), cleared in `stop()`. It's read from the UI thread and passed into `parse` on the stats thread, so keep it `@Volatile`.
- [ ] `ThermalMonitorStatusTest.kt` (from `main`) targets the old API (`evaluateThermalState`). Rewrite it for the new class:
  - `lastStatus` follows status changes;
  - it's `null` after `stop()`;
  - the limit is unaffected.

  Keep `quality`'s `ThermalMonitorTest`.

### 2.4 `AppGraph.kt`: the stats loop (`startStatsLogging` / `stopStatsLogging`)

`main` added:
- `statsHandler` (`HandlerThread("directvc-stats")`);
- `@Volatile statsGeneration` (incremented in `stopStatsLogging`);
- the thermal status captured per tick;
- the report parsed on `statsHandler`, then the result handled on `callCallbacks.post(token)`.

`quality` added, in the same loop:
- the guard `statsSummaryRunnable !== this`;
- `sample` / `completedSample` (a skipped tick pauses the ladder and resets the QP baseline);
- `cameraStatsGeneration` and the `cameraActive` check;
- the debug `CameraQualityTestControls.read`;
- `callVideoQuality?.sample(...)` + `applyCameraQuality()`;
- the debug `logCallQuality` / `logHandoverPath`;
- `stopStatsLogging` calls `callVideoQuality?.pause()`.

Resolution, one tick:
1. The UI thread captures `sample`, `sampleTime`, `cameraGeneration` and the thermal status, and reads the debug test controls.
2. `pollStatsReport` → `statsHandler.post { if generation stale return; parse(report, thermal) }`.
3. → `callCallbacks.post(token) { quality's guards (runnable, sample, completedSample); applySample; advisory; ladder sample; applyCameraQuality; debug logs }`.

- [ ] The ladder (`CallVideoQuality`) and `applyCameraQuality()` run **only on the UI thread**.
- [ ] `IceDiagnostics.handoverPath(report)` reads the raw report. Either compute it in step 2 on the stats thread and pass the result along, or drop it. Don't keep the `RTCStatsReport` alive across threads.
- [ ] `stopStatsLogging`: keep both `statsGeneration++` and `callVideoQuality?.pause()`.
- [ ] The media-change observer and `endCall` call `CallDiagnosticsCollector.resetQpBaseline()` / `reset()` from the UI thread. Post them to `statsHandler` (see 2.1).
- [ ] Recheck **R7** (a late stats reply pauses the ladder): the reply now takes two thread hops. If the loop's guards drop late replies more often, note it in the R7 entry. Don't change the ladder rules.

### 2.5 Finish the merge

- [ ] `git grep -n '<<<<<<<\|>>>>>>>'` finds nothing.
- [ ] Commit the merge: `Merge branch 'main' into quality`.

## Step 3: Verify the merged `quality`

- [ ] `JAVA_HOME=/path/to/jdk ./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --no-daemon`
- [ ] All unit tests pass (expect ~320). Lint: 0 errors. Both APKs built.
- [ ] Note the test count for the release notes.

## Step 4: Phone check ⛔

- [ ] ⛔ Ask the user whether to run the phone check now or skip it for this release. Don't run anything on the phones without the user's OK. The user starts the calls.
- If yes, a short version of `docs/CALL_QUALITY_PHONE_TESTS.md`, S24 (`RZCY81J6EBT`) + a second phone:
  - [ ] Call connects; the notification shows a running timer.
  - [ ] `adb logcat -s DirectVC | grep CALL_QUALITY`: `mode`, `rung` and `bwe_kbps` are logged each second; SD shows `rung=540p30` on a good link.
  - [ ] SD / HD / FHD on each side: the lower choice wins.
  - [ ] Debug `thermal=on` → one rung down, still 30 fps, no camera restart.
  - [ ] A call against a phone on 2.0.1 connects. That phone sends HD; this one sends SD.

## Step 5: Merge `quality` into `main` ⛔

- [ ] ⛔ Ask the user before merging.
- [ ] Use a separate worktree, so the `quality` checkout isn't disturbed:
      `git worktree add <scratch>/vc-main main && cp local.properties <scratch>/vc-main/`
- [ ] In the worktree, merge without committing, drop the 3 `quality`-only files, then commit:
      ```
      git merge --no-ff --no-commit quality
      git rm -q upgrade.md docs/CALL_QUALITY_IMPLEMENTATION.md docs/QUALITY_MERGE_PLAN.md
      git commit -m "Merge branch 'quality': SD/HD/FHD modes and the call quality ladder"
      ```
      It should be conflict-free after Step 2.
- [ ] Check `git ls-tree -r --name-only HEAD | grep -E 'upgrade.md|CALL_QUALITY_IMPLEMENTATION|QUALITY_MERGE_PLAN'` prints nothing.
- [ ] Side effect: `main` now records these files as deleted. A later `git merge main` into `quality` would delete them
      on `quality` too. If that happens, restore them there (`git checkout <commit-before-merge> -- <files>`) and commit.

## Step 6: Version 2.0.2

In the `main` worktree, the same 3 files as `6825181`:
- [ ] `app/build.gradle`: `versionCode 16`, `versionName "2.0.2"`.
- [ ] `app/src/main/java/com/directvc/session/SessionCrypto.kt`: `APP_VERSION = "2.0.2"`. It's only sent in the hello and never compared, so it's safe with 2.0.x.
- [ ] `README.md`: `Current release: **2.0.2** (Android version code **16**).`
- [ ] Rerun the Step 3 command in the worktree. All green.
- [ ] Commit: `release: prepare version 2.0.2`.
- [ ] Tag: `git tag -a v2.0.2 -m "DirectVC 2.0.2"`.

## Step 7: Push and release ⛔

- [ ] ⛔ Ask the user before pushing. Then `git push origin main v2.0.2`.
- [ ] Assets in a scratch folder: `app-debug.apk`, `app-release-unsigned.apk`, `SHA256SUMS` (`sha256sum` of both APKs).
- [ ] `gh release create v2.0.2 --repo stark0908/directvc --title "Reminder v2.0.2" --notes-file notes.md <assets>`.
      Run it from the repo directory or pass `--repo`; from the scratch folder `gh` can't find the repo.
- [ ] Notes: use the same structure as v2.0.1 (`gh release view v2.0.1`). Content:
  - **New:** SD / HD / FHD video quality setting (default SD = 540p). The lower choice of the two phones wins.
  - **Call quality:**
    - automatic quality ladder 720p30 → 144p15 based on the measured upload, 30 fps on every rung except the floor;
    - no camera restart on network or heat changes;
    - heat limits only at SEVERE (one rung down, 30 fps kept);
    - the bandwidth estimate is no longer reset on quality changes;
    - faster switch from a dead Wi-Fi (ICE receiving timeout 2.5 s);
    - the mobile data backup now has the required permission.
  - **Compatibility:**
    - Calls work with 2.0.x.
    - An older phone reads SD as HD, so it keeps sending HD.
    - **Upgrade note:** users who had HD selected (the old non-FHD default) are moved to SD. FHD stays FHD.
  - **Known limits:** list R5–R9 from `docs/CALL_QUALITY_IMPLEMENTATION.md` in one line each. FHD and the ladder's climb speed haven't been phone-tested.
  - **Verification:** the test count, lint, and the phone check result (or "not phone-tested" if Step 4 was skipped).
  - **Downloads:** same three bullets as v2.0.1.
- [ ] `gh release view v2.0.2` shows the 3 assets and is not a draft.
- [ ] Remove the worktree (`git worktree remove …`).

## Step 8: Report

Report back to the user, briefly:
- the release URL;
- the commits merged;
- how each of the 4 conflicts was resolved;
- the test and lint results;
- whether the phone check ran;
- anything skipped.

Don't push `quality`, don't delete `quality` / `quality-debug` / `efficiency`, and don't start R5–R9.
