package com.directvc.ui

import com.directvc.common.fixed

/** What the developer diagnostics screen says and how healthy each value is. The apps only draw it. */
data class CallDiagnosticsPage(val chips: List<Chip>, val sections: List<Section>) {
    enum class Tone { PLAIN, QUIET, GOOD, WARN, BAD }
    data class Chip(val text: String, val tone: Tone)
    data class Row(val label: String, val value: String, val tone: Tone = Tone.PLAIN)
    data class Section(val title: String, val rows: List<Row>)

    companion object {
        const val INTRO = "Live · updates every second"

        fun of(s: CallDiagnosticsCollector.Snapshot): CallDiagnosticsPage {
            fun grade(good: Boolean, ok: Boolean) = if (good) Tone.GOOD else if (ok) Tone.WARN else Tone.BAD
            fun fps(v: Double) = "${v.fixed(0)} fps"
            fun cipher(v: String) = v.removePrefix("TLS_").replace("_WITH_", " ").replace('_', ' ')
            fun sentence(v: String) = v.lowercase().replaceFirstChar { it.titlecase() }

            val loss = maxOf(s.videoLossPct, s.audioLossPct)
            val connected = s.transportState == "CONNECTED"
            val chips = listOfNotNull(
                when {
                    s.path.contains("DIRECT") -> Chip("Direct", Tone.GOOD)
                    s.path.contains("RELAY") -> Chip("Relay", Tone.WARN)
                    else -> Chip("No path yet", Tone.QUIET)
                },
                if (connected) Chip(when {
                    s.rttMs < 150 && loss < 2 -> "Good quality"
                    s.rttMs < 300 && loss < 5 -> "Fair quality"
                    else -> "Poor quality"
                }, grade(s.rttMs < 150 && loss < 2, s.rttMs < 300 && loss < 5)) else null,
                if (s.isHardwareEnc) Chip("HW video", Tone.GOOD) else Chip("SW video", Tone.WARN)
            )
            return CallDiagnosticsPage(chips, listOf(
                Section("CONNECTION", listOf(
                    Row("Path", sentence(s.path)),
                    Row("Latency", "${s.rttMs} ms", grade(s.rttMs < 150, s.rttMs < 300)),
                    Row("Status", sentence(s.transportState), if (connected) Tone.GOOD else Tone.WARN)
                )),
                Section("NETWORK", listOf(
                    Row("Bitrate", "↑ ${s.txVideoMbps.fixed(2)}  ↓ ${s.rxVideoMbps.fixed(2)} Mbps"),
                    Row("Packet loss", "video ${s.videoLossPct.fixed(1)}% · audio ${s.audioLossPct.fixed(1)}%", grade(loss < 2, loss < 5)),
                    Row("Jitter", "video ${s.videoJitterMs} · audio ${s.audioJitterMs} ms")
                )),
                Section("VIDEO", listOfNotNull(
                    Row("Codec", "${s.videoCodec} · ${if (s.isHardwareEnc) "hardware" else "software"}"),
                    Row("Sending", "${s.txResolution} · ${fps(s.txFps)}", grade(s.txFps >= 24, s.txFps >= 12)),
                    CallDiagnosticsCollector.cameraQualityLine(s)?.let { Row("Camera target", it) },
                    Row("Receiving", "${s.rxResolution} · ${fps(s.rxFps)}", grade(s.rxFps >= 24, s.rxFps >= 12)),
                    Row("Limit", CallDiagnosticsCollector.qualityLine(s), when (s.qualityLimitation) {
                        "none" -> Tone.GOOD
                        "bandwidth", "cpu" -> Tone.WARN
                        else -> Tone.PLAIN
                    }),
                    Row("Encoder", s.encoderImpl),
                    Row("Decoder", s.decoderImpl),
                    Row("Health", "${s.framesDropped} dropped · ${s.freezeCount} freezes", grade(s.freezeCount == 0, s.freezeCount < 3))
                )),
                Section("DEVICE", listOf(
                    Row("Thermal", sentence(s.thermalStatus), grade(
                        s.thermalStatus.startsWith("NORMAL") || s.thermalStatus.startsWith("NONE"),
                        s.thermalStatus.startsWith("LIGHT") || s.thermalStatus.startsWith("MODERATE"))),
                    Row("Memory", "${s.memoryPssMb} MB")
                )),
                Section("SECURITY", listOf(
                    Row("Media", cipher(s.srtpCipher)),
                    Row("DTLS", cipher(s.dtlsCipher)),
                    Row("Signaling", "X25519 + AES-256-GCM")
                ))
            ))
        }
    }
}
