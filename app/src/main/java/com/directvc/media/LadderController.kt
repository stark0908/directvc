package com.directvc.media

import com.directvc.media.QualityRung.P144_15

internal enum class QualityReason { MODE, HEAT, NETWORK }

internal data class LadderDecision(val rung: QualityRung, val reason: QualityReason, val climbWaitSeconds: Int)

/** Uses elapsed time covered by fresh stats. Pauses and stats gaps break the estimate history. */
internal class LadderController(
    initialMode: VideoQualityMode,
    private val nowMs: () -> Long,
    initialRung: QualityRung = QualityLadder.top(initialMode)
) {
    private data class Estimate(val atMs: Long, val kbps: Int)

    private var path = QualityLadder.pathFor(initialMode)
    private var ceiling = path.top
    private var rung = path.fit(initialRung, ceiling)
    private var reason = QualityReason.MODE
    private var lastSampleAtMs: Long? = null
    private var continuous = false
    private var activeMs = 0L
    private var climbWaitSeconds = INITIAL_CLIMB_SECONDS
    private var lastClimb: Long? = null
    private var lastDrop: Long? = null
    private val estimates = ArrayDeque<Estimate>()

    val decision: LadderDecision get() = LadderDecision(rung, reason, climbWaitSeconds)

    fun setCeiling(mode: VideoQualityMode, thermalLimited: Boolean, cause: QualityReason): LadderDecision {
        val nextPath = QualityLadder.pathFor(mode)
        val nextCeiling = nextPath.ceiling(thermalLimited)
        if (nextPath === path && nextCeiling == ceiling) return decision

        val nextRung = if (cause == QualityReason.MODE && nextCeiling > ceiling) nextCeiling
            else nextPath.fit(rung, nextCeiling)
        path = nextPath
        ceiling = nextCeiling
        estimates.clear()
        if (nextRung != rung) {
            rung = nextRung
            reason = cause
        }
        return decision
    }

    fun pause() {
        continuous = false
        estimates.clear()
    }

    fun sample(uploadKbps: Int?, connected: Boolean, now: Long = nowMs()): LadderDecision {
        if (!connected || uploadKbps == null) {
            pause()
            return decision
        }
        val previous = lastSampleAtMs
        if (previous != null && now <= previous) return decision
        val elapsed = previous?.let { now - it } ?: 0L
        if (elapsed >= MISSING_SAMPLE_GAP_MS) pause()
        if (continuous) activeMs += elapsed
        continuous = true
        lastSampleAtMs = now

        val estimate = Estimate(now, uploadKbps.coerceAtLeast(0))
        estimates.addLast(estimate)
        val keepFrom = now - MAX_CLIMB_SECONDS * 1_000L
        while (estimates.size > 1 && estimates[1].atMs <= keepFrom) estimates.removeFirst()

        lastDrop?.let {
            if (activeMs - it >= CALM_MS) {
                climbWaitSeconds = INITIAL_CLIMB_SECONDS
                lastDrop = null
            }
        }

        val next = nextRung(now)
        if (next != rung) {
            if (next < rung) {
                lastClimb?.let {
                    if (activeMs - it < BOUNCE_MS) {
                        climbWaitSeconds = (climbWaitSeconds * 2).coerceAtMost(MAX_CLIMB_SECONDS)
                    }
                }
                lastClimb = null
                lastDrop = activeMs
            } else {
                lastClimb = activeMs
            }
            rung = next
            reason = QualityReason.NETWORK
            estimates.clear()
            estimates.addLast(estimate)
        }
        return decision
    }

    private fun nextRung(now: Long): QualityRung {
        val dropLevel = path.dropKbps(rung)
        if (dropLevel != null) {
            val emergency = average(now, EMERGENCY_MS)
            if (emergency != null && emergency < QualityLadder.EMERGENCY_KBPS) return P144_15
            val drop = average(now, DROP_MS)
            if (drop != null && drop < dropLevel) return path.dropFrom(rung)
        }

        val climbWaitMs = climbWaitSeconds * 1_000L
        if (rung < path.top && ceiling == path.top) {
            val climb = average(now, climbWaitMs)
            if (climb != null && climb >= path.topClimbKbps) return path.top
        }
        if (rung == P144_15 && now - estimates.first().atMs >= climbWaitMs) {
            val floorExit = average(now, FLOOR_EXIT_MS)
            if (floorExit != null && floorExit >= path.floorExitKbps) return path.bad
        }
        return rung
    }

    /** Each estimate covers the interval until the next sample, clipped to the requested window. */
    private fun average(now: Long, windowMs: Long): Double? {
        val cutoff = now - windowMs
        if (estimates.first().atMs > cutoff) return null
        var weightedKbps = 0L
        var end = now
        for (index in estimates.lastIndex downTo 0) {
            val estimate = estimates[index]
            val start = maxOf(estimate.atMs, cutoff)
            weightedKbps += (end - start) * estimate.kbps
            if (start == cutoff) break
            end = start
        }
        return weightedKbps.toDouble() / windowMs
    }

    private companion object {
        const val DROP_MS = 10_000L
        const val EMERGENCY_MS = 5_000L
        const val FLOOR_EXIT_MS = 10_000L
        const val INITIAL_CLIMB_SECONDS = 5
        const val MAX_CLIMB_SECONDS = 20
        const val BOUNCE_MS = 60_000L
        const val CALM_MS = 60_000L
        const val MISSING_SAMPLE_GAP_MS = 2_000L
    }
}
