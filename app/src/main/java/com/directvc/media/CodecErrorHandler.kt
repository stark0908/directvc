package com.directvc.media

import org.webrtc.VideoCodecStatus

interface CodecErrorHandler {
    /**
     * Called when the video hardware encoder encounters an unrecoverable failure.
     * DirectVC must keep audio streaming while presenting a clear video error to the user.
     */
    fun onVideoEncoderFatalError(status: VideoCodecStatus)

    /**
     * Called when the video hardware decoder encounters an unrecoverable failure.
     */
    fun onVideoDecoderFatalError(status: VideoCodecStatus)
}
