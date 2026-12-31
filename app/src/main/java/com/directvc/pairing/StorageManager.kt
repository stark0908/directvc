package com.directvc.pairing

import android.content.Context
import android.content.SharedPreferences
import com.directvc.call.CallAttempt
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
    fun getCallAttempt(): CallAttempt?
    fun setCallAttempt(attempt: CallAttempt?)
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
        private const val KEY_CALL_ATTEMPT_PEER = "call_attempt_peer"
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
        .apply { if (getCallAttempt()?.let { book.find(it.peer) } == null) clearCallAttempt() }

    private fun SharedPreferences.Editor.clearCallAttempt(): SharedPreferences.Editor =
        remove(KEY_CALL_ATTEMPT_ID).remove(KEY_CALL_ATTEMPT_PEER)

    override fun writePairingRecord(record: PairingRecord): Boolean {
        val current = getPeerBook() as? PeerBookRead.Ok ?: return false
        return writePeerBook(current.book.withRecord(record))
    }

    override fun clearPairingRecord(): Boolean =
        prefs.edit().putBook(PeerBook()).commit()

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

    /** An ID saved before 2.2 names no phone, so it is ignored. */
    override fun getCallAttempt(): CallAttempt? = try {
        val id = prefs.getString(KEY_CALL_ATTEMPT_ID, null)
        val peer = prefs.getString(KEY_CALL_ATTEMPT_PEER, null)
        if (id == null || peer == null) null else CallAttempt(PeerKey.of(CryptoUtils.fromBase64Url(peer)), id)
    } catch (e: Exception) {
        com.directvc.log.DeviceLog.logError("CallAttemptStorage", e.javaClass.simpleName)
        null
    }

    override fun setCallAttempt(attempt: CallAttempt?) {
        prefs.edit().apply {
            if (attempt == null) clearCallAttempt()
            else putString(KEY_CALL_ATTEMPT_ID, attempt.callId).putString(KEY_CALL_ATTEMPT_PEER, attempt.peer.encoded)
        }.apply()
    }

    override fun clearPinnedPeer() {
        prefs.edit().putBook(PeerBook()).apply()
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
