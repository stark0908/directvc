package com.directvc.pairing

import android.content.Context
import android.content.SharedPreferences
import com.directvc.crypto.CryptoUtils
import com.directvc.media.VideoQualityMode

interface AppStorage {
    val pairingWriteSession: PairingWriteSession
    fun getPairingRecord(): PairingRecord = PairingRecord(
        getPinnedPeerKey(), isPairingLocked(), isServerApproved(), getPendingApprovalCode()
    )
    fun writePairingRecord(record: PairingRecord): Boolean
    fun clearPairingRecord(): Boolean
    fun getPinnedPeerKey(): ByteArray?
    fun setPinnedPeerKey(key: ByteArray)
    fun isPairingLocked(): Boolean
    fun setPairingLocked(locked: Boolean)
    fun isServerApproved(): Boolean
    fun setServerApproved(approved: Boolean)
    fun getPendingApprovalCode(): String?
    fun setPendingApprovalCode(code: String?)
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

    override fun getPairingRecord(): PairingRecord = try {
        PairingRecord(
            prefs.getString(KEY_PINNED_PEER, null)?.let { CryptoUtils.fromBase64Url(it) },
            isPairingLocked(), isServerApproved(), getPendingApprovalCode()
        )
    } catch (e: Exception) {
        com.directvc.log.DeviceLog.logError("PairingStorage", e.javaClass.simpleName)
        PairingRecord(null, false, false, null, readable = false)
    }

    override fun writePairingRecord(record: PairingRecord): Boolean = prefs.edit()
        .putString(KEY_PINNED_PEER, record.pinnedPeerKey?.let { CryptoUtils.toBase64Url(it) })
        .putBoolean(KEY_PAIRING_LOCKED, record.locked)
        .putBoolean(KEY_SERVER_APPROVED, record.approved)
        .putString(KEY_PENDING_APPROVAL_CODE, record.pendingCode)
        .commit()

    override fun clearPairingRecord(): Boolean = prefs.edit()
        .remove(KEY_PINNED_PEER)
        .putBoolean(KEY_PAIRING_LOCKED, false)
        .putBoolean(KEY_SERVER_APPROVED, false)
        .remove(KEY_PENDING_APPROVAL_CODE)
        .remove(KEY_CALL_ATTEMPT_ID)
        .commit()

    override fun getPinnedPeerKey(): ByteArray? {
        val b64 = prefs.getString(KEY_PINNED_PEER, null) ?: return null
        return try {
            CryptoUtils.fromBase64Url(b64)
        } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("StorageManager", e.javaClass.simpleName)
            null
        }
    }

    override fun setPinnedPeerKey(key: ByteArray) {
        prefs.edit()
            .putString(KEY_PINNED_PEER, CryptoUtils.toBase64Url(key))
            .apply()
    }

    override fun isPairingLocked(): Boolean {
        return prefs.getBoolean(KEY_PAIRING_LOCKED, false)
    }

    override fun setPairingLocked(locked: Boolean) {
        prefs.edit().putBoolean(KEY_PAIRING_LOCKED, locked).apply()
    }

    override fun isServerApproved(): Boolean {
        return prefs.getBoolean(KEY_SERVER_APPROVED, false)
    }

    override fun setServerApproved(approved: Boolean) {
        prefs.edit().putBoolean(KEY_SERVER_APPROVED, approved).apply()
    }

    override fun getPendingApprovalCode(): String? {
        return prefs.getString(KEY_PENDING_APPROVAL_CODE, null)
    }

    override fun setPendingApprovalCode(code: String?) {
        if (code != null) {
            prefs.edit().putString(KEY_PENDING_APPROVAL_CODE, code).apply()
        } else {
            prefs.edit().remove(KEY_PENDING_APPROVAL_CODE).apply()
        }
    }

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
        prefs.edit()
            .remove(KEY_PINNED_PEER)
            .putBoolean(KEY_PAIRING_LOCKED, false)
            .putBoolean(KEY_SERVER_APPROVED, false)
            .remove(KEY_PENDING_APPROVAL_CODE)
            .remove(KEY_CALL_ATTEMPT_ID)
            .apply()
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
    private var videoQualityMode = VideoQualityMode.SD
    private var callAttemptId: String? = null

    override fun writePairingRecord(record: PairingRecord): Boolean {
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
    override fun setPinnedPeerKey(key: ByteArray) { pinnedKey = key }
    override fun isPairingLocked(): Boolean = locked
    override fun setPairingLocked(locked: Boolean) { this.locked = locked }
    override fun isServerApproved(): Boolean = approved
    override fun setServerApproved(approved: Boolean) { this.approved = approved }
    override fun getPendingApprovalCode(): String? = pendingCode
    override fun setPendingApprovalCode(code: String?) { this.pendingCode = code }
    override fun getServerUrl(): String = serverUrl
    override fun setServerUrl(url: String) { serverUrl = url }
    override fun getVideoQualityMode(): VideoQualityMode = videoQualityMode
    override fun setVideoQualityMode(mode: VideoQualityMode) { videoQualityMode = mode }
    override fun getCallAttemptId(): String? = callAttemptId
    override fun setCallAttemptId(callId: String?) { callAttemptId = callId }
    override fun clearPinnedPeer() {
        pinnedKey = null
        locked = false
        approved = false
        pendingCode = null
        callAttemptId = null
    }
    override fun clearAll(): Boolean {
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
