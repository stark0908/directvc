package com.directvc.log

import android.content.Context
import android.util.Log
import com.directvc.BuildConfig
import com.directvc.call.IceCandidateDescriptor
import com.directvc.ui.CallDiagnosticsCollector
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
import java.util.regex.Pattern

/**
 * Section 3.7: Device Diagnostic Logger.
 *
 * Requirements:
 * - Single logger with zero external dependencies.
 * - Two rotating 1 MB files in app-private storage; total size never exceeds 2 MB.
 * - Pruning of entries older than 7 days.
 * - Dedicated background thread: write failure can never block, throw, or affect a call.
 * - Fixed events and checked values; strictly sanitizes and prevents forbidden data
 *   (IPs, URLs, SDP, ICE candidates, keys, nonces, signatures, pairing codes).
 * - Release builds keep device log; debug builds additionally use adb logcat and on-screen status line.
 * - Excluded from backups; completely wiped on Reset.
 */
object DeviceLog {
    private val transitions = ArrayDeque<String>()

    @Synchronized
    fun logTransition(owner: String, from: String, event: String, to: String, attemptId: String?, effects: List<String>) {
        fun tag(value: String) = value.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,40}")) } ?: "UNKNOWN"
        val id = attemptId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) } ?: "NONE"
        val summary = sanitize("${tag(owner)} | ${tag(from)} > ${tag(event)} > ${tag(to)} | ${effects.joinToString(",") { tag(it) }} | $id")
        if (transitions.size == 200) transitions.removeFirst()
        transitions.addLast(summary)
        logEntry("TRANSITION", summary)
    }

    @Synchronized
    fun transitionHistory(): List<String> = transitions.toList()

    fun recordCrashTransitions() {
        transitionHistory().forEach { logEntry("CRASH_TRANSITION", it) }
    }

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

    // Forbidden patterns regexes
    private val IPV4_PATTERN = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b")
    private val IPV6_PATTERN = Pattern.compile("(?i)\\b(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}\\b")
    private val URL_PATTERN = Pattern.compile("(?i)(https?|wss?|ftp)://[^\\s]+")
    private val SDP_PATTERN = Pattern.compile("(?i)(v=0|m=video|m=audio|a=candidate|a=fingerprint|c=IN IP)")
    private val PAIRING_CODE_PATTERN = Pattern.compile("\\b\\d{8}\\b")
    private val LONG_HEX_OR_B64_PATTERN = Pattern.compile("\\b[A-Za-z0-9_-]{43,}\\b")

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
     * Sanitizes input strings against forbidden data.
     */
    fun sanitize(value: String?): String {
        if (value.isNullOrBlank()) return ""
        var result: String = value
        result = URL_PATTERN.matcher(result).replaceAll("[REDACTED_URL]")
        result = IPV4_PATTERN.matcher(result).replaceAll("[REDACTED_IP]")
        result = IPV6_PATTERN.matcher(result).replaceAll("[REDACTED_IP]")
        result = SDP_PATTERN.matcher(result).replaceAll("[REDACTED_SDP]")
        result = PAIRING_CODE_PATTERN.matcher(result).replaceAll("[REDACTED_CODE]")
        result = LONG_HEX_OR_B64_PATTERN.matcher(result).replaceAll("[REDACTED_TOKEN]")
        return result
    }

    /**
     * Core logging dispatcher running strictly on background executor.
     */
    private fun logEntry(eventName: String, details: String, showDebugStatus: Boolean = true) {
        val safeDetails = sanitize(details)
        val timestamp = dateFormat.format(Date())
        val formattedLine = "$timestamp [$eventName] $safeDetails"

        // Debug output dispatch (logcat and status line)
        if (isDebugBuild) {
            try {
                Log.d("DirectVC", "[$eventName] $safeDetails")
            } catch (_: Throwable) {}

            if (showDebugStatus) {
                val statusSummary = "[$eventName] $safeDetails"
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

    // Fixed event loggers with checked parameters

    fun logAppStart(versionName: String, versionCode: Int) {
        logEntry("APP_START", "version=$versionName code=$versionCode")
    }

    /**
     * Section 3.7: Safe device diagnostic events for hardware capability reporting
     */
    fun logDeviceSecurity(sdk: Int, strongbox: Boolean, keyLevel: String) {
        logEntry("DEVICE", "sdk=$sdk strongbox=$strongbox key_level=$keyLevel")
    }

    fun logDeviceCodecs(encHevc: String?, decHevc: String?, encAvc: String?, decAvc: String?) {
        val eh = encHevc ?: "none"
        val dh = decHevc ?: "none"
        val ea = encAvc ?: "none"
        val da = decAvc ?: "none"
        logEntry("DEVICE", "encoder_hevc=$eh decoder_hevc=$dh encoder_avc=$ea decoder_avc=$da")
    }

    fun logDeviceSizes(cameraW: Int, cameraH: Int, screenW: Int, screenH: Int, screenFps: Int) {
        logEntry("DEVICE", "camera_size=${cameraW}x${cameraH} screen_size=${screenW}x${screenH} screen_fps=$screenFps")
    }

    /**
     * Requirement 5: Log error type plus top com.directvc class, method and line.
     * Never log the exception message.
     */
    fun logAppCrash(throwable: Throwable) {
        val errorType = throwable.javaClass.simpleName
        val directVcElement = throwable.stackTrace.firstOrNull { element ->
            element.className.startsWith("com.directvc")
        } ?: throwable.stackTrace.firstOrNull()

        val location = if (directVcElement != null) {
            "class=${directVcElement.className} method=${directVcElement.methodName} line=${directVcElement.lineNumber}"
        } else {
            "class=unknown method=unknown line=0"
        }

        logEntry("APP_CRASH", "type=$errorType $location")
    }

    fun logAppCrash(errorType: String, className: String, methodName: String, line: Int) {
        logEntry("APP_CRASH", "type=$errorType class=$className method=$methodName line=$line")
    }

    fun logStateChange(fromState: String, toState: String, reason: String?) {
        val safeReason = reason?.let { " reason=$it" } ?: ""
        logEntry("STATE_CHANGE", "from=$fromState to=$toState$safeReason")
    }

    fun logHandshake(step: String) {
        logEntry("HANDSHAKE", "step=$step")
    }

    fun logSignaling(status: String) {
        logEntry("SIGNALING", "status=$status")
    }

    fun logPeerConnection(state: String) {
        logEntry("PEER_CONNECTION", "state=$state")
    }

    fun logIceConnection(state: String) {
        logEntry("ICE_CONNECTION", "state=$state")
    }

    fun logIceGathering(state: String) {
        logEntry("ICE_GATHERING", "state=$state")
    }

    fun logIceNetwork(type: String) {
        val safeType = type.uppercase(Locale.US).takeIf {
            it in setOf("WIFI", "CELLULAR", "ETHERNET", "VPN", "NONE", "OTHER", "UNKNOWN")
        } ?: "UNKNOWN"
        logEntry("ICE_NETWORK", "type=$safeType")
    }

    fun logIceCandidate(direction: String, generation: Int, candidate: IceCandidateDescriptor) {
        val safeDirection = direction.uppercase(Locale.US).takeIf { it == "LOCAL" || it == "REMOTE" } ?: "UNKNOWN"
        fun safe(value: String, allowed: Set<String>) = value.uppercase(Locale.US).takeIf(allowed::contains) ?: "UNKNOWN"
        val type = safe(candidate.type, setOf("HOST", "SRFLX", "PRFLX", "RELAY"))
        val protocol = safe(candidate.protocol, setOf("UDP", "TCP", "SSLTCP"))
        val family = safe(candidate.addressFamily, setOf("IPV4", "IPV6", "MDNS", "OTHER"))
        logEntry("ICE_CANDIDATE", "direction=$safeDirection generation=${generation.coerceAtLeast(0)} type=$type protocol=$protocol family=$family")
    }

    fun logIceCandidateSetComplete(direction: String, generation: Int, count: Int) {
        val safeDirection = direction.uppercase(Locale.US).takeIf { it == "LOCAL" || it == "REMOTE" } ?: "UNKNOWN"
        logEntry("ICE_CANDIDATES_COMPLETE", "direction=$safeDirection generation=${generation.coerceAtLeast(0)} count=${count.coerceAtLeast(0)}")
    }

    fun logIcePairSummary(summary: String) {
        logEntry("ICE_PAIR_SUMMARY", summary)
    }

    fun logMediaSecurity(dtlsCipher: String, srtpCipher: String) {
        logEntry("MEDIA_SECURITY", "dtls=$dtlsCipher srtp=$srtpCipher")
    }

    fun logSecurityRejected(reason: String) {
        logEntry("SECURITY_REJECTED", "reason=$reason")
    }

    fun logCodecInfo(codec: String, encoder: String?, decoder: String?) {
        val c = if (codec.isNotBlank()) codec else "unknown"
        val enc = if (!encoder.isNullOrBlank()) encoder else "unknown"
        val dec = if (!decoder.isNullOrBlank()) decoder else "unknown"
        logEntry("CODEC_INFO", "codec=$c encoder=$enc decoder=$dec")
    }

    fun logStatsSummary(txKbps: Long, rxKbps: Long, txFps: Double, rxFps: Double) {
        val fpsTx = String.format(Locale.US, "%.1f", txFps)
        val fpsRx = String.format(Locale.US, "%.1f", rxFps)
        logEntry("STATS_SUMMARY", "tx_kbps=$txKbps rx_kbps=$rxKbps tx_fps=$fpsTx rx_fps=$fpsRx")
    }

    fun logError(component: String, errorType: String) {
        logEntry("ERROR", "component=$component type=$errorType")
    }

    fun logReceivePipeline(packets: Long, frames: Long, decoder: String, rttMs: Int, bweKbps: Int,
                           videoLoss: Double, audioLoss: Double) {
        logEntry("RECEIVE_PIPELINE", "packets=$packets frames=$frames decoder=$decoder rtt_ms=$rttMs bwe_kbps=$bweKbps " +
            String.format(Locale.US, "video_loss_pct=%.1f audio_loss_pct=%.1f", videoLoss, audioLoss))
    }

    fun logCallQuality(s: CallDiagnosticsCollector.Snapshot) {
        val quality = s.cameraQuality ?: return
        val rung = quality.rung
        logEntry("CALL_QUALITY",
            "mode=${quality.mode} rung=${rung.height}p${rung.fps} reason=${quality.reason} " +
                "climb_wait_s=${quality.climbWaitSeconds} cap_kbps=${quality.debugCapKbps ?: "unknown"} " +
                "bwe_kbps=${s.availableOutgoingKbps ?: "unknown"} video_kbps=${s.videoTxKbps} " +
                "tx_res=${s.txResolution} rx_res=${s.rxResolution} limit=${s.qualityLimitation} " +
                "rtt_ms=${s.rttMs} net=${s.localNetworkType} decoder_frames=${s.decodedVideoFrames} freezes=${s.freezeCount} " +
                String.format(Locale.US, "tx_fps=%.1f rx_fps=%.1f qp=%.1f video_loss_pct=%.1f", s.txFps, s.rxFps, s.avgQp, s.videoLossPct),
            showDebugStatus = false)
    }

    fun logHandoverEvent(event: String, network: String? = null) {
        logEntry("HANDOVER", if (network == null) "event=$event" else "event=$event network=$network", showDebugStatus = false)
    }

    internal fun logHandoverPath(path: com.directvc.call.IceDiagnostics.HandoverPath) {
        logEntry("HANDOVER", "event=ICE_PATH selected=${path.selected} cellular_backups=${path.cellularBackups} " +
            "succeeded_backups=${path.succeededBackups}", showDebugStatus = false)
    }

    fun logRemoteVideoGap(gapMs: Long) {
        logEntry("HANDOVER", "event=REMOTE_VIDEO_RESUMED gap_ms=$gapMs", showDebugStatus = false)
    }

    fun logRecovery(step: String) {
        logEntry("RECOVERY", "step=$step")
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
                out.write(("\nRecent transitions\n" + transitionHistory().joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
            logEntry("SHARE_LOGS", "exported_bytes=${exportFile.length()}")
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
        transitions.clear()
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
