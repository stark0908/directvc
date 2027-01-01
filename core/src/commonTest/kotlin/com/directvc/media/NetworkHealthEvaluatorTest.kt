package com.directvc.media

import com.directvc.testing.assertEquals
import com.directvc.testing.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

class NetworkHealthEvaluatorTest {

    private lateinit var evaluator: NetworkHealthEvaluator

    @BeforeTest
    fun setUp() {
        evaluator = NetworkHealthEvaluator()
    }

    @Test
    fun testInitialStateIsYellow() {
        assertEquals(NetworkAdvisoryState.YELLOW, evaluator.currentState)
    }

    @Test
    fun testLiebigBottleneckPrinciple() {
        // High bandwidth (10 Mbps), low RTT (20 ms), low jitter (5 ms)
        // BUT severe packet loss (12%)
        val state = evaluator.update(
            bweKbps = 10_000,
            rttMs = 20,
            lossPct = 12.0,
            jitterMs = 5
        )
        // First sample starts fast decay
        evaluator.update(10_000, 20, 12.0, 5)
        // Emergency condition triggers RED within 2 samples
        assertEquals(NetworkAdvisoryState.RED, evaluator.currentState)
    }

    @Test
    fun testPromotionRequiresFiveSecondsSustained() {
        // Feed pristine metrics: 8 Mbps, 30 ms RTT, 0.0% loss, 5 ms jitter
        for (i in 1..4) {
            evaluator.update(
                bweKbps = 8_000,
                rttMs = 30,
                lossPct = 0.0,
                jitterMs = 5
            )
            // Before 5 seconds, should not have reached DARK_GREEN yet
            assertTrue(evaluator.currentState.ordinal < NetworkAdvisoryState.DARK_GREEN.ordinal)
        }

        // Keep sustaining until promotion threshold is met
        var reachedGreenOrDark = false
        for (i in 5..10) {
            val state = evaluator.update(
                bweKbps = 8_000,
                rttMs = 30,
                lossPct = 0.0,
                jitterMs = 5
            )
            if (state == NetworkAdvisoryState.GREEN || state == NetworkAdvisoryState.DARK_GREEN) {
                reachedGreenOrDark = true
                break
            }
        }
        assertTrue("Should have promoted after sustained high metrics", reachedGreenOrDark)
    }

    @Test
    fun testFastFailEmergencyOnHighLoss() {
        // Start in good state
        for (i in 1..8) {
            evaluator.update(5_000, 50, 0.5, 10)
        }

        // Emergency loss strikes (9%)
        evaluator.update(5_000, 50, 9.0, 10)
        val stateAfter2Sec = evaluator.update(5_000, 50, 9.0, 10)

        assertEquals(NetworkAdvisoryState.RED, stateAfter2Sec)
    }

    @Test
    fun testFastFailEmergencyOnStarvationBandwidth() {
        evaluator.update(500, 100, 0.0, 10)
        val state = evaluator.update(500, 100, 0.0, 10)
        assertEquals(NetworkAdvisoryState.RED, state)
    }

    @Test
    fun testResetRestoresInitialYellowState() {
        evaluator.update(500, 100, 10.0, 10)
        evaluator.update(500, 100, 10.0, 10)
        assertEquals(NetworkAdvisoryState.RED, evaluator.currentState)

        evaluator.reset()
        assertEquals(NetworkAdvisoryState.YELLOW, evaluator.currentState)
    }
}
