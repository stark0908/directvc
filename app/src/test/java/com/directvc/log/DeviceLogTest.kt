package com.directvc.log

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class DeviceLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "directvc_test_logs_" + System.nanoTime())
        tempDir.mkdirs()
        DeviceLogFiles.init(tempDir)
        DeviceLogFiles.isDebugBuild = true
        DeviceLogFiles.onDebugStatusListener = null
    }

    @After
    fun tearDown() {
        DeviceLogFiles.flush()
        DeviceLogFiles.onDebugStatusListener = null
        tempDir.deleteRecursively()
    }

    @Test
    fun test2MbLimitAndRotation() {
        // Write entries until total written exceeds 2.5 MB
        // Each entry is about 1 KB with spaces so it isn't treated as a single long key token
        val padding = "test line message chunk with spaces for log rotation verification ".repeat(20)
        for (i in 0 until 2500) {
            DeviceLog.logStateChange("STATE_$i", "STATE_${i + 1}", padding)
        }
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        val backupFile = File(tempDir, DeviceLogFiles.ROTATED_LOG_FILE)

        assertTrue("Active log file must exist", activeFile.exists())
        assertTrue("Rotated backup log file must exist", backupFile.exists())

        assertTrue(
            "Active log file (${activeFile.length()} bytes) must not exceed 1 MB limit (${DeviceLogFiles.MAX_FILE_BYTES})",
            activeFile.length() <= DeviceLogFiles.MAX_FILE_BYTES
        )
        assertTrue(
            "Backup log file (${backupFile.length()} bytes) must not exceed 1 MB limit (${DeviceLogFiles.MAX_FILE_BYTES})",
            backupFile.length() <= DeviceLogFiles.MAX_FILE_BYTES
        )

        val totalBytes = activeFile.length() + backupFile.length()
        val maxTotalBytes = 2 * DeviceLogFiles.MAX_FILE_BYTES
        assertTrue(
            "Total disk space ($totalBytes bytes) must never exceed 2 MB ($maxTotalBytes bytes)",
            totalBytes <= maxTotalBytes
        )

        // Ensure no extra files exist in the log directory
        val logFiles = tempDir.listFiles()?.filter { it.isFile } ?: emptyList()
        assertTrue("At most 2 files should exist in log directory", logFiles.size <= 2)
    }

    @Test
    fun testSevenDayRetentionPruning() {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val now = System.currentTimeMillis()

        val tenDaysAgo = now - 10 * 24 * 60 * 60 * 1000L
        val eightDaysAgo = now - 8 * 24 * 60 * 60 * 1000L
        val threeDaysAgo = now - 3 * 24 * 60 * 60 * 1000L
        val oneHourAgo = now - 60 * 60 * 1000L

        val line1 = "${dateFormat.format(Date(tenDaysAgo))} [STATE_CHANGE] from=A to=B reason=ten_days_old\n"
        val line2 = "${dateFormat.format(Date(eightDaysAgo))} [HANDSHAKE] step=eight_days_old\n"
        val line3 = "${dateFormat.format(Date(threeDaysAgo))} [MEDIA_SECURITY] dtls=three_days_old\n"
        val line4 = "${dateFormat.format(Date(oneHourAgo))} [STATS_SUMMARY] tx_kbps=100 rx_kbps=100 one_hour_old\n"

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        activeFile.writeText(line1 + line2 + line3 + line4)

        // Run pruning with cutoff = 7 days ago
        DeviceLogFiles.pruneOldEntries(now - DeviceLogFiles.MAX_AGE_MS)

        val remainingContent = activeFile.readText()
        assertFalse("10-day-old entry must be pruned", remainingContent.contains("ten_days_old"))
        assertFalse("8-day-old entry must be pruned", remainingContent.contains("eight_days_old"))
        assertTrue("3-day-old entry must be retained", remainingContent.contains("three_days_old"))
        assertTrue("1-hour-old entry must be retained", remainingContent.contains("one_hour_old"))
    }

    @Test
    fun testFailedWriteDoesNotAffectCaller() {
        // Point logger to an unwriteable directory (read-only file instead of directory)
        val dummyFile = File(tempDir, "unwriteable_dir_blocker")
        dummyFile.createNewFile()
        dummyFile.setReadOnly()

        val invalidLogDir = File(dummyFile, "logs") // Cannot create dir inside a file
        DeviceLogFiles.logDir = invalidLogDir

        // Logging calls must execute safely without throwing exceptions to caller
        try {
            DeviceLog.logAppStart("1.0.0", 1)
            DeviceLog.logStateChange("CONNECTED", "RECONNECTING", "loss")
            DeviceLog.logHandshake("HELLO_SENT")
            DeviceLog.logError("Test", "SimulatedFailure")
            DeviceLogFiles.flush()
        } catch (t: Throwable) {
            org.junit.Assert.fail("Logging failure threw an exception to the caller: ${t.message}")
        }
    }

    @Test
    fun testForbiddenDataNeverWritten() {
        val forbiddenIp = "192.168.1.150"
        val forbiddenIp2 = "10.0.0.42"
        val forbiddenUrl = "wss://signal.directvc.example:8787/ws"
        val forbiddenHttp = "https://internal.laptop.tailnet.ts.net"
        val forbiddenSdp = "v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\na=candidate:1 1 UDP 2130706431 192.168.1.5 5000 typ host"
        val forbiddenFingerprint = "a=fingerprint:sha-256 AA:BB:CC:DD"
        val forbiddenPairingCode = "94826153"
        val forbiddenLongSecret = "A".repeat(45)

        DeviceLog.logStateChange("CONNECTED", "FAILED", "Error connecting to $forbiddenIp at $forbiddenUrl with $forbiddenPairingCode")
        DeviceLog.logError("WebRTC", "Failed parsing SDP $forbiddenSdp with $forbiddenFingerprint from $forbiddenIp2")
        DeviceLog.logHandshake("Received secret token $forbiddenLongSecret from $forbiddenHttp")
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        assertTrue("Active log file must exist", activeFile.exists())
        val logContent = activeFile.readText()

        assertFalse("Log must never contain IPv4 addresses", logContent.contains(forbiddenIp))
        assertFalse("Log must never contain IPv4 addresses", logContent.contains(forbiddenIp2))
        assertFalse("Log must never contain WebSocket URLs", logContent.contains(forbiddenUrl))
        assertFalse("Log must never contain HTTP URLs", logContent.contains(forbiddenHttp))
        assertFalse("Log must never contain SDP protocol tokens", logContent.contains("v=0"))
        assertFalse("Log must never contain SDP candidate tokens", logContent.contains("a=candidate"))
        assertFalse("Log must never contain SDP fingerprint tokens", logContent.contains("a=fingerprint"))
        assertFalse("Log must never contain 8-digit pairing codes", logContent.contains(forbiddenPairingCode))
        assertFalse("Log must never contain raw long key tokens", logContent.contains(forbiddenLongSecret))

        // Ensure redaction tags are present
        assertTrue("Log should contain redacted markers", logContent.contains("[REDACTED_IP]"))
        assertTrue("Log should contain redacted markers", logContent.contains("[REDACTED_URL]"))
        assertTrue("Log should contain redacted markers", logContent.contains("[REDACTED_SDP]"))
        assertTrue("Log should contain redacted markers", logContent.contains("[REDACTED_CODE]"))
    }

    @Test
    fun testReleaseLoggingConfiguration() {
        // 1. Release mode: isDebugBuild = false
        DeviceLogFiles.isDebugBuild = false
        var debugStatusDispatched = false
        DeviceLogFiles.onDebugStatusListener = {
            debugStatusDispatched = true
        }

        DeviceLog.logStateChange("WAITING_FOR_PEER", "HANDSHAKE", "peer_present")
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        assertTrue("Release build must still write to the device log file", activeFile.exists())
        assertTrue("Device log file must contain the state change", activeFile.readText().contains("STATE_CHANGE"))
        assertFalse("Release build must NOT dispatch on-screen debug status line", debugStatusDispatched)

        // 2. Debug mode: isDebugBuild = true
        DeviceLogFiles.isDebugBuild = true
        var statusReceived: String? = null
        DeviceLogFiles.onDebugStatusListener = {
            statusReceived = it
        }

        DeviceLog.logHandshake("HELLO_SENT")
        DeviceLogFiles.flush()

        assertNotNull("Debug build must dispatch on-screen debug status line", statusReceived)
        assertTrue("Debug status should contain event name", statusReceived!!.contains("[HANDSHAKE]"))
    }

    @Test
    fun testResetDeletesAllLogs() {
        DeviceLog.logStateChange("A", "B", "test")
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        assertTrue(activeFile.exists())

        DeviceLogFiles.reset()

        assertFalse("Active log file must be deleted on Reset", activeFile.exists())
        val backupFile = File(tempDir, DeviceLogFiles.ROTATED_LOG_FILE)
        assertFalse("Rotated log file must be deleted on Reset", backupFile.exists())
    }

    @Test
    fun testCrashReportLocationScrubbed() {
        val sensitiveMessage = "DO_NOT_LOG_THIS_RAW_MESSAGE_OR_KEY"
        val crash = RuntimeException(sensitiveMessage)
        DeviceLog.logAppCrash(crash)
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        assertTrue("Active log file must exist", activeFile.exists())
        val content = activeFile.readText()

        assertTrue("Must log APP_CRASH event", content.contains("[APP_CRASH]"))
        assertTrue("Must log error type", content.contains("type=RuntimeException"))
        assertTrue("Must log com.directvc class", content.contains("class=com.directvc."))
        assertTrue("Must log method name", content.contains("method=testCrashReportLocationScrubbed"))
        assertTrue("Must log line number", content.contains("line="))
        assertFalse("Must never log the exception message", content.contains(sensitiveMessage))
    }

    @Test
    fun testCodecInfoTruthfulAndRepeatedOnChange() {
        // Unknown must stay unknown, no video/H265 fallback
        DeviceLog.logCodecInfo("", null, null)
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        var content = activeFile.readText()
        assertTrue(content.contains("[CODEC_INFO] codec=unknown encoder=unknown decoder=unknown"))
        assertFalse("Must not fallback to H265", content.contains("video/H265"))

        // Update with known encoder
        DeviceLog.logCodecInfo("video/H265", "c2.qti.hevc.encoder", null)
        DeviceLogFiles.flush()
        content = activeFile.readText()
        assertTrue(content.contains("[CODEC_INFO] codec=video/H265 encoder=c2.qti.hevc.encoder decoder=unknown"))

        // Update with known decoder
        DeviceLog.logCodecInfo("video/H265", "c2.qti.hevc.encoder", "c2.qti.hevc.decoder")
        DeviceLogFiles.flush()
        content = activeFile.readText()
        assertTrue(content.contains("[CODEC_INFO] codec=video/H265 encoder=c2.qti.hevc.encoder decoder=c2.qti.hevc.decoder"))
    }

    @Test
    fun testDiagnosticsFileDeletionAndRetentionPruning() {
        val cacheLogsDir = File(tempDir, "logs")
        cacheLogsDir.mkdirs()
        val diagFile = File(cacheLogsDir, DeviceLogFiles.EXPORT_DIAGNOSTICS_FILE)
        diagFile.writeText("exported diagnostics trace")
        assertTrue(diagFile.exists())

        val dummyContext = object : android.content.ContextWrapper(null) {
            override fun getCacheDir(): File = tempDir
            override fun getApplicationContext(): android.content.Context = this
        }

        // 1. Delete on reset
        DeviceLogFiles.appContext = dummyContext
        DeviceLogFiles.reset()
        assertFalse("Reset must delete directvc-diagnostics.txt", diagFile.exists())

        // 2. Re-create and test explicit delete (app start / share finish)
        diagFile.writeText("exported diagnostics trace 2")
        assertTrue(diagFile.exists())
        DeviceLogFiles.deleteExportedDiagnostics(dummyContext)
        assertFalse("deleteExportedDiagnostics must delete directvc-diagnostics.txt", diagFile.exists())

        // 3. Test 7-day pruning does not delete fresh file, but deletes >7-day-old file
        val now = System.currentTimeMillis()
        val eightDaysAgo = now - 8 * 24 * 60 * 60 * 1000L
        diagFile.writeText("exported diagnostics trace 3")
        diagFile.setLastModified(eightDaysAgo)

        DeviceLogFiles.pruneOldEntries(now - DeviceLogFiles.MAX_AGE_MS)
        assertFalse("Pruning must delete directvc-diagnostics.txt older than 7 days", diagFile.exists())
    }

    @Test
    fun testDeviceCapabilityLoggingEvents() {
        DeviceLog.logDeviceSecurity(34, true, "STRONGBOX")
        DeviceLog.logDeviceCodecs(
            "c2.qti.hevc.encoder",
            "c2.qti.hevc.decoder",
            "c2.qti.avc.encoder",
            "c2.qti.avc.decoder"
        )
        DeviceLog.logDeviceSizes(1920, 1080, 1920, 886, 60)
        DeviceLogFiles.flush()

        val activeFile = File(tempDir, DeviceLogFiles.ACTIVE_LOG_FILE)
        assertTrue(activeFile.exists())
        val content = activeFile.readText()

        assertTrue(content.contains("[DEVICE] sdk=34 strongbox=true key_level=STRONGBOX"))
        assertTrue(content.contains("[DEVICE] encoder_hevc=c2.qti.hevc.encoder decoder_hevc=c2.qti.hevc.decoder encoder_avc=c2.qti.avc.encoder decoder_avc=c2.qti.avc.decoder"))
        assertTrue(content.contains("[DEVICE] camera_size=1920x1080 screen_size=1920x886 screen_fps=60"))
    }
}
