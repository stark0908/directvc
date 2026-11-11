package com.directvc.common

/** Main-thread observations; subscribers own and release the returned subscription. */
class Observable<T>(initial: T) {
    var value: T = initial
        private set
    private val observers = mutableListOf<(T) -> Unit>()

    fun set(value: T) {
        if (this.value == value) return
        this.value = value
        observers.toList().forEach { it(value) }
    }

    fun observe(observer: (T) -> Unit): () -> Unit {
        var active = true
        val registered: (T) -> Unit = { if (active) observer(it) }
        observers.add(registered)
        registered(value)
        return { active = false; observers.remove(registered) }
    }
}
