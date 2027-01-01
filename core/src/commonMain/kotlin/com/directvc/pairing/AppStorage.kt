package com.directvc.pairing

import com.directvc.call.CallAttempt
import com.directvc.media.VideoQualityMode

interface AppStorage {
    val pairingWriteSession: PairingWriteSession
    fun getPeerBook(): PeerBookRead
    fun writePeerBook(book: PeerBook): Boolean

    // Single-phone view of the book, for code that has not moved to it yet.
    fun getPairingRecord(): PairingRecord = getPeerBook().firstRecord()
    fun writePairingRecord(record: PairingRecord): Boolean
    fun clearPairingRecord(): Boolean
    fun getPinnedPeerKey(): ByteArray?
    fun isPairingLocked(): Boolean
    fun isServerApproved(): Boolean
    fun getPendingApprovalCode(): String?
    fun getServerUrl(): String
    fun setServerUrl(url: String)
    fun getVideoQualityMode(): VideoQualityMode
    fun setVideoQualityMode(mode: VideoQualityMode)
    fun getCallAttempt(): CallAttempt?
    fun setCallAttempt(attempt: CallAttempt?)
    fun clearPinnedPeer()
    fun clearAll(): Boolean
}
