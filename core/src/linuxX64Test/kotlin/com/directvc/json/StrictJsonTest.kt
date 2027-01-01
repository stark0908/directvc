package com.directvc.json

import com.directvc.testing.assertEquals
import kotlin.test.Test
import kotlin.test.assertFailsWith

class StrictJsonTest {
    @Test fun onlyStandardJsonIsAccepted() {
        for (bad in listOf("{a:1}", "{'a':1}", "{\"a\":1,}", "{\"a\":1}x", "{\"a\":01}", "{\"a\":NaN}", "{\"a\":\"\n\"}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u+123\"}"))
            assertFailsWith<JSONException>(bad) { JSONObject(bad) }
    }

    @Test fun deepNestingCannotExhaustTheStack() {
        fun nested(depth: Int) = "{\"a\":" + "[".repeat(depth) + "]".repeat(depth) + "}"
        assertEquals(1, JSONObject(nested(30)).getJSONArray("a").length())
        assertFailsWith<JSONException> { JSONObject(nested(1_000_000)) }
    }
}
