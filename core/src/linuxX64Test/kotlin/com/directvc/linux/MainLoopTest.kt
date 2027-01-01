package com.directvc.linux

import com.directvc.testing.assertEquals
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test

class MainLoopTest {
    private var now = 0L
    private var wakes = 0
    private var planned = -1L
    private val loop = MainLoop({ wakes++ }, { planned = it }, { now })
    private val done = mutableListOf<String>()

    @Test fun timersRunInOrderOnceDue() {
        val scheduler = loop.newScheduler()
        scheduler.postDelayed(200, "b") { done += "b" }
        scheduler.postDelayed(100, "a") { done += "a" }
        assertEquals(100L, planned)
        loop.tick()
        assertEquals(emptyList<String>(), done)
        now = 250
        loop.tick()
        assertEquals(listOf("a", "b"), done)
        assertEquals(-1L, planned)
    }

    @Test fun aNewTimerReplacesTheOldOneWithTheSameTokenOfTheSameOwner() {
        val one = loop.newScheduler()
        val two = loop.newScheduler()
        one.postDelayed(10, "t") { done += "old" }
        one.postDelayed(20, "t") { done += "new" }
        two.postDelayed(20, "t") { done += "other" }
        now = 30
        loop.tick()
        assertEquals(listOf("new", "other"), done)
    }

    @Test fun aTimerCanCancelAnotherThatIsAlsoDue() {
        val scheduler = loop.newScheduler()
        scheduler.postDelayed(1, "a") { scheduler.cancel("b") }
        scheduler.postDelayed(2, "b") { done += "b" }
        now = 5
        loop.tick()
        assertEquals(emptyList<String>(), done)
    }

    @Test fun workPostedWhileRunningWaitsForTheNextTurn() {
        loop.post { done += "1"; loop.post { done += "2" } }
        loop.tick()
        assertEquals(listOf("1"), done)
        assertEquals(3, wakes) // two posts, and one because something was left
        loop.tick()
        assertEquals(listOf("1", "2"), done)
    }

    @OptIn(ObsoleteWorkersApi::class)
    @Test fun otherThreadsNeverRunWorkThemselves() {
        val worker = Worker.start()
        worker.execute(TransferMode.SAFE, { this }) { it.loop.run { it.done += "x" } }.result
        assertEquals(emptyList<String>(), done)
        loop.tick()
        assertEquals(listOf("x"), done)
        loop.run { done += "y" }
        assertEquals(listOf("x", "y"), done)
        worker.requestTermination().result
    }
}
