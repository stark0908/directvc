package com.directvc.session

/** Runs work later on the thread that owns the shared code. */
interface SessionScheduler {
    fun postDelayed(delayMs: Long, token: Any, action: () -> Unit)
    fun cancel(token: Any)
    fun currentTimeMillis(): Long
}
