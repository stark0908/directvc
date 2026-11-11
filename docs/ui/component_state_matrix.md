# DirectVC: Current UI State Matrix

This is an inventory of the **current implementation**, not a proposed design or a complete state-machine specification. It was assembled by static code inspection; screens, event sequences, timing, and behavior on devices have not been verified in this review. Text and controls describe the renderer and layout; actual appearance and reachability can depend on previous state, asynchronous callbacks, Android, and device capabilities.

Sources: [UI state types](../../app/src/main/java/com/directvc/ui/UiState.kt), [activity](../../app/src/main/java/com/directvc/MainActivity.kt), [screen renderer](../../app/src/main/java/com/directvc/ui/screens/ScreenRenderer.kt), [layout](../../app/src/main/res/layout/activity_main.xml), [pairing controller](../../app/src/main/java/com/directvc/pairing/PairingConnectionController.kt), [call state machine](../../app/src/main/java/com/directvc/call/CallStateMachine.kt), and [storage](../../app/src/main/java/com/directvc/pairing/StorageManager.kt). Lines and behavior can change with the code.

Pairing cancellation entries updated on 2026-11-11; controller/signaling sequences have unit coverage. Activity button wiring and two-phone behavior still need device checks.

Pairing persistence entries updated on 2026-11-11; atomic-write and failure/retry paths have unit coverage with fake preferences. Actual Android disk durability and process death remain unverified.

Record validation and secure recovery updated on 2026-11-11. Classification and reset decisions have unit coverage; credential dialogs, recovery layout and recreation still need device checks.

Pairing controller/reducer and connection/standby ownership updated on 2026-11-11. Pair-mode callbacks now go to attempt-scoped listeners outside the activity; call-mode connection facts have generation guards. Construction is still activity-owned until M7. Standby outcomes are presenter memory and render their actual titles; persistence across activity recreation is pending M7.

Invitation and call lifecycle ownership updated on 2026-11-11 (M4/M5). `CallController` owns invitation/setup/recovery deadlines, duration and termination. Session/engine/SDP/data-channel callbacks reject stale identities when consumed; cleanup captures resources and acknowledges success before ended UI. Shared signaling survives foreground teardown/rejoin. Activity/process retention remains M7; actual Android wiring and two-phone races remain device checks.

Media ownership updated on 2026-11-11 (M6). `MediaController` owns immutable local policy, peer facts, share request/phase and actual audio-route facts. Restriction text preserves user choices; consent/service/projection results are scoped. Permission revocation checks use resume/call-entry and the active duration tick. Capture/route/platform behavior and recreation still need device checks; process ownership remains M7.

Ownership/lifetime updated on 2026-11-11 (M7). Lazy application-owned AppGraph retains workflow owners; call/media owners are created per chain. Engine and platform listeners use application context, service globals are removed, and activity observer/video/foreground leases detach on stop/destroy. Ended state, deadlines, duration and media facts survive view replacement in fake sequences. Actual Android recreation, PiP, service death and process death remain unverified.

Rendering updated on 2026-11-11 (M8). `ScreenRenderer` supplies shared defaults before dispatching to per-screen renderers; presentation-only controls/preview/sheet/diagnostics state lives in `UiLocalState`. Screen models and error/pairing actions carry data only; activity/native sink bindings remain separate. MainActivity is 894 lines. Robolectric tests inflate the actual XML and compare 900 ordered screen transitions, with action/PiP/overlay/preview sequences; these are JVM view-property checks, not native-pixel or device evidence. Earlier checkpoint paragraphs above describe their historical stage.

## Screen states

| UI state / condition | Rendered content | Available actions and transitions seen in code |
| --- | --- | --- |
| Permissions required | Alert icon, “Permissions Required”, explanation. Copy depends on `isPermanentlyDenied`. | “Grant Permissions” requests again, or “Open Settings” opens Android app settings. The initial request includes camera, microphone and, on Android 13+, notifications. |
| Pairing: enter address | “DirectVC Setup”, peer avatar, “Start Pairing”. Server address is edited through settings. | Start pairing; open settings. A locked pairing is guarded by the pairing flow. |
| Pairing: connecting | Amber avatar, spinner, “Connecting to Server…” and “Joining the pairing room…”. | Settings; Android Back returns to pairing entry and disconnects. |
| Pairing: waiting for peer | Amber avatar, spinner, “Waiting for the Other Phone…”. | Settings; Back returns to pairing entry. |
| Pairing: exchanging codes | Amber avatar, spinner, “Verifying Peer…”. | Settings; Back returns to pairing entry. |
| Pairing: compare code | “Verify Security Code”, formatted eight-digit code, instructions. | “Match” confirms locally. “Reject” aborts pairing and disconnects before showing mismatch failure. Back aborts, disconnects and returns to entry. [Handler](../../app/src/main/java/com/directvc/MainActivity.kt#L448). |
| Pairing: confirming | Amber avatar, spinner, “Waiting for Peer Confirmation…”. | Settings; Back returns to entry. Completion depends on the peer and server. |
| Pairing: window closed | “Pairing Is Closed”, instructions to run `directvc pair`; no spinner. | “Try Pairing Again” starts pairing; settings; Back to entry. |
| Pairing: server unreachable | “Unable to Connect to Server”, retry message and spinner. | Transport owns retries; settings; Back to entry. |
| Pairing: awaiting approval | “Codes Matched!” and approval command when an eight-digit code is available; otherwise “Awaiting Server Approval” and pending-pairing guidance. | Copy command when shown; “Check Server Approval”; automatic approval checks; settings; Back to entry. |
| Pairing: failed | Alert icon, “Pairing Failed” and reason. | “Try Pairing Again” starts a fresh pairing flow; settings. |
| Pairing: save failed | “Pairing couldn't be saved” and retry guidance. | “Retry saving” repeats the failed record write or clear. A process-only fence blocks approval/calling and new pairing; Back retains this error and retry data. |
| Pairing: damaged record | “Pairing data is damaged” and screen-lock guidance. | “Reset and pair again” requests credentials. Pairing/calling remain blocked; the record is not automatically cleared. |
| Pairing: server rejected | “Server no longer recognises this device”. | “Check again” authenticates afresh; “Reset pairing” requests credentials. The local record and identity are retained until an authorized reset succeeds. |
| Connecting to server | Amber avatar and spinner; “Connecting to Server…” with authentication or retry text. | Settings. Subsequent UI depends on signaling and call-state callbacks. |
| Standby: peer offline | Peer avatar with red presence badge; waiting or callback-supplied status. | Settings; start-call button hidden. |
| Standby: peer online | Peer avatar with green presence badge; pending outcome title or “User is Online” and status. | “Start Call” or “Rejoin” when a stored call-attempt ID exists; tap outcome title to dismiss; settings. |
| Outgoing invitation | Green avatar, “Calling …” and waiting-for-acceptance text. | Cancel/end button is rendered for `OutgoingCall`; Back invokes cancel; settings. |
| Incoming invitation | Green avatar, “User is Calling”, incoming-call text. | Accept or decline; Back invokes decline; settings. |
| Connecting to peer | Amber avatar, spinner, “Connecting to Peer…” with authentication or direct-path message. | Cancel/end button when an active attempt is available; settings. |
| In call | Black canvas, remote/local video when enabled, call timer and media controls; overlays and indicators depend on conditions below. | Mute, camera, screen share, switch camera, end call, settings, video focus and control visibility. Some are hidden in picture-in-picture. |
| Call ended | Red avatar, retained reason/status and frozen duration. | Typed Call Again starts a fresh invitation when prerequisites hold; Done returns to standby. Stays until dismissal or a new valid invitation. |
| Error | Alert icon with caller-supplied title, message and action. | Typed `UiAction`; settings. Examples include invalid address, authentication, keystore and cleanup-retry errors. Call setup/path failures use retained ended outcomes (M5). |

The names above identify render branches, not proof that all combinations are reachable or that each branch resets every view left by a preceding branch.

## In-call conditions and overlays

| Condition | Current code-visible behavior | Source / uncertainty |
| --- | --- | --- |
| Reconnecting | `isReconnecting` shows network-drop progress and “Reconnecting…” banner in normal in-call rendering. | Call-state callback sets this flag; verify recovery clearing and display on device. |
| Local microphone muted | Microphone icon and styling show the user choice; restriction text separately explains focus/permission/engine pauses. | MediaController/LocalMediaPolicy; unit-covered policy and screen facts, actual audio needs device checks. |
| Local camera off | Local preview hidden; camera icon shows user choice. Background, focus, network and encoder restrictions have separate text. | Media owner retains intent through restrictions/rejoin; resets on a new call. Capture and focus layout need device checks. |
| Screen sharing | Consent → starting → active, with call/request IDs. Indicator/highlight requires successful capture; denial, failure, stop or end clears it. | Unit sequences cover stale/duplicate results, failures and release retries; Android consent/foreground service/capture need device checks. |
| Remote on hold / camera off / video paused | Avatar overlay uses priority: on hold, then camera off, then video paused. | `renderRemoteVideoOverlay`; verify simultaneous conditions and focus swapping. |
| Remote microphone muted | Peer microphone mute indicator shown when not in Android picture-in-picture. | Separate callback updates in-call state. |
| Video unsupported | In-call render hides both video views when `isVideo` is false. | Verify audio-only appearance and remote overlay interaction. |
| Controls hidden / shown | In-call chrome can auto-hide; video taps affect visibility or focus. | Activity also keeps visibility and focus in fields outside `UiState`. Verify actual hit targets. |
| Picture-in-picture | Remote video is shown; local video, controls, settings, timer, indicators and reconnect banner are hidden. Remote pause overlay still renders. | Android controls actual PiP lifecycle and window. |
| Settings sheet | In call: confirmed audio-route label (including wired) and available choices. Outside call: server address, pairing status and reset when paired. Quality and diagnostics are also present. | Unavailable devices are disabled; rejected selection keeps actual route and shows failure. Android route switching needs device checks. |
| Diagnostics | Overlay provides telemetry text, copy, share and close. | Opened from settings; Back dismisses diagnostics first. |
| Status dots | Server and peer indicators update with connectivity/presence callbacks. | Code uses green/red backgrounds for these indicators; they are hidden in PiP. |
| Proximity | Entering `InCall` starts the proximity sensor; leaving stops it. | Actual screen behavior depends on Android and hardware; verify on device. |
| Local preview interaction | Drag the local preview; release snaps it toward a corner or stashes most of it beyond an edge. Tapping a stashed preview restores it; tapping otherwise changes video focus. | [Touch and snap handling](../../app/src/main/java/com/directvc/MainActivity.kt#L643). Verify bounds, orientation and interaction with hidden controls on device. |
| Debug status | Debug builds show a status text view updated by the logging listener; release builds hide it. | [Debug setup](../../app/src/main/java/com/directvc/MainActivity.kt#L495). |

## Events and lifecycle observed in code

| Event | Current handling | Limits / questions |
| --- | --- | --- |
| Permissions accepted | First gate failed writes or damaged records. If unpaired, show pairing entry. If paired but not approved, show awaiting approval and initiate approval checks. Otherwise reattach to a live service engine if present or start connection flow. | Stored state and live engine are different sources; process death and configuration changes need device checks. |
| Capture permission revoked | Resume and active duration ticks refresh camera/mic grants. Disable tracks, terminate with Permission removed, then gate the next standby/call action. Entry also requires notification permission. | Unit coverage proves owner policy/cleanup reason; Android may kill the process on revocation. No live callback API is assumed; device checks required. |
| Pair room authentication | Controller returns waiting-for-peer. | Network failures and closed room have different branches. |
| Local code match, then server `pair_done` | Local match moves to confirming; completion commits the four-field pairing record once, then shows awaiting approval. Failure shows save failed and disconnects. | Unit coverage includes changed preference memory after commit failure; actual durability and peer reconciliation need device checks. |
| Call-mode authentication succeeds | Controller commits the pairing record with server approval and no pending code. Failure blocks further approval/calling until retry succeeds. | The server remains a separate authority; legacy pending-code variants have unit coverage. |
| Handshake / connection timeout | CallController owns attempt-scoped 15-second handshake and 20-second connecting deadlines. | Protocol failure/timeout requests cleanup and a specific ended outcome; legacy production deadlines are disabled. |
| Recovery timeout | CallController owns one 60-second deadline; duplicate recovery events do not extend it. | Cancels retries, cleans up, then retains a Connection Lost ended screen. |
| Reconnection succeeds | Current engine/attempt results return to active; peer facts reconstruct all remote indicators. Duration uses the original monotonic start. | Unit sequences cover timers/peer facts; device media recovery remains unverified. |
| Back | Dismiss diagnostics, then settings; in call enter PiP unless sharing; outgoing cancels; incoming declines; pairing returns to entry; otherwise background the task. | Connecting-to-peer has no dedicated Back branch in this handler. |
| Leave app during call | Attempts PiP when not sharing; screen sharing affects Back behavior. | Android and device support determine actual outcome. |
| Activity returns during a call | Observes retained call/media state and binds new sinks to the same engine; no new controller, handshake or call is started. | Fake sequences cover ownership/attachments. Android lifecycle and actual video rendering remain device checks; no live restore from a stored ID. |
| Call end | Owner enters terminating, freezes duration and invalidates further call results. Captured releases run; only failed releases retry. | Acknowledgement publishes ended; notification failure does not prevent cleanup. Actual Android release behavior needs device checks. |
| Activity pause / resume | Pause updates local camera policy and sends video-paused status during a connected call; in waiting-for-server or waiting-for-peer it disconnects signaling. Resume permits foreground camera, may send updated pause status, and reconnects signaling for those waiting states. | [Lifecycle callbacks](../../app/src/main/java/com/directvc/MainActivity.kt#L3273); Android and service timing need device checks. |
| Configuration change | Activity updates remote-video scaling for orientation and recalculates screen-share dimensions if sharing. | [Configuration handler](../../app/src/main/java/com/directvc/MainActivity.kt#L3305); the manifest declares handled configuration changes. |

## Invitations and transient standby messages

The following behavior is taken from the [invitation handlers](../../app/src/main/java/com/directvc/MainActivity.kt#L2516); it is not a guarantee that a remote event is delivered.

| Event | Current handler behavior |
| --- | --- |
| Outgoing accepted | For an accepted message matching the current outgoing invitation, after freshness and signature checks, start the handshake and show connecting. |
| Outgoing declined | A matching signed decline returns to online standby with a decline substatus. |
| Outgoing timeout | Attempt/token-scoped 45-second deadline returns No Answer; an old/dequeued timer cannot affect a replacement. |
| Incoming accept / decline | Accept sends acceptance and starts the handshake; decline sends a decline and returns to online standby. |
| Incoming timeout | Attempt/token-scoped 45-second deadline returns Missed Call and clears the matching hint. |
| Remote cancellation | A matching signed cancellation returns a pending incoming invitation to standby; for a matching active attempt it terminates locally and shows call-ended. The handler checks state again on the UI thread. |
| Peer goes offline | Pending invitations return an offline outcome; setup without viable ICE fails and cleans up. Healthy direct media is retained when signaling presence is lost. |
| Simultaneous outgoing calls | The smaller invitation ID wins: one side accepts the incoming invitation, the other declines it. |
| New invitation while already incoming | Only a newer signed invitation replaces the pending one and gets a fresh 45-second deadline; old actions/timers are ignored. |
| New invitation during a connected or reconnecting call | Scoped old-attempt cleanup precedes acceptance/handshake. Shared signaling, local choices and the original start time are retained. |

**Standby outcomes (M3):** the renderer now displays the presenter's supplied title. “No Answer”, “Missed Call”, “Call Declined” and “Call Cancelled” remain through connection/presence changes until tapped or a new call invitation starts. Presence and authorization separately gate Start Call. Presenter behavior has unit coverage; visual behavior still needs device checks.

## Settings, system UI, and feedback

| Situation | Current behavior |
| --- | --- |
| Settings outside a call | Displays paired/unpaired status and abbreviated key, server address field, save/reconnect, and reset when paired. Saving a valid `wss://` address disconnects and starts the appropriate connection flow; invalid input invokes an error state. |
| Settings during a call | Shows speaker, earpiece and Bluetooth selection; Bluetooth is disabled when unavailable. Address and pairing controls are replaced by a locked-settings message. |
| Quality selector | Expands a drawer to select HD or FHD. Preference is stored and sent if the data channel is open; effective 1080p requires both local and remote preferences. |
| Settings to diagnostics | The diagnostics button starts hiding the settings sheet and shows the diagnostics overlay. Both transitions are asynchronous visual operations; verify their visible ordering on device. |
| Reset pairing | Credentials authorize only a pending request for the same record. Cancelled, duplicate, changed-record and untracked results do not reset. A checked full clear precedes key deletion; either failure retains a process-only reset retry. Missing/unavailable credentials leave data intact. After activity recreation, an untracked credential result is ignored and the user requests reset again. |
| Screen-share consent | Android presents capture consent. Success starts the sharing flow; a non-success result clears the activity sharing flag and indicator. |
| Battery optimization | Starting pairing may request Android's battery-optimization exemption if not already exempt. Actual system UI depends on Android. |
| Sharing and toasts | Diagnostics supports copy and share; Android displays a share chooser. Copying approval or diagnostics and approval success show toasts. Exported diagnostic files are cleaned up on share result and resume. |

See [settings and actions](../../app/src/main/java/com/directvc/MainActivity.kt#L418), [system activity results](../../app/src/main/java/com/directvc/MainActivity.kt#L239), and [reset flow](../../app/src/main/java/com/directvc/MainActivity.kt#L1910).

## Error variants

These share the `UiState.Error` renderer but have different triggers and actions. The table is a code-path inventory, not proof that every variant is reachable in a given session.

| Error or condition | Action in the corresponding code path |
| --- | --- |
| Invalid server address | “Back”; destination differs by caller: pairing entry or offline standby. |
| Keystore error | “Retry” retries identity-key handling. |
| Identity key missing with pinned peer | Clears pinned pairing and offers “Pair Again”. |
| Security rejection | “Close” finishes the activity; cipher rejection first tears down the call locally. |
| Screen lock required / unavailable | “Back” returns to pairing entry. |
| Call setup failure / handshake failure / protocol mismatch | Error-specific message with retry or other caller-supplied action; inspect individual callback before changing behavior. |
| No direct path / timed out | “Try Again” starts the call flow. |
| Connection replaced | “Rejoin” starts the call flow. |
| Room full | Activity has a `4404` branch where “Retry” starts call or pairing flow according to pairing lock. The signaling close handler explicitly forwards `4401`, `4403`, and `4409`, while other closes follow retry handling; reachability of this branch needs further verification. |
| Key not approved / other authentication failure | `4403` on an approved pairing shows server-rejected recovery without clearing data. Pending approval and closed pairing rooms retain their distinct branches. Other authentication failures offer “Pair Again”: approved devices require screen lock before a checked pairing/identity reset; unapproved devices use a checked pairing clear before a fresh attempt. |

See [identity and reset errors](../../app/src/main/java/com/directvc/MainActivity.kt#L1810), [call-state errors](../../app/src/main/java/com/directvc/MainActivity.kt#L2247), and [authentication errors](../../app/src/main/java/com/directvc/MainActivity.kt#L2389).

## Existing event safeguards

- [Call attempt correlation](../../app/src/main/java/com/directvc/call/CallAttemptCorrelation.kt) tags and matches applicable relayed messages against the active call ID. Invitation acceptance, decline and cancellation also check current state and/or IDs.
- Incoming invitations check a signature, timestamp freshness, stored attempt ID and a bounded in-memory set of seen IDs. Acceptance and cancellation have freshness checks; do not assume every message type has identical checks.
- [SignalingClient](../../app/src/main/java/com/directvc/net/SignalingClient.kt#L38) associates posted listener callbacks with a connection generation; `connect`, `disconnect` and `clearDeadSocket` advance it. Callbacks queued under an older generation are discarded. Socket callbacks also check whether their socket is current.
- `PairingController` captures an attempt ID in every pair-mode listener; its reducer ignores old IDs and duplicate protocol results. `ConnectionController` additionally guards call-mode callbacks by its owned connection generation and invalidates it before disconnecting captured resources.
- These safeguards do not establish that every callback, media operation, cancellation, or process-restart race is covered. Map their exact scope and validate representative sequences before relying on them.

## Additional workflow traces

| Workflow | Implemented path | Limit / verification needed |
| --- | --- | --- |
| Reject security code | Cancels approval checks, aborts ephemeral pairing state and disconnects signaling before showing `Pairing.Failed`. Retry starts a fresh flow. | Unit sequences cover late completion and old callbacks during a replacement attempt; button wiring and peer recovery need device checks. |
| Back during pairing | Cancels approval checks, aborts ephemeral pairing state, disconnects signaling and shows pairing entry. Completed durable pairing is preserved. | Unit sequences cover cancellation after Match and leaving approval; lifecycle and two-phone behavior need device checks. |
| Pair completed → approval → restart | Completion and approval each use one checked four-field commit through [storage](../../app/src/main/java/com/directvc/pairing/StorageManager.kt). Failed writes retain identical retry data and a process-only fence shared across activity instances. Startup classifies stored records; replacing an unapproved pairing first checks a committed clear. | Unit tests model recreation/restart, malformed records and legacy exceptions. Real Android process death/durability and recovery UI remain unverified. |
| Reconnecting → connected | Current engine/attempt becomes active; original monotonic duration and peer hold/paused/mute/camera facts are retained. | Unit coverage exists for deadline/callback races, duration and peer-screen reconstruction; Android/device sequencing remains unverified. |
| Foreground / bandwidth / audio focus | MediaController owns immutable [LocalMediaPolicy](../../app/src/main/java/com/directvc/call/LocalMediaPolicy.kt); availability also requires current permissions and verified/open engine. Every applicable restriction is shown separately from intent. | Unit-covered policy, per-call reset, rejoin, peer facts and indicator mapping. Device transmission remains unverified; bandwidth hard pause remains disabled by the existing watchdog configuration. |

## State ownership and known inspection limits

- `UiState` represents the current screen and some in-call flags; the activity also owns controls visibility, video focus, overlays, and callback-driven view updates. The UI is not fully represented by `UiState` alone.
- AppGraph retains process workflows and per-chain call/media owners. CallController owns production deadlines; the legacy state machine remains a timer-disabled compatibility wrapper. Engine/platform callbacks target retained coordination. Presentation-only controls/focus/overlays remain activity fields until M8.
- Pairing lock, approval, pending code, server URL, video-quality preference and call-attempt ID have storage accessors. Their correctness under interrupted writes and reconciliation requires further analysis.
- This document does not claim all events, errors, combinations, visual details, or valid transitions have been enumerated. In particular, callback ordering, stale events, layout carryover, service recreation and two-phone behavior require focused tracing and authorized testing.
- The next design step is a separate **target** matrix: decide desired behavior, ownership, explicit events and effects, durable facts, invalid transitions and acceptance cases. Do not treat this inventory as that target.
