package com.directvc.media

import kotlin.math.max
import kotlin.math.min

enum class NetworkAdvisoryState {
    RED,        // Unsuitable for 1080p (< 1.8 Mbps, >= 5% loss, >= 250ms RTT, >= 60ms jitter)
    YELLOW,     // Borderline (1.8-3.2 Mbps, 2-5% loss, 120-250ms RTT, 30-60ms jitter)
    GREEN,      // Good / Recommended (3.2-6.0 Mbps, < 2% loss, < 120ms RTT, < 30ms jitter)
    DARK_GREEN  // Pristine / Broadcast-grade (>= 6.0 Mbps, < 0.5% loss, < 60ms RTT, < 12ms jitter)
}

class NetworkHealthEvaluator {

    var smoothedScore: Double = 50.0 // Initial neutral state
        private set
    var currentState: NetworkAdvisoryState = NetworkAdvisoryState.YELLOW
        private set

    private var candidateState: NetworkAdvisoryState = NetworkAdvisoryState.YELLOW
    private var candidateDurationSec: Int = 0
    private var emergencyDurationSec: Int = 0

    companion object {
        private const val ALPHA_DOWN = 0.50  // Rapid drop on degradation (~1.5s time constant)
        private const val ALPHA_UP = 0.20    // Conservative ramp on recovery (~4.5s time constant)
        private const val PROMOTION_SUSTAIN_SEC = 5
        private const val DEMOTION_SUSTAIN_SEC = 3
        private const val EMERGENCY_SUSTAIN_SEC = 2
    }

    fun reset() {
        smoothedScore = 50.0
        currentState = NetworkAdvisoryState.YELLOW
        candidateState = NetworkAdvisoryState.YELLOW
        candidateDurationSec = 0
        emergencyDurationSec = 0
    }

    /**
     * Called at 1 Hz from CallDiagnosticsCollector ticker.
     * Returns the smoothed, hysteresis-filtered NetworkAdvisoryState.
     */
    fun update(
        bweKbps: Int,
        rttMs: Int,
        lossPct: Double,
        jitterMs: Int
    ): NetworkAdvisoryState {
        // 1. Calculate raw sub-scores in [0..100]
        val sBwe = calculateBweScore(bweKbps)
        val sLoss = calculateLossScore(lossPct)
        val sRtt = calculateRttScore(rttMs)
        val sJit = calculateJitterScore(jitterMs)

        // 2. Liebig's Law of the Minimum (Bottleneck Principle)
        val rawScore = min(min(sBwe, sLoss), min(sRtt, sJit))

        // 3. Dual-Rate Asymmetric EMA
        val alpha = if (rawScore < smoothedScore) ALPHA_DOWN else ALPHA_UP
        smoothedScore = (alpha * rawScore) + ((1.0 - alpha) * smoothedScore)

        // 4. Circuit Breaker / Fast-Fail Emergency Condition (loss >= 8% or BWE < 1000 kbps)
        val isEmergency = (lossPct >= 8.0 || (bweKbps in 1..999))
        if (isEmergency) {
            emergencyDurationSec++
            if (emergencyDurationSec >= EMERGENCY_SUSTAIN_SEC) {
                currentState = NetworkAdvisoryState.RED
                candidateState = NetworkAdvisoryState.RED
                candidateDurationSec = 0
                return currentState
            }
        } else {
            emergencyDurationSec = 0
        }

        // 5. Instantaneous band classification with 4-point deadband hysteresis
        val sampleBand = classifyScoreWithDeadband(smoothedScore, currentState)

        // 6. Multi-tier Time Hysteresis State Machine
        if (sampleBand == currentState) {
            candidateState = currentState
            candidateDurationSec = 0
        } else {
            if (sampleBand == candidateState) {
                candidateDurationSec++
                val requiredDuration = if (sampleBand.ordinal > currentState.ordinal) {
                    PROMOTION_SUSTAIN_SEC // 5s sustain to upgrade
                } else {
                    DEMOTION_SUSTAIN_SEC  // 3s sustain to downgrade
                }

                if (candidateDurationSec >= requiredDuration) {
                    currentState = sampleBand
                    candidateDurationSec = 0
                }
            } else {
                candidateState = sampleBand
                candidateDurationSec = 1
            }
        }

        return currentState
    }

    private fun calculateBweScore(bwe: Int): Double = when {
        bwe < 1000 -> 0.0
        bwe < 1800 -> ((bwe - 1000) / 800.0) * 40.0
        bwe < 3200 -> 40.0 + ((bwe - 1800) / 1400.0) * 30.0
        bwe < 6000 -> 70.0 + ((bwe - 3200) / 2800.0) * 20.0
        else -> min(100.0, 90.0 + ((bwe - 6000) / 2000.0) * 10.0)
    }

    private fun calculateLossScore(loss: Double): Double = when {
        loss < 0.5 -> 100.0 - (loss / 0.5) * 10.0
        loss < 2.0 -> 90.0 - ((loss - 0.5) / 1.5) * 20.0
        loss < 5.0 -> 70.0 - ((loss - 2.0) / 3.0) * 30.0
        else -> max(0.0, 40.0 - ((loss - 5.0) / 5.0) * 40.0)
    }

    private fun calculateRttScore(rtt: Int): Double = when {
        rtt < 60 -> 100.0 - (rtt / 60.0) * 10.0
        rtt < 120 -> 90.0 - ((rtt - 60) / 60.0) * 20.0
        rtt < 250 -> 70.0 - ((rtt - 120) / 130.0) * 30.0
        else -> max(0.0, 40.0 - ((rtt - 250) / 250.0) * 40.0)
    }

    private fun calculateJitterScore(jit: Int): Double = when {
        jit < 12 -> 100.0 - (jit / 12.0) * 10.0
        jit < 30 -> 90.0 - ((jit - 12) / 18.0) * 20.0
        jit < 60 -> 70.0 - ((jit - 30) / 30.0) * 30.0
        else -> max(0.0, 40.0 - ((jit - 60) / 60.0) * 40.0)
    }

    private fun classifyScoreWithDeadband(
        score: Double,
        current: NetworkAdvisoryState
    ): NetworkAdvisoryState {
        return when (current) {
            NetworkAdvisoryState.RED -> if (score >= 42.0) NetworkAdvisoryState.YELLOW else NetworkAdvisoryState.RED
            NetworkAdvisoryState.YELLOW -> when {
                score < 38.0 -> NetworkAdvisoryState.RED
                score >= 72.0 -> NetworkAdvisoryState.GREEN
                else -> NetworkAdvisoryState.YELLOW
            }
            NetworkAdvisoryState.GREEN -> when {
                score < 68.0 -> NetworkAdvisoryState.YELLOW
                score >= 92.0 -> NetworkAdvisoryState.DARK_GREEN
                else -> NetworkAdvisoryState.GREEN
            }
            NetworkAdvisoryState.DARK_GREEN -> if (score < 88.0) NetworkAdvisoryState.GREEN else NetworkAdvisoryState.DARK_GREEN
        }
    }
}
