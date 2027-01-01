@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.linux

import com.directvc.call.CallAttempt
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.media.VideoQualityMode
import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerBookRead
import com.directvc.pairing.PeerKey
import com.directvc.testing.*
import kotlin.test.Test
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.chmod
import platform.posix.stat

class LinuxStorageTest {
    private fun newKey() = PeerKey.of(SoftwareIdentitySigner().publicKeyDer)

    @Test fun phonesAndSettingsSurviveARestart() = inFolder { folder ->
        val key = newKey()
        FileStorage(folder).apply {
            assertTrue(writePeerBook(PeerBook().paired(key, "12345678")))
            setServerUrl("wss://example.com/ws")
            setVideoQualityMode(VideoQualityMode.FHD)
            setCallAttempt(CallAttempt(key, "call-1"))
        }
        FileStorage(folder).apply {
            assertEquals("12345678", (getPeerBook() as PeerBookRead.Ok).book.find(key)!!.pendingCode)
            assertEquals("wss://example.com/ws", getServerUrl())
            assertEquals(VideoQualityMode.FHD, getVideoQualityMode())
            assertEquals(CallAttempt(key, "call-1"), getCallAttempt())
            // A removed phone takes its unfinished call with it.
            assertTrue(writePeerBook(PeerBook()))
            assertNull(getCallAttempt())
        }
    }

    @Test fun damagedPhonesAreReportedAndNeverSeenAsNone() = inFolder { folder ->
        assertTrue(Files.replace("$folder/phones.json", "{\"version\":1,\"peers\":["))
        assertEquals(PeerBookRead.Damaged, FileStorage(folder).getPeerBook())
        assertEquals(0, chmod("$folder/phones.json", 0u))
        assertEquals(PeerBookRead.Damaged, FileStorage(folder).getPeerBook())
    }

    @Test fun phonesAreReadAgainAfterAFailure() = inFolder { folder ->
        val key = newKey()
        assertTrue(FileStorage(folder).writePeerBook(PeerBook().paired(key, null)))
        val storage = FileStorage(folder)
        chmod("$folder/phones.json", 0u)
        assertEquals(PeerBookRead.Damaged, storage.getPeerBook())
        chmod("$folder/phones.json", 384u)
        assertNotNull((storage.getPeerBook() as PeerBookRead.Ok).book.find(key))
    }

    @Test fun damagedSettingsDoNotTouchThePhones() = inFolder { folder ->
        val key = newKey()
        assertTrue(FileStorage(folder).writePeerBook(PeerBook().paired(key, null)))
        assertTrue(Files.replace("$folder/settings.json", "not json"))
        FileStorage(folder).apply {
            assertEquals("", getServerUrl())
            setServerUrl("wss://example.com")
            assertNotNull((getPeerBook() as PeerBookRead.Ok).book.find(key))
        }
        assertEquals("wss://example.com", FileStorage(folder).getServerUrl())
    }

    @Test fun aFailedWriteKeepsTheOldPhones() = inFolder { folder ->
        val storage = FileStorage(folder)
        val key = newKey()
        assertTrue(storage.writePeerBook(PeerBook().paired(key, null)))
        assertEquals(0, chmod(folder, 320u)) // read and enter only
        assertFalse(storage.writePeerBook(PeerBook()))
        assertNotNull((storage.getPeerBook() as PeerBookRead.Ok).book.find(key))
        assertNotNull((FileStorage(folder).getPeerBook() as PeerBookRead.Ok).book.find(key))
    }

    @Test fun onlyTheUserCanReadTheFiles() = inFolder { folder ->
        FileStorage(folder).setServerUrl("wss://example.com")
        memScoped {
            val info = alloc<stat>()
            assertEquals(0, stat("$folder/settings.json", info.ptr))
            assertEquals(384u, info.st_mode and 511u)
            assertEquals(0, stat(folder, info.ptr))
            assertEquals(448u, info.st_mode and 511u)
        }
    }

    @Test fun logKeepsTwoFilesOfLimitedSize() = inFolder { folder ->
        val log = FileLog(folder, debug = false, limit = 1000)
        repeat(100) { log.write("TEST", "line=$it", true) }
        val current = Files.read("$folder/directvc.log")!!
        val previous = Files.read("$folder/directvc.log.1")!!
        assertTrue(current.length <= 1000 && previous.length <= 1000)
        assertTrue(current.trim().endsWith("line=99"))
        log.clear()
        assertNull(Files.read("$folder/directvc.log"))
        assertNull(Files.read("$folder/directvc.log.1"))
    }

    @Test fun logTimesAreIsoDates() {
        assertEquals("1970-01-01T00:00:00.000Z", FileLog.utc(0))
        assertEquals("2024-02-29T23:59:59.999Z", FileLog.utc(1_709_251_199_999))
        assertEquals("2027-01-01T12:30:05.007Z", FileLog.utc(1_798_806_605_007))
    }

    private class Keyring(var text: String? = null) : SecretStore {
        var locked = false
        override fun load(): String? = if (locked) throw IllegalStateException("locked") else text
        override fun save(text: String) = !locked.also { if (!it) this.text = text }
        override fun delete() = !locked.also { if (!it) text = null }
    }

    @Test fun identityKeyIsMadeOnceAndLoadedAgain() {
        val keyring = Keyring()
        val first = KeyringSigner(keyring)
        assertFalse(first.hasKey())
        assertTrue(first.createKeyIfNeeded())
        assertFalse(first.createKeyIfNeeded())
        val again = KeyringSigner(keyring)
        assertTrue(again.hasKey())
        assertArrayEquals(first.publicKeyDer, again.publicKeyDer)
        val data = "hello".encodeToByteArray()
        assertTrue(com.directvc.crypto.Primitives.verifyEcdsa(first.publicKeyDer, data, again.sign(data)))
        again.deleteKey()
        assertFalse(again.hasKey())
    }

    @Test fun aLockedOrDamagedKeyringNeverLeadsToANewKey() {
        val keyring = Keyring()
        KeyringSigner(keyring).createKeyIfNeeded()
        val saved = keyring.text!!
        keyring.locked = true
        assertThrows<IllegalStateException> { KeyringSigner(keyring).hasKey() }
        assertThrows<IllegalStateException> { KeyringSigner(keyring).createKeyIfNeeded() }
        keyring.locked = false
        assertEquals(saved, keyring.text)
        val other = Keyring().also { KeyringSigner(it).createKeyIfNeeded() }.text!!
        keyring.text = saved.substringBeforeLast('.') + "." + other.substringAfterLast('.')
        assertThrows<IllegalStateException> { KeyringSigner(keyring).hasKey() }
    }
}
