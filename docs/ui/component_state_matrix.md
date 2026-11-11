# DirectVC: Current UI State Matrix

This is an inventory of the **current implementation**, not a proposed design or a complete state-machine specification. It was assembled by static code inspection; screens, event sequences, timing, and behavior on devices have not been verified in this review. Text and controls describe the renderer and layout; actual appearance and reachability can depend on previous state, asynchronous callbacks, Android, and device capabilities.

Sources: [UI state types](../../app/src/main/java/com/directvc/ui/UiState.kt), [activity and renderer](../../app/src/main/java/com/directvc/MainActivity.kt), [layout](../../app/src/main/res/layout/activity_main.xml), [pairing controller](../../app/src/main/java/com/directvc/pairing/PairingConnectionController.kt), [call state machine](../../app/src/main/java/com/directvc/call/CallStateMachine.kt), and [storage](../../app/src/main/java/com/directvc/pairing/StorageManager.kt). Lines and behavior can change with the code.

## Screen states

| UI state / condition | Rendered content | Available actions and transitions seen in code |
| --- | --- | --- |
| Permissions required | Alert icon, “Permissions Required”, explanation. Copy depends on `isPermanentlyDenied`. | “Grant Permissions” requests again, or “Open Settings” opens Android app settings. The initial request includes camera, microphone and, on Android 13+, notifications. |
| Pairing: enter address | “DirectVC Setup”, peer avatar, “Start Pairing”. Server address is edited through settings. | Start pairing; open settings. A locked pairing is guarded by the pairing flow. |
| Pairing: connecting | Amber avatar, spinner, “Connecting to Server…” and “Joining the pairing room…”. | Settings; Android Back returns to pairing entry and disconnects. |
| Pairing: waiting for peer | Amber avatar, spinner, “Waiting for the Other Phone…”. | Settings; Back returns to pairing entry. |
| Pairing: exchanging codes | Amber avatar, spinner, “Verifying Peer…”. | Settings; Back returns to pairing entry. |
| Pairing: compare code | “Verify Security Code”, formatted eight-digit code, instructions. | “Match” confirms locally. “Reject” sets pairing failure; its click handler does not call the pairing manager's abort function. Back returns to entry. [Handler](../../app/src/main/java/com/directvc/MainActivity.kt#L448). |
| Pairing: confirming | Amber avatar, spinner, “Waiting for Peer Confirmation…”. | Settings; Back returns to entry. Completion depends on the peer and server. |
| Pairing: window closed | “Pairing Is Closed”, instructions to run `directvc pair`; no spinner. | “Try Pairing Again” starts pairing; settings; Back to entry. |
| Pairing: server unreachable | “Unable to Connect to Server”, retry message and spinner. | Transport owns retries; settings; Back to entry. |
| Pairing: awaiting approval | “Codes Matched!” and approval command when an eight-digit code is available; otherwise “Awaiting Server Approval” and pending-pairing guidance. | Copy command when shown; “Check Server Approval”; automatic approval checks; settings; Back to entry. |
| Pairing: failed | Alert icon, “Pairing Failed” and reason. | “Try Pairing Again” returns to pairing entry; settings. |
| Connecting to server | Amber avatar and spinner; “Connecting to Server…” with authentication or retry text. | Settings. Subsequent UI depends on signaling and call-state callbacks. |
| Standby: peer offline | Peer avatar with red presence badge; waiting or callback-supplied status. | Settings; start-call button hidden. |
| Standby: peer online | Peer avatar with green presence badge; “User is Online” and status. | “Start Call” or “Rejoin” when a stored call-attempt ID exists; settings. |
| Outgoing invitation | Green avatar, “Calling …” and waiting-for-acceptance text. | Cancel/end button is rendered for `OutgoingCall`; Back invokes cancel; settings. |
| Incoming invitation | Green avatar, “User is Calling”, incoming-call text. | Accept or decline; Back invokes decline; settings. |
| Connecting to peer | Amber avatar, spinner, “Connecting to Peer…” with authentication or direct-path message. | Cancel/end button when an active attempt is available; settings. |
| In call | Black canvas, remote/local video when enabled, call timer and media controls; overlays and indicators depend on conditions below. | Mute, camera, screen share, switch camera, end call, settings, video focus and control visibility. Some are hidden in picture-in-picture. |
| Call ended | Red avatar, title and status, optional duration. | “Return to Standby” invokes the state's callback, normally `startCallFlow`; settings. |
| Error | Alert icon with caller-supplied title, message and action. | Caller-supplied action; settings. Examples include invalid address, authentication, keystore, handshake and no direct path errors. |

The names above identify render branches, not proof that all combinations are reachable or that each branch resets every view left by a preceding branch.

## In-call conditions and overlays

| Condition | Current code-visible behavior | Source / uncertainty |
| --- | --- | --- |
| Reconnecting | `isReconnecting` shows network-drop progress and “Reconnecting…” banner in normal in-call rendering. | Call-state callback sets this flag; verify recovery clearing and display on device. |
| Local microphone muted | Microphone icon and styling change. | Controlled by in-call state and media operation; verify actual audio and display stay synchronized. |
| Local camera off | Local video view hidden; camera icon and styling change. | Verify capture behavior and video-focus interactions on devices. |
| Screen sharing | Share indicator shown and button highlighted; Android capture consent is involved. | Android controls consent; verify denial, stop, and foreground-service behavior. |
| Remote on hold / camera off / video paused | Avatar overlay uses priority: on hold, then camera off, then video paused. | `renderRemoteVideoOverlay`; verify simultaneous conditions and focus swapping. |
| Remote microphone muted | Peer microphone mute indicator shown when not in Android picture-in-picture. | Separate callback updates in-call state. |
| Video unsupported | In-call render hides both video views when `isVideo` is false. | Verify audio-only appearance and remote overlay interaction. |
| Controls hidden / shown | In-call chrome can auto-hide; video taps affect visibility or focus. | Activity also keeps visibility and focus in fields outside `UiState`. Verify actual hit targets. |
| Picture-in-picture | Remote video is shown; local video, controls, settings, timer, indicators and reconnect banner are hidden. Remote pause overlay still renders. | Android controls actual PiP lifecycle and window. |
| Settings sheet | In call: audio route controls and message that address/pairing settings are locked. Outside call: server address, pairing status and reset when paired. Quality and diagnostics controls are also present. | Bluetooth selection is disabled when unavailable; inspect on device. |
| Diagnostics | Overlay provides telemetry text, copy, share and close. | Opened from settings; Back dismisses diagnostics first. |
| Status dots | Server and peer indicators update with connectivity/presence callbacks. | Code uses green/red backgrounds for these indicators; they are hidden in PiP. |
| Proximity | Entering `InCall` starts the proximity sensor; leaving stops it. | Actual screen behavior depends on Android and hardware; verify on device. |
| Local preview interaction | Drag the local preview; release snaps it toward a corner or stashes most of it beyond an edge. Tapping a stashed preview restores it; tapping otherwise changes video focus. | [Touch and snap handling](../../app/src/main/java/com/directvc/MainActivity.kt#L643). Verify bounds, orientation and interaction with hidden controls on device. |
| Debug status | Debug builds show a status text view updated by the logging listener; release builds hide it. | [Debug setup](../../app/src/main/java/com/directvc/MainActivity.kt#L495). |

## Events and lifecycle observed in code

| Event | Current handling | Limits / questions |
| --- | --- | --- |
| Permissions accepted | If unpaired, show pairing entry. If paired but not approved, show awaiting approval and initiate approval checks. Otherwise reattach to a live service engine if present or start connection flow. | Stored state and live engine are different sources; process death and configuration changes need device checks. |
| Pair room authentication | Controller returns waiting-for-peer. | Network failures and closed room have different branches. |
| Local code match, then server `pair_done` | Local match moves to confirming; completed pairing stores pairing lock, approval status and pending code, then shows awaiting approval. | Verify both phones, duplicate and late callbacks. |
| Call-mode authentication succeeds | Controller stores server approval and clears pending approval code. | The server remains a separate authority; verify restart and denial cases. |
| Handshake / connection timeout | Call machine schedules handshake at 15 seconds and connection at 20 seconds; no direct path presents an error. | Scheduled server/peer waiting has no timeout; `triggerTimeout()` has separate manual behavior. |
| Recovery timeout | Call machine schedules 60 seconds, transitions to recovery failed, then waiting for peer. | Check the ordering of cleanup, UI rendering and subsequent callbacks. |
| Reconnection succeeds | Transition back to `CONNECTED` renders a new `InCall`, whose default `isReconnecting` is false. Leaving `CONNECTED` stops the call timer and returning to it starts the timer again. | [Call-state listener](../../app/src/main/java/com/directvc/MainActivity.kt#L2172); verify displayed duration and event timing on device. |
| Back | Dismiss diagnostics, then settings; in call enter PiP unless sharing; outgoing cancels; incoming declines; pairing returns to entry; otherwise background the task. | Connecting-to-peer has no dedicated Back branch in this handler. |
| Leave app during call | Attempts PiP when not sharing; screen sharing affects Back behavior. | Android and device support determine actual outcome. |
| Activity returns with active service engine | Reattaches to the engine and renders in-call state if engine exists and is open. | Does not establish that a call survives process death; several fields are reconstructed from activity state. |
| Call end | Local teardown releases call resources and normally renders call-ended; remote and error paths can use other transitions. | Verify signaling/data-channel races and repeated termination. |
| Activity pause / resume | Pause updates local camera policy and sends video-paused status during a connected call; in waiting-for-server or waiting-for-peer it disconnects signaling. Resume permits foreground camera, may send updated pause status, and reconnects signaling for those waiting states. | [Lifecycle callbacks](../../app/src/main/java/com/directvc/MainActivity.kt#L3273); Android and service timing need device checks. |
| Configuration change | Activity updates remote-video scaling for orientation and recalculates screen-share dimensions if sharing. | [Configuration handler](../../app/src/main/java/com/directvc/MainActivity.kt#L3305); the manifest declares handled configuration changes. |

## Invitations and transient standby messages

The following behavior is taken from the [invitation handlers](../../app/src/main/java/com/directvc/MainActivity.kt#L2516); it is not a guarantee that a remote event is delivered.

| Event | Current handler behavior |
| --- | --- |
| Outgoing accepted | For an accepted message matching the current outgoing invitation, after freshness and signature checks, start the handshake and show connecting. |
| Outgoing declined | A matching signed decline returns to online standby with a decline substatus. |
| Outgoing timeout | After 45 seconds, the runnable cancels the outgoing invitation and requests online standby with “No Answer” and “Call was not answered.” |
| Incoming accept / decline | Accept sends acceptance and starts the handshake; decline sends a decline and returns to online standby. |
| Incoming timeout | After 45 seconds, clears the incoming ID and requests online standby with “Missed Call” and “Incoming call timed out.” |
| Remote cancellation | A matching signed cancellation returns a pending incoming invitation to standby; for a matching active attempt it terminates locally and shows call-ended. The handler checks state again on the UI thread. |
| Peer goes offline | Pending invitations return to offline standby; a handshake or connecting attempt normally tears down and returns to waiting, with an exception when ICE is already connecting or connected. A connected call is not ended by this callback. |
| Simultaneous outgoing calls | The smaller invitation ID wins: one side accepts the incoming invitation, the other declines it. |
| New invitation while already incoming | A different incoming invitation can replace the pending one and restart its timer. |
| New invitation during a connected or reconnecting call | The handler calls `acceptIncomingCall` for the new attempt; verify the end-to-end replacement behavior. |

**Rendered title caveat:** the standby renderer displays “User is Online” whenever `isPeerOnline` is true, even if a handler passes a different `peerLabel` such as “No Answer”, “Missed Call”, “Call Declined”, or “Call Cancelled”. The supplied substatus is rendered. See [standby renderer](../../app/src/main/java/com/directvc/MainActivity.kt#L1281).

## Settings, system UI, and feedback

| Situation | Current behavior |
| --- | --- |
| Settings outside a call | Displays paired/unpaired status and abbreviated key, server address field, save/reconnect, and reset when paired. Saving a valid `wss://` address disconnects and starts the appropriate connection flow; invalid input invokes an error state. |
| Settings during a call | Shows speaker, earpiece and Bluetooth selection; Bluetooth is disabled when unavailable. Address and pairing controls are replaced by a locked-settings message. |
| Quality selector | Expands a drawer to select HD or FHD. Preference is stored and sent if the data channel is open; effective 1080p requires both local and remote preferences. |
| Settings to diagnostics | The diagnostics button starts hiding the settings sheet and shows the diagnostics overlay. Both transitions are asynchronous visual operations; verify their visible ordering on device. |
| Reset pairing | Android credential confirmation is launched when a secure screen lock is available; a successful result executes reset. Missing or unavailable screen lock shows an error; a non-success result does not invoke reset. |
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
| Key not approved / other authentication failure | “Pair Again” resets pairing and opens pairing entry in these branches. A `4403` with pending approval or a closed pairing room takes a different branch. |

See [identity and reset errors](../../app/src/main/java/com/directvc/MainActivity.kt#L1810), [call-state errors](../../app/src/main/java/com/directvc/MainActivity.kt#L2247), and [authentication errors](../../app/src/main/java/com/directvc/MainActivity.kt#L2389).

## Existing event safeguards

- [Call attempt correlation](../../app/src/main/java/com/directvc/call/CallAttemptCorrelation.kt) tags and matches applicable relayed messages against the active call ID. Invitation acceptance, decline and cancellation also check current state and/or IDs.
- Incoming invitations check a signature, timestamp freshness, stored attempt ID and a bounded in-memory set of seen IDs. Acceptance and cancellation have freshness checks; do not assume every message type has identical checks.
- [SignalingClient](../../app/src/main/java/com/directvc/net/SignalingClient.kt#L38) associates posted listener callbacks with a connection generation; `connect`, `disconnect` and `clearDeadSocket` advance it. Callbacks queued under an older generation are discarded. Socket callbacks also check whether their socket is current.
- These safeguards do not establish that every callback, media operation, cancellation, or process-restart race is covered. Map their exact scope and validate representative sequences before relying on them.

## Additional workflow traces

| Workflow | Implemented path | Limit / verification needed |
| --- | --- | --- |
| Reject security code | The [Reject click listener](../../app/src/main/java/com/directvc/MainActivity.kt#L450) changes the UI to `Pairing.Failed`. It does not itself call `abortPairing` or disconnect signaling, so the pairing manager is not reset by that handler. | Check subsequent peer messages and cleanup on both devices; do not assume the failed screen terminates the protocol. |
| Back during pairing | The [Back handler](../../app/src/main/java/com/directvc/MainActivity.kt#L1546) cancels approval checks, disconnects signaling and shows pairing entry. It does not call the pairing manager's reset or abort methods in that branch. | Disconnection invalidates previously posted signaling callbacks via the generation guard; verify subsequent re-entry and protocol state. |
| Pair completed → approval → restart | [PairingManager](../../app/src/main/java/com/directvc/pairing/PairingManager.kt#L168) writes the pinned key, pairing lock, approval flag and pending code through separate storage calls. `onPairDone` shows awaiting approval and starts call-mode signaling; call-mode authentication records approval and clears the code. At startup, an unapproved locked pairing returns to the approval screen and starts checking. | [Storage](../../app/src/main/java/com/directvc/pairing/StorageManager.kt#L53) uses separate preference edits. Interrupted writes and reconciliation with the server are not verified. |
| Reconnecting → connected | Call-state handling sets the reconnecting flag when entering recovery. A subsequent `CONNECTED` event constructs a new `InCall`, clearing that flag by default. | Remote hold and paused-video fields are not explicitly supplied in that construction; verify their behavior on recovery. The displayed timer restarts on re-entry to `CONNECTED`. |
| Foreground / bandwidth / audio focus | [LocalMediaPolicy](../../app/src/main/java/com/directvc/call/LocalMediaPolicy.kt) derives whether audio, camera and screen tracks may transmit from user choices plus audio focus, foreground eligibility and bandwidth restrictions. | The visible mute and camera controls reflect user choices; effective transmission can differ due to these temporary restrictions. Verify remote indicators and device behavior. |

## State ownership and known inspection limits

- `UiState` represents the current screen and some in-call flags; the activity also owns controls visibility, video focus, overlays, and callback-driven view updates. The UI is not fully represented by `UiState` alone.
- `CallStateMachine` owns call phases and timeouts, while `PairingManager`, `PairingConnectionController`, storage, signaling, media and Android each hold other facts. `transitionTo` itself does not define an allowed transition table.
- Pairing lock, approval, pending code, server URL, video-quality preference and call-attempt ID have storage accessors. Their correctness under interrupted writes and reconciliation requires further analysis.
- This document does not claim all events, errors, combinations, visual details, or valid transitions have been enumerated. In particular, callback ordering, stale events, layout carryover, service recreation and two-phone behavior require focused tracing and authorized testing.
- The next design step is a separate **target** matrix: decide desired behavior, ownership, explicit events and effects, durable facts, invalid transitions and acceptance cases. Do not treat this inventory as that target.
