package com.directvc.media

import com.directvc.BuildConfig
import java.io.File
import java.io.IOException

/** ADB controls read from the private debug app directory. */
internal data class CameraQualityTestControls(
    val capKbps: Int? = null,
    val forcedRung: QualityRung? = null,
    val thermalLimited: Boolean? = null
) {
    companion object {
        fun read(filesDir: File): CameraQualityTestControls {
            if (!BuildConfig.DEBUG) return CameraQualityTestControls()
            val config = File(filesDir, "quality_test.conf")
            return try {
                if (config.isFile && config.length() <= 1_024L) parse(config.readText()) else CameraQualityTestControls()
            } catch (_: IOException) {
                CameraQualityTestControls()
            }
        }

        fun parse(config: String): CameraQualityTestControls {
            val fields = config.lineSequence().mapNotNull { line ->
                val split = line.indexOf('=')
                if (split < 1) null else line.take(split).trim() to line.drop(split + 1).trim()
            }.toMap()
            return CameraQualityTestControls(
                capKbps = fields["cap_kbps"]?.toIntOrNull()?.takeIf { it in 1..6_000 },
                forcedRung = QualityRung.entries.firstOrNull { "${it.height}p${it.fps}" == fields["rung"] },
                thermalLimited = when (fields["thermal"]) { "on" -> true; "off" -> false; else -> null }
            )
        }
    }
}
