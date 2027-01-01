package com.directvc.common

/** A lock that the same thread may take again. */
expect class Lock() {
    fun lock()
    fun unlock()
}

inline fun <R> Lock.hold(block: () -> R): R {
    lock()
    try { return block() } finally { unlock() }
}

/** A cryptographic check failed. */
expect open class SecurityException(message: String?) : RuntimeException

/** Short type name for the log. Never the message, which may hold private data. */
internal val Any.typeName: String get() = this::class.simpleName.orEmpty()

/** Wall clock, in milliseconds since 1970. */
expect fun currentTimeMillis(): Long

/** Memory this process uses for the call details page, in megabytes. */
expect fun usedMemoryMb(): Int
