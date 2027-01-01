package com.directvc.app

import com.directvc.log.logAppCrash
import com.directvc.log.DeviceLogFiles
import android.app.Application
import com.directvc.BuildConfig
import com.directvc.log.DeviceLog

class DirectVcApplication : Application() {
    val graph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        DeviceLogFiles.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            DeviceLog.logAppCrash(error)
            DeviceLog.recordCrashTransitions()
            DeviceLogFiles.flush()
            previous?.uncaughtException(thread, error)
        }
        DeviceLog.logAppStart(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    }
}
