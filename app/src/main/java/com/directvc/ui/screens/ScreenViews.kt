package com.directvc.ui.screens

import android.view.View
import android.widget.*
import org.webrtc.SurfaceViewRenderer
import com.directvc.R

/** View references belong only to the attached activity. */
class ScreenViews(root: View) {
    val rootContainer: FrameLayout = root.findViewById(R.id.root_container)
    val remoteVideoView: SurfaceViewRenderer = root.findViewById(R.id.remote_video_view)
    val pbNetworkDrop: ProgressBar = root.findViewById(R.id.pb_network_drop)
    val remoteVideoPausedOverlay: LinearLayout = root.findViewById(R.id.remote_video_paused_overlay)
    val tvPausedAvatarInitial: ImageView = root.findViewById(R.id.tv_paused_avatar_initial)
    val tvRemotePausedTitle: TextView = root.findViewById(R.id.tv_remote_paused_title)
    val tvRemotePausedSubtext: TextView = root.findViewById(R.id.tv_remote_paused_subtext)
    val localPreview: FrameLayout = root.findViewById(R.id.local_preview)
    val localVideoView: TextureVideoRenderer = root.findViewById(R.id.local_video_view)
    val llStatusIndicators: LinearLayout = root.findViewById(R.id.ll_status_indicators)
    val viewDotServer: View = root.findViewById(R.id.view_dot_server)
    val viewDotPeer: View = root.findViewById(R.id.view_dot_peer)
    val callStatusContainer: LinearLayout = root.findViewById(R.id.call_status_container)
    val tvCallTimer: TextView = root.findViewById(R.id.tv_call_timer)
    val ivRemoteMuteIndicator: ImageView = root.findViewById(R.id.iv_remote_mute_indicator)
    val tvScreenShareIndicator: TextView = root.findViewById(R.id.tv_screen_share_indicator)
    val tvMediaRestrictions: TextView = root.findViewById(R.id.tv_media_restrictions)
    val tvReconnectingBanner: TextView = root.findViewById(R.id.tv_reconnecting_banner)
    val btnServerSettings: ImageButton = root.findViewById(R.id.btn_server_settings)
    val contentScroll: ScrollView = root.findViewById(R.id.content_scroll)
    val waitingLayout: LinearLayout = root.findViewById(R.id.waiting_layout)
    val peerAvatarContainer: FrameLayout = root.findViewById(R.id.peer_avatar_container)
    val peerPresenceRing: View = root.findViewById(R.id.peer_presence_ring)
    val tvPeerAvatarInitial: ImageView = root.findViewById(R.id.tv_peer_avatar_initial)
    val ivStatusIcon: ImageView = root.findViewById(R.id.iv_status_icon)
    val pbConnecting: ProgressBar = root.findViewById(R.id.pb_connecting)
    val tvWaitingText: TextView = root.findViewById(R.id.tv_waiting_text)
    val tvWaitingSubtext: TextView = root.findViewById(R.id.tv_waiting_subtext)
    val tvCallEndedDuration: TextView = root.findViewById(R.id.tv_call_ended_duration)
    val pairingContainer: LinearLayout = root.findViewById(R.id.pairing_container)
    val btnStartPairing: Button = root.findViewById(R.id.btn_start_pairing)
    val tvPairingCode: TextView = root.findViewById(R.id.tv_pairing_code)
    val tvPairingInstructions: TextView = root.findViewById(R.id.tv_pairing_instructions)
    val pairingActions: LinearLayout = root.findViewById(R.id.pairing_actions)
    val btnMatchCode: Button = root.findViewById(R.id.btn_match_code)
    val btnRejectCode: Button = root.findViewById(R.id.btn_reject_code)
    val tvPhoneName: TextView = root.findViewById(R.id.tv_phone_name)
    val phoneList: LinearLayout = root.findViewById(R.id.phone_list)
    val settingsPhones: LinearLayout = root.findViewById(R.id.settings_phones)
    val settingsPairedCard: LinearLayout = root.findViewById(R.id.settings_paired_card)
    val btnSheetPairPhone: Button = root.findViewById(R.id.btn_sheet_pair_phone)
    val inputPhoneName: EditText = root.findViewById(R.id.input_phone_name)
    val terminalApprovalCard: LinearLayout = root.findViewById(R.id.terminal_approval_card)
    val tvApprovalCommand: TextView = root.findViewById(R.id.tv_approval_command)
    val btnCopyApproval: Button = root.findViewById(R.id.btn_copy_approval)
    val tvAwaitingApproval: TextView = root.findViewById(R.id.tv_awaiting_approval)
    val btnStateAction: Button = root.findViewById(R.id.btn_state_action)
    val btnStartCall: Button = root.findViewById(R.id.btn_start_call)
    val btnCancelOutgoingCall: ImageButton = root.findViewById(R.id.btn_cancel_outgoing_call)
    val incomingCallActions: LinearLayout = root.findViewById(R.id.incoming_call_actions)
    val btnAcceptCall: ImageButton = root.findViewById(R.id.btn_accept_call)
    val btnDeclineCall: ImageButton = root.findViewById(R.id.btn_decline_call)
    val btnResetPairing: Button = root.findViewById(R.id.btn_reset_pairing)
    val btnShareLogs: Button = root.findViewById(R.id.btn_share_logs)
    val tvDebugStatus: TextView = root.findViewById(R.id.tv_debug_status)
    val controlsLayout: LinearLayout = root.findViewById(R.id.controls_layout)
    val btnMute: ImageButton = root.findViewById(R.id.btn_mute)
    val btnCameraToggle: ImageButton = root.findViewById(R.id.btn_camera_toggle)
    val btnScreenShare: ImageButton = root.findViewById(R.id.btn_screen_share)
    val btnSwitchCamera: ImageButton = root.findViewById(R.id.btn_switch_camera)
    val btnEndCall: ImageButton = root.findViewById(R.id.btn_end_call)
    val diagnosticsContainer: FrameLayout = root.findViewById(R.id.diagnostics_container)
    val btnDiagCopy: Button = root.findViewById(R.id.btn_diag_copy)
    val btnDiagShare: Button = root.findViewById(R.id.btn_diag_share)
    val btnDiagClose: Button = root.findViewById(R.id.btn_diag_close)
    val tvDiagText: TextView = root.findViewById(R.id.tv_diag_text)
    val settingsModalBackdrop: SheetBackdrop = root.findViewById(R.id.settings_modal_backdrop)
    val settingsModalSheet: LinearLayout = root.findViewById(R.id.settings_modal_sheet)
    val settingsSheetHeader: View = root.findViewById(R.id.settings_sheet_header)
    /** System-bar/cutout insets that full-screen call layers extend under (edge to edge). */
    val callBleed = android.graphics.Rect()
    val btnCloseSettings: TextView = root.findViewById(R.id.btn_close_settings)
    val settingsInCallSection: LinearLayout = root.findViewById(R.id.settings_in_call_section)
    val btnSheetAudioSpeaker: Button = root.findViewById(R.id.btn_sheet_audio_speaker)
    val btnSheetAudioEarpiece: Button = root.findViewById(R.id.btn_sheet_audio_earpiece)
    val btnSheetAudioBluetooth: Button = root.findViewById(R.id.btn_sheet_audio_bluetooth)
    val settingsStandbySection: LinearLayout = root.findViewById(R.id.settings_standby_section)
    val tvSheetAvatarInitial: ImageView = root.findViewById(R.id.tv_sheet_avatar_initial)
    val tvSheetPairedTitle: TextView = root.findViewById(R.id.tv_sheet_paired_title)
    val tvSheetPairedKey: TextView = root.findViewById(R.id.tv_sheet_paired_key)
    val inputSheetServerUrl: EditText = root.findViewById(R.id.input_sheet_server_url)
    val btnSheetSaveServer: Button = root.findViewById(R.id.btn_sheet_save_server)
    val dividerSheetDanger: View = root.findViewById(R.id.divider_sheet_danger)
    val btnSheetResetPairing: Button = root.findViewById(R.id.btn_sheet_reset_pairing)
    val btnSheetDiagnostics: Button = root.findViewById(R.id.btn_sheet_diagnostics)
    val rowSheetVideoQuality: LinearLayout = root.findViewById(R.id.row_sheet_video_quality)
    val drawerSheetVideoQuality: LinearLayout = root.findViewById(R.id.drawer_sheet_video_quality)
    val viewNetworkAdvisoryDot: View = root.findViewById(R.id.view_network_advisory_dot)
    val tvSheetQualityCurrent: TextView = root.findViewById(R.id.tv_sheet_quality_current)
    val btnBoxQualitySd: Button = root.findViewById(R.id.btn_box_quality_sd)
    val btnBoxQualityHd: Button = root.findViewById(R.id.btn_box_quality_hd)
    val btnBoxQualityFhd: Button = root.findViewById(R.id.btn_box_quality_fhd)
    init {
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val density = root.resources.displayMetrics.density
            val width = minOf((360 * density).toInt(), root.width - (48 * density).toInt()).coerceAtLeast(0)
            if (width > 0 && waitingLayout.layoutParams.width != width) {
                waitingLayout.layoutParams = waitingLayout.layoutParams.apply { this.width = width }
            }
            // Dock spans the phone's short side minus 16dp per side on every phone (8dp dock padding,
            // 8dp gaps); buttons scale to fit, never below the touch target.
            val metrics = root.resources.displayMetrics
            val controlSize = ((minOf(metrics.widthPixels, metrics.heightPixels) - 80 * density) / 5).toInt()
                .coerceAtLeast(root.resources.getDimensionPixelSize(R.dimen.touch_target))
            listOf(btnMute, btnCameraToggle, btnScreenShare, btnSwitchCamera, btnEndCall).forEach { control ->
                if (control.layoutParams.width != controlSize) {
                    control.layoutParams = control.layoutParams.apply { this.width = controlSize; height = controlSize }
                    // Icon keeps the S24 proportion (24dp icon in a 56dp circle) at every size.
                    val iconPadding = controlSize * 16 / 56
                    control.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
                    control.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                }
            }
            if (inputSheetServerUrl.hasFocus()) {
                inputSheetServerUrl.requestRectangleOnScreen(android.graphics.Rect(0, 0,
                    inputSheetServerUrl.width, inputSheetServerUrl.height + btnSheetSaveServer.height + (16 * density).toInt()), true)
            }
        }
    }

    fun string(@androidx.annotation.StringRes id: Int, vararg args: Any): String =
        rootContainer.context.getString(id, *args)

    /** Translate legacy presentation copy without changing workflow state or actions. */
    fun copy(value: String): String = when (value) {
        "User is Online" -> string(R.string.ready_to_call)
        "Waiting for User…" -> string(R.string.waiting_for_person)
        "Server unreachable" -> string(R.string.cant_connect)
        "Server unreachable, retrying" -> string(R.string.cant_connect_detail)
        "DirectVC will notify when User opens the app." -> string(R.string.waiting_app_open)
        "Ready for a new direct call." -> string(R.string.ready_for_call)
        "On another call" -> string(R.string.on_another_call)
        "Try again when the call is over." -> string(R.string.on_another_call_detail)
        "Ready to call" -> string(R.string.ready_to_call)
        "Missed Call" -> string(R.string.missed_call)
        "User tried to call you" -> string(R.string.missed_call_detail)
        "No Answer" -> string(R.string.no_answer)
        "User didn't answer" -> string(R.string.no_answer_detail)
        "Call Declined" -> string(R.string.call_declined)
        "Call Cancelled" -> string(R.string.call_cancelled)
        "Call Interrupted" -> string(R.string.call_disconnected)
        "Previous call was interrupted. Rejoin to start a fresh secure session." -> string(R.string.rejoin_detail)
        "Call Ended" -> string(R.string.call_ended)
        "Peer ended the call" -> string(R.string.other_ended_call)
        "Permission removed" -> string(R.string.permission_removed)
        "Codes didn't match – pairing cancelled" -> string(R.string.codes_mismatch)
        "Server rejected pairing" -> string(R.string.setup_not_approved)
        "Pairing save failed" -> string(R.string.setup_save_failed)
        "Internal pairing error" -> string(R.string.setup_internal_error)
        "Pairing record corrupted" -> string(R.string.setup_corrupted)
        "Start Call" -> string(R.string.start_call)
        "Rejoin" -> string(R.string.rejoin)
        "Message" -> string(R.string.empty_message)
        "Connecting with User…" -> string(R.string.connecting_to_peer)
        "Connecting to server…" -> string(R.string.connecting_to_peer)
        "Authenticating with User…" -> string(R.string.connecting_to_peer)
        "Establishing direct peer-to-peer path…" -> string(R.string.connecting_to_peer)
        "Ending call…" -> string(R.string.ending_call)
        "User is unable to talk right now." -> string(R.string.other_busy)
        "User went offline" -> string(R.string.other_offline)
        "User verification failed or timed out." -> string(R.string.verification_failed)
        "Call was not answered." -> string(R.string.no_answer_detail)
        "Incoming call timed out." -> string(R.string.missed_call_detail)
        "Camera or microphone permission was removed." -> string(R.string.permission_removed)
        "Call invitation cancelled." -> string(R.string.invitation_cancelled)
        else -> value
    }

    val tvStatus get() = tvWaitingText
    val tvSubstatus get() = tvWaitingSubtext
}
