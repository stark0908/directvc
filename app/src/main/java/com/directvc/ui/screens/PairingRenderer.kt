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
                views.tvPeerAvatarInitial.text = "U"

                views.tvWaitingText.text = "DirectVC Setup"
                views.tvWaitingSubtext.text = "Connect with User using hardware-accelerated encrypted P2P."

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
                views.tvPeerAvatarInitial.text = "U"

                views.pbConnecting.visibility = if (state == UiState.Pairing.WindowClosed) View.GONE else View.VISIBLE
                val (title, message) = when (state) {
                    UiState.Pairing.WaitingForPeer -> "Waiting for the Other Phone…" to
                        "Connected to server. Open the app on the other phone and start pairing."
                    UiState.Pairing.ExchangingCodes -> "Verifying Peer…" to
                        "Exchanging verification codes with the other phone."
                    UiState.Pairing.Confirming -> "Waiting for Peer Confirmation…" to
                        "You confirmed the code. The other phone must also tap Match."
                    UiState.Pairing.WindowClosed -> "Pairing Is Closed" to
                        "Run directvc pair on the server, then tap Try Pairing Again."
                    UiState.Pairing.ServerUnreachable -> "Unable to Connect to Server" to
                        "Check the server address and your connection. Retrying…"
                    else -> "Connecting to Server…" to "Joining the pairing room…"
                }
                views.tvWaitingText.text = title
                views.tvWaitingSubtext.text = message
                if (state == UiState.Pairing.WindowClosed) {
                    views.btnStateAction.visibility = View.VISIBLE
                    views.btnStateAction.text = "Try Pairing Again"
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
                views.tvPeerAvatarInitial.text = "U"

                views.tvWaitingText.text = "Verify Security Code"
                views.tvWaitingSubtext.text = "Ensure this 8-digit code matches the code on User's phone."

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
                views.btnStateAction.text = "Check Server Approval"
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
                views.tvPeerAvatarInitial.text = "U"

                val hasCode = state.code.matches(Regex("[0-9]{8}"))
                views.tvWaitingText.text = if (hasCode) "Codes Matched!" else "Awaiting Server Approval"
                views.tvWaitingSubtext.text = if (hasCode) "Both phones confirmed. Run the approval command on your server."
                    else "This device has a pinned peer. Check pending pairing on the server with directvc pending."

                views.pairingContainer.visibility = View.VISIBLE
                views.btnStartPairing.visibility = View.GONE
                views.tvPairingCode.visibility = View.GONE
                views.tvPairingInstructions.visibility = View.GONE
                views.pairingActions.visibility = View.GONE

                views.terminalApprovalCard.visibility = if (hasCode) View.VISIBLE else View.GONE
                views.tvApprovalCommand.text = if (hasCode) "directvc approve ${state.code}" else ""
                views.tvAwaitingApproval.visibility = View.VISIBLE
                views.tvAwaitingApproval.text = if (state.checking) "Checking server approval…"
                    else "Awaiting Server Confirmation (directvc approve)…"
            }

            is UiState.Pairing.Failed, UiState.Pairing.SaveFailed,
            UiState.Pairing.DamagedRecord, UiState.Pairing.ServerRejected, UiState.Pairing.InternalError -> {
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
                    UiState.Pairing.SaveFailed -> "Pairing couldn't be saved"
                    UiState.Pairing.DamagedRecord -> "Pairing data is damaged"
                    UiState.Pairing.ServerRejected -> "Server no longer recognises this device"
                    UiState.Pairing.InternalError -> "Pairing couldn't continue"
                    else -> "Pairing Failed"
                }
                views.tvWaitingSubtext.text = when (state) {
                    is UiState.Pairing.Failed -> state.reason
                    UiState.Pairing.SaveFailed -> "Retry saving before continuing."
                    UiState.Pairing.DamagedRecord -> "Confirm your screen lock to reset and pair again."
                    UiState.Pairing.InternalError -> "An internal pairing error occurred. Return to setup to recover."
                    else -> "Check again, or confirm your screen lock to reset pairing."
                }

                views.btnStateAction.visibility = View.VISIBLE
                views.btnStateAction.text = when (state) {
                    UiState.Pairing.SaveFailed -> "Retry saving"
                    UiState.Pairing.DamagedRecord -> "Reset and pair again"
                    UiState.Pairing.ServerRejected -> "Check again"
                    UiState.Pairing.InternalError -> "Back to setup"
                    else -> "Try Pairing Again"
                }
                views.btnStateAction.setOnClickListener {
                    when (state) {
                        UiState.Pairing.SaveFailed -> dispatch(UiAction.RetryPairingSave)
                        UiState.Pairing.DamagedRecord -> dispatch(UiAction.ResetPairing)
                        UiState.Pairing.ServerRejected -> dispatch(UiAction.Reconnect)
                        UiState.Pairing.InternalError -> dispatch(UiAction.ShowPairing)
                        else -> dispatch(UiAction.StartPairing)
                    }
                }
                views.btnResetPairing.visibility = if (state == UiState.Pairing.ServerRejected) View.VISIBLE else View.GONE
            }

        }
    }
    private fun formatEightDigitCode(raw: String): String {
        val clean = raw.filter { it.isDigit() }
        return if (clean.length == 8) "${clean.take(4)}  ${clean.drop(4)}" else raw
    }

}
