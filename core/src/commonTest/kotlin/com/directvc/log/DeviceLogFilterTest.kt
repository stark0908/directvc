package com.directvc.log

import com.directvc.testing.*
import kotlin.test.AfterTest
import kotlin.test.Test

class DeviceLogFilterTest {
    private val lines = mutableListOf<String>()

    init { DeviceLog.sink = LogSink { event, details, _ -> lines += "$event $details" } }

    @AfterTest fun detach() { DeviceLog.sink = null }

    @Test fun privateDataNeverReachesTheStorage() {
        val secrets = listOf("wss://example.test/ws?x=1", "192.168.1.20", "fe80:0:0:0:1:2:3:4", "12345678",
            "a=candidate", "M=VIDEO", "A".repeat(43))
        for (secret in secrets) DeviceLog.logError("Test", "before $secret after")
        assertEquals(secrets.size, lines.size)
        secrets.zip(lines).forEach { (secret, line) ->
            assertFalse(line, line.contains(secret))
            assertTrue(line, line.contains("before [REDACTED_") && line.endsWith(" after"))
        }
    }

    @Test fun transitionsKeepOnlyPlainTags() {
        DeviceLog.clearTransitions()
        DeviceLog.logTransition("CALL", "IDLE", "secret text", "SETUP", "id/../x", listOf("Ring"))
        assertEquals(listOf("CALL | IDLE > UNKNOWN > SETUP | Ring | NONE"), DeviceLog.transitionHistory())
        repeat(250) { DeviceLog.logTransition("CALL", "A", "B", "C", "$it", emptyList()) }
        assertEquals(200, DeviceLog.transitionHistory().size)
        DeviceLog.clearTransitions()
    }
}
