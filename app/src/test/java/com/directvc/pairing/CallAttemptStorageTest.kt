package com.directvc.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallAttemptStorageTest {
    @Test
    fun interruptedAttemptIsStoredAndClearsOnCleanEnd() {
        val storage = InMemoryAppStorage()
        storage.setCallAttemptId("attempt-1")

        assertEquals("attempt-1", storage.getCallAttemptId())

        storage.setCallAttemptId(null)
        assertNull(storage.getCallAttemptId())
    }

    @Test
    fun clearingPairingAlsoClearsInterruptedAttempt() {
        val storage = InMemoryAppStorage()
        storage.setCallAttemptId("attempt-1")

        storage.clearPinnedPeer()

        assertNull(storage.getCallAttemptId())
    }
}
