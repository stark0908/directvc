package com.directvc.media

internal enum class QualityReason { MODE, HEAT, NETWORK }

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
    private var lowSamples = 0
    private var lowSum = 0L
    private var emergencySamples = 0
    private var climbSamples = 0
    private var climbSupport = initialCeiling

    val decision: LadderDecision get() = LadderDecision(rung, reason, climbWait)

    fun setCeiling(next: QualityRung, cause: QualityReason): LadderDecision {
        if (ceiling == next) return decision
        ceiling = next
        climbSamples = 0
        if (rung > ceiling) changeRung(ceiling, cause)
        return decision
    }

    fun pause() = resetWindows()

    fun sample(uploadKbps: Int?, connected: Boolean, now: Long = nowMs()): LadderDecision {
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

        lastDrop?.let {
            if (activeSeconds - it >= CALM_SECONDS) {
                climbWait = INITIAL_CLIMB_WAIT
                lastDrop = null
            }
        }

        if (budget < rung.floorKbps) {
            lowSum += budget
            lowSamples++
            emergencySamples = if (budget < QualityLadder.emergencyKbps) emergencySamples + 1 else 0
            if (emergencySamples == EMERGENCY_DROP_SAMPLES) {
                // All five estimates are below the 270p floor, so their mean is too.
                drop(budget)
                return decision
            }
            if (lowSamples == DROP_SAMPLES) {
                drop((lowSum / lowSamples).toInt())
                return decision
            }
        } else {
            lowSamples = 0
            lowSum = 0
            emergencySamples = 0
        }

        val supported = QualityLadder.rungFor(budget, ceiling)
        if (supported <= rung) {
            climbSamples = 0
            return decision
        }
        climbSupport = if (climbSamples == 0) supported else minOf(climbSupport, supported)
        climbSamples++
        if (climbSamples >= climbWait) {
            lastClimb = activeSeconds
            changeRung(climbSupport, QualityReason.NETWORK)
        }
        return decision
    }

    private fun drop(averageKbps: Int) {
        lastClimb?.let {
            if (activeSeconds - it < BOUNCE_SECONDS) climbWait = (climbWait * 2).coerceAtMost(MAX_CLIMB_WAIT)
            lastClimb = null
        }
        lastDrop = activeSeconds
        changeRung(QualityLadder.dropTarget(rung, averageKbps), QualityReason.NETWORK)
    }

    private fun changeRung(next: QualityRung, cause: QualityReason) {
        rung = next
        reason = cause
        resetWindows()
    }

    private fun resetWindows() {
        lowSamples = 0
        lowSum = 0
        emergencySamples = 0
        climbSamples = 0
    }

    private companion object {
        const val DROP_SAMPLES = 10
        const val EMERGENCY_DROP_SAMPLES = 5
        const val INITIAL_CLIMB_WAIT = 3
        const val MAX_CLIMB_WAIT = 12
        const val BOUNCE_SECONDS = 60L
        const val CALM_SECONDS = 60L
        const val MISSING_SAMPLE_GAP_MS = 2_000L
    }
}
