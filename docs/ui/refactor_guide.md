# Cleanup implementation guide

Read [cleanup progress](cleanup_progress.md) first for the current checkpoint and next work. The [target specification](target_state_specification.md) defines acceptance; the [implementation inventory](component_state_matrix.md) records code observations, not device evidence.

Use one agent, targeted reads, and complete behavior changes. Preserve unrelated work, protocol/security checks and existing patterns. The owner authorized routine edits/checks, but requested a stop and report after each milestone. Complete the currently authorized milestone, then stop; do not start the next one without a new instruction. Do not commit, push, merge or destructively clean up without an explicit request.

Run focused behavioral tests while editing, then the full Android unit suite at integration checkpoints. Use the JDK at `/path/to/jdk` and `./gradlew testDebugUnitTest --no-daemon --console=plain --max-workers=1`. Record actual lint/build results. Source-string tests are convention checks; replace them only when behavior tests cover their guarantees. Never use mockup appearance or fake storage as runtime/device proof.

M8 renderer checkpoint: 260 tests / 36 suites pass; lint 0 errors / 147 warnings. MainActivity is 894 lines. Nine Robolectric tests cover the actual layout and 900 ordered transitions; visual design (M9) is next, only after a new instruction.

## Needs device check

No phones are available. Integration checkpoints are **tested, not verified on devices**; release readiness is separate.

- Pairing: Reject/Back/retry UI, peer cancellation/completion ordering, server reauthorization, damaged-record recovery and credential dialogs.
- Persistence: real disk write failure, process death before/after commits, retries and state after activity recreation.
- Connection: foreground/background standby disconnect/reconnect, presence/outcome display and both-app-open behavior.
- Invitations/calls: crossed accept/cancel/end/reconnect messages, glare, replacement invitations, rejoin, timer continuity and cleanup.
- Media: real audio focus/routes/Bluetooth, permission revocation, camera restrictions, projection denial/stop/late results and foreground-service types.
- Lifecycle/rendering: dark-mode and other recreation, PiP, orientation, local preview movement, overlays, hit targets and renderer carryover.

Add concrete limitations discovered during implementation here. Do not mark these checked without device evidence.
