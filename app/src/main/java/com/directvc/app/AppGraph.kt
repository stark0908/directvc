package com.directvc.app

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import com.directvc.BuildConfig
import com.directvc.call.AndroidCallEngine
import com.directvc.call.IWebRtcEngine
import com.directvc.call.ShareRequest
import com.directvc.log.DeviceLogFiles

/** The shared app logic on this phone, plus what only Android screens need. */
class AppGraph private constructor(private val android: AndroidPlatform) : AppCoordinator(android) {
    constructor(context: Context) : this(AndroidPlatform(context.applicationContext))

    val video get() = android.video
    val eglBase get() = android.eglBase
    val audioRouter get() = android.audio
    val networkMonitor get() = android.network
    val statsHandler get() = android.statsHandler
    var webRtcEngineFactory by android::webRtcEngineFactory
    var pendingShareConsent: ShareRequest? = null
    var webRtcEngine: IWebRtcEngine?
        get() = video.engine
        set(value) { callEngine = value?.let(::AndroidCallEngine) }

    init {
        android.owner = this
        if (BuildConfig.DEBUG) DeviceLogFiles.onDebugStatusListener = { status ->
            android.runOnMain { debugStatus.set(status) }
        }
    }

    fun startScreenSharing(request: ShareRequest, permissionData: Intent, targetW: Int, targetH: Int) {
        val callback = object : MediaProjection.Callback() {
            override fun onStop() = android.postToMain { onScreenCaptureStopped(request) }
        }
        startScreenSharing(request) { (it as AndroidCallEngine).webRtc.startScreenShare(permissionData, targetW, targetH, callback) }
    }
}
