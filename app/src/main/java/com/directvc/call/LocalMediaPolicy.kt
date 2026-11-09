package com.directvc.call

/** User choices and temporary restrictions must all permit transmission. */
class LocalMediaPolicy {
    var isMicMuted = false
    var isCameraOff = false
    var bandwidthPaused = false
    var hasAudioFocus = true
    var cameraForegroundAllowed = true

    val audioEnabled: Boolean get() = !isMicMuted && hasAudioFocus
    val cameraEnabled: Boolean
        get() = !isCameraOff && !bandwidthPaused && hasAudioFocus && cameraForegroundAllowed
    val screenEnabled: Boolean get() = !bandwidthPaused && hasAudioFocus

    fun applyTo(engine: IWebRtcEngine?, screenSharing: Boolean = false) {
        engine?.setAudioEnabled(audioEnabled)
        engine?.setVideoEnabled(cameraEnabled)
        if (screenSharing) engine?.setScreenShareTrackEnabled(screenEnabled)
    }
}
