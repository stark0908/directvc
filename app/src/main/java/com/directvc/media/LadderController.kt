package com.directvc.media

internal enum class QualityReason { MODE, HEAT, NETWORK, QP }

internal data class LadderDecision(val rung: QualityRung, val reason: QualityReason, val climbWaitSeconds: Int)

/** Advances on fresh samples from the one second stats ticker. Gaps do not count toward any timers. */
internal class LadderController(
    initialCeiling: QualityRung,
    private val nowMs: () -> Long,
    initialRung: QualityRung = initialCeiling
) {
    private var ceiling = initialCeiling
    private var rung = minOf(initialRung, initialCeiling)
    private var reason = QualityReason.MODE
    private var lastSampleAtMs: Long? = null
    private var activeSeconds = 0L
    private var climbWait = INITIAL_CLIMB_WAIT
    private var lastClimb: Long? = null
    private var lastDrop: Long? = null
    private var qpBlockedRung: QualityRung? = null
    private var qpBlockedUntil = 0L
    private var lowSamples = 0
    private var lowSum = 0L
    private var highQpSamples = 0
    private var climbSamples = 0
    private var climbSupport = initialCeiling
    private var cautiousClimb = true

    val decision: LadderDecision get() = LadderDecision(rung, reason, climbWait)

    fun setCeiling(next: QualityRung, cause: QualityReason): LadderDecision {
        if (ceiling == next) return decision
        ceiling = next
        climbSamples = 0
        cautiousClimb = true
        if (rung > ceiling) changeRung(ceiling, cause)
        return decision
    }

    fun pause() {
        resetWindows()
        cautiousClimb = true
    }

    fun sample(uploadKbps: Int?, avgQp: Double?, connected: Boolean, now: Long = nowMs()): LadderDecision {
        if (!connected || uploadKbps == null) {
            pause()
            return decision
        }
        lastSampleAtMs?.let { previous ->
            if (now <= previous) return decision
            if (now - previous >= MISSING_SAMPLE_GAP_MS) pause()
        }
        lastSampleAtMs = now
        activeSeconds++
        val budget = uploadKbps.coerceAtLeast(0)

        if (budget < rung.minUploadKbps) {
            lowSum += budget
            lowSamples++
            if (lowSamples == DROP_SAMPLES) {
                val target = QualityLadder.rungFor((lowSum / DROP_SAMPLES).toInt(), ceiling)
                drop(target, QualityReason.NETWORK)
                return decision
            }
        } else {
            lowSamples = 0
            lowSum = 0
        }

        highQpSamples = if (avgQp != null && avgQp >= QP_THRESHOLD) highQpSamples + 1 else 0
        if (highQpSamples >= QP_SAMPLES && rung > QualityRung.P144_15) {
            qpBlockedRung = rung
            qpBlockedUntil = activeSeconds + QP_BLOCK_SECONDS
            drop(QualityRung.entries[rung.ordinal - 1], QualityReason.QP)
            return decision
        }

        lastDrop?.let { if (activeSeconds - it >= CALM_SECONDS) climbWait = INITIAL_CLIMB_WAIT }
        var supported = QualityLadder.rungFor(budget, ceiling)
        qpBlockedRung?.let { blocked ->
            if (activeSeconds < qpBlockedUntil) {
                supported = minOf(supported, QualityRung.entries[blocked.ordinal - 1])
            } else {
                qpBlockedRung = null
            }
        }
        if (supported <= rung) {
            climbSamples = 0
            cautiousClimb = true
            return decision
        }
        climbSupport = if (climbSamples == 0) supported else minOf(climbSupport, supported)
        climbSamples++
        if (climbSamples >= climbWait) {
            val next = if (cautiousClimb) QualityRung.entries[climbSupport.ordinal - 1]
                else QualityRung.entries[rung.ordinal + 1]
            cautiousClimb = false
            climbSamples = 0
            if (next > rung) {
                lastClimb = activeSeconds
                changeRung(next, QualityReason.NETWORK)
            }
        }
        return decision
    }

    private fun drop(target: QualityRung, cause: QualityReason) {
        lastClimb?.let {
            if (activeSeconds - it < BOUNCE_SECONDS) climbWait = (climbWait * 2).coerceAtMost(MAX_CLIMB_WAIT)
            lastClimb = null
        }
        lastDrop = activeSeconds
        cautiousClimb = true
        changeRung(target, cause)
    }

    private fun changeRung(next: QualityRung, cause: QualityReason) {
        rung = next
        reason = cause
        resetWindows()
    }

    private fun resetWindows() {
        lowSamples = 0
        lowSum = 0
        highQpSamples = 0
        climbSamples = 0
    }

    private companion object {
        const val DROP_SAMPLES = 3
        const val INITIAL_CLIMB_WAIT = 3
        const val MAX_CLIMB_WAIT = 12
        const val BOUNCE_SECONDS = 30L
        const val CALM_SECONDS = 60L
        const val QP_THRESHOLD = 36.0
        const val QP_SAMPLES = 5
        const val QP_BLOCK_SECONDS = 30L
        const val MISSING_SAMPLE_GAP_MS = 2_000L
    }
}
