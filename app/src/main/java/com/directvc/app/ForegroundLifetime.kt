package com.directvc.app

/** Configuration replacement is a UI detach, not a request to cancel foreground workflows. */
class ForegroundLifetime(private val changed: (visible: Boolean, replacing: Boolean) -> Unit) {
    private var generation = 0L
    fun attach(): (Boolean) -> Unit {
        val attached = ++generation
        changed(true, false)
        return { replacing ->
            if (generation == attached) {
                ++generation
                changed(false, replacing)
            }
        }
    }
}
