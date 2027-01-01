package com.directvc.app

/** One attached view owner. Late detach from an old activity cannot detach its replacement. */
class UiAttachment<T>(private val changed: (T?) -> Unit = {}) {
    private class Entry<T>(val value: T)
    private var entry: Entry<T>? = null
    val current: T? get() = entry?.value

    fun attach(value: T): () -> Unit {
        val attached = Entry(value)
        entry = attached
        changed(value)
        return {
            if (entry === attached) {
                entry = null
                changed(null)
            }
        }
    }
}
