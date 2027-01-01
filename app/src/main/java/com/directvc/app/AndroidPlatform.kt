package com.directvc.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.directvc.BuildConfig
import com.directvc.call.AndroidCallEngine
import com.directvc.call.AudioRouter
import com.directvc.call.CallEngine
import com.directvc.call.CallEngineEvents
import com.directvc.call.CallEvent
import com.directvc.call.CallService
import com.directvc.call.IWebRtcEngine
import com.directvc.call.ShareRequest
import com.directvc.call.WebRtcEngine
import com.directvc.call.WebRtcEventListener
import com.directvc.call.WebRtcEvents
import com.directvc.crypto.AndroidKeystoreIdentitySigner
import com.directvc.log.DeviceLog
import com.directvc.log.DeviceLogFiles
import com.directvc.media.CodecErrorHandler
import com.directvc.media.readCameraQualityTestControls
import com.directvc.net.NetworkMonitor
import com.directvc.net.SignalingListener
import com.directvc.net.androidSignalingClient
import com.directvc.pairing.SharedPreferencesAppStorage
import com.directvc.session.DefaultSessionScheduler
import com.directvc.thermal.ThermalMonitor
import org.webrtc.EglBase

/** The phone as the shared logic sees it. Uses only the application context, never an activity. */
class AndroidPlatform(private val context: Context) : AppPlatform {
    /** Set by [AppGraph] before anything here reports back. */
    lateinit var owner: AppCoordinator

    private val mainHandler = Handler(Looper.getMainLooper())
    /** Reads stats reports off the UI thread. One thread for the app, so readings never overlap. */
    val statsHandler: Handler by lazy { Handler(HandlerThread("directvc-stats").apply { start() }.looper) }
    val eglBase: EglBase by lazy { EglBase.create() }
    val video = CallVideoAttachment(::onVideoAttachmentFailure)
    var webRtcEngineFactory: ((Context, EglBase, WebRtcEventListener, CodecErrorHandler) -> IWebRtcEngine) =
        { ctx, egl, listener, codecs -> WebRtcEngine(ctx, egl, listener, codecs) }

    override val debug = BuildConfig.DEBUG
    override val storage = SharedPreferencesAppStorage(context)
    override val identitySigner = AndroidKeystoreIdentitySigner(context = context)
    override val audio by lazy { AudioRouter(context, owner) }
    override val network = NetworkMonitor(context)
    override val heat by lazy { ThermalMonitor(context, owner, mainHandler) }

    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else postToMain(action)
    }
    override fun postToMain(action: () -> Unit) { mainHandler.post(action) }
    override fun newScheduler() = DefaultSessionScheduler(mainHandler)
    override fun runOnStatsThread(action: () -> Unit) { statsHandler.post(action) }

    override fun hasCapturePermissions() = granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO)
    override fun hasCallPermissions() = hasCapturePermissions() && granted(Manifest.permission.POST_NOTIFICATIONS)
    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    override fun newSignalingClient(address: String, mode: String, listener: SignalingListener) =
        androidSignalingClient(address, identitySigner, mode, listener)

    override fun newEngine(events: CallEngineEvents): CallEngine =
        WebRtcEvents(events).let { AndroidCallEngine(webRtcEngineFactory(context, eglBase, it, it)) }

    override fun showVideoOf(engine: CallEngine?) = video.replaceEngine((engine as AndroidCallEngine?)?.webRtc)

    private fun onVideoAttachmentFailure(origin: IWebRtcEngine, error: Exception) {
        DeviceLog.logError("VideoAttachment", error.javaClass.simpleName)
        if (video.engine === origin) owner.callController.state.attemptId?.let { owner.callController.dispatch(CallEvent.Failed(it)) }
    }

    override fun showNotice(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    override fun clearLogs() = DeviceLogFiles.reset()
    override fun qualityTestControls() = readCameraQualityTestControls(context.filesDir)

    override val callService = object : CallServiceControl {
        private fun command(name: String, fill: Intent.() -> Unit) = Intent(context, CallService::class.java).apply { action = name; fill() }

        override fun start(callId: String) {
            context.startForegroundService(command(CallService.ACTION_START_CALL) { putExtra(CallService.EXTRA_CALL_ID, callId) })
        }
        override fun transfer(previousCallId: String, callId: String?) {
            context.startService(command(CallService.ACTION_TRANSFER_CALL) {
                putExtra(CallService.EXTRA_PREVIOUS_CALL_ID, previousCallId)
                putExtra(CallService.EXTRA_CALL_ID, callId)
            })
        }
        override fun stop(callId: String) {
            context.startService(command(CallService.ACTION_STOP_CALL) { putExtra(CallService.EXTRA_CALL_ID, callId) })
        }
        override fun sharing(request: ShareRequest, active: Boolean) {
            context.startService(command(CallService.ACTION_UPDATE_SHARING) {
                putExtra(CallService.EXTRA_CALL_ID, request.attemptId)
                putExtra(CallService.EXTRA_REQUEST_ID, request.requestId)
                putExtra(CallService.EXTRA_SHARING_ACTIVE, active)
            })
        }
    }
}
