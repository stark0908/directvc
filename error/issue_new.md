# Final review fixes

## Physical-device findings (2026-11-09, v1.3.2)

- [x] ~~Remote hangup falls into recovery.~~ Keep the authenticated signaling socket during calls and send a session-encrypted hangup over both signaling and SCTP before teardown. Ignore recovery/connected callbacks after termination. Regression covers an OPEN data channel that accepts but drops the hangup, duplicate paths, and forged hangup messages. Both phones need the updated app; server source is unchanged.
- [x] ~~Diagnostics invents incoming 1920x1080 when no decoded dimensions exist.~~ Show Unknown until actual dimensions and decoded frames exist; show transport/ciphers from stats, receive progress, decoder implementation, and correctly label Java heap. Count FPS/loss increments from zero and avoid negative rates after counter resets.
- [x] ~~Bandwidth handling masks congestion and prevents video from adapting below its profile minimum.~~ Use the actual bandwidth estimate without raising it to the sending rate; remove enforced video bitrate floors for camera and screen sharing. Add sanitized receive-pipeline telemetry.
- [x] ~~Regression tests, lint, and debug/release compilation for these changes.~~ 129 tests passed, zero failures/errors; both APKs built; lint passed with zero errors and 164 warnings. Build log: `/tmp/directvc-call-fixes-build.log`.
- [ ] Verify the original missing-video failure on two physical phones with the updated APK. Screenshots show up to 97.5% video loss, 66.7% audio loss, 1,384 ms RTT, and zero incoming decoded frames. These explain the absence of usable video but do not establish the underlying network/codec cause. Only the Samsung is connected to ADB; user selected continuing with that phone only.

Captured original call: connected at 21:56:51 IST, entered final recovery at 22:01:36, hit the 60-second recovery timeout at 22:02:36, and reached CALL_ENDED only at 22:03:02. The incoming renderer received zero frames in the captured WebRTC logs. Device diagnostics are preserved at `/tmp/directvc-hangup-device.log` and process logs at `/tmp/directvc-call-process.log`. These changes are local and have not been published as a new release.

Fix issues in the order below. Checked and struck-through items have been implemented; final verification is recorded below.

- [x] ~~1. [P1] Bandwidth recovery can override camera-off, background, and audio-focus restrictions.~~ Centralized transmission policy combines all restrictions; recovery only removes the bandwidth restriction.
- [x] ~~2. [P1] New/replacement engines can transmit despite retained mute/camera-off controls.~~ Apply retained preferences before creating tracks on all engine creation paths; camera startup and cipher activation honor those preferences.
- [x] ~~3. [P1] Signaling failure cancels the recovery deadline and strands queued recovery payloads.~~ Transport failures preserve active call deadlines; successful authentication drains pending payloads without replacing active call state.
- [x] ~~4. [P2] Hanging up leaves session retries and queued recovery messages alive.~~ Teardown resets the router, clears queued payloads, disconnects signaling, and stops the coordinator from accepting further recovery work.
- [x] ~~5. [P2] Incoming ICE candidates arriving before remote SDP are discarded.~~ Candidates are queued in order on the engine handler and drained only after remote SDP succeeds; closing clears the queue.
- [x] ~~6. [P2] Pairing completion races with disconnect cleanup.~~ Mark both authenticated participants complete under the room lock before sending pair_done; completed departures no longer abort the peer.
- [x] ~~7. [P2] Android lint fails with 11 errors.~~ Use AppCompat tint attributes and explicitly declare camera hardware optional.

## Verification

- [x] ~~Android regression/unit tests.~~ 114 passed, zero failures/errors (including nine new regressions).
- [x] ~~Go tests with race detector and go vet.~~ `go test -race -count=1 ./...` and `go vet ./...` passed; daemon compiled to `/tmp/directvc-review`.
- [x] ~~Android debug and release compilation/APK assembly.~~ Both APK variants built successfully. Release APK is unsigned because no release signing configuration is present.
- [x] ~~Android lint.~~ Passed with zero errors; existing warnings remain.

Physical-device call, network handoff, and screen-sharing acceptance tests require the target phones.

Final Android verification: `./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease --rerun-tasks --no-daemon` — BUILD SUCCESSFUL; all 103 tasks executed.

Regression coverage includes media restrictions and retained mute settings, recovery deadlines during signaling outages, stopped coordinator behavior, stale SDP/signaling callbacks, candidate buffering/cleanup, and completed pairing departures.

Artifacts:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`
- `app/build/reports/lint-results-debug.html`

`git diff --check` passed.

## Release 1.3.1 verification

- [x] Android version name 1.3.1 and version code 10 verified in both APK metadata files.
- [x] 114 Android tests passed; debug/release APK builds and lint passed (zero errors, 173 warnings).
- [x] Uncached Go race tests, go vet, and static Linux amd64 server build passed.
- [x] APKs and server binary packaged with SHA-256 checksums for release publication.

## Post-release fix: single-phone pairing status

- [x] ~~Closed pairing windows incorrectly displayed Codes Matched.~~ Pair-mode 4403 now shows Pairing Is Closed with a directvc pair instruction and manual retry.
- [x] ~~A lone phone had no distinct waiting state.~~ Successful pairing-room admission shows Waiting for the Other Phone without changing approval or pinning a peer.
- [x] ~~Pair-mode authentication incorrectly marked the device approved and erased pending codes.~~ Only successful call-mode authentication records server approval.
- [x] ~~Local Match displayed success before peer confirmation.~~ Local confirmation shows Waiting for Peer Confirmation; the approval screen follows verified pair_done.
- [x] ~~Approval retries ran for unpaired devices.~~ Polling requires an actual locked peer pairing in call mode; pairing transport failures show connection/retry status.
- [x] Android verification: 120 tests passed (six new pairing regressions), both APK builds passed, lint passed with zero errors and 164 warnings.

This fix is included in release 1.3.2; the previously published v1.3.1 assets are unchanged. No server code changes are required for this fix.

## Release 1.3.2 verification

- [x] Both APK metadata files report version 1.3.2 and version code 11.
- [x] 120 Android unit tests passed with zero failures/errors.
- [x] Debug and release APK assembly passed; lint passed with zero errors and 164 warnings.
- [x] APKs packaged with SHA-256 checksums. The release APK remains unsigned.
- [x] Server source is unchanged from v1.3.1; no server deployment is required.
