package com.directvc.testing

import com.directvc.call.MediaEngine

class FakeMediaEngine : MediaEngine {
    override var isClosed = false
    var audioTransmissionEnabled = true
    var videoTransmissionEnabled = true
    override fun setAudioEnabled(enabled: Boolean) { audioTransmissionEnabled = enabled }
    override fun setVideoEnabled(enabled: Boolean) { videoTransmissionEnabled = enabled }
    override fun setScreenShareTrackEnabled(enabled: Boolean) {}
    override fun stopScreenShare() {}
}
