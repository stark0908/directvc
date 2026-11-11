package com.directvc.ui

import com.directvc.app.*
import com.directvc.call.*
import com.directvc.common.Observable
import com.directvc.session.SessionScheduler
import com.directvc.session.TestWebRtcEngine
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.VideoSink

class WorkflowLifetimeTest {
    private class Scheduler : SessionScheduler {
        val tasks = mutableMapOf<Any, () -> Unit>()
        override fun postDelayed(delayMs: Long, token: Any, action: () -> Unit) { tasks[token] = action }
        override fun cancel(token: Any) { tasks.remove(token) }
        override fun currentTimeMillis() = 1000L
    }
    private class Engine : IWebRtcEngine by TestWebRtcEngine() {
        override val isCipherVerified = true
        var local: VideoSink? = null
        var remote: VideoSink? = null
        var closed = 0
        override fun attachLocalSink(sink: VideoSink) { local = sink }
        override fun attachRemoteSink(sink: VideoSink) { remote = sink }
        override fun detachSinks() { local = null; remote = null }
        override fun close() { closed++; detachSinks() }
    }
    private fun sinks() = VideoSinks(VideoSink {}, VideoSink {})
    private class Rig {
        val scheduler = Scheduler()
        val media = Observable(MediaModel())
        val video = CallVideoAttachment()
        val store = CallOwnerStore {
            val owner = CallOwners(CallController(scheduler) {}, MediaController())
            owner.detachObservers = owner.media.changes.observe(media::set)
            owner
        }
        var engines = 0
        fun active(): CallOwners {
            val owner = store.begin()
            owner.call.dispatch(CallEvent.Start("a", true))
            owner.call.dispatch(CallEvent.Accepted("a"))
            owner.call.dispatch(CallEvent.Connecting("a"))
            owner.call.dispatch(CallEvent.PhaseChanged("a", CallPhase.ACTIVE, 1000))
            owner.media.begin("a", true)
            val engine = Engine().also { engines++ }
            video.replaceEngine(engine)
            owner.media.attachEngine("a", engine)
            owner.media.focus("a", true)
            return owner
        }
    }

    @Test fun recreationKeepsOneEngineOwnersAndCurrentMediaFacts() {
        val rig = Rig()
        val owners = rig.active()
        owners.media.mute("a", true)
        owners.media.peer("a", PeerMediaFacts(cameraOn = false, micMuted = true))
        val oldViews = sinks()
        val detachOld = rig.video.attach(oldViews)
        var oldRenders = 0
        val detachObserver = rig.media.observe { oldRenders++ }
        detachObserver()
        detachOld()
        assertNull(rig.video.current)
        val engine = rig.video.engine as Engine
        assertNull(engine.local)
        assertNull(engine.remote)
        // Call callbacks continue updating facts while no view is attached.
        owners.media.peer("a", owners.media.state.peer.copy(audioPaused = true))
        assertEquals(1, oldRenders)
        val newViews = sinks()
        val detachNew = rig.video.attach(newViews)
        var restored: MediaModel? = null
        val detachNewObserver = rig.media.observe { restored = it }
        assertSame(owners, rig.store.current)
        assertSame(engine, rig.video.engine)
        assertSame(newViews.local, engine.local)
        assertTrue(restored!!.micMuted)
        assertTrue(restored!!.peer.micMuted)
        assertTrue(restored!!.peer.audioPaused)
        assertEquals(1, rig.engines)
        assertEquals(0, engine.closed)
        detachNewObserver()
        detachNew()
        assertNull(rig.video.current)
        assertNull(engine.local)
        assertNull(engine.remote)
    }

    @Test fun oldDetachCannotRemoveReplacementViews() {
        val video = CallVideoAttachment()
        val engine = Engine()
        video.replaceEngine(engine)
        val detachOld = video.attach(sinks())
        val replacement = sinks()
        val detachNew = video.attach(replacement)
        detachOld()
        assertSame(replacement, video.current)
        assertSame(replacement.local, engine.local)
        detachNew()
        detachNew()
        assertNull(video.current)
        assertNull(engine.local)
        assertEquals(0, engine.closed)
    }

    @Test fun engineReplacementDetachesOldSinksAndAttachesCurrentViewsOnly() {
        val video = CallVideoAttachment()
        val views = sinks()
        val detach = video.attach(views)
        val old = Engine()
        video.replaceEngine(old)
        val replacement = Engine()
        video.replaceEngine(replacement)
        assertNull(old.local)
        assertNull(old.remote)
        assertSame(views.local, replacement.local)
        detach()
        video.replaceEngine(null)
        assertNull(video.engine)
        assertNull(video.current)
    }

    @Test fun failedNativeDetachClearsViewLeaseAndReportsFailureToRetainedOwner() {
        val failures = mutableListOf<IWebRtcEngine>()
        val video = CallVideoAttachment { engine, _ -> failures.add(engine) }
        var failDetach = false
        val native = object : IWebRtcEngine by TestWebRtcEngine() {
            override fun detachSinks() { if (failDetach) throw IllegalStateException() }
        }
        video.replaceEngine(native)
        val detach = video.attach(sinks())
        failDetach = true
        detach()
        assertNull(video.current)
        assertEquals(listOf(native), failures)
        video.replaceEngine(null)
        assertNull(video.engine)
    }

    @Test fun queuedObserverDeliveryCanBeDetachedWithoutDiscardingRetainedFacts() {
        val facts = Observable("ringing")
        val delivered = mutableListOf<String>()
        val detach = facts.observe(delivered::add)
        detach()
        facts.set("connected")
        assertEquals(listOf("ringing"), delivered)
        val replacement = mutableListOf<String>()
        val stop = facts.observe(replacement::add)
        assertEquals(listOf("connected"), replacement)
        stop()
    }

    @Test fun observerDetachedDuringAnEmissionDoesNotReceiveItsCapturedDelivery() {
        val facts = Observable("ringing")
        var detachOld: () -> Unit = {}
        val detachFirst = facts.observe { if (it == "connected") detachOld() }
        val old = mutableListOf<String>()
        detachOld = facts.observe(old::add)
        facts.set("connected")
        assertEquals(listOf("ringing"), old)
        detachFirst()
    }

    @Test fun configurationDetachPreservesForegroundWorkflowsAndLateOldStopIsIgnored() {
        val changes = mutableListOf<Pair<Boolean, Boolean>>()
        val foreground = ForegroundLifetime { visible, replacing -> changes.add(visible to replacing) }
        val old = foreground.attach()
        old(true)
        val replacement = foreground.attach()
        old(false)
        assertEquals(listOf(true to false, false to true, true to false), changes)
        replacement(false)
        assertEquals(false to false, changes.last())
    }

    @Test fun overlappingStartsKeepReplacementForegroundWhenOldActivityStopsLate() {
        val changes = mutableListOf<Boolean>()
        val foreground = ForegroundLifetime { visible, _ -> changes.add(visible) }
        val old = foreground.attach()
        val replacement = foreground.attach()
        old(false)
        assertEquals(listOf(true, true), changes)
        replacement(false)
        assertEquals(listOf(true, true, false), changes)
    }

    @Test fun callStoreIsLazyAndCannotReplaceALiveCall() {
        val rig = Rig()
        assertNull(rig.store.current)
        val live = rig.active()
        try { rig.store.begin(); fail("Live call replacement") } catch (_: IllegalStateException) {}
        assertSame(live, rig.store.current)
        assertEquals(1, rig.engines)
    }

    @Test fun recoveryAndRejoinKeepSameOwnersDurationChoicesAndPeerFacts() {
        val rig = Rig()
        val owner = rig.active()
        owner.media.mute("a", true)
        owner.media.peer("a", PeerMediaFacts(micMuted = true))
        owner.call.dispatch(CallEvent.PhaseChanged("a", CallPhase.RECOVERING, 1500))
        owner.call.dispatch(CallEvent.Incoming("b", 2000))
        owner.media.begin("b", false)
        assertSame(owner, rig.store.current)
        assertEquals(1000L, owner.call.state.startedAtMs)
        assertTrue(owner.media.state.micMuted)
        assertTrue(owner.media.state.peer.micMuted)
    }

    @Test fun endedOwnerSurvivesDetachmentThenDoneReleasesItsObserversAndDeadlines() {
        val rig = Rig()
        val owner = rig.active()
        owner.call.dispatch(CallEvent.End("a"))
        owner.call.dispatch(CallEvent.Released("a"))
        assertSame(owner, rig.store.current)
        owner.call.dispatch(CallEvent.Dismiss("a"))
        rig.store.release(owner)
        assertNull(rig.store.current)
        assertTrue(rig.scheduler.tasks.isEmpty())
        val before = rig.media.value
        owner.media.begin("old", true)
        assertEquals(before, rig.media.value)
    }

    @Test fun newCallGetsNewOwnersAndOldReleaseCannotRemoveThem() {
        val rig = Rig()
        val old = rig.active()
        old.call.dispatch(CallEvent.End("a"))
        old.call.dispatch(CallEvent.Released("a"))
        val replacement = rig.store.begin()
        rig.store.release(old)
        assertSame(replacement, rig.store.current)
        assertNotSame(old.call, replacement.call)
        assertNotSame(old.media, replacement.media)
        assertFalse(replacement.media.state.micMuted)
    }

    @Test fun foregroundServiceRejectsStaleStartAndStopAfterReplacement() {
        val service = ForegroundCallScope()
        assertFalse(service.start("old", CallModel(CallPhase.ACTIVE, "new")))
        assertFalse(service.start("ended", CallModel(CallPhase.ENDED, "ended")))
        assertTrue(service.start("old", CallModel(CallPhase.ACTIVE, "old")))
        assertTrue(service.start("new", CallModel(CallPhase.RECOVERING, "new")))
        assertFalse(service.stop("old"))
        assertEquals("new", service.attemptId)
        assertTrue(service.stop("new"))
        assertNull(service.attemptId)
    }
}
