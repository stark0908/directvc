# DirectVC State-Driven UI Architecture & Diagnostics Implementation Specification

This document is the **definitive engineering specification** for refactoring the DirectVC Android client UI into a **100% pure, state-driven architecture** and implementing the **Developer Diagnostics & Live Statistics Dashboard**. 

Every single visual element, button visibility, status text, click listener, and diagnostic telemetry measurement is strictly specified for turnkey execution.

---

## 1. System UI Principles & Invariants

1. **Zero Dead-Ends:** The user is never left without an explicit explanation of what the app is doing and a clear action to proceed, retry, or reset.
2. **Deterministic UI Rendering:** No asynchronous callback, network thread, or WebSocket listener may directly mutate `view.visibility` or `view.text`. Every event maps to a `UiState` transition, and a single `render(state)` function updates the screen.
3. **Un-blockable In-Call Controls:** During network drops (`UiState.InCall(isReconnecting = true)`), bottom in-call controls (especially **End Call**) remain **100% interactive**. The user is never locked out by recovery logic.
4. **Transparent Remote State:** When the remote peer locks their screen or puts the phone in their pocket, DirectVC intentionally stops their camera while streaming microphone audio. The local screen must display an informative overlay (*"User's video paused (phone locked or in pocket)"*) so the user knows the call is healthy.
5. **No Pairing Catch-22:** If a device is already paired, the Settings Gear dialog ⚙️ always provides a biometric/PIN-secured **"Reset & Pair Again"** button, preventing devices from ever being trapped in an un-resettable paired state.
6. **Ambient Reachability Dots (Top-Left):** Two micro-indicators provide constant, ambient feedback on server reachability (`● SVR`) and peer presence (`● PEER`). No polling—100% event-driven over the existing WebSocket.
7. **Non-Disruptive Diagnostics:** Developer diagnostics operates strictly as an in-activity overlay (`diagnostics_container`). Opening, closing, or sharing diagnostics never triggers Activity lifecycle pauses, never stops camera capture, and never interrupts the active WebRTC media session.
8. **Explicit Mutual Call Consent:** No invasive camera auto-connect. When both users are online, the app remains in a calm Standby state displaying `[ Start Call ]`. Camera and microphone hardware are **never** opened until one party initiates and the other party explicitly taps `[ Accept ]`.
9. **Call-Scoped Proximity & Audio Control:** Proximity ear-detection and screen-off wake locks are active **only** during `UiState.InCall`. They are 100% disabled outside calls (Standby, Settings, Setup) to prevent accidental screen blackouts. In-call audio supports both automatic ear-detection (Speaker ↔ Earpiece) and manual switching between Loudspeaker 🔊, Earpiece 📱, and Bluetooth 🎧.
10. **Deterministic Edge-Case & Navigation Hierarchy:** 
    * **45s Ring Timeout:** Unanswered call invitations auto-cancel after 45 seconds to prevent ghost calls.
    * **Glare-Free Call Initiation:** If both users tap *"Start Call"* at the exact same millisecond, mutual intent is recognized and the call auto-accepts immediately with zero collision.
    * **Disconnect Protection:** If a peer goes offline (`onPeerLeft`) while you are calling them, the call auto-cancels cleanly.
    * **Cellular GSM Call Hold Transparency:** When a SIM phone call interrupts, the remote overlay displays *"Call on Hold (cellular phone call in progress)"*.
    * **7-Level Back Navigation:** System Back gesture prioritizes closing overlays (Diagnostics, Settings) $\rightarrow$ entering PiP $\rightarrow$ cancelling invites $\rightarrow$ minimizing to home. Never kills an active call.

---

## 2. Exhaustive 18-State Architecture (`UiState`)

Add this sealed hierarchy to `com.directvc.ui` (or within `MainActivity.kt`):

```kotlin
sealed class UiState {

    // ==========================================
    // 1. Android OS Permission Gate
    // ==========================================
    data class PermissionRequired(
        val deniedPermissions: List<String>,
        val isPermanentlyDenied: Boolean = false
    ) : UiState()

    // ==========================================
    // 2. One-Time Cryptographic Pairing Setup
    // ==========================================
    sealed class Pairing : UiState() {
        object EnterAddress : Pairing()
        object Connecting : Pairing()
        data class CompareCode(val code: String) : Pairing()
        data class AwaitingApproval(val code: String) : Pairing()
        data class Failed(val reason: String) : Pairing()
    }

    // ==========================================
    // 3. Signaling Server Connection Gate
    // ==========================================
    data class ConnectingToServer(
        val retryCount: Int,
        val serverUrl: String
    ) : UiState()

    // ==========================================
    // 4. Standby & Rendezvous (Paired & Ready)
    // ==========================================
    data class Standby(
        val peerLabel: String = "Waiting for peer…",
        val substatus: String = "DirectVC will notify when peer opens the app.",
        val isPeerOnline: Boolean = false,
        val onStartCall: () -> Unit = {}
    ) : UiState()

    // ==========================================
    // 4B. Explicit Call Invitations (In-App)
    // ==========================================
    data class OutgoingCall(
        val peerName: String = "User",
        val onCancel: () -> Unit
    ) : UiState()

    data class IncomingCall(
        val peerName: String = "User",
        val onAccept: () -> Unit,
        val onDecline: () -> Unit
    ) : UiState()

    // ==========================================
    // 5. Transitional P2P Handshake
    // ==========================================
    data class Connecting(
        val stepMessage: String = "Establishing direct peer-to-peer path…"
    ) : UiState()

    // ==========================================
    // 6. In-Call Media Session
    // ==========================================
    enum class AudioDevice { SPEAKER, EARPIECE, BLUETOOTH }

    data class InCall(
        val isVideo: Boolean = true,
        val isReconnecting: Boolean = false,
        val isMicMuted: Boolean = false,
        val isCameraOff: Boolean = false,
        val isScreenSharing: Boolean = false,
        val isRemoteVideoPaused: Boolean = false, // True when peer locks screen/pocket mode
        val isRemoteOnHold: Boolean = false,      // True when peer has cellular phone call / audio focus lost
        val isInPictureInPicture: Boolean = false,  // True when minimized into Android PiP
        val audioDevice: AudioDevice = AudioDevice.SPEAKER,
        val isBluetoothAvailable: Boolean = false
    ) : UiState()

    // ==========================================
    // 7. Clean Call Termination (Non-Error)
    // ==========================================
    data class CallEnded(
        val title: String = "Call Ended",
        val substatus: String = "Peer ended the call",
        val onRejoin: () -> Unit
    ) : UiState()

    // ==========================================
    // 8. Fatal / Unrecoverable Error
    // ==========================================
    data class Error(
        val title: String,
        val message: String,
        val actionText: String,
        val onAction: () -> Unit
    ) : UiState()
}
```

---

## 3. Layout Blueprint (`activity_main.xml`)

Replace `app/src/main/res/layout/activity_main.xml` with this complete, responsive layout:

```xml
<?xml version="1.0" encoding="utf-8"?>
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/root_layout"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@color/black"
    android:keepScreenOn="true">

    <!-- 1. Fullscreen Remote Video Surface -->
    <org.webrtc.SurfaceViewRenderer
        android:id="@+id/remote_video_view"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:visibility="gone" />

    <!-- 2. Remote Video Paused Placeholder Overlay (Pocket/Screen-Off Mode) -->
    <LinearLayout
        android:id="@+id/remote_video_paused_overlay"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:background="#DD000000"
        android:gravity="center"
        android:orientation="vertical"
        android:padding="32dp"
        android:visibility="gone">

        <ImageView
            android:layout_width="64dp"
            android:layout_height="64dp"
            android:contentDescription="Video Paused"
            android:src="@android:drawable/ic_lock_power_off"
            android:tint="#AAAAAA" />

        <TextView
            android:id="@+id/tv_remote_paused_title"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="16dp"
            android:text="Peer's Video Paused"
            android:textColor="@color/white"
            android:textSize="18sp"
            android:textStyle="bold" />

        <TextView
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="8dp"
            android:gravity="center"
            android:text="Audio continuing. Screen locked or phone in pocket."
            android:textColor="#AAAAAA"
            android:textSize="14sp" />
    </LinearLayout>

    <!-- 3. Local Video Preview Surface (Top-Right PiP) -->
    <org.webrtc.SurfaceViewRenderer
        android:id="@+id/local_video_view"
        android:layout_width="120dp"
        android:layout_height="180dp"
        android:layout_gravity="top|end"
        android:layout_marginTop="32dp"
        android:layout_marginEnd="16dp"
        android:elevation="4dp"
        android:visibility="gone" />

    <!-- 4. Top-Left Ambient Reachability Dots (SVR & PEER) -->
    <LinearLayout
        android:id="@+id/ll_status_indicators"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="top|start"
        android:layout_marginTop="28dp"
        android:layout_marginStart="20dp"
        android:background="@drawable/bg_glass_dock"
        android:elevation="6dp"
        android:gravity="center_vertical"
        android:orientation="horizontal"
        android:paddingStart="12dp"
        android:paddingTop="6dp"
        android:paddingEnd="12dp"
        android:paddingBottom="6dp">

        <!-- Dot 1: Server Reachability -->
        <View
            android:id="@+id/view_dot_server"
            android:layout_width="8dp"
            android:layout_height="8dp"
            android:background="@drawable/bg_dot_red" />

        <TextView
            android:id="@+id/tv_lbl_server"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginStart="6dp"
            android:text="SVR"
            android:textColor="#BBBBBB"
            android:textSize="10sp"
            android:textStyle="bold" />

        <!-- Separator -->
        <View
            android:layout_width="1dp"
            android:layout_height="10dp"
            android:layout_marginStart="10dp"
            android:layout_marginEnd="10dp"
            android:background="#33FFFFFF" />

        <!-- Dot 2: Peer Online Presence -->
        <View
            android:id="@+id/view_dot_peer"
            android:layout_width="8dp"
            android:layout_height="8dp"
            android:background="@drawable/bg_dot_red" />

        <TextView
            android:id="@+id/tv_lbl_peer"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginStart="6dp"
            android:text="PEER"
            android:textColor="#BBBBBB"
            android:textSize="10sp"
            android:textStyle="bold" />
    </LinearLayout>

    <!-- 5. Screen Sharing Active Indicator -->
    <TextView
        android:id="@+id/tv_screen_share_indicator"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="top|center_horizontal"
        android:layout_marginTop="28dp"
        android:background="#99000000"
        android:paddingStart="12dp"
        android:paddingTop="6dp"
        android:paddingEnd="12dp"
        android:paddingBottom="6dp"
        android:text="Sharing Screen"
        android:textColor="@color/white"
        android:textSize="13sp"
        android:visibility="gone" />

    <!-- 6. Floating In-Call Reconnecting Pill Banner (Controls remain 100% interactive!) -->
    <TextView
        android:id="@+id/tv_reconnecting_banner"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="top|center_horizontal"
        android:layout_marginTop="28dp"
        android:background="@drawable/bg_warning_pill"
        android:elevation="6dp"
        android:paddingStart="16dp"
        android:paddingTop="8dp"
        android:paddingEnd="16dp"
        android:paddingBottom="8dp"
        android:text="⚠ Reconnecting… (Checking cellular/Wi-Fi)"
        android:textColor="@color/white"
        android:textSize="13sp"
        android:textStyle="bold"
        android:visibility="gone" />

    <!-- 7. Settings Gear Icon (Accessible on Standby, Connecting, and Errors) -->
    <ImageButton
        android:id="@+id/btn_server_settings"
        android:layout_width="48dp"
        android:layout_height="48dp"
        android:layout_gravity="top|end"
        android:layout_marginTop="20dp"
        android:layout_marginEnd="16dp"
        android:background="?attr/selectableItemBackgroundBorderless"
        android:contentDescription="Server Settings"
        android:src="@android:drawable/ic_menu_preferences"
        android:tint="@color/text_secondary"
        android:visibility="gone" />

    <!-- 8. Central Card Layout (Setup, Standby, Connecting, and Error screens) -->
    <LinearLayout
        android:id="@+id/waiting_layout"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:layout_gravity="center"
        android:layout_marginStart="32dp"
        android:layout_marginEnd="32dp"
        android:gravity="center"
        android:orientation="vertical">

        <!-- 3-Step Pairing Progress Tracker -->
        <LinearLayout
            android:id="@+id/pairing_stepper"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginBottom="24dp"
            android:gravity="center"
            android:orientation="horizontal"
            android:visibility="gone">

            <TextView
                android:id="@+id/step_1"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="1. Connect"
                android:textColor="@color/white"
                android:textSize="12sp"
                android:textStyle="bold" />

            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="8dp"
                android:layout_marginEnd="8dp"
                android:text="→"
                android:textColor="@color/text_secondary" />

            <TextView
                android:id="@+id/step_2"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="2. Compare"
                android:textColor="@color/text_secondary"
                android:textSize="12sp" />

            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="8dp"
                android:layout_marginEnd="8dp"
                android:text="→"
                android:textColor="@color/text_secondary" />

            <TextView
                android:id="@+id/step_3"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="3. Approve"
                android:textColor="@color/text_secondary"
                android:textSize="12sp" />
        </LinearLayout>

        <!-- Big Status Indicator / Avatar -->
        <ImageView
            android:id="@+id/iv_status_icon"
            android:layout_width="72dp"
            android:layout_height="72dp"
            android:contentDescription="Status Icon"
            android:src="@drawable/ic_status_wait" />

        <ProgressBar
            android:id="@+id/pb_connecting"
            style="?android:attr/progressBarStyle"
            android:layout_width="48dp"
            android:layout_height="48dp"
            android:visibility="gone" />

        <TextView
            android:id="@+id/tv_waiting_text"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="20dp"
            android:gravity="center"
            android:text="Waiting for peer…"
            android:textColor="@color/white"
            android:textSize="20sp"
            android:textStyle="bold" />

        <TextView
            android:id="@+id/tv_waiting_subtext"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="8dp"
            android:gravity="center"
            android:text="DirectVC will connect automatically once peer opens the app."
            android:textColor="@color/text_secondary"
            android:textSize="14sp" />

        <!-- Pairing Section Container -->
        <LinearLayout
            android:id="@+id/pairing_container"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="20dp"
            android:gravity="center"
            android:orientation="vertical"
            android:visibility="gone">

            <Button
                android:id="@+id/btn_start_pairing"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:background="@drawable/bg_primary_button"
                android:paddingStart="24dp"
                android:paddingEnd="24dp"
                android:text="Start Pairing" />

            <!-- Huge monospaced 8-digit verification code -->
            <TextView
                android:id="@+id/tv_pairing_code"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="16dp"
                android:letterSpacing="0.25"
                android:textColor="@color/white"
                android:textSize="32sp"
                android:textStyle="bold"
                android:typeface="monospace"
                android:visibility="gone" />

            <TextView
                android:id="@+id/tv_pairing_instructions"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="8dp"
                android:gravity="center"
                android:text="Compare this code with User by voice or in person."
                android:textColor="@color/text_secondary"
                android:textSize="13sp"
                android:visibility="gone" />

            <LinearLayout
                android:id="@+id/pairing_actions"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="16dp"
                android:orientation="horizontal"
                android:visibility="gone">

                <Button
                    android:id="@+id/btn_match_code"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:background="@drawable/bg_success_button"
                    android:text="Codes Match" />

                <Button
                    android:id="@+id/btn_reject_code"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginStart="16dp"
                    android:background="@drawable/bg_danger_button"
                    android:text="Mismatch" />
            </LinearLayout>

            <TextView
                android:id="@+id/tv_awaiting_approval"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="16dp"
                android:gravity="center"
                android:text="Waiting for approval on VM…\nRun: directvc approve <code>"
                android:textColor="@color/text_secondary"
                android:textSize="14sp"
                android:visibility="gone" />
        </LinearLayout>

        <!-- Dynamic Action Button (Retry / Grant Permissions / Open Settings) -->
        <Button
            android:id="@+id/btn_state_action"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="20dp"
            android:background="@drawable/bg_primary_button"
            android:paddingStart="24dp"
            android:paddingEnd="24dp"
            android:text="Retry"
            android:visibility="gone" />

        <!-- Standby Start Call Button (Active when Peer is Online) -->
        <Button
            android:id="@+id/btn_start_call"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="20dp"
            android:background="@drawable/bg_primary_button"
            android:paddingStart="32dp"
            android:paddingEnd="32dp"
            android:text="Start Call"
            android:visibility="gone" />

        <!-- Outgoing Call Cancel Button -->
        <Button
            android:id="@+id/btn_cancel_outgoing_call"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="20dp"
            android:background="@drawable/bg_danger_button"
            android:paddingStart="24dp"
            android:paddingEnd="24dp"
            android:text="Cancel Call"
            android:visibility="gone" />

        <!-- Incoming Call Actions (Accept / Decline) -->
        <LinearLayout
            android:id="@+id/incoming_call_actions"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="24dp"
            android:orientation="horizontal"
            android:visibility="gone">

            <Button
                android:id="@+id/btn_accept_call"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:background="@drawable/bg_success_button"
                android:paddingStart="28dp"
                android:paddingEnd="28dp"
                android:text="Accept" />

            <Button
                android:id="@+id/btn_decline_call"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="16dp"
                android:background="@drawable/bg_danger_button"
                android:paddingStart="28dp"
                android:paddingEnd="28dp"
                android:text="Decline" />
        </LinearLayout>
    </LinearLayout>

    <!-- 9. Translucent In-Call Controls Dock (Pinned to Bottom) -->
    <LinearLayout
        android:id="@+id/controls_layout"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="bottom|center_horizontal"
        android:layout_marginBottom="36dp"
        android:background="@drawable/bg_controls_dock"
        android:elevation="8dp"
        android:gravity="center"
        android:orientation="horizontal"
        android:paddingStart="20dp"
        android:paddingTop="12dp"
        android:paddingEnd="20dp"
        android:paddingBottom="12dp"
        android:visibility="gone">

        <ImageButton
            android:id="@+id/btn_mute"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:background="@drawable/bg_call_button"
            android:contentDescription="Mute Audio"
            android:src="@android:drawable/ic_lock_silent_mode_off"
            android:tint="@color/white" />

        <ImageButton
            android:id="@+id/btn_audio_route"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:layout_marginStart="16dp"
            android:background="@drawable/bg_call_button"
            android:contentDescription="Audio Output Route (Speaker/Earpiece/Bluetooth)"
            android:src="@android:drawable/ic_lock_silent_mode_off"
            android:tint="@color/white" />

        <ImageButton
            android:id="@+id/btn_camera_toggle"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:layout_marginStart="16dp"
            android:background="@drawable/bg_call_button"
            android:contentDescription="Toggle Video"
            android:src="@android:drawable/ic_menu_camera"
            android:tint="@color/white" />

        <ImageButton
            android:id="@+id/btn_screen_share"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:layout_marginStart="16dp"
            android:background="@drawable/bg_call_button"
            android:contentDescription="Share Screen"
            android:src="@android:drawable/ic_menu_share"
            android:tint="@color/white" />

        <ImageButton
            android:id="@+id/btn_switch_camera"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:layout_marginStart="16dp"
            android:background="@drawable/bg_call_button"
            android:contentDescription="Switch Camera"
            android:src="@android:drawable/ic_menu_rotate"
            android:tint="@color/white" />

        <ImageButton
            android:id="@+id/btn_end_call"
            android:layout_width="56dp"
            android:layout_height="56dp"
            android:layout_marginStart="16dp"
            android:background="@drawable/bg_end_call_button"
            android:contentDescription="End Call"
            android:src="@android:drawable/ic_menu_close_clear_cancel"
            android:tint="@color/white" />
    </LinearLayout>

    <!-- 10. Developer Diagnostics In-Activity Overlay (Zero Lifecycle Disruption) -->
    <FrameLayout
        android:id="@+id/diagnostics_container"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:background="#E60A0A0A"
        android:elevation="50dp"
        android:visibility="gone">

        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:orientation="vertical"
            android:padding="16dp">

            <!-- Diagnostics Header Bar -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:gravity="center_vertical"
                android:orientation="horizontal"
                android:paddingBottom="12dp">

                <TextView
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_weight="1"
                    android:text="Developer Diagnostics"
                    android:textColor="#00E676"
                    android:textSize="16sp"
                    android:textStyle="bold" />

                <Button
                    android:id="@+id/btn_diag_copy"
                    android:layout_width="wrap_content"
                    android:layout_height="36dp"
                    android:background="@drawable/bg_glass_dock"
                    android:text="Copy"
                    android:textColor="@color/white"
                    android:textSize="12sp" />

                <Button
                    android:id="@+id/btn_diag_share"
                    android:layout_width="wrap_content"
                    android:layout_height="36dp"
                    android:layout_marginStart="8dp"
                    android:background="@drawable/bg_glass_dock"
                    android:text="Share"
                    android:textColor="@color/white"
                    android:textSize="12sp" />

                <Button
                    android:id="@+id/btn_diag_close"
                    android:layout_width="wrap_content"
                    android:layout_height="36dp"
                    android:layout_marginStart="8dp"
                    android:background="@drawable/bg_danger_button"
                    android:text="Close"
                    android:textColor="@color/white"
                    android:textSize="12sp" />
            </LinearLayout>

            <!-- Scrollable Monospace Telemetry Body -->
            <ScrollView
                android:layout_width="match_parent"
                android:layout_height="match_parent"
                android:fadeScrollbars="false"
                android:fillViewport="true">

                <TextView
                    android:id="@+id/tv_diag_text"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:lineSpacingExtra="3dp"
                    android:text="Awaiting first statistics sample…"
                    android:textColor="#E0E0E0"
                    android:textSize="11sp"
                    android:typeface="monospace" />
            </ScrollView>
        </LinearLayout>
    </FrameLayout>

</FrameLayout>
```

---

## 4. Pure Deterministic Renderer (`render`) Implementation

In `MainActivity.kt`, eliminate all scattered `view.visibility = ...` mutations. The UI is completely driven by this single function:

```kotlin
private var currentUiState: UiState = UiState.ConnectingToServer(0, "")

private fun setUiState(newState: UiState) {
    runOnUiThread {
        // Call-scoped proximity sensor: Active ONLY during InCall
        val wasInCall = currentUiState is UiState.InCall
        val isInCall = newState is UiState.InCall
        if (isInCall && !wasInCall) {
            audioRouter.startProximitySensor()
        } else if (!isInCall && wasInCall) {
            audioRouter.stopProximitySensor()
        }

        currentUiState = newState
        render(newState)
    }
}

/**
 * Updates the top-left ambient reachability indicators.
 * Can be called independently without altering the main screen canvas.
 */
private fun updatePresenceDots(serverConnected: Boolean, peerOnline: Boolean) {
    runOnUiThread {
        viewDotServer.setBackgroundResource(
            if (serverConnected) R.drawable.bg_dot_green else R.drawable.bg_dot_red
        )
        viewDotPeer.setBackgroundResource(
            if (peerOnline) R.drawable.bg_dot_green else R.drawable.bg_dot_red
        )
    }
}

private fun render(state: UiState) {
    when (state) {
        is UiState.PermissionRequired -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
            tvWaitingText.text = "Permissions Required"
            tvWaitingSubtext.text = if (state.isPermanentlyDenied) {
                "Camera and Microphone permissions were permanently denied. Please grant them in System Settings to make calls."
            } else {
                "DirectVC requires camera and microphone permissions for direct hardware-accelerated video calls."
            }

            btnStateAction.visibility = View.VISIBLE
            btnStateAction.text = if (state.isPermanentlyDenied) "Open Settings" else "Grant Permissions"
            btnStateAction.setOnClickListener {
                if (state.isPermanentlyDenied) openAppSettings() else checkAndRequestPermissions()
            }
        }

        is UiState.Pairing.EnterAddress -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            progressBar.visibility = View.GONE

            pairingStepper.visibility = View.VISIBLE
            setStepperHighlight(step = 1)

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(R.drawable.ic_status_wait)
            tvWaitingText.text = "DirectVC Setup"
            tvWaitingSubtext.text = "Connect with User using hardware-accelerated encrypted P2P."

            pairingContainer.visibility = View.VISIBLE
            btnStartPairing.visibility = View.VISIBLE
            tvPairingCode.visibility = View.GONE
            tvPairingInstructions.visibility = View.GONE
            pairingActions.visibility = View.GONE
            tvAwaitingApproval.visibility = View.GONE
        }

        is UiState.Pairing.Connecting -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE

            pairingStepper.visibility = View.VISIBLE
            setStepperHighlight(step = 1)

            ivStatusIcon.visibility = View.GONE
            progressBar.visibility = View.VISIBLE
            tvWaitingText.text = "Connecting to Server…"
            tvWaitingSubtext.text = "Joining secure pairing room on Azure VM…"

            pairingContainer.visibility = View.VISIBLE
            btnStartPairing.visibility = View.GONE
            tvPairingCode.visibility = View.GONE
            tvPairingInstructions.visibility = View.GONE
            pairingActions.visibility = View.GONE
            tvAwaitingApproval.visibility = View.GONE
        }

        is UiState.Pairing.CompareCode -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            progressBar.visibility = View.GONE

            pairingStepper.visibility = View.VISIBLE
            setStepperHighlight(step = 2)

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(R.drawable.ic_status_wait)
            tvWaitingText.text = "Verify Security Code"
            tvWaitingSubtext.text = "Ensure this 8-digit code matches the code on User's phone."

            pairingContainer.visibility = View.VISIBLE
            btnStartPairing.visibility = View.GONE
            tvPairingCode.visibility = View.VISIBLE
            tvPairingCode.text = formatEightDigitCode(state.code)
            tvPairingInstructions.visibility = View.VISIBLE
            pairingActions.visibility = View.VISIBLE
            tvAwaitingApproval.visibility = View.GONE
        }

        is UiState.Pairing.AwaitingApproval -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            progressBar.visibility = View.GONE

            pairingStepper.visibility = View.VISIBLE
            setStepperHighlight(step = 3)

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(R.drawable.ic_status_wait)
            tvWaitingText.text = "Codes Matched!"
            tvWaitingSubtext.text = "Now run approval command on your VM terminal."

            pairingContainer.visibility = View.VISIBLE
            btnStartPairing.visibility = View.GONE
            tvPairingCode.visibility = View.VISIBLE
            tvPairingCode.text = formatEightDigitCode(state.code)
            tvPairingInstructions.visibility = View.GONE
            pairingActions.visibility = View.GONE
            tvAwaitingApproval.visibility = View.VISIBLE
            tvAwaitingApproval.text = "Awaiting Server Confirmation…\n\nRun on VM: directvc approve ${state.code}"
        }

        is UiState.Pairing.Failed -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
            tvWaitingText.text = "Pairing Failed"
            tvWaitingSubtext.text = state.reason

            btnStateAction.visibility = View.VISIBLE
            btnStateAction.text = "Try Pairing Again"
            btnStateAction.setOnClickListener {
                setUiState(UiState.Pairing.EnterAddress)
            }
        }

        is UiState.ConnectingToServer -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE

            ivStatusIcon.visibility = View.GONE
            progressBar.visibility = View.VISIBLE
            tvWaitingText.text = "Connecting to Server…"
            tvWaitingSubtext.text = if (state.retryCount > 0) {
                "Server unreachable. Retrying in ${state.retryCount}s…"
            } else {
                "Authenticating with Azure signaling server…"
            }
        }

        is UiState.Standby -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(R.drawable.ic_status_wait)
            tvWaitingText.text = if (state.isPeerOnline) "User is Online" else "Waiting for User…"
            tvWaitingSubtext.text = if (state.isPeerOnline) {
                "Tap Start Call to begin encrypted 1080p video call."
            } else {
                "DirectVC will notify when User opens the app."
            }

            btnStartCall.visibility = if (state.isPeerOnline) View.VISIBLE else View.GONE
            btnStartCall.setOnClickListener { state.onStartCall() }
            incomingCallActions.visibility = View.GONE
            btnCancelOutgoingCall.visibility = View.GONE
        }

        is UiState.OutgoingCall -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.GONE
            btnStateAction.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(R.drawable.ic_status_wait)
            tvWaitingText.text = "Calling ${state.peerName}…"
            tvWaitingSubtext.text = "Waiting for ${state.peerName} to accept…"

            btnStartCall.visibility = View.GONE
            incomingCallActions.visibility = View.GONE
            btnCancelOutgoingCall.visibility = View.VISIBLE
            btnCancelOutgoingCall.setOnClickListener { state.onCancel() }
        }

        is UiState.IncomingCall -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.GONE
            btnStateAction.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(android.R.drawable.ic_menu_call)
            tvWaitingText.text = "${state.peerName} is Calling"
            tvWaitingSubtext.text = "Incoming encrypted 1080p video call"

            btnStartCall.visibility = View.GONE
            btnCancelOutgoingCall.visibility = View.GONE
            incomingCallActions.visibility = View.VISIBLE
            btnAcceptCall.setOnClickListener { state.onAccept() }
            btnDeclineCall.setOnClickListener { state.onDecline() }
        }

        is UiState.Connecting -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            btnStateAction.visibility = View.GONE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            btnStartCall.visibility = View.GONE
            incomingCallActions.visibility = View.GONE
            btnCancelOutgoingCall.visibility = View.GONE

            ivStatusIcon.visibility = View.GONE
            progressBar.visibility = View.VISIBLE
            tvWaitingText.text = "Connecting to Peer…"
            tvWaitingSubtext.text = state.stepMessage
        }

        is UiState.InCall -> {
            waitingLayout.visibility = View.GONE
            btnServerSettings.visibility = View.GONE

            if (state.isInPictureInPicture) {
                // Android PiP Mode: Only show the edge-to-edge remote video
                controlsLayout.visibility = View.GONE
                localVideoView.visibility = View.GONE
                reconnectingBanner.visibility = View.GONE
                llStatusIndicators.visibility = View.GONE
                remoteVideoView.visibility = View.VISIBLE
                remoteVideoPausedOverlay.visibility = if (state.isRemoteVideoPaused || state.isRemoteOnHold) View.VISIBLE else View.GONE
                return
            }

            llStatusIndicators.visibility = View.VISIBLE
            controlsLayout.visibility = View.VISIBLE
            remoteVideoView.visibility = if (state.isVideo) View.VISIBLE else View.GONE
            localVideoView.visibility = if (state.isVideo && !state.isCameraOff) View.VISIBLE else View.GONE

            if (state.isRemoteOnHold) {
                remoteVideoPausedOverlay.visibility = View.VISIBLE
                tvRemotePausedTitle.text = "Call on Hold"
                tvRemotePausedSubtext.text = "Peer received a cellular phone call."
            } else if (state.isRemoteVideoPaused) {
                remoteVideoPausedOverlay.visibility = View.VISIBLE
                tvRemotePausedTitle.text = "Peer's Video Paused"
                tvRemotePausedSubtext.text = "Audio continuing. Screen locked or phone in pocket."
            } else {
                remoteVideoPausedOverlay.visibility = View.GONE
            }
            reconnectingBanner.visibility = if (state.isReconnecting) View.VISIBLE else View.GONE

            btnMute.setImageResource(
                if (state.isMicMuted) android.R.drawable.ic_lock_silent_mode
                else android.R.drawable.ic_lock_silent_mode_off
            )
            btnAudioRoute.setImageResource(
                when (state.audioDevice) {
                    UiState.AudioDevice.SPEAKER -> android.R.drawable.ic_lock_silent_mode_off
                    UiState.AudioDevice.EARPIECE -> android.R.drawable.ic_menu_call
                    UiState.AudioDevice.BLUETOOTH -> android.R.drawable.stat_sys_data_bluetooth
                }
            )
            btnAudioRoute.setOnClickListener {
                audioRouter.selectNextAudioDevice()
            }
            btnCameraToggle.setImageResource(
                if (state.isCameraOff) android.R.drawable.ic_menu_close_clear_cancel
                else android.R.drawable.ic_menu_camera
            )
            btnScreenShare.setImageResource(
                if (state.isScreenSharing) android.R.drawable.ic_menu_close_clear_cancel
                else android.R.drawable.ic_menu_share
            )
        }

        is UiState.CallEnded -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(android.R.drawable.ic_menu_call)
            tvWaitingText.text = state.title
            tvWaitingSubtext.text = state.substatus

            btnStateAction.visibility = View.VISIBLE
            btnStateAction.text = "Return to Standby"
            btnStateAction.setOnClickListener { state.onRejoin() }
        }

        is UiState.Error -> {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            remoteVideoPausedOverlay.visibility = View.GONE
            reconnectingBanner.visibility = View.GONE
            btnServerSettings.visibility = View.VISIBLE
            pairingStepper.visibility = View.GONE
            pairingContainer.visibility = View.GONE
            progressBar.visibility = View.GONE

            ivStatusIcon.visibility = View.VISIBLE
            ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
            tvWaitingText.text = state.title
            tvWaitingSubtext.text = state.message

            btnStateAction.visibility = View.VISIBLE
            btnStateAction.text = state.actionText
            btnStateAction.setOnClickListener { state.onAction() }
        }
    }
}

private fun formatEightDigitCode(raw: String): String {
    val clean = raw.filter { it.isDigit() }
    return if (clean.length == 8) "${clean.take(4)}  ${clean.drop(4)}" else raw
}

/**
 * Section 1 Invariant 10: 7-Level Back Gesture Priority Hierarchy
 */
private fun setupBackPressAndPip() {
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            // Priority 1: Close Developer Diagnostics Overlay
            if (diagnosticsContainer.visibility == View.VISIBLE) {
                toggleDiagnosticsOverlay(show = false)
                return
            }

            // Priority 2: Dismiss Settings Dialog
            if (currentSettingsDialog?.isShowing == true) {
                currentSettingsDialog?.dismiss()
                return
            }

            // Priority 3: Active Call -> Enter Picture-in-Picture
            if (currentUiState is UiState.InCall) {
                val inCall = currentUiState as UiState.InCall
                if (!inCall.isScreenSharing) {
                    enterCallPictureInPicture()
                } else {
                    moveTaskToBack(true)
                }
                return
            }

            // Priority 4: Outgoing Call Ringing -> Cancel Call
            if (currentUiState is UiState.OutgoingCall) {
                (currentUiState as UiState.OutgoingCall).onCancel()
                return
            }

            // Priority 5: Incoming Call Ringing -> Decline Call
            if (currentUiState is UiState.IncomingCall) {
                (currentUiState as UiState.IncomingCall).onDecline()
                return
            }

            // Priority 6: Pairing Steps in Progress -> Return to Step 1
            if (currentUiState is UiState.Pairing.CompareCode || currentUiState is UiState.Pairing.AwaitingApproval) {
                setUiState(UiState.Pairing.EnterAddress)
                return
            }

            // Priority 7: Standby, Permissions, or Idle -> Minimize to Home
            moveTaskToBack(true)
        }
    })
}
```

---

## 5. Upgraded Settings Dialog (Catch-22 Fix & Diagnostics Launcher)

In `MainActivity.kt`, the Settings Dialog provides complete control over pairing status, advanced server address, and Developer Diagnostics:

```kotlin
private fun showServerSettingsDialog() {
    val isPaired = pairingManager.isPairedAndLocked()
    val pinnedKey = storage.getPinnedPeerKey()
    val fingerprint = if (pinnedKey != null) {
        CryptoUtils.toBase64Url(pinnedKey).take(12) + "…"
    } else "None"

    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(64, 32, 64, 16)
    }

    // 1. Status Badge
    val tvStatusBadge = TextView(this).apply {
        text = if (isPaired) "● Status: Paired (Peer: $fingerprint)" else "○ Status: Unpaired"
        setTextColor(if (isPaired) 0xFF4CAF50.toInt() else 0xFFFF9800.toInt())
        textSize = 14f
        setPadding(0, 0, 0, 20)
    }
    layout.addView(tvStatusBadge)

    // 2. Developer Diagnostics Launcher
    val btnDiagnostics = Button(this).apply {
        text = "🛠️ Developer Diagnostics"
        textSize = 13f
        setOnClickListener {
            // Dismiss settings and show overlay without interrupting call or video capture
            currentSettingsDialog?.dismiss()
            toggleDiagnosticsOverlay(show = true)
        }
    }
    layout.addView(btnDiagnostics)

    // 3. Server URL Label & Input
    val tvLabel = TextView(this).apply {
        text = "\nSignaling Server WebSocket URL:"
        setTextColor(0xFFCCCCCC.toInt())
        textSize = 12f
    }
    layout.addView(tvLabel)

    val input = EditText(this).apply {
        setText(storage.getServerUrl())
        hint = "wss://signaling.example.com/ws"
        setSingleLine(true)
        textSize = 14f
    }
    layout.addView(input)

    val builder = androidx.appcompat.app.AlertDialog.Builder(this)
        .setTitle("DirectVC Settings")
        .setView(layout)
        .setPositiveButton("Save") { _, _ ->
            val newUrl = input.text.toString().trim()
            if (com.directvc.net.ServerAddress.isValid(newUrl)) {
                storage.setServerUrl(newUrl)
                reconnectSignaling()
            }
        }
        .setNegativeButton("Cancel", null)

    // 4. Biometric/PIN-Secured Reset & Pair Button
    if (isPaired) {
        builder.setNeutralButton("Reset & Pair Again") { _, _ ->
            promptDeviceLockAuthentication {
                pairingManager.resetPairing()
                storage.clearPinnedPeerKey()
                setUiState(UiState.Pairing.EnterAddress)
            }
        }
    }

    currentSettingsDialog = builder.create()
    currentSettingsDialog?.show()
}
```

---

## 6. Developer Diagnostics Architecture & Telemetry (Section 3.8)

### 6.1 Purpose & Non-Disruptive Constraints
* **Pure In-Activity Overlay:** Operates in `diagnostics_container` inside `MainActivity`. It **never** calls `Activity.onPause()`, **never** stops camera capture, and **never** initiates WebRTC renegotiation.
* **Read-Only Observation:** Diagnostics observes DirectVC; it never controls or alters call state decisions.

### 6.2 The Lean 16-Metric Specification
Instead of 54 academic metrics, the dashboard tracks the **16 high-leverage metrics** across 5 concise cards:

```
======================================================
1. PATH & CONNECTION (Direct vs Relay Check)
   Path: DIRECT P2P (or TURN RELAY)
   Latency (RTT): 24 ms
   Status: IN_CALL (04:12) | ICE: CONNECTED

2. NETWORK QUALITY (Packet Loss & Throughput)
   Bitrate: Tx 3.4 Mbps | Rx 3.1 Mbps
   Packet Loss: Video 0.1% | Audio 0.0%
   Jitter: Video 4 ms | Audio 2 ms

3. VIDEO PIPELINE (Hardware Codec Verification)
   Codec: HEVC (c2.qcom.video.encoder.hevc) [HW: YES]
   Outgoing: 1920x1080 @ 60.0 fps
   Incoming: 1920x1080 @ 59.4 fps
   Health: 0 dropped | 0 freezes

4. THERMAL & STABILITY (SD 8 Gen 2/3 Heat Check)
   Thermals: NORMAL (or THROTTLING: MODERATE)
   Memory: 138 MB PSS

5. RECOVERY EVENTS (Handover & Watchdog Triggers)
   ICE Restarts: 0
   Watchdog Triggers: 0
======================================================
```

### 6.3 Single Coordinated 1-Second Statistics Pipeline
A single object, `CallDiagnosticsCollector`, coordinates the 1-second `peerConnection.getStats()` loop in `CallService` / `MainActivity`:

```kotlin
object CallDiagnosticsCollector {

    data class Snapshot(
        val path: String = "UNKNOWN", // DIRECT P2P / TURN RELAY / UNKNOWN
        val rttMs: Int = 0,
        val txVideoMbps: Double = 0.0,
        val rxVideoMbps: Double = 0.0,
        val videoLossPct: Double = 0.0,
        val audioLossPct: Double = 0.0,
        val videoJitterMs: Int = 0,
        val audioJitterMs: Int = 0,
        val encoderImpl: String = "c2.qcom.video.encoder.hevc",
        val isHardwareEnc: Boolean = true,
        val txResolution: String = "1920x1080",
        val txFps: Double = 60.0,
        val rxResolution: String = "1920x1080",
        val rxFps: Double = 60.0,
        val framesDropped: Long = 0,
        val freezeCount: Int = 0,
        val thermalStatus: String = "NORMAL",
        val memoryPssMb: Int = 0,
        val iceRestartCount: Int = 0,
        val watchdogTriggerCount: Int = 0,
        val timestampMs: Long = System.currentTimeMillis()
    )

    var latestSnapshot: Snapshot = Snapshot()
        private set

    // Rate calculation state caches
    private var lastBytesSent: Long = 0
    private var lastBytesRecv: Long = 0
    private var lastFramesEncoded: Long = 0
    private var lastFramesDecoded: Long = 0
    private var lastVideoPacketsLost: Long = 0
    private var lastVideoPacketsRecv: Long = 0
    private var lastAudioPacketsLost: Long = 0
    private var lastAudioPacketsRecv: Long = 0
    private var lastSampleTimeMs: Long = 0

    /**
     * Executes exactly once per second. Coordinates watchdog, dashboard, and 10s logger.
     */
    fun poll(
        engine: IWebRtcEngine?,
        watchdog: MediaWatchdog,
        context: Context,
        secondsCount: Int
    ) {
        engine?.pollStatsReport { report ->
            val now = System.currentTimeMillis()
            val dtSec = if (lastSampleTimeMs > 0) (now - lastSampleTimeMs) / 1000.0 else 1.0
            lastSampleTimeMs = now

            // 1. Path Classification via selectedCandidatePairId
            var selectedPath = "UNKNOWN"
            var rtt = 0
            var candidatePairId: String? = null

            for (stat in report.statsMap.values) {
                if (stat.type == "transport") {
                    candidatePairId = stat.members["selectedCandidatePairId"] as? String
                    break
                }
            }

            if (candidatePairId != null) {
                val pairStat = report.statsMap[candidatePairId]
                if (pairStat != null) {
                    val localId = pairStat.members["localCandidateId"] as? String
                    val remoteId = pairStat.members["remoteCandidateId"] as? String
                    val localType = report.statsMap[localId]?.members["candidateType"] as? String
                    val remoteType = report.statsMap[remoteId]?.members["candidateType"] as? String

                    selectedPath = if (localType == "relay" || remoteType == "relay") {
                        "TURN RELAY"
                    } else if (localType != null && remoteType != null) {
                        "DIRECT P2P"
                    } else "UNKNOWN"

                    val rttSec = (pairStat.members["currentRoundTripTime"] as? Number)?.toDouble() ?: 0.0
                    rtt = (rttSec * 1000).toInt()
                }
            }

            // 2. Parse Outbound/Inbound Streams & Calculate Deltas
            // Safe delta calculation: handles stream resets and zero denominators
            // (See Section 3.8.4 Rate Calculations)
            
            // 3. Feed MediaWatchdog
            watchdog.onStatsSample(
                audioPacketsReceived = audioPacketsRecv,
                videoPacketsReceived = videoPacketsRecv,
                framesDecoded = framesDecoded,
                estimatedBandwidthKbps = (txVideoMbps * 1000).toInt()
            )

            // 4. Update Diagnostics Snapshot
            latestSnapshot = Snapshot(...)

            // 5. Periodic 10-Second Compact Logging
            if (secondsCount % 10 == 0) {
                com.directvc.log.DeviceLog.logPeriodicStats(
                    path = selectedPath,
                    rttMs = rtt,
                    lossVideoPct = videoLossPct,
                    rxMbps = rxVideoMbps,
                    fps = rxFps,
                    thermal = thermalStatus
                )
            }
        }
    }
}
```

### 6.4 Dashboard Controls & Android 14 `FileProvider` Sharing
In `MainActivity.kt`:
```kotlin
private fun setupDiagnosticsControls() {
    btnDiagCopy.setOnClickListener {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("DirectVC Diagnostics", tvDiagText.text)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    btnDiagShare.setOnClickListener {
        // Safe Android 14 FileProvider export from DeviceLog
        val logFile = com.directvc.log.DeviceLog.exportLogsForSharing(this)
        if (logFile != null) {
            val contentUri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                logFile
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share DirectVC Diagnostics"))
        }
    }

    btnDiagClose.setOnClickListener {
        toggleDiagnosticsOverlay(show = false)
    }
}

private var diagTicker: Runnable? = null

private fun toggleDiagnosticsOverlay(show: Boolean) {
    diagnosticsContainer.visibility = if (show) View.VISIBLE else View.GONE
    if (show) {
        diagTicker = object : Runnable {
            override fun run() {
                if (diagnosticsContainer.visibility == View.VISIBLE) {
                    renderDiagnosticsSnapshot(CallDiagnosticsCollector.latestSnapshot)
                    mainHandler.postDelayed(this, 1000)
                }
            }
        }
        mainHandler.post(diagTicker!!)
    } else {
        diagTicker?.let { mainHandler.removeCallbacks(it) }
        diagTicker = null
    }
}
```

### 6.5 Audio Device Routing & Call-Scoped Proximity Architecture

```kotlin
// In AudioRouter.kt
class AudioRouter(
    private val context: Context,
    private val listener: AudioFocusListener
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var proximityWakeLock: PowerManager.WakeLock? = null
    private var currentRoute = UiState.AudioDevice.SPEAKER

    /**
     * Called ONLY when entering UiState.InCall.
     * Prevents cheek touches and accidental hang-ups while phone is to the ear.
     */
    fun startProximitySensor() {
        if (proximityWakeLock == null && powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityWakeLock = powerManager.newWakeLock(
                PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                "directvc:proximity_lock"
            )
        }
        if (proximityWakeLock?.isHeld == false) {
            proximityWakeLock?.acquire()
        }
    }

    /**
     * Called immediately when leaving UiState.InCall (Standby, Setup, Settings).
     * Guarantees hand hovering never causes accidental screen blackouts.
     */
    fun stopProximitySensor() {
        if (proximityWakeLock?.isHeld == true) {
            proximityWakeLock?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
        }
    }

    /**
     * Cycles through available devices: Speaker -> Earpiece -> Bluetooth (if connected).
     */
    fun selectNextAudioDevice(): UiState.AudioDevice {
        val available = getAvailableDevices()
        val nextIndex = (available.indexOf(currentRoute) + 1) % available.size
        val target = available[nextIndex]
        setAudioDevice(target)
        return target
    }

    fun setAudioDevice(device: UiState.AudioDevice) {
        currentRoute = device
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = audioManager.availableCommunicationDevices
            val targetInfo = when (device) {
                UiState.AudioDevice.SPEAKER -> commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                UiState.AudioDevice.EARPIECE -> commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                UiState.AudioDevice.BLUETOOTH -> commDevices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }
            if (targetInfo != null) {
                audioManager.setCommunicationDevice(targetInfo)
            }
        }
    }

    private fun getAvailableDevices(): List<UiState.AudioDevice> {
        val list = mutableListOf(UiState.AudioDevice.SPEAKER, UiState.AudioDevice.EARPIECE)
        if (isBluetoothConnected()) {
            list.add(UiState.AudioDevice.BLUETOOTH)
        }
        return list
    }

    private fun isBluetoothConnected(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return audioManager.availableCommunicationDevices.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
        @Suppress("DEPRECATION")
        return audioManager.isBluetoothScoOn
    }
}
```

---

## 7. Event-to-State Mapping Table

| Callback / Trigger Event | Emitted `UiState` Transition |
| :--- | :--- |
| **Permissions Denied on Start** | `UiState.PermissionRequired(denied, isPermanent)` |
| **App Start (Unpaired)** | `UiState.Pairing.EnterAddress` |
| **User Taps "Start Pairing"** | `UiState.Pairing.Connecting` |
| **Peer Commitment Revealed** | `UiState.Pairing.CompareCode(code)` |
| **User Taps "Match"** | `UiState.Pairing.AwaitingApproval(code)` |
| **Server Pairing Fails (Timeout/Commit Mismatch)** | `UiState.Pairing.Failed(reason)` |
| **App Start (Paired, connecting to server)** | `UiState.ConnectingToServer(retryCount, url)` |
| **Server Auth OK (`onAuthOk`)** | `updatePresenceDots(serverConnected = true, ...)` + `UiState.Standby("Waiting for User…", isPeerOnline = false)` |
| **Peer App Opens (`onPeerPresent`)** | `updatePresenceDots(..., peerOnline = true)` + `UiState.Standby("User is Online", isPeerOnline = true, onStartCall = { sendCallRequest() })` *(No auto-connect!)* |
| **Peer App Closes (`onPeerLeft`)** | `updatePresenceDots(..., peerOnline = false)` + `UiState.Standby("Waiting for User…", isPeerOnline = false)` |
| **User Taps "Start Call"** | Sends relay `call_request` $\rightarrow$ `UiState.OutgoingCall("User", onCancel = { sendCallCancel() })` (Starts 45s timer) |
| **Peer Receives `call_request`** | `UiState.IncomingCall("User", onAccept = { sendCallAccept() }, onDecline = { sendCallDecline() })` (Starts 45s timer) |
| **Call Glare (Both Tap "Start Call")** | Phone in `OutgoingCall` receives `call_request` $\rightarrow$ Auto-accepts immediately! Emits `Connecting` |
| **45s Ring Timeout Expires** | Invitation dismissed on both phones $\rightarrow$ Returns to `UiState.Standby(isPeerOnline = true)` |
| **Peer Drops Offline (`onPeerLeft`) while Calling** | Outgoing call auto-cancels $\rightarrow$ `UiState.Standby("User went offline", isPeerOnline = false)` |
| **Callee Taps "Accept" (`call_accepted`)** | Both peers emit `UiState.Connecting("Establishing direct peer-to-peer path…")` $\rightarrow$ WebRTC handshake begins |
| **Callee Taps "Decline" (`call_declined`)** | Both peers return to `UiState.Standby(isPeerOnline = true)` |
| **Caller Taps "Cancel" (`call_cancelled`)** | Both peers return to `UiState.Standby(isPeerOnline = true)` |
| **P2P Connected (`onP2PMediaConnected`)** | `UiState.InCall(isVideo = true, isReconnecting = false)` |
| **Cellular Phone Call Interruption (`AUDIOFOCUS_LOSS`)** | Local pause + sends `call_on_hold` $\rightarrow$ Peer displays `UiState.InCall(isRemoteOnHold = true)` |
| **Cellular Call Ends (`AUDIOFOCUS_GAIN`)** | Local resume + sends `call_resumed` $\rightarrow$ Peer restores live video feed cleanly |
| **Peer Locks Screen / Pockets Phone (`onVideoPausedStateChanged(true)`)** | `UiState.InCall(..., isRemoteVideoPaused = true)` |
| **Wi-Fi / 5G Drops (`onConnectionLostTriggerReconnect`)** | `UiState.InCall(..., isReconnecting = true)` *(Controls stay visible!)* |
| **Path Restored after Reconnect** | `UiState.InCall(..., isReconnecting = false)` |
| **Peer Taps End Call (`onEndCallReceived`)** | `UiState.CallEnded(onRejoin = { startCallFlow() })` |
| **Server Code 4403 (Unapproved Key)** | `UiState.Error("Key Not Approved", "This device is not approved by server.", "Pair Again")` |
| **Server Code 4409 (Replaced)** | `UiState.Error("Connection Replaced", "Session replaced by newer connection.", "Rejoin")` |
| **Android Enters PiP (`onPictureInPictureModeChanged(true)`)** | `UiState.InCall(..., isInPictureInPicture = true)` |

---

## 8. Turnkey Verification Checklist for Implementing AI

- [ ] Clean build and test execution: `./gradlew assembleDebug testDebugUnitTest`.
- [ ] Top-left reachability dots (`● SVR` and `● PEER`) update dynamically on `onAuthOk`, `onPeerPresent`, and `onPeerLeft`.
- [ ] Device A (unpaired) boots to `UiState.Pairing.EnterAddress` showing the 3-step progress track without raw server URL fields.
- [ ] Device B (paired) boots to `UiState.Standby` showing calm *"Waiting for User…"*.
- [ ] When Device A opens while paired, both devices show `● PEER` turn 🟢 Green and Standby displays *"User is Online"* with `[ Start Call ]`. **Neither phone starts camera/mic automatically.**
- [ ] Clicking `[ Start Call ]` transitions caller to *"Calling User…"*, and callee sees incoming call card with `[ Accept ]` and `[ Decline ]`.
- [ ] **Call Glare:** When both phones tap `[ Start Call ]` simultaneously, both auto-accept instantly and enter `Connecting`.
- [ ] **Ring Timeout:** If call is not answered in 45 seconds, ringing dismisses and both phones return to `UiState.Standby`.
- [ ] **Peer Offline:** If callee drops connection while calling, caller sees *"User went offline"* and returns to Standby.
- [ ] Tapping `[ Decline ]` or `[ Cancel ]` cleanly returns both phones to `UiState.Standby`.
- [ ] Tapping `[ Accept ]` initiates WebRTC handshake, begins camera/mic capture, and enters `UiState.InCall`.
- [ ] **Back-Gesture Hierarchy:** Swiping back closes Diagnostics first $\rightarrow$ dismisses Settings second $\rightarrow$ enters PiP third $\rightarrow$ cancels invite fourth $\rightarrow$ minimizes to home fifth. Never crashes or kills a call.
- [ ] **Cellular Call Hold:** When a GSM SIM call interrupts, remote peer displays *"Call on Hold (cellular phone call in progress)"*, and resuming the call restores audio/video.
- [ ] Tapping ⚙️ on Device B shows *"Status: Paired (Peer: ...)"*, provides *"Reset & Pair Again"*, and opens *"Developer Diagnostics"*.
- [ ] Comparing code displays large 8 digits (`4829  1048`) on both phones with large letter spacing.
- [ ] When in an active call, toggling airplane mode triggers `UiState.InCall(isReconnecting = true)`: top amber pill appears, **and the red End Call button remains completely responsive**.
- [ ] When peer locks screen or pockets phone, remote video displays *"Peer's Video Paused - Screen locked or phone in pocket"*, while audio continues streaming uninterrupted.
- [ ] Opening Developer Diagnostics during a 1080p60 call does **not** cause video pauses, black frames, or state resets.
- [ ] Developer Diagnostics displays live `DIRECT P2P` (or `TURN RELAY`), RTT, Tx/Rx Mbps, and Hardware HEVC decoder implementation.
- [ ] "Copy Snapshot" copies plain text to clipboard; "Share Logs" launches Android share sheet using `FileProvider`.
- [ ] Privacy verification: No IP addresses, ports, keys, SDP, or candidate strings appear in the dashboard or `DeviceLog`.
- [ ] Proximity ear-detection is active **only** during `UiState.InCall`. Moving hand over the top bezel in Standby, Setup, or Settings never turns off the display.
- [ ] During an active call, holding the phone to your ear turns off the display and routes audio to the Earpiece; pulling it away restores the display and Loudspeaker.
- [ ] In-call controls dock contains `btn_audio_route`, cycling cleanly between Loudspeaker 🔊, Earpiece 📱, and Bluetooth 🎧 (when connected).
- [ ] Connecting or disconnecting Bluetooth earbuds updates the audio route cleanly without dropping the call.
- [ ] When entering Android PiP, all controls and overlays disappear, leaving only the clean video surface.
