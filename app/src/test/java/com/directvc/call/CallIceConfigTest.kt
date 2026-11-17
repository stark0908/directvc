package com.directvc.call

import org.junit.Assert.assertEquals
import org.junit.Test

class CallIceConfigTest {
    @Test fun callUsesTheShorterIceReceivingTimeout() {
        val config = createCallIceConfig(emptyList())
        assertEquals(2_500, config.iceConnectionReceivingTimeout)
    }
}
