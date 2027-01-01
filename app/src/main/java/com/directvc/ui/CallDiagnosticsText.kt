package com.directvc.ui

import java.util.Locale

/** The call details page in Android text styles. */
object CallDiagnosticsText {
    /** Colours for [formatStyled]; [column] is where values start (px). */
    data class Palette(val label: Int, val value: Int, val heading: Int, val good: Int, val warn: Int, val bad: Int, val column: Int)

    /** Readable on-screen version: summary chips, sections, label/value columns, colour only for health. */
    fun formatStyled(s: CallDiagnosticsCollector.Snapshot, p: Palette): CharSequence {
        val out = android.text.SpannableStringBuilder()
        fun styled(text: String, vararg spans: Any) {
            val start = out.length
            out.append(text)
            spans.forEach { out.setSpan(it, start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        fun color(c: Int) = android.text.style.ForegroundColorSpan(c)
        fun grade(good: Boolean, ok: Boolean) = if (good) p.good else if (ok) p.warn else p.bad
        fun heading(title: String) {
            out.append("\n")
            styled(title, color(p.heading), android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                android.text.style.RelativeSizeSpan(0.85f))
            out.append("\n")
        }
        fun row(label: String, value: String, valueColor: Int = p.value) {
            styled(label, color(p.label)); out.append('\t'); styled(value, color(valueColor)); out.append('\n')
        }
        fun chip(text: String, c: Int) { styled("● ", color(c)); styled("$text    ", color(p.value)) }
        fun fps(v: Double) = String.format(Locale.US, "%.0f fps", v)
        fun cipher(v: String) = v.removePrefix("TLS_").replace("_WITH_", " ").replace('_', ' ')

        val loss = maxOf(s.videoLossPct, s.audioLossPct)
        val connected = s.transportState == "CONNECTED"
        styled("Live · updates every second\n\n", color(p.label))
        when {
            s.path.contains("DIRECT") -> chip("Direct", p.good)
            s.path.contains("RELAY") -> chip("Relay", p.warn)
            else -> chip("No path yet", p.label)
        }
        if (connected) chip(when {
            s.rttMs < 150 && loss < 2 -> "Good quality"
            s.rttMs < 300 && loss < 5 -> "Fair quality"
            else -> "Poor quality"
        }, grade(s.rttMs < 150 && loss < 2, s.rttMs < 300 && loss < 5))
        chip(if (s.isHardwareEnc) "HW video" else "SW video", if (s.isHardwareEnc) p.good else p.warn)
        out.append("\n")

        heading("CONNECTION")
        row("Path", s.path.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) })
        row("Latency", "${s.rttMs} ms", grade(s.rttMs < 150, s.rttMs < 300))
        row("Status", s.transportState.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }, if (connected) p.good else p.warn)
        heading("NETWORK")
        row("Bitrate", String.format(Locale.US, "↑ %.2f  ↓ %.2f Mbps", s.txVideoMbps, s.rxVideoMbps))
        row("Packet loss", String.format(Locale.US, "video %.1f%% · audio %.1f%%", s.videoLossPct, s.audioLossPct), grade(loss < 2, loss < 5))
        row("Jitter", "video ${s.videoJitterMs} · audio ${s.audioJitterMs} ms")
        heading("VIDEO")
        row("Codec", "${s.videoCodec} · ${if (s.isHardwareEnc) "hardware" else "software"}")
        row("Sending", "${s.txResolution} · ${fps(s.txFps)}", grade(s.txFps >= 24, s.txFps >= 12))
        CallDiagnosticsCollector.cameraQualityLine(s)?.let { row("Camera target", it) }
        row("Receiving", "${s.rxResolution} · ${fps(s.rxFps)}", grade(s.rxFps >= 24, s.rxFps >= 12))
        row("Limit", CallDiagnosticsCollector.qualityLine(s), when (s.qualityLimitation) { "none" -> p.good; "bandwidth", "cpu" -> p.warn; else -> p.value })
        row("Encoder", s.encoderImpl)
        row("Decoder", s.decoderImpl)
        row("Health", "${s.framesDropped} dropped · ${s.freezeCount} freezes", grade(s.freezeCount == 0, s.freezeCount < 3))
        heading("DEVICE")
        row("Thermal", s.thermalStatus.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) },
            grade(s.thermalStatus.startsWith("NORMAL") || s.thermalStatus.startsWith("NONE"), s.thermalStatus.startsWith("LIGHT") || s.thermalStatus.startsWith("MODERATE")))
        row("Memory", "${s.memoryPssMb} MB")
        heading("SECURITY")
        row("Media", cipher(s.srtpCipher))
        row("DTLS", cipher(s.dtlsCipher))
        row("Signaling", "X25519 + AES-256-GCM")
        out.setSpan(android.text.style.TabStopSpan.Standard(p.column), 0, out.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return out
    }
}
