package com.directvc.call

import com.directvc.json.JSONObject
import com.directvc.testing.assertEquals
import com.directvc.testing.assertFalse
import com.directvc.testing.assertTrue
import kotlin.test.Test

class CallAttemptCorrelationTest {
    @Test
    fun tagsSessionRelayWithoutMutatingTheOriginalPayload() {
        val payload = JSONObject().put("t", "offer").put("gen", 1)

        val tagged = CallAttemptCorrelation.tag(payload, "attempt-a")

        assertEquals("attempt-a", tagged.getString(CallAttemptCorrelation.FIELD))
        assertEquals("offer", tagged.getString("t"))
        assertFalse(payload.has(CallAttemptCorrelation.FIELD))
    }

    @Test
    fun rejectsMissingOrStaleAttemptIds() {
        val active = "attempt-new"

        assertTrue(CallAttemptCorrelation.matches(JSONObject().put("call_id", active), active))
        assertFalse(CallAttemptCorrelation.matches(JSONObject().put("call_id", "attempt-old"), active))
        assertFalse(CallAttemptCorrelation.matches(JSONObject(), active))
        assertFalse(CallAttemptCorrelation.matches(JSONObject().put("call_id", active), null))
    }

    @Test
    fun crossedInvitationsChooseTheSameAttemptAtBothPeers() {
        val first = "attempt-a"
        val second = "attempt-b"

        assertFalse(CallAttemptCorrelation.acceptIncomingOnGlare(first, second))
        assertTrue(CallAttemptCorrelation.acceptIncomingOnGlare(second, first))
    }
}
