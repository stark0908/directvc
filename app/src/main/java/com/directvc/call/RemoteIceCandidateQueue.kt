package com.directvc.call

/** Owned by the engine's handler thread; candidates wait for successful remote SDP. */
internal class RemoteIceCandidateQueue<T>(private val addCandidate: (T) -> Unit) {
    private val pending = ArrayDeque<T>()
    private var ready = false

    fun beginDescription() { ready = false }

    fun add(candidate: T) {
        if (ready) addCandidate(candidate) else pending.addLast(candidate)
    }

    fun descriptionSucceeded() {
        ready = true
        while (pending.isNotEmpty()) addCandidate(pending.removeFirst())
    }

    fun clear() {
        ready = false
        pending.clear()
    }
}
