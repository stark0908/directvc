package com.directvc.ui.screens

import android.view.View
import com.directvc.R
import com.directvc.ui.*

internal class PairingRenderer(private val views: ScreenViews, private val dispatch: (UiAction) -> Unit) {
    fun render(model: ScreenModel) {
        val state = model.state as UiState.Pairing
        when (state) {
            is UiState.Pairing.EnterAddress -> {
                views.waitingLayout.visibility = View.VISIBLE
                views.btnServerSettings.visibility = View.VISIBLE
                views.btnStateAction.visibility = View.GONE
                views.pbConnecting.visibility = View.GONE
                views.btnStartCall.visibility = View.GONE
                views.btnCancelOutgoingCall.visibility = View.GONE
                views.incomingCallActions.visibility = View.GONE
                views.ivStatusIcon.visibility = View.GONE

                views.peerAvatarContainer.visibility = View.VISIBLE
                views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_red)

                views.tvWaitingText.text = views.string(R.string.directvc_setup)
                views.tvWaitingSubtext.text = views.string(R.string.connect_with_user_using_hardware_accelerated_encrypted_p2p)

                views.pairingContainer.visibility = View.VISIBLE
                views.btnStartPairing.visibility = View.VISIBLE
                views.tvPairingCode.visibility = View.GONE
                views.tvPairingInstructions.visibility = View.GONE
                views.pairingActions.visibility = View.GONE
                views.terminalApprovalCard.visibility = View.GONE
                views.tvAwaitingApproval.visibility = View.GONE
            }

            UiState.Pairing.Connecting,
            UiState.Pairing.WaitingForPeer,
            UiState.Pairing.ExchangingCodes,
            UiState.Pairing.Confirming,
            UiState.Pairing.WindowClosed,
            UiState.Pairing.ServerUnreachable -> {
                views.waitingLayout.visibility = View.VISIBLE
                views.btnServerSettings.visibility = View.VISIBLE
                views.btnStateAction.visibility = View.GONE
                views.btnStartCall.visibility = View.GONE
                views.btnCancelOutgoingCall.visibility = View.GONE
                views.incomingCallActions.visibility = View.GONE
                views.ivStatusIcon.visibility = View.GONE

                views.peerAvatarContainer.visibility = View.VISIBLE
                views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)

                views.pbConnecting.visibility = if (state == UiState.Pairing.WindowClosed) View.GONE else View.VISIBLE
                val (title, message) = when (state) {
                    UiState.Pairing.WaitingForPeer -> views.string(R.string.waiting_for_the_other_phone) to
                        views.string(R.string.connected_to_server_open_the_app_on_the_other_phone_and_start_)
                    UiState.Pairing.ExchangingCodes -> views.string(R.string.verifying_peer) to
                        views.string(R.string.exchanging_verification_codes_with_the_other_phone)
                    UiState.Pairing.Confirming -> views.string(R.string.waiting_for_peer_confirmation) to
                        views.string(R.string.you_confirmed_the_code_the_other_phone_must_also_tap_match)
                    UiState.Pairing.WindowClosed -> views.string(R.string.pairing_is_closed) to
                        views.string(R.string.run_directvc_pair_on_the_server_then_tap_try_pairing_again)
                    UiState.Pairing.ServerUnreachable -> views.string(R.string.unable_to_connect_to_server) to
                        views.string(R.string.check_the_server_address_and_your_connection_retrying)
                    else -> views.string(R.string.connecting_to_server) to views.string(R.string.joining_the_pairing_room)
                }
                views.tvWaitingText.text = title
                views.tvWaitingSubtext.text = message
                if (state == UiState.Pairing.WindowClosed) {
                    views.btnStateAction.visibility = View.VISIBLE
                    views.btnStateAction.text = views.string(R.string.try_pairing_again)
                    views.btnStateAction.setOnClickListener { dispatch(UiAction.StartPairing) }
                }

                views.pairingContainer.visibility = View.VISIBLE
                views.btnStartPairing.visibility = View.GONE
                views.tvPairingCode.visibility = View.GONE
                views.tvPairingInstructions.visibility = View.GONE
                views.pairingActions.visibility = View.GONE
                views.terminalApprovalCard.visibility = View.GONE
                views.tvAwaitingApproval.visibility = View.GONE
            }

            is UiState.Pairing.CompareCode -> {
                views.btnMatchCode.setOnClickListener {
                    state.attemptId?.let { dispatch(UiAction.MatchCode(it)) }
                }
                views.btnRejectCode.setOnClickListener {
                    state.attemptId?.let { dispatch(UiAction.RejectCode(it)) }
                }
                views.waitingLayout.visibility = View.VISIBLE
                views.btnServerSettings.visibility = View.VISIBLE
                views.btnStateAction.visibility = View.GONE
                views.pbConnecting.visibility = View.GONE
                views.btnStartCall.visibility = View.GONE
                views.btnCancelOutgoingCall.visibility = View.GONE
                views.incomingCallActions.visibility = View.GONE
                views.ivStatusIcon.visibility = View.GONE

                views.peerAvatarContainer.visibility = View.VISIBLE
                views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)

                views.tvWaitingText.text = views.string(R.string.verify_security_code)
                views.tvWaitingSubtext.text = views.string(R.string.ensure_this_8_digit_code_matches_the_code_on_user_s_phone)

                views.pairingContainer.visibility = View.VISIBLE
                views.btnStartPairing.visibility = View.GONE
                views.tvPairingCode.visibility = View.VISIBLE
                views.tvPairingCode.text = formatEightDigitCode(state.code)
                views.tvPairingInstructions.visibility = View.VISIBLE
                views.pairingActions.visibility = View.VISIBLE
                views.terminalApprovalCard.visibility = View.GONE
                views.tvAwaitingApproval.visibility = View.GONE
            }

            is UiState.Pairing.AwaitingApproval -> {
                views.waitingLayout.visibility = View.VISIBLE
                views.btnServerSettings.visibility = View.VISIBLE
                views.btnStateAction.visibility = View.VISIBLE
                views.btnStateAction.text = views.string(R.string.check_server_approval)
                views.btnStateAction.setOnClickListener {
                    dispatch(UiAction.CheckApproval)
                }
                views.pbConnecting.visibility = View.GONE
                views.btnStartCall.visibility = View.GONE
                views.btnCancelOutgoingCall.visibility = View.GONE
                views.incomingCallActions.visibility = View.GONE
                views.ivStatusIcon.visibility = View.GONE

                views.peerAvatarContainer.visibility = View.VISIBLE
                views.peerPresenceRing.setBackgroundResource(R.drawable.bg_presence_badge_amber)

                val hasCode = state.code.matches(Regex("[0-9]{8}"))
                views.tvWaitingText.text = if (hasCode) views.string(R.string.codes_matched) else views.string(R.string.awaiting_server_approval)
                views.tvWaitingSubtext.text = if (hasCode) views.string(R.string.both_phones_confirmed_run_the_approval_command_on_your_server)
                    else views.string(R.string.this_device_has_a_pinned_peer_check_pending_pairing_on_the_ser)

                views.pairingContainer.visibility = View.VISIBLE
                views.btnStartPairing.visibility = View.GONE
                views.tvPairingCode.visibility = View.GONE
                views.tvPairingInstructions.visibility = View.GONE
                views.pairingActions.visibility = View.GONE

                // Among several phones, one that never gets approved must be removable by itself.
                views.btnResetPairing.visibility = if (state.phoneName != null) View.VISIBLE else View.GONE
                views.terminalApprovalCard.visibility = if (hasCode) View.VISIBLE else View.GONE
                views.tvApprovalCommand.text = if (hasCode) views.string(R.string.approval_command, state.code) else ""
                views.tvAwaitingApproval.visibility = View.VISIBLE
                views.tvAwaitingApproval.text = if (state.checking) views.string(R.string.checking_server_approval)
                    else views.string(R.string.awaiting_server_confirmation_directvc_approve)
            }

            is UiState.Pairing.Failed, UiState.Pairing.SaveFailed,
            UiState.Pairing.DamagedRecord, is UiState.Pairing.ServerRejected, UiState.Pairing.InternalError -> {
                views.waitingLayout.visibility = View.VISIBLE
                views.btnServerSettings.visibility = View.VISIBLE
                views.peerAvatarContainer.visibility = View.GONE
                views.pairingContainer.visibility = View.GONE
                views.terminalApprovalCard.visibility = View.GONE
                views.pbConnecting.visibility = View.GONE
                views.btnStartCall.visibility = View.GONE
                views.btnCancelOutgoingCall.visibility = View.GONE
                views.incomingCallActions.visibility = View.GONE

                views.ivStatusIcon.visibility = View.VISIBLE
                views.ivStatusIcon.setImageResource(android.R.drawable.ic_dialog_alert)
                views.tvWaitingText.text = when (state) {
                    UiState.Pairing.SaveFailed -> views.string(R.string.pairing_couldn_t_be_saved)
                    UiState.Pairing.DamagedRecord -> views.string(R.string.pairing_data_is_damaged)
                    is UiState.Pairing.ServerRejected -> views.string(R.string.server_no_longer_recognises_this_device)
                    UiState.Pairing.InternalError -> views.string(R.string.pairing_couldn_t_continue)
                    else -> views.string(R.string.pairing_failed)
                }
                views.tvWaitingSubtext.text = when (state) {
                    is UiState.Pairing.Failed -> views.copy(state.reason)
                    UiState.Pairing.SaveFailed -> views.string(R.string.retry_saving_before_continuing)
                    UiState.Pairing.DamagedRecord -> views.string(R.string.confirm_your_screen_lock_to_reset_and_pair_again)
                    UiState.Pairing.InternalError -> views.string(R.string.an_internal_pairing_error_occurred_return_to_setup_to_recover)
                    else -> views.string(R.string.check_again_or_confirm_your_screen_lock_to_reset_pairing)
                }

                views.btnStateAction.visibility = View.VISIBLE
                views.btnStateAction.text = when (state) {
                    UiState.Pairing.SaveFailed -> views.string(R.string.retry_saving)
                    UiState.Pairing.DamagedRecord -> views.string(R.string.reset_and_pair_again)
                    is UiState.Pairing.ServerRejected -> views.string(R.string.check_again)
                    UiState.Pairing.InternalError -> views.string(R.string.back_to_setup)
                    else -> views.string(R.string.try_pairing_again)
                }
                views.btnStateAction.setOnClickListener {
                    when (state) {
                        UiState.Pairing.SaveFailed -> dispatch(UiAction.RetryPairingSave)
                        UiState.Pairing.DamagedRecord -> dispatch(UiAction.ResetPairing)
                        is UiState.Pairing.ServerRejected -> dispatch(UiAction.Reconnect)
                        UiState.Pairing.InternalError -> dispatch(UiAction.LeavePairing)
                        else -> dispatch(UiAction.StartPairing)
                    }
                }
                views.btnResetPairing.visibility = if (state is UiState.Pairing.ServerRejected) View.VISIBLE else View.GONE
            }

        }
    }
    private fun formatEightDigitCode(raw: String): String {
        val clean = raw.filter { it.isDigit() }
        return if (clean.length == 8) "${clean.take(4)}  ${clean.drop(4)}" else raw
    }

}
