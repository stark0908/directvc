package com.directvc.call

/** What the call rules need from the video engine of either app. */
interface MediaEngine {
    val isClosed: Boolean
    val isCipherVerified: Boolean
        get() = false
    val isVideoSupported: Boolean
        get() = true
    fun setAudioEnabled(enabled: Boolean)
    fun setVideoEnabled(enabled: Boolean)
    fun setScreenShareTrackEnabled(enabled: Boolean)
    fun stopScreenShare()
}
