# DirectVC UI Comprehensive Defect Catalog & Remediation Plan (`ui-fix.md`)

> **Ground Truth Document**: [`directvc_mockup.html`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html)  
> **State Invariant Matrix**: [`component_state_matrix.md`](https://github.com/stark0908/directvc/blob/main/component_state_matrix.md)  
> **Target Android Codebase**: `app/src/main/res/layout/activity_main.xml`, `app/src/main/java/com/directvc/MainActivity.kt`

---

## 1. Executive Summary & Root Cause Analysis

A thorough code audit of the Android client UI against the interactive prototype ([`directvc_mockup.html`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html)) reveals that the current Android implementation diverged significantly from the approved design.

### Primary Root Causes
1. **Regressive Layout Aggregation**: Instead of preserving the clean, avatar-centered, unboxed cards designed in the prototype, the Android layout forced Screens 1, 2, 3, 4, 5, 7, and 8 into a single generic `waiting_layout` linear container with generic Android SDK alert icons (`ic_dialog_alert`, `ic_menu_call`).
2. **In-Call Trapping & Lifecycle Occlusion**: Settings ([`btn_server_settings`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L137)) was set to `View.GONE` during calls, and the local video preview (`local_video_view`) was anchored at the exact same coordinates (`top|end`, `marginTop="32dp"`), rendering in-call audio routing and the Developer Diagnostics HUD completely inaccessible during calls.
3. **User Directive Divergence**: In the prototype refinement stage, it was explicitly decided to **remove the audio routing button from the bottom dock** (keeping exactly 5 floating buttons) and place audio device selection inside the Settings sheet. In the Android layout, `btn_audio_route` was placed directly in the bottom dock, swelling it to 6 buttons and encasing it in a dark pill container.
4. **Omission of Dynamic In-Call States**: The 1-circle network drop rotating spinner (`#networkDropOverlay`), the in-call duration timer (`#callMetaOverlay`), and the 5-second controls auto-hide were completely omitted in Android.

---

## 2. Exhaustive Defect Catalog (16 Specific Bugs)

---

### Bug 1: Settings Gear Icon Hidden During Active Call
- **Severity**: **Critical Functional Blocker**
- **Affected File**: [`MainActivity.kt#L768`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L768)
- **Current Defective Code**:
  ```kotlin
  is UiState.InCall -> {
      waitingLayout.visibility = View.GONE
      btnServerSettings.visibility = View.GONE // <-- BUG: Hides settings during call
  ```
- **Prototype Truth**: In [`directvc_mockup.html#L1404-L1410`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1404-L1410), `#btnOpenSettings` is a global persistent header action that remains visible and interactive in active calls (`#screen-incall`).
- **Defect Impact**: The user cannot open Settings while in an active call. This blocks manual audio output selection (Speaker / Earpiece / Bluetooth) and locks the user out of the Developer Diagnostics overlay.
- **Fix Required**: Remove `btnServerSettings.visibility = View.GONE` from `UiState.InCall`. Keep it `View.VISIBLE` across InCall, Standby, Connecting, and Setup.

---

### Bug 2: Settings Dialog Missing Audio Output Route Selector & Context Awareness
- **Severity**: **Critical Usability Bug**
- **Affected File**: [`MainActivity.kt#L998-L1076`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L998-L1076) (`showServerSettingsDialog()`)
- **Current Defective Code**:
  ```kotlin
  // Dialog always renders Server WebSocket URL EditText and Reset & Pair button:
  val input = EditText(this).apply {
      setText(storage.getServerUrl())
      // ...
  }
  layout.addView(input)
  builder.setPositiveButton("Save") { _, _ -> ... }
  ```
- **Prototype Truth**: In [`directvc_mockup.html#L1675-L1726`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1675-L1726), Settings is context-aware:
  - **In-Call Mode** ([`#settingsInCallSection`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1676)): Shows Peer Status ("In Call with User - Direct P2P Encrypted"), an **Audio Output Route** segmented button group (Speaker / Earpiece / Bluetooth), and the Developer Diagnostics button. Server address and reset pairing are explicitly locked/hidden.
  - **Standby Mode** ([`#settingsStandbySection`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1703)): Shows Peer Status, Server URL input + Save & Reconnect, Reset Pairing, and Developer Diagnostics.
- **Defect Impact**: In-call users have zero manual control over audio routing in settings. Furthermore, if a user opens settings in call and taps "Save", signaling disconnects and terminates the call.
- **Fix Required**: Rewrite `showServerSettingsDialog()` into two distinct modes based on whether `currentUiState is UiState.InCall`.

---

### Bug 3: In-Call Bottom Controls Dock Has 6 Buttons Instead of Approved 5
- **Severity**: **Layout & UX Specification Violation**
- **Affected Files**: [`activity_main.xml#L441-L450`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L441-L450), [`MainActivity.kt#L289`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L289), [`MainActivity.kt#L802-L808`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L802-L808)
- **Current Defective Code**:
  ```xml
  <!-- activity_main.xml lines 441-450 -->
  <ImageButton
      android:id="@+id/btn_audio_route"
      android:layout_width="44dp"
      android:layout_height="44dp"
      android:layout_marginStart="8dp"
      android:background="@drawable/bg_call_button"
      android:contentDescription="Audio Output Route"
      android:src="@android:drawable/ic_lock_silent_mode_off" />
  ```
- **Prototype Truth**: [`#incallDockContainer`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1610-L1639) strictly contains **exactly 5 buttons**:
  1. `btn_mute` (Microphone Toggle)
  2. `btn_camera_toggle` (Camera Toggle)
  3. `btn_screen_share` (Screen Share Toggle)
  4. `btn_switch_camera` (Camera Flip)
  5. `btn_end_call` (End Call)
- **Defect Impact**: 6 buttons on standard 360dp-width mobile screens crowd the dock and make thumb targets too narrow (touch target hazard). Violates the design agreement that audio output routing lives in Settings.
- **Fix Required**: Remove `btn_audio_route` from `activity_main.xml` and `MainActivity.kt`.

---

### Bug 4: In-Call Bottom Controls Dock Encased in Dark Pill Container
- **Severity**: **Aesthetic & Structural Mismatch**
- **Affected Files**: [`activity_main.xml#L420-L430`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L420-L430), [`bg_controls_dock.xml`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/drawable/bg_controls_dock.xml)
- **Current Defective Code**:
  ```xml
  <LinearLayout
      android:id="@+id/controls_layout"
      android:layout_width="wrap_content"
      android:layout_height="wrap_content"
      android:layout_gravity="bottom|center_horizontal"
      android:layout_marginBottom="36dp"
      android:background="@drawable/bg_controls_dock" ...> <!-- Bounding pill background -->
  ```
- **Prototype Truth**: Marked in prototype comments as:
  `/* 5 FLOATING BOTTOM BUTTONS (NO PILL / NO DOCK CONTAINER) */` ([`directvc_mockup.html#L799-L830`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L799-L830)).
  Individual buttons are standalone circular frosted blur buttons (`.dock-action-btn`, 50×50dp) with light background (`rgba(255, 255, 255, 0.88)`), dark icons, and individual drop shadows, floating directly over the video stream.
- **Fix Required**: Remove `android:background="@drawable/bg_controls_dock"` from `controls_layout`. Style each button as an independent 50dp circular floating button.

---

### Bug 5: Local Video View (PiP) and Settings Gear Icon Occlusion
- **Severity**: **Touch Collision & Occlusion Hazard**
- **Affected File**: [`activity_main.xml#L56-L64`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L56-L64) vs [`activity_main.xml#L136-L147`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L136-L147)
- **Current Defective Code**:
  ```xml
  <!-- Local Video Preview -->
  <org.webrtc.SurfaceViewRenderer
      android:id="@+id/local_video_view"
      android:layout_gravity="top|end"
      android:layout_marginTop="32dp"
      android:layout_marginEnd="16dp" ... />

  <!-- Settings Gear Icon -->
  <ImageButton
      android:id="@+id/btn_server_settings"
      android:layout_gravity="top|end"
      android:layout_marginTop="20dp"
      android:layout_marginEnd="16dp" ... />
  ```
- **Prototype Truth**: In [`directvc_mockup.html#L2653`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L2653), the local preview thumbnail top margin is dynamically set to `96px` whenever header overlays are visible, keeping it safely below `#appTopHeader` (`#btnOpenSettings`).
- **Defect Impact**: In Android, `local_video_view` renders directly on top of `btn_server_settings`, stealing touch events and hiding the settings gear.
- **Fix Required**: Move `local_video_view` top margin to `84dp` (or anchor below the header) so that `btn_server_settings` remains unobstructed at `top|end`, `marginTop="20dp"`.

---

### Bug 6: Missing Central Rotating Circle Spinner on Network Drop
- **Severity**: **UX Edge Case Failure**
- **Affected Files**: [`activity_main.xml#L117-L133`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L117-L133), [`MainActivity.kt#L796`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L796)
- **Current Defective Code**: Only a text banner (`tv_reconnecting_banner`) is toggled at the top.
- **Prototype Truth**: [`#networkDropOverlay`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1588-L1590) displays a centered rotating single circle spinner (`.single-circle-spinner light`) with `z-index: 26` overlaying both live and paused video feeds.
- **Defect Impact**: When remote video is paused (screen locked or in pocket) and peer P2P connectivity drops, the screen remains completely static with zero animation, leading the user to believe the entire phone or OS frozen.
- **Fix Required**: Add a centered `ProgressBar` (circular indeterminate) overlay in `activity_main.xml` and toggle it when `state.isReconnecting` is true.

---

### Bug 7: Remote Video Paused Screen Cluttered with Icons & Text
- **Severity**: **Design Polish & Minimalism Violation**
- **Affected Files**: [`activity_main.xml#L17-L53`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L17-L53), [`MainActivity.kt#L785-L795`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L785-L795)
- **Current Defective Code**: Full-screen dark layout with `@android:drawable/ic_lock_power_off`, bold title "Peer's Video Paused", and subtext "Audio continuing. Screen locked or phone in pocket."
- **Prototype Truth**: [`#remotePausedAvatarView`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1593-L1595) displays a pure, clean circular avatar with the peer initial (`.paused-pure-avatar`, e.g. "U") with zero text clutter and zero alert icons.
- **Fix Required**: Replace the multi-line text and power-off icon layout with the clean circular peer initial avatar view.

---

### Bug 8: Missing In-Call Duration Timer
- **Severity**: **Missing Feature**
- **Affected Files**: [`activity_main.xml`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml), [`MainActivity.kt`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt)
- **Current Defective Code**: No timer view or runnable exists in Android code.
- **Prototype Truth**: [`#callMetaOverlay`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1598) with [`#callDurationTimer`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1599) displays a centered top counter (`00:42`).
- **Defect Impact**: In an active call, the user has no visibility into how long the call has lasted.
- **Fix Required**: Add `tv_call_timer` in `activity_main.xml` and a 1-second ticker in `MainActivity.kt` that increments during `UiState.InCall`.

---

### Bug 9: Missing In-Call Auto-Hide & Screen-Tap Toggle
- **Severity**: **Missing Core Interaction**
- **Affected File**: [`MainActivity.kt`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt)
- **Current Defective Code**: Controls remain statically visible on screen 100% of the time.
- **Prototype Truth**: In [`directvc_mockup.html#L2200-L2220`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L2200-L2220), tapping the active video feed toggles controls visibility (`controls_layout`, top header, timer), and controls automatically fade out after 5 seconds of inactivity.
- **Fix Required**: Add a tap listener to the root/remote video view and a 5-second `Handler.postDelayed` auto-hide runnable.

---

### Bug 10: Missing Large Peer Initial Avatar on Standby, Connecting, and Calling Screens
- **Severity**: **Visual Identity & Aesthetic Defect**
- **Affected Files**: [`activity_main.xml#L150-L373`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L150-L373), [`MainActivity.kt#L450-L750`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L450-L750)
- **Current Defective Code**:
  ```xml
  <ImageView
      android:id="@+id/iv_status_icon"
      android:layout_width="48dp"
      android:layout_height="48dp" ... />
  ```
- **Prototype Truth**: The visual anchor of the app across Standby, Connecting, Outgoing Call, and Incoming Call is an 88dp circular **Peer Avatar** ([`.peer-avatar-container`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1524)) with the peer initial ("U") and an ambient presence ring ([`.peer-presence-ring`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1526)):
  - Connecting: Amber spinning / pulsing ring.
  - Standby (Online): Green presence ring.
  - Standby (Offline): Muted subtle ring.
  - Incoming Call: Pulsing green ring wave.
- **Defect Impact**: Current Android UI looks like an unstyled administrative utility rather than a modern consumer communication app.
- **Fix Required**: Add circular avatar layout with initial text and presence ring in `activity_main.xml`.

---

### Bug 11: Incoming & Outgoing Call Actions Styled as Rectangular Text Buttons
- **Severity**: **Ergonomic & UX Inconsistency**
- **Affected Files**: [`activity_main.xml#L365-L398`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L365-L398)
- **Current Defective Code**:
  - Outgoing: Center rectangular text button `btn_cancel_outgoing_call` ("Cancel Call").
  - Incoming: Horizontal row of rectangular text buttons `btn_decline_call` ("Decline") and `btn_accept_call` ("Accept").
- **Prototype Truth**:
  - Outgoing Call ([`directvc_mockup.html#L1551`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1551)): Bottom floating circular red end-call icon button (`#btnCancelOutgoingCall`).
  - Incoming Call ([`directvc_mockup.html#L1568-L1574`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1568-L1574)): Bottom floating circular icon buttons: red decline (`#btnDeclineIncoming`) and green accept (`#btnAcceptIncoming`), 36dp apart.
- **Fix Required**: Convert call invitation buttons to bottom circular floating icon buttons.

---

### Bug 12: Deprecated 3-Step Pairing Stepper Still Present
- **Severity**: **Design Cruft & Complexity**
- **Affected Files**: [`activity_main.xml#L160-L205`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L160-L205), [`MainActivity.kt#L436-L443`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L436-L443)
- **Current Defective Code**: `pairing_stepper` with `step_1`, `step_2`, `step_3` ("1. Connect → 2. Compare → 3. Approve").
- **Prototype Truth**: Screen 2 explicitly specifies:
  `<!-- SCREEN 2: Pairing Flow (Zero Step Counters) -->` ([`directvc_mockup.html#L1431`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1431)).
  The stepper was completely eliminated in favor of clean single-purpose sub-states (`substate-2a`, `substate-2b`, etc.).
- **Fix Required**: Remove `pairing_stepper` from `activity_main.xml` and `MainActivity.kt`.

---

### Bug 13: Pairing Approval Screen Lacks 1-Tap Copy Button
- **Severity**: **Usability Friction**
- **Affected File**: [`activity_main.xml#L280-L324`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L280-L324)
- **Current Defective Code**: `tv_awaiting_approval` is a single static text block: `"Awaiting Server Confirmation…\n\nRun on VM: directvc approve ${state.code}"`.
- **Prototype Truth**: Sub-state 2D ([`directvc_mockup.html#L1480-L1483`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1480-L1483)) provides a monospace terminal block displaying `approve 48291048` with a dedicated 1-tap `#btnCopyCommand` ("Copy") button.
- **Defect Impact**: The user has to manually re-type an 8-digit code on their VM SSH session instead of tapping "Copy" and pasting.
- **Fix Required**: Add copy button and terminal card to pairing approval view.

---

### Bug 14: Top Status Dots Enclosed in Glass Dock
- **Severity**: **Visual Inconsistency**
- **Affected File**: [`activity_main.xml#L68-L97`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L68-L97)
- **Current Defective Code**: `ll_status_indicators` has `android:background="@drawable/bg_glass_dock"` with elevation and padding.
- **Prototype Truth**: [`#statusDotsContainer`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1399-L1402) is marked:
  `<!-- Top-Left: Two Pure Simple Dots -->`
  Bare 8dp dots directly on the canvas without any enclosing pill or glass dock background.
- **Fix Required**: Remove `@drawable/bg_glass_dock` background from `ll_status_indicators`.

---

### Bug 15: Call Ended Screen Missing Duration Summary Badge
- **Severity**: **Missing Telemetry Feedback**
- **Affected Files**: [`activity_main.xml#L150-L373`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L150-L373), [`MainActivity.kt#L816-L839`](https://github.com/stark0908/directvc/blob/main/app/src/main/java/com/directvc/MainActivity.kt#L816-L839)
- **Current Defective Code**: Reuses generic `waiting_layout` showing "Call Ended" and "Peer ended the call".
- **Prototype Truth**: Screen 7 ([`directvc_mockup.html#L1643-L1659`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html#L1643-L1659)) features a dedicated card with a call summary badge (`Duration: 14m 22s • User`) and a primary full-width "Return to Standby" button.
- **Fix Required**: Add summary badge view and pass elapsed call duration to `UiState.CallEnded`.

---

### Bug 16: Canvas Theme Inconsistency (Harsh OLED Black vs Refined Canvas)
- **Severity**: **Design System Non-Compliance**
- **Affected Files**: [`activity_main.xml#L6`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/layout/activity_main.xml#L6), [`colors.xml#L10-L24`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/values/colors.xml#L10-L24)
- **Current Defective Code**: Root layout is hardcoded to `android:background="@color/black"` with all standby/setup text hardcoded as white or `#AAAAAA`.
- **Prototype Truth**:
  - Setup, Pairing, Standby, and Settings are styled on the warm minimalist cream canvas (`--bg-canvas: #FBFBFA` with `--text-primary: #18181B`).
  - Active call (`#screen-incall`) transitions smoothly to dark full-bleed (`#1C1917`).
  - All corresponding design tokens are already defined in [`colors.xml`](https://github.com/stark0908/directvc/blob/main/app/src/main/res/values/colors.xml#L10-L24) but are unused in the layout.
- **Fix Required**: Wire root canvas background dynamically: `@color/bg_canvas` during setup/standby, switching to `@color/black` during active call.

---

## 3. Screen-by-Screen Remediation Blueprint

| Screen / Component | Prototype Element | Android Current State | Required Fix Action |
|---|---|---|---|
| **Header** | Bare dots + Settings gear | Glass dock around dots; settings hidden during call | Remove glass dock; keep settings gear visible during `InCall` |
| **Screen 1: Permissions** | Unboxed, zero alert icons, "Continue" | Boxed inside `waiting_layout` with alert icon | Unboxed clean layout, title + desc + Continue button |
| **Screen 2: Pairing** | Zero steppers, terminal box with Copy | 3-step numbered stepper, raw text view | Remove stepper; add terminal box with 1-tap Copy button |
| **Screen 3: Connecting** | Large avatar with amber presence ring | Small generic progress bar | Circular peer initial avatar with animated amber ring |
| **Screen 4: Standby** | Large avatar with green/gray presence ring + Start Call button | Generic phone icon | Circular peer initial avatar with presence ring |
| **Screen 5A: Outgoing** | Large avatar + floating red cancel circle at bottom | Rectangular text button in center | Bottom circular floating red cancel button |
| **Screen 5B: Incoming** | Large avatar with pulsing green wave + bottom circles | Rectangular text buttons in center | Bottom circular floating Decline (red) & Accept (green) buttons |
| **Screen 6: Active Call** | Full bleed video, 5 floating circular buttons, central spinner on drop, timer | 6 buttons in dark pill dock, no drop spinner, no timer | 5 floating circular buttons, centered drop spinner, call duration timer |
| **Screen 7: Call Ended** | Summary card with duration badge | Generic waiting layout | Summary card with `Duration: XXm YYs • User` |
| **Screen 8: Settings** | Context-aware: Audio routing in-call; Server URL in standby | Single dialog showing server URL always | Context-aware dialog based on `InCall` vs `Standby` |
| **PiP Preview** | Top-right below header (`marginTop="84dp"`) | Top-right directly overlapping settings gear | Increase `marginTop` to `84dp` to eliminate collision |

---

## 4. Next Steps for Implementation

Once approved, implementation proceeds in three coordinated steps:
1. **Layout & Resource Refactoring** (`activity_main.xml`, drawables):
   - Replace 6-button dock with 5 floating circular buttons.
   - Add call duration timer, network drop spinner, peer initial avatar with presence ring, and copyable terminal card.
   - Adjust `local_video_view` margin to `84dp` to eliminate settings collision.
2. **Activity & State Logic** (`MainActivity.kt`, `UiState.kt`):
   - Keep settings gear visible during `InCall`.
   - Implement context-aware `showServerSettingsDialog()` (audio route segmented picker in-call, server address in standby).
   - Implement 1-second call duration timer ticker and 5-second in-call auto-hide.
   - Bind 1-tap copy for VM approval command.
3. **Verification**:
   - Verify layout rendering across all 8 states against [`directvc_mockup.html`](https://github.com/stark0908/directvc/blob/main/directvc_mockup.html).
