package com.directvc.linux

import com.directvc.call.CallAttempt
import com.directvc.common.typeName
import com.directvc.crypto.CryptoUtils
import com.directvc.json.JSONObject
import com.directvc.log.DeviceLog
import com.directvc.media.VideoQualityMode
import com.directvc.pairing.AppStorage
import com.directvc.pairing.PairingRecord
import com.directvc.pairing.PairingWriteSession
import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerBookCodec
import com.directvc.pairing.PeerBookRead
import com.directvc.pairing.PeerKey
import com.directvc.pairing.firstRecord
import com.directvc.pairing.withRecord

/**
 * Saved phones and settings in [folder]. The phones have a file of their own, so a problem
 * with a setting can never lose them.
 */
class FileStorage(private val folder: String) : AppStorage {
    override val pairingWriteSession = PairingWriteSession()
    private val phones = "$folder/phones.json"
    private val settingsFile = "$folder/settings.json"
    private val settings: JSONObject = try {
        Files.read(settingsFile)?.let { JSONObject(it) } ?: JSONObject()
    } catch (e: Exception) {
        DeviceLog.logError("Settings", e.typeName)
        JSONObject()
    }

    private var book: PeerBookRead.Ok? = null // once read, the file is not read again; a failure may pass

    override fun getPeerBook(): PeerBookRead = book ?: readBook().also { book = it as? PeerBookRead.Ok }

    private fun readBook(): PeerBookRead = try {
        Files.read(phones)?.let { PeerBookCodec.decode(it) } ?: PeerBookRead.Ok(PeerBook())
    } catch (e: Exception) {
        DeviceLog.logError("PairingStorage", e.typeName)
        PeerBookRead.Damaged
    }

    override fun writePeerBook(book: PeerBook): Boolean {
        require(book.isValid()) { "Invalid phone list" }
        if (!Files.replace(phones, PeerBookCodec.encode(book))) return false
        this.book = PeerBookRead.Ok(book)
        if (getCallAttempt()?.let { book.find(it.peer) } == null) setCallAttempt(null)
        return true
    }

    override fun writePairingRecord(record: PairingRecord): Boolean {
        val current = getPeerBook() as? PeerBookRead.Ok ?: return false
        return writePeerBook(current.book.withRecord(record))
    }

    override fun clearPairingRecord(): Boolean = writePeerBook(PeerBook())
    override fun clearPinnedPeer() { clearPairingRecord() }
    override fun getPinnedPeerKey(): ByteArray? = getPeerBook().firstRecord().pinnedPeerKey
    override fun isPairingLocked(): Boolean = getPeerBook().firstRecord().locked
    override fun isServerApproved(): Boolean = getPeerBook().firstRecord().approved
    override fun getPendingApprovalCode(): String? = getPeerBook().firstRecord().pendingCode

    override fun getServerUrl(): String = settings.optString(SERVER)
    override fun setServerUrl(url: String) = change { put(SERVER, url) }

    override fun getVideoQualityMode(): VideoQualityMode =
        VideoQualityMode.values().firstOrNull { it.name == settings.optString(QUALITY) } ?: VideoQualityMode.SD
    override fun setVideoQualityMode(mode: VideoQualityMode) = change { put(QUALITY, mode.name) }

    override fun getCallAttempt(): CallAttempt? {
        val id = settings.optString(CALL)
        val peer = settings.optString(CALL_PEER)
        return if (id.isEmpty() || peer.isEmpty()) null
            else try { CallAttempt(PeerKey.of(CryptoUtils.fromBase64Url(peer)), id) } catch (_: Exception) { null }
    }

    override fun setCallAttempt(attempt: CallAttempt?) {
        if (attempt == null && !settings.has(CALL)) return
        change {
            if (attempt == null) { remove(CALL); remove(CALL_PEER) }
            else put(CALL, attempt.callId).put(CALL_PEER, attempt.peer.encoded)
        }
    }

    override fun clearAll(): Boolean {
        settings.names.forEach { settings.remove(it) }
        val phonesGone = Files.delete(phones)
        book = null
        return Files.delete(settingsFile) && phonesGone
    }

    private fun change(edit: JSONObject.() -> Unit) {
        settings.edit()
        if (!Files.replace(settingsFile, settings.toString())) DeviceLog.logError("Settings", "WriteFailed")
    }

    private companion object {
        const val SERVER = "server"
        const val QUALITY = "video_quality"
        const val CALL = "call"
        const val CALL_PEER = "call_peer"
    }
}
