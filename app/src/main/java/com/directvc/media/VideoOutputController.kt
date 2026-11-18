package com.directvc.media

internal interface VideoOutputSink {
    fun adaptOutput(width: Int, height: Int, fps: Int, cameraFloor: Boolean)
    fun updateBitrate(bounds: BitrateBounds): Boolean
    fun updateSender(bounds: BitrateBounds, fps: Int, sharing: Boolean): Boolean
    fun changeCameraFormat(preferFhd: Boolean): Pair<Int, Int>
    fun selectScreenFormat(targetWidth: Int, targetHeight: Int): Triple<Int, Int, Int>
}

/** Owns the format and sender profile of the source shared by the camera and screen capturers. */
internal class VideoOutputController(private val sink: VideoOutputSink) {
    private data class Format(val width: Int, val height: Int, val fps: Int, val cameraFloor: Boolean = false)
    private data class BitrateLimits(val minBps: Int, val maxBps: Int)
    private data class SenderProfile(val limits: BitrateLimits, val fps: Int, val sharing: Boolean)

    var mode = VideoQualityMode.HD
        private set
    private var requestedRung = QualityRung.P720_30
    private var thermalLimited = false
    private var testCapKbps: Int? = null
    private var cameraSize = VideoConfig.CAMERA_WIDTH_720P to VideoConfig.CAMERA_HEIGHT_720P
    private var screenFormat: Format? = null
    private var ready = false
    private var appliedFormat: Format? = null
    private var appliedBitrateLimits: BitrateLimits? = null
    private var appliedSender: SenderProfile? = null

    val heatCap: QualityRung?
        get() = if (thermalLimited) QualityLadder.heatCeiling(mode) else null

    val cameraRung: QualityRung
        get() = minOf(requestedRung, heatCap ?: QualityLadder.top(mode), QualityLadder.top(mode))

    fun start(startingBitrateBps: Int?) {
        ready = true
        if (startingBitrateBps == null) apply() else apply(BitrateBounds.start(mode, startingBitrateBps))
    }

    fun setCameraOutput(nextMode: VideoQualityMode, rung: QualityRung, limited: Boolean = false, capKbps: Int? = null) {
        val crossedFhd = (mode == VideoQualityMode.FHD) != (nextMode == VideoQualityMode.FHD)
        mode = nextMode
        requestedRung = rung
        thermalLimited = limited
        testCapKbps = capKbps
        if (crossedFhd) cameraSize = sink.changeCameraFormat(mode == VideoQualityMode.FHD)
        apply()
    }

    fun setCameraCaptureSize(width: Int, height: Int) {
        cameraSize = width to height
        apply()
    }

    fun showScreen(targetWidth: Int, targetHeight: Int): Triple<Int, Int, Int> {
        val selected = sink.selectScreenFormat(targetWidth, targetHeight)
        val (width, height, fps) = selected
        screenFormat = Format(width, height, fps)
        apply()
        return selected
    }

    fun showCamera() {
        screenFormat = null
        apply()
    }

    private fun apply(cameraBounds: BitrateBounds = BitrateBounds.update(mode, testCapKbps)) {
        if (!ready) return
        val screen = screenFormat
        val format = screen ?: run {
            val rung = cameraRung
            val (width, height) = rung.outputSize(cameraSize.first, cameraSize.second)
            Format(width, height, rung.fps, cameraFloor = rung.height == QualityRung.P144_15.height)
        }
        val bounds = if (screen != null) BitrateBounds.screenShare() else cameraBounds
        val limits = BitrateLimits(bounds.minBps, bounds.maxBps)
        val profile = SenderProfile(limits, format.fps, screen != null)
        if ((limits != appliedBitrateLimits || bounds.startBps != null) && sink.updateBitrate(bounds)) {
            appliedBitrateLimits = limits
        }
        if (profile != appliedSender && sink.updateSender(bounds, format.fps, screen != null)) {
            appliedSender = profile
        }
        if (format != appliedFormat) {
            sink.adaptOutput(format.width, format.height, format.fps, format.cameraFloor)
            appliedFormat = format
        }
    }
}
