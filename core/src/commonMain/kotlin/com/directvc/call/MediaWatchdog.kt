package com.directvc.call

import com.directvc.common.Lock
import com.directvc.common.currentTimeMillis
import com.directvc.common.hold

interface MediaWatchdogListener {
    fun onAudioLostTriggerReconnect()
    fun onRequestKeyframe()
    fun onDecoderStallReinit()
    fun onBandwidthLowPauseVideo()
    fun onBandwidthRecoveredResumeVideo()
}

class MediaWatchdog(
    private val listener: MediaWatchdogListener,
    private val bandwidthVideoPauseEnabled: Boolean = true
) {

    companion object {
        const val AUDIO_LOST_THRESHOLD_SEC = 3
        const val VIDEO_MISSING_THRESHOLD_SEC = 3
        const val DECODER_STALL_THRESHOLD_SEC = 3
        const val KEYFRAME_RATE_LIMIT_MS = 2000L

        const val BANDWIDTH_LOW_KBPS = 350
        const val BANDWIDTH_RECOVERY_KBPS = 500
        const val BANDWIDTH_RECOVERY_HOLD_SEC = 5
        const val STARTUP_GRACE_SEC = 6
    }

    private var isRunning = false
    private var isPeerAudioPaused = false
    private var isPeerVideoPaused = false
    private var isPeerCameraOn = true
    private var hasReceivedInitialAudio = false
    private var startupGraceTicks = STARTUP_GRACE_SEC

    private var lastAudioPacketsReceived: Long = 0
    private var secondsWithoutAudio: Int = 0

    private var lastVideoPacketsReceived: Long = 0
    private var secondsWithoutVideo: Int = 0

    private var lastFramesDecoded: Long = 0
    private var secondsDecoderStalled: Int = 0

    private var lastKeyframeRequestTimeMs: Long = 0
    private var isVideoLocallyPaused = false
    private var highBandwidthSeconds: Int = 0

    private val lock = Lock()

    fun start() {
        lock.hold {
            if (isRunning) return
            isRunning = true
            reset()
        }
    }

    fun stop() {
        lock.hold {
            isRunning = false
        }
    }

    fun reset() {
        lock.hold {
            resetCounters()
            lastAudioPacketsReceived = 0L
            lastVideoPacketsReceived = 0L
            lastFramesDecoded = 0L
            isPeerAudioPaused = false
            isPeerVideoPaused = false
            isPeerCameraOn = true
            hasReceivedInitialAudio = false
            startupGraceTicks = STARTUP_GRACE_SEC
        }
    }

    fun rearmAudioGrace() {
        lock.hold {
            hasReceivedInitialAudio = false
            startupGraceTicks = STARTUP_GRACE_SEC
            secondsWithoutAudio = 0
        }
    }

    fun updatePeerState(cameraOn: Boolean, paused: Boolean, videoPaused: Boolean) {
        lock.hold {
            isPeerCameraOn = cameraOn
            isPeerAudioPaused = paused
            isPeerVideoPaused = videoPaused || paused || !cameraOn
        }
    }

    /**
     * Feed updated stats from WebRTC RTCStatsReport (every second)
     */
    fun onStatsSample(
        audioPacketsReceived: Long,
        videoPacketsReceived: Long,
        framesDecoded: Long,
        estimatedBandwidthKbps: Int
    ) {
        lock.hold {
            // 1. Audio Liveness Watchdog (Section 2.3)
            if (!isPeerAudioPaused) {
                if (audioPacketsReceived < lastAudioPacketsReceived) {
                    rearmAudioGrace()
                    lastAudioPacketsReceived = audioPacketsReceived
                } else if (audioPacketsReceived > lastAudioPacketsReceived && !hasReceivedInitialAudio) {
                    hasReceivedInitialAudio = true
                    lastAudioPacketsReceived = audioPacketsReceived
                    secondsWithoutAudio = 0
                } else if (audioPacketsReceived > lastAudioPacketsReceived) {
                    secondsWithoutAudio = 0
                    lastAudioPacketsReceived = audioPacketsReceived
                } else {
                    if (!hasReceivedInitialAudio && startupGraceTicks > 0) {
                        startupGraceTicks--
                        secondsWithoutAudio = 0
                    } else {
                        secondsWithoutAudio++
                        if (secondsWithoutAudio >= AUDIO_LOST_THRESHOLD_SEC) {
                            listener.onAudioLostTriggerReconnect()
                            secondsWithoutAudio = 0
                        }
                    }
                }
            } else {
                secondsWithoutAudio = 0
            }

            // 2. Video Missing Watchdog (Section 2.3)
            if (isPeerCameraOn && !isPeerVideoPaused) {
                if (videoPacketsReceived < lastVideoPacketsReceived) {
                    lastVideoPacketsReceived = videoPacketsReceived
                    secondsWithoutVideo = 0
                } else if (videoPacketsReceived > lastVideoPacketsReceived) {
                    secondsWithoutVideo = 0
                    lastVideoPacketsReceived = videoPacketsReceived

                    // 3. Decoder Stall Watchdog (Section 2.3)
                    // Video packets arriving, but no frames decoding
                    if (framesDecoded < lastFramesDecoded) {
                        lastFramesDecoded = framesDecoded
                        secondsDecoderStalled = 0
                    } else if (framesDecoded > lastFramesDecoded) {
                        secondsDecoderStalled = 0
                        lastFramesDecoded = framesDecoded
                    } else {
                        secondsDecoderStalled++
                        if (secondsDecoderStalled >= DECODER_STALL_THRESHOLD_SEC) {
                            listener.onDecoderStallReinit()
                            requestRateLimitedKeyframe()
                            secondsDecoderStalled = 0
                        }
                    }
                } else {
                    secondsWithoutVideo++
                    if (secondsWithoutVideo >= VIDEO_MISSING_THRESHOLD_SEC) {
                        requestRateLimitedKeyframe()
                        secondsWithoutVideo = 0
                    }
                }
            } else {
                secondsWithoutVideo = 0
                secondsDecoderStalled = 0
            }

            // 4. Bandwidth Hierarchy (Section 2.3)
            if (bandwidthVideoPauseEnabled && estimatedBandwidthKbps > 0) {
                if (estimatedBandwidthKbps < BANDWIDTH_LOW_KBPS && !isVideoLocallyPaused) {
                    isVideoLocallyPaused = true
                    highBandwidthSeconds = 0
                    listener.onBandwidthLowPauseVideo()
                } else if (estimatedBandwidthKbps >= BANDWIDTH_RECOVERY_KBPS && isVideoLocallyPaused) {
                    highBandwidthSeconds++
                    if (highBandwidthSeconds >= BANDWIDTH_RECOVERY_HOLD_SEC) {
                        isVideoLocallyPaused = false
                        highBandwidthSeconds = 0
                        listener.onBandwidthRecoveredResumeVideo()
                        requestRateLimitedKeyframe()
                    }
                } else if (estimatedBandwidthKbps < BANDWIDTH_RECOVERY_KBPS) {
                    highBandwidthSeconds = 0
                }
            }
        }
    }

    private fun requestRateLimitedKeyframe() {
        val now = currentTimeMillis()
        if (now - lastKeyframeRequestTimeMs >= KEYFRAME_RATE_LIMIT_MS) {
            lastKeyframeRequestTimeMs = now
            listener.onRequestKeyframe()
        }
    }

    private fun resetCounters() {
        secondsWithoutAudio = 0
        secondsWithoutVideo = 0
        secondsDecoderStalled = 0
        highBandwidthSeconds = 0
        isVideoLocallyPaused = false
        lastKeyframeRequestTimeMs = 0
    }
}
