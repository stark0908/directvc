package com.directvc.pairing

import com.directvc.crypto.CryptoUtils
import org.json.JSONArray
import org.json.JSONObject

/** A paired phone's identity key in its one canonical spelling, so keys compare as values. */
@JvmInline
value class PeerKey private constructor(val encoded: String) {
    fun bytes(): ByteArray = CryptoUtils.fromBase64Url(encoded)
    override fun toString(): String = "PeerKey" // keys never reach a log

    companion object {
        fun of(publicKeyDer: ByteArray) = PeerKey(CryptoUtils.toBase64Url(publicKeyDer))
    }
}

data class PeerRecord(
    val key: PeerKey,
    val name: String,
    val approved: Boolean,
    val pendingCode: String?
) {
    override fun toString(): String = "PeerRecord(approved=$approved)" // names stay on the phone
}

/**
 * Every paired phone, in pairing order. Each change returns a new book and leaves the
 * other phones as they were; storage writes the whole book in one commit.
 */
data class PeerBook(val peers: List<PeerRecord> = emptyList()) {
    fun find(key: PeerKey): PeerRecord? = peers.firstOrNull { it.key == key }

    /** Pairing a phone again keeps its place and name, but it needs approval again. */
    fun paired(key: PeerKey, pendingCode: String?): PeerBook =
        if (find(key) != null) update(key) { it.copy(approved = false, pendingCode = pendingCode) }
        else copy(peers = peers + PeerRecord(key, nextName(), false, pendingCode))

    fun approved(key: PeerKey): PeerBook = update(key) { it.copy(approved = true, pendingCode = null) }

    fun removed(key: PeerKey): PeerBook = copy(peers = peers.filterNot { it.key == key })

    /** Null when the name is not usable. */
    fun renamed(key: PeerKey, name: String): PeerBook? {
        val clean = cleanName(name) ?: return null
        return update(key) { it.copy(name = clean) }
    }

    fun isValid(): Boolean = peers.map { it.key }.distinct().size == peers.size && peers.all { peer ->
        cleanName(peer.name) == peer.name && isPairingCode(peer.pendingCode) && isPublicKey(peer.key)
    }

    private fun update(key: PeerKey, change: (PeerRecord) -> PeerRecord) =
        copy(peers = peers.map { if (it.key == key) change(it) else it })

    private fun nextName(): String {
        val used = peers.map { it.name }.toSet()
        return generateSequence(peers.size + 1) { it + 1 }.map { "Person $it" }.first { it !in used }
    }

    companion object {
        const val MAX_NAME_LENGTH = 24

        /** A name the app gave, now or before version 2.2, and nobody changed. */
        fun isDefaultName(name: String): Boolean = Regex("(Person|Phone) [0-9]+").matches(name)

        fun cleanName(name: String): String? = name.replace(Regex("\\s+"), " ").trim()
            .takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= MAX_NAME_LENGTH }

        private fun isPairingCode(code: String?) = code == null || code.length == 8 && code.all { it.isDigit() }

        private fun isPublicKey(key: PeerKey): Boolean = try {
            CryptoUtils.decodePublicKey(key.bytes())
            true
        } catch (_: java.security.GeneralSecurityException) {
            false
        }
    }
}

/** Damaged data is reported, never treated as "no phones". */
sealed class PeerBookRead {
    data class Ok(val book: PeerBook) : PeerBookRead()
    object Damaged : PeerBookRead()
}

/** Stored format of the phone list. */
object PeerBookCodec {
    private const val VERSION = 1

    fun encode(book: PeerBook): String {
        val peers = JSONArray()
        for (peer in book.peers) {
            peers.put(JSONObject().put("key", peer.key.encoded).put("name", peer.name)
                .put("approved", peer.approved).apply { peer.pendingCode?.let { put("code", it) } })
        }
        return JSONObject().put("version", VERSION).put("peers", peers).toString()
    }

    fun decode(text: String): PeerBookRead = try {
        val root = JSONObject(text)
        val peers = root.getJSONArray("peers")
        val book = PeerBook(List(peers.length()) { i ->
            val peer = peers.getJSONObject(i)
            // Casts instead of getString/getBoolean, which would convert wrong types.
            PeerRecord(PeerKey.of(CryptoUtils.fromBase64Url(peer.get("key") as String)), peer.get("name") as String,
                peer.get("approved") as Boolean, if (peer.has("code")) peer.get("code") as String else null)
        })
        if (root.get("version") == VERSION && book.isValid()) PeerBookRead.Ok(book) else PeerBookRead.Damaged
    } catch (e: Exception) {
        com.directvc.log.DeviceLog.logError("PairingStorage", e.javaClass.simpleName)
        PeerBookRead.Damaged
    }

    /** Before 2.2 there was one phone, stored in four separate fields. */
    fun fromSingleRecord(record: PairingRecord): PeerBookRead = when (record.status()) {
        PairingRecordStatus.DAMAGED -> PeerBookRead.Damaged
        PairingRecordStatus.UNPAIRED -> PeerBookRead.Ok(PeerBook())
        else -> PeerBookRead.Ok(PeerBook().withRecord(record))
    }
}

/** Single-phone view for code that has not moved to [PeerBook] yet. */
internal fun PeerBook.withRecord(record: PairingRecord): PeerBook {
    val key = PeerKey.of(requireNotNull(record.pinnedPeerKey))
    val paired = paired(key, record.pendingCode)
    return paired.copy(peers = paired.peers.map { if (it.key == key) it.copy(approved = record.approved) else it })
}

internal fun PeerBookRead.firstRecord(): PairingRecord = when (this) {
    PeerBookRead.Damaged -> PairingRecord(null, false, false, null, readable = false)
    is PeerBookRead.Ok -> book.peers.firstOrNull()?.let { PairingRecord(it.key.bytes(), true, it.approved, it.pendingCode) }
        ?: PairingRecord(null, false, false, null)
}
