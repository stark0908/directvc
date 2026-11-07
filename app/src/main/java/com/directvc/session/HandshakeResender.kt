package com.directvc.session

import android.os.Handler
import android.os.Looper

/**
 * DirectVC Section 2.1: Handshake Reliability
 * Resends handshake messages (hello, sig, offer) every 2 seconds as identical bytes
 * until acknowledged by the expected peer reply, preserving counter nonces and preventing deadlocks.
 */
class HandshakeResender(
    private val sendAction: (String) -> Unit,
    private val intervalMs: Long = 2000L,
    private val handler: Handler? = null
) {
    private var pendingHello: String? = null
    private var pendingSig: String? = null
    private var pendingOffer: String? = null
    private var isRunning: Boolean = false

    private val resendRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            resendTick()
            handler?.postDelayed(this, intervalMs)
        }
    }

    @Synchronized
    fun startResendingHello(helloB64: String) {
        pendingHello = helloB64
        pendingSig = null
        pendingOffer = null
        isRunning = true
        scheduleNext()
    }

    @Synchronized
    fun startResendingSigAndOffer(sigB64: String, offerB64: String? = null) {
        pendingHello = null
        pendingSig = sigB64
        pendingOffer = offerB64
        isRunning = true
        scheduleNext()
    }

    @Synchronized
    fun onPeerHelloReceived() {
        pendingHello = null
        if (pendingSig == null && pendingOffer == null) {
            stop()
        }
    }

    @Synchronized
    fun onPeerSigReceived() {
        pendingSig = null
        if (pendingHello == null && pendingOffer == null) {
            stop()
        }
    }

    @Synchronized
    fun onAnswerReceived() {
        pendingOffer = null
        if (pendingHello == null && pendingSig == null) {
            stop()
        }
    }

    @Synchronized
    fun stop() {
        isRunning = false
        pendingHello = null
        pendingSig = null
        pendingOffer = null
        handler?.removeCallbacks(resendRunnable)
    }

    @Synchronized
    fun isResending(): Boolean = isRunning

    @Synchronized
    fun getPendingPayloads(): List<String> {
        val list = mutableListOf<String>()
        pendingHello?.let { list.add(it) }
        pendingSig?.let { list.add(it) }
        pendingOffer?.let { list.add(it) }
        return list
    }

    /**
     * Executes one resend tick. Sends identical bytes for all active handshake payloads.
     * Returns list of payloads resent.
     */
    @Synchronized
    fun resendTick(): List<String> {
        if (!isRunning) return emptyList()
        val resent = mutableListOf<String>()
        pendingHello?.let {
            sendAction(it)
            resent.add(it)
        }
        pendingSig?.let {
            sendAction(it)
            resent.add(it)
        }
        pendingOffer?.let {
            sendAction(it)
            resent.add(it)
        }
        return resent
    }

    private fun scheduleNext() {
        handler?.let {
            it.removeCallbacks(resendRunnable)
            it.postDelayed(resendRunnable, intervalMs)
        }
    }
}
