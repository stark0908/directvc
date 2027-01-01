package com.directvc.pairing

import com.directvc.crypto.CryptoUtils
import com.directvc.crypto.SoftwareIdentitySigner
import org.junit.Assert.*
import org.junit.Test

class PeerBookTest {
    private fun key() = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)
    private val a = key()
    private val b = key()
    private val c = key()

    private fun storage(preferences: Preferences) = SharedPreferencesAppStorage(preferences.prefs, PairingWriteSession())
    private fun book(storage: AppStorage) = (storage.getPeerBook() as PeerBookRead.Ok).book
    private fun legacy(key: PeerKey?, locked: Boolean, approved: Boolean, code: String?): Map<String, Any> = buildMap {
        key?.let { put("pinned_peer_key", it.encoded) }
        put("pairing_locked", locked)
        put("is_server_approved", approved)
        code?.let { put("pending_approval_code", it) }
    }
    private val legacyKeys = setOf("pinned_peer_key", "pairing_locked", "is_server_approved", "pending_approval_code")

    @Test fun eachChangeLeavesOtherPhonesAlone() {
        val start = PeerBook().paired(a, "11111111").approved(a).paired(b, "22222222")
        assertEquals(listOf("Person 1", "Person 2"), start.peers.map { it.name })
        val first = start.find(a)

        assertEquals(PeerRecord(b, "Person 2", true, null), start.approved(b).find(b))
        assertEquals("Mum", start.renamed(b, "  Mum ")!!.find(b)!!.name)
        val again = start.renamed(b, "Mum")!!.approved(b).paired(b, "33333333")
        assertEquals(PeerRecord(b, "Mum", false, "33333333"), again.find(b)) // keeps its name and place
        for (changed in listOf(start.approved(b), start.renamed(b, "Mum")!!, again, start.removed(b), start.paired(c, null))) {
            assertEquals(first, changed.find(a))
            assertEquals(a, changed.peers.first().key)
        }
        assertEquals(start, start.approved(c))
        assertEquals(start, start.removed(c))
    }

    @Test fun defaultNamesAreNotReused() {
        val book = PeerBook().paired(a, null).paired(b, null).removed(a).paired(c, null)
        assertEquals(listOf("Person 2", "Person 3"), book.peers.map { it.name })
    }

    @Test fun namesAreTrimmedAndLimited() {
        val book = PeerBook().paired(a, null)
        for (bad in listOf("", "   ", "\n\t", "x".repeat(25))) assertNull(book.renamed(a, bad))
        assertEquals("x".repeat(24), book.renamed(a, " " + "x".repeat(24))!!.find(a)!!.name)
        assertEquals("😀".repeat(24), book.renamed(a, "😀".repeat(24))!!.find(a)!!.name)
        assertEquals("Mum at home", book.renamed(a, "Mum \n at  home")!!.find(a)!!.name)
    }

    @Test fun keysAndNamesStayOutOfPrintedValues() {
        val text = PeerBook().paired(a, "12345678").renamed(a, "Mum")!!.toString()
        for (secret in listOf(a.encoded, "Mum", "12345678")) assertFalse(text.contains(secret))
    }

    @Test fun oldRecordsLoadWithoutWritingAndMoveInOneCommit() {
        val cases = mapOf(
            legacy(a, true, true, null) to PeerRecord(a, "Person 1", true, null),
            legacy(a, true, false, "12345678") to PeerRecord(a, "Person 1", false, "12345678"),
            legacy(a, true, false, null) to PeerRecord(a, "Person 1", false, null), // older partial save, still pending
            legacy(a, true, true, "12345678") to PeerRecord(a, "Person 1", true, "12345678")
        )
        for ((old, expected) in cases) {
            val preferences = Preferences(old + mapOf("server_url" to "wss://example.test/ws"))
            val storage = storage(preferences)
            assertEquals(listOf(expected), book(storage).peers)
            assertEquals(0, preferences.edits)

            assertTrue(storage.writePeerBook(book(storage).paired(b, "87654321")))
            assertEquals(1, preferences.commits)
            assertTrue(preferences.disk.keys.none { it in legacyKeys })
            val restarted = storage(Preferences(preferences.disk))
            assertEquals(listOf(expected, PeerRecord(b, "Person 2", false, "87654321")), book(restarted).peers)
            assertEquals("wss://example.test/ws", restarted.getServerUrl())
        }
        assertEquals(PeerBook(), book(storage(Preferences())))
        assertEquals(PeerBook(), book(storage(Preferences(legacy(null, false, false, null)))))
    }

    @Test fun failedMigrationSaveKeepsTheOldRecordOnDisk() {
        val old = legacy(a, true, true, null)
        val preferences = Preferences(old)
        val storage = storage(preferences)
        preferences.succeeds = false
        assertFalse(storage.writePeerBook(book(storage).paired(b, "12345678")))
        assertEquals(old, preferences.disk)
        assertEquals(listOf(a), book(storage(Preferences(preferences.disk))).peers.map { it.key })
        preferences.succeeds = true
        assertTrue(storage.writePeerBook(book(storage)))
        assertEquals(listOf(a, b), book(storage(Preferences(preferences.disk))).peers.map { it.key })
    }

    @Test fun damagedDataIsReportedAndNeverChanged() {
        val good = PeerBookCodec.encode(PeerBook().paired(a, "12345678"))
        val badKey = CryptoUtils.toBase64Url(byteArrayOf(1, 2, 3))
        val one = good.substringAfter("[").substringBeforeLast("]")
        val stored = listOf(
            "", "{", "[]", "{}", good.dropLast(4),
            good.replace("\"version\":1", "\"version\":2"),
            good.replace(a.encoded, badKey), good.replace(a.encoded, "%%%"),
            good.replace("[$one]", "[$one,$one]"),
            good.replace("Person 1", ""), good.replace("Person 1", "x".repeat(25)),
            good.replace("false", "\"false\""), good.replace("12345678", "1234567x"),
            good.replace("\"12345678\"", "12345678")
        ).map { mapOf<String, Any>("peer_book" to it) } + listOf(
            mapOf("peer_book" to true),
            legacy(null, true, true, null), legacy(a, false, true, null), legacy(a, true, false, "123")
        )
        for (values in stored) {
            assertNotEquals("test input must differ from a good value", good, values["peer_book"])
            val preferences = Preferences(values)
            val storage = storage(preferences)
            assertEquals("$values", PeerBookRead.Damaged, storage.getPeerBook())
            assertEquals(PairingRecordStatus.DAMAGED, storage.getPairingRecord().status())
            assertFalse(storage.writePairingRecord(PairingRecord(b.bytes(), true, false, null)))
            assertEquals(values, preferences.memory)
            assertEquals(0, preferences.edits)
        }
    }

    @Test fun existingSinglePhoneCodeCannotDropAnotherPhone() {
        val preferences = Preferences()
        val storage = storage(preferences)
        assertTrue(storage.writePeerBook(PeerBook().paired(a, null).renamed(a, "Mum")!!.paired(b, "12345678")))
        val manager = PairingManager(SoftwareIdentitySigner(), storage)
        assertTrue(manager.saveServerApproval(setOf(a)))
        assertEquals(listOf(PeerRecord(a, "Mum", true, null), PeerRecord(b, "Person 2", false, "12345678")), book(storage).peers)
    }

    @Test fun invalidBooksAreRefusedBeforeWriting() {
        val preferences = Preferences()
        val twice = PeerBook().paired(a, null).let { PeerBook(it.peers + it.peers) }
        for (storage in listOf(storage(preferences), InMemoryAppStorage())) {
            assertThrows(IllegalArgumentException::class.java) { storage.writePeerBook(twice) }
            assertEquals(PeerBook(), book(storage))
        }
        assertEquals(0, preferences.edits)
    }

    @Test fun clearingRemovesEveryPhoneInOldAndNewFormats() {
        for (values in listOf(legacy(a, true, true, null),
            mapOf<String, Any>("peer_book" to PeerBookCodec.encode(PeerBook().paired(a, null).paired(b, null))))) {
            val preferences = Preferences(values + mapOf("call_attempt_id" to "old-call"))
            assertTrue(storage(preferences).clearPairingRecord())
            val restarted = storage(Preferences(preferences.disk))
            assertEquals(PeerBook(), book(restarted))
            assertNull(restarted.getCallAttempt())
        }
    }
}
