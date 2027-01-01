package com.directvc.common

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.CLOCK_REALTIME
import platform.posix.PTHREAD_MUTEX_RECURSIVE
import platform.posix.clock_gettime
import platform.posix.fclose
import platform.posix.fgets
import platform.posix.fopen
import platform.posix.pthread_mutex_destroy
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.posix.pthread_mutexattr_destroy
import platform.posix.pthread_mutexattr_init
import platform.posix.pthread_mutexattr_settype
import platform.posix.pthread_mutexattr_t
import platform.posix.timespec

@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
actual class Lock {
    private val mutex = nativeHeap.alloc<pthread_mutex_t>().also { mutex ->
        val attributes = nativeHeap.alloc<pthread_mutexattr_t>()
        pthread_mutexattr_init(attributes.ptr)
        pthread_mutexattr_settype(attributes.ptr, PTHREAD_MUTEX_RECURSIVE.toInt())
        pthread_mutex_init(mutex.ptr, attributes.ptr)
        pthread_mutexattr_destroy(attributes.ptr)
        nativeHeap.free(attributes)
    }

    @Suppress("unused")
    private val cleaner = createCleaner(mutex) {
        pthread_mutex_destroy(it.ptr)
        nativeHeap.free(it)
    }

    actual fun lock() { pthread_mutex_lock(mutex.ptr) }
    actual fun unlock() { pthread_mutex_unlock(mutex.ptr) }
}

actual open class SecurityException actual constructor(message: String?) : RuntimeException(message)

@OptIn(ExperimentalForeignApi::class)
actual fun currentTimeMillis(): Long = memScoped {
    val now = alloc<timespec>()
    clock_gettime(CLOCK_REALTIME, now.ptr)
    now.tv_sec * 1000 + now.tv_nsec / 1_000_000
}

/** The second number in statm is the memory in use, in pages of 4 KB. */
@OptIn(ExperimentalForeignApi::class)
actual fun usedMemoryMb(): Int = memScoped {
    val file = fopen("/proc/self/statm", "r") ?: return 0
    val line = allocArray<ByteVar>(128)
    val text = fgets(line, 128, file)?.toKString().orEmpty()
    fclose(file)
    (text.split(' ').getOrNull(1)?.toIntOrNull() ?: 0) / 256
}
