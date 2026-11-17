package com.directvc.media

/** Preference and adaptation state for one call attempt, independent of its current engine. */
internal class CallVideoQuality(initialMode: VideoQualityMode, nowMs: () -> Long) {
    private var local = initialMode
    private var remote: VideoQualityMode? = null
    private val ladder = LadderController(QualityLadder.top(effectiveMode), nowMs)

    var thermalLimited = false
        private set

    val effectiveMode: VideoQualityMode get() = VideoQualityMode.negotiate(local, remote)
    val decision: LadderDecision get() = ladder.decision

    fun setLocalMode(mode: VideoQualityMode) {
        local = mode
        updateCeiling(QualityReason.MODE)
    }

    fun setRemoteMode(mode: VideoQualityMode) {
        remote = mode
        updateCeiling(QualityReason.MODE)
    }

    fun setThermalLimited(limited: Boolean) {
        thermalLimited = limited
        updateCeiling(QualityReason.HEAT)
    }

    fun sample(kbps: Int?, avgQp: Double?, connected: Boolean) = ladder.sample(kbps, avgQp, connected)

    fun pause() = ladder.pause()

    private fun updateCeiling(reason: QualityReason) {
        val mode = effectiveMode
        val ceiling = if (thermalLimited) QualityLadder.heatCeiling(mode) else QualityLadder.top(mode)
        ladder.setCeiling(ceiling, reason)
    }
}
