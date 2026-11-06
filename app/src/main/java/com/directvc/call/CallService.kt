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
import android.os.Binder
import android.os.Build
import android.os.IBinder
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
    }

    private val binder = CallServiceBinder()
    private var isScreenSharingActive = false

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
                startForegroundWithPermissions()
            }
            ACTION_STOP_CALL -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_UPDATE_SHARING -> {
                isScreenSharingActive = intent.getBooleanExtra(EXTRA_SHARING_ACTIVE, false)
                startForegroundWithPermissions()
            }
        }
        return START_NOT_STICKY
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
            if (isScreenSharingActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }

            // Section 3.4: If both are denied, no service starts
            if (serviceType == 0) {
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
            "DirectVC Call Active (Sharing Screen)"
        } else {
            "DirectVC Call Active"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DirectVC")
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
