package com.directvc.app

import com.directvc.pairing.PeerBook
import com.directvc.pairing.PeerKey
import com.directvc.pairing.PeerRecord

/**
 * Which saved phone the idle screens show. It never decides where a call goes: a call
 * keeps the phone it started with, whatever is opened here meanwhile.
 */
class PhoneNavigation(private val book: () -> PeerBook?) {
    private var opened: PeerKey? = null

    /** With one phone, always that one. With several, the opened one, or null for the list. */
    val viewed: PeerRecord? get() {
        val peers = book()?.peers.orEmpty()
        return peers.singleOrNull() ?: peers.firstOrNull { it.key == opened }
    }

    fun open(key: PeerKey) { opened = key }

    /** Back to the list. Has no effect with one phone. */
    fun close() { opened = null }
}
