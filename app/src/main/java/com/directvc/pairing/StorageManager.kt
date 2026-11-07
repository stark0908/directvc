package com.directvc.pairing

import android.content.Context
import android.content.SharedPreferences
import com.directvc.crypto.CryptoUtils

interface AppStorage {
    fun getPinnedPeerKey(): ByteArray?
    fun setPinnedPeerKey(key: ByteArray)
    fun isPairingLocked(): Boolean
    fun setPairingLocked(locked: Boolean)
    fun getServerUrl(): String
    fun setServerUrl(url: String)
    fun clearPinnedPeer()
    fun clearAll()
}

class SharedPreferencesAppStorage(context: Context) : AppStorage {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "directvc_secure_prefs"
        private const val KEY_PINNED_PEER = "pinned_peer_key"
        private const val KEY_PAIRING_LOCKED = "pairing_locked"
        private const val KEY_SERVER_URL = "server_url"
        private const val DEFAULT_SERVER_URL = ""
    }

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

    override fun getServerUrl(): String {
        return prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
    }

    override fun setServerUrl(url: String) {
        prefs.edit().putString(KEY_SERVER_URL, url).apply()
    }

    override fun clearPinnedPeer() {
        prefs.edit()
            .remove(KEY_PINNED_PEER)
            .putBoolean(KEY_PAIRING_LOCKED, false)
            .apply()
    }

    override fun clearAll() {
        prefs.edit().clear().apply()
    }
}

/**
 * In-memory storage for unit tests.
 */
class InMemoryAppStorage(
    private var serverUrl: String = ""
) : AppStorage {
    private var pinnedKey: ByteArray? = null
    private var locked: Boolean = false

    override fun getPinnedPeerKey(): ByteArray? = pinnedKey
    override fun setPinnedPeerKey(key: ByteArray) { pinnedKey = key }
    override fun isPairingLocked(): Boolean = locked
    override fun setPairingLocked(locked: Boolean) { this.locked = locked }
    override fun getServerUrl(): String = serverUrl
    override fun setServerUrl(url: String) { serverUrl = url }
    override fun clearPinnedPeer() {
        pinnedKey = null
        locked = false
    }
    override fun clearAll() {
        pinnedKey = null
        locked = false
    }
}
