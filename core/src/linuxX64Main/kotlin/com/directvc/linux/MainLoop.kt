package com.directvc.linux

import com.directvc.common.Lock
import com.directvc.common.hold
import com.directvc.session.SessionScheduler
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker

/**
 * The main thread's queue and timers. The Linux app calls [tick] when asked through [wake] or [wakeAfter].
 * Must be created on the main thread.
 */
@OptIn(ObsoleteWorkersApi::class)
class MainLoop(
    private val wake: () -> Unit,
    private val wakeAfter: (ms: Long) -> Unit,
    private val now: () -> Long
) {
    private class Timer(val due: Long, val owner: Any, val token: Any, val action: () -> Unit)

    private val main = Worker.current.id
    private val lock = Lock()
    private val posted = ArrayDeque<() -> Unit>()
    private val timers = mutableListOf<Timer>() // main thread only

    val onMainThread: Boolean get() = Worker.current.id == main

    fun post(action: () -> Unit) {
        lock.hold { posted.addLast(action) }
        wake()
    }

    fun run(action: () -> Unit) = if (onMainThread) action() else post(action)

    /** Runs what was posted before this call and every timer that is due. */
    fun tick() {
        repeat(lock.hold { posted.size }) { lock.hold { posted.removeFirst() }() }
        val time = now()
        // One at a time: each may add or cancel others.
        while (true) {
            val next = timers.filter { it.due <= time }.minByOrNull { it.due } ?: break
            timers.remove(next)
            next.action()
        }
        planNext()
        if (lock.hold { posted.isNotEmpty() }) wake()
    }

    private fun planNext() = wakeAfter(timers.minOfOrNull { it.due }?.let { (it - now()).coerceAtLeast(0) } ?: -1)

    /** Keeps one timer per token: a new one replaces the old. Other schedulers' timers are not touched. */
    fun newScheduler(): SessionScheduler = object : SessionScheduler {
        override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) = run {
            timers.removeAll { it.owner === this && it.token == token }
            timers += Timer(now() + delayMs.coerceAtLeast(0), this, token, action)
            planNext()
        }
        override fun cancel(token: Any) = run {
            timers.removeAll { it.owner === this && it.token == token }
            planNext()
        }
        override fun currentTimeMillis() = com.directvc.common.currentTimeMillis()
    }
}
