package com.directvc.pairing

import com.directvc.call.CallAttempt
import com.directvc.media.VideoQualityMode

/**
 * In-memory storage for unit tests.
 */
class InMemoryAppStorage(
    private var serverUrl: String = ""
) : AppStorage {
    override val pairingWriteSession = PairingWriteSession()
    private var pinnedKey: ByteArray? = null
    private var locked: Boolean = false
    private var approved: Boolean = false
    private var pendingCode: String? = null
    private var book: PeerBook? = null
    private var videoQualityMode = VideoQualityMode.SD
    private var callAttempt: CallAttempt? = null

    override fun getPeerBook(): PeerBookRead = book?.let { PeerBookRead.Ok(it) }
        ?: PeerBookCodec.fromSingleRecord(getPairingRecord())

    override fun writePeerBook(book: PeerBook): Boolean {
        require(book.isValid()) { "Invalid phone list" }
        this.book = book
        if (callAttempt?.let { book.find(it.peer) } == null) callAttempt = null
        val first = PeerBookRead.Ok(book).firstRecord()
        pinnedKey = first.pinnedPeerKey
        locked = first.locked
        approved = first.approved
        pendingCode = first.pendingCode
        return true
    }

    // Raw fields, so tests can also hold damaged records.
    override fun getPairingRecord() = PairingRecord(pinnedKey, locked, approved, pendingCode)

    override fun writePairingRecord(record: PairingRecord): Boolean {
        book = null
        pinnedKey = record.pinnedPeerKey?.copyOf()
        locked = record.locked
        approved = record.approved
        pendingCode = record.pendingCode
        return true
    }

    override fun clearPairingRecord(): Boolean {
        clearPinnedPeer()
        return true
    }

    override fun getPinnedPeerKey(): ByteArray? = pinnedKey
    fun setPinnedPeerKey(key: ByteArray) { book = null; pinnedKey = key }
    override fun isPairingLocked(): Boolean = locked
    fun setPairingLocked(locked: Boolean) { book = null; this.locked = locked }
    override fun isServerApproved(): Boolean = approved
    fun setServerApproved(approved: Boolean) { book = null; this.approved = approved }
    override fun getPendingApprovalCode(): String? = pendingCode
    fun setPendingApprovalCode(code: String?) { book = null; this.pendingCode = code }
    override fun getServerUrl(): String = serverUrl
    override fun setServerUrl(url: String) { serverUrl = url }
    override fun getVideoQualityMode(): VideoQualityMode = videoQualityMode
    override fun setVideoQualityMode(mode: VideoQualityMode) { videoQualityMode = mode }
    override fun getCallAttempt(): CallAttempt? = callAttempt
    override fun setCallAttempt(attempt: CallAttempt?) { callAttempt = attempt }
    override fun clearPinnedPeer() {
        book = null
        pinnedKey = null
        locked = false
        approved = false
        pendingCode = null
        callAttempt = null
    }
    override fun clearAll(): Boolean {
        book = null
        pinnedKey = null
        locked = false
        approved = false
        pendingCode = null
        serverUrl = ""
        videoQualityMode = VideoQualityMode.SD
        callAttempt = null
        return true
    }
}
