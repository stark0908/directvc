package com.directvc.media

/** How the other side's picture is placed on a phone's screen. The laptop always shows all of it. */
object VideoFit {
    /** On an upright screen filling may hide at most this much of the picture. */
    private const val MOST_HIDDEN = 0.45

    /** True to show the whole picture with dark space around it, false to fill the screen and cut the edges. */
    fun showWhole(videoWidth: Int, videoHeight: Int, screenWidth: Int, screenHeight: Int): Boolean {
        if (minOf(videoWidth, videoHeight, screenWidth, screenHeight) <= 0) return false
        if (screenWidth > screenHeight) return true // also a shared screen, where the edges matter
        val video = videoWidth.toDouble() / videoHeight
        val screen = screenWidth.toDouble() / screenHeight
        return minOf(video, screen) / maxOf(video, screen) < 1 - MOST_HIDDEN
    }
}
