package com.directvc.session

import android.os.Handler
import android.os.Looper

class DefaultSessionScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper())
) : SessionScheduler {
    private val runnableMap = mutableMapOf<Any, Runnable>()

    @Synchronized
    override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) {
        cancel(token)
        lateinit var runnable: Runnable
        runnable = Runnable {
            val shouldRun = synchronized(this) {
                if (runnableMap[token] === runnable) {
                    runnableMap.remove(token)
                    true
                } else {
                    false
                }
            }
            if (shouldRun) action()
        }
        runnableMap[token] = runnable
        handler.postDelayed(runnable, delayMs)
    }

    @Synchronized
    override fun cancel(token: Any) {
        runnableMap.remove(token)?.let { handler.removeCallbacks(it) }
    }

    override fun currentTimeMillis(): Long = System.currentTimeMillis()
}
