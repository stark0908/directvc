@file:OptIn(ExperimentalForeignApi::class)

package com.directvc.linux

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.ENOENT
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_DIRECTORY
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.chmod
import platform.posix.close
import platform.posix.errno
import platform.posix.fsync
import platform.posix.mkdir
import platform.posix.open
import platform.posix.read
import platform.posix.rename
import platform.posix.unlink
import platform.posix.write

/** Small private files: only this user can read them. */
internal object Files {
    private const val PRIVATE_FILE = 384 // rw-------
    private const val PRIVATE_FOLDER = 448 // rwx------

    class ReadFailure : RuntimeException("File cannot be read")

    fun makeFolder(path: String): Boolean {
        mkdir(path, PRIVATE_FOLDER.convert())
        return chmod(path, PRIVATE_FOLDER.convert()) == 0
    }

    /** Null if the file does not exist. Any other failure is thrown, so it never looks like "nothing saved". */
    fun read(path: String): String? {
        val file = open(path, O_RDONLY or O_CLOEXEC)
        if (file < 0) return if (errno == ENOENT) null else throw ReadFailure()
        try {
            var all = ByteArray(0)
            val part = ByteArray(8192)
            while (true) {
                val count = part.usePinned { read(file, it.addressOf(0), part.size.convert()) }.toInt()
                if (count < 0) throw ReadFailure()
                if (count == 0) return all.decodeToString()
                all += part.copyOf(count)
            }
        } finally {
            close(file)
        }
    }

    /** After a crash or power cut the file holds either the old text or the new one, never a part. */
    fun replace(path: String, text: String): Boolean {
        val draft = "$path.new"
        val done = writeAll(open(draft, O_WRONLY or O_CREAT or O_TRUNC or O_CLOEXEC, PRIVATE_FILE), text, sync = true) &&
            rename(draft, path) == 0
        if (!done) unlink(draft) else syncFolder(path.substringBeforeLast('/'))
        return done
    }

    fun append(path: String, text: String): Boolean =
        writeAll(open(path, O_WRONLY or O_CREAT or platform.posix.O_APPEND or O_CLOEXEC, PRIVATE_FILE), text, sync = false)

    /** True if nothing is left at [path]. */
    fun delete(path: String): Boolean = unlink(path) == 0 || errno == ENOENT

    private fun writeAll(file: Int, text: String, sync: Boolean): Boolean {
        if (file < 0) return false
        val bytes = text.encodeToByteArray()
        var at = 0
        while (at < bytes.size) {
            val count = bytes.usePinned { write(file, it.addressOf(at), (bytes.size - at).convert()) }.toInt()
            if (count <= 0) break
            at += count
        }
        val synced = !sync || fsync(file) == 0
        return close(file) == 0 && synced && at == bytes.size
    }

    private fun syncFolder(path: String) {
        val folder = open(path, O_RDONLY or O_DIRECTORY or O_CLOEXEC)
        if (folder >= 0) { fsync(folder); close(folder) }
    }
}
