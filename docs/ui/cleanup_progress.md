# UI cleanup progress

Updated: 2026-11-11

## References

- [Target behavior, decisions and milestones](target_state_specification.md)
- [Existing implementation inventory](component_state_matrix.md) — static inspection, not device verification.

## Working approach

- One agent; no subagents. Keep reads, changes and updates focused to reduce token usage.
- Complete one small behavior change at a time; reuse existing patterns and introduce infrastructure only when needed.
- Preserve protocol/security behavior and unrelated work. Defer visual redesign.
- Update this file after each slice with changed files, verification and the next task; do not duplicate the specifications.

## Current status

- Stopped after the M8 checkpoint as requested. Wait for the next instruction before M9; stop/report after each milestone. One agent; no commits/pushes.
- M0/M1 preparation and M2–M8 implementation checkpoints covered: 7 of 8 implementation milestones. M9 remains open; device validation remains separate.
- E1/E3 verified against source and addressed incrementally; other findings still need verification.
- Measured Android Kotlin: 38 production files / 10,269 lines; 23 test files / 4,760 lines. `MainActivity.kt`: 3,472 lines. Counts are a starting snapshot, not test results.

## Completed: pairing cancellation (M2, first slice)

- Root cause: Reject only changed the screen; Back disconnected without clearing protocol state. Existing signaling generations already discard queued callbacks on disconnect.
- `MainActivity.kt`: Reject, Back and peer failure share cancellation; failed-screen retry starts pairing immediately.
- `pairing/PairingConnectionController.kt`: abort ephemeral state before disconnecting; completed durable pairing remains intact.
- `PairingConnectionControllerTest.kt`: four added sequence tests cover Reject, Back after Match, replacement attempts and leaving approval. No tests or production components removed; no new dependencies.
- Updated both reference documents for the changed behavior.

## Completed: atomic pairing storage (M2, second slice)

- `PairingRecord.kt` added: record, retry operation and process-only failed-write fence. `StorageManager.kt`: atomic checked save/clear using existing keys; production instances share the fence/candidate across recreation. Server/quality settings remain separate.
- `PairingManager.kt`/`PairingConnectionController.kt`: completion and approval use atomic writes; failed writes block pairing/approval/calling, preserve verified retry data, and survive cancellation. Unapproved replacement requires a successful checked clear.
- `UiState.kt`/`MainActivity.kt`: save-failure screen, Retry saving, and failure guards on startup/resume, connection and call entry points. No protocol changes, dependencies or test removals; old separate completion/approval writes removed.
- Added eight `PairingPersistenceTest` cases with fake preferences: atomic transactions, failed saves/approval/clears, immutable retry data, recreation/restart, legacy records and exceptions. These are behavior tests, not proof of Android durability.

## Completed: record validation and secure recovery (M2, third slice)

- `PairingRecord.kt`/`StorageManager.kt` classify unpaired/pending/approved/damaged records, including malformed types/base64/DER, without mutation. Legacy pending-code exceptions remain valid, including localized digits produced by the existing formatter.
- `PairingManager.kt`/`PairingConnectionController.kt` guard damaged data, retain pairing on server rejection, require a current record-matching reset request, and commit full clears before key deletion. Failed clears/deletions retain a process-only reset retry.
- `MainActivity.kt`/`UiState.kt`/`activity_main.xml`: damaged/rejected recovery screens and reset action; approved Pair Again uses screen lock, unapproved replacement uses checked clear. Removed unconditional auth-recovery clears and peer-ready resets. Unavailable credentials preserve the prior screen/data. No dependencies or tests removed.
- Added `PairingRecoveryTest` (8 tests), two persistence cases, and updated the approved-denial expectation. Actual credential dialogs/layout remain unverified. A credential result after activity recreation is deliberately ignored if its request is no longer tracked; request reset again.

## Completed: pairing ownership and connection/standby (M2/M3 checkpoints)

- `PairingWorkflow.kt` pure reducer + `PairingController.kt`: tagged transport/crypto/storage results, serialized events, stale-action guards, cancellation and indefinite transient retry. Activity verification callbacks/relay decisions removed; compare actions capture their intended ID. D15 checks suppress invalid transitions, clean up the matching client/protocol before publishing an internal error, preserve save fences, and fail fast after cleanup in debug.
- `DeviceLog.kt`: safe type-only transition summaries and 200-entry ring, included in diagnostics and crash logging. Eight workflow tests cover completion, duplicates, stale callbacks/actions, retries, invariant faults and privacy. Reset requests also match protocol phase/nonce to reject a result after a newer exchange starts.
- `common/Observable.kt`, `net/ConnectionController.kt`, `app/AppPresenter.kt`: shared observation, generation-scoped connection facts, existing transport backoff, and independent standby outcome memory. Standby renders the real title and preserves it through connection/presence changes until dismissal/new invitation. Five connection and two presenter tests added.
- M2 checkpoint: full suite 177 tests passed; lint 0 errors / 162 warnings. This is the first recorded lint baseline, after initial cleanup (not an untouched-code baseline).
- Activity-owned construction remains temporary: M7 must retain controllers/presenter in the process holder and remove every activity-bound callback/resource reference. Renderer splitting and lambda-free invitation/call state remain pending.

## Completed: invitations (M4 checkpoint)

- `call/CallController.kt`: serialized invitation decisions, attempt-scoped 45-second timers, deterministic glare, newer ringing replacement, and rejoin cleanup before a new handshake. `InvitationProtocol.kt` retains signing labels, freshness differences and replay checks.
- `ui/UiAction.kt` and invitation/ended `UiState`: typed actions capture attempt IDs; removed invitation action lambdas and activity invitation policy/timer fields. Persisted IDs alone no longer restore an active call.
- Eleven call-controller and five protocol tests cover crossed accept/cancel, stale callbacks/actions, replacement timers, glare, rejoin ordering and protocol compatibility. Two obsolete source-string assertions migrated to behavior coverage.
- M4 checkpoint: 200 tests / 30 suites passed, zero failures/errors/skips. Activity/process ownership and setup/resource callback fencing remain for M5/M7.

## Completed: setup, recovery and termination (M5 checkpoint)

- `CallController.kt`: 15-second handshake, 20-second connecting and single 60-second recovery deadlines; token/attempt guards, verified setup-progress gate, terminating/cleanup acknowledgement, retry after cleanup failure and frozen monotonic duration. `CallStateMachine.kt` remains a compatibility wrapper with production deadlines disabled; its standalone protocol fixtures retain legacy defaults.
- `CallCallbackScope.kt`/`EngineCallbacks.kt` fence session/SDP/ICE/media/codec results after UI dispatch and convert current callback exceptions to tagged failures. `DataChannelController.kt` uses per-channel observers and rechecks channel/attempt after dispatch. `WebRtcEngine.kt` closes a channel delivered after engine shutdown.
- `CallCleanup.kt` and `MainActivity.kt`: captured resource releases, best-effort completion with failed-release retries, no replacement setup before cleanup acknowledgement. Foreground signaling is shared across attempts; `RecoveryCoordinator.stop(keepConnection)` stops old recovery without dropping rejoin acceptance. Terminal notification failure still permits local cleanup.
- `ui/PeerMediaFacts.kt` retains peer camera/mute/hold/video-paused facts through screen reconstruction. Activity's separate wall-clock start field removed; owner duration includes recovery/rejoin and freezes on termination. Ended UI shows retained reason/duration, Call Again and Done; setup/recovery failures no longer auto-return to standby.
- Expanded controller tests and added callback, cleanup, data-channel and peer-fact suites; added a shared-signaling rejoin case to protocol integration tests. Removed two obsolete source-text checks for the superseded recovery-to-standby/security-exit policies; behavior replacements cover failure, cleanup, reason retention and stale results. No production dependencies added.
- Full unit suite: **218 tests / 33 suites, zero failures/errors/skips**. Debug compilation and lint passed: **0 errors / 160 warnings**. `git diff --check` passed. This is tested, not verified on devices.

## Completed: media (M6 checkpoint)

- `MediaController.kt` owns immutable `LocalMediaPolicy`, choices, permission/engine/video availability, restrictions, peer facts, actual route facts and consent/starting/active share phases. New calls reset choices; rejoin retains them. `UiState.kt`/`MainActivity.kt`/layout render restrictions separately from intent and show the confirmed route, including wired headsets.
- `ShareServiceRequests.kt`/`CallService.kt`: call/request-scoped service intents and one-shot acknowledgements replace the unscoped Boolean listener (E10). Late consent, service and projection-stop results are ignored; activity keeps the originating consent ticket and blocks overlapping dialogs. Capture success is required before active UI. Cancellation drops captured consent closures.
- `AudioRouter.kt` reports Android's actual communication device, rejects failed/unavailable selections and fences focus/device callbacks by generation/attempt. Removed legacy routing branches below the project's minSdk 33. API contract checked against [Android AudioManager](https://developer.android.com/reference/android/media/AudioManager); real route switching remains unverified.
- Permission checks run at pairing/call entry, resume, media connection and the existing one-second active duration tick. Camera/mic loss disables tracks and requests call cleanup with “Permission removed”; the next standby/call action shows the gate. Android process termination on revocation remains a platform limitation to validate. Encoder failures stop sharing and expose video unavailability.
- `CaptureRelease.kt`/`WebRtcEngine.kt`: native disposal proceeds after capture-stop failures; failed releases remain retryable, successful native releases are not repeated. `MainActivity.kt` reports media-action failures to call cleanup. No dependencies or tests removed; three existing policy tests adapted to immutable values.
- Added 20 media/release/request sequence tests and one call-outcome test. Full suite: **239 tests / 34 suites, zero failures/errors/skips**. Debug compilation/lint passed: **0 errors / 153 warnings**. `git diff --check` passed. Tested, not verified on devices. MainActivity: 3,259 lines. No commits/pushes.

## Completed: ownership and lifetime (M7 checkpoint)

- `app/DirectVcApplication.kt` + manifest lazily own `AppGraph.kt`; process-level pairing, connection and presenter survive view replacement. Existing workflow/effect code moved out of MainActivity. Engine, signaling, session, data-channel, audio, thermal, projection and stats callbacks retain application-context coordination, addressing E8. Crash/debug callbacks are installed on retained owners; debug text is observed without a static activity listener.
- `CallOwnerStore.kt` creates call/media owners per chain, keeps them through recovery/rejoin/ended presentation, and releases observers/deadlines on dismissal/replacement. Cleanup drops engine/router/coordinator references. Startup never promotes a stored call ID into a live session; EGL is graph-owned for the engine and recreated renderers.
- `UiAttachment.kt`, `CallVideoAttachment.kt`, `ForegroundLifetime.kt`: identity-guarded leases bind new sinks to the existing engine; stale old detach/stop cannot remove the replacement. Activity observers, UI timers, animations and native sinks detach on stop/destroy without closing a call. Configuration replacement preserves pairing/signaling; real backgrounding stops foreground-only pairing/standby signaling. `Observable.kt` suppresses callbacks unsubscribed during an in-progress emission.
- `CallService.kt` companion now contains constants only; share registry/consent tickets moved into the graph. Foreground start/stop commands carry attempt IDs (`ForegroundCallScope.kt`); stale commands are rejected, platform foreground failures/death report to the call owner. Service stopping uses its Android start ID ([API contract](https://developer.android.com/reference/android/app/Service#stopSelf(int))). Actual service timing remains unverified.
- `WorkflowLifetimeTest.kt`: 13 behavior tests cover same-engine reattachment, current media facts with no UI, sink/observer release, late old leases, configuration/background distinction, per-chain owners, recovery/rejoin, release failure and stale foreground commands. Existing source conventions were retargeted to moved code; the obsolete activity-callback string assertion is covered by media behavior tests. No tests/dependencies removed or added frameworks.
- Full suite: **252 tests / 35 suites, zero failures/errors/skips**. Debug compilation/lint passed: **0 errors / 149 warnings**. `git diff --check` passed. MainActivity: **1,953 lines** (M6: 3,259). No commits/pushes. Entire M7 is tested with fakes/static inspection, **not verified on devices**.

## Completed: rendering (M8 checkpoint)

- `ui/screens/ScreenRenderer.kt` dispatches to ten screen renderers. Shared defaults explicitly reset card/media visibility, text, enabled/clickable state, button styles and animations before each render. No renderer calls workflow owners or attaches native sinks. `ScreenViews.kt` binds activity-owned views; `CallChromeRenderer.kt` owns preview gestures, overlay layout and cancellable chrome animations.
- `app/UiLocalState.kt` collects controls, focus, preview drag/anchor/stash, sheet, diagnostics and quality-expansion state. `AppPresenter.screen()` produces a data-only `ScreenModel`, including the rendered call ID and cancel availability. MainActivity is **894 lines** (M7: 1,953), within the 800–1,000 target. Removed obsolete view fields/binding assignments, unused wrappers and the unused legacy-dialog placeholder; retained native sink/lifecycle responsibilities.
- `UiState.Error` now carries `UiAction`, with no action closures in screen models. Pairing/recovery/error buttons dispatch typed actions; match/reject/cleanup retain their originating IDs. Error snapshots can be retained by AppGraph without capturing an activity. Reset-error return reconciles current call facts. Approval-check feedback is explicit state. Preview surface sizes remain unchanged; no visual redesign.
- `ScreenRendererTest.kt`: nine Robolectric behavior tests inflate the real layout. All **900 ordered transitions across 30 screen variants** compare visibility, text, enabled/clickable state, alpha/translation, image and background resource IDs. Additional sequences cover action IDs, cleared listeners, approval feedback, remote-overlay priority, PiP, delayed auto-hide, preview stashing/restoration and clearance/focus. One obsolete hangup source-string test was replaced by behavior coverage; remaining moved-code conventions were retargeted.
- `app/build.gradle`: Robolectric 4.13 and Android resources are enabled for tests only (D10); no production dependency added. UI duration updates respect PiP/control visibility; open settings refresh their call/standby sections on call-screen changes, and diagnostics resume after view restart.
- Full suite: **260 tests / 36 suites, zero failures/errors/skips**. Debug compilation/lint passed: **0 errors / 147 warnings**. `git diff --check` passed. JVM renderer tests do not verify native rendering, actual Android window/service behavior or appearance on phones. No commits/pushes.

## Next: visual design (M9), only after a new instruction

- Apply the agreed appearance after the behavioral/renderer cleanup. Review every target requirement and current mockup gap; keep device checks explicit. Stop/report after M9; do not treat mockup resemblance or passing JVM tests as device evidence.

## Remaining order

Visual design. M8 is complete; M9 is the remaining implementation milestone. Follow-up audit must cover every target requirement, not only test counts.

## Verification and limitations

- Latest full Android unit/lint run: **260 tests, 36 suites, zero failures/errors/skips** (`./gradlew testDebugUnitTest lintDebug --no-daemon --console=plain --max-workers=1`). Debug compilation passed; lint **0 errors / 147 warnings** (M8).
- Use focused behavioral tests per slice and broader checks at integration checkpoints.
- Device testing is unavailable. Track Android lifecycle, PiP, permissions, capture and two-phone timing as needing device checks.
- Needs device check for this slice: Reject/Back UI wiring, retry UI, and peer reconciliation after one phone cancels following Match.
- Device checks: actual disk failures/process death; damaged/rejected recovery layout; save/reset retry after recreation; screen-lock success/cancellation/unavailability and re-request after recreation.
- M5 device checks: secure handshake/ICE/cipher callback ordering, crossed end/recovery/rejoin on two phones, Call Again/Done wiring, actual native resource disposal, foreground service transitions and background/foreground ended-screen retention. Capture consent/service races now have M6 unit coverage; activity/process/controller retention now has M7 fake coverage, with device validation pending.
- M6 device checks: consent denial/system stop, end/rejoin while consent or service startup is pending, capture/disposal failures, camera/mic revocation (including process kill), focus loss/ducking, Bluetooth/wired disconnects, effective transmission/indicator agreement and restriction text in portrait/landscape/PiP. Activity/process retention now uses M7 graph/lease ownership; device validation remains pending.
- M7 device checks: recreate during pairing/ringing/setup/active/recovery/ended/sharing; old view detachment and new video rendering; screen-lock/consent results across recreation; PiP/background/notification return; service failure/kill/start-stop timing; process death must return to an interrupted-call hint with no live restore.
- M8 device checks: visual/layout appearance in portrait/landscape, PiP entry/exit and hidden controls, open settings across call transitions, preview dragging/snapping/stashing with real SurfaceViews, and accessibility/hit targets. Robolectric covers view properties, not native pixels or window composition.
- M8 `MainActivity.kt`: 894 lines. M8 pre-check: 16 GiB free storage / ~3.6 GiB available RAM, no swap; keep Gradle workers limited and recheck before large downloads.

JDK for Gradle: `/path/to/jdk`.
