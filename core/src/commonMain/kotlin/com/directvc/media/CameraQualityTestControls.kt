package com.directvc.media

/** Test controls for camera quality. Only debug builds read them. */
data class CameraQualityTestControls(
    val capKbps: Int? = null,
    val forcedRung: QualityRung? = null,
    val thermalLimited: Boolean? = null
) {
    companion object {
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
