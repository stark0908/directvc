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
        const val ACTION_UPDATE_SHARING = "com.directvc.action.UPDATE_SHARING"
        const val EXTRA_SHARING_ACTIVE = "extra_sharing_active"

        var activeEngine: IWebRtcEngine? = null
        var activeSessionRouter: Any? = null
        var activeSignalingClient: Any? = null
        var activeEglBase: org.webrtc.EglBase? = null
        var onSharingUpdatedListener: ((Boolean) -> Unit)? = null
    }

    private val binder = CallServiceBinder()
    private var isScreenSharingActive = false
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
                acquireLocks()
                startForegroundWithPermissions()
            }
            ACTION_STOP_CALL -> {
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_UPDATE_SHARING -> {
                isScreenSharingActive = intent.getBooleanExtra(EXTRA_SHARING_ACTIVE, false)
                startForegroundWithPermissions()
                onSharingUpdatedListener?.invoke(isScreenSharingActive)
            }
        }
        return START_NOT_STICKY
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
        releaseLocks()
        activeEngine = null
        activeSessionRouter = null
        activeSignalingClient = null
        activeEglBase = null
    }

    private fun startForegroundWithPermissions() {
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
                return
            }

            startForeground(NOTIFICATION_ID, notification, serviceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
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

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Reminder")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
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
