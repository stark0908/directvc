# DirectVC: Proposed Target-State Specification

## Purpose and status

This document is the target design and cleanup plan for DirectVC's UI and call logic. The architecture direction (controllers outside the activity, pure reducers, attempt-scoped effects, lambda-free UI state) is agreed; items marked **open decision** still need product agreement. The [current UI state matrix](component_state_matrix.md) inventories the existing implementation.

The analysis is based on reading the code. No phone testing is available, so automated tests are the only verification; Android-only behavior is tracked under "Needs device check" in [refactor_guide.md](refactor_guide.md), which is the implementing agent's entry point.

The goals are to:

- Make behavior predictable and understandable without a single giant state machine.
- Give each fact an authoritative owner and each asynchronous operation an identifiable lifetime.
- Render the UI from current facts, rather than letting unrelated callbacks independently change screens.
- Handle cancellation, repeated and late events, interruptions, restoration, and disagreement between phones deliberately.
- Improve the existing Android Views application incrementally, preserving protocol and security behavior where appropriate.

This design does not require Compose, Hilt, coroutines, a new dependency, a new module, or a rewrite. Observation uses a small listener-based holder instead of `StateFlow`; this keeps the release APK free of extra libraries (minification is currently disabled, so every dependency ships in full).

## Evidence from the current implementation

Checked by reading the code on 2026-11-10. Line links can drift as the code changes.

Cleanup update (2026-11-11): E1's cancellation path is implemented, including Back and fresh retry. Controller/signaling sequence tests pass; activity wiring and two-phone behavior remain unverified on devices. See [cleanup progress](cleanup_progress.md). Findings below retain the original inspection baseline.

E3 cleanup (2026-11-11): completion and approval now use checked atomic record writes; failed writes retain a process-only retry candidate and block approval/calling, and pairing replacement uses checked clears. Durable records are classified without auto-clearing damage; server rejection retains pairing; approved-device recovery requires a current screen-lock confirmation. Reset commits must succeed before key deletion, with fenced retries on failure. Persistence/recovery tests and the full Android unit suite pass; no device durability or credential-dialog claim is made.

M2/M3 checkpoints (2026-11-11): pairing exchange decisions now use a pure reducer and attempt-scoped controller with D15 cleanup/failure behavior. Connection facts use a generation-scoped controller; standby outcomes use independent presenter memory and render their real titles (E2). Controllers are constructed in the activity temporarily; process/service ownership moves in M7. M4 invitations and M5 call lifecycle are implemented at unit/integration checkpoints (see the update below). Media, process lifetime, render splitting and visual design remain pending. Current evidence is in [cleanup progress](cleanup_progress.md).

M4/M5 checkpoints (2026-11-11): `CallController` now owns invitation policy, setup/recovery deadlines, termination acknowledgement and monotonic call duration. `CallCallbackScope`/`EngineCallbacks` fence asynchronous session, engine and SDP results; data-channel observers also carry channel identity. `CallCleanup` captures releases and retries only failures. Rejoin preserves shared signaling, local choices and duration; reconstructed in-call screens use retained peer facts. Ended screens retain reason/duration and offer Call Again/Done. E4 is wrapped in production (legacy machine timers disabled); E5–E7/E9/E11 are covered by the new unit sequences. Activity/service retention and capture consent remain M6/M7; no device verification is claimed.

M6 checkpoint (2026-11-11): E10 is addressed by attempt/request-scoped consent, service acknowledgements and projection callbacks. Media restrictions, route facts, per-call reset and release retries have unit coverage. At the M6 checkpoint, controller/service references were still activity-bound; M7 below supersedes that limitation. No device verification is claimed.

M7 checkpoint (2026-11-11): `DirectVcApplication` lazily owns `AppGraph`. Pairing, connection and standby presentation survive recreation; `CallOwnerStore` creates call/media owners per call chain and retains ended presentation until dismissal/replacement. Engine/session/signaling/data-channel/focus/thermal/capture/statistics callbacks target application-context coordination, addressing E8. The service companion contains constants only. Activity observers and identity-guarded video/foreground leases attach on start and detach on stop/destroy; configuration replacement keeps workflows alive. Native view sinks detach without closing the engine, and no persisted call hint is promoted into live state. Fakes cover attachment/owner sequences; the entire milestone still needs device checks.

M8 checkpoint (2026-11-11): screen rendering is split into `ui/screens/*Renderer`, with shared explicit resets and activity-owned `UiLocalState`/`ScreenViews`. `AppPresenter` maps current screen/call facts into a data-only `ScreenModel`; pairing/error/recovery actions are typed, including attempt-scoped cleanup retry. `UiState` contains no action lambdas. MainActivity is 894 lines. Nine test-only Robolectric tests cover 900 ordered transitions across 30 screen variants plus actions, PiP, overlays, delayed callbacks and preview behavior. Full suite: 260 tests; lint: 0 errors / 147 warnings. M9 visual design and actual device checks remain open.

The second column is a **code fact** that was confirmed by reading the source. The third column is the **likely impact**, reasoned from the code but **not reproduced** on a running app. Fixes must be proven with tests of the code fact; do not claim a user-visible bug is fixed when it was never reproduced.

### Findings

| # | Confirmed in code | Likely impact (not reproduced) | Addressed in |
| --- | --- | --- | --- |
| E1 | The [Reject button](../../app/src/main/java/com/directvc/MainActivity.kt#L450) only calls `setUiState(Pairing.Failed(…))`. It does not call `abortPairing` or disconnect signaling. | The pairing manager stays in its compare phase and keeps listening, so a later peer message is still processed by a "failed" attempt. | M2, decision 7c |
| E2 | The [standby renderer](../../app/src/main/java/com/directvc/MainActivity.kt#L1296) sets the title to "User is Online" whenever the peer is online, ignoring `peerLabel`. | "No Answer", "Missed Call", "Call Declined" and "Call Cancelled" titles never appear. | M3, decision 4c/5 |
| E3 | [`onPairingDone`](../../app/src/main/java/com/directvc/pairing/PairingManager.kt#L168) saves pinned key, lock, approval flag and pending code through four separate `SharedPreferences.apply()` calls in [StorageManager](../../app/src/main/java/com/directvc/pairing/StorageManager.kt#L53). | A process kill between writes can leave a partial pairing record. | M2, decision 7b |
| E4 | [`CallStateMachine.transitionTo`](../../app/src/main/java/com/directvc/call/CallStateMachine.kt) accepts any transition; validity depends on each caller's guards. | Rules are scattered and easy to break when editing a caller. | M5 |
| E5 | On `CONNECTED`, the [call-state listener](../../app/src/main/java/com/directvc/MainActivity.kt#L2172) restarts the call timer; leaving `CONNECTED` stops it. Recovery rebuilds `InCall` without the peer hold and paused-video fields. | The timer resets after every reconnect, and peer indicators can be lost. | M5, decision 4a |
| E6 | [Invitation handlers](../../app/src/main/java/com/directvc/MainActivity.kt#L2651) decide using `currentUiState` together with call phase and IDs. | Changing what is on screen changes which protocol events are accepted. | M4 |
| E7 | `UiState` holds lambdas (`onStartCall`, `onAccept`, `onDecline`, `onCancel`, `onRejoin`) that capture attempt IDs at creation time. | A button from an older screen can act on a newer attempt. | M4 |
| E8 | [`WebRtcEngine`](../../app/src/main/java/com/directvc/call/WebRtcEngine.kt#L96) stores its listener as a `private val` (the activity that created it). [`CallService`](../../app/src/main/java/com/directvc/call/CallService.kt#L33) exposes the engine, router, signaling client and EGL as mutable companion globals. | `onDestroy` keeps the engine alive when the activity is not finishing, so if the activity is recreated during a call, [reattachment](../../app/src/main/java/com/directvc/MainActivity.kt#L930) reuses the engine while its callbacks still target the old activity, keeping it in memory. The new activity rebuilds `InCall` from its own fresh fields, so mute, camera and peer flags may show defaults. Rotation and screen-size changes are handled by the manifest; other changes such as a dark-mode switch (`uiMode`) are not, so they would recreate the activity. | M7 |
| E9 | The [media-connected callback](../../app/src/main/java/com/directvc/MainActivity.kt#L2891) checks only the call phase and uses whatever `webRtcEngine` is current. | A callback from an older engine is indistinguishable from the current one in the same phase. | M5 |
| E10 | The [screen-share service listener](../../app/src/main/java/com/directvc/MainActivity.kt#L3137) is a global in `CallService` and is not cleared when the call ends (`terminateCallLocally` does not reset it). If it fires after the call ended, `webRtcEngine` is null, so nothing is captured, but it still sets `isScreenSharing = true`, shows the share indicator and raises the refresh rate. | The share indicator can show with no call. The window is narrow (the call must end between the consent result and the service update). | M6 |
| E11 | The [invitation timeout](../../app/src/main/java/com/directvc/MainActivity.kt#L2516) checks only the screen type, not the invitation ID. From reading the code, every new invitation cancels the previous timer first, so it appears safe today (sequence not run). | Fragile: any new code path that forgets to cancel would time out the wrong invitation. | M4 |

### Cannot be verified without devices

No phone testing is available, so these stay as risks. Code touching them follows the extra-caution rules in [refactor_guide.md](refactor_guide.md).

- Behavior across process death, and with Android's "Don't keep activities" setting.
- Two-phone timing of crossed messages (accept vs. cancel, end vs. reconnect).
- Real audio focus, PiP and screen-capture behavior per Android version.

## Proposed ownership

The table describes responsibilities, not a requirement to create one new class per row. Existing components should retain responsibilities where they already fit. A responsibility can be introduced gradually behind an existing interface.

| Owner | Owns | Does not establish |
| --- | --- | --- |
| Android permission adapter | Current permission observations, permission request results, and screen-capture consent results. | Pairing, server authorization, or an active call. |
| Pairing owner | The local pairing attempt, verification phase, completion and cancellation; requests durable pairing writes. | Current server authorization or media connectivity. |
| Pairing storage | Durable identity and pairing records and their validity on read. | That a live pairing exchange or call still exists. |
| Signaling owner | Connection generation, server transport/authentication status, and last known peer presence. | Actual direct media connectivity or current remote intent beyond received messages. |
| Call owner | The current invitation or call attempt, phase, correlation, recovery and termination decisions. | Android permission grants or the actual state of each media track. |
| Session/protocol components | Verification and exchange of protocol messages for the relevant attempt. | UI truth independent of the call owner. |
| Media owner | User media choices, effective track availability, screen-sharing session, audio route, and last known peer-media facts. | Whether the server has authorized the device or an invitation should be accepted. |
| UI presenter | A renderable screen and available actions derived from relevant owner states, plus local presentation details. | Independent protocol truth or permission to claim an effect succeeded. |
| Android/service | Actual platform permission, lifecycle, foreground service, audio focus, PiP, and capture behavior. | Durable app-level call state after process death. |

### Event processing and effects

Each workflow must have a defined serial order for its own events. This does not require a global event queue or a new framework. A practical implementation might serialize relevant callbacks on the existing main thread, provided the ownership and thread boundaries are explicit and long-running work does not block it.

`CallStateMachine.transitionTo` accepts any transition (E4). When a workflow is migrated, list its callers and define each event, guard, next state and effects in one reducer instead of moving unrestricted `transitionTo` calls elsewhere.

A transition should be described as:

> Current state + event + guard → next state + requested effects

Examples of effects include sending a message, starting a timer, writing storage, starting media, requesting an Android permission, or releasing a resource. The effect's result returns as an event; a request is not itself proof of success. An effect must be associated with the operation that requested it so a late result cannot affect a replacement operation.

Use existing connection generations and call-attempt IDs where they already apply. Give pairing attempts, timers, and screen-share requests equivalent correlation only where needed. Each owner defines how it treats invalid events: ignore a stale event, record an unexpected condition, or reject a security-sensitive input. Do not assume all invalid input should be silently ignored.

The invitation timeout (E11), media-connected callback (E9) and screen-share listener (E10) must carry the attempt (and, for sharing, request) ID and be checked when their result is consumed, not only when launched. A phase check alone cannot distinguish two operations in the same phase.

**Cross-owner ordering:** An owner publishes facts or sends an event to another owner rather than directly changing that owner's private state. The recipient validates the event against its current operation. Effects can complete in a different order from the order in which they were requested; the recipient must recheck the operation identity when consuming the result.

## Target code architecture

### Root cause being addressed

**Original inspection baseline (superseded by M2–M8 above):** `MainActivity.kt` was about 3,500 lines with roughly 130 mutable fields. It implements `CallStateListener`, `SignalingListener`, `WebRtcEventListener`, `CodecErrorHandler`, `DataChannelListener`, `MediaWatchdogListener`, `AudioFocusListener` and `ThermalListener`, and also renders, runs timers and makes protocol decisions. Every callback writes into that shared field set, which is the common source of stale callbacks, half-reset views and lost flags. Additional contributors:

- `UiState` carries lambdas (`onStartCall`, `onAccept`, `onDecline`, `onCancel`, `onRejoin`). A button bound to an old screen can act on a newer attempt.
- `CallStateMachine` is an enum plus an unrestricted `transitionTo`; the real call state (attempt ID, invitation timer, flags) lives in activity fields.
- `CallService`'s companion object exposes `activeEngine`, `activeSessionRouter`, `activeSignalingClient` and `activeEglBase` as mutable globals, while the engine retains the activity as its listener.

### Components

| Component | Kind | Responsibility |
| --- | --- | --- |
| `PairingController` | Plain Kotlin, main thread | Pairing attempt lifecycle; delegates crypto to `PairingManager`; requests durable writes. |
| `CallController` | Plain Kotlin, main thread | Invitation, setup, recovery and termination for one current attempt. Replaces activity call fields and wraps or replaces `CallStateMachine`. |
| `MediaController` | Plain Kotlin, main thread | User media choices, `LocalMediaPolicy`, effective track status, screen-share session, audio route, last known peer-media facts. |
| `ConnectionController` | Plain Kotlin, main thread | Wraps `SignalingClient`: generation, auth status, presence. |
| `EffectExecutor`s | Per controller | Perform effects (send, timer, engine, storage, Android request) and post tagged results back as events. |
| `AppPresenter` | Plain Kotlin | Combines controller states and UI-only state into one `ScreenModel`. |
| `AppGraph` | Process-wide holder | Holds the pairing and connection controllers for the life of the process, and the call and media controllers while a call exists. Created lazily from the application context. |
| `CallService` | Android service | Keeps the process in the foreground during a call (notification, foreground-service types). Does not own decision logic; no mutable companion globals. |
| `MainActivity` | Android activity | Binds views, lifecycle, permissions, PiP; attaches to the controllers in `AppGraph` as an observer; forwards taps as actions; renders `ScreenModel`. Target size roughly 800–1,000 lines. |
| `ui/screens/*Renderer` | Plain classes | One renderer per screen; each sets every view it owns on every render. |

**Lifetime is decided per workflow**, not by putting everything in one place:

| Workflow | Lifetime | Holder |
| --- | --- | --- |
| Pairing | While the app process lives; pairing only runs with the app open. | `AppGraph` |
| Connection / standby | While the process lives; disconnects in background per [D3]. | `AppGraph` |
| Call (invitation → end) and media | One call attempt chain, from invitation to ended. Created at call start, released at end. | `AppGraph`, with `CallService` keeping the process foreground during the call. |

Implemented in M7 with `DirectVcApplication` (manifest registered) and lazy `AppGraph`. Activity observers/video sinks attach on start and detach on stop/destroy. Configuration replacement preserves pairing/signaling; real backgrounding cancels foreground-only pairing and disconnects standby. Call/media owners survive recovery/rejoin and ended presentation, then release observers/deadlines before a new chain. Engine and platform listeners retain application-context owners; the service retains notification state only. Screen-share consent tickets and service requests live in the graph. The shared EGL context serves live engines and recreated renderers; it is not activity-owned. Process death starts without live owners and keeps the persisted ID as an interrupted-call hint.

### Reducer and effect pattern

Default pattern (the M2 plan may adjust it after review; later milestones then follow the adjusted pattern). Each controller keeps its decision logic in a pure function:

```kotlin
sealed interface CallState {
    object Idle : CallState
    data class Outgoing(val attemptId: String) : CallState
    data class Incoming(val attemptId: String) : CallState
    data class Setup(val attemptId: String, val phase: SetupPhase) : CallState
    data class Active(val attemptId: String, val startedAtMs: Long) : CallState
    data class Recovering(val attemptId: String, val startedAtMs: Long) : CallState
    data class Ended(val attemptId: String, val outcome: CallOutcome) : CallState
}

data class Transition<S, E>(val state: S, val effects: List<E> = emptyList())

fun reduce(state: CallState, event: CallEvent): Transition<CallState, CallEffect>
```

Rules:

- The attempt ID lives inside the state, not in a separate field. Every event that belongs to an attempt carries its ID; `reduce` returns the state unchanged for a mismatched ID.
- `reduce` has no Android, I/O, clock or random access. Time and IDs arrive in events.
- Unhandled `(state, event)` pairs are explicit: ignore, log as unexpected, or reject as a security failure.
- The controller is the only caller of `reduce`. It stores the new state, notifies observers, then hands effects to the executor.
- Effect results return as events tagged with the originating attempt ID (`TimerFired(attemptId, TimerKind.Invitation)`, `MediaConnected(attemptId)`, `ShareConsentResult(attemptId, requestId, …)`).
- Timers are effects (`StartTimer(attemptId, kind, delayMs)` / `CancelTimer`). The executor keys runnables by attempt and kind, so cancellation cannot hit a newer timer.

### UI actions instead of lambdas

`UiState` / `ScreenModel` holds only data. Buttons dispatch typed actions:

```kotlin
sealed interface UiAction {
    data class AcceptCall(val attemptId: String) : UiAction
    data class DeclineCall(val attemptId: String) : UiAction
    data class CancelCall(val attemptId: String) : UiAction
    object StartCall : UiAction
    object ReturnToStandby : UiAction
    // pairing, media, settings actions …
}
```

The controller validates the ID against its current state, so a tap on a stale screen cannot affect a replacement attempt.

### Observation without coroutines

```kotlin
class Observable<T>(initial: T) {
    var value: T = initial
        private set
    private val observers = mutableListOf<(T) -> Unit>()
    fun set(v: T) { if (v != value) { value = v; observers.toList().forEach { it(v) } } }
    fun observe(o: (T) -> Unit): () -> Unit { observers += o; o(value); return { observers -= o } }
}
```

Main-thread only. The activity keeps the returned unsubscribe functions and calls them in `onDestroy`.

### Rendering

- `render(model)` dispatches to a single screen renderer. Each renderer sets visibility, text and enabled state for every view in its group, so nothing carries over from the previous screen.
- Presentation-only state (controls visibility, video focus, preview position, open sheet, diagnostics) moves into a small `UiLocalState` data class owned by the activity, not loose fields.
- Rendering never calls controllers or starts workflow effects. Activity bindings own lifecycle/native sink attachment; preview/chrome timers and animations end with the views.

Implemented in M8: shared view defaults plus a renderer for each screen; data-only actions/model; presentation state in `UiLocalState`. The actual layout is exercised by Robolectric transition/action tests. Pixel appearance, native surfaces and Android windows remain device acceptance criteria.

### Durable pairing record

Keep the **existing preference keys**, but write the four pairing fields together through one `SharedPreferences.Editor` (one `commit()`), wrapped in a `PairingRecord(pinnedPeerKey, locked, approved, pendingCode)` read model [D11]. The server address remains a separate setting and is not part of that write. Because the keys do not change, existing installs read exactly as before; no migration code is written.

On save failure, show "Pairing couldn't be saved", block approval and calling, and offer "Retry saving" [D12]. Retry uses exactly the same verified in-memory data, with no re-derivation or new protocol messages, and is available only in the current app session. After restart, paired only if a complete valid four-field record is on disk. A failed `commit()` may update preferences in memory or reach disk; within the current session, a failed save cannot establish pairing. Before starting a new attempt with an old unapproved pairing, clear the old pairing with a checked `commit()`; if it fails, show the save error and do not start the attempt.

A record is **damaged** only for combinations the current code cannot legitimately produce (for example, locked with no pinned key). A missing pending code after approval is normal and is not damage. An approved record with a leftover pending code from an older version is also retained and rechecked with the server [D16]. A legacy locked, unapproved record with a pinned key but no pending code is retained as pending: older versions could stop between separate writes, and the existing flow rechecks authorization. The existing "identity key missing with pinned peer" path is kept. If an updated install's old data is damaged, the user re-pairs; the owner accepted this on 2026-11-10.

### Package layout

```
com.directvc
├── app/        MainActivity, AppPresenter, UiLocalState, AppGraph
├── ui/screens/ one renderer per screen
├── pairing/    PairingController, reducer, PairingRecord, existing PairingManager/Storage
├── call/       CallController, reducer, effects, CallService, existing engine/recovery
├── media/      MediaController, LocalMediaPolicy, screen share, audio routing
├── net/        ConnectionController, SignalingClient
└── common/     Observable, EventLog, invariant helpers
```

Target file size is under about 500 lines; a file growing past that is a signal to split by responsibility.

## Shared rules for rendering and actions

The presenter combines independently owned facts into a screen model. It does not create a separate persistent state for every theoretical combination.

1. A current call takes precedence over standby. A lost signaling connection may be shown during a direct call without declaring that the call has ended.
2. The call owner gates actions: a new invitation or attempt is not created while an incompatible attempt is current, unless an explicitly chosen replacement rule allows it.
3. Pairing and server authorization are prerequisites for starting a new call. A historical approval record is not proof of current server authorization.
4. Android permission, audio-focus, PiP, and capture outcomes come from Android. Requesting one does not prove it succeeded.
5. Media user intent and effective transmission are separate. The UI must not equate “not muted” with proof that audio is actually being sent.
6. Presence is the last known server observation, not a guarantee that the other phone can receive an invitation.
7. A UI action must identify its intended current operation where relevant; an action retained from an old screen cannot mutate a replacement attempt.
8. Presentation details such as expanded preview, settings sheet, diagnostics, and controls visibility do not themselves create or terminate a call.

## Workflow specifications

The following tables are the target behavior, with the [product decisions](#product-decisions) applied (cited as [D1], [D2a] and so on). A transition applies only to the current operation and its guards. Unless specified otherwise, duplicate events do not repeat side effects; events from an invalidated operation cannot advance the current one. Rows summarize meaningful phases rather than every independent visual combination.

### 1. Permissions

**Current:** The activity checks camera and microphone and, on relevant Android versions, notifications. It offers permission request or settings. Screen capture uses a separate system consent flow.

**Proposed owner:** Android permission adapter; Android is authoritative about grants.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Checking | Grants read → ready or needs permission. | Brief loading state; no unavailable action is presented as ready. |
| Needs permission | Grant action → requesting; ask Android for the relevant permission. Settings action → launch app settings. | Explain which capability needs attention; offer an appropriate action. |
| Requesting | Android result → ready or needs permission; refresh actual grants. | Android dialog; prevent duplicate requests for the same pending operation. |
| Ready | Any of camera, microphone or (Android 13+) notifications missing at startup or before a new call → needs permission [D1]. Camera or microphone revoked during an active call → end the call (reason "Permission removed"), then permission gate [D8]. | Permission gate; pairing and calling are blocked until all three are granted. |

**Persistence and lifecycle:** Recheck Android on startup, return from settings, and when a capability is needed. Never use a stored Boolean as the authority for a grant. Activity recreation observes the latest result; after process death the app checks again rather than assuming a pending request succeeded. Projection consent is session-scoped and handled separately from ordinary grants.

**Invariants:** No camera, microphone, or screen-share indicator may claim an active capability solely because a request was made. A duplicate or late result is accepted only if relevant to the pending request and current operation.

**Decided:** [D1] All three permissions are required; audio-only calling is not supported. [D8] Revocation mid-call ends the call.

### 2. Pairing and approval

**Current:** Pairing protocol state, pairing-room admission, activity UI, stored pairing facts, and server approval are distributed across existing components. Pairing completion is followed by call-mode authentication to confirm server approval. Reject and Back now abort ephemeral pairing state and disconnect (E1 cleanup, 2026-11-11). Completion and approval each save the four-field record through one checked commit, with failed-write fencing and retry. Record classification, damaged-record recovery and approved-device screen-lock recovery are implemented incrementally (E3 cleanup, 2026-11-11); the full controller/reducer migration remains pending.

**Proposed owner:** Pairing owner coordinates the local attempt and delegates cryptographic checks to the existing pairing manager. Signaling supplies connection and authentication events; storage supplies durable facts.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Unpaired | Start with valid address → connecting; create a new pairing attempt and connect in pairing mode. Invalid address → actionable validation error. | Setup, address/settings, Start Pairing. |
| Connecting | Pairing-room authentication → waiting for peer. Transient transport loss → remain connecting and retry; room closed or non-retryable authentication failure → unavailable/closed. | Progress or retrying status, meaningful terminal error when applicable, cancel. |
| Waiting for peer | Peer available → exchanging; begin protocol. Transient transport loss → remain in the pairing workflow and retry transport. Cancel → unpaired; invalidate attempt and disconnect/abort as appropriate. | Waiting or retrying status, cancel. |
| Exchanging | Valid derived code → compare. Invalid protocol/security result → failed; clean up attempt. | Verification progress, cancel. |
| Compare | Match → confirming; send confirmation. Reject → mismatch-failed; invalidate and abort the attempt and disconnect pairing signaling [D7c]. Back → unpaired; invalidate and abort. | Display code, Match and Reject. |
| Confirming | Valid completion for this attempt → persist one `PairingRecord` → approval pending. Cancel or Back → unpaired; invalidate and abort the attempt, save nothing [D9]. Failure → failed. | Waiting for peer confirmation, with Cancel. |
| Approval pending | Successful call-mode authorization → paired/approved. Check/retry → request a fresh authorization check. | Approval guidance and code/command when available; copy and check actions. |
| Mismatch-failed | Try Again → connecting with a completely fresh attempt [D7c]. | "Codes didn't match – pairing cancelled" and Try Again. |
| Unavailable / closed / failed | Retry → a new attempt or check, as appropriate. Cancel → safe prior state. | Specific reason and recovery action. |
| Paired | Explicit authorized reset → clear pairing record and return to unpaired. Server rejects the device → server-rejected; keep the local record [D7a]. | Pairing status; reset subject to the device screen lock. |
| Server-rejected | Check again → fresh authentication. Reset pairing (screen lock confirmed) → clear record → unpaired. Never reset automatically [D7a]. | "Server no longer recognises this device", Check again and Reset pairing. |
| Damaged record (at startup) | Reset and pair again (screen lock confirmed) → clear record → unpaired. Never treated as paired or auto-cleared [D7b]. | "Pairing data is damaged" and Reset and pair again. |

**Persistence and reconciliation:** Persist the pinned peer key, pairing lock, and approval information needed to resume an approval check as one four-field `PairingRecord` in a single commit [D11]. Persist the configured server address separately. The local identity key remains owned by the keystore. Validate the pairing record on read. A stored approval is not proof of current server authorization: reconcile through authentication. Records classified as incomplete or inconsistent map to the damaged-record state [D7b], subject to the legacy record exceptions described above. A failed save blocks approval and calling, offers session-only Retry saving of the identical verified data, and after restart treats only a complete valid four-field record on disk as paired [D12]. Pairing transport retries have no elapsed-time deadline [D14]; the in-memory attempt ends on explicit cancellation or when its owning application process ends. Activity recreation alone does not end the process-owned attempt. After process death, do not restore an in-progress exchange; classify the durable pairing record and start a new attempt only through the normal flow. Do not restore nonces or retry payloads.

**Interruption and races:** Cancel or reject invalidates the attempt and initiates appropriate cleanup. A later peer completion from that attempt cannot pin a key. A new attempt must not accept old connection or protocol callbacks. Duplicate completion cannot overwrite a later pairing. If the other phone confirms first, remain in the appropriate waiting phase until the local and protocol requirements are met. Transient server or network loss keeps the pairing attempt active and retries without a fixed deadline while the process-owned attempt remains active [D14]; provide cancellation and show retrying/waiting state without claiming completion. A terminal protocol or authorization failure still follows its defined recovery action.

**Invariants:** A paired record requires a valid local identity and pinned peer. An approved state requires the appropriate server authorization. Pairing completion is valid only for the current verified attempt and only after the required confirmations. If a reducer transition violates a pairing invariant, apply the internal invariant-failure policy [D15] before publishing the proposed state or running its effects.

**Decided:** [D7a] keep pairing on server rejection and offer recovery; [D7b] damaged record blocks and offers reset; [D7c] mismatch shows a failed screen whose Try Again starts a fresh attempt. [D9] cancel is allowed until completion; the other phone recovers through [D7a] if it completed.

### 3. Signaling and standby

**Current (M3/M5):** `ConnectionController` owns generation-scoped connection facts and existing backoff. Waiting is indefinite. Foreground standby/ended screens can keep the shared signaling connection; pause disconnects and resume reconnects. `AppPresenter` retains supplied standby outcome titles independently of presence. Process retention remains M7.

**Proposed owner:** Signaling owner owns connection and presence; the presenter combines them with pairing and call state.

| State | Event and guard → next state and effects | User-visible behavior outside a call |
| --- | --- | --- |
| Disconnected / intentionally paused | Connect requested with prerequisites, or app returns to foreground → connecting; create a connection generation. | Resume/connect as appropriate. |
| Any standby state (no call) | App goes to background → disconnected / intentionally paused; invalidate generation [D3]. | Nothing; reconnects on return. |
| Connecting / authenticating | Authenticated → connected; recoverable failure → retrying; authorization failure → authorization problem. | Connection progress or actionable error. |
| Retrying | Timer → connecting; settings change or cancellation → disconnect and invalidate generation. | Offline/retrying message and any available action. |
| Connected, peer unknown/offline | Current connection reports peer present → peer online. | Waiting for peer, with status that does not imply guaranteed delivery. |
| Connected, peer online | Current connection reports peer left → peer offline; connection loss → retrying. | Start Call if other prerequisites hold. A pending call outcome (No Answer, Missed Call, Call Declined, Call Cancelled) is shown as the title until the next call or a tap [D4c/5]. |
| Authorization problem | Explicit recovery → reconnect, approval check, or pairing recovery as appropriate. | Explain the problem and offer a relevant action. |

**Persistence and lifecycle:** Store the server address, not a socket, a current authentication result, or a peer-online flag. Activity recreation observes the owner. After process death, reconnect, authenticate, and reacquire presence. No service keeps standby signaling alive [D3]; during a call, the call service owns it (M7).

**Invariants:** Start Call requires a locally valid pairing, relevant permission policy, current authorization/connection, appropriate presence, and no incompatible active attempt. Server disconnection does not alone end an established direct media connection. A stale presence event from an old connection cannot change current presence.

**Decided:** [D3] Standby disconnects in background; calls work only while both apps are open.

### 4. Invitations

**Current (M4/M5):** `InvitationProtocol` verifies existing signatures, freshness and replay rules. `CallController` owns invitations and tagged 45-second timers, resolves glare, replaces only newer ringing invitations and cleans the old attempt before rejoin. Typed UI actions carry attempt IDs; screen type no longer decides protocol policy. Rejoin retains signaling, local choices and duration.

**Proposed owner:** Call owner, with at most one current invitation or call attempt unless a future approved product rule explicitly allows otherwise.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Idle | Start Call with prerequisites → outgoing; create ID, send request, start timer. | Calling, cancel. |
| Idle | Valid incoming invitation for the current peer → incoming; start timer. | Incoming call, accept or decline. |
| Outgoing | Matching valid acceptance → setup; cancel timer and start handshake. | Connecting, cancel. |
| Outgoing | Matching decline, local cancel, timeout, or relevant peer unavailability → idle/outcome; send any appropriate cancellation and cancel timer. | Clear outcome; retry when available. |
| Incoming | Accept for current ID → setup; send acceptance and begin handshake. | Connecting, cancel/end. |
| Incoming | Decline, valid remote cancellation, timeout, or relevant peer unavailability → idle/outcome; cancel timer and send a decline when appropriate. | Return to standby with an accurate outcome. |
| Incoming | Newer valid invitation from the same peer → incoming for the new ID; drop the old ID, restart the 45-second timer for the new attempt [D2b]. | Keeps ringing; accept/decline act on the new ID. |
| Active / recovering | Valid invitation from the same peer → rejoin: end the old attempt's resources cleanly, accept the new ID and start setup. Keep mute/camera choices and the call start time [D2a]. | Brief reconnecting state, then the call continues with the same timer. |
| Pending invitation | Duplicate, invalid, or old-ID event → unchanged; apply security validation and logging rules as appropriate. | No duplicate screen or repeated effect. |

**Race resolution:** Process accept versus cancel and timeout versus acceptance in the call owner's serialized event order. The first valid event for the current attempt determines the local transition; later events cannot resurrect that attempt. This local ordering does not guarantee both phones observe the same first event. Define protocol reconciliation and eventual cleanup for crossed messages and failed sends. Preserve deterministic simultaneous-call handling where compatible with the peer protocol.

**Persistence and lifecycle:** A stored attempt ID can be a correlation or rejoin hint if the protocol needs it, but is not evidence of a live invitation. An activity recreation observes the active owner and timer. After process death, do not restore a ringing screen or active call solely from the stored ID; reconcile with the peer/protocol or return to a safe idle state. If timers must survive process death, define durable deadlines and a reconciliation protocol rather than assuming an in-memory runnable survived.

**Invariants:** An acceptance or cancellation must match the current attempt and pass applicable validation. A timed-out or cancelled attempt cannot become active because of a late message. Presence loss does not prove that a message already in transit was or was not received.

**Decided:** [D2a] invitation during a call is a rejoin; [D2b] newer invitation while ringing replaces the older; the 45-second timeout stays; missed outcomes are in-memory only [D4c/5].

### 5. Call setup

**Current (M5):** `CallController` owns handshake (15 s) and connecting (20 s) deadlines; the wrapped legacy machine has no production deadlines. Session/SDP/engine results are fenced at consumption by attempt and engine identity. Activation requires verified handshake progress and the current engine's verified media ciphers. SessionRouter retains its protocol timers and ICE retransmission; its callbacks are scoped to the call owner.

**Proposed owner:** Call owner coordinates setup; session components verify and exchange protocol messages; the media engine reports actual connection results.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Handshaking | Current attempt's verified handshake succeeds → connecting; initialize/connect media resources. | Verification/connecting status and cancel. |
| Connecting | Current attempt's media connection succeeds → active; cancel setup timeout. | Connecting status and cancel. |
| Handshaking / connecting | Timeout, authentication failure, protocol failure, or no viable path → failed; invalidate attempt and clean up. | Specific failure and retry when appropriate. |
| Handshaking / connecting | Local cancel or valid remote end → terminating/idle; notify peer when appropriate and clean up. | Cancelled or ended outcome. |
| Any | Old SDP, ICE, timer, engine, or handshake callback → unchanged unless it belongs to the current valid attempt. | No unexpected activation of a replacement call. |

**Persistence and lifecycle:** Do not serialize sockets, engine objects, or ephemeral handshake internals as a live call. Reattach after activity recreation only to a verified, still-live session. After process death, reconcile afresh; an attempt ID alone does not establish a successful setup.

**Invariants:** Only a current accepted attempt with the required verification may become active. Setup owns cancellation of its timers and resources. Cleanup must tolerate an effect completing after cancellation without leaking its newly created resource.

### 6. Active call and media

**Current (M6):** `MediaController` owns immutable `LocalMediaPolicy`, peer facts, effective availability, audio-route facts and request-tagged screen sharing. Intent buttons remain separate from visible focus/background/network/engine/encoder restrictions. New calls reset choices; rejoin retains them. Consent and service results are checked against both IDs; capture must start successfully before the indicator appears. Service updates and projection-stop callbacks are scoped, and failed releases remain retryable. Audio routes come from Android's actual communication device, including wired headsets; failed requests keep the confirmed route. Permissions are checked before pairing/call entry, on resume and by the existing active-call tick; revocation disables tracks and ends with “Permission removed”, with the permission gate on the next call/standby action. Android can kill the process on revocation, so that platform sequence needs device validation. Activity/process retention and listener replacement remain M7 (E8).

**Proposed owners:** Call owner owns the call phase and attempt identity; media owner owns media choices and effective media status. Android remains authoritative for platform state.

| Dimension | Events and proposed behavior | User-visible behavior |
| --- | --- | --- |
| Call phase | Current media connection succeeds → active; local/remote end → terminating; transport loss → recovery as appropriate. | In-call screen and End Call. |
| Microphone | Mute/unmute changes user intent; starts unmuted on every new call [D6b]. Focus, permission, engine, or track changes update effective availability. | Mute button shows the user's choice; a restriction indicator (for example "Mic paused – phone call") shows when focus loss stops transmission [D6a]. |
| Camera | Toggle changes user intent; starts on for every new call [D6b]. Foreground eligibility, bandwidth, permission, engine, or track changes update effective availability. | Camera button shows the user's choice; indicators for "Camera paused – app in background" and "Video paused – weak network" [D6a]. |
| Screen share | Request (with request ID) → consent pending → starting → active. Denial, system stop, failure, or call end → inactive after cleanup. A consent or service result whose call or request ID is no longer current is discarded and its resources released. | Share action, system consent, active indicator and Stop Sharing only while a share session exists. |
| Peer media | Valid current-session status updates change last known peer mute/camera/hold/video status. During recovery the last known values stay shown and are refreshed after reconnect. | Clear indicators; never reset to defaults by a reconnect. |
| Audio routing | User selects an available route; Android/router reports actual route or failure. | Current route and only valid choices, including unavailable Bluetooth behavior. |
| Window and presentation | PiP, orientation, controls visibility, preview focus/position and overlays change independently of call phase. | Layout and controls appropriate to the actual window. |

**Persistence and lifecycle:** Media choices reset for each new call and are kept across a rejoin within the same call [D6b, D2a]. Activity recreation observes a live call/media owner and reattaches views without starting another call. Treat projection consent and capture resources as session-scoped; do not assume they survive process death. A late screen-share consent result must be discarded or cleaned up if the originating call has ended or changed. Recheck Android permissions and actual resource availability after lifecycle changes.

**Activity and service boundary (implemented M7):** AppGraph owns live resources and application-context listeners; CallOwnerStore owns each call/media chain. MainActivity owns its observer/video leases and platform dialogs only. CallService keeps the process foreground and acknowledges tagged sharing updates. The following requirements remain device acceptance criteria: Attaching a new activity must provide it with current observable facts and video sinks; detaching an old activity must remove or replace activity-bound listeners and views without stopping a call that is meant to continue. `WebRtcEngine`'s listener is a constructor `val` (E8), so the engine's listener must become the call controller (held for the call's lifetime, see the lifetime table), not the activity. Remove the `CallService` companion globals. Recreation behavior cannot be checked on a device here; cover it with tests using fakes and list it under "Needs device check".

**Invariants:** A user choice and effective transmission are distinct facts. An active screen-share indicator requires a current share session. An old call's peer-media event cannot change the current call. Hiding controls or entering PiP cannot itself start or end media. Reattachment must not create duplicate resource owners.

**Decided:** [D6a] show all restrictions; [D6b] choices reset each call; [D8] permission revoked mid-call ends the call.

### 7. Recovery

**Current (M5):** RecoveryCoordinator executes the existing ICE recovery protocol. `CallController` owns a single 60-second deadline and preserves the monotonic start time through recovery/rejoin. Rebuilt screens apply retained peer camera/mute/hold/video-paused facts. Deadline failure cleans up and stays on the ended screen until dismissed.

**Proposed owner:** Call owner coordinates recovery; signaling and media report their own connection facts; the session router handles applicable protocol details.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Active | Relevant media interruption → recovering; start recovery and a 60-second deadline [D4b]. Call start time is kept. | Keep the call context, show reconnecting, offer End Call. The call timer keeps counting [D4a]. |
| Recovering | Current session reconnects → active with the same call start time; cancel recovery timer and refresh media facts. | Call continues; timer continues from where it was; peer indicators keep their last known values until refreshed. |
| Recovering | Valid invitation from the peer → rejoin as in Invitations [D2a]. | Call continues after setup. |
| Recovering | 60-second deadline or unrecoverable failure → terminating/failed; cancel retries and release resources. | Ended/failed screen with reason and duration, Call Again and Done, until dismissed [D4c/5]. |
| Recovering | Local or valid remote end → terminating; cancel recovery work. | Ended outcome. |
| Ended / newer attempt | Old recovery success or timeout → unchanged. | No unexpected return to a prior call. |

**Persistence and lifecycle:** Reattach after activity recreation only to a live verified session. After process death, a rejoin must be a fresh authenticated reconciliation, not a UI snapshot treated as a live media connection. Signaling recovery and direct media recovery may differ and should be displayed according to their actual consequences.

**Invariants:** Recovery belongs to one call attempt. End invalidates recovery before its late results are processed. A successful signaling reconnect alone does not prove media recovered.

**Decided:** [D4a] duration includes reconnecting time; [D4b] 60-second deadline; [D4c/5] failure shows an ended screen until dismissed; a rejoin is a fresh invitation handled as in [D2a].

### 8. Termination

**Current (M5):** Tagged local/remote/failure events enter terminating, cancel deadlines, freeze duration and request captured-resource cleanup. Acknowledgement publishes the ended screen; cleanup failures block replacement calls and offer Retry cleanup. Shared signaling remains available in the foreground. Screen-share request/service-listener invalidation remains M6 (E10); activity/process retention remains M7.

**Proposed owner:** Call owner initiates and coordinates cleanup; each resource owner releases its own resources.

| State | Event and guard → next state and effects | User-visible behavior |
| --- | --- | --- |
| Any current invitation/setup/call | Local end, valid remote end, or terminal failure → terminating; invalidate the attempt, cancel timers, request resource cleanup and appropriate peer notification. | Ending or an immediate outcome, depending on effect timing. |
| Terminating | Required local cleanup complete → ended; retain the outcome (reason, duration) in memory. | Ended screen with reason, duration, Call Again and Done; stays until dismissed [D4c/5]. |
| Terminating / ended | Duplicate end, old timer, stale engine callback, or late remote message → unchanged; cleanup remains safe to repeat. | No duplicate end effects or resurrection. |
| Ended | Done → standby. Call Again → a new attempt if prerequisites hold. | Standby, or calling. |

**Persistence and lifecycle:** Do not restore an active call merely because a terminal event or cleanup was interrupted. On restart, reconcile durable facts and live resources. Outcomes are in-memory only and are not kept after restart [D4c/5].

**Invariants:** Local cleanup does not wait indefinitely for peer acknowledgement. A failed terminal message means the peer's knowledge is uncertain; it does not mean local cleanup failed. Repeated cleanup cannot accidentally release resources belonging to a newer attempt.

**Resource ownership and cleanup contract:** For each attempt, identify the owner responsible for the invitation/setup/recovery timers, engine and tracks, session router, signaling connection, screen capture and its pending consent, audio focus and routes, locks, video sinks, and foreground service. The coordinating call owner requests cleanup; each resource owner acknowledges or reports its outcome as appropriate. Invalidate the attempt before accepting further results. Cleanup of an old attempt must use its own resource identity and must not close a replacement engine or cancel a newer timer. If creation finishes after cancellation, release that newly created resource. Separate resources that are shared across attempts from those owned by one attempt, and specify when shared resources are actually released.

**Decided:** [D4c/5] the ended screen shows reason and duration and stays until dismissed.

## Settings, overlays, and UI-only state

Settings, diagnostics, quality controls, preview placement, control visibility, and PiP are not separate call phases. They still need explicit behavior:

- Settings render editability from actual workflow state. If changing a server address is unavailable during a call, the owner must reject the action as well as disabling the control.
- A valid server-address change invalidates the appropriate signaling generation and reconnects through the relevant workflow. An invalid address shows an error without inventing a peer or call state.
- Quality preference is durable if retained as a user setting; effective quality depends on both peers and actual media capability. The UI should distinguish preference from result where it matters.
- Diagnostics and sheets have an explicit Back/dismiss priority. Their visibility is presentation state and must not override a protocol failure or keep a dead call alive.
- PiP is an Android window observation. Entering it can change the layout and media policy, but must not imply a new call or a successful capture operation.
- Preview focus, position, and hidden controls should be represented in a small UI-only model if needed for predictable rendering; persist them only if users expect them to survive recreation or restart.

## Cross-workflow scenarios

Target rules for situations that span several workflows. Each should become at least one sequence test.

| Scenario | Proposed resolution |
| --- | --- |
| Server disconnects while direct media remains healthy | Signaling becomes unavailable/retrying; keep the call active while the media owner reports it active. Explain any affected capability. |
| Media disconnects while signaling is connected | Enter recovery for the current call; signaling availability may assist recovery but does not itself prove success. |
| User ends while reconnecting, then an old reconnect succeeds | Invalidate the call attempt first; ignore the old success and release any resource it created. |
| User cancels an outgoing invitation while acceptance is in flight | The first valid locally processed event determines local state. Send the appropriate terminal message and reconcile; neither phone may assume delivery. |
| Both phones call at once | Apply a deterministic shared tie-break rule; validate both phones converge and no duplicate session remains. |
| Pairing is rejected while peer completion is in flight | Invalidate the pairing attempt and clean it up; completion for that attempt cannot establish a local pairing. Define peer reconciliation. |
| Permission is revoked during an active call | Refresh Android's fact, stop or restrict the affected capability, and show the correct explanation. End the call with "Permission removed", then show the permission gate [D8]. |
| Activity is recreated during a live service-owned session | Reattach UI to the verified live owner; do not start a second session or reset user choices solely because views were recreated. |
| Process dies with a stored call ID | Treat the ID as a hint only. Check actual platform resources and reconcile with peer/server; do not render an active call from storage alone. |
| Screen-share consent arrives after the call ended | Verify the call and request identity before starting capture; discard the stale result and clean up any resources. |
| Pairing record is internally inconsistent after restart | Do not claim pairing or approval. Preserve evidence needed for safe recovery and present an actionable state; define reset/reconciliation policy. |

## Systematic coverage and acceptance scenarios

No state model can guarantee that every future edge case has been anticipated. For each workflow and transition, review:

1. Who owns the fact, and what external system can disagree with it?
2. What user, peer, Android, network, timer, storage, and media events can arrive in this state?
3. What happens on success, failure, cancellation, timeout, duplicate delivery, and late delivery?
4. What if the other phone acts first, never receives a message, or restarts?
5. Which operation identity identifies the event, and when is it invalidated?
6. Which resources and timers are created, who cancels them, and what if cleanup races with creation?
7. Which facts survive activity recreation or process death, and how are they reconciled?
8. What does the user see, what actions are valid, and what must not be claimed?

Before implementing each slice, turn relevant rows into observable acceptance criteria. High-value examples include:

- Reject pairing, then deliver a late pairing completion: no peer is pinned by the invalidated attempt.
- Cancel an outgoing invitation, then deliver a matching late acceptance: no call starts from the cancelled attempt.
- Process acceptance and cancellation in both orders, including failed message delivery: both phones eventually reach a defined safe state.
- End during recovery, then deliver a reconnect callback: the ended call does not return.
- Recreate the activity during a live call: the UI reattaches without duplicate call resources or lost current media facts.
- Restart the process with an attempt ID but no live engine: the UI does not claim an active call solely from the ID.
- Revoke a permission or lose audio focus during a call: the displayed state reflects the resulting effective capability.
- Receive screen-share consent after a call ends: capture does not start for that obsolete request.
- Deliver duplicate terminal events: cleanup remains safe and does not affect a newer attempt.

Behavioral transition and sequence tests exercise the relevant owner and effects, rather than asserting source text. Android-only behavior that unit tests cannot reach is recorded under "Needs device check". Tests and builds require explicit authorization under the current working instructions.

The repository includes behavior-oriented tests such as [pairing controller tests](../../app/src/test/java/com/directvc/pairing/PairingConnectionControllerTest.kt) and [media policy tests](../../app/src/test/java/com/directvc/call/LocalMediaPolicyTest.kt). Some [UI verification tests](../../app/src/test/java/com/directvc/UiVerificationTest.kt) instead inspect source strings. Those protect code conventions, not runtime behavior, and break on harmless refactors. For each migrated owner, add behavior and sequence tests, then review the related source-string checks one by one rather than deleting them wholesale.

## Error handling and observability

The goal is that any bug report can be turned into a failing unit test quickly.

- **Event log.** Every controller logs `controller | state → event → newState | effects | attemptId` through the existing `DeviceLog`, using an **explicit safe summary** of each state, event and effect (type name, attempt ID, outcome code). Never log whole objects or rely on data-class `toString()`, which would print pairing codes, keys or SDP. A test asserts that summaries of sensitive states and events do not contain their secret values.
- **Ring buffer.** Keep the last ~200 transitions in memory and include them in the diagnostics export and in any uncaught-exception report.
- **Replay tests.** A logged sequence of event summaries can be rebuilt into events with synthetic payloads (made-up codes, keys and SDP) and fed into the reducer to reproduce decision bugs, then kept as a regression test. Summaries deliberately omit sensitive payloads, so bugs that depend on payload content need a hand-written test instead.
- **What a summary may contain.** Type names, outcome codes and attempt IDs. Attempt IDs are random per call and contain no personal data; if that ever changes, review them before logging.
- **Invariants.** Check key invariants on every proposed transition before publishing state or running effects (for example: `Active` implies a live engine for the same attempt; screen-share indicator implies a current share session). Use a fixed allowlist of invariant IDs. For pairing, an invalid transition suppresses its proposed effects and enters a dedicated generic internal-error state; never describe this as a damaged durable record. In release, log only the fixed safe invariant code, synchronously invalidate the offending active attempt/generation, and clean up only its in-memory protocol resources and captured client. Stale cleanup must not affect a replacement. Preserve any failed-save candidate and persistence fence; a restored record without a live pairing client must not destroy unrelated resources. Render a static error with safe recovery and no actions that authorize calls or approval. Debug builds perform the same scoped cleanup, then fail fast without logging payloads. Cleanup and effect exceptions must not be silently swallowed. [D15]
- **Effect failures are events.** A thrown exception inside an effect is caught by the executor and returned as a failure event for that attempt, never left to crash a callback.
- **No silent catches.** Every `catch` either converts to an event or logs with context.

## Testing strategy

| Layer | What is tested | Needs Android |
| --- | --- | --- |
| Reducers | Every row of the workflow tables: success, failure, cancel, timeout, duplicate, stale ID. | No |
| Controllers + fake executors | Effect ordering, timer cancellation by attempt, late results after cancel. | No |
| Sequence tests | Cross-workflow scenarios and acceptance cases in this document, both event orders. | No |
| Renderers | `ScreenModel` → view properties for each screen, including transitions between screens (no carryover). | Robolectric (test-only) [D10] |
| Device-only | Recreation, PiP, process death, permission revocation, real network loss. | Not available; logged under "Needs device check" for later |

Existing behavior tests (`PairingConnectionControllerTest`, `LocalMediaPolicyTest`, `SessionRouterFlowTest`, etc.) stay. Source-string checks in `UiVerificationTest` are reviewed slice by slice and replaced with behavior tests once the corresponding reducer tests cover the same guarantee. Tests and builds require explicit authorization under the current working instructions.

## Milestones

Each milestone is an **integration checkpoint**: it builds and passes all tests. Release readiness is decided separately, after device validation. No milestone is verified on devices; every milestone is reported as "tested, not verified on devices". Do not migrate two workflows in the same milestone.

| # | Milestone | Done when |
| --- | --- | --- |
| 0 | **Decisions.** Resolve the product decisions below that affect the next slice. | Done 2026-11-10 (see Product decisions). |
| 1 | **Baselines.** Record test count, lint warnings and `MainActivity.kt` size. No code. Shared infrastructure is not built up front: each piece (`Transition`, effect runner, `Observable`, event log, invariants, `UiAction`) is built inside the first milestone that needs it and moved to `common/` only when a second workflow needs it. | Baselines recorded. |
| 2 | **Pairing slice.** `PairingController` + reducer, with only the infrastructure pairing needs; Reject/Back abort the attempt; single-write `PairingRecord`; pairing screens render from controller state. | Reducer tests for every pairing row; "reject then late completion pins nothing" passes; Android-facing changes listed under "Needs device check". |
| 3 | **Connection slice.** `ConnectionController` wraps signaling; standby derived from connection + pairing + call state; standby title bug fixed. | Standby shows supplied outcome titles; stale presence ignored in tests. |
| 4 | **Invitations.** Invitation states move into `CallController`; lambdas removed from invitation `UiState`; invitation timer keyed by attempt. | Cancel-vs-accept in both orders, late acceptance, simultaneous calls, and timeout tests pass, including rejoin [D2a] and replace-while-ringing [D2b]. |
| 5 | **Setup, recovery, termination.** Setup and recovery phases and all timers in `CallController`; `CallStateMachine` retired or wrapped; idempotent cleanup keyed by attempt. | End-during-recovery and duplicate-end tests pass; tests show the call timer [D4a] and peer indicators survive recovery. |
| 6 | **Media.** `MediaController` owns choices, effective status, screen share (with request ID) and audio route. | Tests show late share consent and stale service results are discarded; restriction indicators [D6a] and per-call reset [D6b] covered. |
| 7 | **Ownership and lifetime.** Controllers move to the per-workflow holders above; `CallService` only keeps the call foreground; companion globals removed; activity attaches/detaches as observer. | Tests with fakes show re-attaching an observer keeps one engine and current media facts, and detaching removes every activity reference; whole milestone listed under "Needs device check". |
| 8 | **Render cleanup.** Split `render()` into screen renderers; `UiLocalState` replaces loose presentation fields. | `MainActivity` roughly 800–1,000 lines; renderer tests show no carryover. |
| 9 | **Visual design.** Implement the approved mockup screen by screen on top of the renderers. | Each screen matches the mockup and target behavior. |

A UI mockup can be produced in parallel with milestones 1–3 and must be approved before milestone 9.

The current inventory should remain distinct from this target document. As implementation changes, update the inventory or replace it with clearly labeled verified implementation notes; do not treat the mockup as runtime evidence.

## Product decisions

Agreed with the product owner; approval dates are recorded per decision below. Cited elsewhere as [D1], [D2a] and so on; the workflow tables above already apply them.

| # | Topic | Decision |
| --- | --- | --- |
| 1 | Permissions | Camera, microphone and (Android 13+) notifications are all required to pair and call. Audio-only calling is not a supported mode. Missing any permission shows the permission gate. |
| 2a | Invitation during an active or recovering call | Treat it as a rejoin from the same peer: end the old attempt cleanly, accept the new attempt, and keep the current mute/camera choices and call timer. |
| 2b | Invitation while already ringing | The newer invitation replaces the older one; the 45-second ring timeout restarts for the new attempt. |
| 3 | Background standby | Disconnect from the server when the app goes to background while waiting; reconnect on return. Calls work only while both apps are open. No foreground service outside a call. |
| 4a | Call duration | The timer counts the whole call from the first connect, including time spent reconnecting. It does not reset on recovery. |
| 4b | Recovery deadline | 60 seconds. |
| 4c / 5 | Call outcomes | Ended and failed calls show an outcome screen (reason and duration, with "Call Again" and "Done") that stays until the user dismisses it. A missed, declined, unanswered or cancelled outcome stays on standby with its real title until the next call or a tap. Outcomes are in-memory only and are not kept after the app restarts. |
| 6a | Media restrictions | Show every restriction that stops transmission despite the user's choice: audio focus (for example, "Mic paused – phone call"), background camera pause, and low-bandwidth video pause. The buttons keep showing the user's own choice. |
| 6b | Media choices between calls | Reset for each new call: mic on, camera on. A rejoin within the same call (2a) keeps the current choices. |
| 7a | Server rejects a previously approved pairing | Keep the local pairing. Show "Server no longer recognises this device" with "Check again" and "Reset pairing" (reset still requires the device screen lock). Never reset pairing automatically on server rejection. |
| 7b | Incomplete or inconsistent pairing record at startup | Never treat it as paired. Show "Pairing data is damaged" with "Reset and pair again" (screen lock required). Do not auto-clear. |
| 7c | Code mismatch (Reject) | Abort and invalidate the attempt, disconnect pairing signaling, and show "Codes didn't match – pairing cancelled" with "Try Again". "Try Again" starts a completely fresh attempt. |
| 8 | Camera or microphone permission revoked during an active call | End the call cleanly, show the ended screen with "Permission removed", then the permission gate. Consistent with decision 1. |
| 9 | Cancel after tapping Match, before pairing completes | Allowed. Cancel and Back abort and invalidate the attempt; nothing is saved locally, and a late completion for that attempt cannot pin a key. If the other phone completed anyway, it is recovered through decision 7a on its next connection. |
| 10 | Renderer tests | Robolectric is allowed as a test-only dependency (never shipped in the app) for renderer tests. |
| 11 | Atomic pairing save scope | Save the four pairing fields (pinned peer key, lock, approval flag, pending approval code) together in one `commit()`. The server address remains a separate setting. Approved by the owner on 2026-11-10. |
| 12 | Pairing save failure | Show "Pairing couldn't be saved", block approval and calling, and offer "Retry saving". Retry reuses exactly the same verified in-memory data, with no re-derivation or new protocol messages, and works only in the current app session. After restart, paired only if a complete valid four-field record is on disk. Clear an old unapproved pairing using a checked `commit()` before starting a new attempt; on failure show the save error and do not start. Revised by the owner on 2026-11-10. |
| 13 | Pair Again after non-4403/4404 call authentication failure | An approved device must confirm its Android device screen lock before clearing its pairing and identity. Cancellation or unavailable credentials leave the pairing unchanged; a failed checked clear blocks retry. For an unapproved pairing, Pair Again uses the D12 checked clear before starting a fresh attempt. Approved by the owner on 2026-11-11. |
| 14 | Pairing transport retry duration | Retry transient pairing transport failures indefinitely while the process-owned pairing attempt remains active; do not impose a fixed pairing deadline or add a pairing timeout timer. Explicit cancellation or application process termination ends the in-memory attempt; activity recreation does not. After process restart, classify durable pairing data and begin any new attempt through the normal flow. Approved by the owner on 2026-11-11. |
| 15 | Pairing invariant failure | Check a fixed allowlist of invariant IDs before publishing each proposed reducer transition or running its effects. On violation, suppress the proposed effects and publish a dedicated generic internal-error workflow state; do not claim the durable record is damaged. Release builds log only fixed safe codes, synchronously invalidate the offending active attempt/generation, and abort only that attempt's in-memory protocol resources and matching captured client. Stale cleanup cannot affect a replacement. Preserve any failed-save candidate and persistence fence; restored record state without a live pairing client cannot destroy unrelated resources. Render a static error with safe recovery and no call/approval authorization. Debug builds perform the same scoped cleanup before failing fast, without payload logging. Do not silently swallow cleanup or effect exceptions. Approved by the owner on 2026-11-11. |
| 16 | Legacy approved pairing with pending code | Keep a complete approved pairing if an older version left a pending approval code, and recheck server authorization; do not force a reset solely for the leftover code. Approved by the owner on 2026-11-11. |
| 17 | Standby outcome dismissal | A standby outcome remains until the next call starts or the user taps the outcome or its dismiss control. Approved by the owner on 2026-11-11. |
| 18 | Standby outcome during connection changes | Retain the outcome until dismissed or the next call starts when connection or peer presence changes; show connection and presence separately. Approved by the owner on 2026-11-11. |
| 19 | M3 connection retry and errors | Keep the existing indefinite transient retry with backoff and existing error messages, except where another approved decision requires a change. Approved by the owner on 2026-11-11. |
| 20 | Standby activity recreation | Keep the current standby disconnect on activity pause and reconnect on resume, including when the activity is recreated. Background standby continues to disconnect under D3. Approved by the owner on 2026-11-11. |

No product decisions are currently open.

