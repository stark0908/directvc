package com.directvc.call

/** Tokens are created/invalidated on the owner thread; callbacks check them after dispatch. */
class CallCallbackScope(
    private val dispatch: (() -> Unit) -> Unit,
    private val failed: (String, Exception) -> Unit = { _, error -> throw error },
    private val isAttemptActive: (String) -> Boolean
) {
    class Attempt internal constructor(val id: String)
    class Engine internal constructor(val attempt: Attempt)
    private var attempt: Attempt? = null
    private var engine: Engine? = null

    fun begin(id: String): Attempt = Attempt(id).also { attempt = it; engine = null }
    fun newEngine(owner: Attempt): Engine {
        check(owner === attempt) { "C_ENGINE_OWNER" }
        return Engine(owner).also { engine = it }
    }
    fun invalidateEngine() { engine = null }
    fun invalidate() { attempt = null; engine = null }
    fun current(token: Attempt): Boolean = token === attempt && isAttemptActive(token.id)
    fun current(token: Engine): Boolean = token === engine && current(token.attempt)
    private fun run(id: String, action: () -> Unit) {
        try { action() } catch (e: Exception) { failed(id, e) }
    }
    fun post(token: Attempt, action: () -> Unit) = dispatch { if (current(token)) run(token.id, action) }
    fun post(token: Engine, action: () -> Unit) = dispatch { if (current(token)) run(token.attempt.id, action) }
}
