package com.directvc.call

import com.directvc.pairing.PeerKey
import com.directvc.json.JSONObject

/** One call with one phone. Stored while a call runs, so an interrupted one can be rejoined. */
data class CallAttempt(val peer: PeerKey, val callId: String)

/** Correlates relayed signaling with one authenticated call invitation. */
object CallAttemptCorrelation {
    const val FIELD = "call_id"

    fun tag(message: JSONObject, callId: String?): JSONObject {
        if (callId.isNullOrBlank()) return JSONObject(message.toString())
        return JSONObject(message.toString()).put(FIELD, callId)
    }

    fun matches(message: JSONObject, activeCallId: String?): Boolean =
        !activeCallId.isNullOrBlank() && message.optString(FIELD) == activeCallId

    /** Both peers keep the lexicographically smaller invitation when calls cross. */
    fun acceptIncomingOnGlare(localCallId: String, incomingCallId: String): Boolean =
        incomingCallId < localCallId
}
