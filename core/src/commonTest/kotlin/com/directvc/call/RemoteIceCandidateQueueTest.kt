package com.directvc.call

import com.directvc.testing.*
import kotlin.test.Test

class RemoteIceCandidateQueueTest {
    @Test fun earlyCandidatesWaitForSuccessfulDescriptionAndKeepOrder() {
        val added = mutableListOf<String>()
        val queue = RemoteIceCandidateQueue<String> { added.add(it) }
        queue.add("host")
        queue.add("srflx")
        queue.beginDescription()
        assertTrue(added.isEmpty())
        queue.descriptionSucceeded()
        queue.add("late")
        assertEquals(listOf("host", "srflx", "late"), added)
    }

    @Test fun failedDescriptionDoesNotDrainAndCloseDiscardsOldCandidates() {
        val added = mutableListOf<String>()
        val queue = RemoteIceCandidateQueue<String> { added.add(it) }
        queue.beginDescription()
        queue.add("old")
        assertTrue(added.isEmpty())
        queue.clear()
        queue.add("new")
        queue.descriptionSucceeded()
        assertEquals(listOf("new"), added)
        queue.beginDescription()
        queue.add("restart")
        assertEquals(1, added.size)
        queue.descriptionSucceeded()
        assertEquals(listOf("new", "restart"), added)
    }
}
