# DirectVC UI upgrade

## Progress

- [x] ~~Step 1: split layouts and preserve gallery output~~ — `de6f261`.
- [x] ~~Step 2: tokens, text/button styles, theme and strings~~ — `6430867`.
- [x] ~~Step 3: copy changes~~ — `83002cd`.
- [x] ~~Step 4: resting/setup layout~~ — `3aca244`.
- [x] ~~Step 5: call screen, status container, dock and PiP~~ — `fe3b93b`.
- [x] ~~Step 6: motion, spinner/identity clearance, verification and commit~~ — `0745580`.
- [x] ~~Final gallery inspection, full tests/build and lint after the last correction~~ — 271 unit tests and 4 gallery tests passed separately; APK built; lint: 0 errors, 49 warnings. All 123 frames inspected (40 normal, 40 at font scale 1.3, 40 at 360×640dp, 3 at PiP size).
- [ ] Real-phone checks: smoothness, native video/PiP, system bars/cutouts and keyboard clearance.

Text line counts (`res/` XML + `ui/screens/` Kotlin): baseline 2,635;
steps 1–6: 2,500 / 2,726 / 2,805 / 2,854 / 2,902 / 2,887.
No behaviour changes proposed or implemented. This task file remains uncommitted.

## 0. Rules

1. **Behaviour does not change.** Same states, same buttons with the same actions, same transitions between states, same call, pairing, permission and network logic. Only how things look, read and animate changes.
2. `docs/ui/target_state_specification.md` (D1–D20) wins on any conflict.
3. If a change would need a behaviour change, don't do it. List it under "Proposed behaviour changes" in the report.
4. Verify each step with the screen gallery: `./gradlew testDebugUnitTest --tests '*ScreenGalleryTest' -Pscreenshots` → `app/build/screenshots/index.html`. The full unit suite must keep passing.
5. No new dependencies. XML layouts, styles, drawables and the existing renderers in `ui/screens/` only.
6. **No bloat.**
   - No new screens, features, decorative views, illustrations or extra text. Every visible element must already exist, or be listed in this file.
   - Reuse styles and drawables instead of adding near-duplicates.
   - Delete every resource, view and string that a change makes unused, in the same step.
   - Total lines in `res/` + `ui/screens/` must not grow beyond what the tokens and styles need. Report the before/after count.
   - Animations stay small helpers, not a framework.

## 1. Decisions (fixed)

| Topic | Decision |
|---|---|
| Branding | Keep the "Reminder" launcher name. No "DirectVC" or technical terms (WebRTC, P2P, signaling, codec, 1080p, Azure) on ordinary screens. Settings/diagnostics may keep technical details. |
| Theme | Light app; the call screen stays dark. **No dark mode** (no `values-night`) for now. |
| Font | System Roboto. No bundled font. |
| Identity | Replace the hardcoded `U` avatar (3 places) with one neutral person-silhouette vector, the same on every screen. |
| Status dots | Keep the two top dots exactly as they are (same position, size, colours, meaning). |
| Control auto-hide | Keep the current behaviour; only restyle. |

## 2. Cleanup first (no visual change)

1. Split `res/layout/activity_main.xml` (1,095 lines) into per-environment layouts joined with `<include>`: **resting** (standby, outgoing, incoming, ended), **setup** (pairing, permission, connecting to server, error), **call** (in-call, PiP). Keep every view ID so the renderers keep working.
2. Gallery output before and after must look the same.

## 3. Foundation (Phase 1)

**Tokens** in `res/values/`:

- `dimens.xml` spacing: 4, 8, 12, 16, 24, 32, 48dp (40dp allowed). Screen side padding 24dp.
- Radii: buttons 16dp, cards 24dp, bottom sheet 24dp, pills = capsule, call controls = circle.
- Sizes: primary button 52dp, secondary 48dp, call control 56dp, touch target ≥ 48dp (Settings icon is 44dp today, so give it 48dp).
- `colors.xml` semantic colors (replace raw ones like `green #44FF44`):

| Token | Value |
|---|---|
| canvas | `#FBFBFA` |
| text_primary | `#18181B` |
| text_secondary | `#6B6B75` (today's `#A1A1AA` is ~2.5:1, too low) |
| surface_soft | `#F2F2F4` |
| border | `#E7E7E9` |
| call_surface | `#171719` |
| positive | `#15803D` |
| danger | `#DC2626` |
| warning | `#B45309` |
| on_color | `#FFFFFF` |

- Text must reach 4.5:1 contrast (3:1 for large text). No white text on pale amber or green.
- Move the 73 hardcoded `#…` colors in the layout and drawables, and the 8 in Kotlin, to tokens.

**Text styles** (`TextAppearance.DirectVC.*`), all in `sp`, with no fixed heights that clip at large font sizes:

| Style | Size / weight |
|---|---|
| Display | 26sp / 600 |
| Title | 21sp / 600 |
| Body | 16sp / 400 |
| Status | 14sp / 500 |
| Caption | 13sp / 400 |
| Timer | 16sp / 500, tabular numbers |
| Code | 36sp / 600, tabular numbers |

**Button styles** (`Widget.DirectVC.*`): Primary, Secondary, Danger, Text, CallControl. Each needs a ripple or pressed, disabled and selected state (today's plain `<shape>` backgrounds give no press feedback). Use sentence case ("Start call", not "START CALL").

**Theme:** window background and system bars match the light canvas at launch (today they are black, which causes a black flash). The call screen keeps a dark surface with light system-bar icons.

**Strings:** move user-facing text from the layout (47 `android:text`) and renderers (about 36 `text = "…"`) into `strings.xml`.

## 4. Copy changes (wording only)

"Now" texts are approximate; match them by meaning in the layout and renderers.

| Now | New |
|---|---|
| User is Online | Ready to call |
| Waiting… (standby) | Waiting for the other person… |
| Calling User | Calling… |
| User is Calling | Incoming call |
| Missed Call / User tried to call you | Missed call / The other person tried to call |
| No Answer / User didn't answer | No answer / The call wasn't answered |
| Call Interrupted | Call disconnected (keep the Rejoin action) |
| Permission removed | Camera or microphone access was turned off |
| Connecting to Peer / Establishing P2P… | Connecting… |
| Authenticating with … signaling server | Connecting… |
| Exchanging verification codes | Preparing verification… |
| Waiting for Peer Confirmation | Waiting for the other phone… |
| Server unreachable | Can't connect right now |
| Server rejected pairing | This connection wasn't approved |
| Pairing save failed | Couldn't save the connection |
| Internal pairing error | Couldn't finish setup |
| Pairing record corrupted | Connection needs to be set up again |
| Codes didn't match | Codes don't match / For your security, pairing was cancelled |
| Pairing window closed | Setup session ended |
| Generic "Message" placeholder | Real text, or hide the view |

Keep the server address, approval command and verification code exactly as they are, since they're needed. No terms "User", "Peer" or "Client" on screen. Use "the other person" and "this phone"/"the other phone". Supporting text only when it adds information.

## 5. Layout (Phase 2)

- **Resting/setup:** one centred column of identity → heading → description → actions, with consistent gaps (identity→heading 24–32dp, heading→description 8–12dp, description→actions 24–40dp). The layout must stay balanced when text wraps to 3 lines. Content max width is 360dp.
- One clear primary action per screen; secondary actions are quieter. Pairing compare: "Codes match" (primary) and "Codes don't match" (clearly visible secondary).
- Approval command shown in a copyable code box, using the existing copy action if there is one.
- Handle system insets and cutouts; the keyboard must not cover the address-entry button.

## 6. Call screen (Phase 3)

- **Top status container** replaces the absolutely-positioned indicators (mic-off at 52dp, sharing at 56dp, reconnecting at 88dp, restrictions at 128dp, which overlap today). It holds the timer, then the single most important status, then small media indicators. Priority: reconnecting → restriction → screen sharing → mic/camera off. Overlap must be impossible by construction. Add a subtle scrim over video for readability.
- **Bottom dock:** equal 56dp circular controls with 8dp gaps; End call in red. Off states (mic/camera) use the slashed icon and a distinct background; don't just remove the background. On narrow screens, shrink the visual size but keep the 48dp touch target.
- Camera-off placeholder: the identity symbol on the dark surface.
- Remove any `P2P · 1080p`-style labels.
- PiP: video plus at most one status. No dock, no long labels. Check at about 240×135dp.

## 7. Motion (Phase 5, light)

- **Screen changes:** in `ScreenRenderer.render()`, call `TransitionManager.beginDelayedTransition(root, transition)` before applying the new state. The transition is `Fade` + `ChangeBounds`, 180–250ms, built-in Android, about 10 lines total. Android then animates whatever the render changed: crossfading text, buttons fading in and out, banners appearing. Persistent views (avatar, dots, settings) stay still because they are the same views.
  - Exclude the video surfaces (`SurfaceViewRenderer`s) and their containers from the transition.
  - Skip the transition in PiP, on the first render, and when the system animator scale is 0.
  - Rendering still applies the state immediately; only the visuals ease in. Never delay or queue state for an animation.
  - Light → dark call screen: a plain crossfade, no custom morph.
  - Smoothness can only be confirmed on a phone (the gallery shows final frames). Note this in the report.
- Animate only alpha, translation and scale, using `ViewPropertyAnimator` or the existing helpers.
- Durations: press 100ms, text/status change 180ms, control change 220ms, sheet 300ms, entering a call 350ms. No bounce.
- When state changes, update in place; don't flash a full-screen swap when only text or buttons change.
- Every animation must be cancellable. A newer state cancels the running animation, and no animation end callback may set UI. Animations never delay call logic.
- When the system animator scale is 0, skip animations.

## 8. Done when

- Gallery: every screen uses tokens, text styles and button styles; no `U`, no "Message", no technical terms, no overlapping statuses, nothing clipped at `fontScale=1.3` or on a small phone (`w360dp-h640dp`). Add one gallery run for each.
- All unit tests pass; lint shows 0 errors and no new warnings.
- The report lists any proposed behaviour changes, with none implemented.

## Not now (behaviour changes, need separate approval)

- Keep the call going when a permission is removed (today it ends).
- Ask for permissions on first need instead of at startup.
- `keepScreenOn` only during calls (today it's always on).
- Server pushing pairing approval instead of manual "Check approval".
- Different ended-screen actions per end reason.
- Dark mode.
