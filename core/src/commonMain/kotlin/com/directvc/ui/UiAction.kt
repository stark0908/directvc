package com.directvc.ui

import com.directvc.pairing.PeerKey

sealed class UiAction {
    data class RequestPermissions(val openSettings: Boolean) : UiAction()
    object StartPairing : UiAction()
    data class MatchCode(val attemptId: String) : UiAction()
    data class RejectCode(val attemptId: String) : UiAction()
    object CheckApproval : UiAction()
    object RetryPairingSave : UiAction()
    object ResetPairing : UiAction()
    object ShowPairing : UiAction()
    object LeavePairing : UiAction()
    data class RenamePhone(val key: PeerKey, val name: String) : UiAction()
    /** The phone whose screen is shown when [key] is null. */
    data class RemovePhone(val key: PeerKey? = null) : UiAction()
    data class EditPhoneName(val key: PeerKey) : UiAction()
    data class OpenPhone(val key: PeerKey) : UiAction()
    object ShowIdle : UiAction()
    object RetryIdentity : UiAction()
    object Close : UiAction()
    object Reconnect : UiAction()
    object RetryConnection : UiAction()
    object PairAgain : UiAction()
    object DismissOutcome : UiAction()
    data class RetryCleanup(val attemptId: String?) : UiAction()
    data class RestoreScreen(val screen: UiState) : UiAction()
    object StartCall : UiAction()
    data class AcceptCall(val attemptId: String) : UiAction()
    data class DeclineCall(val attemptId: String) : UiAction()
    data class CancelCall(val attemptId: String) : UiAction()
    data class CallAgain(val attemptId: String?) : UiAction()
    data class ReturnToStandby(val attemptId: String?) : UiAction()
}
