package com.directvc.ui.screens

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Quick start, soft landing: for changes that no finger drives. */
internal val SOFT_LANDING = PathInterpolator(0.2f, 0f, 0f, 1f)

/**
 * Moves one value to a target like a spring. It can be stopped or sent elsewhere at any moment and
 * goes on from where it is, at the speed it has. Without damping below 1 it never overshoots.
 */
internal class Spring(private val onMove: (Float) -> Unit) {
    private var animator: ValueAnimator? = null
    /** Pixels per second. Zero at rest. */
    var velocity = 0f
        private set
    val isRunning: Boolean get() = animator != null

    fun start(from: Float, to: Float, velocity: Float = this.velocity, damping: Float = 1f, onEnd: () -> Unit = {}) {
        stop()
        this.velocity = velocity
        val distance = from - to
        animator = ValueAnimator.ofFloat(0f, SECONDS).apply {
            duration = (SECONDS * 1000).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (animator !== this) return@addUpdateListener
                val t = it.animatedValue as Float
                val last = it.animatedFraction >= 1f
                this@Spring.velocity = if (last) 0f else
                    (springOffset(distance, velocity, damping, t + STEP) - springOffset(distance, velocity, damping, t)) / STEP
                onMove(if (last) to else to + springOffset(distance, velocity, damping, t))
                if (last) {
                    animator = null
                    onEnd()
                }
            }
            start()
        }
    }

    /** Leaves the value where it is and remembers its speed for the next [start]. */
    fun stop() {
        animator?.let { animator = null; it.cancel() }
    }

    fun rest() {
        stop()
        velocity = 0f
    }

    private companion object {
        const val SECONDS = 0.5f
        const val STEP = 0.001f
    }
}

/** Distance left to the target after [t] seconds. Stiffness 400, so most of the way takes about 0.2 s. */
internal fun springOffset(distance: Float, velocity: Float, damping: Float, t: Float): Float {
    val w = 20f
    if (damping >= 1f) return (distance + (velocity + w * distance) * t) * exp(-w * t)
    val wd = w * sqrt(1 - damping * damping)
    return exp(-damping * w * t) * (distance * cos(wd * t) + (velocity + damping * w * distance) / wd * sin(wd * t))
}
