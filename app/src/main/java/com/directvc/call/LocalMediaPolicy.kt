package com.directvc.call

/** User choices and temporary restrictions must all permit transmission. */
data class LocalMediaPolicy(
    val isMicMuted: Boolean = false,
    val isCameraOff: Boolean = false,
    val bandwidthPaused: Boolean = false,
    val hasAudioFocus: Boolean = true,
    val cameraForegroundAllowed: Boolean = true,
    val permissionsGranted: Boolean = true,
    val engineAvailable: Boolean = true,
    val videoAvailable: Boolean = true
) {
    val audioEnabled: Boolean get() = !isMicMuted && hasAudioFocus && permissionsGranted && engineAvailable
    val cameraEnabled: Boolean
        get() = !isCameraOff && !bandwidthPaused && hasAudioFocus && cameraForegroundAllowed && permissionsGranted && engineAvailable && videoAvailable
    val screenEnabled: Boolean get() = !bandwidthPaused && hasAudioFocus && permissionsGranted && engineAvailable && videoAvailable

    fun applyTo(engine: IWebRtcEngine?, screenSharing: Boolean = false) {
        if (engine == null) return
        engine.setAudioEnabled(audioEnabled)
        if (screenSharing) engine.setScreenShareTrackEnabled(screenEnabled)
        else engine.setVideoEnabled(cameraEnabled)
    }
}
