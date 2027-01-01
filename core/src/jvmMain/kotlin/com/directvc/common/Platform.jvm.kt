package com.directvc.common

actual typealias Lock = java.util.concurrent.locks.ReentrantLock

actual typealias SecurityException = java.lang.SecurityException

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun usedMemoryMb(): Int = Runtime.getRuntime().let { ((it.totalMemory() - it.freeMemory()) / (1024 * 1024)).toInt() }
