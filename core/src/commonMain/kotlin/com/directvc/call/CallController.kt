package com.directvc.call

import com.directvc.common.Observable
import com.directvc.common.typeName
import com.directvc.log.DeviceLog
import com.directvc.pairing.PeerKey
import com.directvc.session.SessionScheduler

enum class CallPhase { IDLE, OUTGOING, INCOMING, SETUP, ACTIVE, RECOVERING, TERMINATING, ENDED }
enum class CallDeadline(val delayMs: Long) { INVITATION(45_000), HANDSHAKE(15_000), CONNECTING(20_000), RECOVERY(60_000) }

enum class CallOutcome(val title: String, val message: String) {
    PERMISSION_REMOVED("Permission removed", "Camera or microphone permission was removed."),
    NO_ANSWER("No Answer", "Call was not answered."),
    MISSED("Missed Call", "Incoming call timed out."),
    DECLINED("Call Declined", "User is unable to talk right now."),
    CANCELLED("Call Cancelled", "Call invitation cancelled."),
    BUSY("On another call", "Try again when the call is over."),
    OFFLINE("User went offline", "DirectVC will notify when User opens the app."),
    ENDED("Call Ended", "Call Ended"),
    FAILED("The call stopped", "Try calling again."),
    HANDSHAKE_FAILED("Couldn’t start the call", "User verification failed or timed out."),
    NO_DIRECT_PATH("Couldn’t reach each other", "Switch between Wi-Fi and mobile data, then call again."),
    RECOVERY_FAILED("Connection lost", "Check your internet, then call again."),
    SECURITY_REJECTED("Call stopped to keep you safe", "The call couldn’t be made private. If it happens again, tell the person who runs your server.")
}

data class CallModel(
    val phase: CallPhase = CallPhase.IDLE,
    val attemptId: String? = null,
    /** Fixed when the call starts. Every message, key and outcome of the call belongs to this phone. */
    val peer: PeerKey? = null,
    val startedAtMs: Long? = null,
    val outcome: CallOutcome? = null,
    val invitationAtMs: Long? = null,
    val setupDeadline: CallDeadline? = null,
    val endedAtMs: Long? = null,
    val cleanupFailed: Boolean = false,
    val failureReason: String? = null
) {
    /** From the first ring until cleanup has finished: this phone counts as busy. */
    val isLive: Boolean get() = phase != CallPhase.IDLE && phase != CallPhase.ENDED
}

/** [peer] is set on events that came from, or name, another phone. */
sealed class CallEvent(open val id: String, open val peer: PeerKey? = null) {
    data class Start(override val id: String, override val peer: PeerKey, val allowed: Boolean) : CallEvent(id, peer)
    data class Incoming(override val id: String, override val peer: PeerKey, val timestampMs: Long) : CallEvent(id, peer)
    data class Accept(override val id: String) : CallEvent(id)
    data class Decline(override val id: String) : CallEvent(id)
    data class Cancel(override val id: String) : CallEvent(id)
    data class Accepted(override val id: String, override val peer: PeerKey) : CallEvent(id, peer)
    data class Declined(override val id: String, override val peer: PeerKey) : CallEvent(id, peer)
    data class Busy(override val id: String, override val peer: PeerKey) : CallEvent(id, peer)
    data class Cancelled(override val id: String, override val peer: PeerKey) : CallEvent(id, peer)
    data class Timeout(override val id: String) : CallEvent(id)
    data class PeerUnavailable(override val id: String) : CallEvent(id)
    data class PhaseChanged(override val id: String, val phase: CallPhase, val nowMs: Long) : CallEvent(id)
    data class Connecting(override val id: String) : CallEvent(id)
    data class Deadline(override val id: String, val kind: CallDeadline) : CallEvent(id)
    data class End(override val id: String, val notifyPeer: Boolean = true) : CallEvent(id)
    data class Released(override val id: String) : CallEvent(id)
    data class Failed(override val id: String, val outcome: CallOutcome = CallOutcome.FAILED, val reason: String? = null) : CallEvent(id)
    data class CleanupFailed(override val id: String) : CallEvent(id)
    data class RetryCleanup(override val id: String) : CallEvent(id)
    data class AttachLive(override val id: String, override val peer: PeerKey, val startedAtMs: Long?) : CallEvent(id, peer)
    data class Dismiss(override val id: String) : CallEvent(id)
}

enum class CallEffectKind {
    SEND_REQUEST, SEND_ACCEPT, SEND_DECLINE, SEND_CANCEL, SEND_BUSY, START_TIMER, CANCEL_TIMER,
    PERSIST_ID, CLEAR_ID, BEGIN_HANDSHAKE, CLEANUP_REJOIN, CLEANUP_END, NEW_CALL, RING,
    START_HANDSHAKE_TIMER, START_CONNECTING_TIMER, START_RECOVERY_TIMER
}
data class CallEffect(val kind: CallEffectKind, val id: String, val peer: PeerKey?)
data class CallTransition(val state: CallModel, val effects: List<CallEffect> = emptyList())

/** Incoming/accepted/declined/cancelled events have already passed protocol validation. */
fun reduceCall(state: CallModel, event: CallEvent): CallTransition {
    fun effect(kind: CallEffectKind, id: String = event.id) = CallEffect(kind, id, event.peer ?: state.peer)
    fun unchanged(vararg effects: CallEffect) = CallTransition(state, effects.toList())
    fun outcome(value: CallOutcome, vararg extra: CallEffect) = CallTransition(
        CallModel(peer = state.peer, outcome = value), listOf(effect(CallEffectKind.CANCEL_TIMER), effect(CallEffectKind.CLEAR_ID)) + extra
    )
    fun setup(vararg extra: CallEffect) = CallTransition(
        state.copy(phase = CallPhase.SETUP, attemptId = event.id, outcome = null, setupDeadline = CallDeadline.HANDSHAKE),
        listOf(effect(CallEffectKind.CANCEL_TIMER), effect(CallEffectKind.PERSIST_ID), effect(CallEffectKind.START_HANDSHAKE_TIMER)) + extra + effect(CallEffectKind.BEGIN_HANDSHAKE)
    )
    fun end(result: CallOutcome, notify: Boolean): CallTransition {
        val effects = mutableListOf(effect(CallEffectKind.CANCEL_TIMER), effect(CallEffectKind.CLEAR_ID))
        if (notify) effects.add(effect(CallEffectKind.SEND_CANCEL))
        effects.add(effect(CallEffectKind.CLEANUP_END))
        return CallTransition(state.copy(phase = CallPhase.TERMINATING,
            outcome = result, setupDeadline = null, failureReason = (event as? CallEvent.Failed)?.reason), effects)
    }
    if (event is CallEvent.AttachLive) return if (state.phase == CallPhase.IDLE)
        CallTransition(CallModel(CallPhase.ACTIVE, event.id, event.peer, event.startedAtMs)) else unchanged()
    if (event is CallEvent.Start) return if (event.allowed && state.phase in setOf(CallPhase.IDLE, CallPhase.ENDED)) {
        CallTransition(CallModel(CallPhase.OUTGOING, event.id, event.peer), listOf(
            effect(CallEffectKind.NEW_CALL), effect(CallEffectKind.PERSIST_ID),
            effect(CallEffectKind.START_TIMER), effect(CallEffectKind.SEND_REQUEST)
        ))
    } else unchanged()
    if (event is CallEvent.Incoming) {
        if (event.peer != state.peer && state.phase != CallPhase.IDLE && state.phase != CallPhase.ENDED) {
            return unchanged(effect(CallEffectKind.SEND_BUSY)) // another phone can never touch this call
        }
        if (event.id == state.attemptId && event.peer == state.peer) return unchanged()
        return when (state.phase) {
            CallPhase.IDLE, CallPhase.ENDED -> CallTransition(CallModel(CallPhase.INCOMING, event.id, event.peer, invitationAtMs = event.timestampMs), listOf(
                effect(CallEffectKind.NEW_CALL), effect(CallEffectKind.START_TIMER), effect(CallEffectKind.RING)
            ))
            CallPhase.INCOMING -> if (event.timestampMs > (state.invitationAtMs ?: 0L)) CallTransition(CallModel(
                CallPhase.INCOMING, event.id, event.peer, invitationAtMs = event.timestampMs), listOf(
                effect(CallEffectKind.CANCEL_TIMER, state.attemptId!!), effect(CallEffectKind.START_TIMER)
            )) else unchanged()
            CallPhase.OUTGOING -> if (CallAttemptCorrelation.acceptIncomingOnGlare(state.attemptId!!, event.id)) {
                CallTransition(CallModel(CallPhase.SETUP, event.id, event.peer, setupDeadline = CallDeadline.HANDSHAKE), listOf(
                    effect(CallEffectKind.CANCEL_TIMER, state.attemptId), effect(CallEffectKind.SEND_CANCEL, state.attemptId),
                    effect(CallEffectKind.PERSIST_ID), effect(CallEffectKind.START_HANDSHAKE_TIMER), effect(CallEffectKind.SEND_ACCEPT), effect(CallEffectKind.BEGIN_HANDSHAKE)
                ))
            } else unchanged(effect(CallEffectKind.SEND_DECLINE))
            CallPhase.ACTIVE, CallPhase.RECOVERING -> CallTransition(
                state.copy(phase = CallPhase.SETUP, attemptId = event.id, outcome = null, setupDeadline = CallDeadline.HANDSHAKE), listOf(
                    effect(CallEffectKind.CANCEL_TIMER, state.attemptId!!), effect(CallEffectKind.CLEANUP_REJOIN, state.attemptId), effect(CallEffectKind.PERSIST_ID),
                    effect(CallEffectKind.START_HANDSHAKE_TIMER), effect(CallEffectKind.SEND_ACCEPT), effect(CallEffectKind.BEGIN_HANDSHAKE)
                )
            )
            CallPhase.SETUP, CallPhase.TERMINATING -> unchanged(effect(CallEffectKind.SEND_DECLINE))
        }
    }
    if (event.id != state.attemptId || event.peer != null && event.peer != state.peer) return unchanged()
    return when (event) {
        is CallEvent.Accept -> if (state.phase == CallPhase.INCOMING) setup(effect(CallEffectKind.SEND_ACCEPT)) else unchanged()
        is CallEvent.Accepted -> if (state.phase == CallPhase.OUTGOING) setup() else unchanged()
        is CallEvent.Decline -> if (state.phase == CallPhase.INCOMING)
            outcome(CallOutcome.DECLINED, effect(CallEffectKind.SEND_DECLINE)) else unchanged()
        is CallEvent.Declined -> if (state.phase == CallPhase.OUTGOING) outcome(CallOutcome.DECLINED) else unchanged()
        is CallEvent.Busy -> if (state.phase == CallPhase.OUTGOING) outcome(CallOutcome.BUSY) else unchanged()
        is CallEvent.Cancel -> when (state.phase) {
            CallPhase.OUTGOING -> outcome(CallOutcome.CANCELLED, effect(CallEffectKind.SEND_CANCEL))
            CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING -> end(CallOutcome.ENDED, notify = true)
            else -> unchanged()
        }
        is CallEvent.Timeout -> when (state.phase) {
            CallPhase.OUTGOING -> outcome(CallOutcome.NO_ANSWER, effect(CallEffectKind.SEND_CANCEL))
            CallPhase.INCOMING -> outcome(CallOutcome.MISSED)
            else -> unchanged()
        }
        is CallEvent.PeerUnavailable -> if (state.phase in setOf(CallPhase.OUTGOING, CallPhase.INCOMING)) outcome(CallOutcome.OFFLINE) else unchanged()
        is CallEvent.Cancelled -> when (state.phase) {
            CallPhase.INCOMING -> outcome(CallOutcome.CANCELLED)
            CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING -> end(CallOutcome.ENDED, notify = false)
            else -> unchanged()
        }
        is CallEvent.PhaseChanged -> if (
            event.phase == CallPhase.ACTIVE && (state.phase == CallPhase.RECOVERING ||
                state.phase == CallPhase.SETUP && state.setupDeadline == CallDeadline.CONNECTING) ||
            event.phase == CallPhase.RECOVERING && state.phase == CallPhase.ACTIVE
        ) CallTransition(state.copy(phase = event.phase, startedAtMs = state.startedAtMs ?: event.nowMs, setupDeadline = null),
            listOf(effect(CallEffectKind.CANCEL_TIMER)) + if (event.phase == CallPhase.RECOVERING)
                listOf(effect(CallEffectKind.START_RECOVERY_TIMER)) else emptyList()) else unchanged()
        is CallEvent.Connecting -> if (state.phase == CallPhase.SETUP && state.setupDeadline == CallDeadline.HANDSHAKE)
            CallTransition(state.copy(setupDeadline = CallDeadline.CONNECTING),
                listOf(effect(CallEffectKind.CANCEL_TIMER), effect(CallEffectKind.START_CONNECTING_TIMER))) else unchanged()
        is CallEvent.Deadline -> when {
            state.phase == CallPhase.SETUP && state.setupDeadline == event.kind -> end(
                if (event.kind == CallDeadline.HANDSHAKE) CallOutcome.HANDSHAKE_FAILED else CallOutcome.NO_DIRECT_PATH, notify = true)
            state.phase == CallPhase.RECOVERING && event.kind == CallDeadline.RECOVERY -> end(CallOutcome.RECOVERY_FAILED, notify = true)
            else -> unchanged()
        }
        is CallEvent.End, is CallEvent.Failed -> when {
            event is CallEvent.Failed && state.phase in setOf(CallPhase.OUTGOING, CallPhase.INCOMING) -> outcome(event.outcome)
            state.phase in setOf(CallPhase.SETUP, CallPhase.ACTIVE, CallPhase.RECOVERING) ->
                end(if (event is CallEvent.Failed) event.outcome else CallOutcome.ENDED, event !is CallEvent.End || event.notifyPeer)
            else -> unchanged()
        }
        is CallEvent.Released -> if (state.phase == CallPhase.TERMINATING)
            CallTransition(state.copy(phase = CallPhase.ENDED, cleanupFailed = false)) else unchanged()
        is CallEvent.CleanupFailed -> if (state.phase == CallPhase.TERMINATING)
            CallTransition(state.copy(cleanupFailed = true)) else unchanged()
        is CallEvent.RetryCleanup -> if (state.phase == CallPhase.TERMINATING && state.cleanupFailed)
            CallTransition(state.copy(cleanupFailed = false), listOf(effect(CallEffectKind.CLEANUP_END))) else unchanged()
        is CallEvent.Dismiss -> if (state.phase == CallPhase.ENDED) CallTransition(CallModel()) else unchanged()
        is CallEvent.Start, is CallEvent.Incoming, is CallEvent.AttachLive -> unchanged()
    }
}

class CallController(
    private val scheduler: SessionScheduler,
    private val nowMs: () -> Long = scheduler::currentTimeMillis,
    private val execute: (CallEffect) -> Unit
) {
    private val model = Observable(CallModel())
    val state: CallModel get() = model.value
    private val timers = mutableMapOf<String, Any>()
    private val events = ArrayDeque<CallEvent>()
    private var processing = false

    fun observe(observer: (CallModel) -> Unit): () -> Unit = model.observe(observer)
    fun durationMs(): Long = state.startedAtMs?.let { ((state.endedAtMs ?: nowMs()) - it).coerceAtLeast(0L) } ?: 0L
    fun cancelTimers() { timers.keys.toList().forEach { cancelTimer(it) } }
    private fun cancelTimer(id: String) { timers.remove(id)?.let { scheduler.cancel(it) } }

    fun dispatch(event: CallEvent) {
        events.addLast(event)
        if (processing) return
        processing = true
        try {
            while (events.isNotEmpty()) {
                val current = events.removeFirst()
                val previous = state
                var transition = reduceCall(previous, current)
                if (transition.state.phase == CallPhase.TERMINATING && previous.phase != CallPhase.TERMINATING)
                    transition = transition.copy(state = transition.state.copy(endedAtMs = nowMs()))
                if (transition.state == previous && transition.effects.isEmpty()) continue
                check(transition.state.phase == CallPhase.IDLE ||
                    !transition.state.attemptId.isNullOrBlank() && transition.state.peer != null) { "C_ATTEMPT" }
                DeviceLog.logTransition("CALL", previous.phase.name, current.typeName,
                    transition.state.phase.name, current.id, transition.effects.map { it.kind.name })
                model.set(transition.state)
                for (effect in transition.effects) {
                    try {
                        when (effect.kind) {
                            CallEffectKind.START_TIMER, CallEffectKind.START_HANDSHAKE_TIMER,
                            CallEffectKind.START_CONNECTING_TIMER, CallEffectKind.START_RECOVERY_TIMER -> {
                                cancelTimer(effect.id)
                                val token = Any()
                                timers[effect.id] = token
                                val deadline = when (effect.kind) {
                                    CallEffectKind.START_HANDSHAKE_TIMER -> CallDeadline.HANDSHAKE
                                    CallEffectKind.START_CONNECTING_TIMER -> CallDeadline.CONNECTING
                                    CallEffectKind.START_RECOVERY_TIMER -> CallDeadline.RECOVERY
                                    else -> CallDeadline.INVITATION
                                }
                                scheduler.postDelayed(deadline.delayMs, token) {
                                    if (timers[effect.id] === token) {
                                        timers.remove(effect.id)
                                        dispatch(if (deadline == CallDeadline.INVITATION) CallEvent.Timeout(effect.id)
                                            else CallEvent.Deadline(effect.id, deadline))
                                    }
                                }
                            }
                            CallEffectKind.CANCEL_TIMER -> cancelTimer(effect.id)
                            else -> execute(effect)
                        }
                    } catch (e: Exception) {
                        DeviceLog.logError("CallEffect", e.typeName)
                        // Answering another phone is not part of this call and must not end it.
                        if (effect.kind == CallEffectKind.SEND_BUSY) continue
                        val id = state.attemptId ?: effect.id
                        if (effect.kind == CallEffectKind.CLEANUP_END) dispatch(CallEvent.CleanupFailed(id))
                        else dispatch(CallEvent.Failed(id))
                        // Termination must still attempt cleanup when notification/storage fails.
                        if (state.phase != CallPhase.TERMINATING) break
                    }
                }
            }
        } finally { processing = false }
    }
}
