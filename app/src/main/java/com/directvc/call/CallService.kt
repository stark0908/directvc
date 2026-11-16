package com.directvc.call

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.directvc.MainActivity

class CallService : Service() {

    companion object {
        const val CHANNEL_ID = "directvc_call_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START_CALL = "com.directvc.action.START_CALL"
        const val ACTION_STOP_CALL = "com.directvc.action.STOP_CALL"
        const val ACTION_TRANSFER_CALL = "com.directvc.action.TRANSFER_CALL"
        const val ACTION_UPDATE_SHARING = "com.directvc.action.UPDATE_SHARING"
        const val EXTRA_SHARING_ACTIVE = "extra_sharing_active"

        const val EXTRA_CALL_ID = "sharing_call_id"
        const val EXTRA_PREVIOUS_CALL_ID = "previous_call_id"
        const val EXTRA_REQUEST_ID = "sharing_request_id"

        /**
         * Wall-clock start for the notification chronometer, matching the in-app timer
         * ([CallController.durationMs]); null until the call has connected.
         */
        fun timerStartWallMs(call: CallModel, durationMs: Long, nowWallMs: Long): Long? =
            if (call.startedAtMs != null) nowWallMs - durationMs else null
    }

    private val graph get() = (application as com.directvc.app.DirectVcApplication).graph
    private val sharingRequests get() = graph.sharingRequests
    private val callScope = ForegroundCallScope()
    private val binder = CallServiceBinder()
    private var isScreenSharingActive = false
    private var activeShareRequest: ShareRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    inner class CallServiceBinder : Binder() {
        fun getService(): CallService = this@CallService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CALL -> {
                val id = intent.getStringExtra(EXTRA_CALL_ID)
                if (!callScope.start(id, graph.callController.state)) {
                    if (callScope.attemptId == null) stopSelf(startId)
                    return START_NOT_STICKY
                }
                try {
                    acquireLocks()
                    if (!startForegroundWithPermissions()) throw IllegalStateException("FOREGROUND_UNAVAILABLE")
                } catch (e: Exception) {
                    com.directvc.log.DeviceLog.logError("CallForeground", e.javaClass.simpleName)
                    id?.let { graph.callController.dispatch(CallEvent.Failed(it)) }
                    releaseLocks()
                    stopSelf(startId)
                }
            }
            ACTION_TRANSFER_CALL -> {
                callScope.transfer(intent.getStringExtra(EXTRA_PREVIOUS_CALL_ID), intent.getStringExtra(EXTRA_CALL_ID))
                if (callScope.attemptId == null) stopSelf(startId)
            }
            ACTION_STOP_CALL -> {
                if (!callScope.stop(intent.getStringExtra(EXTRA_CALL_ID))) {
                    if (callScope.attemptId == null) stopSelf(startId)
                    return START_NOT_STICKY
                }
                activeShareRequest?.let(sharingRequests::cancel)
                activeShareRequest = null
                isScreenSharingActive = false
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            ACTION_UPDATE_SHARING -> {
                val callId = intent.getStringExtra(EXTRA_CALL_ID) ?: return START_NOT_STICKY
                val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return START_NOT_STICKY
                val request = ShareRequest(callId, requestId)
                if (intent.getBooleanExtra(EXTRA_SHARING_ACTIVE, false)) {
                    if (!sharingRequests.current(request) || activeShareRequest == request) {
                        if (callScope.attemptId == null) stopSelf(startId)
                        return START_NOT_STICKY
                    }
                    activeShareRequest = request
                    isScreenSharingActive = true
                    val success = try { startForegroundWithPermissions() } catch (e: Exception) {
                        com.directvc.log.DeviceLog.logError("ShareForeground", e.javaClass.simpleName)
                        false
                    }
                    if (!success) {
                        activeShareRequest = null
                        isScreenSharingActive = false
                        restoreCallForeground()
                    }
                    sharingRequests.complete(request, success)
                } else if (activeShareRequest == request) {
                    activeShareRequest = null
                    isScreenSharingActive = false
                    restoreCallForeground()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun restoreCallForeground() {
        try { startForegroundWithPermissions() } catch (e: Exception) {
            com.directvc.log.DeviceLog.logError("ShareForeground", e.javaClass.simpleName)
        }
    }

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "directvc:call_cpu_lock")?.apply {
                    setReferenceCounted(false)
                    acquire(4 * 60 * 60 * 1000L) // 4 hours safety cap
                }
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "directvc:call_wifi_lock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("CallServiceLocks", t.javaClass.simpleName)
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
            wakeLock = null
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
            wifiLock = null
        } catch (t: Throwable) {
            com.directvc.log.DeviceLog.logError("CallServiceLocks", t.javaClass.simpleName)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        graph.onCallServiceStopped(callScope.attemptId)
        releaseLocks()
        activeShareRequest?.let(sharingRequests::cancel)
        activeShareRequest = null
    }

    private fun startForegroundWithPermissions(): Boolean {
        val notification = buildCallNotification(isScreenSharingActive)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var serviceType = 0

            val hasCamera = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (hasCamera) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (hasMic) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (isScreenSharingActive) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            if (Build.VERSION.SDK_INT >= 34) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            }

            // Section 3.4: If all required permissions are denied, satisfy startForegroundService contract before stopping
            if (serviceType == 0) {
                try {
                    if (Build.VERSION.SDK_INT >= 34) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } catch (_: Throwable) {}
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return false
            }

            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return true
    }

    private fun buildCallNotification(isScreenSharing: Boolean): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val contentText = if (isScreenSharing) {
            "Reminder Call Active (Sharing Screen)"
        } else {
            "Reminder Call Active"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Reminder")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        // Android counts the chronometer itself, so the timer costs no per-second work here.
        val call = graph.callController
        val startWallMs = timerStartWallMs(call.state, call.durationMs(), System.currentTimeMillis())
        if (startWallMs != null) {
            builder.setWhen(startWallMs).setUsesChronometer(true).setShowWhen(true)
        } else {
            builder.setShowWhen(false)
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DirectVC Calls",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Active DirectVC end-to-end call notification"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }
}
