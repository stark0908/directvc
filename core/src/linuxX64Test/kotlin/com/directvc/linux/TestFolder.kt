package com.directvc.linux

import kotlin.random.Random
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.chmod
import platform.posix.system

/** A new private folder, removed after [use]. */
@OptIn(ExperimentalForeignApi::class)
internal fun inFolder(use: (String) -> Unit) {
    val path = "/tmp/directvc-test-${Random.nextLong().toULong()}"
    check(Files.makeFolder(path))
    try { use(path) } finally {
        chmod(path, 448u)
        system("rm -r '$path'")
    }
}
