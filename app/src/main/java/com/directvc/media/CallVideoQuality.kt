package com.directvc.media

/** Preference and adaptation state for one call attempt, independent of its current engine. */
internal class CallVideoQuality(initialMode: VideoQualityMode, private val nowMs: () -> Long) {
    private var local = initialMode
    private var remote: VideoQualityMode? = null
    private val ladder = LadderController(QualityLadder.top(effectiveMode), nowMs)
    private var platformThermalLimited = false
    private var startHintUsed = false

    var testControls = CameraQualityTestControls()
        private set

    val effectiveMode: VideoQualityMode get() = VideoQualityMode.negotiate(local, remote)
    val thermalLimited: Boolean get() = testControls.thermalLimited ?: platformThermalLimited
    private val ceiling: QualityRung
        get() = if (thermalLimited) QualityLadder.heatCeiling(effectiveMode) else QualityLadder.top(effectiveMode)
    val decision: LadderDecision get() = ladder.decision
    val outputRung: QualityRung get() = minOf(testControls.forcedRung ?: decision.rung, ceiling)

    fun takeStartHint(hint: () -> Int): Int? {
        if (startHintUsed) return null
        startHintUsed = true
        return hint()
    }

    fun setLocalMode(mode: VideoQualityMode) {
        local = mode
        updateCeiling(QualityReason.MODE)
    }

    fun setRemoteMode(mode: VideoQualityMode) {
        remote = mode
        updateCeiling(QualityReason.MODE)
    }

    fun setThermalLimited(limited: Boolean) {
        platformThermalLimited = limited
        updateCeiling(QualityReason.HEAT)
    }

    fun setTestControls(controls: CameraQualityTestControls) {
        if (controls == testControls) return
        if (controls.forcedRung != testControls.forcedRung) ladder.pause()
        testControls = controls
        updateCeiling(QualityReason.HEAT)
    }

    fun sample(kbps: Int?, avgQp: Double?, connected: Boolean, sampledAtMs: Long = nowMs()): LadderDecision {
        val budget = kbps?.let { minOf(it, testControls.capKbps ?: it) }
        val cameraQp = avgQp.takeIf { testControls.forcedRung == null }
        return ladder.sample(budget, cameraQp, connected, sampledAtMs)
    }

    fun pause() = ladder.pause()

    private fun updateCeiling(reason: QualityReason) {
        ladder.setCeiling(ceiling, reason)
    }
}
