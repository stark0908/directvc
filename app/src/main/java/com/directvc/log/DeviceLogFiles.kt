package com.directvc.log

import android.content.Context
import android.util.Log
import com.directvc.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.FileReader
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Android's storage for [DeviceLog]:
 * - Two rotating 1 MB files in app-private storage; total size never exceeds 2 MB.
 * - Pruning of entries older than 7 days.
 * - Dedicated background thread: write failure can never block, throw, or affect a call.
 * - Release builds keep the files; debug builds additionally use adb logcat and the on-screen status line.
 * - Excluded from backups; completely wiped on Reset.
 */
object DeviceLogFiles : LogSink {
    const val MAX_FILE_BYTES = 1024 * 1024L // 1 MB per file
    const val MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L // 7 days

    const val ACTIVE_LOG_FILE = "directvc.log"
    const val ROTATED_LOG_FILE = "directvc.log.1"
    const val EXPORT_DIAGNOSTICS_FILE = "directvc-diagnostics.txt"

    var logDir: File? = null
    var appContext: Context? = null
    var isDebugBuild: Boolean = BuildConfig.DEBUG
    var onDebugStatusListener: ((String) -> Unit)? = null

    // Dedicated single-thread background executor
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "directvc-logger").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    // Date formatter in UTC ISO-8601
    private val dateFormat: SimpleDateFormat
        get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

    fun init(context: Context) {
        appContext = context.applicationContext
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        deleteExportedDiagnostics(context)
        init(dir)
    }

    fun init(directory: File) {
        DeviceLog.sink = this
        logDir = directory
        if (!directory.exists()) {
            directory.mkdirs()
        }
        // Prune entries older than 7 days on initialization
        executor.execute {
            try {
                pruneOldEntries(System.currentTimeMillis() - MAX_AGE_MS)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Requirement 3: Deletes directvc-diagnostics.txt on Reset, when app starts, or when share finishes.
     */
    fun deleteExportedDiagnostics(context: Context? = null) {
        val targetContext = context ?: appContext
        val cacheLogsDir = targetContext?.let { File(it.cacheDir, "logs") }
        if (cacheLogsDir != null) {
            try {
                File(cacheLogsDir, EXPORT_DIAGNOSTICS_FILE).delete()
            } catch (_: Throwable) {}
        }
    }

    /**
     * Writes strictly on the background executor.
     */
    override fun write(event: String, safeDetails: String, showDebugStatus: Boolean) {
        val timestamp = dateFormat.format(Date())
        val formattedLine = "$timestamp [$event] $safeDetails"

        // Debug output dispatch (logcat and status line)
        if (isDebugBuild) {
            try {
                Log.d("DirectVC", "[$event] $safeDetails")
            } catch (_: Throwable) {}

            if (showDebugStatus) {
                val statusSummary = "[$event] $safeDetails"
                try {
                    onDebugStatusListener?.invoke(statusSummary)
                } catch (_: Throwable) {}
            }
        }

        // Asynchronously write to disk
        executor.execute {
            try {
                writeToFile(formattedLine)
            } catch (_: Throwable) {
                // Must never propagate or affect callers
            }
        }
    }

    @Synchronized
    private fun writeToFile(line: String) {
        val dir = logDir ?: return
        if (!dir.exists()) {
            dir.mkdirs()
        }

        val activeFile = File(dir, ACTIVE_LOG_FILE)
        val backupFile = File(dir, ROTATED_LOG_FILE)

        val lineBytes = (line + "\n").toByteArray(Charsets.UTF_8)

        // Rotate if active file would exceed 1 MB limit
        if (activeFile.exists() && (activeFile.length() + lineBytes.size > MAX_FILE_BYTES)) {
            if (backupFile.exists()) {
                backupFile.delete()
            }
            activeFile.renameTo(backupFile)
            // Prune old entries on rotation
            pruneOldEntries(System.currentTimeMillis() - MAX_AGE_MS)
        }

        FileOutputStream(activeFile, true).use { out ->
            out.write(lineBytes)
            out.flush()
        }
    }

    /**
     * Prunes lines with timestamps older than cutoffMs from both log files.
     */
    @Synchronized
    fun pruneOldEntries(cutoffMs: Long) {
        val dir = logDir ?: return
        val activeFile = File(dir, ACTIVE_LOG_FILE)
        val backupFile = File(dir, ROTATED_LOG_FILE)

        pruneFile(backupFile, cutoffMs)
        pruneFile(activeFile, cutoffMs)

        // Requirement 3: Make sure exported diagnostics cannot outlive 7 days
        val ctx = appContext
        if (ctx != null) {
            val exportFile = File(File(ctx.cacheDir, "logs"), EXPORT_DIAGNOSTICS_FILE)
            if (exportFile.exists() && exportFile.lastModified() < cutoffMs) {
                exportFile.delete()
            }
        }
    }

    private fun pruneFile(file: File, cutoffMs: Long) {
        if (!file.exists() || file.length() == 0L) return

        val tempFile = File(file.parentFile, "${file.name}.tmp")
        val parser = dateFormat

        var modified = false
        try {
            BufferedReader(FileReader(file)).use { reader ->
                FileWriter(tempFile).use { writer ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        var keep = true
                        val spaceIndex = line.indexOf(' ')
                        if (spaceIndex > 0) {
                            val timeStr = line.substring(0, spaceIndex)
                            try {
                                val parsedDate = parser.parse(timeStr)
                                if (parsedDate != null && parsedDate.time < cutoffMs) {
                                    keep = false
                                    modified = true
                                }
                            } catch (_: Throwable) {
                                // Keep unparseable lines rather than silently dropping
                            }
                        }
                        if (keep) {
                            writer.write(line + "\n")
                        }
                        line = reader.readLine()
                    }
                }
            }

            if (modified) {
                if (file.delete()) {
                    tempFile.renameTo(file)
                } else {
                    tempFile.delete()
                }
            } else {
                tempFile.delete()
            }
        } catch (_: Throwable) {
            tempFile.delete()
        }
    }

    /**
     * Consolidates log files for the Android Share Menu.
     */
    fun exportLogsForSharing(context: Context): File? {
        val dir = logDir ?: return null
        flush()

        val activeFile = File(dir, ACTIVE_LOG_FILE)
        val backupFile = File(dir, ROTATED_LOG_FILE)

        val cacheLogsDir = File(context.cacheDir, "logs")
        if (!cacheLogsDir.exists()) {
            cacheLogsDir.mkdirs()
        }

        val exportFile = File(cacheLogsDir, EXPORT_DIAGNOSTICS_FILE)
        try {
            FileOutputStream(exportFile, false).use { out ->
                if (backupFile.exists() && backupFile.length() > 0L) {
                    backupFile.inputStream().use { it.copyTo(out) }
                }
                if (activeFile.exists() && activeFile.length() > 0L) {
                    activeFile.inputStream().use { it.copyTo(out) }
                }
                out.write(("\nRecent transitions\n" + DeviceLog.transitionHistory().joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
            DeviceLog.logEntry("SHARE_LOGS", "exported_bytes=${exportFile.length()}")
            return exportFile
        } catch (_: Throwable) {
            return null
        }
    }

    /**
     * Deletes all local diagnostic logs on Reset.
     */
    @Synchronized
    fun reset() {
        DeviceLog.clearTransitions()
        flush()
        deleteExportedDiagnostics()
        val dir = logDir ?: return
        try {
            File(dir, ACTIVE_LOG_FILE).delete()
            File(dir, ROTATED_LOG_FILE).delete()
        } catch (_: Throwable) {}
    }

    /**
     * Synchronously waits for pending executor tasks to complete (for testing and shutdown).
     */
    fun flush() {
        val latch = CountDownLatch(1)
        executor.execute {
            latch.countDown()
        }
        try {
            latch.await(2, TimeUnit.SECONDS)
        } catch (_: Throwable) {}
    }
}
