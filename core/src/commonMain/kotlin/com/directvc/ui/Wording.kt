package com.directvc.ui

/**
 * What the shared logic says, and the text shown for it. Each name is the one in the app's strings.xml,
 * which both the phone and the laptop read.
 */
enum class Wording(vararg val said: String) {
    READY_TO_CALL("User is Online", "Ready to call"),
    WAITING_FOR_PERSON("Waiting for User…"),
    CANT_CONNECT("Server unreachable"),
    CANT_CONNECT_DETAIL("Server unreachable, retrying"),
    WAITING_APP_OPEN("DirectVC will notify when User opens the app."),
    READY_FOR_CALL("Ready for a new direct call."),
    ON_ANOTHER_CALL("On another call"),
    ON_ANOTHER_CALL_DETAIL("Try again when the call is over."),
    MISSED_CALL("Missed Call"),
    MISSED_CALL_DETAIL("User tried to call you", "Incoming call timed out."),
    NO_ANSWER("No Answer"),
    NO_ANSWER_DETAIL("User didn't answer", "Call was not answered."),
    CALL_DECLINED("Call Declined"),
    CALL_CANCELLED("Call Cancelled"),
    CALL_DISCONNECTED("Call Interrupted"),
    REJOIN_DETAIL("Previous call was interrupted. Rejoin to start a fresh secure session."),
    CALL_ENDED("Call Ended"),
    OTHER_ENDED_CALL("Peer ended the call"),
    PERMISSION_REMOVED("Permission removed", "Camera or microphone permission was removed."),
    CODES_MISMATCH("Codes didn't match – pairing cancelled"),
    SETUP_NOT_APPROVED("Server rejected pairing"),
    SETUP_SAVE_FAILED("Pairing save failed"),
    SETUP_INTERNAL_ERROR("Internal pairing error"),
    SETUP_CORRUPTED("Pairing record corrupted"),
    START_CALL("Start Call"),
    REJOIN("Rejoin"),
    EMPTY_MESSAGE("Message"),
    CONNECTING_TO_PEER("Connecting with User…", "Connecting to server…", "Authenticating with User…", "Establishing direct peer-to-peer path…"),
    ENDING_CALL("Ending call…"),
    OTHER_BUSY("User is unable to talk right now."),
    OTHER_OFFLINE("User went offline"),
    VERIFICATION_FAILED("User verification failed or timed out."),
    INVITATION_CANCELLED("Call invitation cancelled.");

    companion object {
        private val all = entries.flatMap { wording -> wording.said.map { it to wording } }.toMap()
        /** Null for text that is shown as it is. */
        fun of(said: String): Wording? = all[said]
    }
}
