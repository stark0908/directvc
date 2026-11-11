package com.directvc.app

import com.directvc.call.IWebRtcEngine
import org.webrtc.VideoSink

data class VideoSinks(val local: VideoSink, val remote: VideoSink)

/** The engine outlives views; only the current attachment may detach its sinks. */
class CallVideoAttachment(private val failed: (IWebRtcEngine, Exception) -> Unit = { _, error -> throw error }) {
    var engine: IWebRtcEngine? = null
        private set
    private val views = UiAttachment<VideoSinks> { bind(it) }
    val current: VideoSinks? get() = views.current

    fun attach(sinks: VideoSinks): () -> Unit = views.attach(sinks)
    fun replaceEngine(value: IWebRtcEngine?) {
        if (engine === value) return
        val previous = engine
        engine = value
        previous?.let { target -> attempt(target) { target.detachSinks() } }
        bind(current)
    }
    private fun bind(sinks: VideoSinks?) {
        engine?.let {
            val target = it
            attempt(target) {
                if (sinks == null) target.detachSinks()
                else { target.attachLocalSink(sinks.local); target.attachRemoteSink(sinks.remote) }
            }
        }
    }
    private fun attempt(target: IWebRtcEngine, action: () -> Unit) {
        try { action() } catch (error: Exception) { failed(target, error) }
    }
}
