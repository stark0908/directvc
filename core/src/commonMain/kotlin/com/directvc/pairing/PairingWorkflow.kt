package com.directvc.pairing

enum class PairingPhase {
    IDLE, CONNECTING, WAITING, STARTING, COMMIT, CHECKING_COMMIT, REVEAL, CHECKING_REVEAL,
    COMPARE, SIGNING, CONFIRMING, SAVING, APPROVAL, SAVE_FAILED, CLOSED, FAILED, INTERNAL_ERROR
}

data class PairingModel(
    val attemptId: String? = null,
    val phase: PairingPhase = PairingPhase.IDLE,
    val code: String? = null,
    val reason: String? = null,
    val retrying: Boolean = false
) {
    /** The pairing connection is in use, so the call connection must stay closed. */
    val running: Boolean get() = phase !in setOf(PairingPhase.IDLE, PairingPhase.APPROVAL, PairingPhase.SAVE_FAILED,
        PairingPhase.CLOSED, PairingPhase.FAILED, PairingPhase.INTERNAL_ERROR)
}

sealed class PairingEvent(open val id: String) {
    data class Start(override val id: String, val address: String) : PairingEvent(id)
    data class Authenticated(override val id: String) : PairingEvent(id)
    data class Ready(override val id: String) : PairingEvent(id)
    data class Began(override val id: String, val commitment: ByteArray) : PairingEvent(id)
    data class Commitment(override val id: String, val bytes: ByteArray) : PairingEvent(id)
    data class LocalReveal(override val id: String, val key: ByteArray, val nonce: ByteArray) : PairingEvent(id)
    data class Reveal(override val id: String, val key: ByteArray, val nonce: ByteArray) : PairingEvent(id)
    data class Code(override val id: String, val code: String) : PairingEvent(id)
    data class Match(override val id: String) : PairingEvent(id)
    data class Confirmed(override val id: String, val payload: PairConfirmPayload) : PairingEvent(id)
    data class Done(override val id: String) : PairingEvent(id)
    data class Saved(override val id: String, val success: Boolean) : PairingEvent(id)
    data class Cancel(override val id: String, val mismatch: Boolean = false) : PairingEvent(id)
    data class Failure(override val id: String, val reason: String) : PairingEvent(id)
    data class Unreachable(override val id: String) : PairingEvent(id)
    data class Closed(override val id: String) : PairingEvent(id)
}

sealed class PairingEffect {
    data class Connect(val address: String) : PairingEffect()
    object Begin : PairingEffect()
    data class SendCommit(val bytes: ByteArray) : PairingEffect()
    data class CheckCommit(val bytes: ByteArray) : PairingEffect()
    data class SendReveal(val key: ByteArray, val nonce: ByteArray) : PairingEffect()
    data class CheckReveal(val key: ByteArray, val nonce: ByteArray) : PairingEffect()
    object Sign : PairingEffect()
    data class SendConfirmation(val payload: PairConfirmPayload) : PairingEffect()
    object Save : PairingEffect()
    object Disconnect : PairingEffect()
    object Abort : PairingEffect()
}

data class PairingTransition(val state: PairingModel, val effects: List<PairingEffect> = emptyList())

fun reducePairing(state: PairingModel, event: PairingEvent): PairingTransition {
    fun unchanged() = PairingTransition(state)
    fun next(phase: PairingPhase, vararg effects: PairingEffect) =
        PairingTransition(state.copy(phase = phase), effects.toList())
    if (event is PairingEvent.Start) return PairingTransition(
        PairingModel(event.id, PairingPhase.CONNECTING), listOf(PairingEffect.Connect(event.address))
    )
    if (event.id != state.attemptId) return unchanged()
    if (event is PairingEvent.Cancel) return PairingTransition(PairingModel(
        phase = if (event.mismatch) PairingPhase.FAILED else PairingPhase.IDLE,
        reason = if (event.mismatch) "Codes didn't match – pairing cancelled" else null
    ), listOf(PairingEffect.Abort, PairingEffect.Disconnect))
    if (!state.running) return unchanged()
    return when (event) {
        is PairingEvent.Start -> unchanged()
        is PairingEvent.Authenticated -> PairingTransition(state.copy(
            phase = if (state.phase == PairingPhase.CONNECTING || state.retrying) PairingPhase.WAITING else state.phase,
            code = if (state.retrying) null else state.code,
            retrying = false
        ))
        is PairingEvent.Ready -> if (state.phase in setOf(PairingPhase.CONNECTING, PairingPhase.WAITING))
            next(PairingPhase.STARTING, PairingEffect.Begin) else unchanged()
        is PairingEvent.Began -> if (state.phase == PairingPhase.STARTING)
            next(PairingPhase.COMMIT, PairingEffect.SendCommit(event.commitment)) else unchanged()
        is PairingEvent.Commitment -> if (state.phase == PairingPhase.COMMIT)
            next(PairingPhase.CHECKING_COMMIT, PairingEffect.CheckCommit(event.bytes)) else unchanged()
        is PairingEvent.LocalReveal -> if (state.phase == PairingPhase.CHECKING_COMMIT)
            next(PairingPhase.REVEAL, PairingEffect.SendReveal(event.key, event.nonce)) else unchanged()
        is PairingEvent.Reveal -> if (state.phase == PairingPhase.REVEAL)
            next(PairingPhase.CHECKING_REVEAL, PairingEffect.CheckReveal(event.key, event.nonce)) else unchanged()
        is PairingEvent.Code -> if (state.phase == PairingPhase.CHECKING_REVEAL)
            PairingTransition(state.copy(phase = PairingPhase.COMPARE, code = event.code)) else unchanged()
        is PairingEvent.Match -> if (state.phase == PairingPhase.COMPARE)
            next(PairingPhase.SIGNING, PairingEffect.Sign) else unchanged()
        is PairingEvent.Confirmed -> if (state.phase == PairingPhase.SIGNING)
            next(PairingPhase.CONFIRMING, PairingEffect.SendConfirmation(event.payload)) else unchanged()
        is PairingEvent.Done -> if (state.phase == PairingPhase.CONFIRMING)
            next(PairingPhase.SAVING, PairingEffect.Save) else unchanged()
        is PairingEvent.Saved -> if (state.phase == PairingPhase.SAVING)
            next(if (event.success) PairingPhase.APPROVAL else PairingPhase.SAVE_FAILED, PairingEffect.Disconnect)
            else unchanged()
        is PairingEvent.Unreachable -> PairingTransition(state.copy(retrying = true))
        is PairingEvent.Closed -> next(PairingPhase.CLOSED, PairingEffect.Abort, PairingEffect.Disconnect)
        is PairingEvent.Cancel -> unchanged()
        is PairingEvent.Failure -> PairingTransition(state.copy(
            phase = PairingPhase.FAILED, reason = event.reason, retrying = false
        ), listOf(PairingEffect.Abort, PairingEffect.Disconnect))
    }
}

/** Fixed codes only; these never include a received value or a secret. */
fun pairingInvariant(state: PairingModel): String? = when {
    state.phase !in setOf(PairingPhase.IDLE, PairingPhase.FAILED, PairingPhase.INTERNAL_ERROR) && state.attemptId == null -> "P_ATTEMPT"
    state.phase in setOf(PairingPhase.COMPARE, PairingPhase.SIGNING, PairingPhase.CONFIRMING,
        PairingPhase.SAVING, PairingPhase.APPROVAL) &&
        (state.code?.length != 8 || state.code.any { !it.isDigit() }) -> "P_CODE"
    else -> null
}
