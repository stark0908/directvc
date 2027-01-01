package com.directvc.ui

import com.directvc.ui.CallDiagnosticsPage.Tone

/** The call details page in Android text styles. */
object CallDiagnosticsText {
    /** Colours for [formatStyled]; [column] is where values start (px). */
    data class Palette(val label: Int, val value: Int, val heading: Int, val good: Int, val warn: Int, val bad: Int, val column: Int)

    /** Readable on-screen version: summary chips, sections, label/value columns, colour only for health. */
    fun formatStyled(s: CallDiagnosticsCollector.Snapshot, p: Palette): CharSequence {
        val page = CallDiagnosticsPage.of(s)
        val out = android.text.SpannableStringBuilder()
        fun styled(text: String, vararg spans: Any) {
            val start = out.length
            out.append(text)
            spans.forEach { out.setSpan(it, start, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        fun color(c: Int) = android.text.style.ForegroundColorSpan(c)
        fun color(tone: Tone) = color(when (tone) {
            Tone.PLAIN -> p.value
            Tone.QUIET -> p.label
            Tone.GOOD -> p.good
            Tone.WARN -> p.warn
            Tone.BAD -> p.bad
        })

        styled("${CallDiagnosticsPage.INTRO}\n\n", color(p.label))
        page.chips.forEach { styled("● ", color(it.tone)); styled("${it.text}    ", color(p.value)) }
        out.append("\n")
        page.sections.forEach { section ->
            out.append("\n")
            styled(section.title, color(p.heading), android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                android.text.style.RelativeSizeSpan(0.85f))
            out.append("\n")
            section.rows.forEach { styled(it.label, color(p.label)); out.append('\t'); styled(it.value, color(it.tone)); out.append('\n') }
        }
        out.setSpan(android.text.style.TabStopSpan.Standard(p.column), 0, out.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return out
    }
}
