package com.directvc.json

import com.directvc.testing.*
import kotlin.test.Test
import kotlin.test.assertFails

/** Runs on both platforms, so the Linux implementation cannot drift from the one Android uses. */
class JsonTest {
    @Test fun valuesSurviveARoundTrip() {
        val nested = JSONObject().put("key", "a\"b\\c/d\n\t\u0001é😀").put("yes", true)
        val original = JSONObject().put("small", 7).put("big", 1_800_000_000_000L).put("list", JSONArray().put(nested).put("x"))
            .put("keys", JSONArray(listOf("a", "b"))).put("gone", 1).put("gone", null as Any?)
        val read = JSONObject(original.toString())
        assertEquals(7, read.get("small"))
        assertEquals(1_800_000_000_000L, read.getLong("big"))
        assertFalse(read.has("gone"))
        assertEquals(2, read.getJSONArray("keys").length())
        val item = read.getJSONArray("list").getJSONObject(0)
        assertEquals("a\"b\\c/d\n\t\u0001é😀", item.getString("key"))
        assertEquals(true, item.get("yes"))
        assertFails { read.getJSONArray("list").getJSONObject(1) }
        assertFails { read.getJSONArray("list").getJSONObject(2) }
    }

    @Test fun missingAndWrongValuesUseTheFallback() {
        val json = JSONObject("""{"text":"hello","number":5,"flag":"true","float":2.5}""")
        assertEquals("", json.optString("none"))
        assertEquals("x", json.optString("none", "x"))
        assertEquals("5", json.optString("number"))
        assertEquals(3, json.optInt("text", 3))
        assertEquals(2, json.optInt("float", 3))
        assertEquals(5L, json.optLong("number", 0))
        assertTrue(json.optBoolean("flag", false))
        assertTrue(json.optBoolean("number", true))
        assertFails { json.get("none") }
        assertFails { json.getString("none") }
        assertFails { json.getLong("text") }
        assertFails { json.getJSONArray("text") }
    }

    @Test fun escapesAreRead() = assertEquals("/\b\u000C\r\u00e9\uD83D\uDE00", JSONObject("{\"a\":\"\\/\\b\\f\\r\\u00e9\\uD83D\\uDE00\"} ").getString("a"))

    @Test fun brokenTextIsRefused() {
        for (bad in listOf("", " ", "[]", "{", "{\"a\"", "{\"a\":", "{\"a\":1", "{\"a\":\"b", "{\"a\":\"\\u12\"}", "{\"a\":[1", "{\"a\":}"))
            assertFails { JSONObject(bad) }
    }
}
