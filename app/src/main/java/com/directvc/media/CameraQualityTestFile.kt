package com.directvc.media

import com.directvc.BuildConfig
import java.io.File
import java.io.IOException

/** ADB controls read from the private debug app directory. */
internal fun readCameraQualityTestControls(filesDir: File): CameraQualityTestControls {
    if (!BuildConfig.DEBUG) return CameraQualityTestControls()
    val config = File(filesDir, "quality_test.conf")
    return try {
        if (config.isFile && config.length() <= 1_024L) CameraQualityTestControls.parse(config.readText()) else CameraQualityTestControls()
    } catch (_: IOException) {
        CameraQualityTestControls()
    }
}
