package com.directvc.pairing

import android.content.SharedPreferences
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.media.VideoQualityMode
import com.directvc.ui.UiState
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class PairingPersistenceTest {
    /** Models commit failure after preference memory has changed, with separate disk data. */
    private class Preferences(initial: Map<String, Any> = emptyMap()) {
        val memory = initial.toMutableMap()
        val disk = initial.toMutableMap()
        var succeeds = true
        var commits = 0
        var applies = 0
        var edits = 0

        val prefs = proxy(SharedPreferences::class.java) { name, args ->
            when (name) {
                "getString", "getBoolean" -> memory[args[0]] ?: args[1]
                "edit" -> {
                    edits++
                    val changes = mutableMapOf<String, Any?>()
                    var clear = false
                    lateinit var editor: SharedPreferences.Editor
                    editor = proxy(SharedPreferences.Editor::class.java) { method, values ->
                        when (method) {
                            "putString", "putBoolean" -> { changes[values[0] as String] = values[1]; editor }
                            "remove" -> { changes[values[0] as String] = null; editor }
                            "clear" -> { clear = true; editor }
                            "commit", "apply" -> {
                                if (clear) memory.clear()
                                changes.forEach { (key, value) ->
                                    if (value == null) memory.remove(key) else memory[key] = value
                                }
                                if (method == "apply") applies++ else commits++
                                if (succeeds) { disk.clear(); disk.putAll(memory) }
                                if (method == "commit") succeeds else null
                            }
                            else -> error("Unexpected editor method: $method")
                        }
                    }
                    editor
                }
                else -> error("Unexpected preferences method: $name")
            }
        }

        private fun <T : Any> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                call(method.name, args ?: emptyArray())
            })!!
    }

    private class Phone(val preferences: Preferences = Preferences()) {
        val session = PairingWriteSession()
        val storage = SharedPreferencesAppStorage(preferences.prefs, session)
        val signer = SoftwareIdentitySigner()
        val manager = PairingManager(signer, storage)
        val controller = PairingConnectionController(manager, storage)

        fun confirm(): String {
            val peer = PairingManager(SoftwareIdentitySigner(), InMemoryAppStorage())
            val localCommit = manager.startPairing()
            val peerCommit = peer.startPairing()
            val localReveal = manager.onPeerCommitmentReceived(peerCommit)
            val peerReveal = peer.onPeerCommitmentReceived(localCommit)
            val code = manager.onPeerRevealReceived(peerReveal.first, peerReveal.second)
            peer.onPeerRevealReceived(localReveal.first, localReveal.second)
            manager.userConfirmedMatch()
            return code
        }
    }

    @Test fun completionAndApprovalEachUseOneCommitWithoutChangingSettings() {
        val phone = Phone(Preferences(mapOf("server_url" to "wss://example.test/ws", "hd_video_enabled" to true)))
        val code = phone.confirm()
        assertEquals(UiState.Pairing.AwaitingApproval(code), phone.controller.onPairingDone())
        assertEquals(1, phone.preferences.edits)
        assertEquals(1, phone.preferences.commits)
        assertTrue(phone.storage.isPairingLocked())
        assertNotNull(phone.storage.getPinnedPeerKey())
        assertFalse(phone.storage.isServerApproved())
        assertEquals(code, phone.storage.getPendingApprovalCode())

        assertNull(phone.controller.onAuthenticated("call"))
        assertEquals(2, phone.preferences.edits)
        assertEquals(2, phone.preferences.commits)
        assertEquals(0, phone.preferences.applies)
        assertTrue(phone.storage.isServerApproved())
        assertNull(phone.storage.getPendingApprovalCode())
        assertEquals("wss://example.test/ws", phone.storage.getServerUrl())
        assertEquals(VideoQualityMode.FHD, phone.storage.getVideoQualityMode())
        assertEquals(phone.preferences.memory, phone.preferences.disk)
    }

    @Test fun qualityPreferenceReadsLegacyValuesAndPersistsTheNewChoice() {
        assertEquals(VideoQualityMode.SD, Phone().storage.getVideoQualityMode())
        assertEquals(VideoQualityMode.SD, Phone(Preferences(mapOf("hd_video_enabled" to false))).storage.getVideoQualityMode())

        val preferences = Preferences(mapOf("hd_video_enabled" to true))
        val storage = Phone(preferences).storage
        assertEquals(VideoQualityMode.FHD, storage.getVideoQualityMode())
        for (mode in VideoQualityMode.values()) {
            storage.setVideoQualityMode(mode)
            assertEquals(mode, Phone(Preferences(preferences.disk)).storage.getVideoQualityMode())
        }
        assertFalse(preferences.disk.containsKey("hd_video_enabled"))
    }

    @Test fun failedCompletionBlocksApprovalAndRetryReusesVerifiedDataAfterCancellation() {
        val phone = Phone()
        val code = phone.confirm()
        val peerKey = phone.manager.peerPublicKey!!.copyOf()
        phone.preferences.succeeds = false
        assertEquals(UiState.Pairing.SaveFailed, phone.controller.onPairingDone())
        assertTrue(phone.storage.isPairingLocked()) // commit failure changed preference memory
        assertFalse(phone.manager.isPairedAndLocked())
        assertNull(phone.controller.pendingApproval())
        assertEquals(UiState.Pairing.SaveFailed, phone.controller.onAuthenticated("call"))
        assertEquals(1, phone.preferences.commits)
        assertThrows(IllegalStateException::class.java) { phone.manager.startPairing() }
        assertFalse(phone.manager.resetPairing())
        phone.manager.peerPublicKey!!.fill(0) // retry owns a snapshot, not mutable protocol data
        phone.controller.cancelPairing("Back") {}
        assertNull(phone.manager.derivedCode)
        assertNull(phone.manager.retrySave())
        assertTrue(phone.manager.hasSaveFailure())

        phone.preferences.succeeds = true
        assertTrue(phone.manager.retrySave() is PairingWrite.Save)
        assertTrue(phone.manager.isPairedAndLocked())
        assertArrayEquals(peerKey, phone.storage.getPinnedPeerKey())
        assertEquals(code, phone.storage.getPendingApprovalCode())
        assertFalse(phone.storage.isServerApproved())
        assertNull(phone.manager.retrySave()) // repeated taps cannot repeat the write
    }

    @Test fun failedApprovalCannotAuthorizeCallsAndCanBeRetriedAtomically() {
        val phone = Phone()
        phone.confirm()
        phone.controller.onPairingDone()
        phone.preferences.succeeds = false
        assertEquals(UiState.Pairing.SaveFailed, phone.controller.onAuthenticated("call"))
        assertTrue(phone.storage.isServerApproved()) // raw preference memory is not authority
        assertFalse(phone.manager.isPairedAndLocked())
        assertNull(phone.controller.pendingApproval())
        phone.preferences.succeeds = true
        assertTrue(phone.manager.retrySave() is PairingWrite.Save)
        assertTrue(phone.manager.isPairedAndLocked())
        assertTrue(phone.storage.isServerApproved())
        assertNull(phone.storage.getPendingApprovalCode())
    }

    @Test fun failedClearBlocksNewAttemptEvenWhenPreferenceMemoryLooksUnpaired() {
        val phone = Phone()
        phone.confirm()
        phone.controller.onPairingDone()
        phone.storage.setCallAttemptId("old-call")
        phone.preferences.succeeds = false
        assertFalse(phone.manager.resetPairing())
        assertNull(phone.storage.getPinnedPeerKey())
        assertThrows(IllegalStateException::class.java) { phone.manager.startPairing() }
        assertEquals(PairingWrite.Clear, phone.session.pending)
        assertNull(phone.manager.retrySave())
        phone.preferences.succeeds = true
        assertEquals(PairingWrite.Clear, phone.manager.retrySave())
        assertNull(phone.storage.getCallAttemptId())
        assertFalse(phone.storage.isPairingLocked())
        phone.manager.startPairing()
        assertEquals(PairingState.AWAITING_PEER_COMMIT, phone.manager.state)
    }

    @Test fun recreationKeepsFenceAndCandidateWhileProcessRestartReadsOnlyDisk() {
        val phone = Phone()
        val code = phone.confirm()
        phone.preferences.succeeds = false
        phone.controller.onPairingDone()
        val recreated = PairingManager(phone.signer,
            SharedPreferencesAppStorage(phone.preferences.prefs, phone.session))
        assertTrue(recreated.hasSaveFailure())
        assertFalse(recreated.isPairedAndLocked())
        val restarted = Phone(Preferences(phone.preferences.disk))
        assertFalse(restarted.manager.hasSaveFailure())
        assertFalse(restarted.manager.isPairedAndLocked())
        assertNull(restarted.manager.retrySave())

        phone.preferences.succeeds = true
        recreated.retrySave()
        val savedRestart = Phone(Preferences(phone.preferences.disk))
        assertTrue(savedRestart.manager.isPairedAndLocked())
        assertEquals(UiState.Pairing.AwaitingApproval(code), savedRestart.controller.pendingApproval())
    }

    @Test fun legacyPendingCodeVariantsRemainUsableAndRecheckAuthorization() {
        for (approved in listOf(false, true)) {
            val phone = Phone()
            phone.storage.writePairingRecord(PairingRecord(
                SoftwareIdentitySigner().publicKeyDer, true, approved, if (approved) "12345678" else null
            ))
            assertTrue(phone.manager.isPairedAndLocked())
            if (!approved) assertEquals(UiState.Pairing.AwaitingApproval(""), phone.controller.pendingApproval())
            assertNull(phone.controller.onAuthenticated("call"))
            assertTrue(phone.storage.isServerApproved())
            assertNull(phone.storage.getPendingApprovalCode())
        }
    }

    @Test fun restartAcceptsCompleteRecordEvenIfFailedCommitReachedDisk() {
        val phone = Phone()
        val code = phone.confirm()
        phone.preferences.succeeds = false
        phone.controller.onPairingDone()
        phone.preferences.disk.putAll(phone.preferences.memory)
        assertFalse(phone.manager.isPairedAndLocked())
        val restarted = Phone(Preferences(phone.preferences.disk))
        assertTrue(restarted.manager.isPairedAndLocked())
        assertEquals(UiState.Pairing.AwaitingApproval(code), restarted.controller.pendingApproval())
        assertNull(restarted.manager.retrySave())
    }

    @Test fun commitExceptionRetainsFenceAndRetryCandidate() {
        val session = PairingWriteSession()
        assertFalse(session.persist(PairingWrite.Clear) { throw IllegalStateException("Storage unavailable") })
        assertEquals(PairingWrite.Clear, session.pending)
        assertTrue(session.persist(session.pending!!) { true })
        assertNull(session.pending)
    }

    @Test fun malformedStoredValuesAreDamagedWithoutMutatingPreferences() {
        for (values in listOf(
            mapOf("pinned_peer_key" to "%%%"),
            mapOf("pairing_locked" to "true"),
            mapOf("is_server_approved" to "true"),
            mapOf("pending_approval_code" to true)
        )) {
            val phone = Phone(Preferences(values))
            assertEquals(UiState.Pairing.DamagedRecord, phone.controller.blockingState())
            assertFalse(phone.manager.isPairedAndLocked())
            assertEquals(values, phone.preferences.memory)
            assertEquals(0, phone.preferences.edits)
            assertThrows(IllegalStateException::class.java) { phone.manager.startPairing() }
        }
    }

    @Test fun failedAuthorizedResetDoesNotDeleteIdentityAndRetryClearsBeforeDeleting() {
        val phone = Phone()
        phone.confirm()
        phone.controller.onPairingDone()
        phone.controller.onAuthenticated("call")
        phone.storage.setServerUrl("wss://example.test/ws")
        assertTrue(phone.controller.beginReset())
        phone.preferences.succeeds = false
        assertFalse(phone.controller.completeReset(confirmed = true))
        assertTrue(phone.signer.hasKey())
        assertEquals(PairingWrite.ResetIdentity, phone.session.pending)
        assertFalse(phone.manager.isPairedAndLocked())
        assertEquals(UiState.Pairing.SaveFailed, phone.controller.blockingState())
        assertFalse(phone.controller.beginReset())

        val recreated = PairingManager(phone.signer,
            SharedPreferencesAppStorage(phone.preferences.prefs, phone.session))
        assertNull(recreated.retrySave())
        assertTrue(phone.signer.hasKey())
        phone.preferences.succeeds = true
        assertEquals(PairingWrite.ResetIdentity, recreated.retrySave())
        assertFalse(phone.signer.hasKey())
        assertTrue(phone.preferences.disk.isEmpty())
        assertEquals(PairingRecordStatus.UNPAIRED, recreated.recordStatus())
        assertNull(recreated.retrySave())
    }
}
