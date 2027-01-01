package com.directvc.net

import com.directvc.testing.assertFalse
import com.directvc.testing.assertTrue
import kotlin.test.Test

class ServerAddressTest {
    @Test fun acceptsSecureAddressesWithAHost() {
        for (good in listOf("wss://example.com/ws", " wss://example.com ", "WSS://EXAMPLE.com:8443/ws?x=1", "wss://192.0.2.1:443/ws",
            "wss://[2001:db8::1]:8787/ws", "wss://laptop.tail1234.ts.net/ws")) assertTrue(good, ServerAddress.isValid(good))
    }

    @Test fun rejectsAnythingElse() {
        for (bad in listOf(null, "", "   ", "example.com", "ws://example.com/ws", "https://example.com", "wss://", "wss:///ws",
            "wss://:443/ws", "wss://a b/ws", "wss://example.com:0/ws", "wss://example.com:99999/ws", "wss://example.com:12x/ws",
            "wss://[zz]/ws")) assertFalse("$bad", ServerAddress.isValid(bad))
    }
}
