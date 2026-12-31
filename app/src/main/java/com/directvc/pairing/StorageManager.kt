package com.directvc.pairing

import android.content.Context
import android.content.SharedPreferences
import com.directvc.crypto.CryptoUtils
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
    fun getCallAttemptId(): String?
    fun setCallAttemptId(callId: String?)
    fun clearPinnedPeer()
    fun clearAll(): Boolean
}

class SharedPreferencesAppStorage internal constructor(
    private val prefs: SharedPreferences,
    override val pairingWriteSession: PairingWriteSession
) : AppStorage {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), processPairingWrites
    )

    companion object {
        private val processPairingWrites = PairingWriteSession()
        private const val PREFS_NAME = "directvc_secure_prefs"
        private const val KEY_PEER_BOOK = "peer_book"
        // Read only to migrate an install from before 2.2.
        private const val KEY_PINNED_PEER = "pinned_peer_key"
        private const val KEY_PAIRING_LOCKED = "pairing_locked"
        private const val KEY_SERVER_APPROVED = "is_server_approved"
        private const val KEY_PENDING_APPROVAL_CODE = "pending_approval_code"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_HD_VIDEO_ENABLED = "hd_video_enabled"
        private const val KEY_VIDEO_QUALITY_MODE = "video_quality_mode"
        private const val KEY_CALL_ATTEMPT_ID = "call_attempt_id"
        private const val DEFAULT_SERVER_URL = ""
    }

    /** Reading never writes. An older install moves to the new format with its next save. */
    override fun getPeerBook(): PeerBookRead = try {
        prefs.getString(KEY_PEER_BOOK, null)?.let { PeerBookCodec.decode(it) }
            ?: PeerBookCodec.fromSingleRecord(PairingRecord(
                prefs.getString(KEY_PINNED_PEER, null)?.let { CryptoUtils.fromBase64Url(it) },
                prefs.getBoolean(KEY_PAIRING_LOCKED, false),
                prefs.getBoolean(KEY_SERVER_APPROVED, false),
                prefs.getString(KEY_PENDING_APPROVAL_CODE, null)
            ))
    } catch (e: Exception) {
        com.directvc.log.DeviceLog.logError("PairingStorage", e.javaClass.simpleName)
        PeerBookRead.Damaged
    }

    override fun writePeerBook(book: PeerBook): Boolean {
        require(book.isValid()) { "Invalid phone list" }
        return prefs.edit().putBook(book).commit()
    }

    /** The new value and the removal of the old fields always travel in the same write. */
    private fun SharedPreferences.Editor.putBook(book: PeerBook): SharedPreferences.Editor = this
        .putString(KEY_PEER_BOOK, PeerBookCodec.encode(book))
        .remove(KEY_PINNED_PEER)
        .remove(KEY_PAIRING_LOCKED)
        .remove(KEY_SERVER_APPROVED)
        .remove(KEY_PENDING_APPROVAL_CODE)

    override fun writePairingRecord(record: PairingRecord): Boolean {
        val current = getPeerBook() as? PeerBookRead.Ok ?: return false
        return writePeerBook(current.book.withRecord(record))
    }

    override fun clearPairingRecord(): Boolean =
        prefs.edit().putBook(PeerBook()).remove(KEY_CALL_ATTEMPT_ID).commit()

    override fun getPinnedPeerKey(): ByteArray? = getPairingRecord().pinnedPeerKey

    override fun isPairingLocked(): Boolean = getPairingRecord().locked

    override fun isServerApproved(): Boolean = getPairingRecord().approved

    override fun getPendingApprovalCode(): String? = getPairingRecord().pendingCode

    override fun getServerUrl(): String {
        return prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
    }

    override fun setServerUrl(url: String) {
        prefs.edit().putString(KEY_SERVER_URL, url).apply()
    }

    override fun getVideoQualityMode(): VideoQualityMode {
        val saved = prefs.getString(KEY_VIDEO_QUALITY_MODE, null)
        if (saved != null) return VideoQualityMode.values().firstOrNull { it.name == saved } ?: VideoQualityMode.SD
        return if (prefs.getBoolean(KEY_HD_VIDEO_ENABLED, false)) VideoQualityMode.FHD else VideoQualityMode.SD
    }

    override fun setVideoQualityMode(mode: VideoQualityMode) {
        prefs.edit().putString(KEY_VIDEO_QUALITY_MODE, mode.name).remove(KEY_HD_VIDEO_ENABLED).apply()
    }

    override fun getCallAttemptId(): String? = prefs.getString(KEY_CALL_ATTEMPT_ID, null)

    override fun setCallAttemptId(callId: String?) {
        prefs.edit().apply {
            if (callId == null) remove(KEY_CALL_ATTEMPT_ID) else putString(KEY_CALL_ATTEMPT_ID, callId)
        }.apply()
    }

    override fun clearPinnedPeer() {
        prefs.edit().putBook(PeerBook()).remove(KEY_CALL_ATTEMPT_ID).apply()
    }

    override fun clearAll(): Boolean = prefs.edit().clear().commit()
}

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
    private var callAttemptId: String? = null

    override fun getPeerBook(): PeerBookRead = book?.let { PeerBookRead.Ok(it) }
        ?: PeerBookCodec.fromSingleRecord(getPairingRecord())

    override fun writePeerBook(book: PeerBook): Boolean {
        require(book.isValid()) { "Invalid phone list" }
        this.book = book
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
    override fun getCallAttemptId(): String? = callAttemptId
    override fun setCallAttemptId(callId: String?) { callAttemptId = callId }
    override fun clearPinnedPeer() {
        book = null
        pinnedKey = null
        locked = false
        approved = false
        pendingCode = null
        callAttemptId = null
    }
    override fun clearAll(): Boolean {
        book = null
        pinnedKey = null
        locked = false
        approved = false
        pendingCode = null
        serverUrl = ""
        videoQualityMode = VideoQualityMode.SD
        callAttemptId = null
        return true
    }
}
