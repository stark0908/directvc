package com.directvc.session

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class DefaultSessionSchedulerTest {
    @Test fun aNewTimerReplacesTheOldOneAndTheClockIsTheWallClock() {
        val scheduler = DefaultSessionScheduler()
        val done = mutableListOf<String>()
        scheduler.postDelayed(10, "t") { done += "old" }
        scheduler.postDelayed(20, "t") { done += "new" }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        assertEquals(listOf("new"), done)
        assertTrue(kotlin.math.abs(scheduler.currentTimeMillis() - System.currentTimeMillis()) < 5_000)
    }
}
