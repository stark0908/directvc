package com.directvc.pairing

import com.directvc.call.CallAttempt
import com.directvc.crypto.SoftwareIdentitySigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallAttemptStorageTest {
    private val a = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)
    private val b = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)
    private val book = PeerBook().paired(a, null).paired(b, null)
    private fun storages() = listOf(InMemoryAppStorage(), SharedPreferencesAppStorage(Preferences().prefs, PairingWriteSession()))
        .onEach { it.writePeerBook(book) }

    @Test fun interruptedAttemptIsStoredWithItsPhoneAndClearsOnCleanEnd() {
        for (storage in storages()) {
            storage.setCallAttempt(CallAttempt(b, "attempt-1"))
            assertEquals(CallAttempt(b, "attempt-1"), storage.getCallAttempt())
            storage.setCallAttempt(null)
            assertNull(storage.getCallAttempt())
        }
    }

    @Test fun removingAPhoneForgetsOnlyItsOwnInterruptedAttempt() {
        for (storage in storages()) {
            storage.setCallAttempt(CallAttempt(b, "attempt-1"))
            storage.writePeerBook(book.renamed(b, "Mum")!!.removed(a))
            assertEquals(CallAttempt(b, "attempt-1"), storage.getCallAttempt())
            storage.writePeerBook(PeerBook().paired(a, null))
            storage.writePeerBook(book)
            assertNull(storage.getCallAttempt())
            storage.setCallAttempt(CallAttempt(b, "attempt-1"))
            storage.clearPinnedPeer()
            assertNull(storage.getCallAttempt())
        }
    }

    @Test fun anAttemptSavedByAnOlderVersionNamesNoPhoneAndIsIgnored() {
        val storage = SharedPreferencesAppStorage(Preferences(mapOf("call_attempt_id" to "old")).prefs, PairingWriteSession())
        assertNull(storage.getCallAttempt())
    }
}
