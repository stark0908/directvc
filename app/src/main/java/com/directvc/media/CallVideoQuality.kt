package com.directvc.media

/** Preference and adaptation state for one call attempt, independent of its current engine. */
internal class CallVideoQuality(initialMode: VideoQualityMode, private val nowMs: () -> Long) {
    private var local = initialMode
    private var remote: VideoQualityMode? = null
    private val ladder = LadderController(effectiveMode, nowMs)
    private var platformThermalLimited = false
    private var startHintUsed = false

    var testControls = CameraQualityTestControls()
        private set

    val effectiveMode: VideoQualityMode get() = VideoQualityMode.negotiate(local, remote)
    val thermalLimited: Boolean get() = testControls.thermalLimited ?: platformThermalLimited
    val decision: LadderDecision get() = ladder.decision
    val outputRung: QualityRung get() = QualityLadder.pathFor(effectiveMode).let { path ->
        path.fit(testControls.forcedRung ?: decision.rung, path.ceiling(thermalLimited))
    }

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

    fun sample(kbps: Int?, connected: Boolean, sampledAtMs: Long = nowMs()): LadderDecision {
        val budget = kbps?.let { minOf(it, testControls.capKbps ?: it) }
        return ladder.sample(budget, connected, sampledAtMs)
    }

    fun pause() = ladder.pause()

    private fun updateCeiling(reason: QualityReason) {
        ladder.setCeiling(effectiveMode, thermalLimited, reason)
    }
}
